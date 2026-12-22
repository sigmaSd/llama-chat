import { existsSync, readFileSync } from "node:fs";
import { expect, test } from "vite-plus/test";
import { installsItself, newestRelease, tagOf } from "../src/releases.ts";
import { notesFile, releaseNotes } from "../tools/release-notes.ts";

const pkg = JSON.parse(readFileSync(new URL("../package.json", import.meta.url), "utf8")) as {
  version: string;
};

test("this version has its release notes, written before it is tagged", () => {
  const file = notesFile(tagOf(pkg.version));
  expect(file && existsSync(file), `write docs/releases/v${pkg.version}.md`).toBe(true);
});

test("release notes: every image they link is in docs/releases/images", () => {
  const file = notesFile(tagOf(pkg.version));
  if (!file || !existsSync(file)) return; // the test above says so
  const markdown = readFileSync(file, "utf8").replace(/<!--[\s\S]*?-->/g, "");
  for (const [, image] of markdown.matchAll(/\]\((images\/[^)\s]+)\)/g))
    expect(existsSync(new URL(image!, file)), image).toBe(true);
});

test("release notes: images are linked where GitHub's release page can show them, then what to download", () => {
  const notes = releaseNotes("## New\n\n![A screen](images/x.jpg)\n", "desktop-v1.2.3");
  expect(notes).toContain(
    "](https://raw.githubusercontent.com/sigmaSd/llama-chat/desktop-v1.2.3/desktop/docs/releases/images/x.jpg)",
  );
  expect(notes).toContain("AppImage");
});

test("release notes: a desktop tag's file, and none for the Android app's tags", () => {
  expect(notesFile("desktop-v0.2.0")?.pathname).toMatch(/\/docs\/releases\/v0\.2\.0\.md$/);
  expect(notesFile("v0.4.3")).toBe(null);
});

test("updates: the newest published desktop release with this system's file, past the Android app's", () => {
  const file = "latest-linux.yml";
  const has = [{ name: file }];
  expect(
    newestRelease(
      [
        { tag_name: "v0.5.0", assets: [{ name: "llama-chat-0.5.0.apk" }] },
        { tag_name: "desktop-v0.3.0", draft: true, assets: has },
        { tag_name: "desktop-v0.2.1-beta.1", prerelease: true, assets: has },
        { tag_name: "desktop-v0.10.0", assets: [{ name: "latest.yml" }] }, // Windows only: its Linux build failed
        { tag_name: "desktop-v0.2.0", assets: has },
        { tag_name: "desktop-v0.10.0-x", assets: has },
        { tag_name: "desktop-v0.9.1", assets: has },
        { tag_name: "desktop-v0.1.0", assets: has },
      ],
      file,
    ),
  ).toBe("desktop-v0.9.1");
  expect(newestRelease([{ tag_name: "v0.4.3", assets: has }], file)).toBe(null);
});

test("updates: Windows and the AppImage install them; a .rpm, a .deb and a Mac only say one is out", () => {
  expect(installsItself("win32")).toBe(true);
  expect(installsItself("linux", "/home/alex/llama-chat.AppImage")).toBe(true);
  expect(installsItself("linux")).toBe(false);
  expect(installsItself("darwin")).toBe(false);
});

test("packages: no space in a Mac file's name, which GitHub would change under latest-mac.yml", () => {
  const builder = readFileSync(new URL("../shell/electron/builder.yml", import.meta.url), "utf8");
  const mac = /^mac:\r?\n((?: .*\r?\n)+)/m.exec(builder)?.[1] ?? "";
  expect(/^ {2}artifactName: (.+)$/m.exec(mac)?.[1]).toMatch(
    /^llama-chat-\$\{version\}-\$\{arch\}\.\$\{ext\}$/,
  );
});
