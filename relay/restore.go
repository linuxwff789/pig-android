package main

import (
	"archive/tar"
	"compress/gzip"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"
	"time"
)

// beginRestore opens the staging file. The archive is not extracted until the
// client has finished sending and the checksum matches: a truncated transfer
// must never overwrite live config.
func (s *session) beginRestore(id any, name string, size int64, skipSafetyBackup ...bool) {
	skip := len(skipSafetyBackup) > 0 && skipSafetyBackup[0]
	if !s.beginTransfer(id, "relay_restore_error") {
		return
	}
	fail := func(message string) {
		s.finishTransfer()
		_ = s.send(frame{"type": "relay_restore_error", "id": id, "message": message})
	}
	if size > backupMaxBytes {
		fail("backup is too large")
		return
	}
	dir := filepath.Join(s.cwd, ".pig", "tmp")
	if err := os.MkdirAll(dir, 0o700); err != nil {
		fail("create staging dir: " + err.Error())
		return
	}
	file, err := os.CreateTemp(dir, "restore-*.tar.gz")
	if err != nil {
		fail("create staging file: " + err.Error())
		return
	}
	s.transfer.mu.Lock()
	s.transfer.restore = &restoreSession{
		file:             file,
		path:             file.Name(),
		size:             size,
		id:               fmt.Sprint(id),
		skipSafetyBackup: skip,
	}
	s.transfer.mu.Unlock()
	_ = s.send(frame{
		"type": "relay_restore_ready",
		"id":   id,
		"name": name,
		"max":  backupMaxBytes,
	})
}

// abandonTransfer runs when the client goes away: an export picks up the cancel
// flag at its next write, and a half-uploaded restore is thrown away instead of
// blocking the next transfer forever.
func (s *session) abandonTransfer(gen uint64) {
	s.transfer.mu.Lock()
	// A newer client may already own the transfer; the previous connection's
	// detach must not delete its staging file or clear its busy flag.
	if s.transfer.connGen != gen {
		s.transfer.mu.Unlock()
		return
	}
	s.transfer.cancel.Store(true)
	if s.transfer.applyGen == gen {
		s.transfer.applyCancel.Store(true)
	}
	r := s.transfer.restore
	if r != nil {
		s.transfer.restore = nil
		s.transfer.busy = false
	}
	imp := s.transfer.importZip
	if imp != nil {
		s.transfer.importZip = nil
		s.transfer.busy = false
	}
	s.transfer.mu.Unlock()
	if r != nil {
		_ = r.file.Close()
		_ = os.Remove(r.path)
	}
	if imp != nil {
		_ = imp.file.Close()
		_ = os.Remove(imp.path)
	}
}

func (s *session) currentRestore() *restoreSession {
	s.transfer.mu.Lock()
	defer s.transfer.mu.Unlock()
	return s.transfer.restore
}

func (s *session) abortRestore(id any, message string) {
	s.transfer.mu.Lock()
	r := s.transfer.restore
	s.transfer.restore = nil
	s.transfer.mu.Unlock()
	if r != nil {
		_ = r.file.Close()
		_ = os.Remove(r.path)
	}
	_ = s.send(frame{"type": "relay_restore_error", "id": id, "message": message})
	s.finishTransfer()
}

func (s *session) restoreChunk(id any, data string) {
	r := s.currentRestore()
	if r == nil {
		_ = s.send(frame{"type": "relay_restore_error", "id": id, "message": "no restore in progress"})
		return
	}
	if r.id != fmt.Sprint(id) {
		_ = s.send(frame{"type": "relay_restore_error", "id": id, "message": "chunk belongs to another restore"})
		return
	}
	payload, err := base64.StdEncoding.DecodeString(data)
	if err != nil {
		s.abortRestore(id, "chunk is not base64: "+err.Error())
		return
	}
	if len(payload) > backupMaxChunk {
		s.abortRestore(id, "chunk is too large")
		return
	}
	if r.size > 0 && r.written+int64(len(payload)) > r.size {
		s.abortRestore(id, "chunk exceeds the announced size")
		return
	}
	if r.written+int64(len(payload)) > backupMaxBytes {
		s.abortRestore(id, "backup is too large")
		return
	}
	if _, err := r.file.Write(payload); err != nil {
		s.abortRestore(id, "write staging file: "+err.Error())
		return
	}
	r.written += int64(len(payload))
}

