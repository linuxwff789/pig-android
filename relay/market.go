package main

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"time"
)

// The plugin marketplace is a static JSON index hosted next to the extensions
// repository (default: pig-extensions/market.json). The relay fetches it with a
// short in-memory cache and installs entries through the same `pig install`
// path as a manually pasted link, so builds and failures behave identically.
const (
	defaultMarketURL    = "https://raw.githubusercontent.com/linuxwff789/pig-extensions/main/market.json"
	marketIndexMaxBytes = 1 << 20
	marketFetchTimeout  = 30 * time.Second
	marketCacheTTL      = 6 * time.Hour
	marketSchemaVersion = 1
)

type marketIndex struct {
	Schema  int            `json:"schema"`
	Name    string         `json:"name,omitempty"`
	Plugins []marketPlugin `json:"plugins"`
}

type marketPlugin struct {
	ID            string   `json:"id"`
	Name          string   `json:"name"`
	Version       string   `json:"version"`
	Description   string   `json:"description,omitempty"`
	DescriptionEn string   `json:"descriptionEn,omitempty"`
	Source        string   `json:"source"`
	InstallPath   string   `json:"installPath,omitempty"`
	Sha256        string   `json:"sha256,omitempty"`
	Author        string   `json:"author,omitempty"`
	Homepage      string   `json:"homepage,omitempty"`
	License       string   `json:"license,omitempty"`
	Tags          []string `json:"tags,omitempty"`
	MinPigVersion string   `json:"minPigVersion,omitempty"`
}

// installMarketPlugin's SHA-256 mode downloads the archive once, verifies it
// and hands pig a local file, so the verified bytes are exactly what installs.
func downloadVerifiedMarketArchive(source, wantSha string) (string, error) {
	const maxArchive = 128 << 20
	client := dnsHTTPClient(marketFetchTimeout)
	resp, err := client.Get(source)
	if err != nil {
		return "", fmt.Errorf("下载插件失败: %w", err)
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return "", fmt.Errorf("下载插件失败: HTTP %d", resp.StatusCode)
	}
	tmpDir, err := os.MkdirTemp("", "pig-market-")
	if err != nil {
		return "", err
	}
	name := "package"
	if u, parseErr := url.Parse(source); parseErr == nil {
		if base := filepath.Base(u.Path); base != "." && base != "/" && base != "" {
			name = base
		}
	}
	path := filepath.Join(tmpDir, name)
	file, err := os.OpenFile(path, os.O_CREATE|os.O_TRUNC|os.O_WRONLY, 0o600)
	if err != nil {
		_ = os.RemoveAll(tmpDir)
		return "", err
	}
	h := sha256.New()
	written, copyErr := io.Copy(io.MultiWriter(file, h), io.LimitReader(resp.Body, maxArchive+1))
	closeErr := file.Close()
	if copyErr != nil || closeErr != nil || written > maxArchive {
		_ = os.RemoveAll(tmpDir)
		if written > maxArchive {
			return "", fmt.Errorf("插件归档超过 %d 字节", maxArchive)
		}
		if copyErr != nil {
			return "", copyErr
		}
		return "", closeErr
	}
	got := hex.EncodeToString(h.Sum(nil))
	if got != strings.ToLower(wantSha) {
		_ = os.RemoveAll(tmpDir)
		return "", fmt.Errorf("插件 sha256 不匹配（期望 %s，得到 %s）", wantSha, got)
	}
	return path, nil
}

func isHexString(text string) bool {
	for _, r := range text {
		if !(r >= '0' && r <= '9' || r >= 'a' && r <= 'f') {
			return false
		}
	}
	return true
}

func marketURL() string {
	if value := strings.TrimSpace(os.Getenv("PIG_MARKET_URL")); value != "" {
		return value
	}
	return defaultMarketURL
}

