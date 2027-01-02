#!/bin/sh
# Installs ae @version@ for the person who runs it, on macOS or Linux. It needs no administrator
# rights and no Java.
#
#   AE_HOME       where versions are kept, by default ~/.local/share/assembly-engine
#   AE_BIN        where the ae command is linked, by default ~/.local/bin
#   AE_DOWNLOADS  the address of the folder that holds the release's files
#   AE_VERSION    the version to install, by default @version@
#
# To uninstall, delete the link and the folder of versions.
set -eu

version=${AE_VERSION:-@version@}

fail() {
  printf 'install: %s\n' "$1" >&2
  exit 1
}

system() {
  case $(uname -s) in
    Darwin) os=macos ;;
    Linux) os=linux ;;
    *) fail "ae $version is available for macOS and Linux, not for $(uname -s)." ;;
  esac
  case $(uname -m) in
    arm64 | aarch64) processor=arm64 ;;
    x86_64 | amd64) processor=x64 ;;
    *) fail "ae $version is available for arm64 and x64 processors, not for $(uname -m)." ;;
  esac
  # A shell that runs under Rosetta says x86_64 on Apple silicon.
  if [ "$os" = macos ] && [ "$(sysctl -n sysctl.proc_translated 2>/dev/null || true)" = 1 ]; then
    processor=arm64
  fi
  # The runtime is linked to glibc.
  if [ "$os" = linux ] && ls /lib/ld-musl-* >/dev/null 2>&1; then
    fail "ae $version needs a Linux system with glibc, and this one uses musl."
  fi
  printf '%s-%s\n' "$os" "$processor"
}

checksum() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$1"
  else
    shasum -a 256 "$1"
  fi | cut -d ' ' -f 1
}

# The release's own address may lead only to https. Another address is the choice of who set it.
download() {
  if [ -n "${AE_DOWNLOADS:-}" ]; then
    fetch "$1" "$2"
  else
    fetch "$1" "$2" --proto '=https' --proto-redir '=https'
  fi || fail "Could not download $1"
  # With --retry, curl 8.14.1, which macOS has, also exits with 0 after a failure.
  [ -s "$2" ] || fail "Could not download $1"
}

# A shell acts on a signal only when the program it waits for has ended, so a download that stands
# still has to end by itself.
fetch() {
  address=$1
  file=$2
  shift 2
  curl -fsSL "$@" --connect-timeout 30 --speed-limit 1 --speed-time 30 --retry 3 \
    -o "$file" "$address"
}

# The whole script is read before main runs, so a download that stops early installs nothing.
main() {
  command -v curl >/dev/null 2>&1 || fail "curl is needed to download ae."
  package=ae-$version-$(system)
  downloads=${AE_DOWNLOADS:-https://github.com/AssemblyEngineers/assembly-engine/releases/download/ae-$version}
  home=${AE_HOME:-$HOME/.local/share/assembly-engine}
  bin=${AE_BIN:-$HOME/.local/bin}
  # Java separates the folders it loads code from with a colon.
  case $home in
    *:*) fail "The folder $home has a colon in its name, which Java cannot use." ;;
    /*) ;;
    *) fail "AE_HOME must be a full path, not $home" ;;
  esac
  case $bin in
    /*) ;;
    *) fail "AE_BIN must be a full path, not $bin" ;;
  esac

  # An ae that some other tool or a checkout put there is not this script's to replace.
  link=$bin/ae
  if [ -d "$link" ]; then
    # A rename would put the new link inside the folder.
    fail "$link is a folder. Remove it, or set AE_BIN to another folder."
  elif [ -L "$link" ]; then
    case $(readlink "$link") in
      "$home"/*) ;;
      *) fail "$link leads to $(readlink "$link"). Remove it, or set AE_BIN to another folder." ;;
    esac
  elif [ -e "$link" ]; then
    fail "$link is another program. Remove it, or set AE_BIN to another folder."
  fi

  mkdir -p "$home" "$bin"
  work=$(mktemp -d "$home/.install.XXXXXX")
  next=$link.$$
  trap 'rm -rf "$work" "$next"' EXIT
  # Some shells skip the cleaning up when a signal without a trap ends them.
  trap 'exit 1' HUP INT PIPE TERM

  printf 'Downloading ae %s\n' "$version"
  download "$downloads/SHA256SUMS" "$work/SHA256SUMS"
  download "$downloads/$package.tar.gz" "$work/package.tar.gz"
  expected=$(awk -v name="$package.tar.gz" '$2 == name { print $1 }' "$work/SHA256SUMS")
  [ -n "$expected" ] || fail "The release lists no checksum for $package.tar.gz"
  [ "$(checksum "$work/package.tar.gz")" = "$expected" ] \
    || fail "The checksum of $package.tar.gz is wrong, so nothing was installed."

  tar -xzf "$work/package.tar.gz" -C "$work"
  installed=$("$work/$package/ae" --version) || fail "ae does not run on this system."
  [ "$installed" = "ae $version" ] \
    || fail "The package holds $installed, not ae $version, so nothing was installed."

  # The link and the record of it are made ready first, so that a folder that cannot be written
  # leaves everything as it was.
  ln -s "$home/$package/ae" "$next"
  printf '%s\n' "$link" >"$work/command-link"
  # From here on a signal could leave a half of each version, and an install that has switched must
  # not look failed.
  trap '' HUP INT PIPE TERM
  # Another install of the same version is moved out of the way first and deleted with the rest. It
  # can be the one in use, so it comes back if the new one cannot take its place.
  if [ -e "$home/$package" ]; then
    mv "$home/$package" "$work/previous"
  fi
  if ! mv "$work/$package" "$home/$package"; then
    [ ! -e "$work/previous" ] || mv "$work/previous" "$home/$package"
    fail "Could not put ae $version in $home"
  fi
  # ae update finds the link here, and so knows that this script installed the copy.
  mv -f "$work/command-link" "$home/command-link"
  # A rename replaces the link in one step, so ae is there at every moment.
  mv -f "$next" "$link"

  installed_at 2>/dev/null || true
}

installed_at() {
  printf 'Installed ae %s at %s\n' "$version" "$link"
  case :$PATH: in
    *:"$bin":*) ;;
    *) printf 'Add %s to your PATH to run it as ae.\n' "$bin" ;;
  esac
}

main
