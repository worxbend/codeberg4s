#!/usr/bin/env bash
#
# Pre-handoff verification gate — PLAN.md §6.6, in order.
#
# A handoff is invalid unless this script exits 0. Steps run in the order below
# because each one is cheaper than the next: formatting fails in a second,
# mutation testing takes minutes.
#
#   ./verify.sh              fast gate: format, lint, compile, unit tests, coverage
#   ./verify.sh --with-slow  also runs duplication and CRAP analysis
#   ./verify.sh --nightly    also runs mutation testing
#   ./verify.sh --properties runs ONLY the ScalaCheck property suites
#
# --with-slow gates duplication against a recorded baseline (CPD_BASELINE_GROUPS
# below) and fails only when duplication rises. --nightly is expected to fail at
# the mutation step until Stryker4s is declared in build.mill; scripts/mutate.sh
# refuses to report a score it did not produce.
#
# Never included in any mode: modules/it, which needs Docker or the live
# network.
#
# The ScalaCheck property suites (the `Property` munit tag) are separated rather
# than excluded outright: no mode above runs them, and `--properties` runs
# nothing else. Separation is what the constitution asks for — property tests
# stay out of the routine gate, out of coverage and out of mutation runs — but
# separation only means something if something still executes them, so
# `--properties` is a mode of its own and both CI workflows give it a job of its
# own, beside the routine gate. See docs/CONSTITUTION_MAPPING.md.

set -euo pipefail

cd "$(dirname "$0")"

readonly MILL="./mill"

# The published library modules, in dependency order. Every per-module list
# below is derived from this one, so a new module is added here once.
# modules.it and modules.examples are absent on purpose: neither is published.
readonly LIBRARY_MODULES=(domain core codec transport client)

# Unit-test modules. modules.it is absent on purpose.
unit_modules=()
for module in "${LIBRARY_MODULES[@]}"; do unit_modules+=("modules.$module.test"); done
readonly UNIT_MODULES=("${unit_modules[@]}")

# Coverage-measured modules. modules.it is absent on purpose: it needs Docker
# or the live network, so it is never part of any verify.sh mode.
#
# All five library modules are measured. domain, core and codec are gated at
# the PLAN.md §6.1 floor of 90% statement / 85% branch; transport and client
# are gated at 80/80 because neither can reach every path without a live
# server — transport's real socket errors and client's download rail are only
# exercised against stubs. The floors themselves live in
# scripts/coverage-gate.sc.
#
# MEASURED, NOT RECALLED: `./verify.sh --with-slow` on 2026-09-02 read
# transport at 153/174 statements (87.93% statement, 93.94% branch) and client
# at 4196/4766 (88.04% statement, 100.00% branch). Both clear 80/80 as they
# stand, so no floor had to be lowered to admit them, and the worst CRAP over
# the two new modules was 11.0 against a limit of 30.
covered_modules=()
for module in "${LIBRARY_MODULES[@]}"; do covered_modules+=("modules.$module"); done
readonly COVERED_MODULES=("${covered_modules[@]}")

# Every production source tree. modules/it and modules/examples are absent on
# purpose: neither is published, and the boundary rules are about what ships.
production_src=()
for module in "${LIBRARY_MODULES[@]}"; do production_src+=("modules/$module/src"); done
readonly PRODUCTION_SRC=("${production_src[@]}")
unset unit_modules covered_modules production_src module