func (s *session) endRestore(id any, wantSha string) {
	r := s.currentRestore()
	if r == nil {
		_ = s.send(frame{"type": "relay_restore_error", "id": id, "message": "no restore in progress"})
		return
	}
	if r.id != fmt.Sprint(id) {
		_ = s.send(frame{"type": "relay_restore_error", "id": id, "message": "end belongs to another restore"})
		return
	}
	if err := r.file.Close(); err != nil {
		s.abortRestore(id, "close staging file: "+err.Error())
		return
	}
	fail := func(message string) {
		s.transfer.mu.Lock()
		s.transfer.restore = nil
		s.transfer.mu.Unlock()
		_ = os.Remove(r.path)
		s.finishTransfer()
		_ = s.send(frame{"type": "relay_restore_error", "id": id, "message": message})
	}
	if r.written == 0 {
		fail("empty archive")
		return
	}
	if r.size > 0 && r.written != r.size {
		fail(fmt.Sprintf("incomplete upload: %d of %d bytes", r.written, r.size))
		return
	}
	// Always require a checksum: without one a truncated/replayed upload is
	// extracted as if it were a valid archive.
	if strings.TrimSpace(wantSha) == "" {
		fail("missing checksum")
		return
	}
	sum, err := fileSHA256(r.path)
	if err != nil {
		fail("hash staging file: " + err.Error())
		return
	}
	if !strings.EqualFold(sum, wantSha) {
		fail("checksum mismatch: the transfer was corrupted")
		return
	}
	s.transfer.mu.Lock()
	s.transfer.restore = nil
	s.transfer.applyGen = s.transfer.connGen
	s.transfer.applyCancel.Store(false)
	s.transfer.mu.Unlock()
	go func() {
		defer s.finishTransfer()
		s.applyRestore(id, r)
	}()
}

// applyRestore makes the automatic safety backup, extracts, then stops every
// pig process: they cache settings/models/auth at startup, so the restored
// files only take effect on a fresh process (the app reconnects right after).
func (s *session) applyRestore(id any, r *restoreSession) {
	// Stop the pigs before touching their files: a live turn keeps appending
	// to sessions/*.jsonl and rewrites settings.json on shutdown, so extracting
	// first produced a mixed transcript or let the exiting process overwrite
	// the restored settings.
	cutoff := time.Now()
	autoPath := ""
	if !r.skipSafetyBackup {
		// First archive of the restore: stop the pigs that cache settings and
		// write the automatic full backup once for the whole chain.
		s.stopAgentsStartedBefore(cutoff)
		if s.transfer.applyCancel.Load() {
			_ = os.Remove(r.path)
			return
		}
		var autoErr error
		autoPath, autoErr = s.writeAutoBackup()
		if s.transfer.applyCancel.Load() {
			_ = os.Remove(r.path)
			_ = os.Remove(autoPath)
			return
		}
		if autoErr != nil {
			_ = os.Remove(r.path)
			_ = s.send(frame{
				"type":    "relay_restore_error",
				"id":      id,
				"message": "automatic backup failed, nothing was changed: " + autoErr.Error(),
			})
			return
		}
	}
	entries, err := extractArchiveCancellable(r.path, s.cwd, s.transfer.applyCancel.Load)
	_ = os.Remove(r.path)
	if err != nil {
		if errors.Is(err, errTransferCancelled) {
			return
		}
		_ = s.send(frame{
			"type":    "relay_restore_error",
			"id":      id,
			"message": "restore failed (automatic backup: " + autoPath + "): " + err.Error(),
		})
		return
	}
	// A backup may carry `packages` entries that point at a development
	// checkout of an extension the relay already manages (typically /plan).
	// Loading both makes pig exit with "Flag --plan conflicts"; fix the file
	// here instead of leaving the app in a reconnect/exit loop.
	removed, warning := sanitizeRestoredSettings(s.cwd)
	if len(removed) > 0 {
		logf("restore: removed conflicting package(s): %s", strings.Join(removed, ", "))
	}
	s.msgMu.Lock()
	s.msgCache = map[string]msgCacheEntry{}
	s.msgMu.Unlock()
	// Anything started after `cutoff` belongs to a client that reconnected
	// while the archive was extracting; leave it alone.
	if !r.skipSafetyBackup {
		s.stopAgentsStartedBefore(cutoff)
	}
	done := frame{
		"type":      "relay_restore_done",
		"id":        id,
		"entries":   entries,
		"bytes":     r.written,
		"backup":    autoPath,
		"increment": r.skipSafetyBackup,
	}
	if len(removed) > 0 {
		done["settingsFixed"] = removed
	}
	if warning != "" {
		done["warning"] = warning
	}
	_ = s.send(done)
}

func (s *session) stopAllAgents() {
	s.stopAgentsStartedBefore(time.Now().Add(time.Hour))
}

