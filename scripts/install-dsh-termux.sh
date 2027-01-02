#!/usr/bin/env sh
# Install and initialize official @deepseek-ai/dsh on Android Termux (arm64).
# - Fetches @deepseek-ai/dsh directly from the official npm registry.
# - Fetches prebuilt Android arm64 N-API native addons (koffi, node-pty,
#   require_builtin, node-addon-system) from GitHub Releases with SHA256 check,
#   so no C++/CMake/node-gyp toolchain is required.
# - Applies minimal Android/SELinux JS compatibility patches and verifies a
#   first-time ACP initialize + session/new handshake.
set -eu

DSH_VERSION="${DSH_VERSION:-latest}"
DSH_INSTALL_DIR="${DSH_INSTALL_DIR:-$HOME/opt/dsh-termux}"
DSH_HOME="${DSH_HOME:-$HOME/.dsh}"
DSH_PREBUILDS_TAG="${DSH_PREBUILDS_TAG:-dsh-prebuilds-android-arm64}"
DSH_PREBUILDS_REPO="${DSH_PREBUILDS_REPO:-linuxwff789/pig-android}"
DSH_PREBUILDS_URL="${DSH_PREBUILDS_URL:-https://github.com/${DSH_PREBUILDS_REPO}/releases/download/${DSH_PREBUILDS_TAG}/dsh-android-arm64-prebuilds.tar.gz}"
DSH_PREBUILDS_SHA256_URL="${DSH_PREBUILDS_SHA256_URL:-${DSH_PREBUILDS_URL}.sha256}"
DSH_NPM_REGISTRY="${DSH_NPM_REGISTRY:-https://registry.npmjs.org}"
PREFIX_DIR="${PREFIX:-/data/data/com.termux/files/usr}"

log() {
  printf '[dsh-init] %s\n' "$*"
}

die() {
  printf '[dsh-init] ERROR: %s\n' "$*" >&2
  exit 1
}

# 1. Select a Node.js binary satisfying @deepseek-ai/dsh engines (^24.22.3 || >=26.13.1).
node_ok() {
  bin="$1"
  [ -x "$bin" ] || return 1
  "$bin" -e '
    const [maj, min, pat] = process.versions.node.split(".").map(Number);
    const ok = (maj === 24 && (min > 22 || (min === 22 && pat >= 3))) ||
               (maj === 26 && (min > 13 || (min === 13 && pat >= 1))) ||
               maj > 26;
    process.exit(ok ? 0 : 1);
  ' >/dev/null 2>&1
}

NODE_BIN=""
for cand in \
  "$PREFIX_DIR/opt/nodejs-24/bin/node" \
  "$PREFIX_DIR/bin/node" \
  "$(command -v node 2>/dev/null || true)"; do
  if [ -n "$cand" ] && node_ok "$cand"; then
    NODE_BIN="$cand"
    break
  fi
done

if [ -z "$NODE_BIN" ]; then
  die "需要 Node.js ^24.22.3 或 >=26.13.1（当前未找到合格版本；请在 Termux 安装 nodejs-24 / nodejs-lts 后重试）"
fi

NODE_DIR="$(dirname "$NODE_BIN")"
export PATH="$NODE_DIR:$PATH"
log "使用 Node.js $("$NODE_BIN" -v) ($NODE_BIN)"

# Optional clean reset
if [ "${DSH_RESET:-0}" = "1" ]; then
  log "DSH_RESET=1：清理旧安装目录 $DSH_INSTALL_DIR"
  rm -rf "$DSH_INSTALL_DIR"
fi

# 2. Fetch official @deepseek-ai/dsh from npm registry (without native compile scripts).
mkdir -p "$DSH_INSTALL_DIR" "$HOME/bin"
cd "$DSH_INSTALL_DIR"
if [ ! -f package.json ]; then
  npm init -y >/dev/null 2>&1
fi

log "从官方源 ($DSH_NPM_REGISTRY) 拉取 @deepseek-ai/dsh@${DSH_VERSION}..."
npm install "@deepseek-ai/dsh@${DSH_VERSION}" \
  --registry="$DSH_NPM_REGISTRY" \
  --ignore-scripts \
  --no-audit \
  --no-fund

# 3. Download and verify prebuilt Android ARM64 N-API native addons.
TMP_DIR="$(mktemp -d "${TMPDIR:-/tmp}/dsh-prebuilds.XXXXXX")"
trap 'rm -rf "$TMP_DIR"' EXIT INT TERM

TAR_FILE="$TMP_DIR/dsh-android-arm64-prebuilds.tar.gz"
SHA_FILE="$TMP_DIR/dsh-android-arm64-prebuilds.tar.gz.sha256"

log "下载 Android ARM64 预编译原生依赖包..."
curl -fsSL --retry 3 --retry-delay 2 -o "$TAR_FILE" "$DSH_PREBUILDS_URL" \
  || die "下载预编译依赖失败: $DSH_PREBUILDS_URL"
