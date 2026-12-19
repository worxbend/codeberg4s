# Constitution mapping — swarm-forge `engineering.prompt` → Scala / Mill

This repository's working rules — `CONTRIBUTING.md` for the gate and the
process, `SCALA_CODE_STYLE.md` for the code — adapt unclebob's swarm-forge
engineering constitution to this repo. The constitution's startup tool table
covers Go, Clojure and Java only; Scala is unlisted. This document records the
equivalents chosen, and — just as important — which of them are **actually
wired into the build today** versus documented but deliberately not
scaffolded.

`CONTRIBUTING.md` § "Tests" is explicit that a tool the build does not use
must not be scaffolded. The "Status" column is therefore normative, not
aspirational, and it distinguishes four things:

- **Wired** — in the build or in `verify.sh`, exercised by an ordinary run, and
  observed to fail when it should.
- **Wired, gate red** — the same, and the repository does not currently pass it.
- **Runner proven, result not** — the tool has been shown to parse and process
  this codebase, but the gate it is supposed to enforce has never produced a
  number here.
- **Not scaffolded** — deliberately absent.

| Constitution requirement            | Scala / Mill equivalent                                                        | Status |
| ----------------------------------- | ------------------------------------------------------------------------------ | ------ |
| Compile with warnings fatal         | `scalacOptions` with `-Werror -Wunused:all -Wvalue-discard -Wnonunit-statement` | Wired  |
| Formatter                           | Scalafmt 3.11.5, `mill mill.scalalib.scalafmt/`                                 | Wired  |
| Linter / semantic rules             | Scalafix, `mill modules.__.fix`, rules in `.scalafix.conf`                       | Wired  |
| Coverage                            | scoverage via `mill-contrib-scoverage`; thresholds in `scripts/coverage-gate.sc`, called by `verify.sh` | Wired (report + gate script) |
| Mutation tool (`mutate4*`)          | **Stryker4s 1.1.1** command runner over `domain` + `core` + `codec`, wrapped by `scripts/mutate.sh` | **Runner proven, result not** |
| DRY tool (`dry4*`)                  | **PMD 7.30.0 CPD**, scalameta-based Scala module, wrapped by `scripts/cpd.sh`    | Wired against recorded baseline (`93` in `verify.sh`); raw `--gate` mode red above 0 |
| CRAP tool (`crap4*`)                | `scripts/crap.sc` — CRAP = `comp² × (1 − cov)³ + comp`, from the scoverage XML  | Wired; **complexity is a documented proxy, not a CFG analysis** |
| Integration / environmentally unsuitable boundary | `modules/it`, Testcontainers-Forgejo plus an opt-in live smoke suite, excluded from the default run | Wired  |
| Property tests separated            | `Property` munit tag; excluded from every other mode, run by `verify.sh --properties` | Wired; 25 suites (194 properties) across `domain`, `core`, `codec`, `transport` and `client` |
| Acceptance Pipeline (APS, Gherkin)  | `gherkin-parser` / `gherkin-mutator` from unclebob/Acceptance-Pipeline-Specification | **Not scaffolded** |
| Speclj / Clojure defaults           | n/a — Clojure-only rules                                                        | n/a    |
| "Avoid Maven for Java tests"        | Analogue: acceptance work would get a dedicated runner module, not `mill modules.__.test` | n/a while APS is dormant |

## The three quality tools, in detail

`verify.sh` calls all of them — `scripts/cpd.sh` and `scripts/crap.sc` under
`--with-slow`, `scripts/mutate.sh` under `--nightly`, `scripts/coverage-gate.sc`
in the default run — and fails the run when one of them is missing, so a
deleted or renamed checker cannot turn its gate off.

### PMD CPD — wired against a recorded baseline

This one is settled. PMD 7.30.0 ships `pmd-scala_2.13`, a scalameta-based
tokenizer, and `pmd cpd -l` lists `scala`. Run against `modules/*/src` on this
repository it tokenises Scala 3 indentation syntax, `given`/`using`, `enum`,
`extension` and end markers without a single lexical error, and the duplications
it reports are genuine. It is a real gate, not a stub.

