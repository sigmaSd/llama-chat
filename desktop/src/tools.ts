// The model's tools on the desktop: a subset of the Android app's (Tools.kt) that makes sense on a computer —
// the web (search, read a page, a browser the model drives), a calculator, the clipboard, opening a link in the browser, and the model's
// files (notes, data, pages) and skills. The same names, descriptions and arguments as on Android, so a chat
// moves between the two apps with its calls. What reaches outside the app on its own (opening a link) or can't
// be undone (deleting a file) waits for the user's OK in the chat. The tools that read the user's own data
// (PRIVATE) go to a cloud model only when the user lets them (Settings).

import { calculate } from "./calc.ts";
import type { Artifacts } from "./artifacts.ts";
import type { Files } from "./files.ts";
import type { ToolCallRecord } from "./history.ts";
import { DAY_NAMES, fromArguments, localTime, type Schedules, shortTime, whenText } from "./schedules.ts";
import { install } from "./skills.ts";
import { args } from "./tool-labels.ts";
import {
  type ChatBrowser,
  CHECK_NOTE,
  CHECK_NOTE_UNATTENDED,
  type BrowserPage,
  part,
  remember,
  remembered,
} from "./browser.ts";
import { checkUrl, NeedsBrowser, readPage, search } from "./web.ts";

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
  /** Scheduled tasks and reminders. */
  schedules?: Schedules;
  artifacts?: Artifacts;
  /** The shell's windows for the model's pages: open one for the user, or read one back out of sight. */
  pages?: { open: (target: { path: string }) => void; check: (path: string) => Promise<string> };
  /** No one is there (a scheduled task): a page isn't brought up on screen. */
  unattended?: boolean;
  /** The model's browser (src/browser.ts), with this chat's tabs. */
  browser?: ChatBrowser;
  /** The only tools this request may run, when it doesn't have them all (src/ask.ts), whatever it was offered. */
  allow?: ReadonlySet<string>;
  /** An image for the model to see after the results (a screenshot of the browser's page). */
  image?: (dataUrl: string) => void;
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
    "Read a web page's main text (menus left out), or an API's JSON as it is, in parts of 12000 characters: to read on, call again with the offset it gives. For a big JSON answer, name the keys you need in keep. Pages that need a browser open in the browser by themselves.",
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
    "browse",
    "Open a page in the app's browser, which runs its scripts: for shops and sites that build pages with JavaScript, block plain reading, or need clicking through (search boxes, filters, next pages). Its links, buttons and fields come numbered, as [12]: to follow a link, click its number rather than typing an address you guess.",
    {
      url: p("string", "The page's address"),
      new_tab: p(
        "boolean",
        "Open it in a new tab, keeping the page you're on (to compare pages); default false",
      ),
    },
    ["url"],
  ),
  fn(
    "browser_click",
    "Click a numbered link or button on the browser's page, and read the page that follows. A link's number from a page read before opens it too.",
    { number: p("integer", "The [number] from the page") },
    ["number"],
  ),
  fn(
    "browser_type",
    "Type into a numbered field on the browser's page (a search box), press Enter, and read the page that follows.",
    {
      number: p("integer", "The field's [number]"),
      text: p("string", "What to type"),
      submit: p("boolean", "Press Enter after (default true)"),
    },
    ["number", "text"],
  ),
  fn("browser_screenshot", "See the browser's page as an image (for pictures, charts, layouts).", {}, []),
  fn(
    "browser_tabs",
    "This chat's browser tabs: list them, switch to one (and read it), or close one you're done with. A link may open a tab by itself.",
    {
      action: { type: "string", enum: ["list", "switch", "close"], description: "list, switch or close" },
      tab: p("integer", "For switch and close: the tab's number, from list"),
    },
    ["action"],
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
    "Write a file in the app's storage, which lasts between chats: notes (notes/list.md), data (a timetable as CSV or JSON), and web pages (HTML, JS, CSS) to show with open_page. It replaces the file of that path. Keep each page in a folder of its own (tasbih/index.html): its relative links load its other files. " +
      "Its scripts can use llamachat.read(path), llamachat.write(path, text), llamachat.list() and llamachat.remove(path) to keep data in the files, await llamachat.ask(prompt, {system}) to have you answer something for it (your reply's text), " +
      "and await llamachat.tool(name, {arguments}) for your tools that need no confirmation (web_search, remind…; it fails when not done); it can also fetch the web.",
    {
      path: p("string", "Like notes/shopping.md or fajr/index.html"),
      content: p("string", "The whole file"),
    },
    ["path", "content"],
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
  fn(
    "schedule_task",
    'Schedule a request to run by itself at a time of day, every day or on some days ("every morning: the weather"), while Llama Chat is open on this computer (a time missed while it was closed runs when it opens, that day). Its answer arrives as a notification. It can use the tools that need no confirmation, set reminders, and read and write files. If a task like it exists (list_scheduled_tasks), change that one.',
    {
      prompt: p("string", "The request, written to stand on its own"),
      time: p("string", "HH:MM, 24-hour"),
      days: {
        type: "array",
        description: "Optional: only on these days",
        items: { type: "string", enum: DAY_NAMES },
      },
      day_of_month: p("integer", "Optional: run once a month, on this day (1 to 28), instead of every day"),
      id: p(
        "string",
        "Only to change a task that exists: its id, from list_scheduled_tasks. Leave it out for a new task",
      ),
    },
    ["prompt", "time"],
  ),
  fn(
    "list_scheduled_tasks",
    "The scheduled tasks (their ids, times and requests) and the reminders set.",
    {},
    [],
  ),
  fn(
    "delete_scheduled_task",
    "Delete a scheduled task (the user confirms).",
    { id: p("string", "Its id, from list_scheduled_tasks") },
    ["id"],
  ),
  fn(
    "remind",
    "Show the user reminder notifications at times (no calendar event), while Llama Chat is open on this computer; with alarm, they stay on screen until dismissed. Several at once (a month of prayer times): list them all in reminders, in one call. Reminders already set stay: to change them, delete_reminders first.",
    {
      text: p("string", "What to remind"),
      at: p("string", "Local time, YYYY-MM-DDTHH:MM"),
      alarm: p(
        "boolean",
        "Stay on screen until dismissed: only to wake up or for a prayer time; default false",
      ),
      label: p(
        "string",
        "For several reminders: a short name for the batch, e.g. “Fajr, January”; the user sees them as one group",
      ),
      reminders: {
        type: "array",
        description: "Instead of text and at: many reminders, up to 100",
        items: {
          type: "object",
          properties: {
            text: p("string", "What to remind"),
            at: p("string", "Local time, YYYY-MM-DDTHH:MM"),
            alarm: p("boolean", "Stay until dismissed (default: the call's alarm)"),
          },
          required: ["text", "at"],
        },
      },
    },
    [],
  ),
  fn(
    "delete_reminders",
    "Delete reminders set before: a batch by its name, or one reminder by its text, as list_scheduled_tasks gives them (the user confirms).",
    {
      name: p("string", "The batch's name or the reminder's text"),
      from: p("string", "YYYY-MM-DD: only those from this day on (default all)"),
    },
    ["name"],
  ),
  fn(
    "open_page",
    "Open a page you wrote (an HTML file of your files) in a window of its own and read its text back (scripts run), with any script errors and files that didn't load. It opens out of the user's sight, for you to check, unless you set show: set it when they asked for something to look at (a drawing, a game, a chart). For a web site, use read_page (to show it to the user, open_url).",
    {
      page: p("string", "Your file's path (fajr/index.html)"),
      show: p(
        "boolean",
        "Bring it up on the user's screen, when they asked for something to see; default false",
      ),
    },
    ["page"],
  ),
  fn(
    "save_artifact",
    "Keep a page you made as an artifact: a small app the user opens again from the Library (Pages), in a window of its own. It saves the page's folder as it is now (all its files: keep each app in a folder of its own, like tasbih/index.html); saving from the same folder again makes a new version. Its scripts keep data with llamachat.write/read (in the files, so you can read it too) or localStorage (its own for each artifact), and can use your tools (llamachat.tool). Check the page with open_page first.",
    {
      page: p("string", "The page that opens first, like tasbih/index.html"),
      name: p("string", "Its short name (Tasbih)"),
      icon: p("string", "One emoji for its icon"),
      color: p("string", "Optional: the icon's background color, as #rrggbb"),
    },
    ["page", "name", "icon"],
  ),
  fn(
    "artifacts",
    "The artifacts the user kept (their small apps). list: each one's name, icon, version and page. change: puts the files of the one named back in its folder, as the user has it now, so you can change them (read_file, edit_file), check the page with open_page, and save it again with save_artifact from the same page: a new version of it, never a second artifact. Use it when the user asks to change, fix or improve one of their apps.",
    {
      action: { type: "string", enum: ["list", "change"], description: "list, or change" },
      name: p("string", "For change: the artifact's name (or id), as list gives it"),
    },
    ["action"],
  ),
];

