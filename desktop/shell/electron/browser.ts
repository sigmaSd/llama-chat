// The model's browser in Electron (src/browser.ts says what it's for): one window, out of sight until the user
// opens it from a step's card or a site's check needs them. It runs pages as Chrome would, in a session of its
// own ("persist:browser": its cookies and storage apart from the app's and the model's pages), sandboxed, and
// never reaches this computer or the local network (src/web.ts checkUrl, for every request it makes).

import { app, BrowserWindow, nativeTheme, session } from "electron";
import {
  type Browser,
  type BrowserPage,
  clickScript,
  EXTRACT,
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

/** [alone]: no other window of the app is left (closing this one then quits, as closing the main one does). */
export function browser(icon: string, alone: () => boolean): Browser {
  const ses = session.fromPartition(PARTITION);
  // no camera, microphone, location or notifications for the sites the model opens
  ses.setPermissionRequestHandler((_wc, permission, done) => done(permission === "fullscreen"));
  ses.webRequest.onBeforeRequest((details, done) => done({ cancel: !onTheWeb(details.url) }));

  let win: BrowserWindow | null = null;
  let loads = 0;
  let quitting = false;
  app.on("before-quit", () => (quitting = true));

  const view = (): BrowserWindow => {
    if (win && !win.isDestroyed()) return win;
    const w = new BrowserWindow({
      width: WIDTH,
      height: HEIGHT,
      show: false,
      icon,
      title: "Llama Chat's browser",
      autoHideMenuBar: true,
      backgroundColor: nativeTheme.shouldUseDarkColors ? "#1b1d21" : "#ffffff",
      webPreferences: {
        partition: PARTITION,
        sandbox: true,
        contextIsolation: true,
        nodeIntegration: false,
        // it reads and draws pages while no one looks at it
        backgroundThrottling: false,
      },
    });
    const wc = w.webContents;
    wc.on("did-finish-load", () => loads++);
    wc.on("did-fail-load", (_e, _code, _desc, _url, mainFrame) => {
      if (mainFrame) loads++;
    });
    wc.on("page-title-updated", (_e, title) => w.setTitle(title || "Llama Chat's browser"));
    // a link that opens a new window opens here instead, as one browser tab
    wc.setWindowOpenHandler(({ url }) => {
      if (/^https?:\/\//i.test(url) && onTheWeb(url)) void wc.loadURL(url);
      return { action: "deny" };
    });
    wc.on("will-navigate", (e, url) => {
      if (!/^https?:\/\//i.test(url) || !onTheWeb(url)) e.preventDefault();
    });
    // closed by the user: hidden, its page kept for the model (gone with the app)
    w.on("close", (e) => {
      if (quitting) return;
      e.preventDefault();
      w.hide();
      // the last window the user had: the app goes, as when its own window closes
      if (alone()) app.quit();
    });
    win = w;
    return w;
  };

  const js = <T>(script: string): Promise<T> =>
    view().webContents.executeJavaScript(script, true) as Promise<T>;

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

  const read = () => js<BrowserPage>(EXTRACT);

  return {
    async open(url, show = false) {
      const w = view();
      const before = loads;
      // a failed load is read as it is (an error page), not thrown
      w.webContents.loadURL(url).catch(() => {});
      if (show) w.show();
      await settle(before);
      return read();
    },

    async click(n) {
      if (!win || win.isDestroyed()) throw new Error("no page is open: browse to one first");
      const before = loads;
      if (!(await js<boolean>(clickScript(n))))
        throw new Error(`there is no [${n}] on the page any more: read it again`);
      await settle(before, false);
      return read();
    },

    async type(n, text, submit) {
      if (!win || win.isDestroyed()) throw new Error("no page is open: browse to one first");
      const before = loads;
      const typed = await js<boolean | string>(typeScript(n, text, submit));
      if (typed === "not a field")
        throw new Error(`[${n}] isn't a field: type into one shown as [number: … field]`);
      if (!typed) throw new Error(`there is no field [${n}] on the page any more: read it again`);
      await settle(before, false);
      return read();
    },

    async screenshot() {
      if (!win || win.isDestroyed()) throw new Error("no page is open: browse to one first");
      await sleep(300);
      const image = await win.webContents.capturePage();
      if (image.isEmpty()) throw new Error("the page didn't draw; try again");
      const size = image.getSize();
      const small = size.width > 1024 ? image.resize({ width: 1024, quality: "good" }) : image;
      return `data:image/jpeg;base64,${small.toJPEG(80).toString("base64")}`;
    },

    show(url) {
      const w = view();
      if (url && w.webContents.getURL() !== url && /^https?:\/\//i.test(url) && onTheWeb(url))
        void w.webContents.loadURL(url).catch(() => {});
      if (w.isMinimized()) w.restore();
      w.show();
      w.focus();
    },
  };
}