# Recorded duplication, not a tolerated threshold.
#
# `scripts/cpd.sh` finds real duplication in real code: element-wise DTO
# conversion, the page/limit query pair, path-segment validation — the helpers
# docs/LEDGER.md § "Promoted helpers" already names and owns. The
# honest options were to leave --with-slow permanently red, which trains
# everyone to ignore it, or to record what the debt is today and fail on any
# increase. This is the second.
#
# It is NOT a raised threshold. CPD_MIN_TOKENS stays at 40, every group is
# still reported, and the number below is the exact count that exists — so a
# change that adds one group fails, and a change that removes ten is told to
# bank the win by lowering this number.
#
# MEASURED, NOT RECALLED: `scripts/cpd.sh --report` on 2026-12-20 against
# modules/{domain,core,codec,transport,client}/src with PMD 7.30.0 at 40
# tokens — 93 groups, after Iteration 5 codec/domain/core hardening (including
# sharing `JsonFields.EmptyOrderedMap` and disambiguating its internal tailrec
# loops). Previously on 2026-12-20 with PMD 7.30.0 it read 94 groups, after
# centralizing `SecretHash`-backed `MurmurHash3` product hashing in
# `WireValues.hashProductWithSecret` across `TeamInviteDto`,
# `RegisteredRunnerDto`, `OAuth2ApplicationDto`, and `AccessTokenDto`.
# Previously on 2026-12-19 with PMD 7.30.0 it read 96 groups, after removing the
# redundant 3-arity `NestedMembers`
# `objectArrays`/`stringArrays`/`kindArray3` overloads and chaining the two
# 3-field callers (`PullRequestDto`, `PayloadCommitDto`) through the 2-arity +
# 1-arity helpers. Previously on 2026-12-19 with PMD 7.30.0 it read 97 groups,
# after centralizing scoped Actions, Webhook, and Quota
# pipeline execution in `ActionScopeRequests`, `WebhookScopeRequests`, and
# `QuotaScopeRequests` and removing companion-private `*Request` forwarders
# across the 8 scoped API classes. Previously on 2026-12-19 with PMD 7.30.0 it
# read 99 groups, after merging the duplicated response-settlement dispatch
# in `ApiPipeline` (`settleObservedResponse`/`settleSilent` -> `settleResponse`).
# Previously on 2026-12-19 with PMD 7.30.0 it read 100 groups, after
# standardizing qualified `CodebergRequest.*`
# builders across the remaining 47 `modules/client/src` files (removing their
# redundant `CodebergRequest.{...}` member imports). Previously on 2026-12-19
# with PMD 7.30.0 it read 116 groups, after the Forgejo 17 API sync dropped
# redundant `CodebergRequest.{read,remove,write}` imports in `IssueApi` and kept
# `TeamInvitationApi` using qualified `CodebergRequest.*` calls. Previously on
# 2026-12-12 with PMD 7.26.0 it read 118 groups, after Loop 4 (L4-08) extracted shared HookOptionDto
# field appending and Comment/TimelineComment, PayloadCommit/RepoCommit, and
# Issue/PullRequest projection helpers and migrated remaining codec request
# builders to VectorBuilder + WireValues. Previously on 2026-12-12 it read
# 121 groups, after Loop 2/20 (FIX-09) deduplicated Attachment/ReleaseAsset
# projections, CreateRepoOption bridges, shared client *Decoders, and aligned
# PlainText/QuotaQueries/GitDataQueries.blobs. Previously on 2026-12-12 it read
# 128 groups, after Loop 2/20 deduplicated codec request DTO field
# builders across issues, pulls, milestones, wiki pages, teams, releases, and
# attachments. Previously on 2026-12-12 it read 135 groups, after Loop 1/20
# deduplicated domain enum/token parsers,
# header parameter parsing, diagnostic text bounding, CreateRepoOption field
# rendering, envelope decoders, and ValidationError mapping. Earlier on
# 2026-09-30 it read 151 groups, after the review fixes collapsed the duplicated
# AvatarImage, MergeStyle, UpdateStyle, ObjectFormat and TrustModel types.
# The day before it read 159, after dropping the seven operations the spec
# marks deprecated; 160 on the commit before that (94fe214), so the 156
# recorded on 2026-08-31 had already been overtaken by four unbanked groups.
# The 2026-08-31 figure was 156 after collapsing the duplicated BlockedUser
# model, 161 with it still in.
#
# THIS NUMBER IS NOT COMPARABLE TO ANY MEASUREMENT BELOW, and the drop from
# 363 was not earned by deleting code alone. `.scalafix.conf` used to set
# `groupedImports = Explode`, one import per line. Promoting the shared codec
# helpers gave 108 files in `codec` the same seven-line preamble, and PMD has
# no import filter for Scala, so it counted every pair of those preambles as
# duplication. The raw count reached 408 while duplication that contains real
# code fell from 222 groups to 183 — measured at both commits with the same
# tool. 324 of the 408 held nothing but a package clause and imports.
#
# Switching to `groupedImports = Merge` collapses each preamble to one line
# per package, and what is left is duplication of code rather than of file
# headers. So the count below is specific to `Merge` as well as to PMD 7.30.0
# at 40 tokens: re-exploding imports would push it back over 300 without a
# line of logic being copied anywhere.
#
# Earlier measurements, kept as history — read them as a series only among
# themselves, not against the number above:
#
# MEASURED, NOT RECALLED: `scripts/cpd.sh --report` on 2026-08-09 against
# modules/{domain,core,codec,transport,client}/src with PMD 7.26.0 at 40
# tokens — 363 groups over 1342 locations (762 in codec, 535 in client, 39 in
# domain, 6 in core, none in transport).
#
# The ten groups between 373 and 363 came off with the credential-redaction
# change: the three copies of the Actions runner registration decoders no
# longer read as one repeated shape, and UserTokenApi lost the bespoke
# error-rewriting helper that the pipeline now makes unnecessary. Banked here
# rather than left as headroom, per the paragraph above.
#
# The baseline recorded before that was 323 groups over 1195 locations,
# measured on 2026-08-02. Everything between the two numbers is codec: the
# upickle-to-jsoniter rewrite (commit 48f64fe) replaced hand-written readers
# and writers with per-DTO codec definitions that repeat the same shape once
# per field, so codec's share of the reported locations went from 599 to 764
# while every other module stayed where it was. Recording the higher number
# registered that debt; it did not forgive it, and it was not a licence to
# add more.
#
# The five groups between 378 and 373 were then paid off rather than
# tolerated: four copies of the same element-decoding fold became one shared
# helper, and the four inline copies of the path-segment security rule became
# one call to PathSegment. Both are why this number is a recorded measurement
# and not a threshold — a threshold would have absorbed the win silently.
#
# The number is specific to PMD 7.30.0 at 40 tokens. Change either and remeasure
# rather than guessing which way the count moved.
#
# Deliberately not overridable from the environment: moving the baseline has to
# appear in a diff, with a commit message saying why.
readonly CPD_BASELINE_GROUPS=93

with_slow=false
nightly=false
properties=false
for arg in "$@"; do
  case "$arg" in
    --with-slow) with_slow=true ;;
    --nightly) with_slow=true; nightly=true ;;
    --properties) properties=true ;;
    # Print the header block above, whatever length it has grown to — a fixed
    # line range goes stale the first time someone documents a new flag.
    -h|--help) awk 'NR > 2 && /^#/ { sub(/^# ?/, ""); print; next } NR > 2 { exit }' "$0"; exit 0 ;;
    *) echo "verify.sh: unknown option '$arg'" >&2; exit 2 ;;
  esac
done

step=0
start_time=$(date +%s)

# One scratch directory for every step's log, with the trap installed before
# any step can run. A per-step `mktemp` plus a per-step `trap` means the last
# trap wins and the earlier files leak.
work_dir=$(mktemp -d)
trap 'rm -rf "$work_dir"' EXIT

announce() {
  step=$((step + 1))
  printf '\n\033[1m── %d. %s\033[0m\n' "$step" "$1"
}

fail() {
  printf '\n\033[31mverify.sh FAILED at step %d: %s\033[0m\n' "$step" "$1" >&2
  exit 1
}

