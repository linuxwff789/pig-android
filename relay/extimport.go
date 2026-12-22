package main

import (
	"archive/zip"
	"context"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"time"
)

// Plugin/package import over the relay: the app can send a ZIP (from a file
// picker or packed from a folder tree) or a source link (git:/npm:/https/...).
// The relay unpacks it into pig's own tree and runs `pig install`, so build
// failures come back to the app instead of poisoning the next start.
const (
	extImportZipMaxBytes     int64 = 128 << 20
	extImportZipMaxChunk     int64 = backupMaxChunk
	extImportZipMaxFile      int64 = 64 << 20
	extImportZipMaxExtracted int64 = 512 << 20
	extImportMaxEntries            = 20000
	extImportURLTimeout            = 10 * time.Minute
	extImportDefaultTimeout        = 5 * time.Minute
	extImportErrType               = "relay_ext_import_error"
)

type importSession struct {
	file    *os.File
	path    string
	size    int64
	written int64
	id      string
	name    string
}

type importedPlugin struct {
	Kind    string `json:"kind"`
	Name    string `json:"name"`
	Path    string `json:"path,omitempty"`
	Source  string `json:"source,omitempty"`
	Message string `json:"message,omitempty"`
}

func (s *session) currentImport() *importSession {
	s.transfer.mu.Lock()
	defer s.transfer.mu.Unlock()
	return s.transfer.importZip
}

func (s *session) abortImport(id any, message string) {
	s.transfer.mu.Lock()
	imp := s.transfer.importZip
	s.transfer.importZip = nil
	s.transfer.mu.Unlock()
	if imp != nil {
		_ = imp.file.Close()
		_ = os.Remove(imp.path)
	}
	_ = s.send(frame{"type": extImportErrType, "id": id, "message": message})
	s.finishTransfer()
}

func (s *session) beginExtensionImport(id any, name string, size int64) {
	if !s.beginTransfer(id, extImportErrType) {
		return
	}
	fail := func(message string) {
		s.finishTransfer()
		_ = s.send(frame{"type": extImportErrType, "id": id, "message": message})
	}
	if size > extImportZipMaxBytes {
		fail(fmt.Sprintf("插件压缩包过大（上限 %d MB）", extImportZipMaxBytes>>20))
		return
	}
	dir := filepath.Join(s.cwd, ".pig", "tmp")
	if err := os.MkdirAll(dir, 0o700); err != nil {
		fail("create staging dir: " + err.Error())
		return
	}
	file, err := os.CreateTemp(dir, "ext-import-*.zip")
	if err != nil {
		fail("create staging file: " + err.Error())
		return
	}
	s.transfer.mu.Lock()
	s.transfer.importZip = &importSession{
		file: file,
		path: file.Name(),
		size: size,
		id:   fmt.Sprint(id),
		name: name,
	}
	s.transfer.mu.Unlock()
	_ = s.send(frame{
		"type": "relay_ext_import_ready",
		"id":   id,
		"name": name,
		"max":  extImportZipMaxBytes,
	})
}

func (s *session) extensionImportChunk(id any, data string) {
	imp := s.currentImport()
	if imp == nil {
		_ = s.send(frame{"type": extImportErrType, "id": id, "message": "no plugin import in progress"})
		return
	}
	if imp.id != fmt.Sprint(id) {
		_ = s.send(frame{"type": extImportErrType, "id": id, "message": "chunk belongs to another import"})
		return
	}
	payload, err := base64.StdEncoding.DecodeString(data)
	if err != nil {
		s.abortImport(id, "chunk is not base64: "+err.Error())
		return
	}
	if int64(len(payload)) > extImportZipMaxChunk {
		s.abortImport(id, "chunk is too large")
		return
	}
	if imp.size > 0 && imp.written+int64(len(payload)) > imp.size {
		s.abortImport(id, "chunk exceeds the announced size")
		return
	}
	if imp.written+int64(len(payload)) > extImportZipMaxBytes {
		s.abortImport(id, "插件压缩包过大")
		return
	}
	if _, err := imp.file.Write(payload); err != nil {
		s.abortImport(id, "write staging file: "+err.Error())
		return
	}
	imp.written += int64(len(payload))
}

