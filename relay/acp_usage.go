package main

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"os/exec"
	"strings"
	"sync"
	"time"
)

type agyUsageBucket struct {
	ID                string  `json:"id"`
	Name              string  `json:"name"`
	Description       string  `json:"description,omitempty"`
	Window            string  `json:"window,omitempty"`
	RemainingFraction float64 `json:"remainingFraction"`
	ResetTime         string  `json:"resetTime,omitempty"`
}

type agyUsageGroup struct {
	Name        string           `json:"name"`
	Description string           `json:"description,omitempty"`
	Buckets     []agyUsageBucket `json:"buckets"`
}

type agyUsagePayload struct {
	Description string          `json:"description,omitempty"`
	Groups      []agyUsageGroup `json:"groups"`
	RawText     string          `json:"rawText,omitempty"`
	FetchedAt   int64           `json:"fetchedAt"`
}

var (
	agyUsageCacheMu sync.Mutex
	agyUsageCache   *agyUsagePayload
	agyUsageCacheAt time.Time
)

const agyUsageCacheTTL = 30 * time.Second

func parseAGYUsageOutput(raw []byte) (*agyUsagePayload, error) {
	trimmed := bytes.TrimSpace(raw)
	if len(trimmed) == 0 {
		return nil, fmt.Errorf("empty output from agy usage")
	}
	// agy may emit non-JSON diagnostic lines before the JSON payload; find the
	// last JSON object line (or fall back to the first '{').
	var jsonBytes []byte
	lines := bytes.Split(trimmed, []byte{'\n'})
	for i := len(lines) - 1; i >= 0; i-- {
		ln := bytes.TrimSpace(lines[i])
		if len(ln) > 0 && ln[0] == '{' {
			jsonBytes = ln
			break
		}
	}
	if len(jsonBytes) == 0 {
		if idx := bytes.IndexByte(trimmed, '{'); idx >= 0 {
			jsonBytes = trimmed[idx:]
		}
	}
	if len(jsonBytes) == 0 {
		return nil, fmt.Errorf("unexpected agy usage output: %s", truncateRunes(string(trimmed), 160))
	}

	var env struct {
		Status   string `json:"status"`
		Error    string `json:"error"`
		Response string `json:"response"`
		Command  struct {
			Name string `json:"name"`
			Data struct {
				Description string `json:"description"`
				Groups      []struct {
					Name        string `json:"name"`
					Description string `json:"description"`
					Buckets     []struct {
						ID                string  `json:"id"`
						Name              string  `json:"name"`
						Description       string  `json:"description"`
						Window            string  `json:"window"`
						RemainingFraction float64 `json:"remaining_fraction"`
						ResetTime         string  `json:"reset_time"`
					} `json:"buckets"`
				} `json:"groups"`
			} `json:"data"`
		} `json:"command"`
	}
	if err := json.Unmarshal(jsonBytes, &env); err != nil {
		return nil, fmt.Errorf("parse agy usage json: %w", err)
	}
	if strings.EqualFold(env.Status, "ERROR") || strings.EqualFold(env.Status, "FAILED") {
		msg := strings.TrimSpace(env.Error)
		if msg == "" {
			msg = strings.TrimSpace(env.Response)
		}
		if msg == "" {
			msg = "agy usage returned status " + env.Status
		}
		return nil, fmt.Errorf("%s", msg)
	}

	groups := make([]agyUsageGroup, 0, len(env.Command.Data.Groups))
	for _, g := range env.Command.Data.Groups {
		buckets := make([]agyUsageBucket, 0, len(g.Buckets))
		for _, b := range g.Buckets {
			frac := b.RemainingFraction
			if frac < 0 {
				frac = 0
			}
			if frac > 1 {
				frac = 1
			}
			buckets = append(buckets, agyUsageBucket{
				ID:                b.ID,
				Name:              b.Name,
				Description:       b.Description,
				Window:            b.Window,
				RemainingFraction: frac,
				ResetTime:         b.ResetTime,
			})
		}
		groups = append(groups, agyUsageGroup{
			Name:        g.Name,
			Description: g.Description,
			Buckets:     buckets,
		})
	}
	return &agyUsagePayload{
		Description: env.Command.Data.Description,
		Groups:      groups,
		RawText:     strings.TrimSpace(env.Response),
		FetchedAt:   time.Now().UnixMilli(),
	}, nil
}

func (s *session) fetchAGYUsage(ctx context.Context, force bool) (*agyUsagePayload, error) {
	if !force {
		agyUsageCacheMu.Lock()
		if agyUsageCache != nil && time.Since(agyUsageCacheAt) < agyUsageCacheTTL {
			cached := *agyUsageCache
			agyUsageCacheMu.Unlock()
			return &cached, nil
		}
		agyUsageCacheMu.Unlock()
	}

	bin, _ := s.resolveBackendCommand(backendAGY)
	if bin == "" {
		return nil, fmt.Errorf("未找到 agy 可执行文件")
	}

	cmd := exec.CommandContext(ctx, bin, "usage", "--json")
	cmd.Dir = s.cwd
	var stdout, stderr bytes.Buffer
	cmd.Stdout = &stdout
	cmd.Stderr = &stderr
	err := cmd.Run()
	if err != nil {
		// Still try parsing stdout in case agy returned a structured JSON error.
		if parsed, perr := parseAGYUsageOutput(stdout.Bytes()); perr == nil && parsed != nil {
			agyUsageCacheMu.Lock()
			agyUsageCache = parsed
			agyUsageCacheAt = time.Now()
			agyUsageCacheMu.Unlock()
			return parsed, nil
		}
		errMsg := strings.TrimSpace(stderr.String())
		if errMsg == "" {
			errMsg = strings.TrimSpace(stdout.String())
		}
		if errMsg == "" {
			errMsg = err.Error()
		}
		return nil, fmt.Errorf("%s", truncateRunes(errMsg, 200))
	}

	parsed, err := parseAGYUsageOutput(stdout.Bytes())
	if err != nil {
		return nil, err
	}
	agyUsageCacheMu.Lock()
	agyUsageCache = parsed
	agyUsageCacheAt = time.Now()
	agyUsageCacheMu.Unlock()
	return parsed, nil
}

func (s *session) sendBackendUsage(id any, backend string, force bool) {
	target := normalizeBackendID(backend)
	if target != backendAGY {
		_ = s.send(frame{
			"type":    "relay_backend_usage",
			"id":      id,
			"backend": target,
			"error":   "当前后端暂不支持账号配额查询",
		})
		return
	}
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()
	usage, err := s.fetchAGYUsage(ctx, force)
	if err != nil {
		_ = s.send(frame{
			"type":    "relay_backend_usage",
			"id":      id,
			"backend": target,
			"error":   err.Error(),
		})
		return
	}
	_ = s.send(frame{
		"type":    "relay_backend_usage",
		"id":      id,
		"backend": target,
		"usage":   usage,
	})
}