# Usage: chain_targets ARRAY FLAG
#
# Fills the caller's ARRAY with the Mill chain for UNIT_MODULES, FLAG after each
# target. Two things here are load-bearing and were both got wrong once.
#
# Mill needs `+` between targets. Writing them space-separated instead makes
# Mill read the later ones as test-NAME FILTERS for the first module, so every
# suite reports "1 ignored, 0 total" and the run still exits 0. That is a
# false-green gate, so the separator is load-bearing and the executed-count
# assertions exist to make sure a future edit cannot reintroduce it.
#
# FLAG is repeated per module rather than written once at the end: Mill scopes
# the arguments after a target to THAT target only, so a single trailing
# `--exclude-tags=Property` reached the last module in the chain and no other.
# Every earlier module then ran its ScalaCheck suites inside the routine gate —
# slow, and precisely the separation docs/CONSTITUTION_MAPPING.md requires. The
# --properties mode got the same thing wrong in the opposite direction.
chain_targets() {
  local -n chain="$1"
  local flag="$2" target
  chain=()
  for target in "${UNIT_MODULES[@]}"; do
    [[ ${#chain[@]} -eq 0 ]] || chain+=("+")
    chain+=("$target" "$flag")
  done
}

# Usage: run_logged LOG COMMAND...
#
# Runs COMMAND with its output shown and written to LOG, ANSI-stripped, and
# returns COMMAND's own exit status. Three things here were got wrong once.
#
# PIPESTATUS, not $?: with `cmd | tee`, $? is tee's status, which is always 0.
# The pipeline would have reported success for a failing suite.
#
# The ANSI strip: Mill colours its output even when piped, so a failing suite
# prints "finished: \e[91m3 failed\e[39m". A count that matched a bare digit
# skipped exactly the suites that failed — undercounting the total AND reading
# zero failures. Strip first, then count.
#
# `set +e` around the pipeline, as the CPD step does: pipefail is on for the
# whole script, so under `set -e` a failing Mill run ended the script from
# inside the pipeline — before PIPESTATUS was read and before the "FAILED at
# step N" line or any count could be printed. (An earlier `set +o pipefail`
# after the pipeline also switched pipefail off for the rest of the script;
# nothing toggles it now.)
run_logged() {
  local log="$1" status
  shift
  set +e
  "$@" 2>&1 | sed 's/\x1b\[[0-9;]*m//g' | tee "$log"
  status=${PIPESTATUS[0]}
  set -e
  return "$status"
}

# The test-log parsers. Each grep tolerates "no match" (exit 1) and nothing
# else: under pipefail and `set -e` a bare `$(grep … | awk …)` that matched
# nothing ended the script silently, so the zero-count and floor diagnostics
# that exist for exactly that case could never print. An unreadable log
# (exit 2) still fails.

# Usage: sum_failed LOG — total failed tests over every suite line, 0 if none.
sum_failed() {
  { grep -oE 'finished: [0-9]+ failed' "$1" || [[ $? -eq 1 ]]; } |
    awk '{ sum += $2 } END { print sum + 0 }'
}

# Usage: sum_executed LOG — total tests over every suite line, 0 if none.
sum_executed() {
  { grep -oE 'finished: [0-9]+ failed, [0-9]+ ignored, [0-9]+ total' "$1" || [[ $? -eq 1 ]]; } |
    awk '{ sum += $6 } END { print sum + 0 }'
}

# Usage: props_suites_ran LOG — the *Props suites with a non-zero total, one per
# line, empty if none. An excluded suite still reports a line with a total of
# zero, so a non-zero total is a property suite that actually executed.
props_suites_ran() {
  { grep -oE 'Test run [A-Za-z0-9_.]*Props finished: [0-9]+ failed, [0-9]+ ignored, [0-9]+ total' "$1" || [[ $? -eq 1 ]]; } |
    awk '$(NF - 1) != 0 { print $3 }' | sort -u
}

# ---------------------------------------------------------------------------
if $properties; then
  # The mirror image of the routine gate: every unit module, `Property` and
  # nothing but `Property`. It runs on its own rather than as an extra step of
  # the default gate because the constitution asks for property tests to be kept
  # out of ordinary verification, coverage, mutation and complexity runs — and
  # because these suites are slow enough that folding them in would change what
  # `./verify.sh` costs on every commit.
  announce "Property suites (the Property tag only)"

  property_targets=()
  chain_targets property_targets --include-tags=Property
  property_log="$work_dir/properties.log"
  property_started="$work_dir/properties.started"
  touch "$property_started"
  run_logged "$property_log" "$MILL" "${property_targets[@]}" || fail "property suites"

  property_failed=$(sum_failed "$property_log")
  [[ "$property_failed" -eq 0 ]] || fail "$property_failed properties failed"

  # A run that executed nothing exits 0 and prints only "ignored" lines, so the
  # count is asserted rather than assumed. This is the `leaked` check of the
  # routine gate read backwards: there a *Props suite with a non-zero total
  # meant the exclusion had failed, here a *Props suite with a non-zero total is
  # the only evidence that the inclusion worked.
  property_executed=$(sum_executed "$property_log")
  props_ran=$(props_suites_ran "$property_log")
  if [[ "$property_executed" -eq 0 || -z "$props_ran" ]]; then
    printf '\033[31m  the property run executed %s test(s) and no *Props suite reported one.\033[0m\n' \
      "$property_executed" >&2
    printf '  Each module in the chain needs its own --include-tags=Property; Mill\n' >&2
    printf '  applies a trailing one to the last target only.\n' >&2
    fail "no property suite ran"
  fi

  # MEASURED, NOT RECALLED: `./verify.sh --properties` executed 194 properties
  # across 25 suites on 2026-12-20 (domain 73, core 47, codec 48, transport 16,
  # client 10). 150 leaves room for properties to be merged or trimmed and none
  # for a major module to drop out silently.
  readonly PROPERTY_TEST_FLOOR=150
  if [[ "$property_executed" -lt "$PROPERTY_TEST_FLOOR" ]]; then
    fail "only $property_executed properties executed, floor is $PROPERTY_TEST_FLOOR — the property suite is not actually running"
  fi
  printf '  %s properties executed across %s suite(s)\n' \
    "$property_executed" "$(wc -l <<<"$props_ran")"

  # Every module in the chain has to have executed at least one property of its
  # own. Mill's JUnit report counts ignored non-Property suites in both `tests`
  # and `skipped`, so `tests - skipped` is the module's executed property count,
  # and at least one executed `*Props` testsuite entry proves a property suite
  # actually ran in that module rather than a stale cached XML.
  for target in "${UNIT_MODULES[@]}"; do
    report="out/${target//./\/}/testForked.dest/test-report.xml"
    if [[ ! -f "$report" || ! "$report" -nt "$property_started" ]]; then
      fail "$target left no fresh test report at $report — did the module run at all?"
    fi
    module_total=$(sed -n 's/.*<testsuites [^>]*tests="\([0-9]*\)".*/\1/p' "$report" | head -1)
    module_skipped=$(sed -n 's/.*<testsuites [^>]*skipped="\([0-9]*\)".*/\1/p' "$report" | head -1)
    if [[ -z "$module_total" ]]; then
      fail "$target left an unparseable test report at $report"
    fi
    module_executed=$((module_total - ${module_skipped:-0}))
    module_props=$(grep -cE '<testsuite [^>]*name="[^"]*Props\.[^"]*"[^>]*skipped="0"' "$report" || true)
    if [[ "$module_executed" -le 0 || "$module_props" -eq 0 ]]; then
      fail "$target executed $module_executed properties ($module_props *Props entries; tests=$module_total, skipped=${module_skipped:-0}) — no property suite ran in this module"
    fi
    printf '    %-24s %5s properties\n' "$target" "$module_executed"
  done

  printf '\n\033[32m✓ verify.sh --properties passed in %ds\033[0m\n' "$(($(date +%s) - start_time))"
  exit 0
fi

# ---------------------------------------------------------------------------
announce "Format check (scalafmt)"
# NOTE: .scalafmt.conf sets project.git = true, so scalafmt only sees files Git
# tracks. A newly written, unstaged file is silently skipped here and then
# reformatted later, producing a noisy diff. Warn rather than pass quietly.
git_status=$(git status --porcelain --untracked-files=all)
untracked=$(grep '^??.*\.\(scala\|mill\|sc\)$' <<<"$git_status" || true)
if [[ -n "$untracked" ]]; then
  printf '\033[33m  warning: untracked Scala sources are invisible to scalafmt — git add them first:\033[0m\n'
  sed 's/^/    /' <<<"$untracked"
fi
"$MILL" mill.scalalib.scalafmt/checkFormatAll || fail "formatting (run: $MILL mill.scalalib.scalafmt/)"

# ---------------------------------------------------------------------------
announce "Lint check (scalafix)"
"$MILL" modules.__.fix --check || fail "scalafix (run: $MILL modules.__.fix)"

# ---------------------------------------------------------------------------
announce "Every source tree is inside the gate"
# `modules.__.compile` is a wildcard, so a module declared under `modules` in
# build.mill is compiled, formatted and linted without this script being
# touched. What a wildcard cannot notice is the opposite mistake: a source tree
# that exists on disk and was never wired into the build. Nothing compiles it,
# nothing lints it, and every step below still reports green.
#
# modules/examples is why this check exists. Its whole purpose is that an
# example which stops compiling breaks the gate on the commit that invalidated
# it — a promise worth exactly as much as the guarantee that the build can see
# the module at all. As of this writing build.mill declares
# `object examples extends Codeberg4sModule` inside `object modules`, so the
# wildcard does reach it; this step is what keeps that true.
gate_targets=$("$MILL" resolve 'modules.__.compile') || fail "could not resolve the module list"
outside_gate=()
for dir in modules/*/; do
  name=$(basename "$dir")
  [[ -d "$dir/src" ]] || continue
  grep -qE "(^|[[:space:]])modules\.$name\.compile([[:space:]]|$)" <<<"$gate_targets" ||
    outside_gate+=("$name")
done
if [[ ${#outside_gate[@]} -gt 0 ]]; then
  printf '\033[31m  source trees that no build.mill module compiles:\033[0m\n'
  printf '    modules/%s/src\n' "${outside_gate[@]}"
  fail "a source tree outside the gate — declare it under \`object modules\` in build.mill"
fi
echo "  every modules/*/src is reached by modules.__.compile"

# ---------------------------------------------------------------------------
announce "Compile — warnings are errors"
"$MILL" modules.__.compile + modules.it.test.compile || fail "compilation"

# ---------------------------------------------------------------------------
announce "Unit tests (excluding the Property tag and modules/it)"
test_targets=()
chain_targets test_targets --exclude-tags=Property
test_log="$work_dir/tests.log"
test_started="$work_dir/tests.started"
touch "$test_started"
run_logged "$test_log" "$MILL" "${test_targets[@]}" || fail "unit tests"

failed=$(sum_failed "$test_log")
[[ "$failed" -eq 0 ]] || fail "$failed unit tests failed"

executed=$(sum_executed "$test_log")
# The floor catches a run that executed almost nothing — a mis-scoped filter, a
# broken discovery, a chain that Mill read as name filters — not a target to
# grow towards. It sat at 100 against a suite thirty-six times that size, which
# would have let four of the five modules vanish unnoticed.
#
# MEASURED, NOT RECALLED: the routine gate executed 6350 tests on 2026-12-20
# (domain 1492, core 545, codec 2192, transport 485, client 1636 — executed
# unit-test counts from the JUnit reports below, excluding skipped Property
# suites). 5600 leaves room for suites to be merged or trimmed and none for a
# module to drop out. To remeasure, read the "tests executed" line of a green
# run and the per-module lines under it, then move both this number and this
# comment.
readonly UNIT_TEST_FLOOR=5600
if [[ "$executed" -lt "$UNIT_TEST_FLOOR" ]]; then
  fail "only $executed tests executed, floor is $UNIT_TEST_FLOOR — the suite is not actually running"
fi
echo "  $executed tests executed"

# Every module in the chain has to have executed tests of its own. The total
# above cannot tell a run in which one module executed nothing — an empty test
# tree, a mis-spelled target, a discovery failure — from a healthy one, as long
# as the others are large enough to carry it over the floor. Mill writes a
# JUnit report per test module; its root element carries `tests` and `skipped`,
# so `tests - skipped` is the module's executed unit-test count (excluding
# ignored Property suites). A report older than this run is a cached artifact,
# not evidence, and is treated as missing.
for target in "${UNIT_MODULES[@]}"; do
  report="out/${target//./\/}/testForked.dest/test-report.xml"
  if [[ ! -f "$report" || ! "$report" -nt "$test_started" ]]; then
    fail "$target left no fresh test report at $report — did the module run at all?"
  fi
  module_total=$(sed -n 's/.*<testsuites [^>]*tests="\([0-9]*\)".*/\1/p' "$report" | head -1)
  module_skipped=$(sed -n 's/.*<testsuites [^>]*skipped="\([0-9]*\)".*/\1/p' "$report" | head -1)
  if [[ -z "$module_total" ]]; then
    fail "$target left an unparseable test report at $report"
  fi
  module_executed=$((module_total - ${module_skipped:-0}))
  if [[ "$module_executed" -le 0 ]]; then
    fail "$target executed $module_executed tests (tests=$module_total, skipped=${module_skipped:-0}) — the module executed nothing"
  fi
  printf '    %-24s %5s tests\n' "$target" "$module_executed"
done

# A `*Props` suite that executed is a property suite that ran inside the
# routine gate — which is what a mis-scoped --exclude-tags looks like from the
# outside, and it is silent otherwise because the properties pass.
leaked=$(props_suites_ran "$test_log")
if [[ -n "$leaked" ]]; then
  printf '\033[31m  property suites ran inside the unit gate:\033[0m\n' >&2
  printf '    %s\n' "$leaked" >&2
  printf '  Each module in the chain needs its own --exclude-tags=Property; Mill\n' >&2
  printf '  applies a trailing one to the last target only.\n' >&2
  fail "the Property exclusion did not take effect"
fi
echo "  no property suite ran inside the gate"

# ---------------------------------------------------------------------------
announce "Architecture boundary check"
# These are the reviewer's veto list from PLAN.md §8, cheap enough to automate.
#
# Usage: boundary_violation [--exclude EXCLUDE_PATTERN] PATTERN WHY DIR...
#
# The directories are separate arguments, and that is load-bearing. Until
# 2026-09-29 the multi-directory calls below passed their roots as ONE quoted,
# space-joined string, which grep took as a single path called
# "modules/domain/src modules/core/src …". No such path exists, grep exited 2,
# its stderr was discarded, and the Await ban, the bare-exception ban and the
# CodebergRequest constructor ban passed on every commit without reading a line
# of Scala. boundary_self_test below plants a violation in the second of two
# directories and asserts this function sees it, so the check cannot go inert
# again without failing the gate.
boundary_violation() {
  local exclude=""
  if [[ "${1:-}" == "--exclude" ]]; then
    exclude="$2"
    shift 2
  fi
  local pattern="$1" why="$2"
  shift 2
  local dir
  for dir in "$@"; do
    if [[ ! -d "$dir" ]]; then
      printf '\033[31m  %s: source tree %s does not exist — nothing was checked\033[0m\n' "$why" "$dir"
      return 1
    fi
  done
  # grep exits 0 on a match, 1 on none and 2 on an error. Only 1 is a clean
  # result. An error is reported as loudly as a violation, because it means the
  # check did not run — which is exactly what used to pass silently.
  local hits status=0
  hits=$(grep -rInE "$pattern" --include='*.scala' -- "$@" 2>&1) || status=$?
  if [[ "$status" -eq 0 && -n "$exclude" ]]; then
    hits=$(grep -vE "$exclude" <<<"$hits" || true)
    [[ -n "$hits" ]] || status=1
  fi
  case "$status" in
    1) return 0 ;;
    0) printf '\033[31m  %s\033[0m\n' "$why" ;;
    *) printf '\033[31m  %s: grep exited %s\033[0m\n' "$why" "$status" ;;
  esac
  sed 's/^/    /' <<<"$hits"
  return 1
}

