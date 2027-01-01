#!/bin/sh
# Starts a new Minecraft server with the sync mod, on the oldest Fabric Loader the mod says it runs
# on, and works on its world with a package of ae. The unit tests run without the loader and without
# the game's own start, so only this finds a mod that the loader cannot read or ae cannot reach.
#
# Needs a network, curl, unzip and Java 17 or 21. The oldest loader can't read the classes of
# Java 25. Starting the server accepts the Minecraft EULA.
#
#   check.sh <package of ae> <sync mod jar>
set -eu

if [ $# -ne 2 ]; then
  echo 'usage: check.sh <package of ae> <sync mod jar>' >&2
  exit 2
fi
archive=$1
mod=$2

game=1.20.1
# The launcher is a version of its own. From 2.0.1 it tells Java to prefer the system's addresses,
# which changes what Java takes for the loopback address.
installer=2.0.1
sync_port=28760
game_port=25760

work=$(mktemp -d)
server=
stop() {
  if [ -n "$server" ]; then
    kill "$server" 2>/dev/null || true
    wait "$server" 2>/dev/null || true
    server=
  fi
}
trap 'stop; rm -rf "$work"' EXIT
trap 'exit 1' HUP INT TERM

fail() {
  printf 'check: %s\n' "$1" >&2
  if [ -f "$work/server/console.txt" ]; then
    grep -v '^[[:space:]]at ' "$work/server/console.txt" | tail -n 40 >&2
  fi
  exit 1
}

# Runs ae at the world root and keeps what it printed.
ae() {
  printf '$ ae %s\n' "$*"
  (cd "$work/world" && "$work/ae/ae" "$@") >"$work/output.txt" 2>&1 || {
    cat "$work/output.txt"
    fail "ae $1 failed"
  }
  cat "$work/output.txt"
}

# The name of the content that a fetch stored.
stored() {
  sed -n "s|^stored: \\.ae-world/$1/\\([0-9a-f]*\\)\\.json$|\\1|p" "$work/output.txt"
}

printed() {
  grep -q "$1" "$work/output.txt" || fail "ae did not print '$1'"
}

# The build writes `>=` with escapes in the jar.
loader=$(unzip -p "$mod" fabric.mod.json | sed -e 's/\\u003e/>/g' -e 's/\\u003d/=/g' \
  | sed -n 's/.*"fabricloader": *">=\([0-9.]*\)".*/\1/p')
[ -n "$loader" ] || fail "the mod names no oldest loader"

mkdir -p "$work/ae" "$work/world" "$work/server/mods" "$work/server/config"
tar -xzf "$archive" -C "$work/ae" --strip-components 1
cp "$mod" "$work/server/mods/"
curl -fsSL --retry 3 -o "$work/server/server.jar" \
  "https://meta.fabricmc.net/v2/versions/loader/$game/$loader/$installer/server/jar"
# Every run has the same ground, with no village where the floor goes.
cat >"$work/server/server.properties" <<END
level-type=minecraft:flat
level-seed=1
generate-structures=false
online-mode=false
server-ip=127.0.0.1
server-port=$game_port
END
cat >"$work/server/config/assembly-sync.properties" <<END
key = check-key
backup_schedule = none, the world is thrown away
port = $sync_port
END
echo 'eula=true' >"$work/server/eula.txt"

java -version 2>&1 | head -n 1
printf 'Minecraft %s, Fabric Loader %s\n' "$game" "$loader"
(cd "$work/server" && exec java -Xmx2G -jar server.jar nogui) >"$work/server/console.txt" 2>&1 &
server=$!
seconds=0
until grep -q 'Done (' "$work/server/console.txt"; do
  kill -0 "$server" 2>/dev/null || fail "the server stopped before it was up"
  [ "$seconds" -lt 300 ] || fail "the server was not up after 5 minutes"
  sleep 1
  seconds=$((seconds + 1))
done

cat >"$work/world/site.ae" <<END
site hall {
  language = 1
  dimension = "minecraft:overworld"
  bounds = { min = [0, -64, 0] max = [15, 15, 15] }
}
END
# Glass lets light through, so the grass under it stays grass until the rollback.
cat >"$work/world/floor.ae" <<END
cells floor {
  box = { min = [0, -60, 0] max = [15, -60, 15] }
  block = "minecraft:glass"
}
END
ae world convert --assembly bay --preview --json
fingerprint=$(sed -n 's/.*"fingerprint":"\(sha256:[0-9a-f]*\)".*/\1/p' "$work/output.txt")
[ -n "$fingerprint" ] || fail "the conversion preview has no fingerprint"
ae world convert --assembly bay --confirm "$fingerprint"

cat >"$work/world/servers.json" <<END
{
  "check": {
    "port": $sync_port,
    "key": "check-key",
    "sandbox": true,
    "sites": ["$(cd "$work/world" && pwd -P)"]
  }
}
END

# Fetches the chunk and keeps its blocks in a file of the given name. The game's time is left out,
# since it goes on between two fetches.
fetch_blocks() {
  ae fetch snapshot --servers servers.json --server check --dimension minecraft:overworld \
    --cx 0 --cz 0 --count-x 1 --count-z 1
  snapshot=$(stored snapshots)
  sed 's/,"tick":[0-9]*}$/}/' "$work/world/.ae-world/snapshots/$snapshot.json" >"$work/$1"
  grep -q '"status":"ok"' "$work/$1" || fail "the snapshot holds no chunk"
}

ae info --servers servers.json --server check
ae fetch registry --servers servers.json --server check
registry=$(stored registry)
fetch_blocks before
ae plan --assembly bay --snapshot "$snapshot" --registry "$registry"
plan=$(sed -n 's|^planned: \.ae-world/plans/||p' "$work/output.txt")

ae apply "$plan" --servers servers.json --server check
printed '^applied: \.ae-world/history/entries/r-000000000001$'
fetch_blocks applied
grep -q '"block":"minecraft:glass"' "$work/applied" || fail "the apply set no block of the plan"

ae rollback r-000000000001 --servers servers.json --server check
printed '^rolled back: \.ae-world/history/entries/r-000000000002$'
fetch_blocks after
cmp -s "$work/before" "$work/after" || fail "the rollback did not bring back the blocks"

# The mod brings no logging of its own, so only a real server shows that its lines are kept.
grep -q 'Assembly sync listens on' "$work/server/logs/latest.log" \
  || fail "the server's log file has no line of the mod"
echo 'check: passed'