// fetchMarketIndex returns the index, reusing the in-memory copy unless force
// is set or the TTL expired.
func (s *session) fetchMarketIndex(force bool) (*marketIndex, string, error) {
	source := marketURL()
	s.marketMu.Lock()
	if !force && s.marketCached != nil && time.Since(s.marketAt) < marketCacheTTL && s.marketSource == source {
		cached := s.marketCached
		s.marketMu.Unlock()
		return cached, source, nil
	}
	s.marketMu.Unlock()

	client := dnsHTTPClient(marketFetchTimeout)
	resp, err := client.Get(source)
	if err != nil {
		return nil, source, fmt.Errorf("获取插件市场索引失败: %w", err)
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return nil, source, fmt.Errorf("获取插件市场索引失败: HTTP %d", resp.StatusCode)
	}
	raw, err := io.ReadAll(io.LimitReader(resp.Body, marketIndexMaxBytes+1))
	if err != nil {
		return nil, source, fmt.Errorf("读取插件市场索引失败: %w", err)
	}
	if len(raw) > marketIndexMaxBytes {
		return nil, source, fmt.Errorf("插件市场索引过大")
	}
	var index marketIndex
	if err := json.Unmarshal(raw, &index); err != nil {
		return nil, source, fmt.Errorf("插件市场索引不是有效 JSON: %w", err)
	}
	if index.Schema != marketSchemaVersion {
		return nil, source, fmt.Errorf("不支持的插件市场索引版本: %d", index.Schema)
	}
	seen := map[string]bool{}
	plugins := make([]marketPlugin, 0, len(index.Plugins))
	for _, plugin := range index.Plugins {
		plugin.ID = strings.TrimSpace(plugin.ID)
		plugin.Name = strings.TrimSpace(plugin.Name)
		plugin.Source = strings.TrimSpace(plugin.Source)
		if plugin.ID == "" || plugin.Name == "" || plugin.Source == "" || seen[plugin.ID] {
			continue
		}
		if !marketSourceAllowed(plugin.Source) {
			continue
		}
		seen[plugin.ID] = true
		plugins = append(plugins, plugin)
	}
	index.Plugins = plugins
	s.marketMu.Lock()
	s.marketCached = &index
	s.marketAt = time.Now()
	s.marketSource = source
	s.marketMu.Unlock()
	return &index, source, nil
}

// marketSourceAllowed limits market entries to remote install sources. A
// marketplace index must never be able to point `pig install` at a local path.
func marketSourceAllowed(source string) bool {
	lower := strings.ToLower(strings.TrimSpace(source))
	if strings.ContainsAny(lower, "\r\n\x00") || strings.HasPrefix(lower, "-") {
		return false
	}
	if _, err := validateImportSource("", source); err != nil {
		return false
	}
	if strings.HasPrefix(lower, "git:https://") || strings.HasPrefix(lower, "git+https://") ||
		strings.HasPrefix(lower, "https://") || strings.HasPrefix(lower, "npm:") {
		return true
	}
	return false
}

func (s *session) sendMarketIndex(id any, force bool) {
	go func() {
		index, source, err := s.fetchMarketIndex(force)
		if err != nil {
			_ = s.send(frame{"type": "relay_market_error", "id": id, "message": err.Error()})
			return
		}
		_ = s.send(frame{
			"type":    "relay_market_index",
			"id":      id,
			"source":  source,
			"schema":  index.Schema,
			"name":    index.Name,
			"plugins": index.Plugins,
		})
	}()
}

func (s *session) findMarketPlugin(id string) (*marketPlugin, error) {
	index, _, err := s.fetchMarketIndex(false)
	if err != nil {
		return nil, err
	}
	id = strings.TrimSpace(id)
	for i := range index.Plugins {
		if index.Plugins[i].ID == id {
			return &index.Plugins[i], nil
		}
	}
	return nil, fmt.Errorf("插件市场里没有 %s", id)
}