# Proves boundary_violation can still see a violation before anything below
# trusts it. Two trees, with the violation planted in the SECOND: a single
# directory worked all along, so that is the shape the space-joined bug missed.
# Every spelling the Future ban claims to catch is planted in turn, and the
# permitted `scala.concurrent.duration` imports are planted once to prove they
# are not caught.
boundary_self_test() {
  local root="$work_dir/boundary-self-test"
  local clean="$root/clean/src" planted="$root/planted/src"
  mkdir -p "$clean" "$planted"
  printf 'package p\n\nimport scala.concurrent.duration.FiniteDuration\n\nobject Clean\n' >"$clean/Clean.scala"
  printf 'package p\n\nobject Bad:\n  def run = scala.concurrent.Await.result(???, ???)\n' >"$planted/Bad.scala"

  if ! boundary_violation 'Await\.(result|ready)' 'self-test' "$clean" >/dev/null; then
    fail "boundary self-test: a clean tree was reported as a violation"
  fi
  if boundary_violation 'Await\.(result|ready)' 'self-test' "$clean" "$planted" >/dev/null; then
    fail "boundary self-test: a planted Await in the second of two directories went unseen — the check is inert"
  fi

  local form
  for form in \
    'import scala.concurrent.Future' \
    'import scala.concurrent.{ExecutionContext, Future}' \
    'import scala.concurrent.*' \
    'import scala.concurrent._' \
    'import scala.concurrent.{' \
    'def f: scala.concurrent.Future[Unit] = ???' \
    '  import sttp.client4.*'; do
    printf 'package p\n\n%s\n' "$form" >"$planted/Bad.scala"
    if boundary_violation "$FORBIDDEN_IN_DOMAIN_AND_CORE" 'self-test' "$clean" "$planted" >/dev/null; then
      fail "boundary self-test: the domain/core ban does not match \`$form\`"
    fi
  done
  printf 'package p\n\n  import sttp.client4.*\n' >"$planted/Bad.scala"
  if boundary_violation "$FORBIDDEN_IN_CODEC" 'self-test' "$clean" "$planted" >/dev/null; then
    fail 'boundary self-test: the codec ban does not match indented `  import sttp.client4.*`'
  fi
  printf 'package p\n\nimport scala.concurrent.duration.*\nimport scala.concurrent.duration.{Duration, FiniteDuration}\n' \
    >"$planted/Bad.scala"
  if ! boundary_violation "$FORBIDDEN_IN_DOMAIN_AND_CORE" 'self-test' "$clean" "$planted" >/dev/null; then
    fail "boundary self-test: scala.concurrent.duration was reported as a violation"
  fi

  printf 'package p\n\nobject Bad:\n  val e = RuntimeException("x")\n' >"$planted/Bad.scala"
  if boundary_violation --exclude "$ALLOWED_EXCEPTION_EXTENDS" "$FORBIDDEN_BARE_EXCEPTION" 'self-test' "$clean" "$planted" >/dev/null; then
    fail 'boundary self-test: bare exception ban does not match `RuntimeException("x")`'
  fi
  printf 'package p\n\nfinal class Ok extends RuntimeException("x")\n' >"$planted/Bad.scala"
  if ! boundary_violation --exclude "$ALLOWED_EXCEPTION_EXTENDS" "$FORBIDDEN_BARE_EXCEPTION" 'self-test' "$clean" "$planted" >/dev/null; then
    fail 'boundary self-test: `final class Ok extends RuntimeException("x")` was reported as a violation'
  fi

  printf 'package p\n\nobject Bad:\n  val req = CodebergRequest.apply(???)\n' >"$planted/Bad.scala"
  if boundary_violation "$FORBIDDEN_REQUEST_CTOR" 'self-test' "$clean" "$planted" >/dev/null; then
    fail 'boundary self-test: CodebergRequest constructor ban does not match `CodebergRequest.apply(`'
  fi

  rm -rf "$root"
  echo "  self-test: planted violations are seen, permitted forms are not"
}

