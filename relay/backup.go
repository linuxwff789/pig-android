// Backup and restore of the Termux-side PiG data.
//
// The app never sees the Termux file system: `~/.pig` lives in another app's
// private data dir, and RUN_COMMAND cannot hand a file back. So the relay is
// the file server. A backup is streamed as a gzipped tar cut into base64
// chunks over the same loopback socket the transcript uses; a restore is the
// same protocol in reverse, checksummed, extracted into a staging file first
// and preceded by an automatic backup of what is already there.
//
// Archive layout is relative to the Termux home: `.pig/agent/...`,
// `.pig/state/...`, `.pig/android-ui/...`. That keeps a backup restorable on a
// device whose home path differs, and the extractor refuses anything outside
// `.pig/`.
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
	"hash"
	"io"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"time"
)

const (
	// Small enough that one frame stays far below the socket buffer and the
	// app can write it straight to disk; 48 KiB raw is 64 KiB of base64.
	backupChunkSize = 48 * 1024
	// A restore chunk bigger than this is a protocol error, not a busy phone.
	backupMaxChunk = 4 << 20
	// Refuse absurd archives before they fill /data/data. The compressed size
	// is capped separately: a tiny gzip bomb can expand to hundreds of GB.
	backupMaxBytes = 1 << 30
)

// Total bytes written by one extract, and the number of entries. A theme
// config archive is a few thousand files at most. Variables so a test can
// exercise the budget without writing gigabytes.
var (
	backupMaxExtracted int64 = 2 << 30
	backupMaxEntries         = 200000
)

// relayFeatures lets the app hide a button instead of discovering a missing
// frame with "unknown relay frame".
var relayFeatures = []string{"backup", "restore", "providers", "install", "archive", "ext_import", "market", "history_before"}

var errTransferCancelled = errors.New("transfer cancelled")

// transferState serializes backup/restore: two at once would interleave chunk
// frames with different ids on one connection and both write to ~/.pig.
type transferState struct {
	mu      sync.Mutex
	busy    bool
	cancel  atomic.Bool
	restore *restoreSession
	// importZip is a plugin/package archive upload (relay_ext_import_*), kept
	// apart from restore so a backup cannot collide with a plugin import.
	importZip *importSession
	// connGen is the connection that started this transfer; detach only
	// abandons a transfer it owns.
	connGen uint64
	// Set while the archive is being extracted after the upload finished.
	// applyCancel is checked between entries; applyGen is its owner.
	applyGen    uint64
	applyCancel atomic.Bool
}

type restoreSession struct {
	file    *os.File
	path    string
	size    int64
	written int64
	// id of the relay_restore_begin that opened this staging file. A replay
	// of an older chunk must not be appended to a newer restore.
	id string
	// skipSafetyBackup is set for the second and later archive of an
	// incremental chain. The first archive already stopped the agents and
	// wrote the automatic backup, so repeating that per archive would write
	// one full backup per chain link and restart the pig processes in between.
	skipSafetyBackup bool
}

func (s *session) beginTransfer(id any, errorType string) bool {
	s.mu.Lock()
	gen := s.connGen
	s.mu.Unlock()
	s.transfer.mu.Lock()
	if s.transfer.busy {
		s.transfer.mu.Unlock()
		_ = s.send(frame{
			"type":    errorType,
			"id":      id,
			"message": "another backup or restore is running",
		})
		return false
	}
	s.transfer.busy = true
	s.transfer.connGen = gen
	s.transfer.applyGen = 0
	s.transfer.cancel.Store(false)
	s.transfer.applyCancel.Store(false)
	s.transfer.mu.Unlock()
	return true
}

func (s *session) finishTransfer() {
	s.transfer.mu.Lock()
	s.transfer.busy = false
	s.transfer.restore = nil
	s.transfer.importZip = nil
	s.transfer.connGen = 0
	s.transfer.applyGen = 0
	s.transfer.mu.Unlock()
}

