#!/usr/bin/env bash
#
# scripts/cpd.sh — duplicate-code gate (PLAN.md §6.4).
#
# PMD's Copy/Paste Detector over production Scala sources only. Test sources are
# exempt: fixture tables and golden-JSON setups repeat by design, and gating them
# would push people to obfuscate fixtures rather than deduplicate logic.
#
# VERIFIED, NOT ASSUMED: PMD 7.30.0 still ships a Scala module
# (lib/pmd-scala_2.13-7.30.0.jar, scalameta-based) and `scala` is listed by
# `pmd cpd -l`. It was run against modules/*/src on this repo and tokenised
# Scala 3 indentation syntax, `given`/`extension`, and end markers correctly —
# the duplications it reported are genuine ones in hand-written code, with no
# lexical errors on stderr. So this is a real gate, not a stub.
#
# Usage:
#   scripts/cpd.sh              # gate: non-zero if any duplication is found
#   scripts/cpd.sh --report     # print the findings, always exit 0
#
# Environment:
#   CPD_MIN_TOKENS   duplication length that counts (default below)
#   CPD_FORMAT       PMD renderer: text, csv, markdown, xml (default text)
#   PMD_VERSION      PMD release to use (default below)
#   PMD_SHA256       sha256 of pmd-dist-$PMD_VERSION-bin.zip. Required whenever
#                    PMD_VERSION is not the default: the checksum below belongs
#                    to that one release, and a download this script cannot
#                    verify is one it refuses to run. renovate.json proposes the
#                    version and the checksum together.
#   PMD_HOME         a pre-installed PMD directory; skips the download entirely

set -euo pipefail

cd "$(dirname "$0")/.."

# --- knobs -----------------------------------------------------------------

# PLAN.md §6.4: "fails on duplicated blocks > 40 tokens across production
# sources". Lowering this is a threshold change and needs an ADR, per the
# reviewer veto list in PLAN.md §8.
readonly MIN_TOKENS="${CPD_MIN_TOKENS:-40}"

# The version and the checksum are one pin, and move together: a PMD_VERSION
# other than the default has no checksum here, so it must arrive with its own
# PMD_SHA256 or the download is refused (see the install section). Both lines
# are read by renovate.json, which proposes the pair in one pull request.
readonly PMD_DEFAULT_VERSION="7.30.0"
readonly PMD_DEFAULT_SHA256="14fbf34dbcb51e895e27c33898cd6d7e9d028b1cc22ae23a5e8b100f7538446e"
readonly PMD_V="${PMD_VERSION:-$PMD_DEFAULT_VERSION}"
if [[ "$PMD_V" == "$PMD_DEFAULT_VERSION" ]]; then
  readonly PMD_SHA256="${PMD_SHA256:-$PMD_DEFAULT_SHA256}"
else
  readonly PMD_SHA256="${PMD_SHA256:-}"
fi
readonly FORMAT="${CPD_FORMAT:-text}"

# Production sources. modules/*/test/src is deliberately absent, and modules/it
# is the environmentally-unsuitable boundary — excluded from every quality run.
readonly SOURCE_DIRS=(
  modules/domain/src
  modules/core/src
  modules/codec/src
  modules/transport/src
  modules/client/src
)

# Project-local tool cache. out/ is already gitignored, so nothing lands outside
# the worktree and nothing shows up in `git status`.
readonly TOOL_DIR="out/tools"
readonly PMD_DIR="${PMD_HOME:-$TOOL_DIR/pmd-bin-$PMD_V}"
readonly PMD_URL="https://github.com/pmd/pmd/releases/download/pmd_releases%2F$PMD_V/pmd-dist-$PMD_V-bin.zip"

report_only=false
for arg in "$@"; do
  case "$arg" in
    --report) report_only=true ;;
    -h|--help) awk 'NR > 2 && /^#/ { sub(/^# ?/, ""); print; next } NR > 2 { exit }' "$0"; exit 0 ;;
    *) echo "cpd.sh: unknown option '$arg' (expected --report or --help)" >&2; exit 2 ;;
  esac
done

# --- install ---------------------------------------------------------------

