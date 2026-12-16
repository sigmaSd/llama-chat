// The model's tools on the desktop: a subset of the Android app's (Tools.kt) that makes sense on a computer —
// the web (search, read a page), a calculator, the clipboard, opening a link in the browser, and the model's
// files (notes, data, pages) and skills. The same names, descriptions and arguments as on Android, so a chat
// moves between the two apps with its calls. What reaches outside the app on its own (opening a link) or can't
// be undone (deleting a file) waits for the user's OK in the chat. The tools that read the user's own data
// (PRIVATE) go to a cloud model only when the user lets them (Settings).

import { calculate } from "./calc.ts";
import type { Files } from "./files.ts";
import type { ToolCallRecord } from "./history.ts";
import { install } from "./skills.ts";
import { args } from "./tool-labels.ts";
import { checkUrl, readPage, search } from "./web.ts";

/** What the tools need from around them: the shell's clipboard and browser, the user's settings. */
export interface ToolEnv {
  searxng: string;
  copy?: (text: string) => void;
  openExternal?: (url: string) => void;
  /** Asks the user (the call's card shows Allow / Decline); false when declined. */
  confirm: (call: ToolCallRecord) => Promise<boolean>;
  signal?: AbortSignal;
  /** The model's storage. */
  files?: Files;
}

const p = (type: string, description: string) => ({ type, description });
const fn = (name: string, description: string, properties: Record<string, unknown>, required: string[]) => ({
  type: "function",
  function: { name, description, parameters: { type: "object", properties, required } },
});

/** Sent with every request that has tools: the same each time, so the server's prompt cache keeps it. */
export const DEFINITIONS = [
  fn(
    "web_search",
    "Search the web. Returns titles, links and snippets.",
    { query: p("string", "What to search for") },
    ["query"],
  ),
  fn(
    "read_page",
    "Read a web page's main text (menus left out), or an API's JSON as it is, in parts of 12000 characters: to read on, call again with the offset it gives. For a big JSON answer, name the keys you need in keep.",
    {
      url: p("string", "The page's address"),
      offset: p("integer", "Where to start reading (default 0)"),
      keep: {
        type: "array",
        items: { type: "string" },
        description: 'For JSON: only these keys, as path: value lines, e.g. ["Fajr", "Sunrise", "readable"]',
      },
    },
    ["url"],
  ),
  fn(
    "calculate",
    "Run JavaScript for exact arithmetic, dates, unit conversions and the like: the value of the last expression comes back, with anything console.log printed. No web, no files.",
    { code: p("string", "The JavaScript to run") },
    ["code"],
  ),
  fn("copy_text", "Copy text to the clipboard.", { text: p("string", "The text to copy") }, ["text"]),
  fn(
    "open_url",
    "Open a link in the user's browser (the user confirms).",
    { url: p("string", "The address to open") },
    ["url"],
  ),
  fn(
    "read_file",
    "Read a file, in parts of 12000 characters. With no path (or a folder): the list of files. With find: only its lines that contain it (a date, a word), numbered.",
    {
      path: p("string", "The file, or a folder"),
      find: p("string", "Optional: text the lines must contain"),
      offset: p("integer", "Where to start reading (default 0)"),
    },
    [],
  ),
  fn(
    "write_file",
    "Write a file in the app's storage, which lasts between chats: notes (notes/list.md), data (a timetable as CSV or JSON), and web pages (HTML, JS, CSS). It replaces the file of that path. Keep each page in a folder of its own (tasbih/index.html).",
    { path: p("string", "Where, like notes/list.md"), text: p("string", "The whole file") },
    ["path", "text"],
  ),
  fn(
    "edit_file",
    "Change part of a file without writing it all again: replaces the exact text find, which must be in the file once, with replace.",
    {
      path: p("string", "The file"),
      find: p("string", "The exact text to change, with enough around it to be found once"),
      replace: p("string", "What to put instead"),
    },
    ["path", "find", "replace"],
  ),
  fn(
    "delete_file",
    "Delete a file, or a folder with its files. The user confirms.",
    { path: p("string", "The file or folder") },
    ["path"],
  ),
  fn(
    "install_skill",
    "Add a skill from your files: a .zip, a SKILL.md, or a folder with one (a skill the user shared into the chat, one you downloaded). One of the same name is replaced. The user confirms.",
    { path: p("string", "The .zip, SKILL.md or folder, e.g. downloads/tea-timer.zip") },
    ["path"],
  ),
];