// backupRoot maps a directory (or file) on disk to its archive prefix.
// archive is relative to $HOME; the main ~/.pig root uses an empty prefix so
// its files keep their .pig/... paths unchanged.
type backupRoot struct {
	disk    string
	archive string
	id      string
	relPath string
	isDir   bool
}

// backupFilter decides what goes into an archive and where it comes from.
type backupFilter struct {
	home            string
	agentDir        string
	stateDir        string
	uiDir           string
	includeSessions bool
	includeUI       bool
	rootsList       []backupRoot
}

func (s *session) newBackupFilter(includeSessions, includeUI bool) backupFilter {
	agentDir := filepath.Dir(s.sessionsDir)
	home := s.cwd
	f := backupFilter{
		home:            home,
		agentDir:        agentDir,
		stateDir:        filepath.Join(home, ".pig", "state"),
		uiDir:           s.uiDir,
		includeSessions: includeSessions,
		includeUI:       includeUI,
	}
	// One root: the whole ~/.pig tree. Regenerable and shipped content is
	// skipped below, so a file a user drops next to the config (secrets.yml, a
	// script) is included instead of being silently left out.
	f.rootsList = append(f.rootsList, backupRoot{disk: filepath.Dir(agentDir)})
	// Plugins/packages referenced from settings.json may live outside ~/.pig
	// (a development checkout, ~/opt/...). Snapshot them into the archive under
	// .pig/agent/.external-plugins/<id>/ and restore them to their original
	// place after extraction.
	f.rootsList = append(f.rootsList, externalBackupRoots(home, agentDir)...)
	return f
}

func (f backupFilter) roots() []string {
	out := make([]string, 0, len(f.rootsList))
	for _, root := range f.rootsList {
		out = append(out, root.disk)
	}
	return out
}

func (f backupFilter) externalMeta() []backupExternalRoot {
	var out []backupExternalRoot
	for _, root := range f.rootsList {
		if root.id == "" {
			continue
		}
		out = append(out, backupExternalRoot{ID: root.id, RelPath: root.relPath, Dir: root.isDir})
	}
	return out
}

func (f backupFilter) skipDir(path, name string) bool {
	// Pi's directory-lock protocol keeps `<file>.lock` directories beside the
	// files they guard, and a session view endpoint lives under its own socket
	// directory. Neither is configuration; restoring a stale lock could block
	// pig's next write for up to its lock timeout.
	if strings.HasSuffix(name, ".lock") || name == "view-endpoint" {
		return true
	}
	switch name {
	case "node_modules", "__pycache__", ".git", "crash-output", "backups":
		return true
	case "backup", "cache", "tmp", "docs", "ui-pack-backups":
		// Relay/maker output, caches and the shipped docs are rebuilt from the
		// install; they only make the archive bigger.
		return true
	}
	if !f.includeUI && f.uiDir != "" && path == f.uiDir {
		return true
	}
	// Sessions are the bulk of the archive (tens of MB); a config-only backup
	// must not pay for them.
	if !f.includeSessions && path == filepath.Join(f.agentDir, "sessions") {
		return true
	}
	// Snapshot staging area for plugins outside ~/.pig is rebuilt from their
	// real locations; backing it up again would nest snapshots forever.
	if path == filepath.Join(f.agentDir, ".external-plugins") {
		return true
	}
	return false
}

func (f backupFilter) skipFile(path, name string) bool {
	if strings.HasSuffix(name, ".log") || strings.HasSuffix(name, ".sock") ||
		strings.HasSuffix(name, ".pid") || strings.HasSuffix(name, ".lock") ||
		name == ".DS_Store" {
		return true
	}
	// The pig binary and its ad-hoc backups are installed, not configured.
	if name == "pig" || strings.HasPrefix(name, "pig.bak-") || strings.HasPrefix(name, "pig-") {
		return true
	}
	// Pre-app edit snapshots can contain old API keys and would otherwise be
	// copied into every user backup forever.
	if strings.Contains(name, ".bak-") && strings.HasSuffix(name, "-pre-app") {
		return true
	}
	return false
}

