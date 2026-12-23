// Embedded extensions ship inside the relay binary, so installing or updating
// the relay also installs the extension it belongs to. On first start the
// sources are written under <agent>/extensions/ and registered with
// `pig install`; a user-configured extension of the same name always wins.
package main

import (
	"context"
	"crypto/sha256"
	"embed"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io/fs"
	"os"
	"os/exec"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"time"
)

//go:embed embedded/plan/*
var embeddedPlan embed.FS

//go:embed embedded/subagent/*
var embeddedSubagent embed.FS

const (
	embeddedPlanDir     = "embedded/plan"
	embeddedSubagentDir = "embedded/subagent"
	// pig matches an extension's directory name against its registered
	// identity, so the extracted copy has to use the source directory name.
	embeddedPlanName     = "plan"
	embeddedSubagentName = "subagent"
	embeddedPlanHash     = ".embedded-hash"
	embeddedInstallTO    = 5 * time.Minute
)

// installEmbeddedExtensions writes and registers the extensions the relay
// carries. It runs once per relay start, in the background; startAgent waits on
// session.extReady so the first pig already sees the extension.
func (s *session) installEmbeddedExtensions() {
	defer close(s.extReady)

	agentDir := filepath.Dir(s.settingsPath)
	// The pigkit module first: the app's own buttons (`ext:` actions in the UI
	// pack) call its commands, and a backend without it silently answers with
	// built-ins only. Its `packages` entries are written before plan reads them.
	s.installEmbeddedPigkit(agentDir)
	s.installEmbeddedExtension(agentDir, embeddedPlanName, embeddedPlan, embeddedPlanDir)
	s.installEmbeddedExtension(agentDir, embeddedSubagentName, embeddedSubagent, embeddedSubagentDir)
}

// installEmbeddedPlan writes the plan extension the relay carries into
// <agent>/extensions/plan and registers it with `pig install`.
func (s *session) installEmbeddedPlan(agentDir string) {
	s.installEmbeddedExtension(agentDir, embeddedPlanName, embeddedPlan, embeddedPlanDir)
}

// installEmbeddedSubagent writes the subagent extension the relay carries into
// <agent>/extensions/subagent and registers it with `pig install`.
func (s *session) installEmbeddedSubagent(agentDir string) {
	s.installEmbeddedExtension(agentDir, embeddedSubagentName, embeddedSubagent, embeddedSubagentDir)
}

// installEmbeddedExtension syncs one embedded extension into
// <agent>/extensions/<name> and registers it with `pig install`. A copy the
// user configured, or a directory without the relay's marker, always wins.
func (s *session) installEmbeddedExtension(agentDir, name string, fsys fs.FS, embedDir string) {
	if indexOf(s.readStash(), "auto:extensions:"+name) >= 0 {
		// The user disabled it in the app; re-extracting would silently undo
		// that on the next relay start.
		logf("embedded %s extension disabled by the user; skipping", name)
		return
	}
	entries := settingsPackages(s.settingsPath)
	target := filepath.Join(agentDir, "extensions", name)

	// A copy the user configured (this repo's checkout, a package, a
	// hand-written copy) must not be loaded twice: same commands, same widget
	// key. Leave it alone.
	if other := configuredExtensionElsewhere(entries, name, target, agentDir); other != "" {
		logf("%s extension already configured at %s; embedded copy skipped", name, other)
		return
	}
	// The folder is pig's; only manage it when it is ours (the marker) or when
	// nobody put anything there.
	if _, err := os.Stat(target); err == nil {
		if _, markerErr := os.Stat(filepath.Join(target, embeddedPlanHash)); markerErr != nil {
			logf("%s exists and was not written by the relay; leaving it alone", target)
			return
		}
	}

	hash, err := extractEmbeddedExtension(target, fsys, embedDir, embeddedPlanHash)
	if err != nil {
		logf("embedded %s extension: %v", name, err)
		return
	}
	for _, entry := range entries {
		resolved := entry
		if !filepath.IsAbs(resolved) {
			resolved = filepath.Join(agentDir, resolved)
		}
		if filepath.Clean(resolved) == filepath.Clean(target) {
			return
		}
	}
	if err := runPigInstall(s.pigBin, target); err != nil {
		logf("embedded %s extension not registered: %v", name, err)
		logf("hint: Go extensions are built with the system Go toolchain (Termux: pkg install golang); the relay retries on its next start")
		return
	}
	logf("embedded %s extension installed at %s (%s)", name, target, hash[:8])
}

