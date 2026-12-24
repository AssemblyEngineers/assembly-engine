#!/bin/sh
# Installs a package of ae with its install script and works on a site with it, as a person would on
# a machine that has no Java. Writes what ran to the report.
#
#   check.sh <archive> <install.sh> <plan directory fixture> <version> <report>
set -eu

archive=$1
installer=$2
fixture=$3
version=$4
report=$5

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
trap 'exit 1' HUP INT TERM
: >"$report"

fail() {
  printf 'check: %s\n' "$1" >&2
  cat "$report" >&2
  exit 1
}

# Every program gets only the system's own folders and variables that would break a Java it is not
# meant for.
clean() {
  env -i HOME="$work/a home" PATH="$work/a home/.local/bin:/usr/bin:/bin" \
    AE_DOWNLOADS="file://$work/release" JAVA_HOME=/nonexistent JAVA_TOOL_OPTIONS=-broken "$@"
}

run() {
  printf '$ %s\n' "$*" >>"$report"
  clean "$@" >>"$report" 2>&1 || fail "$* failed"
}

refused() {
  printf '$ %s\n' "$*" >>"$report"
  if clean "$@" >>"$report" 2>&1; then
    fail "$* must fail"
  fi
}

same() {
  [ "$2" = "$3" ] || fail "$1 is '$2', not '$3'"
}

mkdir -p "$work/release" "$work/a home" "$work/site"
name=$(basename "$archive")
cp "$archive" "$work/release/"
command="$work/a home/.local/bin/ae"
versions="$work/a home/.local/share/assembly-engine"

# A package that is not the one the release lists is not installed.
printf '%064d  %s\n' 0 "$name" >"$work/release/SHA256SUMS"
refused sh "$installer"
[ ! -e "$command" ] || fail "a package with a wrong checksum was installed"

if command -v sha256sum >/dev/null 2>&1; then
  (cd "$work/release" && sha256sum "$name" >SHA256SUMS)
else
  (cd "$work/release" && shasum -a 256 "$name" >SHA256SUMS)
fi
# A second install replaces the first.
run sh "$installer"
run sh "$installer"
same "the version" "$(clean ae --version)" "ae $version"
same "what the installs left" "$(ls -A "$versions")" "$(basename "$name" .tar.gz)"

# Another program called ae stays.
mkdir "$work/other"
printf 'other\n' >"$work/other/ae"
refused env AE_BIN="$work/other" sh "$installer"
same "the other program" "$(cat "$work/other/ae")" other

# The plan is the one the fixture holds, but for the manifest, which names the build of the engine.
cp "$fixture"/*.ae "$work/site/"
mkdir "$work/site/.ae"
cp -R "$fixture/.ae/snapshots" "$fixture/.ae/registry" "$work/site/.ae/"
cd "$work/site"
snapshot=$(basename .ae/snapshots/*.json .json)
registry=$(basename .ae/registry/*.json .json)
run ae explain AE3004
run ae plan --snapshot "$snapshot" --registry "$registry"
diff -r -x manifest.json "$fixture/.ae/plans" .ae/plans >>"$report" 2>&1 \
  || fail "the plan is not the fixture's"

# The block pack in the package loads as a component of the site.
run ae component add --file "$versions/$(basename "$name" .tar.gz)/packs/vanilla-1.20.1/vanilla-1.20.1.jar"
run ae plan --snapshot "$snapshot" --registry "$registry"
run ae fmt
run ae fmt --check