Because tracked duplication remains above zero, `scripts/cpd.sh` in raw gate
mode exits 1 today. `./verify.sh --with-slow` runs `scripts/cpd.sh --report` and
compares against `CPD_BASELINE_GROUPS` in `verify.sh`, which was lowered to
**93 groups at the 40-token threshold** on 2026-12-20 (down from 94 earlier on
2026-12-20, 96, 97, 99, 100, and 116 on 2026-12-19, 118 on 2026-12-12, and 151
on 2026-09-30 after switching to `groupedImports = Merge`, promoting
`ArrayElements`, `PagingQuery`, and `PathSegment` in `docs/LEDGER.md`,
collapsing duplicated domain models, extracting shared codec request/projection
helpers, standardizing qualified `CodebergRequest.*` builders across
`modules/client/src`, unifying `ApiPipeline` response settlement, centralizing
scoped Actions, Webhook, and Quota request builders, removing redundant 3-arity
`NestedMembers` overloads, centralizing `SecretHash`-backed product hashing, and
sharing `JsonFields.EmptyOrderedMap`, down from an earlier 378-group measurement
under exploded imports). The gate fails
only when the count rises above that recorded baseline. The recorded number is
debt written down, not debt forgiven, and nobody should lower `CPD_MIN_TOKENS`
instead — that is a threshold change and needs an ADR per `PLAN.md` §8.

### Stryker4s — the runner works, the score does not exist

Two non-sbt paths exist and neither needs a shim:

- The **Mill plugin** `io.stryker-mutator::mill-stryker4s::1.1.1` is published
  as `mill-stryker4s_mill1_3`, compiled against `mill-libs-scalalib 1.1.7` (the
  Mill 1.x binary series; `.mill-version` currently pins `1.4.1`) — and derives
  its scalameta dialect from `scalaVersion`. It needs two lines in `build.mill`,
  which have not been added, and it has not been run.
- The **command runner** `io.stryker-mutator::stryker4s-command-runner:1.1.1`
  has been exercised end to end on these sources: 444 mutants generated from
  `modules/domain/src`, 216 from `modules/core/src`; scalameta 4.17.3 parsed all
  196 production files of `domain` + `core` + `codec` under the Scala 3 dialect
  with zero errors; the instrumented output recompiled cleanly under this
  project's exact flags including `-Werror`; and with a stub test command the run
  reported 0.0 %, failed the break threshold and exited 1 — so the gate
  demonstrably fails when it should.

What has **not** happened is a run with the real test command. Stryker4s invokes
it once per mutant, so `./mill modules.<m>.test` would run roughly 1400 times
across the three modules. Expect hours. Until that run exists there is **no
mutation score for this repository**, and the ≥ 80 % figure in
`docs/ROADMAP.md` is a target, not a measurement.

### `scripts/crap.sc` — works, on an approximate input

The script reads scoverage's XML and applies `comp² × (1 − cov)³ + comp`. The
arithmetic is exact; the complexity is not. scoverage reports statement coverage
and carries no cyclomatic-complexity metric, and there is no complexity tool for
Scala 3 in this build, so the script derives

    comp(m) = max(1, statements in m marked branch="true")

which is exact for `if`, `match`, `try`/`catch` — the shapes that dominate this
codebase — and wrong in three known directions the script's own header spells
out: it under-counts short-circuit booleans, attributes nested lambdas and local
defs to the enclosing method, and treats an uninstrumented method as complexity
1. Read its output as a ranking of risk, not as a certified metric, and look at
a method near the limit before arguing with the threshold.

Anyone who moves one of these rows should do it in the same commit that changes
the script, and update `docs/ROADMAP.md` §"Phase 4" to match. Do not promote a
row on the strength of a run that exited 0 — the tool has to be shown to fail on
a defect it is supposed to catch.

## Why the acceptance pipeline is dormant

