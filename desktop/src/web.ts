// The web for the model's tools (src/tools.ts): a search (DuckDuckGo's plain HTML results, or the user's
// SearXNG) and a page's text. Ported from the Android app's Gateway.kt (search, fetch, mainPart): the same
// results and the same reading of a page, without a browser to fall back on (a page built by scripts, or a
// site that wants a check, says so).

/** The most text a page adds to a prompt, read in parts of PART characters. */
export const MAX_DOC = 60_000;
export const PART = 12_000;
const USER_AGENT =
  "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36";
const TIMEOUT = 20_000;

const ENTITIES: Record<string, string> = { amp: "&", lt: "<", gt: ">", quot: '"', apos: "'", nbsp: " " };

/** Decodes HTML entities (named common ones and numeric). */
export function decode(s: string): string {
  return s.replace(/&(#x[\da-f]+|#\d+|\w+);/gi, (m, e: string) => {
    if (e[0] === "#") {
      const n = e[1] === "x" || e[1] === "X" ? parseInt(e.slice(2), 16) : parseInt(e.slice(1), 10);
      return Number.isFinite(n) && n > 0 && n < 0x110000 ? String.fromCodePoint(n) : m;
    }
    return ENTITIES[e.toLowerCase()] ?? m;
  });
}

/** HTML's text: block elements on lines of their own, list items as "- ", tags gone, spaces folded. */
export function htmlToText(html: string): string {
  return decode(
    html
      .replace(/<(script|style|noscript|svg|template|head)\b[\s\S]*?<\/\1>/gi, " ")
      .replace(/<!--[\s\S]*?-->/g, " ")
      .replace(/<li\b[^>]*>/gi, "\n- ")
      .replace(/<br\s*\/?>/gi, "\n")
      .replace(
        /<\/?(p|div|section|article|main|h[1-6]|ul|ol|xul|xol|table|tr|blockquote|pre|header|footer|dl|dt|dd|figure|figcaption|form)\b[^>]*>/gi,
        "\n\n",
      )
      .replace(/<\/t[dh]>/gi, " | ")
      .replace(/<[^>]+>/g, ""),
  )
    .replace(/[ \t ]+/g, " ")
    .replace(/ *\n */g, "\n")
    .replace(/\n{3,}/g, "\n\n")
    .trim();
}

/** The page's main part: its <main> or <article> when they hold the text, without menus and link lists. */
export function mainPart(html: string): string {
  let h = html.replace(/<(script|style|noscript|svg|head|template)\b[\s\S]*?<\/\1>/gi, " ");
  const region = (tag: string) => {
    const open = new RegExp(`<${tag}\\b[^>]*>`, "i").exec(h);
    if (!open) return null;
    const close = h.toLowerCase().lastIndexOf(`</${tag}>`);
    if (close <= open.index + open[0].length) return null;
    const inner = h.slice(open.index + open[0].length, close);
    return htmlToText(inner).length > 400 ? inner : null;
  };
  h = region("main") ?? region("article") ?? h;
  h = h.replace(/<(nav|header|footer|aside)\b[\s\S]*?<\/\1>/gi, " ");
  // innermost lists that are nearly all links (menus, category trees, footers' link farms)
  const list = /<(ul|ol)\b[^>]*>((?:(?!<(?:ul|ol)\b)[\s\S])*?)<\/\1>/gi;
  for (let i = 0; i < 4; i++)
    h = h.replace(list, (m, tag: string, inner: string) => {
      const links = [...inner.matchAll(/<a\b[^>]*>([\s\S]*?)<\/a>/gi)];
      const all = htmlToText(inner).length;
      const linked = links.reduce((n, l) => n + htmlToText(l[1]).length, 0);
      if (links.length >= 12 && all > 0 && linked * 4 >= all * 3) return " ";
      // kept: renamed so the next pass looks at the lists around it
      return m
        .replace(new RegExp(`<${tag}`, "i"), `<x${tag}`)
        .replace(new RegExp(`</${tag}>$`, "i"), `</x${tag}>`);
    });
  return h;
}