curl -fsSL --retry 3 --retry-delay 2 -o "$SHA_FILE" "$DSH_PREBUILDS_SHA256_URL" \
  || die "下载 SHA256 校验文件失败: $DSH_PREBUILDS_SHA256_URL"

EXPECTED_SHA="$(awk '{print $1}' "$SHA_FILE")"
ACTUAL_SHA="$(sha256sum "$TAR_FILE" | awk '{print $1}')"
if [ -z "$EXPECTED_SHA" ] || [ "$EXPECTED_SHA" != "$ACTUAL_SHA" ]; then
  die "预编译包 SHA256 校验不匹配: expected=$EXPECTED_SHA actual=$ACTUAL_SHA"
fi
log "预编译包 SHA256 校验通过 (${ACTUAL_SHA})"

tar -xzf "$TAR_FILE" -C "$DSH_INSTALL_DIR/node_modules"
log "已解压原生依赖 (koffi, node-pty, require_builtin, node-addon-system)"

# 4. Apply minimal Android/SELinux JS compatibility patches & pure-JS postinstall scripts.
"$NODE_BIN" - "$DSH_INSTALL_DIR" <<'NODE_PATCH'
const fs = require('node:fs');
const path = require('node:path');
const root = process.argv[2];

// 4a. Allow android platform in @deepseek-ai/node-addon-system/lib/flock.js
const flockFile = path.join(root, 'node_modules/@deepseek-ai/node-addon-system/lib/flock.js');
if (fs.existsSync(flockFile)) {
  let txt = fs.readFileSync(flockFile, 'utf8');
  txt = txt.replace(
    "if (platform !== 'linux' && platform !== 'darwin')",
    "if (platform !== 'linux' && platform !== 'darwin' && platform !== 'android')"
  );
  txt = txt.replace(
    "if (platform === 'linux')",
    "if (platform === 'linux' || platform === 'android')"
  );
  fs.writeFileSync(flockFile, txt, 'utf8');
}

// 4b. Fallback fs.link -> fs.rename on Android SELinux EACCES/EPERM in session persistence
const persistFiles = [
  path.join(root, 'node_modules/@deepseek-ai/dsh-session-persistence-jsonl/lib/index.js'),
  path.join(root, 'node_modules/@deepseek-ai/dsh-session-persistence-jsonl/lib/worker.cjs'),
];
const oldExclusive = `\ttry {\n\t\tawait internals.fs.link(staged, currentPath);\n\t} catch (error) {\n\t\t/* v8 ignore else -- a non-collision filesystem error propagates unchanged. */\n\t\tif (isEEXIST(error)) return false;\n\t\t/* v8 ignore next -- the filesystem error is already complete. */\n\t\tthrow error;\n\t}`;
const newExclusive = `\ttry {\n\t\tawait internals.fs.link(staged, currentPath);\n\t} catch (error) {\n\t\tif (isEEXIST(error)) return false;\n\t\tif (error && (error.code === "EACCES" || error.code === "EPERM")) {\n\t\t\ttry { await internals.fs.lstat(currentPath); return false; } catch (_) {}\n\t\t\tawait internals.fs.rename(staged, currentPath);\n\t\t} else {\n\t\t\tthrow error;\n\t\t}\n\t}`;
const oldMaterialize = `\t\ttry {\n\t\t\tawait link(tmp, finalPath);\n\t\t\tlinked = true;\n\t\t} finally {`;
const newMaterialize = `\t\ttry {\n\t\t\ttry {\n\t\t\t\tawait link(tmp, finalPath);\n\t\t\t} catch (linkErr) {\n\t\t\t\tif (linkErr && (linkErr.code === "EACCES" || linkErr.code === "EPERM")) {\n\t\t\t\t\tawait rename(tmp, finalPath);\n\t\t\t\t} else {\n\t\t\t\t\tthrow linkErr;\n\t\t\t\t}\n\t\t\t}\n\t\t\tlinked = true;\n\t\t} finally {`;

for (const file of persistFiles) {
  if (!fs.existsSync(file)) continue;
  let txt = fs.readFileSync(file, 'utf8');
  if (txt.includes(oldExclusive)) txt = txt.replace(oldExclusive, newExclusive);
  if (txt.includes(oldMaterialize)) txt = txt.replace(oldMaterialize, newMaterialize);
  fs.writeFileSync(file, txt, 'utf8');
}
NODE_PATCH

if [ -f "$DSH_INSTALL_DIR/node_modules/@deepseek-ai/dsh-subprocess-local/scripts/ensure-spawn-helper.mjs" ]; then
  (cd "$DSH_INSTALL_DIR/node_modules/@deepseek-ai/dsh-subprocess-local" && "$NODE_BIN" scripts/ensure-spawn-helper.mjs >/dev/null 2>&1 || true)
