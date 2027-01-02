package main

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"time"
)

type agyInitStatus struct {
	Installed        bool     `json:"installed"`
	BinaryPath       string   `json:"binaryPath,omitempty"`
	Version          string   `json:"version,omitempty"`
	SignedIn         bool     `json:"signedIn"`
	Account          string   `json:"account,omitempty"`
	WorkspaceTrusted bool     `json:"workspaceTrusted"`
	ChineseRuleReady bool     `json:"chineseRuleReady"`
	MetadataReady    bool     `json:"metadataReady"`
	ModelCount       int      `json:"modelCount"`
	Steps            []string `json:"steps,omitempty"`
}

const defaultAGYChineseRule = `---
description: 始终使用简体中文进行内部思考（thinking）与最终回复（output）
---

# 语言偏好规则

- **思考过程（Thinking / Reasoning）**：必须始终使用**简体中文**进行内部推理、分析与规划，不要使用英文思考。
- **最终输出（Output / Reply）**：所有向用户展示的回复、进度说明、计划文档与总结均使用**简体中文**。
- **技术内容保留原样**：代码、变量名、文件路径、终端命令、协议字段与日志/报错原文保持原始写法，但所有解释与分析用简体中文表达。
`

func (s *session) agyHomeDir() string {
	if h, err := os.UserHomeDir(); err == nil && h != "" {
		return h
	}
	return s.cwd
}

func runAGYCleanOutput(ctx context.Context, cwd, bin string, args ...string) (string, error) {
	cmd := exec.CommandContext(ctx, bin, args...)
	cmd.Dir = cwd
	var stdout, stderr bytes.Buffer
	cmd.Stdout = &stdout
	cmd.Stderr = &stderr
	err := cmd.Run()
	// Strip noisy google.Init timezone stderr lines from mixed output.
	cleanLines := func(raw []byte) string {
		var keep []string
		for _, ln := range strings.Split(string(raw), "\n") {
			t := strings.TrimSpace(ln)
			if t == "" || strings.HasPrefix(t, "ERROR: logging before google.Init:") {
				continue
			}
			keep = append(keep, t)
		}
		return strings.Join(keep, "\n")
	}
	out := cleanLines(stdout.Bytes())
	if out == "" {
		out = cleanLines(stderr.Bytes())
	}
	return out, err
}

func parseAGYLoginAccount(output string) string {
	for _, ln := range strings.Split(output, "\n") {
		t := strings.TrimSpace(ln)
		low := strings.ToLower(t)
		if idx := strings.Index(low, "signed in as "); idx >= 0 {
			rest := strings.TrimSpace(t[idx+len("signed in as "):])
			rest = strings.TrimSuffix(rest, ".")
			if p := strings.Index(rest, " ("); p > 0 {
				rest = strings.TrimSpace(rest[:p])
			}
			if rest != "" {
				return rest
			}
		}
	}
	return ""
}

func (s *session) agySettingsPath() string {
	return filepath.Join(s.agyHomeDir(), ".gemini", "antigravity-cli", "settings.json")
}

func (s *session) agyChineseRulePath() string {
	return filepath.Join(s.agyHomeDir(), ".gemini", "config", "GEMINI.md")
}

func (s *session) isWorkspaceTrustedInAGY() bool {
	raw, err := os.ReadFile(s.agySettingsPath())
	if err != nil {
		return false
	}
	var doc map[string]any
	if json.Unmarshal(raw, &doc) != nil {
		return false
	}
	list, _ := doc["trustedWorkspaces"].([]any)
	want := filepath.Clean(s.cwd)
	for _, item := range list {
		if str, ok := item.(string); ok && filepath.Clean(str) == want {
			return true
		}
	}
	return false
}

