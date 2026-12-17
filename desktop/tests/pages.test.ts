import { scratch } from "./_env.ts";
import { artifactsTool } from "../src/tools.ts";
import { mkdirSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { expect, test } from "vite-plus/test";
import { Artifacts } from "../src/artifacts.ts";
import { Files } from "../src/files.ts";
import { resolve, withShim } from "../src/pages.ts";

test("artifacts: a page's folder is kept as versions, the same folder making the next one", () => {
  const dir = scratch("artifacts");
  const files = new Files(join(dir, "files"));
  const art = new Artifacts(join(dir, "artifacts"), files, () => {});
  files.write("tasbih/index.html", "<p>1</p>");
  files.write("tasbih/app.js", "count()");
  const first = art.save("tasbih/index.html", "Tasbih", "📿", "#10b981");
  expect(first.isNew).toBe(true);
  expect(first.artifact).toMatchObject({
    name: "Tasbih",
    icon: "📿",
    source: "tasbih",
    entry: "index.html",
    version: 1,
  });
  expect(first.artifact.color).toBe(0xff10b981 | 0);
  files.write("tasbih/index.html", "<p>2</p>");
  const second = art.save("tasbih/index.html", "", "");
  expect(second).toMatchObject({
    isNew: false,
    artifact: { id: first.artifact.id, name: "Tasbih", version: 2 },
  });
  expect(resolve(art.dir(first.artifact.id, 1), "/app.js")).toMatch(/app\.js$/);
  art.use(first.artifact.id, 1);
  // read again, as Android keeps it
  const again = new Artifacts(join(dir, "artifacts"), files, () => {});
  expect(again.list.map((a) => [a.name, a.version, a.latest])).toEqual([["Tasbih", 1, 2]]);
  expect(() => art.save("notes/x.md", "X", "")).toThrow(/HTML page/);
});

test("pages: a path stays inside its folder; a folder serves its index; the shim goes after the doctype", () => {
  const root = scratch("serve");
  mkdirSync(join(root, "game"), { recursive: true });
  writeFileSync(join(root, "game", "index.html"), "x");
  expect(resolve(root, "/game/")).toBe(join(root, "game", "index.html"));
  expect(resolve(root, "/game/index.html?v=2")).toBe(join(root, "game", "index.html"));
  expect(resolve(root, "/../secret")).toBeNull();
  expect(resolve(root, "/%2e%2e/secret")).toBeNull();
  expect(resolve(root, "/game/missing.js")).toBeNull();
  const page = withShim("<!doctype html><html><head><title>t</title></head></html>");
  expect(page.startsWith("<!doctype html><script>")).toBe(true);
  expect(page).toContain("window.llamachat=");
});

test("artifacts tool: lists them, and puts the one named back in its folder to be saved as its next version", () => {
  const dir = scratch("artifacts-tool");
  const files = new Files(join(dir, "files"));
  const art = new Artifacts(join(dir, "artifacts"), files, () => {});
  expect(artifactsTool(art, "list", "")).toMatch(/no artifacts yet/);
  files.write("prayer/index.html", "<p>1</p>");
  files.write("prayer/data.json", "{}");
  const { artifact } = art.save("prayer/index.html", "Prayer times", "🕌");
  expect(artifactsTool(art, "list", "")).toContain("“Prayer times” 🕌");
  // the folder gone since (or changed): change brings the saved version back, its page named
  files.delete("prayer");
  expect(artifactsTool(art, "change", "prayer")).toContain("page prayer/index.html");
  expect(files.text("prayer/index.html")).toBe("<p>1</p>");
  expect(() => artifactsTool(art, "change", "tasbih")).toThrow(/“Prayer times”/);
  files.write("prayer/index.html", "<p>2</p>");
  expect(art.save("prayer/index.html", "Prayer times", "🕌").artifact).toMatchObject({
    id: artifact.id,
    version: 2,
  });
});
