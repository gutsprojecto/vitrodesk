# Contributing

VitroDesk is an independent fork of [Termix Mobile](https://github.com/Termix-SSH/Mobile). Please report VitroDesk issues [here](https://github.com/gutsprojecto/vitrodesk/issues), not in the Termix repos.

## Project layout

- `app/` is the app: Kotlin with Jetpack Compose. `screens/` holds the pages, `ui/` the parts they are made of, `data/` the encrypted database and settings, `ssh/`, `files/` and `tools/` what talks to servers.
- `modules/termix-ssh` is the SSH engine in Rust, with its test servers.
- `modules/termix-terminal` is the terminal view on top of the Ghostty engine, `modules/termix-pipe` carries the bytes between the two, `modules/termix-display` shows VNC.

## Icons

The app icons are vector drawables written by `scripts/icons.py`. The same drawing for web pages and stores is in `assets/brand`.

## Checks

`./gradlew testDebugUnitTest` runs the tests of the app and its modules. GitHub runs them for every pull request, with the tests of the engine and a look for known vulnerabilities. How to test the SSH engine is in `modules/termix-ssh/README.md`. Every new feature and every bug fix adds or updates a test where one can catch it.

By contributing you agree that your work is licensed under Apache 2.0 and that you have the right to give it.