# scala.concurrent.duration is fine everywhere — FiniteDuration is how timeouts
# and backoff are typed. Future, ExecutionContext, Await, Promise and blocking
# must not appear in domain or core: docs/adr/0005-future-public-api.md keeps
# retry and pagination in core over the abstract `Exec[F]`, tested with
# `F = Either`, and lets `Future` appear only at the outermost projection. That
# projection is the client module, and transport is Future-aware by design —
# SttpHttpPort implements `HttpPort[Future]` over sttp's `Backend[Future]` — so
# neither is in this list. Nor is codec: CONTRIBUTING.md § "Architecture
# boundaries" gives it one rule, no sttp (and no jsoniter-scala macros), and
# that is what is checked below.
# (An earlier version of this comment said "below the client module", which
# would have included transport; the directory list never did.)
#
# The JSON alternatives are the other half of PLAN.md §3.1: domain and core know
# neither the transport nor a JSON library. Until this commit the list read
# `upickle|ujson`, which stopped being a boundary the moment commit 48f64fe
# removed upickle — the library actually on the classpath,
# `com.github.plokhotnyuk.jsoniter_scala`, could have been imported straight
# into domain or core and this step would still have printed "boundaries clean".
# The vendor prefix is matched rather than the full package so a future
# `jsoniter_scala.macros` import is caught by the same alternative.
#
# upickle, ujson, circe, play-json, zio-json, Jackson, json4s and Gson are named
# even though none of them is a dependency. A pattern for a library that is not
# there costs one alternation and catches the day somebody adds it, which is the
# only day this check has anything to say.
#
# Matching imports and qualified references rather than only the build graph is
# deliberate: the graph already gives domain and core no `mvnDeps` at all, so a
# violation needs a `mvnDeps` edit as well as a reference. This grep is what
# makes the source half fail loudly, and it is also what covers the case where
# the offending symbol arrives through a module that is on the graph.
readonly FORBIDDEN_JSON='com\.github\.plokhotnyuk|upickle|ujson|io\.circe|play\.api\.libs\.json|zio\.json|com\.fasterxml\.jackson|org\.json4s|com\.google\.gson'

