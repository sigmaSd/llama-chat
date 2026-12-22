// A desktop release's notes, as GitHub shows them: docs/releases/v<version>.md, written by hand for the people
// who use the app, with its images (docs/releases/images/, linked relatively so they show in the repository
// too) linked at `ref` so they show on the release page, then which file to download.
//   node tools/release-notes.ts <tag> [ref]      tag: desktop-v<version>; ref: where the images are (default: the tag)
// Fails when the notes are missing, or still hold a placeholder for a screenshot not taken yet: a release is not
// made without them (.github/workflows/desktop-release.yml).

import { readFileSync } from "node:fs";
import { REPO, TAG_PREFIX } from "../src/releases.ts";

/** What marks a screenshot still to take in the notes: `<!-- screenshot: … -->`. */
export const PLACEHOLDER = /<!--\s*screenshot\b/i;

/** The notes file of a tag (desktop-v0.1.0 → docs/releases/v0.1.0.md), or null for another kind of tag. */
export function notesFile(tag: string): URL | null {
  if (!tag.startsWith(TAG_PREFIX)) return null;
  return new URL(`../docs/releases/v${tag.slice(TAG_PREFIX.length)}.md`, import.meta.url);
}

export function releaseNotes(markdown: string, ref: string): string {
  const raw = `https://raw.githubusercontent.com/${REPO}/${ref}/desktop/docs/releases/images/`;
  return `${markdown.trim().replace(/\]\(images\//g, `](${raw}`)}

---

**Download** the file for your system below: \`.AppImage\` for any Linux (it updates itself), \`.rpm\` for
Fedora, \`.deb\` for Debian and Ubuntu, \`-setup.exe\` for Windows, \`-arm64.dmg\` for a Mac with an
Apple chip, \`-x64.dmg\` for an Intel Mac. The packages aren't signed: Windows may warn before it runs the
installer, and on macOS open the app the first time with right-click → Open.

**Already on a Mac?** Llama Chat can't update itself there. Download the new \`.dmg\` and replace the old app
with it. Your chats and settings stay.
`;
}

if (import.meta.main) {
  const [tag, ref = tag] = process.argv.slice(2);
  const file = tag ? notesFile(tag) : null;
  if (!tag || !file) {
    console.error(`usage: node tools/release-notes.ts ${TAG_PREFIX}<version> [ref]`);
    process.exit(1);
  }
  let markdown: string;
  try {
    markdown = readFileSync(file, "utf8");
  } catch {
    console.error(
      `no release notes for ${tag}: write desktop/docs/releases/v${tag.slice(TAG_PREFIX.length)}.md first`,
    );
    process.exit(1);
  }
  if (PLACEHOLDER.test(markdown)) {
    console.error(`the notes for ${tag} still wait for a screenshot (<!-- screenshot … -->): take it first`);
    process.exit(1);
  }
  process.stdout.write(releaseNotes(markdown, ref));
}
