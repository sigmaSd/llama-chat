// Scheduled tasks and reminders, as on Android (Schedules.kt), in a schedules.json of the same shape: a task is a
// request that runs by itself at a time of day (every day, on some days, or once a month) in a new chat, its
// answer shown as a notification that opens the chat; a reminder is a notification at a time. On a computer
// they come while Llama Chat is open: a clock checks every 15 s (sleep and clock changes need nothing more),
// and a time that passed while it was closed still runs when it opens (the same day; a monthly task within a
// week). core.ts runs the tasks and the shell shows the notifications.

import { readFileSync, renameSync, writeFileSync } from "node:fs";

export const DAY_NAMES = ["mon", "tue", "wed", "thu", "fri", "sat", "sun"];

export interface Schedule {
  id: string;
  prompt: string;
  hour: number;
  minute: number;
  /** ISO days, 1 (Monday) to 7; empty for every day. */
  days: number[];
  enabled: boolean;
  /** When it last ran to its end (or was set up): a time missed since then still runs. */
  lastRun: number;
  /** Once a month on this day (1 to 28) instead of on [days]; 0 for not monthly. */
  monthDay: number;
  /** Android's: an artifact's page runs instead of a prompt. Kept as it is; not run here yet. */
  artifact: string;
}

export interface Reminder {
  id: string;
  text: string;
  at: number;
  /** Rings like an alarm (here: an urgent notification that stays). */
  alarm: boolean;
  /** The batch's name ("Fajr, December"), shown as one group; "" for none. */
  group: string;
  /** The artifact whose page set it, or "". */
  page: string;
}

const pad = (n: number) => String(n).padStart(2, "0");

/** 1st, 2nd, 3rd, 4th… */
export function ordinal(n: number): string {
  const tens = n % 100;
  const s =
    tens >= 11 && tens <= 13
      ? "th"
      : (({ 1: "st", 2: "nd", 3: "rd" } as Record<number, string>)[n % 10] ?? "th");
  return `${n}${s}`;
}

/** "Every day at 07:00", "Mon Fri at 18:30", "Every month on the 1st at 08:00". */
export function whenText(s: Schedule): string {
  const time = `${pad(s.hour)}:${pad(s.minute)}`;
  if (s.monthDay > 0) return `Every month on the ${ordinal(s.monthDay)} at ${time}`;
  const days =
    !s.days.length || s.days.length === 7
      ? "Every day"
      : [...s.days]
          .sort((a, b) => a - b)
          .map((d) => DAY_NAMES[d - 1][0].toUpperCase() + DAY_NAMES[d - 1].slice(1))
          .join(" ");
  return `${days} at ${time}`;
}

/** The request's start, cut at a word. */
export function title(s: Schedule): string {
  const first = s.prompt.split("\n")[0];
  if (first.length <= 60) return first;
  return first
    .slice(0, 60)
    .replace(/\s+\S*$/, "")
    .replace(/[,.;:]+$/, "")
    .concat("…");
}

/** ISO weekday, 1 (Monday) to 7. */
const isoDay = (d: Date) => ((d.getDay() + 6) % 7) + 1;

/** This month's time, for a monthly task. */
function monthly(s: Schedule, month: Date): Date {
  const last = new Date(month.getFullYear(), month.getMonth() + 1, 0).getDate();
  return new Date(month.getFullYear(), month.getMonth(), Math.min(s.monthDay, last), s.hour, s.minute);
}

/** The next time it runs, after [after]. */
export function next(s: Schedule, after = new Date()): Date {
  if (s.monthDay > 0) {
    const t = monthly(s, after);
    return t > after ? t : monthly(s, new Date(after.getFullYear(), after.getMonth() + 1, 1));
  }
  const t = new Date(after.getFullYear(), after.getMonth(), after.getDate(), s.hour, s.minute);
  if (t <= after) t.setDate(t.getDate() + 1);
  while (s.days.length && !s.days.includes(isoDay(t))) t.setDate(t.getDate() + 1);
  return t;
}