# The concurrency half, in every spelling Scala allows: a plain import, a braced
# import (`import scala.concurrent.{ExecutionContext, Future}` — the form
# scalafmt writes when two names are imported), a wildcard import
# (`scala.concurrent.*` or `._`), the opening line of a braced import that
# scalafmt broke across lines, and a fully-qualified reference in code with no
# import at all (`scala.concurrent.Future[A]`). Until 2026-09-29 only the plain
# import was matched, so a braced import walked straight past this check.
#
# `scala.concurrent.duration` is deliberately not matched: the wildcard
# alternative must follow `scala.concurrent.` directly, and the braced
# alternative names the banned members rather than matching any brace.
readonly FORBIDDEN_CONCURRENT='scala\.concurrent\.(\{[^}]*\b(Future|ExecutionContext|Await|Promise|blocking)\b|\{[^}]*$|[*_]|(Future|ExecutionContext|Await|Promise|blocking)\b)'
# Requiring an identifier character after `sttp.` avoids matching prose ending in `sttp.`.
readonly FORBIDDEN_IN_DOMAIN_AND_CORE="^[[:space:]]*import (sttp|$FORBIDDEN_JSON)|sttp\.[[:alnum:]_]|($FORBIDDEN_JSON)|$FORBIDDEN_CONCURRENT"
readonly FORBIDDEN_IN_CODEC='^[[:space:]]*import sttp|sttp\.[[:alnum:]_]|jsoniter_scala\.macros'
readonly FORBIDDEN_IN_TRANSPORT="^[[:space:]]*import ($FORBIDDEN_JSON)|($FORBIDDEN_JSON)"
readonly FORBIDDEN_BARE_EXCEPTION='(^|[^.[:alnum:]_])(java\.lang\.)?(Exception|RuntimeException|IllegalStateException)\('
readonly ALLOWED_EXCEPTION_EXTENDS='(:|[[:space:]])extends[[:space:]]+(java\.lang\.)?RuntimeException\('
readonly FORBIDDEN_REQUEST_CTOR='(^|[^.[:alnum:]_])CodebergRequest(\.apply)?\('