// stopAgentsStartedBefore stops every agent spawned before cutoff, leaving
// newer ones (a client that reconnected during a restore) running.
func (s *session) stopAgentsStartedBefore(cutoff time.Time) {
	s.agentMu.Lock()
	stopped := map[*agentProc]bool{}
	for key, a := range s.agents {
		if a.startedAt.Before(cutoff) {
			delete(s.agents, key)
			if s.active == a {
				s.active = nil
			}
			stopped[a] = true
		}
	}
	s.agentMu.Unlock()
	for a := range stopped {
		a.stopProc()
	}
}

func (s *session) writeAutoBackup() (string, error) {
	dir := filepath.Join(s.cwd, ".pig", "backups")
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return "", err
	}
	path := filepath.Join(dir, backupFileName("pig-auto-before-restore"))
	file, err := os.Create(path)
	if err != nil {
		return "", err
	}
	filter := s.newBackupFilter(true, true)
	if _, err := filter.write(file); err != nil {
		_ = file.Close()
		_ = os.Remove(path)
		return "", err
	}
	if err := file.Close(); err != nil {
		_ = os.Remove(path)
		return "", err
	}
	return path, nil
}

func fileSHA256(path string) (string, error) {
	file, err := os.Open(path)
	if err != nil {
		return "", err
	}
	defer file.Close()
	h := sha256.New()
	if _, err := io.Copy(h, file); err != nil {
		return "", err
	}
	return hex.EncodeToString(h.Sum(nil)), nil
}

// extractArchive reads a gzipped tar and writes it under home. Entries outside
// `.pig/`, absolute names and traversal (`..`) are ignored. Symlinks, devices
// and hardlinks are never created: an archive is untrusted input even when the
// token says it comes from the app.
func extractArchive(path, home string) (int, error) {
	return extractArchiveCancellable(path, home, nil)
}

// ensures the nearest existing ancestor of path resolves inside rootReal.
func ensureRealParent(path, rootReal string) error {
	dir := filepath.Dir(path)
	for {
		if _, err := os.Lstat(dir); err == nil {
			break
		}
		parent := filepath.Dir(dir)
		if parent == dir {
			break
		}
		dir = parent
	}
	real, err := filepath.EvalSymlinks(dir)
	if err != nil {
		return err
	}
	rel, err := filepath.Rel(rootReal, real)
	if err != nil || rel == ".." || strings.HasPrefix(rel, ".."+string(os.PathSeparator)) {
		return fmt.Errorf("archive path escapes through a symlink: %s", path)
	}
	return nil
}

func extractArchiveCancellable(path, home string, cancelled func() bool) (int, error) {
	file, err := os.Open(path)
	if err != nil {
		return 0, err
	}
	defer file.Close()
	gz, err := gzip.NewReader(file)
	if err != nil {
		return 0, fmt.Errorf("not a gzip archive: %w", err)
	}
	defer gz.Close()
	tr := tar.NewReader(gz)
	root := filepath.Clean(home)
	rootReal, err := filepath.EvalSymlinks(root)
	if err != nil {
		rootReal = root
	}
	entries := 0
	var extracted int64
	var deleted []string
	var archiveRoots []backupExternalRoot
	for {
		if cancelled != nil && cancelled() {
			return entries, errTransferCancelled
		}
		hdr, err := tr.Next()
		if err == io.EOF {
			break
		}
		if err != nil {
			return entries, err
		}
		name, ok := safeArchivePath(root, hdr.Name)
		if !ok {
			continue
		}
		switch hdr.Typeflag {
		case tar.TypeDir:
			if entries >= backupMaxEntries {
				return entries, fmt.Errorf("archive has more than %d entries", backupMaxEntries)
			}
			// A pre-existing symlink under ~/.pig must not redirect extraction
			// outside the home tree (the textual prefix check cannot see it).
			if err := ensureRealParent(filepath.Join(name, "x"), rootReal); err != nil {
				return entries, err
			}
			if err := os.MkdirAll(name, 0o700); err != nil {
				return entries, err
			}
			entries++
		case tar.TypeReg, tar.TypeRegA:
			if hdr.Size < 0 || hdr.Size > backupMaxBytes {
				continue
			}
			// Incremental metadata is read and applied, never written under
			// ~/.pig: it lists the files this archive removed.
			if filepath.ToSlash(cleanArchiveName(hdr.Name)) == backupMetaEntry {
				if hdr.Size > backupMetaMaxBytes {
					return entries, fmt.Errorf("backup metadata is too large")
				}
				data, readErr := io.ReadAll(io.LimitReader(tr, hdr.Size))
				if readErr == nil {
					var meta backupArchiveMeta
					if json.Unmarshal(data, &meta) == nil {
						deleted = append(deleted, meta.Deleted...)
						archiveRoots = append(archiveRoots, meta.External...)
					}
				}
				continue
			}
			if entries >= backupMaxEntries {
				return entries, fmt.Errorf("archive has more than %d entries", backupMaxEntries)
			}
			// The compressed file is capped, but gzip can expand ~1000x.
			// Without this a tiny archive fills /data/data and bricks Termux.
			if extracted+hdr.Size > backupMaxExtracted {
				return entries, fmt.Errorf("archive expands past %d bytes", int64(backupMaxExtracted))
			}
			extracted += hdr.Size
			if err := ensureRealParent(name, rootReal); err != nil {
				return entries, err
			}
			if err := os.MkdirAll(filepath.Dir(name), 0o700); err != nil {
				return entries, err
			}
			if info, err := os.Lstat(name); err == nil && info.Mode()&os.ModeSymlink != 0 {
				return entries, fmt.Errorf("refusing to write through symlink %s", name)
			}
			out, err := openNoFollowWrite(name)
			if err != nil {
				return entries, err
			}
			_, copyErr := io.CopyN(out, tr, hdr.Size)
			closeErr := out.Close()
			if copyErr != nil {
				return entries, copyErr
			}
			if closeErr != nil {
				return entries, closeErr
			}
			entries++
		default:
			// Symlinks/hardlinks/fifos have no business in a config backup.
			continue
		}
	}
	// Removals go last: an archive that also adds a file at the same path (a
	// rename is delete + create) must not delete the new copy.
	roots := allowedExternalRoots(root, archiveRoots)
	for _, rel := range deleted {
		// A deleted external-plugin file also has to disappear from the
		// restored plugin directory, not only from its snapshot.
		if extDest, okExt := externalDeletedDest(root, rootReal, rel, roots); okExt {
			if info, err := os.Lstat(extDest); err == nil && info.Mode().IsRegular() {
				_ = os.Remove(extDest)
			}
		}
		dest, ok := safeArchivePath(root, rel)
		if !ok {
			continue
		}
		if info, err := os.Lstat(dest); err == nil && info.Mode().IsRegular() {
			_ = os.Remove(dest)
		}
	}
	// External plugins were snapshotted under ~/.pig/agent/.external-plugins;
	// put them back where the pre-restore settings say they belong.
	if err := restoreExternalRoots(root, rootReal, roots); err != nil {
		return entries, err
	}
	return entries, nil
}