/** Its time has come (today's, or this month's within a week) and it hasn't run since. */
export function due(s: Schedule, now = new Date()): boolean {
  if (!s.enabled || s.artifact) return false;
  let at: Date;
  if (s.monthDay > 0) {
    at = monthly(s, now);
    if (now.getTime() > at.getTime() + 7 * 86_400_000) return false;
  } else {
    if (s.days.length && !s.days.includes(isoDay(now))) return false;
    at = new Date(now.getFullYear(), now.getMonth(), now.getDate(), s.hour, s.minute);
  }
  return at <= now && s.lastRun < at.getTime();
}

/** A task from the model's arguments (schedule_task), or null when the time isn't HH:MM. */
export function fromArguments(a: Record<string, unknown>, old?: Schedule): Schedule | null {
  const [h, m] = String(a.time ?? "")
    .split(":")
    .map((x) => Number.parseInt(x.trim(), 10));
  if (!Number.isInteger(h) || !Number.isInteger(m) || h < 0 || h > 23 || m < 0 || m > 59) return null;
  const days = Array.isArray(a.days)
    ? [
        ...new Set(
          a.days.map((d) => DAY_NAMES.indexOf(String(d).slice(0, 3).toLowerCase()) + 1).filter((d) => d > 0),
        ),
      ]
    : [];
  const day =
    typeof a.day_of_month === "number" && a.day_of_month >= 1 && a.day_of_month <= 31
      ? Math.min(28, a.day_of_month)
      : 0;
  return {
    id: old?.id ?? crypto.randomUUID(),
    prompt: String(a.prompt ?? "").trim(),
    hour: h,
    minute: m,
    days: day ? [] : days,
    enabled: old?.enabled ?? true,
    lastRun: Date.now(),
    monthDay: day,
    artifact: "",
  };
}

/** "2026-12-16T18:30" (local) → a time; NaN when it isn't one. */
export function localTime(s: string): number {
  const m = /^(\d{4})-(\d{2})-(\d{2})[T ](\d{2}):(\d{2})/.exec(s.trim());
  if (!m) return Number.NaN;
  return new Date(+m[1], +m[2] - 1, +m[3], +m[4], +m[5]).getTime();
}

