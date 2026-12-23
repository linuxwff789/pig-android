package main

import (
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"os"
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

	client := &http.Client{Timeout: marketFetchTimeout}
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
		logf("market: installing %s (%s) from %s", plugin.Name, plugin.Version, plugin.Source)
		out, err := runPigImportCommand(s.pigBin, s.cwd, extImportURLTimeout, "install", plugin.Source)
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
