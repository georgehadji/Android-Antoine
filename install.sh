#!/bin/sh
# Antoine installer for macOS and Linux:
#   curl -fsSL https://raw.githubusercontent.com/georgehadji/Antoine/main/install.sh | sh
# Clones the repo to ~/.antoine/app, builds it, and links an `antoine` command.
# Re-run it to update. Windows: use `npm install` + `npm link` (see README).
set -eu

REPO="${ANTOINE_REPO:-https://github.com/georgehadji/Antoine.git}"
DIR="${ANTOINE_HOME:-$HOME/.antoine}/app"
BIN="${ANTOINE_BIN:-$HOME/.local/bin}"

fail() {
  echo "antoine: $1" >&2
  exit 1
}

for tool in git node npm; do
  command -v "$tool" >/dev/null 2>&1 || fail "$tool is required but was not found"
done

major=$(node -p 'process.versions.node.split(".")[0]')
[ "$major" -ge 22 ] || fail "Node 22 or newer is required (found $(node -v))"

if [ -d "$DIR/.git" ]; then
  echo "updating Antoine…"
  git -C "$DIR" pull --ff-only --quiet
else
  echo "downloading Antoine…"
  mkdir -p "$(dirname "$DIR")"
  git clone --depth 1 --quiet "$REPO" "$DIR"
fi

cd "$DIR"
echo "building…"
npm ci --silent
npm run build --silent

mkdir -p "$BIN"
# a wrapper, not a symlink: the bundle resolves node_modules next to itself,
# and some shells (Git Bash) turn `ln -s` into a plain copy
printf '#!/bin/sh\nexec node "%s" "$@"\n' "$DIR/dist/cli.js" >"$BIN/antoine"
chmod +x "$BIN/antoine"
echo "installed: $BIN/antoine"

case ":$PATH:" in
  *":$BIN:"*) ;;
  *) echo "note: $BIN is not on your PATH — add it to your shell profile" ;;
esac
