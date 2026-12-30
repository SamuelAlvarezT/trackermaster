#!/bin/sh
# Only install the pinned official Node LTS distribution if Node 24+ is absent.
# SHA-256 values from https://nodejs.org/es/blog/release/v24.24.0
set -eu
test "$(id -u)" = 0
if test -x /usr/bin/node && /usr/bin/node -e 'process.exit(+process.versions.node.split(".")[0] >= 24 ? 0 : 1)'; then
  command -v npm >/dev/null
  exit 0
fi
if test -e /usr/bin/node || test -L /usr/bin/node || test -e /usr/bin/npm || test -L /usr/bin/npm; then
  echo 'Node/npm preexistente; no se sobreescribe. Actualiza manualmente.' >&2
  exit 1
fi
case "$(uname -m)" in
  aarch64|arm64) arch=arm64; hash=1d72b6c0f94bed300f455af7a57c373b1b899cf6768c51176b336a200db5de31 ;;
  x86_64) arch=x64; hash=e18f625c59096773a08eabc889e41a9b44a265478ca3ad36441b66f8216dde17 ;;
  *) echo 'Arquitectura no admitida' >&2; exit 1 ;;
esac
version=24.24.0
name="node-v$version-linux-$arch"
target="/opt/$name"
test ! -e "$target" && test ! -L "$target"
apt-get update
DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends ca-certificates curl xz-utils
temp=$(mktemp -d)
trap 'rm -f "$temp/$name.tar.xz"; rmdir "$temp" 2>/dev/null || true' EXIT
curl --fail --silent --show-error --location --proto '=https' --tlsv1.2 \
  "https://nodejs.org/dist/v$version/$name.tar.xz" -o "$temp/$name.tar.xz"
printf '%s  %s\n' "$hash" "$temp/$name.tar.xz" | sha256sum --check --strict
tar -xJf "$temp/$name.tar.xz" -C /opt
ln -s "$target/bin/node" /usr/bin/node
ln -s "$target/bin/npm" /usr/bin/npm
/usr/bin/node --version
/usr/bin/npm --version
