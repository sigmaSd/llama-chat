import { scratch } from "./_env.ts";
import { join } from "node:path";
import { expect, test } from "vite-plus/test";
import { due, fromArguments, next, type Schedule, Schedules, whenText } from "../src/schedules.ts";

const at = (d: string) => new Date(d);
const task = (o: Partial<Schedule>): Schedule => ({
  id: "t",
  prompt: "The weather",
  hour: 7,
  minute: 0,
  days: [],
  enabled: true,
  lastRun: at("2026-12-14T08:00").getTime(),
  monthDay: 0,
  artifact: "",
  ...o,
});

test("schedules: when a task runs next, said as Android says it", () => {
  // 2026-12-16 is a Wednesday
  expect(next(task({}), at("2026-12-16T06:00"))).toEqual(at("2026-12-16T07:00"));
  expect(next(task({}), at("2026-12-16T07:00"))).toEqual(at("2026-12-17T07:00"));
  expect(next(task({ days: [1, 5] }), at("2026-12-16T06:00"))).toEqual(at("2026-12-18T07:00"));
  expect(next(task({ monthDay: 1 }), at("2026-12-16T06:00"))).toEqual(at("2027-01-01T07:00"));
  expect(whenText(task({ days: [5, 1] }))).toBe("Mon Fri at 07:00");
  expect(whenText(task({ monthDay: 2, hour: 18, minute: 5 }))).toBe("Every month on the 2nd at 18:05");
});

test("schedules: due once its time passed without a run, that day; a monthly one within a week", () => {
  const now = at("2026-12-16T09:00");
  expect(due(task({}), now)).toBe(true);
  expect(due(task({ lastRun: at("2026-12-16T07:01").getTime() }), now)).toBe(false);
  expect(due(task({ hour: 10 }), now)).toBe(false);
  expect(due(task({ days: [1] }), now)).toBe(false);
  expect(due(task({ enabled: false }), now)).toBe(false);
  expect(due(task({ monthDay: 10, lastRun: at("2026-12-01T00:00").getTime() }), now)).toBe(true);
  expect(due(task({ monthDay: 2, lastRun: at("2026-12-01T00:00").getTime() }), now)).toBe(false);
});

test("schedules: the model's arguments, kept in Android's file shape, and reminders fired once", async () => {
  const file = join(scratch("schedules"), "schedules.json");
  const ran: string[] = [];
  const reminded: string[] = [];
  const on = {
    run: async (s: Schedule) => void ran.push(s.prompt),
    remind: (r: { text: string }) => reminded.push(r.text),
    changed: () => {},
  };
  const sc = new Schedules(file, on);
  const t = fromArguments({ prompt: " The weather ", time: "7:05", days: ["Monday", "fri", "nope"] });
  expect(t).toMatchObject({ prompt: "The weather", hour: 7, minute: 5, days: [1, 5], monthDay: 0 });
  expect(fromArguments({ prompt: "x", time: "25:00" })).toBeNull();
  sc.put(t!);
  sc.remind("Call Sami", at("2026-12-16T17:00").getTime());
  sc.tick(at("2026-12-16T16:59"));
  expect(reminded).toEqual([]);
  sc.tick(at("2026-12-16T17:00"));
  sc.tick(at("2026-12-16T17:01"));
  expect(reminded).toEqual(["Call Sami"]);
  // read again as Android writes it
  const again = new Schedules(file, on);
  expect(again.list.map((s) => [s.prompt, s.hour, s.minute, s.days])).toEqual([
    ["The weather", 7, 5, [1, 5]],
  ]);
  expect(again.reminders).toEqual([]);
  await again.run(again.list[0].id);
  expect(ran).toEqual(["The weather"]);
});