func (s *session) ensureWorkspaceTrustedInAGY() (bool, error) {
	p := s.agySettingsPath()
	doc := map[string]any{}
	if raw, err := os.ReadFile(p); err == nil && len(bytes.TrimSpace(raw)) > 0 {
		_ = json.Unmarshal(raw, &doc)
	}
	want := filepath.Clean(s.cwd)
	var list []any
	if cur, ok := doc["trustedWorkspaces"].([]any); ok {
		for _, item := range cur {
			if str, ok := item.(string); ok && filepath.Clean(str) == want {
				return false, nil
			}
		}
		list = append(list, cur...)
	}
	list = append(list, want)
	doc["trustedWorkspaces"] = list
	if err := os.MkdirAll(filepath.Dir(p), 0o700); err != nil {
		return false, err
	}
	data, err := json.MarshalIndent(doc, "", "  ")
	if err != nil {
		return false, err
	}
	tmp := p + ".tmp"
	if err := os.WriteFile(tmp, append(data, '\n'), 0o600); err != nil {
		return false, err
	}
	return true, os.Rename(tmp, p)
}

func (s *session) ensureAGYChineseRule() (bool, error) {
	p := s.agyChineseRulePath()
	if info, err := os.Stat(p); err == nil && info.Size() > 0 {
		return false, nil
	}
	if err := os.MkdirAll(filepath.Dir(p), 0o700); err != nil {
		return false, err
	}
	if err := os.WriteFile(p, []byte(defaultAGYChineseRule), 0o600); err != nil {
		return false, err
	}
	return true, nil
}

func (s *session) inspectAGYInitStatus(ctx context.Context) agyInitStatus {
	st := agyInitStatus{
		WorkspaceTrusted: s.isWorkspaceTrustedInAGY(),
	}
	if info, err := os.Stat(s.agyChineseRulePath()); err == nil && info.Size() > 0 {
		st.ChineseRuleReady = true
	}
	if meta := s.getACPMeta(backendAGY); meta != nil && len(meta.Models) > 0 {
		st.MetadataReady = true
		st.ModelCount = len(meta.Models)
	}

	bin, _ := s.resolveBackendCommand(backendAGY)
	if bin == "" {
		return st
	}
	st.Installed = true
	st.BinaryPath = bin

	vCtx, cancelV := context.WithTimeout(ctx, 6*time.Second)
	defer cancelV()
	if out, err := runAGYCleanOutput(vCtx, s.cwd, bin, "--version"); err == nil && out != "" {
		st.Version = strings.TrimSpace(strings.Split(out, "\n")[0])
	}

	lCtx, cancelL := context.WithTimeout(ctx, 8*time.Second)
	defer cancelL()
	out, err := runAGYCleanOutput(lCtx, s.cwd, bin, "login", "--status")
	if err == nil {
		st.SignedIn = true
		st.Account = parseAGYLoginAccount(out)
	}
	return st
}

