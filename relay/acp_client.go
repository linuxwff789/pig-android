package main

import (
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"os/exec"
	"sync"
	"sync/atomic"
	"syscall"
	"time"
)

// acpInitCaps records capabilities advertised by an ACP agent during `initialize`.
type acpInitCaps struct {
	SupportsImages bool
	CanResume      bool
	CanLoad        bool
	CanFork        bool
	CanClose       bool
}

// acpClient speaks standard ACP v1 (JSON-RPC 2.0 NDJSON over stdio) to an
// external coding agent such as `agy acp --stdio` or `dsh-termux acp`.
type acpClient struct {
	cmd      *exec.Cmd
	stdin    io.WriteCloser
	writeMu  sync.Mutex
	dead     chan struct{}
	stopping atomic.Bool
	lastUsed atomic.Int64 // unix nanos

	initCaps acpInitCaps

	nextID    atomic.Int64
	pendingMu sync.Mutex
	pending   map[string]chan acpRPCResult

	cbMu                    sync.RWMutex
	onNotify                func(method string, params json.RawMessage)
	onRequest               func(id json.RawMessage, method string, params json.RawMessage)
	onStderr                func(line string)
	onExit                  func(code int, err error)
	sessionListeners        map[string]func(method string, params json.RawMessage)
	sessionRequestListeners map[string]func(id json.RawMessage, method string, params json.RawMessage)
}

type acpRPCResult struct {
	Result json.RawMessage
	Err    error
}

type acpEnvelope struct {
	JSONRPC string          `json:"jsonrpc"`
	ID      json.RawMessage `json:"id,omitempty"`
	Method  string          `json:"method,omitempty"`
	Params  json.RawMessage `json:"params,omitempty"`
	Result  json.RawMessage `json:"result,omitempty"`
	Error   *acpRPCError    `json:"error,omitempty"`
}

type acpRPCError struct {
	Code    int             `json:"code"`
	Message string          `json:"message"`
	Data    json.RawMessage `json:"data,omitempty"`
}

func (e *acpRPCError) Error() string {
	if e == nil {
		return ""
	}
	return fmt.Sprintf("acp error %d: %s", e.Code, e.Message)
}

func startACPClient(
	command string,
	args []string,
	cwd string,
	onNotify func(method string, params json.RawMessage),
	onRequest func(id json.RawMessage, method string, params json.RawMessage),
	onStderr func(line string),
	onExit func(code int, err error),
) (*acpClient, error) {
	if command == "" {
		return nil, errors.New("acp command is empty")
	}
	cmd := exec.Command(command, args...)
	cmd.Dir = cwd
	cmd.Env = os.Environ()

	stdin, err := cmd.StdinPipe()
	if err != nil {
		return nil, err
	}
	stdout, err := cmd.StdoutPipe()
	if err != nil {
		return nil, err
	}
	stderr, err := cmd.StderrPipe()
	if err != nil {
		return nil, err
	}
	if err := cmd.Start(); err != nil {
		return nil, err
	}

	c := &acpClient{
		cmd:                     cmd,
		stdin:                   stdin,
		dead:                    make(chan struct{}),
		pending:                 map[string]chan acpRPCResult{},
		onNotify:                onNotify,
		onRequest:               onRequest,
		onStderr:                onStderr,
		onExit:                  onExit,
		sessionListeners:        map[string]func(method string, params json.RawMessage){},
		sessionRequestListeners: map[string]func(id json.RawMessage, method string, params json.RawMessage){},
	}
	c.lastUsed.Store(time.Now().UnixNano())

	var wg sync.WaitGroup
	wg.Add(2)

	go func() {
		defer wg.Done()
		scanner := bufio.NewScanner(stdout)
		scanner.Buffer(make([]byte, 64*1024), 32*1024*1024)
		for scanner.Scan() {
			raw := bytes.TrimSpace(scanner.Bytes())
			if len(raw) == 0 || raw[0] != '{' {
				continue
			}
			line := append([]byte(nil), raw...)
			c.dispatch(line)
		}
	}()

	go func() {
		defer wg.Done()
		scanner := bufio.NewScanner(stderr)
		scanner.Buffer(make([]byte, 16*1024), 4*1024*1024)
		for scanner.Scan() {
			line := scanner.Text()
			if line != "" {
				c.cbMu.RLock()
				fn := c.onStderr
				c.cbMu.RUnlock()
				if fn != nil {
					fn(line)
				}
			}
		}
	}()

	go func() {
		wg.Wait()
		err := cmd.Wait()
		close(c.dead)
		c.failAllPending(errors.New("acp process exited"))
		code := 0
		if err != nil {
			var exitErr *exec.ExitError
			if errors.As(err, &exitErr) {
				code = exitErr.ExitCode()
			} else {
				code = -1
			}
		}
		c.cbMu.RLock()
		fn := c.onExit
		c.cbMu.RUnlock()
		if fn != nil {
			fn(code, err)
		}
	}()

	return c, nil
}