// archiveRel maps a file inside root to its archive path. The main ~/.pig root
// is relative to the home directory; external plugin snapshots get their own
// .pig/agent/.external-plugins/<id>/ prefix.
func (f backupFilter) archiveRel(root backupRoot, path string) string {
	if root.archive != "" {
		rel, err := filepath.Rel(root.disk, path)
		if err != nil {
			return ""
		}
		rel = filepath.ToSlash(rel)
		if rel == "." {
			rel = filepath.Base(path)
		}
		if rel == ".." || strings.HasPrefix(rel, "../") {
			return ""
		}
		return root.archive + "/" + rel
	}
	rel, err := filepath.Rel(f.home, path)
	if err != nil {
		return ""
	}
	rel = filepath.ToSlash(rel)
	if rel == "." || rel == ".." || strings.HasPrefix(rel, "../") {
		return ""
	}
	return rel
}

// walk visits every file that belongs in the archive. Unreadable entries are
// skipped instead of failing the whole backup: one broken session file must
// not make the config unbackupable.
func (f backupFilter) walk(fn func(rel, path string, info os.FileInfo) error) (int, int64, error) {
	entries := 0
	var bytes int64
	for _, root := range f.rootsList {
		if root.disk == "" {
			continue
		}
		info, err := os.Stat(root.disk)
		if err != nil {
			continue
		}
		if !info.IsDir() {
			// A package entry can point at a single file.
			if info.Mode().IsRegular() {
				rel := f.archiveRel(root, root.disk)
				if rel != "" && !f.skipFile(root.disk, info.Name()) {
					entries++
					bytes += info.Size()
					if fn != nil {
						if err := fn(rel, root.disk, info); err != nil {
							return entries, bytes, err
						}
					}
				}
			}
			continue
		}
		err = filepath.WalkDir(root.disk, func(path string, d os.DirEntry, err error) error {
			if err != nil {
				return nil
			}
			if d.IsDir() {
				if path != root.disk && f.skipDir(path, d.Name()) {
					return filepath.SkipDir
				}
				return nil
			}
			// Symlinks could point anywhere; the archive stores plain files.
			if d.Type()&os.ModeSymlink != 0 || !d.Type().IsRegular() {
				return nil
			}
			if f.skipFile(path, d.Name()) {
				return nil
			}
			info, err := d.Info()
			if err != nil {
				return nil
			}
			rel := f.archiveRel(root, path)
			if rel == "" {
				return nil
			}
			entries++
			bytes += info.Size()
			if fn != nil {
				return fn(rel, path, info)
			}
			return nil
		})
		if err != nil {
			return entries, bytes, err
		}
	}
	return entries, bytes, nil
}

// write streams the archive into w (a gzip tar) and returns the file count.
func (f backupFilter) write(w io.Writer) (int, error) {
	gz, err := gzip.NewWriterLevel(w, gzip.BestSpeed)
	if err != nil {
		return 0, err
	}
	tw := tar.NewWriter(gz)
	written := 0
	_, _, err = f.walk(func(rel, path string, info os.FileInfo) error {
		hdr := &tar.Header{
			Name:     rel,
			Mode:     0o600,
			Size:     info.Size(),
			ModTime:  info.ModTime(),
			Typeflag: tar.TypeReg,
			Format:   tar.FormatPAX,
		}
		if err := tw.WriteHeader(hdr); err != nil {
			return err
		}
		src, err := os.Open(path)
		if err != nil {
			// The file vanished between walk and copy (a live session being
			// rewritten): keep the archive usable and move on.
			return nil
		}
		copied, copyErr := io.Copy(tw, io.LimitReader(src, info.Size()))
		_ = src.Close()
		if copyErr != nil {
			return copyErr
		}
		// A session file can shrink between walk and copy (pig rewrites it).
		// The tar header already announced the old size; padding keeps the
		// archive valid instead of failing the whole backup at Close().
		if copied < info.Size() {
			if _, err := io.CopyN(tw, zeroReader{}, info.Size()-copied); err != nil {
				return err
			}
		}
		written++
		return nil
	})
	if err != nil {
		_ = tw.Close()
		_ = gz.Close()
		return written, err
	}
	if err := tw.Close(); err != nil {
		_ = gz.Close()
		return written, err
	}
	return written, gz.Close()
}

