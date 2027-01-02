#!/bin/sh
# Installs a package of ae with its install script and works on a site with it, as a person would on
# a machine that has no Java. Writes what ran to the report.
#
#   check.sh <archive> <install.sh> <plan directory fixture> <full heap world> <version> <report>
set -eu

archive=$1
installer=$2
fixture=$3
heap_world=$4
version=$5
report=$6

work=$(mktemp -d)
web=
trap '[ -z "$web" ] || kill "$web"; rm -rf "$work"' EXIT
trap 'exit 1' HUP INT TERM
: >"$report"

fail() {
  printf 'check: %s\n' "$1" >&2
  cat "$report" >&2
  exit 1
}

# Every program gets only the system's own folders and variables that would break a Java it is not
# meant for. The log is off, since on a Mac it goes to the home folder of the account, whatever HOME
# says.
clean() {
  env -i HOME="$work/a home" PATH="$work/a home/.local/bin:/usr/bin:/bin" AE_LOG=off \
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

# Lists the checksums of the packages in the release.
list_checksums() {
  if command -v sha256sum >/dev/null 2>&1; then
    (cd "$work/release" && sha256sum ./*.tar.gz)
  else
    (cd "$work/release" && shasum -a 256 ./*.tar.gz)
  fi | sed 's|\./||' >"$work/release/SHA256SUMS"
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

list_checksums
# A second install replaces the first.
run sh "$installer"
run sh "$installer"
same "the version" "$(clean ae --version)" "ae $version"
same "what the installs left" "$(ls -A "$versions")" "$(basename "$name" .tar.gz)
command-link"

# Without an address of someone's choice, curl may use nothing but https. This one only notes what
# it was asked.
mkdir "$work/tools"
cat >"$work/tools/curl" <<'END'
#!/bin/sh
printf '%s\n' "$*" >"$(dirname "$0")/asked.txt"
exit 1
END
chmod +x "$work/tools/curl"
refused env AE_DOWNLOADS= PATH="$work/tools:/usr/bin:/bin" sh "$installer"
case $(cat "$work/tools/asked.txt") in
  *"--proto =https --proto-redir =https "*" https://github.com/"*) ;;
  *) fail "the download may use more than https: $(cat "$work/tools/asked.txt")" ;;
esac

# Installs the version in use again with an mv that runs the given lines.
install_again_with() {
  mkdir -p "$work/moving"
  printf '#!/bin/sh\n%s\n' "$1" >"$work/moving/mv"
  chmod +x "$work/moving/mv"
  printf '$ install again\n' >>"$report"
  status=0
  clean env PATH="$work/moving:/usr/bin:/bin" sh "$installer" >>"$report" 2>&1 || status=$?
  same "the version after an install again" "$(clean ae --version)" "ae $version"
  same "what an install again left" "$(ls -A "$versions")" "$(basename "$name" .tar.gz)
command-link"
}

# The signal comes when the version in use has been moved away and its replacement is not there yet.
# shellcheck disable=SC2016
install_again_with '/bin/mv "$@"
case $2 in */previous) kill -TERM "$PPID" ;; esac'
same "the status of an install with a signal while it switches" "$status" 0
# The replacement cannot be moved into place.
# shellcheck disable=SC2016
install_again_with 'case $1 in */.install.*/ae-*) exit 1 ;; esac
exec /bin/mv "$@"'
same "the status of an install that cannot switch" "$status" 1

# Another program called ae stays.
mkdir "$work/other"
printf 'other\n' >"$work/other/ae"
refused env AE_BIN="$work/other" sh "$installer"
same "the other program" "$(cat "$work/other/ae")" other

# Retain the original inputs and convert them with the installed command before planning.
cp "$fixture"/*.ae "$work/site/"
mkdir "$work/site/.ae"
cp -R "$fixture/.ae/snapshots" "$fixture/.ae/registry" "$work/site/.ae/"
cd "$work/site"
snapshot=$(basename .ae/snapshots/*.json .json)
registry=$(basename .ae/registry/*.json .json)
run ae explain AE3004
preview=$(clean ae world convert --assembly bay --preview --json) || fail "preview failed"
fingerprint=$(printf '%s\n' "$preview" | sed -n 's/.*"fingerprint":"\(sha256:[0-9a-f]*\)".*/\1/p')
run ae world convert --assembly bay --confirm "$fingerprint"
run ae plan --assembly bay --snapshot "$snapshot" --registry "$registry"

# The one-box fixture has one owner and no co-owners. Compare all plan files but the manifest
# after qualifying that owner, retaining the exact cell contents, order and registry bytes.
mkdir "$work/expected"
cp -R "$fixture/.ae/plans/"*/. "$work/expected/"
sed 's/"element":"floor"/"element":"bay.floor"/g' "$work/expected/cells/c.0.0.json" \
  >"$work/expected/cells/qualified"
mv "$work/expected/cells/qualified" "$work/expected/cells/c.0.0.json"
diff -r -x manifest.json "$work/expected" .ae-world/plans/* >>"$report" 2>&1 \
  || fail "the plan differs from the fixture"
grep -q '"assembly":"bay"' .ae-world/plans/*/manifest.json || fail "missing assembly"
grep -q '"world":"hall"' .ae-world/plans/*/manifest.json || fail "missing world"

# The block pack in the package loads as a component of the site.
run ae component add --file "$versions/$(basename "$name" .tar.gz)/packs/vanilla-1.20.1/vanilla-1.20.1.jar"
run ae plan --assembly bay --snapshot "$snapshot" --registry "$registry"
run ae fmt
run ae fmt --check

# A plan that fills its heap says how much it had and names the setting that gives it more, and the
# same plan goes through with the value it names.
cp -R "$heap_world" "$work/full"
cd "$work/full"
heap_snapshot=$(basename .ae-world/snapshots/*.json .json)
heap_registry=$(basename .ae-world/registry/*.json .json)
plan_with_heap() {
  clean env AE_PLAN_MAX_HEAP="$1" ae plan --assembly bay --snapshot "$heap_snapshot" \
    --registry "$heap_registry" >"$work/full.txt" 2>&1
}
status=0
plan_with_heap 64m || status=$?
cat "$work/full.txt" >>"$report"
same "the status of a plan with a full heap" "$status" 3
same "what a plan with a full heap says" "$(cat "$work/full.txt")" "engine fault fits-in-memory: \
This command used all of its 64 MiB of Java memory. A large snapshot is the usual cause. Run it \
again with more, for example AE_PLAN_MAX_HEAP=128m, but less than this computer has, or use a \
snapshot of a smaller area."
plan_with_heap 128m \
  || fail "the plan failed with the setting the message names: $(cat "$work/full.txt")"
cd "$work/site"

# Puts a newer version in the release: a package whose ae runs the given lines.
newer=999999.0.0
newer_name=ae-$newer${name#"ae-$version"}
release_newer() {
  mkdir -p "$work/newer/${newer_name%.tar.gz}"
  printf '#!/bin/sh\n%s\n' "$1" >"$work/newer/${newer_name%.tar.gz}/ae"
  chmod +x "$work/newer/${newer_name%.tar.gz}/ae"
  tar -czf "$work/release/$newer_name" -C "$work/newer" "${newer_name%.tar.gz}"
  list_checksums
}

# The update ends with the finding and its help, and the old version is the one in use.
not_updated() {
  # The help names a command, which is not one to run here.
  # shellcheck disable=SC2016
  case $1 in
    no_answer) help='Check the connection and try again.' ;;
    no_terminal) help='Run `ae update --yes`.' ;;
    not_installed) help='The old version is still in use.' ;;
  esac
  cause=$1
  shift
  printf '$ %s (%s)\n' "$*" "$cause" >>"$report"
  if clean "$@" </dev/null >"$work/update.txt" 2>&1; then
    fail "$* must fail"
  fi
  cat "$work/update.txt" >>"$report"
  grep -q AE8031 "$work/update.txt" || fail "$* must end with the finding"
  grep -qF "= help: $help" "$work/update.txt" || fail "$* must give the help of $cause"
  same "the version after $cause" "$(clean ae --version)" "ae $version"
}

mkdir "$work/web"
printf '{"format": "releases-1", "releases": {"ae": "%s"}}\n' "$newer" >"$work/web/newer.json"
printf '{"format": "releases-1", "releases": {"ae": "%s"}}\n' "$version" >"$work/web/same.json"
# The loop below may read the file before the server has opened it.
: >"$work/web.txt"
env -i "$versions/$(basename "$name" .tar.gz)/jdk/bin/jwebserver" \
  -b 127.0.0.1 -p 0 -d "$work/web" >"$work/web.txt" 2>&1 &
web=$!
address=
tries=0
while [ -z "$address" ]; do
  address=$(sed -n 's|^URL \(http://127.0.0.1:[0-9]*/\).*|\1|p' "$work/web.txt")
  tries=$((tries + 1))
  [ "$tries" -le 300 ] || fail "the web server did not start: $(cat "$work/web.txt")"
  sleep 0.1
done
releases=AE_RELEASES=${address}newer.json

release_newer "echo ae $newer"
# Without the variable this would ask the public file.
not_updated no_answer env AE_RELEASES= ae update --yes
not_updated no_answer env "AE_RELEASES=${address}missing.json" ae update --yes
not_updated no_terminal env "$releases" ae update
printf '%064d  %s\n' 0 "$newer_name" >"$work/release/SHA256SUMS"
not_updated not_installed env "$releases" ae update --yes
# The package cannot be downloaded.
not_updated not_installed env "$releases" AE_DOWNLOADS="file://$work/nowhere" ae update --yes
grep -qx "install: Could not download file://$work/nowhere/SHA256SUMS" "$work/update.txt" \
  || fail "the script does not say what it could not download"
# The package holds another version than its name says.
release_newer "echo ae $version"
not_updated not_installed env "$releases" ae update --yes
same "what the failed updates left" "$(ls -A "$versions")" "$(basename "$name" .tar.gz)
command-link"

# A signal stops the script after the download, as late as it can before the switch.
release_newer "kill -TERM \"\$(cat '$work/script.pid')\"; echo ae $newer"
refused env AE_VERSION="$newer" sh -c 'echo $$ >"$1"; . "$2"' sh "$work/script.pid" "$installer"
same "the version after an interruption" "$(clean ae --version)" "ae $version"
same "what the interruption left" "$(ls -A "$versions")" "$(basename "$name" .tar.gz)
command-link"

# A signal to ae update alone stops the script too. The new ae answers only after the update ended.
release_newer "read -r update <'$work/update.pid'
kill -TERM \"\$update\"
while kill -0 \"\$update\" 2>/dev/null; do sleep 0.1; done
echo ae $newer"
refused env "$releases" sh -c 'echo $$ >"$1"; exec ae update --yes' sh "$work/update.pid"
tries=0
while [ -n "$(find "$versions" -maxdepth 1 -name '.install*')" ]; do
  tries=$((tries + 1))
  [ "$tries" -le 300 ] || fail "the script goes on after the update ended"
  sleep 0.1
done
same "the version after the update was ended" "$(clean ae --version)" "ae $version"
same "what the ended update left" "$(ls -A "$versions")" "$(basename "$name" .tar.gz)
command-link"

# An install that cannot make its link leaves the one in use and the record of it.
mkdir "$work/locked"
chmod 555 "$work/locked"
if [ ! -w "$work/locked" ]; then
  refused env AE_BIN="$work/locked" sh "$installer"
  same "the recorded link" "$(cat "$versions/command-link")" "$command"
fi
refused env AE_BIN=bin sh "$installer"
# A link that leads to a folder is not one a rename can replace, even the folder of a version.
mkdir "$work/folder"
ln -s "$versions/$(basename "$name" .tar.gz)" "$work/folder/ae"
refused env AE_BIN="$work/folder" sh "$installer"
same "what is in the folder of versions" "$(ls -A "$versions")" "$(basename "$name" .tar.gz)
command-link"

# The reader of the output goes away before the script has written its last line.
release_newer "sleep 2; echo ae $newer"
# shellcheck disable=SC2016
clean env "$releases" sh -c '{ ae update --yes 2>&1; echo $? >"$1"; } | head -n 3' \
  sh "$work/status" >>"$report"
same "the status without a reader" "$(cat "$work/status")" 0
same "the version after an update without a reader" "$(clean ae --version)" "ae $newer"
clean ln -sf "$versions/$(basename "$name" .tar.gz)/ae" "$command"

release_newer "echo ae $newer"
run env "$releases" ae update --yes
same "the version after the update" "$(clean ae --version)" "ae $newer"
# The old copy is still there, but it is not the one in use.
refused env "$releases" "$versions/$(basename "$name" .tar.gz)/ae" update --yes
back=$(sed -n "s/^To go back to ae $version: //p" "$report")
[ -n "$back" ] || fail "the update does not say how to go back"
run sh -c "$back"
same "the version after going back" "$(clean ae --version)" "ae $version"
run env "AE_RELEASES=${address}same.json" ae update
tail -n 1 "$report" | grep -qx "ae $version is the newest version." \
  || fail "the update does not say that nothing is newer"

# The notice keeps its files in the home folder of the account on a Mac, whatever HOME says, so
# these runs tell Java another one. The launcher of the package would take that variable away.
cat >"$work/ae-at-home" <<END
#!/bin/sh
unset JAVA_TOOL_OPTIONS
export JDK_JAVA_OPTIONS='"-Duser.home=$work/a home"'
copy='$versions/$(basename "$name" .tar.gz)'
exec "\$copy/libexec/ae-java" "\$copy/jdk/bin/java" "\$copy/lib" "\$@"
END
cat >"$work/ae-with-error-file" <<END
#!/bin/sh
exec "$work/ae-at-home" "\$@" 2>"$work/errors.txt"
END
chmod +x "$work/ae-at-home" "$work/ae-with-error-file"
ae_on_terminal=$work/ae-at-home

# Runs ae in a pipe, or with a terminal as its input, output and error output. What it said is in
# said.txt, without what the terminal and Java add.
in_pipe() {
  printf '$ %s (in a pipe)\n' "$*" >>"$report"
  clean env "$releases" "$work/ae-at-home" "$@" </dev/null >"$work/raw.txt" 2>&1 \
    || fail "$* failed: $(cat "$work/raw.txt")"
  said
}
on_terminal() {
  printf '$ %s (on a terminal)\n' "$*" >>"$report"
  if [ "$(uname)" = Darwin ]; then
    clean env "$releases" script -q /dev/null "$ae_on_terminal" "$@" </dev/null >"$work/raw.txt"
  else
    clean env "$releases" script -qec "$ae_on_terminal $*" /dev/null </dev/null >"$work/raw.txt"
  fi || fail "$* failed on a terminal: $(cat "$work/raw.txt")"
  said
}
said() {
  tr -d '\r\b' <"$work/raw.txt" | sed -e 's/^^D//' -e '/^NOTE: Picked up JDK_JAVA_OPTIONS/d' \
    >"$work/said.txt"
  cat "$work/said.txt" >>"$report"
}

# The day is read only for the notice, after the command. The same plan with and without it gives
# the same files and the same output, and the notice is the one line more.
# shellcheck disable=SC2016
notice="ae $newer is out. Run \`ae update\` to install it, or \`ae update --notice off\` to hide this."
plan="plan --assembly bay --snapshot $snapshot --registry $registry"
cp -R "$work/site" "$work/site-on-terminal"
# shellcheck disable=SC2086
in_pipe $plan
cp "$work/said.txt" "$work/expected.txt"
printf '%s\n' "$notice" >>"$work/expected.txt"
cd "$work/site-on-terminal"
# shellcheck disable=SC2086
on_terminal $plan
same "a plan on a terminal" "$(cat "$work/said.txt")" "$(cat "$work/expected.txt")"
diff -r "$work/site" "$work/site-on-terminal" >>"$report" 2>&1 \
  || fail "a plan with the notice leaves other files"

on_terminal --version
same "a second command on the same day" "$(cat "$work/said.txt")" "ae $version"
checked=$(find "$work/a home" -name update-check.json)
rm "$checked"
in_pipe --version
same "a command in a pipe" "$(cat "$work/said.txt")" "ae $version"
ae_on_terminal=$work/ae-with-error-file
on_terminal --version
ae_on_terminal=$work/ae-at-home
same "a command with its errors in a file" "$(cat "$work/said.txt")" "ae $version"
same "the file with the errors" "$(grep -v '^NOTE: Picked up JDK_JAVA_OPTIONS' "$work/errors.txt")" ""
on_terminal update --notice off
on_terminal --version
same "a command with the notice off" "$(cat "$work/said.txt")" "ae $version"
[ ! -e "$checked" ] || fail "a command asked for the newest version when it should not"
on_terminal update --notice on
on_terminal --version
same "a command with the notice on" "$(cat "$work/said.txt")" "ae $version
$notice"