/** "2026-12-16 18:30". */
export function shortTime(t: number): string {
  const d = new Date(t);
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`;
}

export interface ScheduleEvents {
  /** A task's time came: run it (resolves when it ran to its end). */
  run: (s: Schedule) => Promise<void>;
  /** A reminder's time came. */
  remind: (r: Reminder) => void;
  /** The lists changed. */
  changed: () => void;
}

export class Schedules {
  list: Schedule[] = [];
  reminders: Reminder[] = [];
  #file: string;
  #on: ScheduleEvents;
  #timer: ReturnType<typeof setInterval> | null = null;
  /** The tasks running now, by id. */
  running = new Set<string>();

  constructor(file: string, on: ScheduleEvents) {
    this.#file = file;
    this.#on = on;
    try {
      const j = JSON.parse(readFileSync(file, "utf8")) as { schedules?: unknown[]; reminders?: unknown[] };
      for (const x of j.schedules ?? []) {
        const s = x as Record<string, unknown>;
        if (typeof s.id !== "string" || typeof s.prompt !== "string") continue;
        this.list.push({
          id: s.id,
          prompt: s.prompt,
          hour: Number(s.hour) || 0,
          minute: Number(s.minute) || 0,
          days: Array.isArray(s.days) ? s.days.map(Number) : [],
          enabled: s.enabled !== false,
          lastRun: typeof s.lastRun === "number" ? s.lastRun : Date.now(),
          monthDay: Number(s.monthDay) || 0,
          artifact: typeof s.artifact === "string" ? s.artifact : "",
        });
      }
      for (const x of j.reminders ?? []) {
        const r = x as Record<string, unknown>;
        if (typeof r.id !== "string" || typeof r.at !== "number") continue;
        this.reminders.push({
          id: r.id,
          text: String(r.text ?? ""),
          at: r.at,
          alarm: r.alarm === true,
          group: typeof r.group === "string" ? r.group : "",
          page: typeof r.page === "string" ? r.page : "",
        });
      }
    } catch {
      /* none yet */
    }
  }

  /** Starts the clock: what came due while the app was closed runs now. */
  start(every = 15_000) {
    this.tick();
    this.#timer = setInterval(() => this.tick(), every);
    this.#timer.unref?.();
  }

  stop() {
    if (this.#timer) clearInterval(this.#timer);
    this.#timer = null;
  }

  /** Runs what's due and shows the reminders whose time came. */
  tick(now = new Date()) {
    for (const s of this.list) if (due(s, now)) void this.run(s.id);
    const come = this.reminders.filter((r) => r.at <= now.getTime());
    if (!come.length) return;
    this.reminders = this.reminders.filter((r) => r.at > now.getTime());
    this.#persist();
    for (const r of come) this.#on.remind(r);
  }

  /** Runs a task now (its time came, or Run now); once at a time. */
  async run(id: string) {
    const s = this.list.find((x) => x.id === id);
    if (!s || this.running.has(id)) return;
    this.running.add(id);
    this.#on.changed();
    try {
      await this.#on.run(s);
    } finally {
      this.running.delete(id);
      // it ran (or failed and said so): not again before its next time
      const now = this.list.find((x) => x.id === id);
      if (now) now.lastRun = Date.now();
      this.#persist();
    }
  }

  /** Adds or changes a task; a time that passed earlier today doesn't count as missed. */
  put(s: Schedule) {
    const i = this.list.findIndex((x) => x.id === s.id);
    const kept = { ...s, lastRun: Date.now() };
    if (i >= 0) this.list[i] = kept;
    else this.list.push(kept);
    this.#persist();
  }

  setEnabled(id: string, enabled: boolean) {
    const s = this.list.find((x) => x.id === id);
    if (!s) return;
    s.enabled = enabled;
    // turned back on: what passed while it was off doesn't run
    if (enabled) s.lastRun = Date.now();
    this.#persist();
  }

  remove(id: string) {
    this.list = this.list.filter((x) => x.id !== id);
    this.#persist();
  }

  remind(text: string, at: number, alarm = false, group = ""): Reminder {
    const r: Reminder = { id: crypto.randomUUID(), text, at, alarm, group, page: "" };
    this.reminders.push(r);
    this.reminders.sort((a, b) => a.at - b.at);
    this.#persist();
    return r;
  }

  /** The reminders a name stands for: a batch's name or a reminder's text, from a day on. */
  matching(name: string, from = 0): Reminder[] {
    const n = name.trim().toLowerCase();
    return this.reminders.filter(
      (r) => r.at >= from && (r.group.toLowerCase() === n || (!r.group && r.text.toLowerCase() === n)),
    );
  }

  dismiss(ids: string[]) {
    const gone = new Set(ids);
    this.reminders = this.reminders.filter((r) => !gone.has(r.id));
    this.#persist();
  }

  /** What list_scheduled_tasks gives: the tasks with their ids, then the reminders by batch. */
  describe(): string {
    const tasks = this.list.filter((s) => !s.artifact);
    const t = tasks.length
      ? tasks
          .map((s) => `- id ${s.id}: ${whenText(s)}${s.enabled ? "" : " (paused)"}: ${s.prompt}`)
          .join("\n")
      : "There are no scheduled tasks.";
    const groups = new Map<string, Reminder[]>();
    for (const r of this.reminders) {
      const key = r.group || r.text;
      groups.set(key, [...(groups.get(key) ?? []), r]);
    }
    const lines = [...groups].map(([name, g]) => {
      const ring = g.filter((r) => r.alarm).length;
      return `- “${name}”: ${g.length > 1 ? `${g.length}, ${shortTime(g[0].at)} to ${shortTime(g.at(-1)!.at)}` : shortTime(g[0].at)}${ring === 0 ? "" : ring === g.length ? ", ring" : `, ${ring} of them ring`}`;
    });
    return `${t}\n\nReminders:\n${lines.join("\n") || "none"}`;
  }

  #persist() {
    const tmp = `${this.#file}.tmp`;
    writeFileSync(tmp, JSON.stringify({ schedules: this.list, reminders: this.reminders }));
    renameSync(tmp, this.#file);
    this.#on.changed();
  }
}