func (s *session) endExtensionImport(id any, wantSha string) {
	imp := s.currentImport()
	if imp == nil {
		_ = s.send(frame{"type": extImportErrType, "id": id, "message": "no plugin import in progress"})
		return
	}
	if imp.id != fmt.Sprint(id) {
		_ = s.send(frame{"type": extImportErrType, "id": id, "message": "end belongs to another import"})
		return
	}
	if err := imp.file.Close(); err != nil {
		s.abortImport(id, "close staging file: "+err.Error())
		return
	}
	fail := func(message string) {
		s.transfer.mu.Lock()
		s.transfer.importZip = nil
		s.transfer.mu.Unlock()
		_ = os.Remove(imp.path)
		s.finishTransfer()
		_ = s.send(frame{"type": extImportErrType, "id": id, "message": message})
	}
	if imp.written == 0 {
		fail("empty zip")
		return
	}
	if imp.size > 0 && imp.written != imp.size {
		fail(fmt.Sprintf("incomplete upload: %d of %d bytes", imp.written, imp.size))
		return
	}
	if strings.TrimSpace(wantSha) == "" {
		fail("missing checksum")
		return
	}
	sum, err := fileSHA256(imp.path)
	if err != nil {
		fail("hash staging file: " + err.Error())
		return
	}
	if !strings.EqualFold(sum, wantSha) {
		fail("checksum mismatch: the transfer was corrupted")
		return
	}
	s.transfer.mu.Lock()
	s.transfer.importZip = nil
	s.transfer.mu.Unlock()
	go func() {
		defer s.finishTransfer()
		result, err := s.installImportedZip(imp.path, imp.name)
		_ = os.Remove(imp.path)
		if err != nil {
			_ = s.send(frame{"type": extImportErrType, "id": id, "message": err.Error()})
			return
		}
		s.invalidateExtensions()
		f := frame{
			"type":    "relay_ext_import_done",
			"id":      id,
			"kind":    result.Kind,
			"name":    result.Name,
			"path":    result.Path,
			"source":  result.Source,
			"message": result.Message,
		}
		_ = s.send(f)
	}()
}

func (s *session) importExtensionSource(id any, raw string) {
	go func() {
		s.extImportMu.Lock()
		defer s.extImportMu.Unlock()
		source, err := validateImportSource(s.cwd, raw)
		if err != nil {
			_ = s.send(frame{"type": extImportErrType, "id": id, "message": err.Error()})
			return
		}
		out, err := runPigImportCommand(s.pigBin, s.cwd, extImportURLTimeout, "install", source)
		if err != nil {
			_ = s.send(frame{"type": extImportErrType, "id": id, "message": err.Error()})
			return
		}
		s.invalidateExtensions()
		_ = s.send(frame{
			"type":    "relay_ext_import_done",
			"id":      id,
			"kind":    "source",
			"name":    source,
			"source":  source,
			"message": tailText(out, 600),
		})
	}()
}

// validateImportSource accepts the source forms `pig install` understands plus
// an absolute local directory. It never uses a shell: exec.Command receives the
// source as one argv entry.
func validateImportSource(cwd, raw string) (string, error) {
	source := strings.TrimSpace(raw)
	if source == "" {
		return "", fmt.Errorf("请输入插件链接")
	}
	if len(source) > 2048 {
		return "", fmt.Errorf("链接过长")
	}
	if strings.ContainsAny(source, "\r\n\x00") {
		return "", fmt.Errorf("链接包含非法字符")
	}
	if strings.HasPrefix(source, "-") {
		return "", fmt.Errorf("链接不能以 - 开头")
	}
	if strings.HasPrefix(source, "~/") {
		source = filepath.Join(cwd, strings.TrimPrefix(source, "~/"))
	}
	if filepath.IsAbs(source) {
		info, err := os.Stat(source)
		if err != nil || !info.IsDir() {
			return "", fmt.Errorf("本地路径不存在或不是目录：%s", source)
		}
		return source, nil
	}
	lower := strings.ToLower(source)
	switch {
	case strings.HasPrefix(lower, "git:"),
		strings.HasPrefix(lower, "npm:"),
		strings.HasPrefix(lower, "https://"),
		strings.HasPrefix(lower, "http://"),
		strings.HasPrefix(lower, "ssh://"),
		strings.HasPrefix(lower, "git+https://"),
		strings.HasPrefix(lower, "git+ssh://"),
		strings.HasPrefix(lower, "git@"):
		return source, nil
	case strings.HasPrefix(lower, "github.com/"),
		strings.HasPrefix(lower, "gitlab.com/"),
		strings.HasPrefix(lower, "codeberg.org/"):
		return "git:" + source, nil
	default:
		return "", fmt.Errorf("不支持的链接格式：支持 git:、npm:、https://、ssh://、git@ 或本地目录绝对路径")
	}
}