// zeroReader pads the shortfall of a file that shrank after its tar header
// was written.
type zeroReader struct{}

func (zeroReader) Read(p []byte) (int, error) {
	for i := range p {
		p[i] = 0
	}
	return len(p), nil
}

// chunkWriter turns the tar stream into `relay_backup_chunk` frames and hashes
// exactly the bytes that were sent, so the app can verify the received file.
type chunkWriter struct {
	send   func(any) error
	id     any
	cancel *atomic.Bool
	buf    []byte
	seq    int
	total  int64
	sha    hash.Hash
}

func newChunkWriter(s *session, id any, cancel *atomic.Bool) *chunkWriter {
	return &chunkWriter{
		send:   s.send,
		id:     id,
		cancel: cancel,
		sha:    sha256.New(),
	}
}

func (w *chunkWriter) Write(p []byte) (int, error) {
	if w.cancel != nil && w.cancel.Load() {
		return 0, errTransferCancelled
	}
	if w.total+int64(len(p)) > backupMaxBytes {
		return 0, fmt.Errorf("backup is larger than %d MiB", backupMaxBytes>>20)
	}
	w.total += int64(len(p))
	_, _ = w.sha.Write(p)
	w.buf = append(w.buf, p...)
	for len(w.buf) >= backupChunkSize {
		if err := w.flush(backupChunkSize); err != nil {
			return 0, err
		}
	}
	return len(p), nil
}

func (w *chunkWriter) Close() error {
	return w.flush(len(w.buf))
}

func (w *chunkWriter) flush(n int) error {
	if n <= 0 {
		return nil
	}
	if n > len(w.buf) {
		n = len(w.buf)
	}
	err := w.send(frame{
		"type": "relay_backup_chunk",
		"id":   w.id,
		"seq":  w.seq,
		"data": base64.StdEncoding.EncodeToString(w.buf[:n]),
	})
	if err != nil {
		return err
	}
	w.seq++
	w.buf = append(w.buf[:0], w.buf[n:]...)
	return nil
}

func (w *chunkWriter) checksum() string {
	return hex.EncodeToString(w.sha.Sum(nil))
}

// startBackup streams an archive in the background; cancel frames stop it.
// backupOptions says what to include and whether the archive may be an
// increment of the previous one.
type backupOptions struct {
	IncludeSessions bool
	IncludeUI       bool
	// Incremental allows an inc archive when Base names the package the
	// previous export produced. Without it, or when Base does not match the
	// relay's own state, a full archive is written instead.
	Incremental bool
	Base        string
	ForceFull   bool
}

func (s *session) startBackup(id any, includeSessions, includeUI bool) {
	s.startBackupWithOptions(id, backupOptions{IncludeSessions: includeSessions, IncludeUI: includeUI})
}

func (s *session) startBackupWithOptions(id any, opts backupOptions) {
	if !s.beginTransfer(id, "relay_backup_error") {
		return
	}
	s.transfer.cancel.Store(false)
	cancel := &s.transfer.cancel
	go func() {
		defer s.finishTransfer()
		s.streamBackup(id, opts, cancel)
	}()
}