// configuredExtensionElsewhere reports the package entry that already provides
// a copy of the named extension, if any. The entry the relay manages itself
// does not count.
func configuredExtensionElsewhere(entries []string, name, target, agentDir string) string {
	for _, entry := range entries {
		resolved := entry
		if !filepath.IsAbs(resolved) {
			resolved = filepath.Join(agentDir, resolved)
		}
		if filepath.Clean(resolved) == filepath.Clean(target) {
			continue
		}
		if filepath.Base(filepath.Clean(entry)) == name {
			return entry
		}
	}
	return ""
}

// configuredPlanElsewhere reports the package entry that already provides a plan
// extension, if any. The entry the relay manages itself does not count.
func configuredPlanElsewhere(entries []string, target, agentDir string) string {
	return configuredExtensionElsewhere(entries, embeddedPlanName, target, agentDir)
}

// extractEmbeddedPlan syncs the embedded sources into target and returns their
// hash. Files are rewritten only when the content changed, and files an older
// relay left behind are removed, so pig's build cache is not invalidated for
// nothing and a removed file cannot linger.
func extractEmbeddedPlan(target string) (string, error) {
	return extractEmbeddedExtension(target, embeddedPlan, embeddedPlanDir, embeddedPlanHash)
}

// extractEmbeddedExtension syncs one embedded file set into target and returns
// its hash.
func extractEmbeddedExtension(target string, fsys fs.FS, embedDir, marker string) (string, error) {
	files, hash, err := embeddedExtensionFiles(fsys, embedDir)
	if err != nil {
		return "", err
	}
	// Compare the files, not just the marker: a truncated copy or a file a newer
	// relay removed is repaired on the next start instead of failing the build.
	if treeMatches(target, files, marker) {
		_ = os.WriteFile(filepath.Join(target, marker), []byte(hash+"\n"), 0o644)
		return hash, nil
	}
	if err := os.MkdirAll(target, 0o755); err != nil {
		return "", err
	}
	// Write the marker before the payload: if the relay is killed mid-sync, the
	// next start must still treat the directory as relay-managed and repair it
	// instead of mistaking it for a user checkout and skipping it forever.
	if err := os.WriteFile(filepath.Join(target, marker), []byte(hash+"\n"), 0o644); err != nil {
		return "", err
	}
	pruneTree(target, files, marker)
	names := make([]string, 0, len(files))
	for name := range files {
		names = append(names, name)
	}
	sort.Strings(names)
	for _, name := range names {
		path := filepath.Join(target, name)
		if current, err := os.ReadFile(path); err == nil && string(current) == string(files[name]) {
			continue
		}
		if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
			return "", err
		}
		if err := os.WriteFile(path, files[name], 0o644); err != nil {
			return "", err
		}
	}
	return hash, nil
}

// wantedDirs lists every directory a file set needs. A stray directory (even
// empty) is not part of the embedded tree and must be pruned.
func wantedDirs(files map[string][]byte) map[string]bool {
	out := map[string]bool{}
	for name := range files {
		dir := filepath.ToSlash(filepath.Dir(name))
		for dir != "." && dir != "" {
			out[dir] = true
			dir = filepath.ToSlash(filepath.Dir(dir))
		}
	}
	return out
}

// pruneTree removes files and directories that are not in files. The marker is
// left alone.
func pruneTree(target string, files map[string][]byte, marker string) {
	dirs := wantedDirs(files)
	_ = filepath.WalkDir(target, func(path string, entry fs.DirEntry, err error) error {
		if err != nil {
			return nil
		}
		rel, relErr := filepath.Rel(target, path)
		if relErr != nil {
			return nil
		}
		rel = filepath.ToSlash(rel)
		if rel == "." {
			return nil
		}
		if entry.IsDir() {
			if !dirs[rel] {
				_ = os.RemoveAll(path)
				return filepath.SkipDir
			}
			return nil
		}
		if rel == marker {
			return nil
		}
		if _, ok := files[rel]; !ok {
			_ = os.Remove(path)
		}
		return nil
	})
}

// treeMatches reports whether target holds exactly files (and no extra files
// or directories), ignoring marker.
func treeMatches(target string, files map[string][]byte, marker string) bool {
	dirs := wantedDirs(files)
	seen := 0
	bad := errors.New("mismatch")
	err := filepath.WalkDir(target, func(path string, entry fs.DirEntry, err error) error {
		if err != nil {
			return bad
		}
		rel, relErr := filepath.Rel(target, path)
		if relErr != nil {
			return bad
		}
		rel = filepath.ToSlash(rel)
		if rel == "." {
			return nil
		}
		if entry.IsDir() {
			if !dirs[rel] {
				return bad
			}
			return nil
		}
		if rel == marker {
			return nil
		}
		want, ok := files[rel]
		if !ok {
			return bad
		}
		got, readErr := os.ReadFile(path)
		if readErr != nil || string(got) != string(want) {
			return bad
		}
		seen++
		return nil
	})
	return err == nil && seen == len(files)
}

