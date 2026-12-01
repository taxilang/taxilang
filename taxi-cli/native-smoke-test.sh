#!/bin/sh
# Checks that a built taxi binary works, by running the commands people use most against small
# throwaway projects. Run by CI after the native build, as the unit tests don't run against the binary.
#
#   taxi-cli/native-smoke-test.sh taxi-cli/target/taxi

set -eu

[ $# -eq 1 ] || { echo "Usage: $0 <path to the taxi binary>" >&2; exit 1; }
TAXI=$(cd "$(dirname "$1")" && pwd)/$(basename "$1")
WORKDIR=$(mktemp -d)
trap 'rm -rf "$WORKDIR"' EXIT

step() {
   echo ""
   echo "== $1"
}

fail() {
   echo "FAILED: $1" >&2
   exit 1
}

step "taxi --help"
"$TAXI" --help | grep -q "build" || fail "help doesn't list the build command"

step "taxi init"
mkdir "$WORKDIR/hello" && cd "$WORKDIR/hello"
# No stdin, so init uses its defaults for anything not given here instead of prompting
"$TAXI" init --group demo --name hello-world --includeOrbital false </dev/null
[ -f taxi.conf ] || fail "init didn't write taxi.conf"

step "taxi build"
cat > src/people.taxi <<'TAXI'
namespace demo

type PersonName inherits String
model Person {
   name : PersonName
}
TAXI
"$TAXI" build

step "taxi build, with the kotlin plugin"
cat >> taxi.conf <<'CONF'

plugins: {
   taxi/kotlin: {
      outputPath: "kotlin"
   }
}
CONF
"$TAXI" build
[ -n "$(find . -name '*.kt')" ] || fail "the kotlin plugin didn't generate any files"

step "taxi set-version"
"$TAXI" set-version 1.2.3
grep -q "1.2.3" taxi.conf || fail "set-version didn't update taxi.conf"

step "taxi build, with a compilation error"
echo "model Broken { name : NotAType }" > src/broken.taxi
if "$TAXI" build; then
   fail "a project with a compilation error built successfully"
fi

echo ""
echo "All checks passed"
