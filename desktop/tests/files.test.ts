import { scratch } from "./_env.ts";
import { deflateRawSync } from "node:zlib";
import { expect, test } from "vite-plus/test";
import { Files } from "../src/files.ts";
import { install, list, message, prompt, setManual, unzip } from "../src/skills.ts";

test("files: written, read in parts, found by line, edited once, listed and deleted with their empty folders", () => {
  const f = new Files(scratch("files"));
  f.write("notes/list.md", "milk\neggs\nbread");
  f.write("/files/fajr/index.html", "<p>hi</p>");
  expect(f.read("", "", 0)).toBe("- fajr/index.html (9 bytes)\n- notes/list.md (15 bytes)");
  expect(f.read("notes", "", 0)).toBe("- notes/list.md (15 bytes)");
  expect(f.read("notes/list.md", "EGG", 0)).toBe("2: eggs");
  f.edit("notes/list.md", "eggs", "dates");
  expect(f.text("notes/list.md")).toBe("milk\ndates\nbread");
  expect(() => f.edit("notes/list.md", "nope", "x")).toThrow(/doesn't contain/);
  f.write("big.txt", "x".repeat(13_000));
  expect(f.read("big.txt", "", 0)).toMatch(
    /\[Characters 0-12000 of 13000\. To read on: read_file with offset 12000/,
  );
  expect(() => f.read("missing.md", "", 0)).toThrow(/there is no file “missing.md”\. The files are: /);
  expect(() => f.clean("../etc/passwd")).toThrow(/“\.\.”/);
  expect(f.delete("fajr/index.html")).toBe(true);
  expect(
    f
      .all()
      .map((x) => x.path)
      .sort(),
  ).toEqual(["big.txt", "notes/list.md"]);
});

const SKILL = "---\nname: Tea timer\ndescription: Times tea by its kind\n---\nGreen: 2 minutes.";

/** A zip of these files, deflated, as a phone's Export makes it. */
function zip(files: Record<string, string>): Buffer {
  const locals: Buffer[] = [];
  const central: Buffer[] = [];
  let offset = 0;
  for (const [name, text] of Object.entries(files)) {
    const data = deflateRawSync(Buffer.from(text));
    const n = Buffer.from(name);
    const local = Buffer.alloc(30);
    local.writeUInt32LE(0x04034b50, 0);
    local.writeUInt16LE(8, 8);
    local.writeUInt32LE(data.length, 18);
    local.writeUInt32LE(text.length, 22);
    local.writeUInt16LE(n.length, 26);
    const c = Buffer.alloc(46);
    c.writeUInt32LE(0x02014b50, 0);
    c.writeUInt16LE(8, 10);
    c.writeUInt32LE(data.length, 20);
    c.writeUInt32LE(text.length, 24);
    c.writeUInt16LE(n.length, 28);
    c.writeUInt32LE(offset, 42);
    locals.push(local, n, data);
    central.push(c, n);
    offset += 30 + n.length + data.length;
  }
  const dir = Buffer.concat(central);
  const end = Buffer.alloc(22);
  end.writeUInt32LE(0x06054b50, 0);
  end.writeUInt16LE(Object.keys(files).length, 8);
  end.writeUInt16LE(Object.keys(files).length, 10);
  end.writeUInt32LE(dir.length, 12);
  end.writeUInt32LE(offset, 16);
  return Buffer.concat([...locals, dir, end]);
}

test("skills: a phone's .zip installs under its name, is listed for the model, and runs as /name", () => {
  const f = new Files(scratch("skills"));
  const bytes = zip({ "tea-timer/SKILL.md": SKILL, "tea-timer/kinds.csv": "green,2", "__MACOSX/x": "" });
  expect([...unzip(bytes).keys()]).toEqual(["tea-timer/SKILL.md", "tea-timer/kinds.csv"]);
  const s = install(f, { bytes });
  expect(s).toMatchObject({ name: "tea-timer", description: "Times tea by its kind", manual: false });
  expect(f.text("skills/tea-timer/kinds.csv")).toBe("green,2");
  expect(prompt(f)).toBe(
    "The user's skills:\n- tea-timer: Times tea by its kind (skills/tea-timer/SKILL.md)",
  );
  expect(message(f, "/tea-timer oolong")).toBe(
    `[The user runs their skill “tea-timer” (skills/tea-timer/SKILL.md). Follow it now.]\n${SKILL}\n\n[What they added:] oolong`,
  );
  expect(message(f, "/nothing")).toBeNull();
  // only when the user runs it: the model isn't told of it
  setManual(f, list(f)[0], true);
  expect(list(f)[0].manual).toBe(true);
  expect(prompt(f)).toBeNull();
  // a SKILL.md alone, or a folder of the model's
  f.write("drafts/notes/SKILL.md", "---\ndescription: Keeps notes tidy\n---\nSort them.");
  expect(install(f, { path: "drafts/notes" }).name).toBe("notes");
  expect(() => install(f, { bytes: Buffer.from("no front matter") })).toThrow(/no description/);
});
