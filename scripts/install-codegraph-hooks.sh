#!/bin/sh
# Keep a CodeGraph index current without making a lookup pay for a sync.
#
# Writes `.git/hooks/post-commit` and `.git/hooks/post-merge` to run
# `codegraph sync -q .` in the background. The hook prints nothing and exits
# immediately, so git stays fast; it does nothing when codegraph is not
# installed, and an existing hook is kept with our lines appended once.
#
# Usage:
#   scripts/install-codegraph-hooks.sh                 # the current checkout
#   scripts/install-codegraph-hooks.sh <repo>...       # those checkouts
#   scripts/install-codegraph-hooks.sh --all-under DIR # every git repo below DIR
#
# The hook refreshes whichever index the CLI finds for the repository: a
# project-level .codegraph, or a parent (home-level) index. That is the point:
# after a commit, the next query already sees it.
set -eu

MARKER="# pig-android: codegraph sync"

hook_body() {
    cat <<'EOF'
#!/bin/sh
# pig-android: codegraph sync
command -v codegraph >/dev/null 2>&1 || exit 0
codegraph sync -q . >/dev/null 2>&1 &
exit 0
EOF
}

install_hook() {
    hooks=$(git -C "$1" rev-parse --git-path hooks)
    case "$hooks" in
        /*) ;;
        *) hooks="$1/$hooks" ;;
    esac
    [ -d "$hooks" ] || mkdir -p "$hooks"
    for name in post-commit post-merge; do
        file="$hooks/$name"
        if [ -f "$file" ]; then
            if grep -qF "$MARKER" "$file"; then
                echo "  $name: already installed"
                continue
            fi
            # Keep the user's hook, append ours (minus its shebang).
            printf '\n' >> "$file"
            hook_body | tail -n +2 >> "$file"
            echo "  $name: appended"
        else
            hook_body > "$file"
            echo "  $name: written"
        fi
        chmod +x "$file"
    done
}

repos=
case "${1:-}" in
    --all-under)
        root="${2:-.}"
        [ -d "$root" ] || { echo "no such directory: $root" >&2; exit 2; }
        # -print0 keeps paths with spaces working; .git is at most a few levels
        # below a checkout's root.
        repos=$(find "$root" -maxdepth 4 -name .git -type d -print | sed 's|/.git$||')
        ;;
    "")
        repos=$(git rev-parse --show-toplevel 2>/dev/null || true)
        ;;
    *)
        repos=$*
        ;;
esac

[ -n "$repos" ] || { echo "no git repository found" >&2; exit 2; }

echo "$repos" | while IFS= read -r repo; do
    [ -n "$repo" ] || continue
    if ! git -C "$repo" rev-parse --git-dir >/dev/null 2>&1; then
        echo "skip (not a git repo): $repo" >&2
        continue
    fi
    echo "$repo"
    install_hook "$repo"
done