`CONTRIBUTING.md` § "Tests" states plainly that no Gherkin / APS pipeline
exists in this repository, that those rules from the original are dormant, and
that one is not to be scaffolded unless asked. `PLAN.md` §6.2 describes one in
detail, but the contributor guide is the later and more specific authority, and
the owner confirmed the exclusion when scoping this build.

If APS is adopted later, the constitution's constraints apply as written:
Babashka variants preferred with Go as fallback, installed fresh from upstream
rather than vendored; acceptance generation and execution run **sequentially**
and never concurrently with a whole-suite `mill __.test`; `gherkin-mutator` runs
must emit heartbeat progress (that is what `scripts/gherkin-mutate.sh` would
wrap); and manifests are tool-managed — never hand-edited.

## Constitution rules adopted verbatim

- **Small, reviewable increments.** One logical change per commit, Conventional
  Commits, committed as work completes rather than in one lump. Enforced by
  `CONTRIBUTING.md` § "Granularity".
- **Testable vs environmentally-unsuitable module separation.** `modules/it` is
  the only module allowed to touch a real network or a container, and it is
  excluded from coverage, mutation, CRAP and CPD runs.
- **Property tests kept out of routine verification.** `verify.sh` passes
  `--exclude-tags=Property`, so the suites run on request rather than in the
  default gate and mutation and coverage numbers stay comparable
  build-to-build. There are 25 ScalaCheck property suites (194 properties)
  across `domain` (9), `core` (6), `codec` (7), `transport` (2) and `client`
  (1), built on per-module `PropertyBase` traits (in `PropertyBaseProps.scala`)
  that pin the ScalaCheck seed so a counterexample is reproducible rather than
  a flake. Every module's `PropertyBase.munitTests()` mechanically tags every
  property test in its subclasses with `Property`, so a property written without
  an explicit `.tag(Property)` cannot silently rejoin the routine gate; in
  addition, `verify.sh --properties` enforces both a total `PROPERTY_TEST_FLOOR`
  and a fresh, non-zero per-module JUnit property count across all five
  modules. Codec round-trip/totality/redaction/field-index/timestamp laws,
  renderer laws, pagination value types, transport bounded-body/port laws,
  `PageWalk` laws (`PageWalkProps`), and retry bounds are all covered — see
  `docs/ROADMAP.md` §"Phase 2".
- **Project-local caches.** `out/` and `.cache/` live inside the worktree and are
  gitignored; nothing the build does writes outside the project.
- **Inspect `--help` or the docs before relying on an unfamiliar command.**
- **Run `./verify.sh` before every handoff.** The ordered gate is §6.6 of
  `PLAN.md`; the script is the executable copy of it. Acceptance is dormant,
  while CPD (against baseline `93`) and CRAP (limit `30`) run under
  `./verify.sh --with-slow`; a green `./verify.sh` certifies formatting, lint, a
  zero-warning compile, the unit suite, the architecture boundaries, and the
  coverage gate.

## Deviations from `PLAN.md`, with reasons

| `PLAN.md` says                   | Reality                                                             | Recorded in |
| -------------------------------- | -------------------------------------------------------------------- | ----------- |
| Models generated or curated?     | Curated, fixtures over spec                                          | ADR-0001    |
| `Exec[F]` vs cats-effect/ZIO     | Hand-rolled `Exec[F]`                                                | ADR-0002    |
| `upickle` over `circe`/`jsoniter` | jsoniter-scala                                                              | ADR-0003    |
| `softwaremill/retry` first       | Disqualified at resolution; retry implemented in `core`              | ADR-0004    |
| `Future` API vs style guide's Ox | `Future`, per the owner's decision                                   | ADR-0005    |
| Mill 0.12.x                      | Mill 1.4.1 (originally bootstrapped at 1.1.7)                        | ADR-0006    |
| Gherkin acceptance pipeline      | Dormant, not scaffolded                                              | this file   |
| Stryker4s / CPD / CRAP gate the build | CPD and CRAP run under `./verify.sh --with-slow`; Stryker4s runner proven, score pending | this file |
