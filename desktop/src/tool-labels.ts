// What a tool call's card says (src/tools.ts runs them): apart, so the window can import it without the
// tools themselves (the calculator's engine, the web code).

import type { ToolCallRecord } from "./history.ts";

/** The call's arguments; {} when they aren't JSON (a model's slip, or cut off). */
export function args(call: ToolCallRecord): Record<string, unknown> {
  try {
    const a = JSON.parse(call.arguments || "{}") as unknown;
    return a && typeof a === "object" && !Array.isArray(a) ? (a as Record<string, unknown>) : {};
  } catch {
    return {};
  }
}

const short = (url: string) =>
  url
    .replace(/^https?:\/\/(www\.)?/, "")
    .replace(/\/$/, "")
    .slice(0, 60);

/** What the call's card says. */
export function label(call: ToolCallRecord): string {
  const a = args(call);
  const s = (k: string) => (typeof a[k] === "string" ? (a[k] as string) : "");
  switch (call.name) {
    case "web_search":
      return `Search: ${s("query")}`;
    case "read_page": {
      const keep = Array.isArray(a.keep) && a.keep.length ? ` (${a.keep.join(", ")})` : "";
      const offset = typeof a.offset === "number" && a.offset > 0 ? ` from ${a.offset}` : "";
      return `Read ${short(s("url"))}${keep}${offset}`;
    }
    case "calculate":
      return "Calculate";
    case "copy_text":
      return `Copy “${s("text").slice(0, 60)}”`;
    case "open_url":
      return `Open ${short(s("url"))}`;
    case "browse":
      return `Browse ${short(s("url"))}${a.new_tab === true ? " in a new tab" : ""}`;
    case "browser_click":
      return `Click [${String(a.number ?? "")}]`;
    case "browser_type":
      return `Type “${s("text").slice(0, 60)}” into [${String(a.number ?? "")}]`;
    case "browser_tabs":
      return s("action") === "switch"
        ? `Switch to tab ${String(a.tab ?? "")}`
        : s("action") === "close"
          ? `Close tab ${String(a.tab ?? "")}`
          : "List the tabs";
    case "browser_screenshot":
      return "Look at the page";
    case "read_file":
      return s("path")
        ? `Read ${s("path")}${s("find") ? ` (lines with “${s("find")}”)` : ""}`
        : "List the files";
    case "write_file":
      return `Write ${s("path")}`;
    case "edit_file":
      return `Edit ${s("path")}`;
    case "delete_file":
      return `Delete ${s("path")}`;
    case "open_page":
      return `Open ${s("page")}`;
    case "save_artifact":
      return `Save artifact “${s("name") || s("page")}”`;
    case "artifacts":
      return s("action") === "change" ? `Open artifact “${s("name")}” to change it` : "List artifacts";
    case "schedule_task":
      return `Schedule ${s("time")}: “${s("prompt").slice(0, 60)}”`;
    case "list_scheduled_tasks":
      return "Scheduled tasks";
    case "delete_scheduled_task":
      return `Delete the scheduled task ${s("id").slice(0, 8)}`;
    case "remind": {
      const n = Array.isArray(a.reminders) ? a.reminders.length : 1;
      return n > 1
        ? `${s("label") ? `${s("label")}: ` : ""}${n} reminders`
        : `Remind “${s("text")}” · ${s("at").replace("T", " ")}`;
    }
    case "delete_reminders":
      return `Delete reminders “${s("name")}”${s("from") ? ` from ${s("from")} on` : ""}`;
    case "install_skill":
      return `Install the skill ${s("path")}`;
    default:
      return call.name;
  }
}
