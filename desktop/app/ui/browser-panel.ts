// The browser panel, on the right of the chat as in Claude's desktop app: the model's browser (src/browser.ts),
// with a bar to go back, forward, reload, type an address, open the page in the user's own browser, or close it.
// The page itself is drawn by the shell over the empty box below the bar (shell/electron/browser.ts), so the
// window tells it where that box is, and that it's covered while a menu or sheet is over it (a page drawn by the
// shell always sits on top). Only in the app's own window: a normal browser opening the --dev link has no such
// page to draw, and leaves the shell's alone.

import type { BrowserState } from "../../src/browser.ts";

export interface PanelEnv {
  get: <T>(path: string) => Promise<T>;
  post: (name: string, body?: Record<string, unknown>) => Promise<unknown>;
  icon: (name: "back" | "forward" | "reload" | "external" | "close") => string;
  fail: (e: unknown) => void;
}

/** What may cover the page: the pickers, menus and sheets drawn over the window. */
const OVER = "#picker, #effort-menu, #chat-menu, .sheet:not([hidden]), dialog[open]";
const MIN = 320;
const CHAT_MIN = 360;

export function browserPanel(env: PanelEnv) {
  const $ = (id: string) => document.getElementById(id)!;
  const panel = $("browser");
  const page = $("browser-page");
  const input = $("browser-address") as HTMLInputElement;
  const buttons = {
    back: $("browser-back") as HTMLButtonElement,
    forward: $("browser-forward") as HTMLButtonElement,
    reload: $("browser-reload") as HTMLButtonElement,
    external: $("browser-external") as HTMLButtonElement,
    close: $("browser-close") as HTMLButtonElement,
  };
  const ours = navigator.userAgent.includes("Electron/");
  const toggle = $("browser-button") as HTMLButtonElement;
  toggle.onclick = () => void env.post(state?.open ? "browser-close" : "browser-show").catch(env.fail);
  let state: BrowserState | null = null;

  for (const [name, b] of Object.entries(buttons)) {
    b.innerHTML = env.icon(name as keyof typeof buttons);
    b.onclick = () => void env.post(`browser-${name}`).catch(env.fail);
  }
  ($("browser-go") as HTMLFormElement).onsubmit = (e) => {
    e.preventDefault();
    void env.post("browser-go", { input: input.value }).catch(env.fail);
    input.blur();
  };
  input.onfocus = () => input.select();

  // its width, dragged on its left edge, kept for the next launch
  const width = (w: number) => {
    const most = Math.max(MIN, document.body.clientWidth - ($("side").offsetWidth || 0) - CHAT_MIN);
    panel.style.width = `${Math.round(Math.min(Math.max(w, MIN), most))}px`;
  };
  /** As the user left it, else nearly half the window. */
  const kept = () =>
    Number(localStorage.getItem("browserWidth")) || Math.round(document.body.clientWidth * 0.45);
  $("browser-resize").onpointerdown = (e) => {
    const handle = e.currentTarget as HTMLElement;
    handle.setPointerCapture(e.pointerId);
    const right = panel.getBoundingClientRect().right;
    panel.classList.add("resizing");
    handle.onpointermove = (m) => width(right - m.clientX);
    handle.onpointerup = () => {
      handle.onpointermove = handle.onpointerup = null;
      panel.classList.remove("resizing");
      localStorage.setItem("browserWidth", String(panel.offsetWidth));
    };
  };

  // where the page goes, sent when it changes (once a frame at most)
  let sent = "";
  let frame = 0;
  const place = () => {
    if (frame) return;
    frame = requestAnimationFrame(() => {
      frame = 0;
      if (!ours || !state?.open) return;
      const r = page.getBoundingClientRect();
      const covered = [...document.querySelectorAll<HTMLElement>(OVER)].some((o) => {
        if (o.hidden || !o.isConnected) return false;
        const c = o.getBoundingClientRect();
        return c.width > 0 && c.right > r.left && c.left < r.right && c.bottom > r.top && c.top < r.bottom;
      });
      const at = covered || r.width < 1 ? null : { x: r.left, y: r.top, width: r.width, height: r.height };
      const key = JSON.stringify(at);
      if (key === sent) return;
      sent = key;
      void env.post("browser-place", { at }).catch(env.fail);
    });
  };
  new ResizeObserver(place).observe(page);
  window.addEventListener("resize", () => {
    width(panel.offsetWidth);
    place();
  });
  new MutationObserver(place).observe(document.body, {
    subtree: true,
    childList: true,
    attributes: true,
    attributeFilter: ["hidden", "open", "style", "class"],
  });

  const render = () => {
    const open = ours && Boolean(state?.open);
    // only where the app has its browser (not the browser mode, nor a normal browser opening --dev's link)
    toggle.hidden = !ours || !state;
    toggle.classList.toggle("on", open);
    const opening = open && panel.hidden;
    if (opening) width(kept());
    panel.hidden = !open;
    // nothing opened yet: straight to the address bar
    if (opening && state && !state.url) setTimeout(() => input.focus(), 0);
    if (!open || !state) {
      sent = "";
      return;
    }
    buttons.back.disabled = !state.back;
    buttons.forward.disabled = !state.forward;
    buttons.reload.classList.toggle("loading", state.loading);
    if (document.activeElement !== input) input.value = state.url;
    place();
  };

  return {
    /** The shell said the panel changed: read it again. */
    async refresh() {
      if (!ours) return;
      state = await env.get<BrowserState | null>("browser");
      render();
    },
  };
}
