---
name: scala-cli-integration-tests
description: Add or run Scala CLI integration tests. Use when adding integration tests, debugging RunTests/CompileTests/etc., or working in modules/integration.
---

# Integration tests (Scala CLI)

**Location**: `modules/integration/`. Tests invoke the CLI as an external process.

**Run**: `./mill -i integration.test.jvm` (all). Filter: `./mill -i integration.test.jvm 'scala.cli.integration.RunTestsDefault.*'` or by test name. Native: `./mill -i integration.test.native`. Other launchers: `nativeStatic`, `nativeMostlyStatic`, `jvmBootstrapped`.

**As on CI (parallel shards)**: CI runs the suites split in two shards, side by side: `./mill -i -j 2 'integration.shard[_].jvm'` (or `.native`, etc.; same filters). Each shard has its own Scala CLI home under `/tmp/scli-it-<hash>-<shard>`, so its own Bloop server; suites within a shard run sequentially. Use it to check a change to the test harness, the build wiring, or tests that touch Bloop or other machine-wide state (a test must only act on its own Scala CLI home: never kill every Bloop server or check for any running one). For a single suite, `integration.test` is simpler.

**Always set `CI=true` when running integration tests**, unless the user explicitly asks otherwise:

```bash
CI=true ./mill -i integration.test.jvm 'scala.cli.integration.RunTestsDefault.*'
```

This disables test parallelism within `integration.test` (one JVM per suite, one suite at a time) and makes `SCALA_CLI_IT_GROUP` skip the suites of other groups, so the run mirrors how the tests behave on CI. It is slower, but the extra time is an acceptable trade-off for reproducible results.

**Structure**: `*TestDefinitions.scala` (abstract, holds test logic) → `*TestsDefault`, `*Tests213`, etc. (concrete, Scala version trait). Traits: `TestDefault`, `Test212`, `Test213`, `Test39Lts`, `Test33Lts`, `Test3NextRc`.

**Adding a test**:
1. Open the right `*TestDefinitions` (e.g. `RunTestDefinitions` for `run`).
2. Add `test("description") { … }` using `TestInputs(os.rel / "Main.scala" -> "…").fromRoot { root => … }` and `os.proc(TestUtil.cli, "run", …).call(cwd = root)`.
3. Assert on stdout/stderr.

**Helpers**: `TestInputs(...).fromRoot`, `TestUtil.cli`. Test groups (CI): `SCALA_CLI_IT_GROUP=1..6` (1 default, 2 Scala 2.13, 3 Scala 2.12, 4 Scala 3.9 LTS, 5 Scala 3 RC, 6 Scala 3.3 LTS), from the suite name suffix (`suiteGroup` in `build.mill`).

**Shard balancing**: `integration.shard` splits suites using the CI durations in `suiteWeights` (`build.mill`); suites running GraalVM `native-image` are pinned to shard 0 (`nativeImageSuites`). When adding a long new suite or one building native images, update those.

**Sanity batches**: with `SCALA_CLI_IT_SANITY=true` (macOS, static, bootstrapped and Scala 2.12/2.13 CI jobs; on PRs, the Scala 2 jobs run everything with `[test_all]`, `[test_all_scala_2]` or `[test_all_scala_2_12]`/`[test_all_scala_2_13]`), only tagged tests run. Tag via `test("foo".sanity)` (all such jobs), `.scala2Sanity` (Scala 2.12 & 2.13 jobs), `.scala212Sanity` or `.scala213Sanity`. Keep these lists very short; on Scala 2 jobs, tag only tests likely to catch Scala 2 bump issues (e.g. artifacts published per full Scala version, Scala 2-only code paths).