func runPigImportCommand(pigBin, cwd string, timeout time.Duration, args ...string) (string, error) {
	ctx, cancel := context.WithTimeout(context.Background(), timeout)
	defer cancel()
	out := &cappedBuffer{limit: 64 << 10}
	cmd := exec.CommandContext(ctx, pigBin, args...)
	cmd.Dir = cwd
	cmd.Stdout = out
	cmd.Stderr = out
	err := cmd.Run()
	message := strings.TrimSpace(out.buf.String())
	if ctx.Err() == context.DeadlineExceeded {
		return message, fmt.Errorf("pig %s 超时（%s）", firstArg(args), timeout)
	}
	if err != nil {
		if message != "" {
			return message, fmt.Errorf("pig %s 失败：%s", firstArg(args), tailText(message, 600))
		}
		return message, fmt.Errorf("pig %s 失败：%v", firstArg(args), err)
	}
	return message, nil
}

func firstArg(args []string) string {
	if len(args) > 0 {
		return args[0]
	}
	return ""
}

func tailText(text string, max int) string {
	text = strings.TrimSpace(text)
	runes := []rune(text)
	if len(runes) <= max {
		return text
	}
	return "…" + string(runes[len(runes)-max:])
}

func (s *session) installImportedZip(zipPath, filename string) (importedPlugin, error) {
	s.extImportMu.Lock()
	defer s.extImportMu.Unlock()

	tmpRoot := filepath.Join(s.cwd, ".pig", "tmp")
	if err := os.MkdirAll(tmpRoot, 0o700); err != nil {
		return importedPlugin{}, fmt.Errorf("create staging dir: %w", err)
	}
	staging, err := os.MkdirTemp(tmpRoot, "ext-import-*")
	if err != nil {
		return importedPlugin{}, fmt.Errorf("create staging dir: %w", err)
	}
	defer os.RemoveAll(staging)
	if _, err := extractZipToDir(zipPath, staging); err != nil {
		return importedPlugin{}, err
	}
	root, unwrapped, err := findImportRoot(staging)
	if err != nil {
		return importedPlugin{}, err
	}
	if hasRegularFile(root, "package.json") {
		return s.installImportedPackage(root, filename)
	}
	if looksLikeExtensionSource(root) {
		return s.installImportedExtension(root, filename, unwrapped)
	}
	return importedPlugin{}, fmt.Errorf("压缩包里既没有 package.json，也不像 PiG 扩展（需要 package.json、go.mod+extension.go、index.ts/js 或 main.py）")
}

func hasRegularFile(dir, name string) bool {
	info, err := os.Stat(filepath.Join(dir, name))
	return err == nil && info.Mode().IsRegular()
}

