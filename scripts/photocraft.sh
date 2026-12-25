#!/usr/bin/env bash
# Puts PhotoCraft's source, at the commit this app uses and with rust/patches/photocraft.patch, into rust/photocraft.
# Cargo needs it there before anything else. PHOTOCRAFT_SOURCE names a repository to fetch from instead of GitHub.
set -euo pipefail
cd "$(dirname "$0")/../rust"
rev=25d9a58c068bbb9594c2d9cda7e066101e1ef653
patch="$PWD/patches/photocraft.patch"
want="$rev $(sha256sum < "$patch")"
if [ "$(cat photocraft/.git/fotocraft 2>/dev/null || true)" = "$want" ]; then exit 0; fi
if [ "$(git -C photocraft rev-parse --verify -q HEAD 2>/dev/null || true)" != "$rev" ] || [ ! -d photocraft/.git ]; then
    rm -rf photocraft
    mkdir photocraft
    git -C photocraft init -q
    git -C photocraft fetch -q --depth 1 "${PHOTOCRAFT_SOURCE:-https://github.com/storytold/photocraft}" "$rev"
    git -C photocraft checkout -q FETCH_HEAD
fi
# Only the files the patch changes are written, so Cargo builds no more than it has to.
git -C photocraft checkout -q -- .
git -C photocraft apply "$patch"
echo "$want" > photocraft/.git/fotocraft
