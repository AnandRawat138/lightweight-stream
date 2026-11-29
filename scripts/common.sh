#!/usr/bin/env bash
# Shared helpers: locate Java/Maven and build the jar if needed.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
JAVA="${JAVA_HOME:+$JAVA_HOME/bin/}java"
MVN="${MVN:-mvn}"
JAR="target/lwspe.jar"
build_if_needed() {
  if [ ! -f "$JAR" ] || [ -n "$(find src pom.xml -newer "$JAR" -print -quit 2>/dev/null)" ]; then
    echo ">> building $JAR"
    "$MVN" -q -B package -DskipTests
  fi
}
run_bench() { # name [--key=value ...]
  build_if_needed
  local name="$1"; shift
  echo ">> java -jar $JAR bench $name $*"
  "$JAVA" -jar "$JAR" bench "$name" "$@"
}
