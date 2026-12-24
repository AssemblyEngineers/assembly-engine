#!/bin/sh
# Installs ae @version@ for the person who runs it, on macOS or Linux. It needs no administrator
# rights and no Java.
#
#   AE_HOME       where versions are kept, by default ~/.local/share/assembly-engine
#   AE_BIN        where the ae command is linked, by default ~/.local/bin
#   AE_DOWNLOADS  the address of the folder that holds the release's files
#
# To uninstall, delete the link and the folder of versions.
set -eu

version=@version@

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

download() {
  curl -fsSL --retry 3 -o "$2" "$1" || fail "Could not download $1"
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

  # An ae that some other tool or a checkout put there is not this script's to replace.
  link=$bin/ae
  if [ -L "$link" ]; then
    case $(readlink "$link") in
      "$home"/*) ;;
      *) fail "$link leads to $(readlink "$link"). Remove it, or set AE_BIN to another folder." ;;
    esac
  elif [ -e "$link" ]; then
    fail "$link is another program. Remove it, or set AE_BIN to another folder."
  fi

  mkdir -p "$home" "$bin"
  work=$(mktemp -d "$home/.install.XXXXXX")
  trap 'rm -rf "$work"' EXIT
  trap 'exit 1' HUP INT TERM

  printf 'Downloading ae %s\n' "$version"
  download "$downloads/SHA256SUMS" "$work/SHA256SUMS"
  download "$downloads/$package.tar.gz" "$work/package.tar.gz"
  expected=$(awk -v name="$package.tar.gz" '$2 == name { print $1 }' "$work/SHA256SUMS")
  [ -n "$expected" ] || fail "The release lists no checksum for $package.tar.gz"
  [ "$(checksum "$work/package.tar.gz")" = "$expected" ] \
    || fail "The checksum of $package.tar.gz is wrong, so nothing was installed."

  tar -xzf "$work/package.tar.gz" -C "$work"
  "$work/$package/ae" --version >/dev/null || fail "ae does not run on this system."

  # Another install of the same version is moved out of the way first and deleted with the rest.
  if [ -e "$home/$package" ]; then
    mv "$home/$package" "$work/previous"
  fi
  mv "$work/$package" "$home/$package"
  ln -sfn "$home/$package/ae" "$link"

  printf 'Installed ae %s at %s\n' "$version" "$link"
  case :$PATH: in
    *:"$bin":*) ;;
    *) printf 'Add %s to your PATH to run it as ae.\n' "$bin" ;;
  esac
}

main