/** The tools that read or change the user's own data: kept from cloud models unless the user allows them. */
export const PRIVATE = new Set([
  "read_file",
  "write_file",
  "edit_file",
  "delete_file",
  "install_skill",
  "open_page",
  "save_artifact",
  "artifacts",
  "list_scheduled_tasks",
  "delete_scheduled_task",
  "delete_reminders",
]);

/** The reminders a remind call sets: its list, or its one text and time. */
export function remindersOf(a: Record<string, unknown>): { text: string; at: string; alarm: boolean }[] {
  const alarm = a.alarm === true;
  const list = Array.isArray(a.reminders)
    ? (a.reminders as Record<string, unknown>[]).map((r) => ({
        text: String(r?.text ?? ""),
        at: String(r?.at ?? ""),
        alarm: typeof r?.alarm === "boolean" ? r.alarm : alarm,
      }))
    : [{ text: String(a.text ?? ""), at: String(a.at ?? ""), alarm }];
  return list.filter((r) => r.text.trim()).slice(0, 100);
}

/** The tools a model gets: all of them, or without PRIVATE's. The same list each time, for the prompt cache. */
export function definitions(own: boolean) {
  return own ? DEFINITIONS : DEFINITIONS.filter((d) => !PRIVATE.has(d.function.name));
}

