#!/usr/bin/env bash
# 零依赖 core 单测 runner：javac 编译 main+test，逐个跑 *Test 的 main。
set -u
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$ROOT/build/core-test-classes"
rm -rf "$OUT" && mkdir -p "$OUT"
SRC=$(find "$ROOT/core/src/main/java" "$ROOT/core/src/test/java" -name '*.java')
javac -encoding UTF-8 -d "$OUT" $SRC || { echo "COMPILE FAILED"; exit 2; }
rc=0
for T in $(cd "$ROOT/core/src/test/java" && find . -name '*Test.java' | sed 's|^\./||; s|\.java$||; s|/|.|g' | sort); do
  echo "== $T"
  java -cp "$OUT" "$T" || rc=1
done
exit $rc
