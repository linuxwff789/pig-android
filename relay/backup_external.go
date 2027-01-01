package main

import (
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"
	"syscall"
)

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