// sanitizeRestoredSettings drops package entries that would load a second copy
// of an extension the relay itself installs. A backup taken on a development
// machine often has `packages` pointing at a checkout (`.../extensions/plan`);
// after a restore the embedded copy is registered too, and pig exits with
// `Flag "--plan" conflicts with ...`. Keeping the embedded copy is the better
// fix: the relay updates it with the app, while the checkout goes stale.
func sanitizeRestoredSettings(home string) (removed []string, warning string) {
	agentDir := filepath.Join(home, ".pig", "agent")
	// Only touch the file when at least one relay-managed extension copy is
	// present; without it, a single checkout entry is perfectly valid.
	embeddedNames := make([]string, 0, 2)
	for _, name := range []string{embeddedPlanName, embeddedSubagentName} {
		if _, err := os.Stat(filepath.Join(agentDir, "extensions", name, ".embedded-hash")); err == nil {
			embeddedNames = append(embeddedNames, name)
		}
	}
	if len(embeddedNames) == 0 {
		return nil, ""
	}
	settingsPath := filepath.Join(agentDir, "settings.json")
	err := withFileLock(settingsPath, func() error {
		root, err := readJSONObjectFile(settingsPath)
		if err != nil || len(root) == 0 {
			return nil
		}
		raw, ok := root["packages"].([]any)
		if !ok {
			return nil
		}
		kept := make([]any, 0, len(raw))
		hasEmbedded := map[string]bool{}
		managed := map[string]bool{}
		for _, name := range embeddedNames {
			managed[name] = true
		}
		for _, item := range raw {
			entry, _ := item.(string)
			entry = strings.TrimSpace(entry)
			if entry == "" {
				continue
			}
			resolved := entry
			if !filepath.IsAbs(resolved) {
				resolved = filepath.Join(agentDir, resolved)
			}
			resolved = filepath.Clean(resolved)
			base := filepath.Base(resolved)
			if managed[base] {
				if resolved == filepath.Join(agentDir, "extensions", base) {
					hasEmbedded[base] = true
				} else {
					removed = append(removed, entry)
					continue
				}
			}
			kept = append(kept, item)
		}
		if len(removed) == 0 {
			return nil
		}
		for _, name := range embeddedNames {
			if !hasEmbedded[name] {
				kept = append(kept, "extensions/"+name)
			}
		}
		root["packages"] = kept
		return writeJSONAtomic(settingsPath, root)
	})
	if err != nil {
		return removed, "已恢复，但清理冲突的内嵌扩展失败: " + err.Error()
	}
	return removed, ""
}