/** Added to the system prompt when the tools are sent. */
export const TOOL_NOTE = `Each user message starts with the current date and time in brackets.
You have tools. Search the web when the answer depends on current events or facts you are not sure of, read
a result's page when its snippet is not enough, and give the links you used. Use calculate for exact sums,
dates and conversions rather than working them out yourself. To show the user a page, open the link: the user
confirms first. For something at a time, set a reminder; for a request to run by itself every day, schedule a
task. Keep notes and data the user wants kept in your files (notes/…): they last between chats. Call
tools only when the request needs them. Tool results may end with how full your context is:
pages take room, so when it gets full, stop using tools and answer with what you have.`;

const NAMES = new Set(DEFINITIONS.map((d) => d.function.name));

function needSchedules(env: ToolEnv): Schedules {
  if (!env.schedules) throw new Error("scheduled tasks can't be set here");
  return env.schedules;
}

function needBrowser(env: ToolEnv): ChatBrowser {
  if (!env.browser) throw new Error("there's no browser here");
  return env.browser;
}

/**
 * A page the browser read: remembered for reading on, and marked on the call (its card's View page). Null while
 * a site's check is still up: the window comes up for the user to pass it, unless no one is there.
 */
function browsed(call: ToolCallRecord, env: ToolEnv, page: BrowserPage): BrowserPage | null {
  call.browser = true;
  call.page = page.url;
  // whoever opens the chat sees what the model does, in the panel beside it (another chat's stays as it is)
  env.browser?.follow?.();
  if (page.check) {
    if (!env.unattended) env.browser?.show();
    return null;
  }
  if (env.browser) remember(env.browser, page);
  return page;
}

/** The chat's tabs, as the model reads them. */
function tabList(b: ChatBrowser): string {
  const tabs = b.tabs();
  if (!tabs.length) return "No tab is open: browse opens a page.";
  return tabs
    .map((t) => `${t.id}${t.active ? " (active)" : ""}: ${t.title || "Untitled"} · ${t.url || "empty"}`)
    .join("\n");
}