func extractZipToDir(zipPath, dest string) (int, error) {
	reader, err := zip.OpenReader(zipPath)
	if err != nil {
		return 0, fmt.Errorf("不是有效的 ZIP 压缩包：%w", err)
	}
	defer reader.Close()
	destClean := filepath.Clean(dest)
	entries := 0
	var total int64
	for _, file := range reader.File {
		rawName := strings.ReplaceAll(file.Name, "\\", "/")
		if strings.ContainsRune(rawName, 0) {
			return entries, fmt.Errorf("压缩包包含非法路径")
		}
		if strings.HasPrefix(rawName, "__MACOSX/") || rawName == ".DS_Store" || strings.HasSuffix(rawName, "/.DS_Store") {
			continue
		}
		clean := filepath.Clean(filepath.FromSlash(rawName))
		if clean == "." || clean == ".." || filepath.IsAbs(clean) ||
			clean == string(filepath.Separator) ||
			strings.HasPrefix(clean, ".."+string(filepath.Separator)) {
			return entries, fmt.Errorf("压缩包包含非法路径：%s", file.Name)
		}
		if file.FileInfo().IsDir() {
			continue
		}
		if file.FileInfo().Mode()&os.ModeSymlink != 0 {
			return entries, fmt.Errorf("压缩包包含符号链接：%s", file.Name)
		}
		entries++
		if entries > extImportMaxEntries {
			return entries, fmt.Errorf("压缩包条目过多（上限 %d）", extImportMaxEntries)
		}
		if file.UncompressedSize64 > uint64(extImportZipMaxFile) {
			return entries, fmt.Errorf("压缩包里有单个文件过大：%s", file.Name)
		}
		target := filepath.Join(destClean, clean)
		if target != destClean && !strings.HasPrefix(target, destClean+string(filepath.Separator)) {
			return entries, fmt.Errorf("压缩包包含非法路径：%s", file.Name)
		}
		if err := os.MkdirAll(filepath.Dir(target), 0o700); err != nil {
			return entries, err
		}
		in, err := file.Open()
		if err != nil {
			return entries, err
		}
		out, err := os.OpenFile(target, os.O_CREATE|os.O_TRUNC|os.O_WRONLY, 0o644)
		if err != nil {
			_ = in.Close()
			return entries, err
		}
		written, copyErr := io.Copy(out, io.LimitReader(in, extImportZipMaxFile+1))
		closeIn := in.Close()
		closeOut := out.Close()
		if copyErr != nil {
			return entries, copyErr
		}
		if closeIn != nil {
			return entries, closeIn
		}
		if closeOut != nil {
			return entries, closeOut
		}
		if written > extImportZipMaxFile {
			return entries, fmt.Errorf("压缩包里有单个文件过大：%s", file.Name)
		}
		total += written
		if total > extImportZipMaxExtracted {
			return entries, fmt.Errorf("压缩包解压后过大（上限 %d MB）", extImportZipMaxExtracted>>20)
		}
	}
	if entries == 0 {
		return 0, fmt.Errorf("压缩包是空的")
	}
	return entries, nil
}

func findImportRoot(staging string) (string, bool, error) {
	entries, err := os.ReadDir(staging)
	if err != nil {
		return "", false, err
	}
	kept := make([]os.DirEntry, 0, len(entries))
	for _, entry := range entries {
		if entry.Name() == "__MACOSX" || entry.Name() == ".DS_Store" {
			continue
		}
		kept = append(kept, entry)
	}
	if len(kept) == 0 {
		return "", false, fmt.Errorf("压缩包是空的")
	}
	if len(kept) == 1 && kept[0].IsDir() {
		return filepath.Join(staging, kept[0].Name()), true, nil
	}
	return staging, false, nil
}

func looksLikeExtensionSource(root string) bool {
	for _, name := range []string{"extension.go", "go.mod", "index.ts", "index.js", "main.py", "Cargo.toml"} {
		if hasRegularFile(root, name) {
			return true
		}
	}
	entries, err := os.ReadDir(root)
	if err != nil {
		return false
	}
	for _, entry := range entries {
		if entry.IsDir() {
			continue
		}
		name := entry.Name()
		if strings.HasSuffix(name, ".ts") || strings.HasSuffix(name, ".js") || strings.HasSuffix(name, ".mjs") {
			return true
		}
	}
	return false
}

func importSlug(raw string) string {
	raw = strings.TrimSpace(raw)
	if i := strings.LastIndexAny(raw, "/\\"); i >= 0 {
		raw = raw[i+1:]
	}
	var b strings.Builder
	for _, r := range raw {
		switch {
		case r >= 'a' && r <= 'z', r >= 'A' && r <= 'Z', r >= '0' && r <= '9', r == '.', r == '_', r == '-':
			b.WriteRune(r)
		default:
			b.WriteByte('-')
		}
	}
	slug := strings.Trim(b.String(), "-._")
	if len(slug) > 48 {
		slug = slug[:48]
	}
	if slug == "" {
		slug = "plugin"
	}
	return slug
}

func zipBaseName(filename string) string {
	base := filepath.Base(strings.TrimSpace(filename))
	if base == "." || base == string(filepath.Separator) || base == "" {
		return ""
	}
	if strings.EqualFold(filepath.Ext(base), ".zip") {
		base = strings.TrimSuffix(base, filepath.Ext(base))
	}
	return base
}

func uniqueImportPath(parent, base string) string {
	path := filepath.Join(parent, base)
	if _, err := os.Lstat(path); os.IsNotExist(err) {
		return path
	}
	for i := 2; ; i++ {
		candidate := filepath.Join(parent, fmt.Sprintf("%s-%d", base, i))
		if _, err := os.Lstat(candidate); os.IsNotExist(err) {
			return candidate
		}
	}
}