func (s *session) installMarketPlugin(id any, pluginID string) {
	go func() {
		plugin, err := s.findMarketPlugin(pluginID)
		if err != nil {
			_ = s.send(frame{"type": "relay_market_error", "id": id, "message": err.Error()})
			return
		}
		s.extImportMu.Lock()
		defer s.extImportMu.Unlock()
		if !marketSourceAllowed(plugin.Source) {
			_ = s.send(frame{"type": "relay_market_error", "id": id, "message": "插件来源不受支持"})
			return
		}
		installArg := plugin.Source
		if want := strings.ToLower(strings.TrimSpace(plugin.Sha256)); want != "" {
			if len(want) != 64 || !isHexString(want) {
				_ = s.send(frame{"type": "relay_market_error", "id": id, "message": "市场条目的 sha256 格式无效"})
				return
			}
			lower := strings.ToLower(plugin.Source)
			if !strings.HasPrefix(lower, "https://") || strings.HasPrefix(lower, "git:") {
				_ = s.send(frame{"type": "relay_market_error", "id": id, "message": "sha256 校验只支持 https:// 归档来源"})
				return
			}
			path, verifyErr := downloadVerifiedMarketArchive(plugin.Source, want)
			if verifyErr != nil {
				_ = s.send(frame{"type": "relay_market_error", "id": id, "message": verifyErr.Error()})
				return
			}
			defer os.RemoveAll(filepath.Dir(path))
			installArg = path
		}
		logf("market: installing %s (%s) from %s", plugin.Name, plugin.Version, plugin.Source)
		out, err := runPigImportCommand(s.pigBin, s.cwd, extImportURLTimeout, "install", installArg)
		if err != nil {
			_ = s.send(frame{"type": "relay_market_error", "id": id, "plugin": plugin.ID, "message": err.Error()})
			return
		}
		_ = s.writeMarketState(plugin)
		s.invalidateExtensions()
		_ = s.send(frame{
			"type":    "relay_market_done",
			"id":      id,
			"action":  "install",
			"plugin":  plugin.ID,
			"name":    plugin.Name,
			"version": plugin.Version,
			"source":  plugin.Source,
			"message": tailText(out, 600),
		})
	}()
}

func (s *session) uninstallMarketPlugin(id any, pluginID, source string) {
	go func() {
		if strings.TrimSpace(source) == "" {
			if plugin, err := s.findMarketPlugin(pluginID); err == nil {
				source = plugin.Source
			}
		}
		if strings.TrimSpace(source) == "" {
			_ = s.send(frame{"type": "relay_market_error", "id": id, "plugin": pluginID, "message": "找不到要卸载的插件来源"})
			return
		}
		deleted, err := s.removeExtension(source, true)
		if err != nil {
			_ = s.send(frame{"type": "relay_market_error", "id": id, "plugin": pluginID, "message": err.Error()})
			return
		}
		_ = s.send(frame{
			"type":    "relay_market_done",
			"id":      id,
			"action":  "uninstall",
			"plugin":  pluginID,
			"source":  source,
			"deleted": deleted,
		})
	}()
}

// writeMarketState records the installed market version/source so future
// releases can surface updates even when pig no longer exposes package
// metadata. The file is informational; failures never break an install.
func (s *session) writeMarketState(plugin *marketPlugin) error {
	path := s.agentDir() + "/market-state.json"
	type entry struct {
		Plugin  string `json:"plugin"`
		Version string `json:"version"`
		Source  string `json:"source"`
		At      int64  `json:"installedAt"`
	}
	state := map[string]entry{}
	if raw, err := os.ReadFile(path); err == nil {
		_ = json.Unmarshal(raw, &state)
	}
	state[plugin.ID] = entry{Plugin: plugin.ID, Version: plugin.Version, Source: plugin.Source, At: time.Now().Unix()}
	encoded, err := json.MarshalIndent(state, "", "  ")
	if err != nil {
		return err
	}
	return writeFileAtomic(path, append(encoded, '\n'))
}
