---
name: scala-cli-release-notes
description: Write release notes for a new Scala CLI version from a GitHub auto-generated "What's Changed" list. Use when adding a new version section to website/docs/release_notes.md, picking highlights, or preparing the GitHub release draft text.
---

# Writing release notes (Scala CLI)

Input: a GitHub auto-generated changelog (`## What's Changed` with `* <title> by @user in <PR URL>` lines,
`## New Contributors`, `**Full Changelog**`). Output: a new section on top of
`website/docs/release_notes.md`, plus a copy of that section in raw GitHub form for the release draft.
See `.github/release/release-procedure.md` for the surrounding release steps.

## Workflow

1. **Study precedent first.** Read the latest one or two sections of `website/docs/release_notes.md` and
   `git log -- website/docs/release_notes.md` (commits named `Add release notes for … vX.Y.Z`). Mirror their
   structure, tone and category names.
2. **Research the user-facing PRs.** Find each PR's commit with `git log --grep='#<number>'`, read the commit
   bodies (merged PRs often have many descriptive commits: `git log <merge>^1..<merge>^2`), docs changes under
   `website/docs/`, and `project/deps/package.mill` for versions. Don't describe features from PR titles alone.
3. **Suggest highlight candidates, then have the human verify them. This step is mandatory.** Use the
   [criteria below](#choosing-highlights) to decide what to suggest, then **ask the human** which candidates
   should be highlighted, with a short description of each (and the PR numbers). Also ask whether CI/test-infra
   work gets a highlight; by default it only goes into categories. Don't write any highlight before the human
   has answered: only highlight what they approved, even for items the criteria say are "always highlighted".
   If the human isn't available, stop and wait; don't fall back to your own selection.
4. **Write the section in raw GitHub form first** (`@user`, bare PR URLs) and save it as the GH copy
   (e.g. `./vX-Y-Z-release-notes-copy-for-gh.md`). Then insert it into `release_notes.md` right after
   `# Release notes`, above the previous version, and process links with the script (see below).
   Finally, unwrap the paragraphs and bullets of the GH copy (only there, see the wrapping rule below). The GH copy
   is a scratch file for the release draft: never commit it.
5. **Verify the snippets** with docs-tests (see below). Fix and re-run until they pass.
6. **Update release procedure**; A minor release (`vX.Y.0`) also bumps the
   `vX.Y` tag commands in `.github/release/release-procedure.md`, in a **separate commit**
   (e.g. `Bump release procedure for v1.20 series`). Check its current value, an earlier bump may have been skipped.

## Section layout

```markdown
## [vX.Y.Z](https://github.com/VirtusLab/scala-cli/releases/tag/vX.Y.Z)

### <Highlight title>
<prose + snippets>

Added by @user in https://github.com/VirtusLab/scala-cli/pull/NNNN

### Features
### Fixes
### Security
### Compatibility
### Deprecations
### Documentation
### Build and internal changes
### Updates

### New Contributors
* @user made their first contribution in https://github.com/VirtusLab/scala-cli/pull/NNNN

**Full Changelog**: https://github.com/VirtusLab/scala-cli/compare/vPREV...vX.Y.Z
```

- Highlights come first, outside the categories, most important first (default Scala version bumps, then
  features, then platform version support).
- Prefix highlights for experimental / `--power`-only features with `⚡` (e.g. `### ⚡ \`publish\` improvements`).
- Use only the categories that have entries. Keep entry lines verbatim from the input.
- **Every input entry must appear at least once.** An entry may be listed in more than one category (e.g. a
  dependency bump that brings a feature goes in both `Features` and `Updates`).
- Typical sorting: dependabot / scala-steward / launcher bumps and Scala version (RC) bumps → `Updates`;
  CI, test and build tooling → `Build and internal changes`; docs-only → `Documentation`.
- Credit each highlight with `Added by @user in <PR URL>`. **Put one PR URL per line**: the processing script
  can't handle `in <url> and <url>`, so split attributions (`Scala.js 1.23.0 was added by … in …` on one
  line, `Scala Native 0.5.13 was added by … in …` on the next), or place them next to the part they cover.
- **Line wrapping differs between the two copies.** In `release_notes.md`, prose and bullets may be wrapped
  (continuation lines of a bullet indented by 2 spaces), as in past releases. The **GH copy must not be
  hard-wrapped**: GitHub release notes render every newline as a line break, so there each paragraph and each
  bullet point is a single line, however long. Only start a new line for a new paragraph, bullet, heading, code
  block or a deliberately separate line (like split attributions). Unwrap the GH copy after inserting the
  section into `release_notes.md`; don't unwrap the website section.