func canonicalRPCID(raw json.RawMessage) string {
	trimmed := bytes.TrimSpace(raw)
	if len(trimmed) == 0 || bytes.Equal(trimmed, []byte("null")) {
		return ""
	}
	var s string
	if json.Unmarshal(trimmed, &s) == nil {
		return "s:" + s
	}
	var n json.Number
	dec := json.NewDecoder(bytes.NewReader(trimmed))
	dec.UseNumber()
	if dec.Decode(&n) == nil {
		return "n:" + n.String()
	}
	return string(trimmed)
}

func (c *acpClient) dispatch(line []byte) {
	var env acpEnvelope
	if err := json.Unmarshal(line, &env); err != nil {
		return
	}
	idKey := canonicalRPCID(env.ID)
	if env.Method == "" && idKey != "" {
		c.pendingMu.Lock()
		ch := c.pending[idKey]
		delete(c.pending, idKey)
		c.pendingMu.Unlock()
		if ch != nil {
			var err error
			if env.Error != nil {
				err = env.Error
			}
			ch <- acpRPCResult{Result: env.Result, Err: err}
		}
		return
	}
	if env.Method != "" && idKey != "" {
		if len(env.Params) > 0 {
			var sidEnv struct {
				SessionID string `json:"sessionId"`
			}
			if json.Unmarshal(env.Params, &sidEnv) == nil && sidEnv.SessionID != "" {
				c.cbMu.RLock()
				reqListener := c.sessionRequestListeners[sidEnv.SessionID]
				c.cbMu.RUnlock()
				if reqListener != nil {
					go reqListener(env.ID, env.Method, env.Params)
					return
				}
			}
		}
		c.cbMu.RLock()
		reqFn := c.onRequest
		c.cbMu.RUnlock()
		if reqFn != nil {
			go reqFn(env.ID, env.Method, env.Params)
		}
		return
	}
	if env.Method != "" {
		if env.Method == "session/update" && len(env.Params) > 0 {
			var sidEnv struct {
				SessionID string `json:"sessionId"`
			}
			if json.Unmarshal(env.Params, &sidEnv) == nil && sidEnv.SessionID != "" {
				c.cbMu.RLock()
				listener := c.sessionListeners[sidEnv.SessionID]
				c.cbMu.RUnlock()
				if listener != nil {
					listener(env.Method, env.Params)
					return
				}
			}
		}
		c.cbMu.RLock()
		notifyFn := c.onNotify
		c.cbMu.RUnlock()
		if notifyFn != nil {
			notifyFn(env.Method, env.Params)
		}
	}
}

func (c *acpClient) RegisterSessionRequestListener(sessionID string, fn func(id json.RawMessage, method string, params json.RawMessage)) {
	if c == nil || sessionID == "" {
		return
	}
	c.cbMu.Lock()
	c.sessionRequestListeners[sessionID] = fn
	c.cbMu.Unlock()
}

func (c *acpClient) UnregisterSessionRequestListener(sessionID string) {
	if c == nil || sessionID == "" {
		return
	}
	c.cbMu.Lock()
	delete(c.sessionRequestListeners, sessionID)
	c.cbMu.Unlock()
}

