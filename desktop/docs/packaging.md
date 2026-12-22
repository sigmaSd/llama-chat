# Packaging and releasing Llama Chat desktop

## Tags and releases

The desktop app shares the GitHub releases of sigmaSd/llama-chat with the Android app, with tags of its own:

- Android: `v<versionName>` (`app/build.gradle.kts`), released by hand (RELEASING.md). F-Droid reads these
  tags (`^v[0-9.]+$`), and the website's download button points at GitHub's "latest" release: both must stay
  the Android app's.
- Desktop: `desktop-v<version>` (`desktop/package.json`), its own version line (0.1.0 first), released by
  `.github/workflows/desktop-release.yml`, titled "Llama Chat desktop <version>", **never marked latest**.

## Building

```bash
vp build && vp pack
npx electron-builder --config shell/electron/builder.yml --linux AppImage rpm deb --x64 --publish never
```

Everything lands in `dist/packages/`: the AppImage, .rpm, .deb and `latest-linux.yml` (what installed copies
read to find a new version: the files' names, sizes and sha512). `vp run appimage` builds the AppImage alone,
`vp run dist` all three (it checks for rpm-build and libxcrypt-compat first), `vp run install-app` installs the
AppImage for the current user. Build the AppImage before the rpm/deb when run separately: only the rpm/deb carry
`resources/package-type`, which tells electron-updater not to install updates itself.

## Releasing

1. Raise `version` in `package.json` and write `docs/releases/v<version>.md` for the people who use the app,
   with a screenshot of the real app on sample data when something can be seen (`docs/releases/images/`,
   linked as `images/…`). `vp test` fails while the notes are missing; the release workflow also refuses notes
   that still hold a `<!-- screenshot … -->` placeholder. `vp outdated` and `vp pm audit` clean. Commit, push,
   wait for "Desktop check" to pass on Linux, Windows and macOS.
2. Tag `desktop-v<version>` and push the tag. The workflow checks the tag matches `version`, creates a draft
   with the notes, builds every system, uploads the packages **with the update files** (`latest-linux.yml`,
   `latest.yml`, `latest-mac.yml`, `*.blockmap`), then publishes it, not as latest.
3. A flaky job: `gh run rerun <id> --failed`; the release stays a draft until every build passed.

Caveats: upload a `latest*.yml` only together with the packages it describes (it carries their hashes). A tag
push rebuilds and `--clobber`s anything uploaded by hand under the same names.

## Updates, as the user sees them

`shell/electron/updates.ts`, at launch and once a day, only in a released package (it carries
`app-update.yml`, from builder.yml's `publish`). GitHub's "latest" is the Android app's, so it asks GitHub's API
for the newest published `desktop-v*` release holding this system's update file (`src/releases.ts`) and reads
that release's files.

- AppImage, Windows: downloaded and checked in the background, then a notice under the top bar offers
  "Restart to update"; otherwise it's installed when the app is closed.
- .rpm / .deb: "Llama Chat x.y.z is out" with a Download button to that release's page (installing needs root).
- macOS: the same notice. macOS installs an update only when it's signed by the developer who signed the installed
  app, and ours is ad-hoc signed. 0.1.0 to 0.2.0 tried anyway, and say nothing: those are updated by hand once.
- A copy started from the checkout never asks. `LLAMACHAT_UPDATE_URL=<folder>` points a package at a folder
  on a web server instead, for testing.

## acp-chat

The agents come from `@sigmasd/acp-chat`'s gateway, at an exact version (no `^`): a new acp-chat is taken on
purpose, with `vp add @sigmasd/acp-chat@<version>`, the tests, and the agents tried once.

## The `llama-chat` command

`llama-chat ask` and its other verbs (src/cli.ts) are plain Node, packed as dist/app/cli.mjs, and talk to the running
app over a socket in its data folder. Three ways in, one code:

- `vp run install-dev`: the launcher runs app/cli.ts from the checkout, without rebuilding.
- `vp run install-app`: `~/.local/bin/llama-chat` is a small script that runs the copy the app keeps in
  `<data>/command/` (src/command-copy.ts, rewritten at each start) on the user's Node 24, or else the AppImage.
- The package's own binary (.rpm, .deb, Windows, macOS, or no Node 24): it hands the verbs to its own Node before
  Electron opens anything, so it needs no display.

## What has been tried

Only the Linux AppImage has been started (Fedora). The Windows and macOS packages, and the .rpm and .deb built
by CI, are untested until someone runs them. None is signed: Windows SmartScreen warns, and macOS needs
right-click → Open the first time (ad-hoc signed, as Apple Silicon requires a signature).
