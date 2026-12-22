package main

import (
	"archive/zip"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func makeTestZip(t *testing.T, files map[string]string, symlink string) string {
	t.Helper()
	path := filepath.Join(t.TempDir(), "plugin.zip")
	f, err := os.Create(path)
	if err != nil {
		t.Fatal(err)
	}
	zw := zip.NewWriter(f)
	for name, body := range files {
		w, err := zw.Create(name)
		if err != nil {
			t.Fatal(err)
		}
		if _, err := w.Write([]byte(body)); err != nil {
			t.Fatal(err)
		}
	}
	if symlink != "" {
		h := &zip.FileHeader{Name: symlink, Method: zip.Store}
		h.SetMode(os.ModeSymlink | 0o777)
		w, err := zw.CreateHeader(h)
		if err != nil {
			t.Fatal(err)
		}
		if _, err := w.Write([]byte("/etc/passwd")); err != nil {
			t.Fatal(err)
		}
	}
	if err := zw.Close(); err != nil {
		t.Fatal(err)
	}
	if err := f.Close(); err != nil {
		t.Fatal(err)
	}
	return path
}

func TestExtractZipRejectsTraversalAndSymlink(t *testing.T) {
	bad := makeTestZip(t, map[string]string{"../evil.txt": "x"}, "")
	if _, err := extractZipToDir(bad, t.TempDir()); err == nil {
		t.Fatal("path traversal must be rejected")
	}
	link := makeTestZip(t, map[string]string{"a.txt": "x"}, "link")
	if _, err := extractZipToDir(link, t.TempDir()); err == nil {
		t.Fatal("symlink entry must be rejected")
	}
	good := makeTestZip(t, map[string]string{"pkg/a.txt": "ok"}, "")
	dest := t.TempDir()
	n, err := extractZipToDir(good, dest)
	if err != nil || n != 1 {
		t.Fatalf("extract: n=%d err=%v", n, err)
	}
	if b, err := os.ReadFile(filepath.Join(dest, "pkg", "a.txt")); err != nil || string(b) != "ok" {
		t.Fatalf("extracted file = %q %v", b, err)
	}
}

func TestValidateImportSource(t *testing.T) {
	home := t.TempDir()
	for _, ok := range []string{
		"git:https://github.com/u/r.git",
		"npm:@scope/pkg",
		"https://github.com/u/r",
		"git@github.com:u/r.git",
		"github.com/u/r",
		"ssh://git@host/u/r",
	} {
		got, err := validateImportSource(home, ok)
		if err != nil {
			t.Errorf("rejected %q: %v", ok, err)
			continue
		}
		if ok == "github.com/u/r" && got != "git:github.com/u/r" {
			t.Errorf("github shorthand normalized to %q", got)
		}
	}
	for _, bad := range []string{"", "-l", "ftp://x/y", "git:https://x\nrm -rf /"} {
		if _, err := validateImportSource(home, bad); err == nil {
			t.Errorf("accepted invalid source %q", bad)
		}
	}
	dir := t.TempDir()
	if _, err := validateImportSource(home, dir); err != nil {
		t.Fatalf("absolute dir rejected: %v", err)
	}
	if _, err := validateImportSource(home, filepath.Join(dir, "missing")); err == nil {
		t.Fatal("missing local dir accepted")
	}
}

func TestInstallImportedZipPackageAndExtension(t *testing.T) {
	home := t.TempDir()
	s := testSession(t, home)
	script := filepath.Join(home, "fake-pig.sh")
	writeFile(t, script, "#!/bin/sh\nexit 0\n")
	if err := os.Chmod(script, 0o700); err != nil {
		t.Fatal(err)
	}
	s.pigBin = script

	pkgZip := makeTestZip(t, map[string]string{
		"my-plugin/package.json":    `{"name":"@scope/my-plugin","version":"1.0.0"}`,
		"my-plugin/extensions/x.go": "package x\n",
	}, "")
	result, err := s.installImportedZip(pkgZip, "my-plugin.zip")
	if err != nil {
		t.Fatalf("package import: %v", err)
	}
	if result.Kind != "package" || result.Name != "@scope/my-plugin" {
		t.Fatalf("package result = %+v", result)
	}
	if _, err := os.Stat(filepath.Join(result.Path, "package.json")); err != nil {
		t.Fatalf("package dir missing: %v", err)
	}

	extZip := makeTestZip(t, map[string]string{
		"cool-ext/go.mod":       "module cool\n",
		"cool-ext/extension.go": "package cool\n",
	}, "")
	extResult, err := s.installImportedZip(extZip, "cool-ext.zip")
	if err != nil {
		t.Fatalf("extension import: %v", err)
	}
	if extResult.Kind != "extension" || extResult.Name != "cool-ext" {
		t.Fatalf("extension result = %+v", extResult)
	}
	if !strings.HasPrefix(extResult.Path, filepath.Join(s.agentDir(), "extensions")+string(os.PathSeparator)) {
		t.Fatalf("extension path = %s", extResult.Path)
	}

	fileZip := makeTestZip(t, map[string]string{"hello.js": "export default function() {}\n"}, "")
	fileResult, err := s.installImportedZip(fileZip, "hello.zip")
	if err != nil {
		t.Fatalf("single-file extension import: %v", err)
	}
	if fileResult.Kind != "extension" || filepath.Ext(fileResult.Path) != ".js" {
		t.Fatalf("single file result = %+v", fileResult)
	}

	invalidZip := makeTestZip(t, map[string]string{"readme.txt": "nothing"}, "")
	if _, err := s.installImportedZip(invalidZip, "bad.zip"); err == nil {
		t.Fatal("unrecognized zip accepted")
	}
}