func (s *session) streamBackup(id any, opts backupOptions, cancel *atomic.Bool) {
	filter := s.newBackupFilter(opts.IncludeSessions, opts.IncludeUI)
	previous := loadBackupState(filter.home)

	kind := backupKindFull
	base := ""
	var manifest *backupManifest
	var include map[string]bool
	var deleted []string
	if opts.Incremental && !opts.ForceFull && previous != nil &&
		previous.LastPackage != "" && previous.LastPackage == opts.Base {
		manifest, include, deleted = filter.buildManifest(previous.Manifest)
		kind = backupKindInc
		base = previous.LastPackage
	} else {
		// A full archive still records a manifest, so the next run can be an
		// increment without reading every file again.
		manifest, _, _ = filter.buildManifest(nil)
		if previous != nil {
			// A full archive is a new chain root: nothing it does not contain
			// may be treated as deleted.
			deleted = nil
		}
	}

	prefix := "pig-full"
	if kind == backupKindInc {
		prefix = "pig-inc"
	}
	name := backupFileName(prefix)

	entries := 0
	var total int64
	for rel, meta := range manifest.Files {
		if include != nil && !include[rel] {
			continue
		}
		entries++
		total += meta.Size
	}

	_ = s.send(frame{
		"type":    "relay_backup_start",
		"id":      id,
		"name":    name,
		"kind":    kind,
		"base":    base,
		"parent":  base,
		"entries": entries,
		"bytes":   total,
		"deleted": len(deleted),
	})

	meta := backupArchiveMeta{
		Version:  backupManifestVersion,
		Kind:     kind,
		Base:     base,
		Parent:   base,
		Created:  time.Now().Unix(),
		Deleted:  deleted,
		External: filter.externalMeta(),
	}
	w := newChunkWriter(s, id, cancel)
	written, archived, err := filter.writePackage(w, meta, include)
	if err == nil {
		err = w.Close()
	}
	if err != nil {
		message := err.Error()
		cancelled := errors.Is(err, errTransferCancelled)
		if cancelled {
			message = "cancelled"
		}
		_ = s.send(frame{
			"type":      "relay_backup_error",
			"id":        id,
			"message":   message,
			"cancelled": cancelled,
		})
		return
	}
	// A file that vanished between the manifest walk and the package walk is
	// not in the archive. Drop it from the recorded manifest so the next run
	// treats it as new instead of assuming an archived copy exists.
	skipped := 0
	for rel := range manifest.Files {
		if include != nil && !include[rel] {
			continue
		}
		if !archived[rel] {
			delete(manifest.Files, rel)
			skipped++
		}
	}
	if skipped > 0 {
		logf("backup: %d file(s) vanished while archiving; they will be retried", skipped)
	}
	// Only record the new archive after it was written completely: a failed
	// export must leave the previous manifest usable for the next attempt.
	if err := saveBackupState(filter.home, &backupState{LastPackage: name, Manifest: manifest}); err != nil {
		logf("backup: cannot record the incremental state: %v", err)
	}

	has := func(rel string) bool {
		_, err := os.Stat(filepath.Join(filter.home, rel))
		return err == nil
	}
	_ = s.send(frame{
		"type":    "relay_backup_done",
		"id":      id,
		"name":    name,
		"kind":    kind,
		"base":    base,
		"parent":  base,
		"deleted": len(deleted),
		"skipped": skipped,
		"bytes":   w.total,
		"entries": written,
		"sha256":  w.checksum(),
		// Let the app say what the archive actually contains instead of
		// assuming every backup has models/providers.
		"includes": frame{
			"models":    has(".pig/agent/models.json"),
			"providers": has(".pig/agent/custom-endpoints.json"),
			"settings":  has(".pig/agent/settings.json"),
			"auth":      has(".pig/agent/auth.json"),
		},
	})
}

func backupFileName(prefix string) string {
	// Milliseconds keep two backups started in the same second (a manual one
	// racing the scheduled one) from colliding on the WebDAV folder.
	return prefix + "-" + time.Now().Format("20060102-150405.000") + ".tar.gz"
}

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
		a.pig.stop()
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

