// The model's browser in Electron (src/browser.ts says what it's for): one page, in a panel on the right of the
// main window while the model uses it or the user opens it, else in a window out of sight (where it still loads,
// reads and draws). It runs pages as Chrome would, in a session of its own ("persist:browser": its cookies and
// storage apart from the app's and the model's pages), sandboxed, and never reaches this computer or the local
// network (src/web.ts checkUrl, for every request it makes). With no main window (--no-window, or closed), the
// window out of sight is what comes up on the user's screen.

import { app, BrowserWindow, nativeTheme, session, shell, WebContentsView } from "electron";
import {
  address,
  type Browser,
  type BrowserPage,
  type BrowserPlace,
  type BrowserState,
  clickScript,
  extract,
  type Numbered,
  Numbers,
  STATE,
  typeScript,
} from "../../src/browser.ts";
import { checkUrl } from "../../src/web.ts";

const PARTITION = "persist:browser";
const WIDTH = 1280;
const HEIGHT = 900;

const sleep = (ms: number) => new Promise((r) => setTimeout(r, ms));

/** True when [url] stays on the web: an address on this computer or the local network is refused. */
function onTheWeb(url: string): boolean {
  if (!/^https?:/i.test(url)) return true; // data:, blob:, about: and the like stay inside the page
  try {
    checkUrl(url);
    return true;
  } catch {
    return false;
  }
}

const web = (url: string) => /^https?:\/\//i.test(url) && onTheWeb(url);

/**
 * [main]: the app's main window, where the panel goes (null with none). [alone]: no other window of the app is
 * left (closing the browser's own window then quits, as closing the main one does). [changed]: the panel's
 * state changed (the window redraws its bar).
 */
