#!/usr/bin/env bash
#
# Allocation and wall-clock harness for the JSON decode path — the entry point
# for scripts/alloc-bench.sc, which holds the measurement methodology and its
# limitations. Read that header before quoting any number this prints.
#
#   scripts/alloc-bench.sh                       # every operation
#   scripts/alloc-bench.sh timestamps repo       # only operations whose name contains one of these
#   scripts/alloc-bench.sh --rounds=11 --scale=4 # more rounds, four times the iterations
#   scripts/alloc-bench.sh --help                # the harness's own header, in full
#
# This is NOT part of verify.sh and must not become part of it: it is a
# measurement tool, not a gate, and a timing assertion in CI is a flaky test.
# Run it by hand before and after a change and quote both numbers.
#
# Why a wrapper exists at all: the harness names types from `modules.codec`, so
# it needs that module's classes and its jsoniter dependency on the classpath at
# COMPILE time, and a Scala script cannot put them there for itself. This script
# asks Mill where they are (`./mill show modules.codec.runClasspath`, which
# compiles the module first if it is stale) and hands the answer to scala-cli.
#
# Exit codes are the harness's own: 0 measured, 2 could not measure.

set -euo pipefail

cd "$(dirname "$0")/.."

readonly MILL="./mill"
readonly HARNESS="scripts/alloc-bench.sc"

for arg in "$@"; do
  case "$arg" in
    # Print the harness's header block, whatever length it has grown to. A fixed
    # line range goes stale the first time somebody documents a new operation.
    -h|--help)
      awk 'NR > 1 && /^\/\//{ sub(/^\/\/ ?/, ""); print; next } NR > 1 && NF { exit }' "$HARNESS"
      exit 0
      ;;
  esac
done

command -v scala-cli >/dev/null 2>&1 || {
  echo "alloc-bench: scala-cli is not on PATH — the same tool scripts/crap.sc needs" >&2
  exit 2
}

command -v jq >/dev/null 2>&1 || {
  echo "alloc-bench: jq is not on PATH — needed to parse Mill's runClasspath JSON" >&2
  exit 2
}

# Align the JVM with .mill-jvm-version (matching scripts/site.sh). The codec
# classes are compiled with -java-output-version:25, so scala-cli cannot load
# them on an older ambient java.
readonly JVM_PIN_FILE="$PWD/.mill-jvm-version"
[[ -f "$JVM_PIN_FILE" ]] || {
  echo "alloc-bench: $JVM_PIN_FILE is missing, and this script takes its JDK from that file" >&2
  exit 2
}

jvm_pin=$(tr -d '[:space:]' < "$JVM_PIN_FILE")
jvm_want=${jvm_pin##*:}
jvm_want=${jvm_want%%.*}

jvm_raw=$(java -version 2>&1 || true)
jvm_have=$(printf '%s\n' "$jvm_raw" | sed -nE '1s/.*"([0-9]+).*/\1/p')

if [[ "$jvm_want" =~ ^[0-9]+$ ]] && [[ "$jvm_have" =~ ^[0-9]+$ ]] && (( jvm_have >= jvm_want )); then
  : # ambient java satisfies the pin; leave PATH alone
else
  command -v cs >/dev/null 2>&1 || {
    echo "alloc-bench: ambient java is ${jvm_have:-none} (need >= $jvm_want from .mill-jvm-version) and 'cs' is not on PATH to resolve $jvm_pin" >&2
    exit 2
  }
  jvm_home=$(cs java-home --jvm "$jvm_pin") || {
    echo "alloc-bench: could not resolve the JDK pinned in .mill-jvm-version ($jvm_pin), and the ambient java is ${jvm_have:-none}" >&2
    exit 2
  }
  export JAVA_HOME="$jvm_home"
  export PATH="$JAVA_HOME/bin:$PATH"
fi

# `show` prints a JSON array whose entries are Mill path references, e.g.
#   "qref:v1:3cca3705:/home/…/jsoniter-scala-core_3-2.40.1.jar" (Mill 1.1)
#   "qref:v1:8800334a::$COURSIER/https/…/jsoniter-scala-core_3-2.45.0.jar" (Mill 1.4+)
# Mill's progress output goes to stderr and is kept: if the build fails, its
# message is what explains why.
if [[ -n "${COURSIER_CACHE:-}" ]]; then
  coursier_dir="$COURSIER_CACHE"
elif [[ "$(uname -s)" == "Darwin" ]]; then
  coursier_dir="$HOME/Library/Caches/Coursier/v1"
else
  coursier_dir="${XDG_CACHE_HOME:-$HOME/.cache}/coursier/v1"
fi
while [[ "$coursier_dir" != "/" && "$coursier_dir" == */ ]]; do
  coursier_dir="${coursier_dir%/}"
done

mill_out_dir="${MILL_OUTPUT_DIR:-$PWD/out}"
while [[ "$mill_out_dir" == ./* ]]; do
  mill_out_dir="${mill_out_dir#./}"
done
if [[ "$mill_out_dir" == "." ]]; then
  mill_out_dir="$PWD"
elif [[ "$mill_out_dir" != /* ]]; then
  mill_out_dir="$PWD/$mill_out_dir"
fi
while [[ "$mill_out_dir" != "/" && "$mill_out_dir" == */ ]]; do
  mill_out_dir="${mill_out_dir%/}"
done

classpath=$(
  "$MILL" show modules.codec.runClasspath |
    jq -r 'if type == "object" then .value else . end | .[]' |
    awk -v ws="$PWD" -v mo="$mill_out_dir" -v cs="$coursier_dir" '
      {
        sub(/^q?ref:v[0-9]+:[0-9a-fA-F]+:([0-9a-fA-F]*:)?/, "")
        if ($0 == "$WORKSPACE")                 $0 = ws
        else if (index($0, "$WORKSPACE/") == 1) $0 = ws substr($0, 11)
        else if ($0 == "$MILL_OUT")             $0 = mo
        else if (index($0, "$MILL_OUT/") == 1)  $0 = mo substr($0, 10)
        else if ($0 == "$COURSIER")             $0 = cs
        else if (index($0, "$COURSIER/") == 1)  $0 = cs substr($0, 10)
        if (substr($0, 1, 1) == "$") {
          printf "alloc-bench: unexpanded Mill PathRef placeholder: %s\n", $0 > "/dev/stderr"
          exit 1
        }
        print
      }
    ' |
    grep -vE '/(scala-library|scala3-library_3)-[0-9.]+\.jar$' |
    paste -sd: -
) || {
  echo "alloc-bench: could not resolve modules.codec.runClasspath (see above)" >&2
  exit 2
}

[[ -n "$classpath" ]] || {
  echo "alloc-bench: modules.codec.runClasspath came back empty" >&2
  exit 2
}

# The two standard-library jars are dropped above because scala-cli puts its own
# on the classpath, and two copies make the compiler warn that several versions
# of the standard library are present — noise on every single run.

exec scala-cli run "$HARNESS" --server=false --extra-jars "$classpath" -- "$@"
