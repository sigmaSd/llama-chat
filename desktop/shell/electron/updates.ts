// Updates (electron-updater), checked at launch and once a day. The AppImage (and Windows) downloads a new
// version in the background, verifies it (sha512), then the window offers "Restart to update": never a restart
// in the middle of an answer; otherwise it's installed when Llama Chat is closed. A .rpm or .deb is the package
// manager's job (installing needs root), and macOS refuses an update to an app without a developer's signature:
// there the window only says a new version is out, with a button to its release page (src/releases.ts
// installsItself). (electron-updater tells a .rpm and a .deb apart by resources/package-type, which
// electron-builder writes into them.)
//
// Where updates come from: the GitHub releases of sigmaSd/llama-chat, which the Android app's share. Its
// "latest" release is the Android app's, so electron-updater's github provider (which reads only that one)
// would find no update file there: the newest desktop-v* release is looked up here (src/releases.ts), and its
// files read from there with the generic provider. builder.yml's `publish` still matters: it makes
// electron-builder write latest-linux.yml (latest.yml, latest-mac.yml) beside the packages, and app-update.yml
// into them, which says this copy is a released one. LLAMACHAT_UPDATE_URL, a folder on a web server, stands in
// for testing. Neither (a copy started from the checkout): no updates, nothing asked, nothing sent.

import { app, net } from "electron";
import electronUpdater from "electron-updater";
import { existsSync } from "node:fs";
import { join } from "node:path";
import {
  downloadFolder,
  installsItself,
  newestRelease,
  RELEASES_API,
  type Release,
  releasePage,
} from "../../src/releases.ts";

const { autoUpdater } = electronUpdater;
const DAY = 24 * 60 * 60 * 1000;

/** This system's update file, as electron-builder names it. */
const UPDATE_FILE =
  process.platform === "win32"
    ? "latest.yml"
    : process.platform === "darwin"
      ? "latest-mac.yml"
      : `latest-linux${process.arch === "x64" ? "" : `-${process.arch}`}.yml`;

/** The newest desktop release's tag, or null (none published yet, or GitHub not reachable). */
async function newestTag(): Promise<string | null> {
  const res = await net.fetch(RELEASES_API, { headers: { accept: "application/vnd.github+json" } });
  if (!res.ok) throw new Error(`GitHub's releases: ${res.status} ${res.statusText}`);
  return newestRelease((await res.json()) as Release[], UPDATE_FILE);
}

/**
 * Start watching for updates: `ready(version)` once one is downloaded and verified (it installs itself), or
 * for a .rpm, a .deb or a Mac `out(version, page)` when a newer one is published (the user downloads it from
 * `page`).
 */
export function watchUpdates(ready: (version: string) => void, out: (version: string, page: string) => void) {
  const testing = process.env.LLAMACHAT_UPDATE_URL;
  if (!app.isPackaged || (!testing && !existsSync(join(process.resourcesPath, "app-update.yml")))) return;
  const itself = installsItself(process.platform, process.env.APPIMAGE);
  autoUpdater.autoDownload = itself;
  autoUpdater.autoInstallOnAppQuit = itself;
  autoUpdater.logger = { info: console.log, warn: console.warn, error: console.error, debug: () => {} };
  let page = "";
  autoUpdater.on("update-downloaded", (info) => ready(info.version));
  if (!itself) autoUpdater.on("update-available", (info) => out(info.version, page));
  const check = async () => {
    try {
      const tag = testing ? null : await newestTag();
      if (!testing && !tag) return; // no desktop release yet
      page = tag ? releasePage(tag) : testing!;
      // GitHub serves its files from another host and can't answer several ranges at once (blockmap downloads)
      autoUpdater.setFeedURL({
        provider: "generic",
        url: tag ? downloadFolder(tag) : testing!,
        useMultipleRangeRequest: false,
      });
      await autoUpdater.checkForUpdates();
    } catch (e) {
      console.error(`Update check: ${(e as Error).message}`);
    }
  };
  void check();
  setInterval(() => void check(), DAY);
}

/** Restart into the downloaded version (the user chose to). */
export function installNow() {
  autoUpdater.quitAndInstall();
}
