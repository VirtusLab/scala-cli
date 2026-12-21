## Developer docs

### Requirements

Building Scala CLI requires JVM 17 to work properly.

In theory, our build is able to download and install for its own needs JVM 17 on some OSes however it may not work in
Intellij / Metals out of the box.

The Scala CLI sources ship with Mill launchers, so that Mill itself doesn't need to be installed on your system.

The build depends on git submodules, so make sure they're checked out before building:

```bash
git clone --recurse-submodules https://github.com/VirtusLab/scala-cli.git
# or, in an existing clone
git submodule update --init
```

### Mill plugins built from source

The [mill-native-image](https://github.com/alexarchambault/mill-native-image) Mill plugin (and its
`mill-native-image-upload` companion) is not pulled as a published artifact. Instead, its sources live in the
`mill-native-image/` git submodule and are compiled by the Mill meta-build (`mill-build/build.mill`).
The meta-build also declares the other Mill plugin dependencies of the build.

To bump it, check out the desired commit in the submodule and commit the updated submodule pointer:

```bash
git -C mill-native-image fetch origin
git -C mill-native-image checkout <commit>
git add mill-native-image
```

### Common commands

#### Running the CLI from sources

Run the `scala` target with Mill:
```bash
./mill -i scala …arguments…
```

This is the equivalent of running the `cli` task with the default Scala version:
```bash
./mill -i 'cli[]'.run …arguments…
```

#### Debugging the CLI from sources

```bash
./mill -i debug debug-port …arguments…
```

which is short for:
```bash
./mill -i 'cli[]'.debug debug-port …arguments…
```
E.g:
```bash
./mill -i 'cli[]'.debug 5050 ~/Main.scala -S 3.3.0
```

#### Run unit tests

This command runs the unit tests from the `build-module` module.

```bash
./mill 'build-module.test'
```

If you want to run unit tests for another module, set `module_name` to the name of the module from which you want to run
the unit tests:

```bash
./mill 'module_name.test'
```

To can filter unit test suites:

```bash
./mill 'build-module[].test' 'scala.build.tests.BuildTestsScalac.*'
./mill 'build-module[].test' 'scala.build.tests.BuildTestsScalac.simple'
```

#### Run integration tests with the JVM launcher

```bash
./mill integration.test.jvm
```

Filter test suites with

```bash
./mill integration.test.jvm 'scala.cli.integration.RunTestsDefault.*'
./mill integration.test.jvm 'scala.cli.integration.RunTestsDefault.Multiple scripts'
```

You can pass the `--debug` option to debug Scala CLI when running integration tests. Note that this allows to debug the
Scala CLI launcher (the app) and not the integration test code itself. The debugger is being run in the `attach` mode.

```bash
./mill integration.test.jvm 'scala.cli.integration.RunTestsDefault.*' --debug
```

The debug option uses 5005 port by default. It is possible to change it as follows:

```bash
./mill integration.test.jvm 'scala.cli.integration.RunTestsDefault.*' --debug:5006
```

#### Run integration tests with the native launcher

(generating the launcher can take several minutes)

```bash
./mill integration.test.native
./mill integration.test.native 'scala.cli.integration.RunTestsDefault.*'
```

#### Generate JUnit test reports

As running tests with mill generates output in a non-standard JSON format, we have a script for converting it to the 
more well known JUnit XML test report format which we can then process and view on the CI.
In case you want to generate a test report locally, you can run the following command:

```bash
.github/scripts/generate_junit_reports.sc <test suite title> <test report title> <output-path out/
```

The test should fail when no test reports were found or if no tests were actually run.

#### Generate native packages

Build native packagers:

* `deb` for linux
* `msi` for windows
* `dmg` and `pkg` for macOS

(generating native packager for specified format)

```bash
./mill -i scala package ..arguments... --deb --output 'path.deb'
./mill -i scala package ..arguments... --dmg --output 'path.dmg'
./mill -i scala package ..arguments... --pkg --output 'path.pkg'
```

#### IDE Import

The Scala CLI repository should work when imported automatically from Mill to IDEA IntelliJ and Metals.
Please raise an issue if you run into any problems.