// embeddedPlanMatches reports whether target already holds exactly the embedded
// plan file set.
func embeddedPlanMatches(target string, files map[string][]byte) bool {
	return treeMatches(target, files, embeddedPlanHash)
}

// embeddedPlanFiles returns the extracted file set (name -> content, .txt
// suffix dropped) and a hash over the whole set.
func embeddedPlanFiles() (map[string][]byte, string, error) {
	return embeddedExtensionFiles(embeddedPlan, embeddedPlanDir)
}

// embeddedSubagentFiles returns the extracted subagent file set and hash.
func embeddedSubagentFiles() (map[string][]byte, string, error) {
	return embeddedExtensionFiles(embeddedSubagent, embeddedSubagentDir)
}

// embeddedExtensionFiles returns the extracted file set (name -> content,
// .txt suffix dropped) and a hash over the whole set.
func embeddedExtensionFiles(fsys fs.FS, embedDir string) (map[string][]byte, string, error) {
	files := make(map[string][]byte)
	names := make([]string, 0)
	contents := make(map[string][]byte)
	err := fs.WalkDir(fsys, embedDir, func(path string, entry fs.DirEntry, walkErr error) error {
		if walkErr != nil {
			return walkErr
		}
		if entry.IsDir() {
			return nil
		}
		rel, err := filepath.Rel(embedDir, path)
		if err != nil {
			return err
		}
		data, err := fs.ReadFile(fsys, path)
		if err != nil {
			return err
		}
		name := strings.TrimSuffix(filepath.ToSlash(rel), ".txt")
		files[name] = data
		return nil
	})
	if err != nil {
		return nil, "", err
	}
	for name := range files {
		names = append(names, name)
		contents[name] = files[name]
	}
	sort.Strings(names)
	sum := sha256.New()
	for _, name := range names {
		fmt.Fprintf(sum, "%s\x00", name)
		sum.Write(contents[name])
	}
	return files, hex.EncodeToString(sum.Sum(nil)), nil
}

// settingsPackages reads the `packages` list of the global settings file.
func settingsPackages(path string) []string {
	data, err := os.ReadFile(path)
	if err != nil {
		return nil
	}
	var settings struct {
		Packages []string `json:"packages"`
	}
	if json.Unmarshal(data, &settings) != nil {
		return nil
	}
	out := make([]string, 0, len(settings.Packages))
	for _, entry := range settings.Packages {
		if entry = strings.TrimSpace(entry); entry != "" {
			out = append(out, entry)
		}
	}
	return out
}

// runPigInstall registers the extracted extension with pig. It also builds it,
// so a broken copy is reported here instead of failing the next session.
func runPigInstall(pigBin, dir string) error {
	// A pig install that hangs (missing Go toolchain, a lock held by another
	// build) used to block extReady forever: the relay never answered a prompt.
	ctx, cancel := context.WithTimeout(context.Background(), embeddedInstallTO)
	defer cancel()
	cmd := exec.CommandContext(ctx, pigBin, "install", dir)
	cmd.Dir = filepath.Dir(dir)
	out := &cappedBuffer{limit: 64 << 10}
	cmd.Stdout = out
	cmd.Stderr = out
	err := cmd.Run()
	if ctx.Err() == context.DeadlineExceeded {
		return fmt.Errorf("pig install timed out after %s", embeddedInstallTO)
	}
	if err != nil {
		return fmt.Errorf("%v: %s", err, strings.TrimSpace(out.buf.String()))
	}
	return nil
}

// logf writes a relay line to stderr *and* hands it to the connected app. The
// user only ever sees the app, and "the relay said why" is the difference
// between an actionable error and a spinner.
func logf(format string, args ...any) {
	message := fmt.Sprintf(format, args...)
	fmt.Fprintf(os.Stderr, "pig-relay: %s\n", message)
	relayLogMu.RLock()
	sink := relayLogSink
	relayLogMu.RUnlock()
	if sink != nil {
		sink("relay", logLevel(message), message)
	}
}

// relayLogSink is set once, by the single session created in main. Lines
// logged before that (or after it is gone) only reach stderr. The mutex also
// keeps tests that create several sessions race-free.
var (
	relayLogMu   sync.RWMutex
	relayLogSink func(source, level, message string)
)

func setRelayLogSink(fn func(source, level, message string)) {
	relayLogMu.Lock()
	relayLogSink = fn
	relayLogMu.Unlock()
}
