# Contributing to Intoniva

Anyone can contribute code, tests, documentation and fixes. You do not need collaborator access.

## Before you start

Search existing issues and PRs. For a small fix, fork the repository, branch from `main`, and open a PR. For a new feature, a permission change or a substantial redesign, open an issue first and agree on the scope with a maintainer.

## Build and verify

Start with the [README](README.md) for the applicable setup and distribution. Test the changed behavior and check one nearby case that should stay the same. Add a regression test when practical.

Exercise a tuner display or accessibility fix with a synthetic reference tone. Report tuning mode, frequency and whether the result came from a device or emulator.

### Project-specific checks and constraints

Before opening a pull request:

1. Keep the change focused and preserve offline-only behavior.
2. Do not add ads, analytics, tracking, accounts, or network permissions.
3. Run `./tools/build.ps1 -AllowUnsigned` with JDK 17 and Android SDK 37.1. Install the NDK, Python and Blood versions listed in the [build instructions](README.md#build).
4. Exercise changed audio/UI behavior on Android 8.0+.
5. Update privacy, store, screenshot, and third-party notices when applicable.

## What to put in the PR

Submit one reviewable change. Explain the problem, link the issue if there is one, and describe the observed result before and after the change. List commands or manual steps and their results, not just “tested.” Name anything you could not verify. Do not mix in unrelated refactors or generated files.

## Review and AI-assisted work

Contributions require review and written acceptance by the copyright holder. Passing checks alone does not guarantee acceptance. You are responsible for every line you submit, including AI-assisted changes: read the diff, run the relevant checks yourself and respond to review. Please do not send speculative bulk fixes or repeated variants of the same PR.

## Security and licensing

Report sensitive issues privately as described in [SECURITY.md](SECURITY.md).

Do not commit passwords, API keys, local SDK paths, recordings or user data. Use synthetic or public fixtures. Remove credentials, signing files and personal data from logs and screenshots. Only submit material you have the right to contribute under the repository’s applicable terms. The [MIT license](LICENSE) covers the project’s original work; third-party code and assets keep their own licenses and attribution.