const checkNote = (env: ToolEnv) => (env.unattended ? CHECK_NOTE_UNATTENDED : CHECK_NOTE);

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
  if (env.allow && !env.allow.has(call.name)) {
    call.state = "Failed";
    return `Failed: ${call.name} isn't one of the tools of this request.`;
  }
  try {
    let result: string;
    switch (call.name) {
      case "web_search":
        call.state = "Running";
        result = await search(s("query"), env.searxng, env.signal);
        break;
      case "read_page": {
        call.state = "Running";
        const offset = typeof a.offset === "number" ? a.offset : 0;
        // a page the browser read is read on from there (not for a request without the browser)
        const known = env.browser && remembered(env.browser, s("url"), offset);
        if (known) {
          call.browser = true;
          call.page = known.url;
          result = part(known, offset);
          break;
        }
        try {
          result = await readPage(
            s("url"),
            offset,
            Array.isArray(a.keep) ? a.keep.map(String) : [],
            env.signal,
            !!env.browser,
          );
        } catch (e) {
          if (!(e instanceof NeedsBrowser)) throw e;
          const page = browsed(call, env, await needBrowser(env).open(e.message));
          result = page ? part(page, offset) : checkNote(env);
        }
        break;
      }
      case "browse": {
        call.state = "Running";
        const url = checkUrl(s("url")).href;
        const page = browsed(call, env, await needBrowser(env).open(url, a.new_tab === true));
        result = page ? part(page, 0) : checkNote(env);
        break;
      }
      case "browser_click": {
        call.state = "Running";
        const page = browsed(call, env, await needBrowser(env).click(Number(a.number)));
        result = page ? part(page, 0) : checkNote(env);
        break;
      }
      case "browser_type": {
        call.state = "Running";
        const page = browsed(
          call,
          env,
          await needBrowser(env).type(Number(a.number), s("text"), a.submit !== false),
        );
        result = page ? part(page, 0) : checkNote(env);
        break;
      }
      case "browser_screenshot": {
        call.state = "Running";
        const shot = await needBrowser(env).screenshot();
        call.browser = true;
        env.image?.(shot);
        result = env.image
          ? "The screenshot follows. The user sees the page with View page on this step."
          : "Taken, but it can't be shown to you here.";
        break;
      }
      case "browser_tabs": {
        call.state = "Running";
        const b = needBrowser(env);
        const tab = Number(a.tab);
        if (s("action") === "switch" || s("action") === "close") {
          if (!b.tabs().some((t) => t.id === tab))
            throw new Error(`there is no tab ${String(a.tab ?? "")}. The tabs:\n${tabList(b)}`);
          if (s("action") === "switch") {
            const page = browsed(call, env, await b.select(tab));
            result = page ? part(page, 0) : checkNote(env);
            break;
          }
          b.close(tab);
          result = `Closed. ${b.tabs().length ? `The tabs now:\n${tabList(b)}` : "No tab is open now."}`;
          break;
        }
        result = tabList(b);
        break;
      }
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
        const f = need(env).write(s("path"), s("content"));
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
      case "open_page": {
        const files = need(env);
        const path = files.clean(s("page"));
        if (files.text(path) === null) throw new Error(`there is no file “${path}”: write it first`);
        if (!env.pages) throw new Error("pages can't be opened here");
        call.state = "Running";
        result = await env.pages.check(path);
        if (a.show === true && !env.unattended) {
          env.pages.open({ path });
          result = `Opened on the user's screen.\n${result}`;
        }
        break;
      }
      case "save_artifact": {
        if (!env.artifacts) throw new Error("artifacts can't be kept here");
        const { artifact, isNew } = env.artifacts.save(s("page"), s("name"), s("icon"), s("color"));
        result = `${isNew ? `Saved “${artifact.name}” as an artifact.` : `Saved version ${artifact.version} of the artifact “${artifact.name}”.`} The user opens it from the Library (Pages).`;
        break;
      }
      case "artifacts": {
        if (!env.artifacts) throw new Error("artifacts can't be kept here");
        result = artifactsTool(env.artifacts, s("action"), s("name"));
        break;
      }
      case "schedule_task": {
        const sc = needSchedules(env);
        const old = s("id") ? sc.list.find((x) => x.id === s("id")) : undefined;
        if (s("id") && !old)
          throw new Error(
            `no scheduled task has the id “${s("id")}”. Leave id out for a new task, or change one of these:\n${sc.describe().split("\n\nReminders:")[0]}`,
          );
        const task = fromArguments(a, old);
        if (!task) throw new Error("the time must be HH:MM");
        if (!task.prompt) throw new Error("the prompt is empty");
        sc.put(task);
        result = `Scheduled (id ${task.id}): ${whenText(task)}. It runs while Llama Chat is open; the user can change or remove it in the Library (Scheduled).`;
        break;
      }
      case "list_scheduled_tasks":
        result = needSchedules(env).describe();
        break;
      case "delete_scheduled_task": {
        const sc = needSchedules(env);
        const task = sc.list.find((x) => x.id === s("id"));
        if (!task) throw new Error(`no scheduled task has the id “${s("id")}”`);
        call.state = "Confirm";
        if (!(await env.confirm(call))) {
          call.state = "Declined";
          return "The user declined.";
        }
        sc.remove(task.id);
        result = `Deleted the task “${whenText(task)}: ${task.prompt}”.`;
        break;
      }
      case "remind": {
        const sc = needSchedules(env);
        const list = remindersOf(a);
        if (!list.length) throw new Error("there is nothing to remind");
        const bad = list.find((r) => Number.isNaN(localTime(r.at)));
        if (bad) throw new Error(`“${bad.at}” isn't a time like 2026-12-16T18:30`);
        const now = Date.now();
        const set = list.filter((r) => localTime(r.at) > now);
        for (const r of set) sc.remind(r.text, localTime(r.at), r.alarm, list.length > 1 ? s("label") : "");
        const past = list.length - set.length;
        result = set.length
          ? `Set ${set.length === 1 ? `the reminder for ${shortTime(localTime(set[0].at))}` : `${set.length} reminders`}${past ? ` (${past} already past, left out)` : ""}. They show while Llama Chat is open on this computer.`
          : "Every time given is already past: nothing was set.";
        break;
      }
      case "delete_reminders": {
        const sc = needSchedules(env);
        const from = s("from") ? localTime(`${s("from")}T00:00`) : 0;
        const found = sc.matching(s("name"), Number.isNaN(from) ? 0 : from);
        if (!found.length)
          throw new Error(`no reminder is called “${s("name")}”. ${sc.describe().split("\n\n")[1] ?? ""}`);
        call.state = "Confirm";
        if (!(await env.confirm(call))) {
          call.state = "Declined";
          return "The user declined.";
        }
        sc.dismiss(found.map((r) => r.id));
        result = `Deleted ${found.length === 1 ? "the reminder" : `${found.length} reminders`}.`;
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

/** The artifacts tool: the list, or one's files put back in its folder for a change. */
export function artifactsTool(artifacts: Artifacts, action: string, name: string): string {
  const page = (a: { source: string; entry: string }) =>
    a.source === a.entry ? a.source : `${a.source}/${a.entry}`;
  if (action !== "change") {
    if (artifacts.list.length === 0)
      return "The user has no artifacts yet: save_artifact keeps a page you made as one.";
    return `The user's artifacts:\n${artifacts.list
      .map(
        (a) =>
          `- “${a.name}” ${a.icon} (id ${a.id}): version ${a.version}${a.version === a.latest ? "" : ` of ${a.latest}`}, saved ${new Date(a.updated).toISOString().slice(0, 10)}, page ${page(a)}`,
      )
      .join("\n")}\nTo change one: artifacts with action change and its name.`;
  }
  if (!name.trim()) throw new Error("give the artifact's name, as list gives it");
  const a = artifacts.find(name);
  if (!a)
    throw new Error(
      `no single artifact is called “${name.trim()}”: the user's are ${artifacts.list.map((x) => `“${x.name}”`).join(", ") || "none"}`,
    );
  artifacts.prepareChange(a);
  return `The files of “${a.name}” (version ${a.version}) are in ${a.source}, its page ${page(a)}. Change them (read_file, edit_file), check the page with open_page, then save_artifact with page ${page(a)}, name “${a.name}” and icon ${a.icon} for version ${a.latest + 1}.`;
}