When working with IntelliJ make sure that the project's Java is set correctly.
To confirm, check under `File -> Project Structure` that:

- in `Project Settings/Project` `SDK` and `Language level` is set to **17**
- in `Project Settings/Modules` all the modules have `Language level` set to **17**
- in `Platform Settings/SDKs` only **Java 17** is visible

Otherwise, some IDE features may not work correctly, i.e. the debugger might crash upon connection.

#### Generate a native launcher

```bash
./mill -i show 'cli[]'.nativeImage
```

This prints the path to the generated native image.
The file named `scala` at the root of the project should also
be a link to it. (Note that the link is committed and is always there,
whether the files it points at exists or not.)

#### Generate a JVM launcher

```bash
./mill -i show 'cli[]'.launcher
```

This prints the path to the generated launcher. This launcher is a JAR,
that directly re-uses the class directories of the modules of the project
(so that cleaning up those classes will break the launcher). If this is a
problem (if you wish to run the launcher on another machine or from a
Docker image for example), use a native launcher (see above) or a standalone
JVM one (see below).

#### Generate a standalone JVM launcher

```bash
./mill -i show 'cli[]'.standaloneLauncher
```

This prints the path to the generated launcher. This launcher is a JAR,
that embeds JARs of the scala-cli modules, and downloads their dependencies
from Maven Central upon first launch (using the coursier cache, just like
a coursier bootstrap).

### Helper projects