## Choosing highlights

These criteria decide what to **suggest** to the human. They don't replace asking: the human verifies every
candidate before it becomes a highlight (see workflow step 3).

- **Follow precedent.** Look at what past releases highlighted (`grep -n '^### ' website/docs/release_notes.md`)
  and pick the same kinds of changes.
- **Version bumps are always highlighted:** stable and LTS Scala versions (default Scala, Scala 3 LTS),
  Scala Native and Scala.js. RC and nightly bumps are not, they only go under `Updates`.
- **Features are usually good candidates**: new commands, options, directives and supported platforms.
- **Important or breaking user-facing changes**: changed defaults, removed or deprecated features, changed
  behaviour or output, new requirements (e.g. a minimum JVM version), and security fixes.
- Usually not highlighted: internal refactors, CI/test-infra work, docs-only changes, routine dependency
  updates, unless the human asks for it.

## Snippets in highlights

Add snippets where they show the change. docs-tests (`sclicheck`) runs them, so make them runnable:

- ` ```scala compile ` / ` ```scala compile power ` compiles the snippet (`power` adds `--power`).
  Add `title=dir/File.scala` to write it into the workspace, so later `bash` blocks can use it.
- ` ```bash ` runs the commands; ` ```bash fail ` expects failure. Show expected output as `# …` comments.
  Those comments are documentation only, so they can name the versions of the release.
- **Snippets must keep passing in future builds.** The release notes are tested by docs-tests in every future
  build, against whatever Scala CLI is current then. Don't add anything that only passes for this release:
  - no `<!-- Expected: -->` / `<!-- Expected-regex: -->` check blocks in release notes. They tend to assert on
    things that change (default Scala version, Scala.js / Scala Native / JVM versions, log wording) and would
    break with the next bump. Let the exit code of the snippet do the verification;
  - no snippets that only pass with this release's versions, e.g. a `//> using scala 3.10.1` that a later
    build may stop supporting, a version-specific API, or a `bash fail` that only fails because of a current bug;
  - put specific versions in prose and `# …` output comments, not in commands. `--js` / `--native` /
    `-S 3.lts` stay valid; pinned RCs or nightlies do not.
- ` ```bash ignore `, ` ```text `, ` ```scala ` (without `compile`) are not run. Only use them for commands that
  change machine state (global config, `~/.ivy2/local`, Docker images, real repositories, secrets) or need
  credentials. Prefer a sandbox-local alternative instead, e.g. `publish … --publish-repository repo --signer none`
  publishes into the test's temp directory.
- Version-support highlights follow the established pattern:
  `scala-cli -e 'println("Hello from Scala.js 1.23.0!")' --js` (and `--native`), with the
  `Compiling project (Scala <default>, Scala.js <version>)` lines as comments.
- Check that directive values with spaces are quoted (`//> using publish.developer "id|Name Surname|URL"`).
  Try the commands from source (`./mill -i scala …`) before writing expected output.

## Processing links

The website copy needs Markdown links instead of GitHub mentions. After inserting the raw section:

```bash
scala-cli .github/scripts/process_release_notes.sc -- apply website/docs/release_notes.md
scala-cli .github/scripts/process_release_notes.sc -- verify website/docs/release_notes.md
```

(Note the `--`: without it `scala-cli` reads `apply` as an input file.) Bots (`dependabot[bot]`,
`github-actions[bot]`, `scala-steward`) stay as plain `@mentions`. Then confirm the diff only **adds** the new
section: `git diff --stat` should show insertions only. Never modify other releases' sections.

The GH copy keeps the raw form (`@Gedochao`, bare PR URLs), so it can be pasted into the GitHub release draft.

## Verifying

```bash
./mill -i 'docs-tests[]'.test 'sclicheck.DocTests*release*X.Y*'
```

e.g. `'sclicheck.DocTests*release*1.20*'`. Each version section is tested separately
(`root release_notes vX.Y.Z`). Look for the test in the output and make sure it actually ran and passed.

## Checklist

- [ ] Highlight candidates suggested using the criteria and verified by asking the human; snippets compile/run under docs-tests, with no `Expected` checks or
  version-pinned commands that would break with future bumps
- [ ] All input entries present (`grep` each PR number), categories match past releases
- [ ] New Contributors and Full Changelog lines included
- [ ] `process_release_notes.sc verify` passes; other releases untouched
- [ ] GH copy (raw links) saved, not committed; no hard-wrapped paragraphs or bullets
- [ ] Release procedure bumped in a separate commit for a new minor series
- [ ] Committed locally, nothing pushed
