package main

import "testing"

func TestParsePigVersionBanner(t *testing.T) {
	out := "pig: 0.9.5\nupstream pi: 1.9.0\ngo: go1.27.5\nplatform: android/arm64\n"
	pig, pi := parsePigVersionBanner(out)
	if pig != "0.9.5" || pi != "1.9.0" {
		t.Fatalf("got pig=%q pi=%q", pig, pi)
	}
	if pig, pi := parsePigVersionBanner("pig: 0.7.0\nupstream pi: 1.5.0\n"); pig != "0.7.0" || pi != "1.5.0" {
		t.Fatalf("old banner: pig=%q pi=%q", pig, pi)
	}
	if pig, pi := parsePigVersionBanner("garbage"); pig != "" || pi != "" {
		t.Fatalf("garbage parsed: pig=%q pi=%q", pig, pi)
	}
}

func TestLegacyPigVersion(t *testing.T) {
	if got := legacyPigVersion("0.7.0+1.5.0\n"); got != "0.7.0" {
		t.Fatalf("got %q", got)
	}
	if got := legacyPigVersion("1.9.0\n"); got != "" {
		t.Fatalf("new --version must not be read as a pig release: %q", got)
	}
}

func TestPigCompatVersionIsReported(t *testing.T) {
	if pigCompatVersion == "" {
		t.Fatal("empty compat version")
	}
}