A number of features of Scala CLI are managed from external projects, living under
the [`scala-cli`](https://github.com/scala-cli) and [`VirtusLab`](https://github.com/VirtusLab) organizations on GitHub. These
projects can be used by Scala CLI as libraries pulled before it's compiled, but also
as binaries. In the latter case, Scala CLI downloads on-the-fly binaries from these
repositories' GitHub release assets, and runs them as external processes.

Here's some of the more important external projects used by Scala CLI:

- [scala-js-cli-native-image](https://github.com/VirtusLab/scala-js-cli): provides a binary running the
  Scala.js linker
- [scala-cli-signing](https://github.com/VirtusLab/scala-cli-signing): provides both libraries and binaries to handle
  PGP concerns in Scala CLI
- [scala-packager](https://github.com/VirtusLab/scala-packager): provides a library to package applications 
  in native formats
- [libsodiumjni](https://github.com/VirtusLab/libsodiumjni): provides minimal JNI bindings for
  [libsodium](https://github.com/jedisct1/libsodium), that is used by Scala CLI to encrypt secrets
  uploaded as GitHub repository secrets in the `publish setup` sub-command
- [scala-cli-setup](https://github.com/VirtusLab/scala-cli-setup): a GitHub Action to install Scala CLI.
- [bloop-core](https://github.com/scala-cli/bloop-core): a fork of [bloop](https://github.com/scalacenter/bloop)
  stripped up of its benchmark infrastructure and build integrations.
- [no-crc32-zip-input-stream](https://github.com/VirtusLab/no-crc32-zip-input-stream): A copy of `ZipInputStream` 
  from OpenJDK, with CRC32 calculations disabled.
- [lightweight-spark-distrib](https://github.com/VirtusLab/lightweight-spark-distrib): a small application allowing
  to make Spark distributions more lightweight.
- [java-class-name](https://github.com/VirtusLab/java-class-name): a small library to extract class names
  from Java sources.

Legacy projects:
- [scalafmt-native-image](https://github.com/VirtusLab/scalafmt-native-image): GraalVM native-image launchers
  for `scalafmt` (used for `scalafmt` versions < 3.9.1, no longer maintained)

The use of external binaries allows to make the Scala CLI binary slimmer and faster
to generate, but also allow to lower memory requirements to generate it (allowing to
generate these binaries on the GitHub-provided GitHub actions hosts).

### Website

The Scala CLI website is built with [Docusaurus](https://v1.docusaurus.io/en/) and
uses [Infima](https://infima.dev/docs/layout/spacing) for styling.

Ensure you are using Node >= 16.14.2.

#### Generate the website once

```bash
cd website
yarn
yarn build
npm run serve
```

#### Generate the website continuously

```bash
cd website
yarn
yarn run start
```

### Verifying the documentation

We have a built-in tool to validate `.md` files called [Sclicheck](/sclicheck/Readme.md).
All `Sclicheck` tests can be run with `Mill` + `munit`: (and this is what we run on the CI, too)

```bash
./mill -i 'docs-tests[]'.test
```

The former also includes testing gifs and `Sclicheck` itself.
To just check the documents, run:

```bash
./mill -i 'docs-tests[]'.test 'sclicheck.DocTests.*'
```

You can also check all root docs, commands, reference docs, guides or cookbooks:

```bash
./mill -i 'docs-tests[]'.test 'sclicheck.DocTests.root*'
./mill -i 'docs-tests[]'.test 'sclicheck.DocTests.guide*'
./mill -i 'docs-tests[]'.test 'sclicheck.DocTests.command*'
./mill -i 'docs-tests[]'.test 'sclicheck.DocTests.cookbook*'
./mill -i 'docs-tests[]'.test 'sclicheck.DocTests.reference*'
```

Similarly, you can check single files:

```bash
./mill -i 'docs-tests[]'.test 'sclicheck.DocTests.<category> <doc-name>'
```

For example, to run the check on `compile.md`

```bash
./mill -i 'docs-tests[]'.test 'sclicheck.DocTests.command compile'
```

## Scala CLI logos

Package with various logos for scala-cli can be found
on [google drive](https://drive.google.com/drive/u/1/folders/1M6JeQXmO4DTBeRBKAFJ5HH2p_hbfQnqS)

## Launcher script

There is a script `scala-cli-src` in the repository root that is intended to work exactly like released scala-cli, but
using a binary compiled the worktree.
Just add it to your PATH to get the already-released-scala-cli experience.

## CI change detection

On pull requests, the CI workflow detects which files changed and skips jobs that are not relevant.
Pushes to `main`, `v*` tags, and manual dispatches run everything, except for the opt-in jobs
listed below (`[test_legacy_lts]`, `[test_legacy_lts_rc]`, `[test_lts_rc]`, `[test_lts_all_platforms]`, `[test_rc_arm64]`), which only ever
run in full on pull requests. Pushes to `main` and `v*` tags always run the same set of tests.
Sanity jobs (macOS, static, mostly-static, JVM bootstrapped, Scala 2.12 and 2.13, the Scala 3 LTS
groups on the JVM launcher and on Windows, and the Scala 3 RC group on Linux ARM64) only run tests
tagged as sanity there as well; all but the first four can be made to run everything on pull
requests only, with the keywords below.
The full Scala 3.9 LTS and 3.3 LTS groups always run on the native Linux launcher.
The Scala 3.3 LTS RC group is skipped entirely, unless requested with one of the keywords below.
The Scala 3.9 LTS RC group is skipped entirely, unless requested with `[test_lts_rc]` or `[test_all]`.

### Override keywords

You can force specific job groups to run regardless of which files changed by including
these keywords anywhere in the PR body (description):

| Keyword | Effect |
|---------|--------|
| `[test_all]` | Run **all** CI jobs, no skipping |
| `[test_native]` | Force native launcher builds and native integration tests |
| `[test_integration]` | Force JVM integration tests |
| `[test_docs]` | Force documentation tests |
| `[test_format]` | Force format and scalafix checks |
| `[test_legacy_lts]` | Run Scala 3.3 (legacy) LTS native integration tests on all platforms (the Linux ones always run), and run all of them on the JVM launcher rather than just the sanity ones. PRs only; also enabled by `[test_all]` |
| `[test_legacy_lts_rc]` | Run the Scala 3.3 (legacy) LTS RC integration tests (on the JVM and native Linux launchers), without the other opt-in jobs. PRs only; also enabled by `[test_legacy_lts]` and `[test_all]` |
| `[test_lts_rc]` | Run the Scala 3.9 (current) LTS RC integration tests (on the JVM and native Linux launchers). PRs only; also enabled by `[test_all]` |
| `[test_lts_all_platforms]` | Run Scala 3.9 LTS native integration tests on platforms other than Linux and Windows, and run all of them on the JVM launcher and on Windows rather than just the sanity ones. PRs only; also enabled by `[test_all]` |
| `[test_rc_arm64]` | Run all the Scala 3 RC integration tests on Linux ARM64, rather than just the sanity ones. PRs only; also enabled by `[test_all]` |
| `[test_all_scala_2]` | Run all the integration tests in the Scala 2.12 and 2.13 jobs, rather than just the sanity ones. PRs only; also enabled by `[test_all]` |
| `[test_all_scala_2_12]` | Run all the integration tests in the Scala 2.12 jobs, rather than just the sanity ones. PRs only |
| `[test_all_scala_2_13]` | Run all the integration tests in the Scala 2.13 jobs, rather than just the sanity ones. PRs only |

For example, if your PR only touches documentation, but you want to verify native
launchers still build, add `[test_native]` to the PR description.

## Releases

Instructions on how to
release - [Release Procedure](https://github.com/VirtusLab/scala-cli/blob/main/.github/release/release-procedure.md)

## Debugging BSP server

The easiest way to debug BSP sever is using `scala-cli-src` script with `--bsp-debug-port 5050` flag (the port should be
unique to the workspace where BSP will be debugged). In such case BSP will be launched using local source and will run
on JVM. It will also expects a debugger running in the listen mode using provided port (so the initialization of the
connection can be debugged). In such case we recommend to have option to auto rerun debugging session off (so there is
always a debugger instance ready to be used).

## GraalVM reflection configuration

As Scala CLI is using GraalVM native image, it requires a configuration file for reflection.
The configuration for the `cli` module is located
in [the reflect-config.json](modules/cli/src/main/resources/META-INF/native-image/org.virtuslab/scala-cli-core/reflect-config.json)
file.

When adding new functionalities or updating dependencies, it might turn out the reflection configuration for some class
may be missing. The relevant error message when running `integration.test.native` may be misleading,
usually with a `ClassNotFoundException` or even with a functionality seemingly being skipped.
This is because logic referring to classes with missing reflection configuration may be skipped for the used native
image.

To generate the relevant configuration automatically, you can run:

```bash
./mill -i 'cli[]'.runWithAssistedConfig <scala-cli-sub-command> <args> <options>
```

Just make sure to run it exactly the same as the native image would have been run, as the configuration is generated for
a particular invocation path. The run has to succeed as well, as the configuration will only be fully generated after an
exit code 0.

```text
Config generated in out/cli/<scalaVersion>/runWithAssistedConfig.dest/config
```

As a result, you should get the path to the generated configuration file. It might contain some unnecessary entries, so
make sure to only copy what you truly need.
As the formatting of the `reflect-config.json` is verified on the CI, make sure to run the following command to adjust
it accordingly before committing:

```bash
./mill -i __.formatNativeImageConf
```

For more info about reflection configuration in GraalVM,
check [the relevant GraalVM Reflection docs](https://www.graalvm.org/latest/reference-manual/native-image/dynamic-features/Reflection/).

## Dependency lock

The artifacts the build depends on are pinned in `project/dependencies.lock`: every artifact resolved by the modules of
the build and by its meta-build (the Mill plugins, and the libraries of Mill itself) is listed there, with its SHA-1 and
SHA-256 hashes.

### Why dependencies are pinned

We resolve dependencies from Maven Central, and, as it rate-limits the CI at times, from
[Google's mirror of it](https://storage-download.googleapis.com/maven-central/index.html) when it fails us.
Maven Central is where the artifacts are published, and the repository we trust. The mirror is a copy of it, and
coursier only checks an artifact against the checksum of the repository it comes from. So nothing would tell us if the
mirror, by mistake or because it was compromised, served an artifact which is not the one of Maven Central. That
artifact would then run in our builds and end up in our launchers.

The lock file closes that gap: its hashes are checked against the checksums published on Maven Central when they
change, and an artifact is only used if it has the hashes of the lock file, whichever repository it was downloaded
from. It also means that an artifact replaced after it was pinned would be noticed, be it on the mirror, in a cache of
the CI or on Maven Central itself.

It does not protect against an artifact which was already malicious when it was published and pinned: bumping
a dependency is still a matter of trusting its publisher.

### When the hashes are checked

- Whenever a module resolves dependencies, in the build and in its meta-build: the task fails if an artifact is not in
  the lock file, or does not have its hashes. This happens locally and in every CI job, including the release ones.
- On the CI, for every pull request: `dependencyLock.check` fails unless the resolved artifacts are exactly the ones of
  the lock file, and `dependencyLock.verify` checks the hashes which changed against the checksums published on Maven
  Central.

### Updating the lock file

After adding, removing or bumping a dependency (a Mill plugin, Mill itself and the Scala versions included), Mill fails
to resolve it until the lock file is regenerated:

```bash
DEPENDENCY_LOCK_WRITE=true ./mill -i dependencyLock.write
```

`DEPENDENCY_LOCK_WRITE=true` is what lets artifacts which are not pinned yet be resolved, don't set it for anything
else. Then check the new hashes against the checksums published on Maven Central:

```bash
./mill -i dependencyLock.verify --since HEAD # without --since, all the hashes are checked
```

Commit `project/dependencies.lock` along with the change. Have a look at its diff: it should only show the artifacts
you meant to change, and their transitive dependencies. The lock file is not meant to be edited by hand.

Scala Steward does this for its pull requests (see `postUpdateHooks` in `.scala-steward.conf`).

### When a check fails

```bash
./mill -i dependencyLock.check
```

checks that the artifacts Mill resolves are exactly the ones of the lock file, without asking Maven Central.

- An artifact is missing from the lock file (which also fails the tasks resolving it), or is listed there but no longer
  resolved: update the lock file as described above.
- An artifact does not have the hashes of the lock file (which also fails the tasks resolving it): it is not the one
  that was pinned. Do not update the lock file to make this pass without understanding where the difference comes from.
  The message gives the file: compare its checksum with the one published on Maven Central, and delete it from the
  coursier cache if it is a corrupted download.
- A task fails on artifacts which are not pinned even though the lock file is up-to-date: it resolves something the lock
  file doesn't know of. Add it to the `dependencyLockExtraClasspaths` of its module.
- A module is reported as not having its dependencies pinned: make it extend `DependencyLockJavaModule`.

### What is not pinned

The lock file covers what the modules of the build and of its meta-build resolve, and the static libraries the native
launchers are linked against. It does not cover:
- the Mill launcher and what it downloads to start Mill (the `mill` script only downloads from Maven Central),
- the tools the build downloads by other means (the coursier CLI, JVMs, what `scalafix` resolves for `__.fix`),
- source JARs, which only IDEs use,
- the Mill plugins tools add to the meta-build with `--import` (i.e. Scala Steward, to read the dependencies of the
  build): Mill only warns about the artifacts such dependencies resolve to, as their versions are not ours to set,
- artifacts which are not downloaded (i.e. published locally),
- what Scala CLI itself downloads, in tests, in the CI steps running a released Scala CLI or when users run it.

Artifacts of other repositories than Maven Central (i.e. snapshots) are pinned as well, by their URL, but can't be
verified against Maven Central.

### Changing the tasks

The tasks are defined in `mill-build/mill-build/src/DependencyLock.scala`, and their logic in `DependencyLockFile.scala`
next to it, which has tests:

```bash
scala-cli test .github/scripts/dependency-lock.test.scala
```

## Overriding Scala versions in Scala CLI builds

It's possible to override the internal Scala version used to build Scala CLI,
as well as the default version used by the CLI itself with Java props.
- `scala.version.internal` - overrides the internal Scala version used to build Scala CLI
- `scala.version.user` - overrides the default Scala version used by the CLI itself

NOTE: remember to run `./mill clean` to make sure the Scala versions aren't being cached anywhere.

NOTE: the artifacts of another Scala version are not in the [dependency lock file](#dependency-lock), so Mill fails to
resolve them unless `DEPENDENCY_LOCK_WRITE=true` is set in the environment.

```bash
./mill -i clean
./mill -i --define scala.version.internal=3.4.0-RC1-bin-20231012-242ba21-NIGHTLY --define scala.version.user=3.4.0-RC1-bin-20231012-242ba21-NIGHTLY scala version --offline
# Scala CLI version: 1.x.x-SNAPSHOT
# Scala version (default): 3.4.0-RC1-bin-20231012-242ba21-NIGHTLY
```
