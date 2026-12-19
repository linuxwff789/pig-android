package main

import (
	"os"
	"path/filepath"
	"sync"
	"testing"
	"time"
)

func TestWithFileLockSerializesAndReleases(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "settings.json")
	if err := os.WriteFile(path, []byte("{}\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	var mu sync.Mutex
	counter := 0
	var wg sync.WaitGroup
	for i := 0; i < 8; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			err := withFileLock(path, func() error {
				mu.Lock()
				value := counter
				time.Sleep(time.Millisecond)
				counter = value + 1
				mu.Unlock()
				return nil
			})
			if err != nil {
				t.Errorf("withFileLock: %v", err)
			}
		}()
	}
	wg.Wait()
	if counter != 8 {
		t.Fatalf("critical section not serialized: counter=%d", counter)
	}
	if _, err := os.Stat(path + ".lock"); !os.IsNotExist(err) {
		t.Fatalf("lock directory left behind: %v", err)
	}
}

func TestFileLockReclaimsStaleDirectory(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "settings.json")
	lock := path + ".lock"
	if err := os.Mkdir(lock, 0o755); err != nil {
		t.Fatal(err)
	}
	old := time.Now().Add(-time.Minute)
	if err := os.Chtimes(lock, old, old); err != nil {
		t.Fatal(err)
	}
	ran := false
	if err := withFileLock(path, func() error {
		ran = true
		return nil
	}); err != nil {
		t.Fatalf("stale lock not reclaimed: %v", err)
	}
	if !ran {
		t.Fatal("critical section did not run")
	}
}

func TestFileLockWaitsForFreshDirectory(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "settings.json")
	lock := path + ".lock"
	if err := os.Mkdir(lock, 0o755); err != nil {
		t.Fatal(err)
	}
	defer os.Remove(lock)
	if _, err := acquireFileLock(path, 80*time.Millisecond); err == nil {
		t.Fatal("fresh lock was stolen")
	}
}

func TestFileLockFollowsSymlink(t *testing.T) {
	dir := t.TempDir()
	real := filepath.Join(dir, "real-auth.json")
	if err := os.WriteFile(real, []byte("{}\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	link := filepath.Join(dir, "auth.json")
	if err := os.Symlink(real, link); err != nil {
		t.Fatal(err)
	}
	err := withFileLock(link, func() error {
		if info, err := os.Stat(real + ".lock"); err != nil || !info.IsDir() {
			t.Fatalf("lock not beside real file: %v", err)
		}
		if _, err := os.Lstat(link + ".lock"); !os.IsNotExist(err) {
			t.Fatalf("lock created beside symlink: %v", err)
		}
		return nil
	})
	if err != nil {
		t.Fatal(err)
	}
}

func TestHandleSettingsReportsEffectiveCacheWarmingDefault(t *testing.T) {
	s, m := memSession(t)
	if err := os.MkdirAll(filepath.Dir(s.settingsPath), 0o700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(s.settingsPath, []byte("{}\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	handleSettings(s, "r", nil)
	frame := m.frames(t)[0]
	settings, _ := frame["settings"].(map[string]interface{})
	if settings["cacheWarming"] != "idle" {
		t.Fatalf("effective cacheWarming default missing: %#v", settings)
	}
	root, _ := readSettingsFile(s.settingsPath)
	if _, ok := root["cacheWarming"]; ok {
		t.Fatalf("reading settings persisted the default: %#v", root)
	}
}