export function browser(
  icon: string,
  main: () => BrowserWindow | null,
  alone: () => boolean,
  changed: () => void,
): Browser {
  const ses = session.fromPartition(PARTITION);
  // no camera, microphone, location or notifications for the sites the model opens
  ses.setPermissionRequestHandler((_wc, permission, done) => done(permission === "fullscreen"));
  ses.webRequest.onBeforeRequest((details, done) => done({ cancel: !onTheWeb(details.url) }));

  let view: WebContentsView | null = null;
  let host: BrowserWindow | null = null;
  /** The main window the panel is in, while it's open. */
  let panel: BrowserWindow | null = null;
  let place: BrowserPlace = null;
  /** The user closed the panel: it doesn't come up by itself again until their next message. */
  let dismissed = false;
  let loads = 0;
  let quitting = false;
  app.on("before-quit", () => (quitting = true));

  const fill = () => {
    if (!view || !host || host.isDestroyed() || panel) return;
    const [width, height] = host.getContentSize();
    view.setBounds({ x: 0, y: 0, width: width!, height: height! });
  };

  /** The window out of sight, holding the page while the panel is closed. */
  const hostWindow = (): BrowserWindow => {
    if (host && !host.isDestroyed()) return host;
    const w = new BrowserWindow({
      width: WIDTH,
      height: HEIGHT,
      show: false,
      icon,
      title: "Llama Chat's browser",
      autoHideMenuBar: true,
      backgroundColor: nativeTheme.shouldUseDarkColors ? "#1b1d21" : "#ffffff",
      webPreferences: {
        sandbox: true,
        contextIsolation: true,
        nodeIntegration: false,
        backgroundThrottling: false,
      },
    });
    w.on("resize", fill);
    // closed by the user: hidden, its page kept for the model (gone with the app)
    w.on("close", (e) => {
      if (quitting) return;
      e.preventDefault();
      w.hide();
      // the last window the user had: the app goes, as when its own window closes
      if (alone()) app.quit();
    });
    host = w;
    return w;
  };

  /**
   * A link that opens a new tab opens here instead, as this one browser has no tabs; a site's own window (a
   * "Sign in with…" popup) opens as one, beside it, its page talking to the one that opened it as it expects.
   */
  const popups = (wc: Electron.WebContents) => {
    wc.setWindowOpenHandler(({ url, disposition }) => {
      if (!web(url)) return { action: "deny" };
      if (disposition === "new-window")
        return {
          action: "allow",
          overrideBrowserWindowOptions: { width: 520, height: 720, icon, autoHideMenuBar: true },
        };
      void wc.loadURL(url);
      return { action: "deny" };
    });
    wc.on("did-create-window", (w) => popups(w.webContents));
    wc.on("will-navigate", (e, url) => {
      if (!web(url)) e.preventDefault();
    });
  };

  const page = (): WebContentsView => {
    if (view && !view.webContents.isDestroyed()) return view;
    const v = new WebContentsView({
      webPreferences: {
        partition: PARTITION,
        sandbox: true,
        contextIsolation: true,
        nodeIntegration: false,
        // it reads and draws pages while no one looks at it
        backgroundThrottling: false,
      },
    });
    v.setBackgroundColor("#ffffff");
    const wc = v.webContents;
    wc.on("did-finish-load", () => loads++);
    wc.on("did-fail-load", (_e, _code, _desc, _url, mainFrame) => {
      if (mainFrame) loads++;
    });
    for (const ev of [
      "did-start-loading",
      "did-stop-loading",
      "did-navigate",
      "did-navigate-in-page",
    ] as const)
      wc.on(ev as "did-start-loading", () => {
        // the first page: the panel's empty start gives way to it
        bounds();
        changed();
      });
    wc.on("page-title-updated", (_e, title) => {
      if (host && !host.isDestroyed()) host.setTitle(title || "Llama Chat's browser");
      changed();
    });
    popups(wc);
    view = v;
    hostWindow().contentView.addChildView(v);
    fill();
    return v;
  };

  const bounds = () => {
    if (!view || !panel || panel.isDestroyed()) return;
    // nothing opened yet: the window's own empty start shows, with its address bar
    if (!place || (!view.webContents.getURL() && !view.webContents.isLoading()))
      return view.setVisible(false);
    const z = panel.webContents.getZoomFactor();
    view.setBounds({
      x: Math.round(place.x * z),
      y: Math.round(place.y * z),
      width: Math.max(1, Math.round(place.width * z)),
      height: Math.max(1, Math.round(place.height * z)),
    });
    view.setVisible(true);
  };

  /** Back to the window out of sight (the panel closed, or its window going). */
  const toHost = () => {
    if (!panel) return;
    if (!panel.isDestroyed()) panel.removeListener("close", toHost);
    panel = null;
    place = null;
    if (view && !view.webContents.isDestroyed()) {
      view.setVisible(true);
      hostWindow().contentView.addChildView(view);
      fill();
    }
    changed();
  };

  /** Into the panel of the main window; false with no main window. */
  const toPanel = (): boolean => {
    const win = main();
    if (!win || win.isDestroyed()) return false;
    if (panel === win) return true;
    const v = page();
    panel = win;
    // until the window says where it goes
    v.setVisible(false);
    win.contentView.addChildView(v);
    win.once("close", toHost);
    changed();
    return true;
  };

  const js = <T>(script: string): Promise<T> =>
    page().webContents.executeJavaScript(script, true) as Promise<T>;

  /**
   * Waits for the page to load and its text to stop changing (scripts filling it in). A browser check
   * ("Just a moment…") usually passes by itself within seconds; it gets longer to.
   */
  const settle = async (before: number, navigation = true) => {
    // a click may or may not navigate: give it a moment to start
    const start = Date.now();
    while (loads === before && Date.now() - start < (navigation ? 20_000 : 1_500)) await sleep(200);
    const end = Date.now() + 25_000;
    let last = -1;
    let steady = 0;
    while (steady < 2 && Date.now() < end) {
      await sleep(600);
      let state: { r: string; n: number; c: boolean };
      try {
        state = JSON.parse(await js<string>(STATE)) as typeof state;
      } catch {
        steady = 0; // between two pages
        continue;
      }
      steady = state.r === "complete" && state.n === last && !state.c ? steady + 1 : 0;
      last = state.n;
    }
  };

  const numbers = new Numbers();
  const read = async (): Promise<BrowserPage> => {
    const r = await js<BrowserPage & Numbered>(extract(numbers.next));
    numbers.take(r);
    return { url: r.url, title: r.title, text: r.text, check: r.check };
  };
  const opened = () => {
    if (!view || view.webContents.isDestroyed()) throw new Error("no page is open: browse to one first");
    return view.webContents;
  };
  const load = (url: string) =>
    void page()
      .webContents.loadURL(url)
      .catch(() => {}); // an error page is read as it is

  const show = (url?: string) => {
    dismissed = false;
    const wc = page().webContents;
    if (url && wc.getURL() !== url && web(url)) load(url);
    if (toPanel()) {
      const win = panel!;
      if (win.isMinimized()) win.restore();
      win.show();
      win.focus();
      return;
    }
    const w = hostWindow();
    if (w.isMinimized()) w.restore();
    w.show();
    w.focus();
  };

  return {
    async open(url, visible = false) {
      const before = loads;
      load(url);
      if (visible) show();
      await settle(before);
      return read();
    },

    async click(n) {
      opened();
      const before = loads;
      if (!(await js<boolean>(clickScript(n)))) {
        // a link from a page left behind: opened from where it goes
        const to = numbers.link(n);
        if (!to || !web(to)) throw new Error(`there is no [${n}] on the page any more: read it again`);
        load(to);
        await settle(before);
        return read();
      }
      await settle(before, false);
      return read();
    },

    async type(n, text, submit) {
      opened();
      const before = loads;
      const typed = await js<boolean | string>(typeScript(n, text, submit));
      if (typed === "not a field")
        throw new Error(`[${n}] isn't a field: type into one shown as [number: … field]`);
      if (!typed) throw new Error(`there is no field [${n}] on the page any more: read it again`);
      await settle(before, false);
      return read();
    },

    async screenshot() {
      const wc = opened();
      await sleep(300);
      const image = await wc.capturePage();
      if (image.isEmpty()) throw new Error("the page didn't draw; try again");
      const size = image.getSize();
      const small = size.width > 1024 ? image.resize({ width: 1024, quality: "good" }) : image;
      return `data:image/jpeg;base64,${small.toJPEG(80).toString("base64")}`;
    },

    show,

    follow() {
      if (!dismissed) toPanel();
    },

    turn() {
      dismissed = false;
    },

    state(): BrowserState {
      const wc = view && !view.webContents.isDestroyed() ? view.webContents : null;
      return {
        open: panel !== null,
        url: wc?.getURL() ?? "",
        title: wc?.getTitle() ?? "",
        back: wc?.navigationHistory.canGoBack() ?? false,
        forward: wc?.navigationHistory.canGoForward() ?? false,
        loading: wc?.isLoading() ?? false,
      };
    },

    place(at) {
      place = at;
      bounds();
    },

    close() {
      dismissed = true;
      toHost();
    },

    go(input) {
      const url = address(input);
      if (url && web(url)) load(url);
    },

    back() {
      view?.webContents.navigationHistory.goBack();
    },

    forward() {
      view?.webContents.navigationHistory.goForward();
    },

    reload() {
      view?.webContents.reload();
    },

    external() {
      const url = view?.webContents.getURL() ?? "";
      if (/^https?:\/\//i.test(url)) void shell.openExternal(url);
    },
  };
}
