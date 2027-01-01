package main

import (
	"archive/tar"
	"compress/gzip"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"errors"
	"fmt"
	"hash"
	"io"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"sync/atomic"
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
var relayFeatures = []string{"backup", "restore", "providers", "install", "archive", "ext_import", "market", "history_before", "backends"}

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