boundary_self_test

boundaries_ok=true
boundary_violation "$FORBIDDEN_IN_DOMAIN_AND_CORE" \
  'domain must depend on nothing but the standard library' modules/domain/src || boundaries_ok=false
boundary_violation "$FORBIDDEN_IN_DOMAIN_AND_CORE" \
  'core must not know about sttp, a JSON library or Future' modules/core/src || boundaries_ok=false
boundary_violation "$FORBIDDEN_IN_CODEC" \
  'codec must not know about the transport or jsoniter-scala macros' modules/codec/src || boundaries_ok=false
# The mirror image of the line above, and stated in docs/adr/0003 as the reason
# the unused sttp-upickle integration was dropped: the transport reads every
# body as a String and hands it to codec, so the JSON library stays out of it.
boundary_violation "$FORBIDDEN_IN_TRANSPORT" \
  'transport must not know about a JSON library — it reads bodies as String' modules/transport/src || boundaries_ok=false
boundary_violation 'Await\.(result|ready)' \
  'Await is banned in production code' "${PRODUCTION_SRC[@]}" || boundaries_ok=false
boundary_violation --exclude "$ALLOWED_EXCEPTION_EXTENDS" "$FORBIDDEN_BARE_EXCEPTION" \
  'bare exceptions are banned — every failure carries a CallContext' "${PRODUCTION_SRC[@]}" || boundaries_ok=false
# The security contract on `CodebergRequest` says no call site can set an
# `Authorization` header, and the reason it holds is that no endpoint spells the
# constructor out: the builders in `object CodebergRequest` take no headers
# argument at all, so a caller has nowhere to put one. That is only true while
# the constructor stays unapplied outside core, which is what this checks.
#
# Core itself is not listed, because the builders are the constructor's one
# production call site. Test sources are not listed either: SttpHttpPortSuite
# builds a request bearing an Authorization header on purpose, to prove the
# transport strips it, and that test is the evidence for the other half of the
# contract.
boundary_violation "$FORBIDDEN_REQUEST_CTOR" \
  'build requests with the CodebergRequest builders, not the constructor' \
  modules/codec/src modules/transport/src modules/client/src || boundaries_ok=false
$boundaries_ok || fail "architecture boundaries"
echo "  boundaries clean"