// allowedExternalRoots decides which external plugin snapshots may be copied
// out of .pig. On an existing install only paths already declared in the
// current settings.json are allowed (an archive cannot add its own target).
// Restoring to a fresh device has no settings yet, so archive entries are
// accepted only when they pass the strict path allow list AND their id matches
// the hash of their own relative path.
func allowedExternalRoots(root string, archiveRoots []backupExternalRoot) []backupExternalRoot {
	if trusted := trustedExternalRoots(root); len(trusted) > 0 {
		return trusted
	}
	seen := map[string]bool{}
	var roots []backupExternalRoot
	for _, ext := range archiveRoots {
		if !validExternalID(ext.ID) || !safeExternalRel(ext.RelPath) {
			continue
		}
		rel := filepath.ToSlash(filepath.Clean(filepath.FromSlash(ext.RelPath)))
		if ext.ID != externalRootID(rel) || seen[rel] {
			continue
		}
		seen[rel] = true
		roots = append(roots, backupExternalRoot{ID: ext.ID, RelPath: rel, Dir: true})
	}
	return roots
}

// openNoFollowWrite opens name for truncating write without following a
// symlink in the final component (eliminates the Lstat/OpenFile TOCTOU).
func openNoFollowWrite(name string) (*os.File, error) {
	fd, err := syscall.Open(name, syscall.O_CREAT|syscall.O_TRUNC|syscall.O_WRONLY|syscall.O_NOFOLLOW, 0o600)
	if err != nil {
		if errors.Is(err, syscall.ELOOP) {
			return nil, fmt.Errorf("refusing to write through symlink %s", name)
		}
		return nil, err
	}
	return os.NewFile(uintptr(fd), name), nil
}

// restoreExternalRoots copies each snapshot back to its original path under
// the home directory. Existing extra files (node_modules, .git) are kept: they
// were not part of the backup and pruning them could destroy a checkout.
// trustedExternalRoots returns the external plugin roots declared in the
// current settings.json, keyed by the same stable id the backup uses. These
// paths come from the local user's own settings, never from archive metadata.
func trustedExternalRoots(home string) []backupExternalRoot {
	homeAbs, err := filepath.Abs(home)
	if err != nil {
		return nil
	}
	agentDir := filepath.Join(homeAbs, ".pig", "agent")
	pigDir := filepath.Join(homeAbs, ".pig")
	seen := map[string]bool{}
	var roots []backupExternalRoot
	for _, entry := range settingsPackages(filepath.Join(agentDir, "settings.json")) {
		resolved := entry
		if !filepath.IsAbs(resolved) {
			resolved = filepath.Join(agentDir, resolved)
		}
		abs, err := filepath.Abs(resolved)
		if err != nil {
			continue
		}
		abs = filepath.Clean(abs)
		if abs == pigDir || strings.HasPrefix(abs, pigDir+string(filepath.Separator)) {
			continue
		}
		if abs == homeAbs || !strings.HasPrefix(abs, homeAbs+string(filepath.Separator)) {
			continue
		}
		if seen[abs] {
			continue
		}
		seen[abs] = true
		rel, err := filepath.Rel(homeAbs, abs)
		if err != nil || !safeExternalRel(rel) {
			continue
		}
		relSlash := filepath.ToSlash(rel)
		roots = append(roots, backupExternalRoot{
			ID:      externalRootID(relSlash),
			RelPath: relSlash,
			Dir:     true,
		})
	}
	return roots
}

// safeExternalRel validates a home-relative external plugin path. It rejects
// escapes, .pig, dotfiles/dot-directories (shell init, ~/.ssh, ~/.termux) and
// common PATH binaries directories.
func safeExternalRel(rel string) bool {
	clean := filepath.Clean(rel)
	if clean == "." || clean == ".." || filepath.IsAbs(clean) || strings.HasPrefix(clean, ".."+string(filepath.Separator)) {
		return false
	}
	parts := strings.Split(filepath.ToSlash(clean), "/")
	if len(parts) == 0 {
		return false
	}
	switch parts[0] {
	case ".pig", "bin", "usr", "etc", "lib", "tmp", "sbin":
		return false
	}
	for _, part := range parts {
		if part == "" || part == "." || part == ".." || strings.HasPrefix(part, ".") {
			return false
		}
	}
	return true
}