func (c *acpClient) SetHandlers(
	onNotify func(method string, params json.RawMessage),
	onRequest func(id json.RawMessage, method string, params json.RawMessage),
	onStderr func(line string),
) {
	if c == nil {
		return
	}
	c.cbMu.Lock()
	c.onNotify = onNotify
	c.onRequest = onRequest
	if onStderr != nil {
		c.onStderr = onStderr
	}
	c.cbMu.Unlock()
}

func (c *acpClient) RegisterSessionListener(sessionID string, fn func(method string, params json.RawMessage)) {
	if c == nil || sessionID == "" {
		return
	}
	c.cbMu.Lock()
	c.sessionListeners[sessionID] = fn
	c.cbMu.Unlock()
}

func (c *acpClient) UnregisterSessionListener(sessionID string) {
	if c == nil || sessionID == "" {
		return
	}
	c.cbMu.Lock()
	delete(c.sessionListeners, sessionID)
	c.cbMu.Unlock()
}

func (c *acpClient) IsAlive() bool {
	if c == nil || c.stopping.Load() {
		return false
	}
	select {
	case <-c.dead:
		return false
	default:
		return true
	}
}

func (c *acpClient) Touch() {
	if c != nil {
		c.lastUsed.Store(time.Now().UnixNano())
	}
}

func (c *acpClient) LastUsed() time.Time {
	if c == nil {
		return time.Time{}
	}
	return time.Unix(0, c.lastUsed.Load())
}

func (c *acpClient) failAllPending(err error) {
	c.pendingMu.Lock()
	defer c.pendingMu.Unlock()
	for k, ch := range c.pending {
		delete(c.pending, k)
		select {
		case ch <- acpRPCResult{Err: err}:
		default:
		}
	}
}

func (c *acpClient) writeJSON(v any) error {
	data, err := json.Marshal(v)
	if err != nil {
		return err
	}
	c.writeMu.Lock()
	defer c.writeMu.Unlock()
	if c.stdin == nil {
		return errors.New("acp stdin closed")
	}
	_, err = c.stdin.Write(append(data, '\n'))
	return err
}

func (c *acpClient) Call(ctx context.Context, method string, params any) (json.RawMessage, error) {
	c.Touch()
	id := c.nextID.Add(1)
	key := fmt.Sprintf("n:%d", id)
	ch := make(chan acpRPCResult, 1)
	c.pendingMu.Lock()
	c.pending[key] = ch
	c.pendingMu.Unlock()

	req := map[string]any{
		"jsonrpc": "2.0",
		"id":      id,
		"method":  method,
	}
	if params != nil {
		req["params"] = params
	}
	if err := c.writeJSON(req); err != nil {
		c.pendingMu.Lock()
		delete(c.pending, key)
		c.pendingMu.Unlock()
		return nil, err
	}

	select {
	case res := <-ch:
		return res.Result, res.Err
	case <-ctx.Done():
		c.pendingMu.Lock()
		delete(c.pending, key)
		c.pendingMu.Unlock()
		return nil, ctx.Err()
	case <-c.dead:
		return nil, errors.New("acp process exited")
	}
}

func (c *acpClient) Notify(method string, params any) error {
	msg := map[string]any{
		"jsonrpc": "2.0",
		"method":  method,
	}
	if params != nil {
		msg["params"] = params
	}
	return c.writeJSON(msg)
}

func (c *acpClient) Respond(id json.RawMessage, result any, rpcErr *acpRPCError) error {
	resp := map[string]any{
		"jsonrpc": "2.0",
		"id":      id,
	}
	if rpcErr != nil {
		resp["error"] = rpcErr
	} else {
		resp["result"] = result
	}
	return c.writeJSON(resp)
}

func (c *acpClient) Stop() {
	c.stopping.Store(true)
	c.writeMu.Lock()
	if c.stdin != nil {
		_ = c.stdin.Close()
		c.stdin = nil
	}
	c.writeMu.Unlock()
	if c.cmd == nil || c.cmd.Process == nil {
		return
	}
	_ = c.cmd.Process.Signal(syscall.SIGTERM)
	select {
	case <-c.dead:
	case <-time.After(2 * time.Second):
		_ = c.cmd.Process.Kill()
	}
}

func (c *acpClient) PID() int {
	if c == nil || c.cmd == nil || c.cmd.Process == nil {
		return 0
	}
	return c.cmd.Process.Pid
}