/** Only the web: no files, and nothing on this computer or the local network (the model chose the address). */
export function checkUrl(raw: string): URL {
  let u: URL;
  try {
    u = new URL(raw.trim());
  } catch {
    throw new Error(`not a web address: ${raw}`);
  }
  if (u.protocol !== "http:" && u.protocol !== "https:") throw new Error("only http and https addresses");
  const h = u.hostname.replace(/^\[|\]$/g, "").toLowerCase();
  const local =
    h === "localhost" ||
    h.endsWith(".localhost") ||
    h.endsWith(".local") ||
    h.endsWith(".internal") ||
    /^(127\.|10\.|0\.|169\.254\.|192\.168\.|100\.(6[4-9]|[7-9]\d|1[01]\d|12[0-7])\.|172\.(1[6-9]|2\d|3[01])\.)/.test(
      h,
    ) ||
    h === "::1" ||
    h === "::" ||
    /^f[cd]/.test(h) ||
    h.startsWith("fe80:") ||
    h.startsWith("::ffff:");
  if (local) throw new Error("addresses on this computer or the local network can't be read");
  return u;
}

/** GET [url], following redirects only to the web (checkUrl): never to this computer or the local network. */
async function get(url: string, signal?: AbortSignal, accept = "text/html,application/json;q=0.9,*/*;q=0.5") {
  const timeout = AbortSignal.timeout(TIMEOUT);
  try {
    let at = url;
    for (let hops = 0; ; hops++) {
      const r = await fetch(at, {
        headers: { "user-agent": USER_AGENT, accept, "accept-language": "en,*;q=0.5" },
        signal: signal ? AbortSignal.any([signal, timeout]) : timeout,
        redirect: "manual",
      });
      const to = r.headers.get("location");
      if (r.status < 300 || r.status >= 400 || !to) return Object.assign(r, { at });
      if (hops >= 5) throw new Error("too many redirects");
      void r.body?.cancel();
      at = checkUrl(new URL(to, at).href).href;
    }
  } catch (e) {
    if (e instanceof Error && !(e instanceof TypeError) && e.name !== "AbortError") throw e;
    if (timeout.aborted) throw new Error("the site didn't answer in time");
    if (e instanceof Error && e.name === "AbortError") throw e;
    const code = String((e as { cause?: { code?: string } })?.cause?.code ?? "");
    throw new Error(
      code === "ENOTFOUND"
        ? `no such site: ${new URL(url).hostname}`
        : `can't reach ${new URL(url).hostname}`,
    );
  }
}

/** A web search: the top results' titles, links and snippets, as text for the model. */
export async function search(query: string, searxng = "", signal?: AbortSignal): Promise<string> {
  if (searxng.trim()) return searx(searxng, query, signal);
  const r = await get(`https://html.duckduckgo.com/html/?q=${encodeURIComponent(query)}`, signal);
  const html = await r.text();
  const links = [...html.matchAll(/<a[^>]*class="result__a"[^>]*href="([^"]+)"[^>]*>([\s\S]*?)<\/a>/g)];
  const snippets = [...html.matchAll(/class="result__snippet"[^>]*>([\s\S]*?)<\/a>/g)].map((m) =>
    htmlToText(m[1]),
  );
  if (!links.length) {
    if (!r.ok || /anomaly|captcha/i.test(html))
      throw new Error(
        "DuckDuckGo wants a check after several quick searches: try again in a while, or set a SearXNG in Settings",
      );
    throw new Error("no results");
  }
  return links
    .slice(0, 6)
    .map((m, i) => {
      let url = decode(m[1]);
      const uddg = /[?&]uddg=([^&]+)/.exec(url);
      if (uddg) url = decodeURIComponent(uddg[1]);
      if (url.startsWith("//")) url = `https:${url}`;
      return `${i + 1}. ${htmlToText(m[2])}\n   ${url}\n   ${snippets[i] ?? ""}`;
    })
    .join("\n");
}

