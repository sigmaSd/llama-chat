// Llama Chat desktop's releases on GitHub. They share sigmaSd/llama-chat's releases with the Android app, so
// they have tags of their own: desktop-v<version> (the Android app's are v<version>, the ones F-Droid reads:
// ^v[0-9.]+$), and they are never marked "latest": GitHub's latest release stays the Android app's, where the
// website's download button points. The updater (shell/electron/updates.ts) looks for the newest desktop one
// itself; the release workflow (.github/workflows/desktop-release.yml) makes them (docs/packaging.md).

export const REPO = "sigmaSd/llama-chat";
export const TAG_PREFIX = "desktop-v";

/** The tag of a version: desktop-v0.1.0. */
export const tagOf = (version: string) => `${TAG_PREFIX}${version}`;

/** A release's page, where its files are listed. */
export const releasePage = (tag: string) => `https://github.com/${REPO}/releases/tag/${tag}`;

/** The folder a release's files are downloaded from (electron-updater's generic provider reads it). */
export const downloadFolder = (tag: string) => `https://github.com/${REPO}/releases/download/${tag}/`;

/** Where the releases are listed by GitHub's API: drafts aren't there without a token, prereleases are. */
export const RELEASES_API = `https://api.github.com/repos/${REPO}/releases?per_page=100`;

/** A release as GitHub's API lists it (what is read of it). */
export interface Release {
  tag_name: string;
  draft?: boolean;
  prerelease?: boolean;
  assets?: { name: string }[];
}

/** x.y.z as numbers, or null for anything else (a prerelease's 0.2.0-beta.1). */
function parse(version: string): number[] | null {
  const m = /^(\d+)\.(\d+)\.(\d+)$/.exec(version);
  return m ? m.slice(1).map(Number) : null;
}

const compare = (a: number[], b: number[]) => a[0] - b[0] || a[1] - b[1] || a[2] - b[2];

/**
 * The newest published desktop release that carries `file` (this system's update file, latest-linux.yml…), or
 * null: the Android app's releases, drafts, prereleases and releases without the file are passed over.
 */
export function newestRelease(releases: Release[], file: string): string | null {
  let best: { tag: string; v: number[] } | null = null;
  for (const r of releases) {
    if (r.draft || r.prerelease || !r.tag_name.startsWith(TAG_PREFIX)) continue;
    const v = parse(r.tag_name.slice(TAG_PREFIX.length));
    if (!v || !r.assets?.some((a) => a.name === file)) continue;
    if (!best || compare(v, best.v) > 0) best = { tag: r.tag_name, v };
  }
  return best?.tag ?? null;
}

/**
 * Whether a released copy downloads and installs a new version itself: Windows, and the AppImage on Linux
 * (`appImage`, its path, set by its runtime). The others only say that one is out: a .rpm or .deb needs root,
 * and macOS installs an update only when it's signed by the developer who signed the installed app, and ours
 * has no developer's signature (shell/electron/builder.yml).
 */
export const installsItself = (platform: string, appImage?: string) =>
  platform === "win32" || (platform === "linux" && Boolean(appImage));