fi
if [ -f "$DSH_INSTALL_DIR/node_modules/protobufjs/scripts/postinstall.js" ]; then
  (cd "$DSH_INSTALL_DIR/node_modules/protobufjs" && "$NODE_BIN" scripts/postinstall.js >/dev/null 2>&1 || true)
fi

# 5. Create or update ~/bin/dsh-termux wrapper while preserving user export *_API_KEY lines.
WRAPPER="$HOME/bin/dsh-termux"
SAVED_EXPORTS=""
if [ -f "$WRAPPER" ]; then
  SAVED_EXPORTS="$(grep -E '^export [A-Za-z0-9_]+=' "$WRAPPER" | grep -vE '^export (PATH|DSH_HOME)=' || true)"
fi

{
  printf '#!%s/bin/sh\n' "$PREFIX_DIR"
  printf 'export PATH="%s:$PATH"\n' "$NODE_DIR"
  printf 'export DSH_HOME="${DSH_HOME:-%s}"\n' "$DSH_HOME"
  if [ -n "$SAVED_EXPORTS" ]; then
    printf '%s\n' "$SAVED_EXPORTS"
  fi
  printf 'exec node "%s/node_modules/@deepseek-ai/dsh/lib/bin.js" "$@"\n' "$DSH_INSTALL_DIR"
} > "$WRAPPER.tmp"
chmod 755 "$WRAPPER.tmp"
mv -f "$WRAPPER.tmp" "$WRAPPER"
if [ -d "$PREFIX_DIR/bin" ]; then
  ln -sf "$WRAPPER" "$PREFIX_DIR/bin/dsh-termux"
fi

INSTALLED_VER="$("$WRAPPER" --version 2>/dev/null || true)"
log "DSH CLI 就绪: v${INSTALLED_VER} ($WRAPPER)"

# 6. First-time ACP profile initialization & JSON-RPC handshake verification.
log "执行首次 ACP Profile 初始化与握手校验..."
DSH_HOME="$DSH_HOME" "$NODE_BIN" - "$WRAPPER" "$DSH_HOME" <<'NODE_VERIFY'
const { spawn } = require('node:child_process');
const fs = require('node:fs');
const path = require('node:path');
const readline = require('node:readline');

const wrapper = process.argv[2];
const dshHome = process.argv[3];
const tmpCwd = fs.mkdtempSync(path.join(process.env.TMPDIR || '/tmp', 'dsh-init-cwd-'));

const proc = spawn(wrapper, ['acp'], {
  cwd: tmpCwd,
  stdio: ['pipe', 'pipe', 'pipe'],
  env: { ...process.env, DSH_HOME: dshHome },
});

let stderrBuf = '';
proc.stderr.on('data', (d) => { stderrBuf += d.toString(); });
const rl = readline.createInterface({ input: proc.stdout });
const pending = new Map();

rl.on('line', (line) => {
  const s = line.trim();
  if (!s) return;
  try {
    const msg = JSON.parse(s);
    if (msg && msg.id != null && pending.has(msg.id)) {
      const { resolve } = pending.get(msg.id);
      pending.delete(msg.id);
      resolve(msg);
    }
  } catch (_) {}
});

function call(id, method, params) {
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => {
      pending.delete(id);
      reject(new Error(`timeout waiting for ${method}: ${stderrBuf.trim()}`));
    }, 30000);
    pending.set(id, {
      resolve: (v) => { clearTimeout(timer); resolve(v); },
    });
    proc.stdin.write(JSON.stringify({ jsonrpc: '2.0', id, method, params }) + '\n');
  });
}

(async () => {
  try {
    const init = await call(1, 'initialize', {
      protocolVersion: 1,
      clientCapabilities: {},
      clientInfo: { name: 'pig-dsh-init', version: '1.0' },
    });
    if (!init || !init.result) {
      throw new Error('initialize failed: ' + JSON.stringify(init));
    }
    const created = await call(2, 'session/new', { cwd: tmpCwd, mcpServers: [] });
    if (!created || !created.result || !created.result.sessionId) {
      throw new Error('session/new failed: ' + JSON.stringify(created));
    }
    console.log('[dsh-init] ACP 握手通过: sessionId=' + created.result.sessionId);
  } catch (err) {
    console.error('[dsh-init] ERROR:', err.message);
    process.exitCode = 1;
  } finally {
    try { proc.kill('SIGTERM'); } catch (_) {}
    // Remove only the probe session directory created under tmpCwd so user sessions stay untouched.
    try {
      const slug = '--' + tmpCwd.replace(/^\/+/, '').replace(/\//g, '-') + '--';
      fs.rmSync(path.join(dshHome, 'sessions', slug), { recursive: true, force: true });
      fs.rmSync(tmpCwd, { recursive: true, force: true });
    } catch (_) {}
  }
})();
NODE_VERIFY

log "DSH 安装与初始化全部完成！"
