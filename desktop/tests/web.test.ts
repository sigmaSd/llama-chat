import "./_env.ts";
import { expect, test } from "vite-plus/test";
import { calculate } from "../src/calc.ts";
import { checkUrl, htmlToText, keepKeys, mainPart } from "../src/web.ts";

test("web: a page's text keeps its paragraphs and lists, without scripts, menus or link farms", () => {
  const links = Array.from({ length: 14 }, (_, i) => `<li><a href="/c${i}">Category ${i}</a></li>`).join("");
  const html = `<html><head><title>T</title><style>p{}</style></head><body>
    <nav><a href="/">Home</a></nav><ul>${links}</ul>
    <main><h1>Fajr &amp; Maghrib</h1><p>First&nbsp;line<br>second line</p><ul><li>one</li><li>two</li></ul>
    <script>alert(1)</script><p>${"Long text. ".repeat(50)}</p></main><footer>© site</footer></body></html>`;
  const text = htmlToText(mainPart(html));
  expect(text).toMatch(/^Fajr & Maghrib\n\nFirst line\nsecond line\n\n- one\n- two\n\nLong text\./);
  expect(text).not.toMatch(/Category|alert|Home|© site/);
});

test("web: the model can't read this computer or the local network", () => {
  for (const u of [
    "http://localhost:9931/v1/models",
    "http://127.0.0.1/",
    "http://192.168.1.1/",
    "http://10.0.0.2/",
    "http://100.101.1.2:9932/",
    "http://[::1]/",
    "file:///etc/passwd",
    "http://printer.local/",
  ])
    expect(() => checkUrl(u), u).toThrow();
  expect(checkUrl("https://example.org/a?b").href).toBe("https://example.org/a?b");
});

test("web: JSON narrowed to the keys asked for", () => {
  const json = {
    data: { timings: { Fajr: "05:51", Sunrise: "07:20", Dhuhr: "12:30" }, date: { readable: "15 Dec" } },
  };
  expect(keepKeys(json, ["fajr", "readable"])).toBe("data.timings.Fajr: 05:51\ndata.date.readable: 15 Dec");
});

test("calculate: the value, what was printed, errors, and a loop that never ends is stopped", async () => {
  expect(await calculate("(0.1 + 0.2).toFixed(2)")).toBe("0.30");
  expect(await calculate("console.log('days', 3); [1, 2].map((x) => x * 2)")).toBe("days 3\n→ [2,4]");
  expect(await calculate("typeof process + typeof require + typeof fetch")).toBe(
    "undefinedundefinedundefined",
  );
  await expect(calculate("throw new RangeError('nope')")).rejects.toThrow("RangeError: nope");
  await expect(calculate("for (;;) {}")).rejects.toThrow("longer than 3 seconds");
});

test("calculate: a script that runs its full time doesn't hold the main thread", async () => {
  let ticks = 0;
  const tick = setInterval(() => ticks++, 100);
  await expect(calculate("for (;;) {}")).rejects.toThrow("longer than 3 seconds");
  clearInterval(tick);
  expect(ticks).toBeGreaterThan(20);
});