func validExternalID(id string) bool {
	if id == "" || id == "." || id == ".." || len(id) > 128 {
		return false
	}
	for _, r := range id {
		if !(r >= 'a' && r <= 'z' || r >= 'A' && r <= 'Z' || r >= '0' && r <= '9' || r == '.' || r == '-' || r == '_') {
			return false
		}
	}
	return true
}

// restoreExternalRoots copies each trusted snapshot back to its original path
// under the home directory. Only roots from trustedExternalRoots are written;
// archive metadata cannot name a destination. Existing extra files
// (node_modules, .git) are kept.
func restoreExternalRoots(root, rootReal string, roots []backupExternalRoot) error {
	for _, ext := range roots {
		if !validExternalID(ext.ID) || ext.RelPath == "" {
			continue
		}
		dest := filepath.Join(root, filepath.FromSlash(ext.RelPath))
		if !safeExternalRel(ext.RelPath) || !strings.HasPrefix(dest, root+string(filepath.Separator)) {
			continue
		}
		snapshot := filepath.Join(root, ".pig", "agent", ".external-plugins", ext.ID)
		info, err := os.Lstat(snapshot)
		if err != nil {
			continue
		}
		if !info.IsDir() {
			if !info.Mode().IsRegular() {
				continue
			}
			// Single-file package entry: the snapshot is named after the file.
			src := snapshot
			if err := ensureRealParent(dest, rootReal); err != nil {
				return err
			}
			if err := os.MkdirAll(filepath.Dir(dest), 0o700); err != nil {
				return err
			}
			if err := copyFileContents(src, dest, root, rootReal); err != nil {
				return err
			}
			continue
		}
		err = filepath.WalkDir(snapshot, func(path string, d os.DirEntry, err error) error {
			if err != nil {
				return nil
			}
			if d.IsDir() {
				return nil
			}
			if !d.Type().IsRegular() {
				return nil
			}
			sub, err := filepath.Rel(snapshot, path)
			if err != nil || sub == ".." || strings.HasPrefix(sub, ".."+string(filepath.Separator)) {
				return nil
			}
			target := filepath.Join(dest, sub)
			if err := ensureRealParent(target, rootReal); err != nil {
				return err
			}
			if err := os.MkdirAll(filepath.Dir(target), 0o700); err != nil {
				return err
			}
			return copyFileContents(path, target, root, rootReal)
		})
		if err != nil {
			return err
		}
	}
	return nil
}

func copyFileContents(src, dest, root, rootReal string) error {
	in, err := os.Open(src)
	if err != nil {
		return err
	}
	defer in.Close()
	if err := ensureRealParent(dest, rootReal); err != nil {
		return err
	}
	if info, err := os.Lstat(dest); err == nil {
		if info.Mode()&os.ModeSymlink != 0 || !info.Mode().IsRegular() {
			return fmt.Errorf("refusing to overwrite non-regular file %s", dest)
		}
	}
	out, err := openNoFollowWrite(dest)
	if err != nil {
		return err
	}
	_, copyErr := io.Copy(out, in)
	closeErr := out.Close()
	if copyErr != nil {
		return copyErr
	}
	return closeErr
}

// externalDeletedDest maps a deleted snapshot path back to the trusted plugin
// file under home so incremental restores remove it from the real directory
// too. Both the id and the relative path are validated against the trusted
// root list.
func externalDeletedDest(root, rootReal, rel string, roots []backupExternalRoot) (string, bool) {
	const prefix = ".pig/agent/.external-plugins/"
	clean := filepath.ToSlash(filepath.Clean(filepath.FromSlash(rel)))
	if !strings.HasPrefix(clean, prefix) {
		return "", false
	}
	rest := strings.TrimPrefix(clean, prefix)
	slash := strings.Index(rest, "/")
	if slash < 0 {
		return "", false
	}
	id, sub := rest[:slash], rest[slash+1:]
	if !validExternalID(id) || sub == "" {
		return "", false
	}
	subClean := filepath.Clean(filepath.FromSlash(sub))
	if subClean == "." || filepath.IsAbs(subClean) || subClean == ".." || strings.HasPrefix(subClean, ".."+string(filepath.Separator)) {
		return "", false
	}
	for _, ext := range roots {
		if ext.ID != id || ext.RelPath == "" || !validExternalID(ext.ID) || !safeExternalRel(ext.RelPath) {
			continue
		}
		base := filepath.Join(root, filepath.FromSlash(ext.RelPath))
		dest := filepath.Join(base, subClean)
		if !strings.HasPrefix(dest, base+string(filepath.Separator)) {
			return "", false
		}
		if !strings.HasPrefix(dest, root+string(filepath.Separator)) {
			return "", false
		}
		if err := ensureRealParent(dest, rootReal); err != nil {
			return "", false
		}
		return dest, true
	}
	return "", false
}