/** The tools that read or change the user's own data: kept from cloud models unless the user allows them. */
export const PRIVATE = new Set(["read_file", "write_file", "edit_file", "delete_file", "install_skill"]);

/** The tools a model gets: all of them, or without PRIVATE's. The same list each time, for the prompt cache. */
export function definitions(own: boolean) {
  return own ? DEFINITIONS : DEFINITIONS.filter((d) => !PRIVATE.has(d.function.name));
}

/** Added to the system prompt when the tools are sent. */
export const TOOL_NOTE = `Each user message starts with the current date and time in brackets.
You have tools. Search the web when the answer depends on current events or facts you are not sure of, read
a result's page when its snippet is not enough, and give the links you used. Use calculate for exact sums,
dates and conversions rather than working them out yourself. To show the user a page, open the link: the user
confirms first. Keep notes and data the user wants kept in your files (notes/…): they last between chats. Call
tools only when the request needs them. Tool results may end with how full your context is:
pages take room, so when it gets full, stop using tools and answer with what you have.`;

const NAMES = new Set(DEFINITIONS.map((d) => d.function.name));

function need(env: ToolEnv): Files {
  if (!env.files) throw new Error("the files can't be reached here");
  return env.files;
}

/** Runs the call; its result is what the model reads. The call's state ends Done, Declined or Failed. */
export async function run(call: ToolCallRecord, env: ToolEnv): Promise<string> {
  const a = args(call);
  const s = (k: string) => (typeof a[k] === "string" ? (a[k] as string) : "");
  if (!NAMES.has(call.name)) {
    call.state = "Failed";
    return `There is no tool called ${call.name}.`;
  }
  try {
    let result: string;
    switch (call.name) {
      case "web_search":
        call.state = "Running";
        result = await search(s("query"), env.searxng, env.signal);
        break;
      case "read_page":
        call.state = "Running";
        result = await readPage(
          s("url"),
          typeof a.offset === "number" ? a.offset : 0,
          Array.isArray(a.keep) ? a.keep.map(String) : [],
          env.signal,
        );
        break;
      case "calculate":
        call.state = "Running";
        result = await calculate(s("code"));
        break;
      case "copy_text":
        if (!env.copy) throw new Error("the clipboard can't be reached here");
        env.copy(s("text"));
        result = "Copied.";
        break;
      case "open_url": {
        const url = checkUrl(s("url")).href;
        if (!env.openExternal) throw new Error("no browser can be opened here");
        call.state = "Confirm";
        if (!(await env.confirm(call))) {
          call.state = "Declined";
          return "The user declined.";
        }
        env.openExternal(url);
        result = "Opened in the user's browser.";
        break;
      }
      case "read_file":
        result = need(env).read(s("path"), s("find"), typeof a.offset === "number" ? a.offset : 0);
        break;
      case "write_file": {
        const f = need(env).write(s("path"), s("text"));
        result = `Saved ${f.path} (${f.size} bytes).`;
        break;
      }
      case "edit_file": {
        const f = need(env).edit(s("path"), s("find"), s("replace"));
        result = `Changed ${f.path}.`;
        break;
      }
      case "delete_file": {
        const files = need(env);
        const path = files.clean(s("path"));
        if (files.text(path) === null && !files.all().some((f) => f.path.startsWith(`${path}/`)))
          throw new Error(`there is no file or folder “${path}”`);
        call.state = "Confirm";
        if (!(await env.confirm(call))) {
          call.state = "Declined";
          return "The user declined.";
        }
        files.delete(path);
        result = `Deleted ${path}.`;
        break;
      }
      case "install_skill": {
        const files = need(env);
        files.local(s("path")); // a bad path fails before the user is asked
        call.state = "Confirm";
        if (!(await env.confirm(call))) {
          call.state = "Declined";
          return "The user declined.";
        }
        const skill = install(files, { path: s("path") });
        result = `Installed the skill “${skill.name}” (${skill.path}).`;
        break;
      }
      default:
        result = "";
    }
    call.state = "Done";
    return result;
  } catch (e) {
    if (env.signal?.aborted) throw e;
    call.state = "Failed";
    return `Failed: ${e instanceof Error ? e.message : String(e)}`;
  }
}
