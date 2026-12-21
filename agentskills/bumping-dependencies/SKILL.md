---
name: scala-cli-bumping-dependencies
description: Add, remove or bump dependencies of the Scala CLI build, keeping the dependency lock file (project/dependencies.lock) in sync. Use when changing versions in project/deps/package.mill, Mill plugins, the Mill version, Scala / Scala.js versions, or when a Mill task fails on artifacts which are not pinned or don't have the pinned hashes.
---

# Bumping dependencies (Scala CLI)

Every artifact the build resolves is pinned, with its SHA-1 and SHA-256 hashes, in
`project/dependencies.lock`. Mill **fails to resolve** an artifact which is not in the lock file, or
which doesn't have its hashes. This is how we know that an artifact served by the Maven Central
mirror the build falls back to is the one of Maven Central. See the
[Dependency lock](../../DEV.md#dependency-lock) section of `DEV.md` for the details.

## Where dependencies are declared

| What                                                    | Where                                               |
|---------------------------------------------------------|-----------------------------------------------------|
| Libraries, Scala / Scala.js / Java versions             | `project/deps/package.mill` (`Deps`, `Scala`, `Java`) |
| Mill plugins (the meta-build)                           | `mill-build/build.mill` (declared in `Deps` as well) |
| Mill itself                                             | `.mill-version` (and the `mill` / `mill.bat` scripts) |
| Dependencies of a single module                         | `mvnDeps` / `compileMvnDeps` in `build.mill`        |

Some versions have to be kept in sync with others: read the comments next to the one you change
(e.g. the jni-utils version follows the coursier one), and check for other usages of the old version
string (docs, tests, `.github/`).

## Steps

1. Change the version (or add / remove the dependency).
2. Regenerate the lock file. This is the only way to resolve an artifact which is not pinned yet:
   ```bash
   DEPENDENCY_LOCK_WRITE=true ./mill -i dependencyLock.write
   ```
3. Check its new hashes against the checksums published on Maven Central:
   ```bash
   ./mill -i dependencyLock.verify --since HEAD   # only what changed since the last commit
   ```
4. Review `git diff project/dependencies.lock`: it should only show the artifacts you meant to
   change and their transitive dependencies. Anything else is a red flag: stop and report it.
5. Check that the resolved artifacts are exactly the ones of the lock file, then build and test:
   ```bash
   ./mill -i dependencyLock.check
   ./mill -i __.compile
   ```
   Run the unit / integration tests relevant to the dependency (see the `unit-tests` and
   `integration-tests` skills).
6. If the change affects options, directives or versions shown in the docs, regenerate the reference
   docs: `./mill -i 'generate-reference-doc[]'.run`.
7. Commit `project/dependencies.lock` together with the change.

## Rules

- **Never edit the lock file by hand.**
- **Never regenerate the lock file to silence a hash mismatch** ("Artifacts whose hashes are not
  the ones of the lock file") of an artifact you did not change: it means the artifact is not the
  one which was pinned. Compare the file given in the message with the checksum Maven Central
  publishes; delete it from the coursier cache if it is a corrupted download, and report it
  otherwise.
- Don't set `DEPENDENCY_LOCK_WRITE` for anything else than `dependencyLock.write`: it turns off the
  check of artifacts which are not pinned.
- If `dependencyLock.verify` fails, the hash in the lock file is not the one Maven Central
  publishes: do not commit it.

## Troubleshooting

- **A task fails on artifacts which are not pinned, even after `dependencyLock.write`**: the task
  resolves something the lock file doesn't know of. Add it to `dependencyLockExtraClasspaths` of its
  module (see `Cli` in `build.mill` for an example), then regenerate the lock file.
- **`dependencyLock.check` reports a module whose dependencies are not pinned**: a new module
  doesn't extend `DependencyLockJavaModule`. Modules extending the shared traits of
  `project/settings/package.mill` (`ScalaCliModule`, `HasTests`, …) already do.
- **Scala Steward PRs** get the lock file updated by a `postUpdateHook` (see `.scala-steward.conf`);
  the CI verifies the new hashes against Maven Central. The Mill plugin Scala Steward adds with
  `--import` is not pinned: artifacts of `--import`ed dependencies only get a warning.
- The logic of the lock lives in `mill-build/mill-build/src/` (`DependencyLockFile.scala` is free of
  Mill, `DependencyLock.scala` is the Mill side). Its tests:
  `scala-cli test .github/scripts/dependency-lock.test.scala`.