if [[ ! -x "$PMD_DIR/bin/pmd" ]]; then
  if [[ -n "${PMD_HOME:-}" ]]; then
    echo "cpd.sh: PMD_HOME=$PMD_HOME has no bin/pmd" >&2
    exit 2
  fi
  # Refused before a byte is downloaded: the checksum below only knows the
  # default release, so any other version has to bring its own. Running an
  # unverified PMD would make the duplication gate depend on whatever the
  # download happened to be — the exact hole the checksum exists to close.
  if [[ -z "$PMD_SHA256" ]]; then
    echo "cpd.sh: PMD_VERSION=$PMD_V is not the pinned $PMD_DEFAULT_VERSION and no PMD_SHA256 was given" >&2
    echo "        — refusing to download a release this script cannot verify." >&2
    echo "        Either pass PMD_SHA256=<sha256 of pmd-dist-$PMD_V-bin.zip>, or point PMD_HOME at" >&2
    echo "        an installation you have verified yourself." >&2
    exit 2
  fi
  for tool in curl sha256sum unzip; do
    if ! command -v "$tool" >/dev/null 2>&1; then
      echo "cpd.sh: '$tool' is required to download and verify PMD $PMD_V (or set PMD_HOME)" >&2
      exit 2
    fi
  done
  echo "  fetching PMD $PMD_V into $TOOL_DIR (once) ..."
  mkdir -p "$TOOL_DIR"
  stage_dir=$(mktemp -d "$TOOL_DIR/.pmd-install.XXXXXX")
  trap 'rm -rf "$stage_dir"' EXIT
  zip="$stage_dir/pmd-dist-$PMD_V-bin.zip"
  if ! curl -fsSL -o "$zip" "$PMD_URL"; then
    echo "cpd.sh: could not download PMD $PMD_V from $PMD_URL" >&2
    echo "         (offline? install PMD yourself and re-run with PMD_HOME=/path/to/pmd-bin-$PMD_V)" >&2
    exit 2
  fi
  # Every download is verified — the default release against the checksum
  # pinned above, any other against the PMD_SHA256 the caller supplied.
  actual=$(sha256sum "$zip" | cut -d' ' -f1)
  if [[ "$actual" != "$PMD_SHA256" ]]; then
    echo "cpd.sh: checksum mismatch for $zip" >&2
    echo "         expected $PMD_SHA256" >&2
    echo "         actual   $actual" >&2
    exit 2
  fi
  unzip -q -o "$zip" -d "$stage_dir"
  rm -rf "$PMD_DIR"
  mv "$stage_dir/pmd-bin-$PMD_V" "$PMD_DIR"
  rm -rf "$stage_dir"
  trap - EXIT
fi

# Confirm the Scala module is present in this PMD build rather than discovering
# it is missing through an empty, green report.
cpd_help=$("$PMD_DIR/bin/pmd" cpd --help 2>&1 || true)
if ! grep -qE '(^|[ ,])scala([ ,]|$)' <<<"$cpd_help"; then
  echo "cpd.sh: PMD $PMD_V does not list 'scala' as a CPD language — refusing to report a" >&2
  echo "        vacuous pass. Pin a PMD version that ships pmd-scala, or record CPD as" >&2
  echo "        unwired in docs/CONSTITUTION_MAPPING.md." >&2
  exit 2
fi

# --- run -------------------------------------------------------------------

present=()
for dir in "${SOURCE_DIRS[@]}"; do
  if [[ ! -d "$dir" ]]; then
    echo "cpd.sh: configured source directory $dir does not exist" >&2
    exit 2
  fi
  present+=("$dir")
done

joined=$(IFS=,; echo "${present[*]}")

if [[ "$FORMAT" == "text" ]]; then
  echo "  PMD $PMD_V CPD — min-tokens=$MIN_TOKENS over ${#present[@]} production source dirs"
  set +e
  output=$("$PMD_DIR/bin/pmd" cpd \
    --language scala \
    --minimum-tokens "$MIN_TOKENS" \
    --format "$FORMAT" \
    --dir "$joined" 2>&1)
  status=$?
  set -e
else
  echo "  PMD $PMD_V CPD — min-tokens=$MIN_TOKENS over ${#present[@]} production source dirs (format=$FORMAT)" >&2
  set +e
  output=$("$PMD_DIR/bin/pmd" cpd \
    --language scala \
    --minimum-tokens "$MIN_TOKENS" \
    --format "$FORMAT" \
    --dir "$joined")
  status=$?
  set -e
fi

# PMD exit codes: 0 clean, 4 duplications found, 5 recoverable errors, other = fatal.
case "$status" in
  0)
    if [[ "$FORMAT" == "text" ]]; then
      echo "  no duplication of $MIN_TOKENS+ tokens"
    else
      [[ -z "$output" ]] || printf '%s\n' "$output"
      echo "  no duplication of $MIN_TOKENS+ tokens (format=$FORMAT)" >&2
    fi
    exit 0
    ;;
  4)
    printf '%s\n' "$output"
    if [[ "$FORMAT" == "text" ]]; then
      count=$(grep -c '^Found a ' <<<"$output" || true)
      if $report_only; then
        echo
        echo "  $count duplication group(s) at $MIN_TOKENS+ tokens (report mode — not failing)"
        exit 0
      fi
      echo
      echo "  cpd: $count duplication group(s) of $MIN_TOKENS+ tokens" >&2
      exit 1
    fi
    if $report_only; then
      echo "  duplication found at $MIN_TOKENS+ tokens (format=$FORMAT; report mode — not failing)" >&2
      exit 0
    fi
    echo "  cpd: duplication found at $MIN_TOKENS+ tokens (format=$FORMAT)" >&2
    exit 1
    ;;
  5)
    printf '%s\n' "$output"
    echo "  cpd: PMD reported recoverable errors (unparsed files) — treating as a failure" >&2
    echo "       a file CPD cannot tokenise is a file it cannot check for duplication" >&2
    exit 1
    ;;
  *)
    printf '%s\n' "$output"
    echo "  cpd: PMD exited $status" >&2
    exit 2
    ;;
esac