func uniqueImportFilePath(parent, base, ext string) string {
	path := filepath.Join(parent, base+ext)
	if _, err := os.Lstat(path); os.IsNotExist(err) {
		return path
	}
	for i := 2; ; i++ {
		candidate := filepath.Join(parent, fmt.Sprintf("%s-%d%s", base, i, ext))
		if _, err := os.Lstat(candidate); os.IsNotExist(err) {
			return candidate
		}
	}
}

func (s *session) installImportedPackage(root, filename string) (importedPlugin, error) {
	var manifest struct {
		Name    string `json:"name"`
		Version string `json:"version"`
	}
	raw, err := os.ReadFile(filepath.Join(root, "package.json"))
	if err != nil {
		return importedPlugin{}, err
	}
	if err := json.Unmarshal(raw, &manifest); err != nil {
		return importedPlugin{}, fmt.Errorf("package.json 解析失败：%v", err)
	}
	slug := importSlug(manifest.Name)
	if slug == "plugin" {
		if fromFile := zipBaseName(filename); fromFile != "" {
			slug = importSlug(fromFile)
		}
	}
	parent := filepath.Join(s.agentDir(), "imported")
	if err := os.MkdirAll(parent, 0o700); err != nil {
		return importedPlugin{}, err
	}
	target := uniqueImportPath(parent, slug)
	if err := os.Rename(root, target); err != nil {
		return importedPlugin{}, fmt.Errorf("保存插件目录失败：%w", err)
	}
	out, err := runPigImportCommand(s.pigBin, s.cwd, extImportDefaultTimeout, "install", target)
	if err != nil {
		_ = os.RemoveAll(target)
		return importedPlugin{}, err
	}
	name := strings.TrimSpace(manifest.Name)
	if name == "" {
		name = filepath.Base(target)
	}
	return importedPlugin{
		Kind:    "package",
		Name:    name,
		Path:    target,
		Source:  target,
		Message: tailText(out, 600),
	}, nil
}

func (s *session) installImportedExtension(root, filename string, unwrapped bool) (importedPlugin, error) {
	parent := filepath.Join(s.agentDir(), "extensions")
	if err := os.MkdirAll(parent, 0o700); err != nil {
		return importedPlugin{}, err
	}
	// A ZIP can carry one top-level .js/.ts file instead of a folder. It has
	// to land directly in extensions/ so PiG's ambient discovery sees it.
	// An unwrapped directory that happens to contain one file is still a
	// directory extension and keeps its directory name.
	if !unwrapped {
		if entries, err := os.ReadDir(root); err == nil {
			var visible []os.DirEntry
			for _, entry := range entries {
				if entry.Name() != ".DS_Store" {
					visible = append(visible, entry)
				}
			}
			if len(visible) == 1 && !visible[0].IsDir() {
				name := visible[0].Name()
				ext := filepath.Ext(name)
				if ext == ".ts" || ext == ".js" || ext == ".mjs" {
					base := importSlug(strings.TrimSuffix(name, ext))
					if base == "plugin" {
						base = importSlug(zipBaseName(filename))
					}
					target := uniqueImportFilePath(parent, base, ext)
					if err := os.Rename(filepath.Join(root, name), target); err != nil {
						return importedPlugin{}, fmt.Errorf("保存扩展失败：%w", err)
					}
					if err := s.validateImportedExtension(target); err != nil {
						_ = os.Remove(target)
						return importedPlugin{}, err
					}
					return importedPlugin{
						Kind:   "extension",
						Name:   strings.TrimSuffix(filepath.Base(target), filepath.Ext(target)),
						Path:   target,
						Source: "auto",
					}, nil
				}
			}
		}
	}
	base := ""
	if unwrapped {
		base = importSlug(filepath.Base(root))
	}
	if base == "" || base == "plugin" {
		base = importSlug(zipBaseName(filename))
	}
	target := uniqueImportPath(parent, base)
	if err := os.Rename(root, target); err != nil {
		return importedPlugin{}, fmt.Errorf("保存扩展失败：%w", err)
	}
	if err := s.validateImportedExtension(target); err != nil {
		_ = os.RemoveAll(target)
		return importedPlugin{}, err
	}
	return importedPlugin{
		Kind:   "extension",
		Name:   filepath.Base(target),
		Path:   target,
		Source: "auto",
	}, nil
}

func (s *session) validateImportedExtension(path string) error {
	_, err := runPigImportCommand(s.pigBin, s.cwd, extImportDefaultTimeout, "install", path, "--validate-only", "--json")
	return err
}
