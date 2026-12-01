#!/bin/sh
# Installs the taxi command line tool as a native binary. Java is not required.
#
#   curl -fsSL https://taxilang.org/install.sh | sh
#
# Settings (environment variables):
#   TAXI_VERSION      The version to install, eg. 1.75.0. Defaults to the latest release.
#   TAXI_INSTALL_DIR  Where to put the taxi binary. Defaults to ~/.taxi/bin
#   TAXI_REPO_URL     Where to download from, if you host a mirror of the releases
#
# Native binaries are published for Linux (x86_64) and macOS (Apple Silicon).
# On other platforms, install the Java version of taxi with SDKMAN: https://taxilang.org/docs/taxi-cli/taxi-cli-intro

set -eu

REPO_URL="${TAXI_REPO_URL:-https://repo.orbitalhq.com/release/org/taxilang/taxi-cli}"
DOCS_URL="https://taxilang.org/docs/taxi-cli/taxi-cli-intro"
INSTALL_DIR="${TAXI_INSTALL_DIR:-$HOME/.taxi/bin}"

fail() {
   echo "taxi install: $1" >&2
   exit 1
}

has() {
   command -v "$1" >/dev/null 2>&1
}

# Prints the contents of a url to stdout
fetch() {
   if has curl; then
      curl -fsSL "$1"
   elif has wget; then
      wget -qO- "$1"
   else
      fail "curl or wget is required"
   fi
}

# Downloads a url to a file
download() {
   if has curl; then
      curl -fsSL -o "$2" "$1"
   elif has wget; then
      wget -qO "$2" "$1"
   else
      fail "curl or wget is required"
   fi
}

detect_platform() {
   os=$(uname -s)
   arch=$(uname -m)
   case "$os/$arch" in
      Darwin/arm64) echo "osx-aarch_64" ;;
      Linux/x86_64 | Linux/amd64)
         # The Linux binary is linked against glibc, so it can't run on musl-based distributions like Alpine
         if ldd --version 2>&1 | grep -qi musl; then
            fail "there is no native taxi binary for musl-based Linux (eg. Alpine). Install the Java version instead: $DOCS_URL"
         fi
         echo "linux-x86_64"
         ;;
      *) fail "there is no native taxi binary for $os $arch. Install the Java version instead: $DOCS_URL" ;;
   esac
}

latest_version() {
   fetch "$REPO_URL/maven-metadata.xml" | sed -n 's:.*<release>\(.*\)</release>.*:\1:p' | head -n 1
}

sha1_of() {
   if has sha1sum; then
      sha1sum "$1" | cut -d ' ' -f 1
   elif has shasum; then
      shasum -a 1 "$1" | cut -d ' ' -f 1
   fi
}

has unzip || fail "unzip is required"

platform=$(detect_platform)
version="${TAXI_VERSION:-}"
if [ -z "$version" ]; then
   version=$(latest_version)
   [ -n "$version" ] || fail "couldn't work out the latest version from $REPO_URL/maven-metadata.xml. Set TAXI_VERSION to choose one"
fi

archive="taxi-cli-$version-$platform.zip"
url="$REPO_URL/$version/$archive"
workdir=$(mktemp -d)
trap 'rm -rf "$workdir"' EXIT

echo "Downloading taxi $version ($platform)"
download "$url" "$workdir/$archive" ||
   fail "couldn't download $url. Native binaries are published from taxi 1.75.0 onwards; for older versions install the Java version: $DOCS_URL"

# The checksum is published next to the archive. Skip the check only if this machine has no sha1 tool.
expected=$(fetch "$url.sha1" | cut -d ' ' -f 1)
actual=$(sha1_of "$workdir/$archive")
if [ -n "$actual" ]; then
   [ "$expected" = "$actual" ] || fail "checksum of $archive doesn't match (expected $expected, got $actual)"
else
   echo "Skipping the checksum check, as neither sha1sum nor shasum is installed"
fi

unzip -q "$workdir/$archive" -d "$workdir"
mkdir -p "$INSTALL_DIR"
# Move into place with a rename, so a taxi that's currently running isn't overwritten part way through
cp "$workdir/taxi/bin/taxi" "$INSTALL_DIR/taxi.new"
chmod +x "$INSTALL_DIR/taxi.new"
mv -f "$INSTALL_DIR/taxi.new" "$INSTALL_DIR/taxi"

echo "Installed taxi $version to $INSTALL_DIR/taxi"

case ":$PATH:" in
   *":$INSTALL_DIR:"*) ;;
   *)
      echo ""
      echo "$INSTALL_DIR is not on your PATH. Add it by putting this line in your shell profile (eg. ~/.zshrc or ~/.bashrc):"
      echo ""
      echo "   export PATH=\"$INSTALL_DIR:\$PATH\""
      ;;
esac
