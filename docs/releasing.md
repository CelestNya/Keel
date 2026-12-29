# Releasing Keel

[Release Keel](../.github/workflows/release.yml) runs when a new `v*` tag is
pushed. Manual runs always simulate. A tag push also simulates unless the
repository variable `KEEL_PUBLISH` is exactly `true`. The separate
[Cross-platform jars](../.github/workflows/bundles.yml) workflow remains
available for builds without publication.

## Preview without credentials

Use Python 3.11 or later. Run these commands from the repository root.

```sh
./gradlew --configure-on-demand :releaseTargets
python3 -B .github/release/release.py preview --tag v0.1.0-alpha.1
KEEL_TEST_TARGETS=build/release/targets.txt python3 -B -m unittest discover -s .github/release -v
```

The preview writes `build/release/plan.json` with file names, channels,
changelogs and per-platform metadata. The tests exercise uploads, conflicts
and recovery against in-memory services with synthetic file contents.
The target list comes from the Stonecutter projects registered by
[Targets.kt](../build-logic/src/main/kotlin/keel/Targets.kt).

To verify real [distribution JARs](native-bundles.md#cross-compiling-on-macos)
and construct the multipart bodies locally, use the matching tag and files.

```sh
python3 -B .github/release/release.py dry-run --tag v0.1.0-alpha.1 \
  --directory build/bundles --only 1.21.1-fabric,1.21.1-neoforge
```

Omit `--only` to check the full matrix. A host-only JAR fails validation.
Neither command needs an actual Git tag, credentials or network access once
the target list and input files exist.

For a complete CI rehearsal, select **Actions → Release Keel → Run workflow**,
choose the branch, and enter the proposed tag and optional targets. This builds
the entire matrix, tests packaged JNI on five runners, and saves the
`keel-bundles` and `keel-release-plan` Actions artifacts. It never creates
a GitHub release or sends files to either mod platform. The summary lists
the selected files. Remote permission and catalog checks run only on live tags.

## One-time setup

Create the two projects and grant the publishing accounts file upload rights.
In **Settings → Secrets and variables → Actions**, configure the following.

| Setting | Kind | Value |
|---|---|---|
| `MODRINTH_TOKEN` | Secret | [Personal token](https://modrinth.com/settings/pats) with user read, project and version read access, and version creation |
| `CURSEFORGE_TOKEN` | Secret | [CurseForge author upload token](https://authors.curseforge.com/), separate from a Core API key |
| `MODRINTH_PROJECT_ID` | Variable | Modrinth project ID, not the slug |
| `CURSEFORGE_PROJECT_ID` | Variable | Numeric CurseForge project ID |
| `KEEL_TARGETS` | Optional variable | Comma-separated exact targets, e.g. `1.20.1-forge,1.21.1-fabric`. Empty selects all. |
| `KEEL_PUBLISH` | Variable | Enable last by setting to `true`. Remove it or set `false` to disable publication. |

GitHub supplies the workflow token. Only the GitHub release and CurseForge
receipt jobs request write access to repository contents. Restrict creation
of release tags to trusted maintainers and tag reviewed commits. Never put
tokens in the repository, tag, workflow inputs or release notes.

## Publish

Prepare a nonempty level-two heading in [CHANGELOG.md](../CHANGELOG.md).
The publisher looks for the exact version, then its base version, then
`## Unreleased`. For example, `## 0.1.0 — Unreleased` covers
`v0.1.0-alpha.1` through `v0.1.0`. Relative Markdown links resolve against
the tag. Missing notes or an unknown target stop the run.

| Tag example | Modrinth and CurseForge | GitHub |
|---|---|---|
| `v0.1.0-alpha.1` | alpha | prerelease |
| `v0.1.0-beta.2` | beta | prerelease |
| `v0.1.0-rc.1` | beta | prerelease |
| `v0.1.0` | release | release |

Push a new tag on the intended commit. The workflow passes its version to
Gradle as `-Pmod.version`, leaving `gradle.properties` unchanged.

```sh
git tag v0.1.0-alpha.1
git push origin v0.1.0-alpha.1
```

After builds and smoke tests pass, the workflow checks credentials, the tag
commit, selected archives and platform catalogs. It stages GitHub assets
in a draft and verifies their SHA-256 digests before publishing. Separate
jobs then send one file per Minecraft and loader pair to
[Modrinth](https://docs.modrinth.com/api/operations/createversion/) and
[CurseForge](https://support.curseforge.com/support/solutions/articles/9000197321-curseforge-upload-api).
Each job reports results and links in the Actions summary. A successful
upload can still require platform review.

## Recovery

Use **Re-run failed jobs** on the original run, or re-run the individual
platform job while the build artifact is retained. Keep the tag, project IDs
and target selection unchanged. A new build can produce different bytes.
The publisher refuses to replace existing files with different content.
It checks GitHub asset digests, Modrinth SHA-512 hashes and CurseForge file
receipts. Requests are paced, with backoff for rate limits and transient
read failures. The workflow stops at the first error in each platform job.

Keep the hidden `keel-release` JSON comment in the GitHub release body.
It records the commit, project IDs, file-set digest and CurseForge file IDs.
It contains no credentials. Avoid editing release notes during publication.

The CurseForge upload API does not list previous uploads. The job writes a
`pending` filename before each upload and replaces it with a receipt after
success. If the result is uncertain, inspect the project dashboard, including
files awaiting review. In the GitHub release editor, add the confirmed
filename and numeric file ID to `receipts` if accepted. If the upload
definitely failed, leave `receipts` unchanged. In either confirmed case
remove the `pending` property, preserve valid JSON and re-run just the
CurseForge job. If the result is still unknown, wait for confirmation.
