# Readiness review — what stands between this repo and a third party using it

The library itself is done: 445 of 445 in-scope operations, `./verify.sh
--with-slow` green, 99.87 % domain statement / 100.00 % branch coverage
(99.22 %–100.00 % statement and 97.91 %–100.00 % branch across all five
modules), 6,350 unit tests. What follows is
everything *else* a consumer needs, assessed honestly against the state of the
repo rather than against intentions.

Every claim below was checked against the repository on 2026-12-20. Where
something could not be checked from inside a clone — whether a workflow has
actually run on the forge, whether a page is actually served — it says so
rather than guessing.

## Blocking — remaining quality-evidence gap

| Gap | Why it blocks | Where it lands |
| --- | --- | --- |
| **No mutation score.** `scripts/mutate.sh` exists and the Stryker4s runner is proven against these sources, but a scored run has never completed — it needs roughly 1400 `mill test` invocations. `PLAN.md` §10 asks for ≥ 80 %. | The number that would justify trusting the test suite does not exist. Coverage says lines were executed, not that a broken line would be caught. | a nightly run long enough to finish |

## Important — these decide whether adoption survives contact

| Gap | Why it matters |
| --- | --- |
| **The site has never been observed deployed.** `.github/workflows/site.yml` builds with `scripts/site.sh` and publishes `out/site/html`, and the guides' snippets are compiled against the real sources on every pull request. But the workflow depends on a repository setting (Settings → Pages → Source must be "GitHub Actions") that cannot be verified from a clone. Until someone confirms the page is served, treat hosted documentation as unproven rather than done. |
| **Duplication is tracked debt, not a clean result.** `./verify.sh --with-slow` passes, but it passes against a *recorded baseline* of 93 groups in `verify.sh` (lowered from earlier 363/159/151/118/116/100/99/97/96/94 baselines after `groupedImports = Merge`, promoting `ArrayElements` and `PagingQuery`, collapsing duplicated domain models, extracting shared codec DTO helpers, qualifying `CodebergRequest.*` builders across `modules/client/src`, unifying `ApiPipeline` response settlement, centralizing scoped Actions, Webhook, and Quota request builders, removing redundant 3-arity `NestedMembers` overloads, centralizing `SecretHash`-backed product hashing, and sharing `JsonFields.EmptyOrderedMap`). The gate fails on any increase, which is the useful property; it does not mean the code is free of duplication. `docs/LEDGER.md` names the promoted helpers and remaining ownership rules. |

## Resolved since this document was first written

Checked, not assumed:

- **Published `0.1.1` release** — `Publish.version` is `"0.1.1"`, tags `v0.1.0` and `v0.1.1` exist, and all five `com.worxbend` artifacts for `0.1.1` are on Maven Central (`0.1.0` never reached Central, as `build.mill` notes).
- **Release process** — `RELEASING.md` documents the steps, the signing key handling and the tag convention.
- **Contribution path** — `CONTRIBUTING.md`, `CODE_OF_CONDUCT.md`, `SECURITY.md`, `.github/pull_request_template.md` and four issue templates all exist.
- **CI a contributor can see** — GitHub workflows (`ci`, `nightly`, `release`, `site`) alongside the Forgejo one, and the repository now has a remote. Every `uses:` is pinned to a commit SHA, and `.github/dependabot.yml` keeps those pins current.
- **Binary-compatibility policy** — MIMA is wired on the shared publish trait via `mill-mima` 0.2.2 and armed with `Publish.binaryCompatibleWith = Seq("0.1.1")` in `build.mill`. `RELEASING.md` carries the measured filter needed for the static forwarders on response models.
- **Worked examples that compile** — `modules/examples` is inside the gate, so an example that stops compiling fails the build. `verify.sh` step 3 exists specifically to stop a source tree drifting outside the build.
- **Task-oriented documentation** — ten guides under `site/src/guides/`, with mdoc compiling their snippets.
- **`--with-slow` is green** — `verify.sh` tracks the `93` CPD baseline (`ArrayElements`, `PagingQuery`, and `PathSegment` promoted; duplicate domain models collapsed; shared codec helpers extracted; `CodebergRequest.*` builders qualified; `ApiPipeline` response settlement unified; scoped Actions, Webhook, and Quota request builders centralized; redundant 3-arity `NestedMembers` overloads removed; `SecretHash`-backed product hashing centralized; `JsonFields.EmptyOrderedMap` shared) and enforces the CRAP ≤ 30 gate.
- **Property coverage across all three `PLAN.md` §6.3 areas** — 25 ScalaCheck suites (194 properties) under `./verify.sh --properties` covering `domain` (9), `core` (6), `codec` (7, including `WireDtoRedactionProps`), `transport` (2), and `client` (1, `PageWalkProps`).

## Nice to have — post-0.1.1

- Dependency update automation for the Scala and Mill side is configured but unobserved. `renovate.json` covers Mill itself, the Mill plugins, the `Versions` pins in `build.mill` and the version-plus-sha256 pairs for scala-cli, Coursier and PMD — all through regex managers, because Renovate has no Mill manager (checked 2026-09-29). What cannot be checked from a clone is whether the Renovate app is enabled on the GitHub repository; until a Renovate pull request has been seen, treat this as wired, not proven. The GitHub Actions pins stay with `.github/dependabot.yml`, and Renovate's own Actions manager is disabled so the two never overlap.
- A spec-drift issue opener rather than a warning in a log.
- Scala.js / Native cross-builds, which `PLAN.md` §0 explicitly defers.
- A JMH harness. `scripts/alloc-bench.sh` measures allocation and wall-clock off the real golden fixtures and is what the codec work was judged against, but it is a single-threaded counter that does not fork a JVM per benchmark — its own header documents the two ways that misleads.
