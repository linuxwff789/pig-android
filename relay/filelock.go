package main

import (
	"fmt"
	"os"
	"path/filepath"
	"time"
)

// PiG coordinates auth.json, settings.json, trust.json and the model-catalog
// cache with Pi's directory-lock protocol: a lock is a directory named
// "<file>.lock" beside the file, created with mkdir, and its mtime is a
// heartbeat. A lock whose mtime is older than 10 seconds counts as abandoned
// (the process that held it crashed). This file implements the same protocol
// so relay writes do not race a running pig (0.8+ writes the same files
// through it, and an earlier relay's unlocked temp+rename could silently
// discard pig's OAuth refresh or a setting change).
const (
	fileLockStale   = 10 * time.Second
	fileLockWait    = 10 * time.Second
	fileLockPoll    = 20 * time.Millisecond
	fileLockRefresh = 2 * time.Second
)

// fileTarget resolves a symlink to its real file, as Pi does for auth.json:
// the lock has to guard the bytes that are written through the link.
func fileTarget(path string) string {
	if resolved, err := filepath.EvalSymlinks(path); err == nil && resolved != "" {
		return resolved
	}
	return path
}

// acquireFileLock takes "<path>.lock" and returns a release function.
func acquireFileLock(path string, wait time.Duration) (func(), error) {
	target := fileTarget(path)
	lock := target + ".lock"
	// No MkdirAll here: a missing parent is an error for the caller (as it was
	// before file locking existed); callers create directories through their
	// own write path.
	deadline := time.Now().Add(wait)
	lockToken := fmt.Sprintf("%d-%d", os.Getpid(), time.Now().UnixNano())
	for {
		err := os.Mkdir(lock, 0o755)
		if err == nil {
			now := time.Now()
			_ = os.Chtimes(lock, now, now)
			stop := make(chan struct{})
			done := make(chan struct{})
			go func() {
				defer close(done)
				ticker := time.NewTicker(fileLockRefresh)
				defer ticker.Stop()
				for {
					select {
					case <-stop:
						return
					case now := <-ticker.C:
						_ = os.Chtimes(lock, now, now)
					}
				}
			}()
			owner := filepath.Join(lock, "owner")
			_ = os.WriteFile(owner, []byte(lockToken), 0o600)
			released := false
			release := func() {
				if released {
					return
				}
				released = true
				close(stop)
				<-done
				if raw, err := os.ReadFile(owner); err == nil && string(raw) == lockToken {
					_ = os.RemoveAll(lock)
				}
			}
			return release, nil
		}
		if !os.IsExist(err) {
			return nil, err
		}
		info, statErr := os.Lstat(lock)
		if statErr == nil && info.IsDir() && time.Since(info.ModTime()) > fileLockStale {
			// Abandoned lock (a killed pig/relay, or an old relay). Only
			// remove a directory: a regular file or symlink may belong to an
			// even older PiG or to something else and is never guessed at.
			if rmErr := os.RemoveAll(lock); rmErr != nil {
				// Lost the race with another reaper; retry the loop.
				continue
			}
			continue
		}
		if time.Now().After(deadline) {
			return nil, fmt.Errorf("%s is locked by another process", target)
		}
		time.Sleep(fileLockPoll)
	}
}

// withFileLock runs fn while holding Pi's directory lock for path.
func withFileLock(path string, fn func() error) error {
	release, err := acquireFileLock(path, fileLockWait)
	if err != nil {
		return err
	}
	defer release()
	return fn()
}
