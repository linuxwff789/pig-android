package main

import (
	"context"
	"os/exec"
	"regexp"
	"strings"
	"time"
)

// pigCompatVersion is the PiG release this pig-relay is built against. Since
// 0.9.5 the embedded Go extensions import github.com/Pi-in-Go/PiG/extensions/sdk,
// so the installer requires at least that version and the app's About page shows
// both the detected pig and this adapted version.
const pigCompatVersion = "0.9.6"

// parsePigVersionBanner reads the `pig version` banner (0.7+):
//
//	pig: 0.9.6
//	upstream pi: 1.10.0
//
// 0.8 changed `pig --version` to print only the Pi version; `pig version`
// keeps the PiG release in its own field.
func parsePigVersionBanner(out string) (pigVersion, piVersion string) {
	for _, line := range strings.Split(out, "\n") {
		key, value, ok := strings.Cut(line, ":")
		if !ok {
			continue
		}
		value = strings.TrimSpace(value)
		if value == "" {
			continue
		}
		switch strings.ToLower(strings.TrimSpace(key)) {
		case "pig":
			if versionRE.MatchString(value) {
				pigVersion = value
			}
		case "upstream pi", "pi":
			if versionRE.MatchString(value) {
				piVersion = value
			}
		}
	}
	return pigVersion, piVersion
}

var versionRE = regexp.MustCompile(`^[0-9]+(?:\.[0-9A-Za-z-]+)*$`)
var legacyPigVersionRE = regexp.MustCompile(`^([0-9]+(?:\.[0-9A-Za-z-]+)*)\+`)

// legacyPigVersion reads the pre-0.8 `pig --version` form "0.7.0+1.5.0".
func legacyPigVersion(out string) string {
	line := strings.TrimSpace(strings.SplitN(out, "\n", 2)[0])
	if match := legacyPigVersionRE.FindStringSubmatch(line); match != nil {
		return match[1]
	}
	return ""
}

// pigVersionInfo detects the pig binary installed in Termux. A missing binary
// or an old build yields empty strings instead of blocking the handshake.
func (s *session) pigVersionInfo() (pigVersion, piVersion string) {
	if s == nil || s.pigBin == "" {
		return "", ""
	}
	run := func(args ...string) string {
		ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
		defer cancel()
		cmd := exec.CommandContext(ctx, s.pigBin, args...)
		cmd.Dir = s.cwd
		out, err := cmd.Output()
		if err != nil {
			return ""
		}
		return string(out)
	}
	if out := run("version"); out != "" {
		pigVersion, piVersion = parsePigVersionBanner(out)
	}
	if pigVersion == "" {
		// Pig 0.5.x and older have no `version` subcommand.
		pigVersion = legacyPigVersion(run("--version"))
	}
	return pigVersion, piVersion
}