# Every `Attempt` mirror must delegate to the rail method of the SAME NAME.
#
# AttemptParitySuite already checks the two rails structurally — same names,
# same erased parameters, the return type wrapped in Either. What it cannot
# check is the one line inside each mirror, because nothing it does invokes
# one. A mirror that delegates to the wrong rail method passes every check it
# makes, as long as the target shares the parameter list and element type.
#
# That is not hypothetical. `IssueSubscriptionApi.Attempt.subscribe` and
# `.unsubscribe` both read `(Owner, RepoName, IssueNumber, Owner)` returning
# `Future[Either[CodebergError, Unit]]`, and the same shape recurs across the
# follow/unfollow and star/unstar families. Editing a copied neighbour is how
# a new operation gets written here, so swapping one word is the likeliest
# mistake in the likeliest change.
#
# MEASURED: with `unsubscribe` delegating to `subscribe`, AttemptParitySuite
# passed all six of its tests and the whole 3604-test suite stayed green. This
# check failed, naming the file and line. It is a grep because the invariant is
# a source-level one — the mirrors are hand-written by design — and because
# invoking 452 mirrors reflectively would need a synthesised argument for every
# parameter type in the library, which is a larger and more brittle thing than
# the bug it would catch.
mirrors_checked=0
mirror_violations=""
while IFS= read -r line; do
  file=${line%%:*}
  rest=${line#*:}
  lineno=${rest%%:*}
  call_text=$(sed -n "${lineno},$((lineno + 1))p" "$file" | tr '\n' ' ')
  if [[ "$call_text" =~ exec\.attempt\([[:space:]]*rail\.([A-Za-z0-9_]+) ]]; then
    target=${BASH_REMATCH[1]}
  else
    target="<unparsed>"
  fi
  # The nearest `def` at or above this line is the mirror this call belongs to.
  owner=$(sed -n "1,${lineno}p" "$file" | grep -oE '^[[:space:]]*(override )?def [A-Za-z0-9_]+' | tail -1 |
    sed -E 's/.*def //')
  mirrors_checked=$((mirrors_checked + 1))
  if [[ "$owner" != "$target" ]]; then
    mirror_violations+="    $file:$lineno: Attempt.$owner delegates to rail.$target"$'\n'
  fi
done < <(grep -rInE 'exec\.attempt\(' modules/client/src --include='*.scala')

total_attempt_calls=$(grep -rInE 'exec\.attempt\b' modules/client/src --include='*.scala' | wc -l)

if [[ -n "$mirror_violations" ]]; then
  printf '\033[31m  %s\033[0m\n' 'an Attempt mirror delegates to a differently named rail operation'
  printf '%s' "$mirror_violations"
  fail "Attempt rail delegation"
fi
(( mirrors_checked > 0 )) || fail "Attempt delegation check found no mirrors — the pattern is stale"
(( mirrors_checked == total_attempt_calls )) ||
  fail "Attempt delegation check checked $mirrors_checked mirror(s) but found $total_attempt_calls exec.attempt occurrences"
echo "  $mirrors_checked Attempt mirrors delegate to their own rail operation"

# ---------------------------------------------------------------------------
announce "Coverage"
for module in "${COVERED_MODULES[@]}"; do
  "$MILL" "${module}.scoverage.xmlReport" || fail "coverage report for $module"
done
[[ -f scripts/coverage-gate.sc ]] || fail "scripts/coverage-gate.sc is missing — the coverage gate cannot run"
scala-cli run scripts/coverage-gate.sc --server=false -- "${COVERED_MODULES[@]}" ||
  fail "coverage thresholds"

# ---------------------------------------------------------------------------
if $with_slow; then
  # PMD 7.30.0 is confirmed to ship a working Scala tokenizer and to find real
  # duplication in modules/*/src, so this step is a genuine gate.
  #
  # cpd.sh is invoked in --report mode, which never fails on duplication, and
  # the baseline comparison below decides instead. Its other exit codes still
  # matter and are still fatal: 1 means PMD could not tokenise a file (a file it
  # cannot parse is a file it cannot check), and anything else means the tool
  # could not run at all — offline on a first run, say. Neither may be reported
  # as clean code, which is why they are separated from "found duplication".
  announce "Duplication (PMD CPD)"
  [[ -x scripts/cpd.sh ]] || fail "scripts/cpd.sh is missing or not executable — the duplication gate cannot run"
  cpd_log="$work_dir/cpd.log"
  set +e
  # The knobs are pinned because CPD_BASELINE_GROUPS is a count at 40 tokens,
  # text format, default PMD; an inherited CPD_FORMAT=xml would count 0 groups.
  env -u PMD_VERSION -u PMD_SHA256 CPD_MIN_TOKENS=40 CPD_FORMAT=text \
    scripts/cpd.sh --report >"$cpd_log" 2>&1
  cpd_status=$?
  set -e
  case "$cpd_status" in
    0) ;; # report mode: duplication does not fail here, the baseline below decides
    1) cat "$cpd_log"; fail "PMD CPD could not tokenise some sources — a file it cannot parse is a file it cannot check" ;;
    *) cat "$cpd_log"; fail "PMD CPD could not run (see above) — this is not a clean result" ;;
  esac

  cpd_groups=$(grep -c '^Found a ' "$cpd_log" || true)
  printf '  %s duplication group(s) at 40+ tokens · baseline %s\n' \
    "$cpd_groups" "$CPD_BASELINE_GROUPS"

  if [[ "$cpd_groups" -gt "$CPD_BASELINE_GROUPS" ]]; then
    cat "$cpd_log"
    printf '\n\033[31m  duplication rose from %s group(s) to %s.\033[0m\n' \
      "$CPD_BASELINE_GROUPS" "$cpd_groups" >&2
    printf '  Deduplicate what this change added, or — if the increase is genuinely\n' >&2
    printf '  the cost of something better — raise CPD_BASELINE_GROUPS in this script\n' >&2
    printf '  in the same commit and say why in the message. Do not raise\n' >&2
    printf '  CPD_MIN_TOKENS; that hides the finding rather than recording it.\n' >&2
    fail "duplication above the recorded baseline"
  fi

  if [[ "$cpd_groups" -lt "$CPD_BASELINE_GROUPS" ]]; then
    printf '\033[32m  duplication fell below the baseline (%s < %s).\033[0m\n' \
      "$cpd_groups" "$CPD_BASELINE_GROUPS"
    printf '  Lower CPD_BASELINE_GROUPS in verify.sh to %s so the ground gained is held.\n' \
      "$cpd_groups"
  elif [[ "$cpd_groups" -gt 0 ]]; then
    printf '\033[33m  %s known duplication group(s) — tracked debt, not a clean result.\033[0m\n' \
      "$cpd_groups"
    printf '  docs/LEDGER.md § "Promoted helpers" names the promoted helpers and remaining exceptions.\n'
    printf '  Run scripts/cpd.sh --report to see them all.\n'
  fi

  # crap.sc reads the same scoverage XML the coverage step produced, so it is
  # given the same module list rather than its own default.
  announce "CRAP (coverage-weighted complexity)"
  [[ -f scripts/crap.sc ]] || fail "scripts/crap.sc is missing — the CRAP gate cannot run"
  set +e
  scala-cli run scripts/crap.sc --server=false -- "${COVERED_MODULES[@]}"
  crap_status=$?
  set -e
  case "$crap_status" in
    0) ;;
    1) fail "CRAP above 30 for at least one method" ;;
    *) fail "CRAP could not run — a scoverage report was missing or unreadable" ;;
  esac
fi

# ---------------------------------------------------------------------------
if $nightly; then
  # scripts/mutate.sh deliberately refuses to exit 0 without a mutation score.
  # If build.mill does not yet declare the Stryker4s Mill plugin it prints the
  # wiring and fails, rather than reporting a green nightly that mutated
  # nothing. See the header of that script for what has and has not been
  # verified about Stryker4s on this build.
  announce "Mutation testing (Stryker4s)"
  [[ -x scripts/mutate.sh ]] || fail "scripts/mutate.sh is missing or not executable — the mutation gate cannot run"
  scripts/mutate.sh || fail "mutation testing did not produce a passing score (see above)"
fi

printf '\n\033[32m✓ verify.sh passed in %ds\033[0m\n' "$(($(date +%s) - start_time))"
