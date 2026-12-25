#!/usr/bin/env bash
# Fetches PhotoCraft's interface translations at the commit PhotoCraft names (craft-i18n.rev) and prints their folder.
set -euo pipefail
cd "$(dirname "$0")/../rust"
rev=3cce58e1cf01573ef18ab2d80680fa1678045cbb
dir="$PWD/target/craft-i18n"
if [ "$(git -C "$dir" rev-parse HEAD 2>/dev/null || true)" != "$rev" ] || [ ! -d "$dir/.git" ]; then
    rm -rf "$dir"
    mkdir -p "$dir"
    git -C "$dir" init -q
    git -C "$dir" fetch -q --depth 1 https://github.com/storytold/craft-i18n "$rev"
    git -C "$dir" checkout -q FETCH_HEAD
fi
echo "$dir"