func (s *session) runAGYInit(ctx context.Context) (agyInitStatus, error) {
	steps := []string{}
	bin, _ := s.resolveBackendCommand(backendAGY)
	home := s.agyHomeDir()

	// Ensure Termux $PREFIX/bin/agy wrapper exists if ~/.local/bin/agy is installed.
	localBin := filepath.Join(home, ".local", "bin", "agy")
	if prefix := os.Getenv("PREFIX"); prefix != "" {
		wrapper := filepath.Join(prefix, "bin", "agy")
		if _, err := os.Stat(localBin); err == nil {
			if _, werr := os.Stat(wrapper); os.IsNotExist(werr) {
				script := "#!" + filepath.Join(prefix, "bin", "sh") + "\nexec \"$HOME/.local/bin/agy\" \"$@\"\n"
				if os.WriteFile(wrapper, []byte(script), 0o755) == nil {
					steps = append(steps, "✓ 已创建 Termux PATH 包装脚本")
					if bin == "" {
						bin = wrapper
					}
				}
			}
		}
	}

	if bin == "" {
		st := s.inspectAGYInitStatus(ctx)
		st.Steps = steps
		return st, fmt.Errorf("未检测到 agy 可执行文件，请先在 Termux 安装 Antigravity CLI 或在下方设置自定义启动路径")
	}

	// 1. Run `agy install --skip-aliases` to ensure PATH / shell setup.
	iCtx, cancelI := context.WithTimeout(ctx, 12*time.Second)
	_, iErr := runAGYCleanOutput(iCtx, s.cwd, bin, "install", "--skip-aliases")
	cancelI()
	if iErr == nil {
		steps = append(steps, "✓ 已执行 agy install 环境配置")
	} else {
		steps = append(steps, "⚠ agy install 返回非零（可忽略）")
	}

	// 2. Trust current workspace in ~/.gemini/antigravity-cli/settings.json.
	if added, err := s.ensureWorkspaceTrustedInAGY(); err != nil {
		steps = append(steps, "⚠ 写入工作区信任失败："+err.Error())
	} else if added {
		steps = append(steps, "✓ 已将当前工作区加入 AGY 信任列表")
	} else {
		steps = append(steps, "✓ 当前工作区已在 AGY 信任列表中")
	}

	// 3. Ensure global Chinese thinking & output rule.
	if created, err := s.ensureAGYChineseRule(); err != nil {
		steps = append(steps, "⚠ 写入中文规则失败："+err.Error())
	} else if created {
		steps = append(steps, "✓ 已初始化全局简体中文思考与输出规则")
	} else {
		steps = append(steps, "✓ 全局中文规则已就绪")
	}

	// 4. Inspect auth status and warm ACP metadata cache if signed in.
	st := s.inspectAGYInitStatus(ctx)
	if st.SignedIn {
		if st.Account != "" {
			steps = append(steps, "✓ 已登录账号："+st.Account)
		} else {
			steps = append(steps, "✓ AGY 账号已登录")
		}
		// Reset stale ACP client & probe fresh models / commands metadata.
		s.resetACPClient(backendAGY)
		if probed := s.probeACPBackendMetadata(backendAGY); probed != nil && len(probed.Models) > 0 {
			st.MetadataReady = true
			st.ModelCount = len(probed.Models)
			steps = append(steps, fmt.Sprintf("✓ 已预热 %d 个 AGY 模型与 %d 条命令", len(probed.Models), len(probed.Commands)))
		}
		s.resetExternalACPSyncTTL()
		s.syncExternalACPSessions(4 * time.Second)
	} else {
		steps = append(steps, "⚠ 尚未登录 AGY 账号，请点击「登录账号」在 Termux 中完成授权")
	}
	st.Steps = steps
	return st, nil
}

func (s *session) sendBackendInit(id any, backend, action string) {
	target := normalizeBackendID(backend)
	if target != backendAGY {
		_ = s.send(frame{
			"type":    "relay_backend_init",
			"id":      id,
			"backend": target,
			"action":  action,
			"error":   "当前后端暂不支持此初始化向导",
		})
		return
	}
	act := strings.ToLower(strings.TrimSpace(action))
	if act == "" {
		act = "status"
	}
	ctx, cancel := context.WithTimeout(context.Background(), 45*time.Second)
	defer cancel()

	switch act {
	case "init":
		st, err := s.runAGYInit(ctx)
		resp := frame{
			"type":    "relay_backend_init",
			"id":      id,
			"backend": target,
			"action":  act,
			"status":  st,
		}
		if err != nil {
			resp["error"] = err.Error()
		}
		_ = s.send(resp)
	case "update":
		bin, _ := s.resolveBackendCommand(backendAGY)
		if bin == "" {
			_ = s.send(frame{
				"type":    "relay_backend_init",
				"id":      id,
				"backend": target,
				"action":  act,
				"error":   "未找到 agy 可执行文件",
			})
			return
		}
		out, err := runAGYCleanOutput(ctx, s.cwd, bin, "update")
		st := s.inspectAGYInitStatus(ctx)
		if out != "" {
			st.Steps = append(st.Steps, truncateRunes(out, 200))
		}
		resp := frame{
			"type":    "relay_backend_init",
			"id":      id,
			"backend": target,
			"action":  act,
			"status":  st,
		}
		if err != nil {
			resp["error"] = firstNonEmpty(out, err.Error())
		}
		_ = s.send(resp)
	default:
		st := s.inspectAGYInitStatus(ctx)
		_ = s.send(frame{
			"type":    "relay_backend_init",
			"id":      id,
			"backend": target,
			"action":  "status",
			"status":  st,
		})
	}
}