async function searx(base: string, query: string, signal?: AbortSignal): Promise<string> {
  const root = base.trim().replace(/\/+$/, "");
  const r = await get(
    `${/^https?:/.test(root) ? root : `https://${root}`}/search?format=json&q=${encodeURIComponent(query)}`,
    signal,
    "application/json",
  );
  if (r.status === 403)
    throw new Error("SearXNG refused the JSON format: add “json” to search.formats in its settings.yml");
  if (!r.ok) throw new Error(`SearXNG search failed (${r.status})`);
  const results =
    ((await r.json()) as { results?: { title?: string; url?: string; content?: string }[] }).results ?? [];
  if (!results.length) throw new Error("no results");
  return results
    .slice(0, 6)
    .map((x, i) => `${i + 1}. ${x.title ?? ""}\n   ${x.url ?? ""}\n   ${x.content ?? ""}`)
    .join("\n");
}

/** JSON as "path: value" lines, only the keys named in [keep] (any depth). */
export function keepKeys(json: unknown, keep: string[]): string {
  const want = new Set(keep.map((k) => k.toLowerCase()));
  const out: string[] = [];
  const walk = (v: unknown, path: string) => {
    if (out.length > 2000) return;
    if (Array.isArray(v)) v.forEach((x, i) => walk(x, `${path}[${i}]`));
    else if (v && typeof v === "object")
      for (const [k, x] of Object.entries(v)) {
        const p = path ? `${path}.${k}` : k;
        if (want.has(k.toLowerCase()))
          out.push(`${p}: ${typeof x === "object" ? JSON.stringify(x) : String(x)}`);
        else walk(x, p);
      }
  };
  walk(json, "");
  return out.join("\n") || `none of ${keep.join(", ")} in it`;
}

/** A page plain fetching can't read (built by scripts, or behind a check): the browser can (src/browser.ts). */
export class NeedsBrowser extends Error {}

/**
 * A page's text (or an API's JSON) from [offset], with where to read on when there's more. With [browser]
 * there's one to fall back on: a page that needs it throws NeedsBrowser rather than saying it can't be read.
 */
export async function readPage(
  raw: string,
  offset = 0,
  keep: string[] = [],
  signal?: AbortSignal,
  browser = false,
): Promise<string> {
  const u = checkUrl(raw);
  const r = await get(u.href, signal);
  const type = r.headers.get("content-type") ?? "";
  const body = await r.text();
  // a site that turns plain fetching away (a check for a human, a bot wall) often lets a browser in
  if (browser && [403, 429, 503].includes(r.status) && /html/.test(type)) throw new NeedsBrowser(u.href);
  if (!r.ok)
    throw new Error(`the site answered ${r.status}${body ? `: ${htmlToText(body).slice(0, 200)}` : ""}`);
  let text: string;
  let title = "";
  if (/json/.test(type) || /^\s*[[{]/.test(body.slice(0, 50))) {
    try {
      const json = JSON.parse(body) as unknown;
      text = keep.length ? keepKeys(json, keep) : JSON.stringify(json, null, 1);
    } catch {
      text = body;
    }
  } else if (/html|xml/.test(type) || /<html|<body|<!doctype/i.test(body.slice(0, 2000))) {
    title = htmlToText(/<title\b[^>]*>([\s\S]*?)<\/title>/i.exec(body)?.[1] ?? "");
    text = htmlToText(mainPart(body));
    if (text.length < 200 && /<script/i.test(body) && browser) throw new NeedsBrowser(u.href);
    if (text.length < 200 && /<script/i.test(body))
      text +=
        "\n\n(The page is built by scripts, which aren't run here: little of it can be read. Try another source.)";
  } else if (type.startsWith("text/") || !type) text = body;
  else throw new Error(`it's not a page (${type.split(";")[0]})`);
  text = text.slice(0, MAX_DOC);
  const start = Math.max(0, Math.min(offset, text.length));
  const part = text.slice(start, start + PART);
  const more =
    start + PART < text.length
      ? `\n\n[More: read on with offset ${start + PART} (of ${text.length} characters).]`
      : "";
  return `${title ? `${title}\n${r.at}\n\n` : ""}${part}${more}`;
}