// externalBackupRoots discovers package/plugin directories named in
// settings.json that live outside ~/.pig (a development checkout, a workspace).
func externalBackupRoots(home, agentDir string) []backupRoot {
	pigDir := filepath.Join(home, ".pig")
	homeAbs, err := filepath.Abs(home)
	if err != nil {
		return nil
	}
	seen := map[string]bool{}
	var roots []backupRoot
	for _, entry := range settingsPackages(filepath.Join(agentDir, "settings.json")) {
		resolved := entry
		if !filepath.IsAbs(resolved) {
			resolved = filepath.Join(agentDir, resolved)
		}
		abs, err := filepath.Abs(resolved)
		if err != nil {
			continue
		}
		abs = filepath.Clean(abs)
		if abs == pigDir || strings.HasPrefix(abs, pigDir+string(filepath.Separator)) {
			continue
		}
		if abs == homeAbs || !strings.HasPrefix(abs, homeAbs+string(filepath.Separator)) {
			continue
		}
		if seen[abs] {
			continue
		}
		info, err := os.Stat(abs)
		if err != nil {
			continue
		}
		seen[abs] = true
		rel, err := filepath.Rel(homeAbs, abs)
		if err != nil || rel == "." || rel == ".." || strings.HasPrefix(rel, ".."+string(filepath.Separator)) {
			continue
		}
		relSlash := filepath.ToSlash(rel)
		id := externalRootID(relSlash)
		roots = append(roots, backupRoot{
			disk:    abs,
			archive: ".pig/agent/.external-plugins/" + id,
			id:      id,
			relPath: relSlash,
			isDir:   info.IsDir(),
		})
	}
	return roots
}

func externalRootID(rel string) string {
	base := filepath.Base(rel)
	var clean strings.Builder
	for _, r := range base {
		switch {
		case r >= 'a' && r <= 'z', r >= 'A' && r <= 'Z', r >= '0' && r <= '9', r == '.', r == '-', r == '_':
			clean.WriteRune(r)
		default:
			clean.WriteByte('_')
		}
	}
	name := clean.String()
	if name == "" || name == "." || name == ".." {
		name = "plugin"
	}
	sum := sha256.Sum256([]byte(rel))
	return name + "-" + hex.EncodeToString(sum[:4])
}

func cleanArchiveName(name string) string {
	return strings.TrimPrefix(filepath.ToSlash(name), "./")
}

func safeArchivePath(root, name string) (string, bool) {
	clean := filepath.Clean(filepath.FromSlash(strings.TrimPrefix(name, "./")))
	if clean == "." || clean == string(filepath.Separator) || filepath.IsAbs(clean) {
		return "", false
	}
	if clean == ".." || strings.HasPrefix(clean, ".."+string(filepath.Separator)) {
		return "", false
	}
	// Only PiG's own tree is restorable.
	rel := filepath.ToSlash(clean)
	if rel != ".pig" && !strings.HasPrefix(rel, ".pig/") {
		return "", false
	}
	dest := filepath.Join(root, clean)
	if dest != root && !strings.HasPrefix(dest, root+string(filepath.Separator)) {
		return "", false
	}
	return dest, true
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
