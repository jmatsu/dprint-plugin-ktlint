#!/usr/bin/env bash
# Builds a Gradle user home as a fresh CI runner has it in compose-samples' build-sample.yml: the restored
# caches/{modules-*,jars-*,build-cache-*} plus the wrapper distributions, which setup-gradle-style CI also restores;
# nothing else (no daemons, compiled build scripts or transforms).
# Usage: ci_home.sh <home to create> <home to take caches from> <build cache dir or ""> <CI gradle.properties>
set -euo pipefail
home=$1 source=$2 build_cache=$3 properties=$4

# Copy-on-write where the filesystem has it: Gradle writes to its metadata stores, so hard links would leak changes back.
copy() { if cp --version >/dev/null 2>&1; then cp -a --reflink=auto "$1" "$2"; else cp -cR "$1" "$2"; fi; }

rm -rf "$home"
mkdir -p "$home/caches"
for dir in "$source"/caches/modules-* "$source"/caches/jars-*; do copy "$dir" "$home/caches/"; done
copy "$source/wrapper" "$home/"
[[ -n $build_cache && -d $build_cache ]] && copy "$build_cache" "$home/caches/build-cache-1"
cp "$properties" "$home/gradle.properties"
