// The model's browser in Electron (src/browser.ts says what it's for): one browser for the whole app, in a
// session of its own ("persist:browser": its cookies and storage apart from the app's and the model's pages), so
// a site signed in to stays signed in for every chat; and tabs for each chat (src/tabs.ts). The open chat's
// active tab is in the panel on the right of the main window while its panel is open; every other live page is in
// a window out of sight, where it still loads, reads and draws. Pages run as in Chrome, sandboxed, and never
// reach this computer or the local network (src/web.ts checkUrl, for every request they make). With no main
// window (--no-window, or closed), the window out of sight is what comes up on the user's screen.
//
// A live page is a process of 100-300 MB: those nobody used for a while sleep (src/tabs.ts sleepers). A sleeping
// tab keeps its address, title and history, and loads again when it's shown or used.

import {
  app,
  BaseWindow,
  BrowserWindow,
  nativeImage,
  nativeTheme,
  session,
  shell,
  WebContentsView,
} from "electron";
import {
  address,
  type Browser,
  type BrowserPage,
  type BrowserPlace,
  type BrowserState,
  type ChatBrowser,
  clickScript,
  extract,
  type Numbered,
  STATE,
  type TabInfo,
  typeScript,
} from "../../src/browser.ts";
import { DRAFT, type Live, sleepers, type Tab, Tabs } from "../../src/tabs.ts";
import { checkUrl } from "../../src/web.ts";

const PARTITION = "persist:browser";
const WIDTH = 1280;
const HEIGHT = 900;
const TITLE = "Llama Chat's browser";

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

/** A tab's page while it's awake. */
interface Page {
  tab: Tab;
  view: WebContentsView;
  /** How many loads ended in it (or failed). */
  loads: number;
  used: number;
  /** The model's steps under way in it. */
  working: number;
  /** The tab a click in it just opened: what the model reads next. */
  opened: Tab | null;
  /** Being captured, in a window of its own. */
  away: boolean;
  /** Sites' own windows it opened ("Sign in with…"): they go with it. */
  popups: Set<BrowserWindow>;
}

export interface BrowserOptions {
  icon: string;
  /** Where the tabs are kept from one launch to the next. */
  file: string;
  /** The app's main window, where the panel goes (null with none). */
  main: () => BrowserWindow | null;
  /** No other window of the app is left: closing the browser's own window then quits, as closing the main one does. */
  alone: () => boolean;
  /** An answer is being written in the chat: its active tab stays awake between its steps. */
  answering: (chat: string) => boolean;
  /** The panel's state changed (the window redraws its bar and tabs). */
  changed: () => void;
}

export function browser(o: BrowserOptions): Browser {
  const ses = session.fromPartition(PARTITION);
  // no camera, microphone, location or notifications for the sites the model opens
  ses.setPermissionRequestHandler((_wc, permission, done) => done(permission === "fullscreen"));
  ses.webRequest.onBeforeRequest((details, done) => done({ cancel: !onTheWeb(details.url) }));

  const tabs = new Tabs(o.file);
  /** The pages awake, by tab. */
  const pages = new Map<Tab, Page>();
  /** Where a sleeping tab had been (this launch only; after a restart, its address alone). */
  const histories = new WeakMap<Tab, { entries: Electron.NavigationEntry[]; index: number }>();
  let host: BrowserWindow | null = null;
  /** The chat on screen, and the main window its page is in, while its panel is open. */
  let viewed = DRAFT;
  let panel: BrowserWindow | null = null;
  // kept when the panel closes: the window sends it only when it changes
  let place: BrowserPlace = null;
  let quitting = false;
  app.on("before-quit", () => {
    quitting = true;
    tabs.flush();
  });

  /** The page's own webContents while it's there: closing windows can end one at any moment. */
  const alive = (p: Page | undefined): p is Page => !!p && !p.view.webContents.isDestroyed();
  const pageOf = (tab: Tab | undefined): Page | undefined => {
    const p = tab && pages.get(tab);
    return alive(p) ? p : undefined;
  };

  /** The window out of sight, holding the pages that aren't in the panel. */
  const hostWindow = (): BrowserWindow => {
    if (host && !host.isDestroyed()) return host;
    const w = new BrowserWindow({
      width: WIDTH,
      height: HEIGHT,
      show: false,
      icon: o.icon,
      title: TITLE,
      autoHideMenuBar: true,
      backgroundColor: nativeTheme.shouldUseDarkColors ? "#1b1d21" : "#ffffff",
      webPreferences: {
        sandbox: true,
        contextIsolation: true,
        nodeIntegration: false,
        backgroundThrottling: false,
      },
    });
    w.on("resize", () => layout());
    // closed by the user: hidden, its pages kept for the model (gone with the app)
    w.on("close", (e) => {
      if (quitting) return;
      e.preventDefault();
      w.hide();
      // the last window the user had: the app goes, as when its own window closes
      if (o.alone()) app.quit();
    });
    host = w;
    return w;
  };

  /** Puts each live page where it belongs: the open chat's active one in the panel, the rest out of sight. */
  function layout() {
    if (quitting) return; // a window made now would keep the app from ending
    const win = o.main();
    const open = tabs.peek(viewed)?.open === true && !!win && !win.isDestroyed();
    if (panel !== (open ? win : null)) {
      if (panel && !panel.isDestroyed()) panel.removeListener("close", windowGoes);
      panel = open ? win : null;
      panel?.once("close", windowGoes);
    }
    const shown = panel ? tabs.active(viewed) : undefined;
    for (const p of pages.values()) {
      if (!alive(p) || p.away) continue;
      const parent = p.tab === shown ? panel! : hostWindow();
      if (!parent.contentView.children.includes(p.view)) parent.contentView.addChildView(p.view);
      if (p.tab !== shown) {
        const [width, height] = parent.getContentSize();
        p.view.setBounds({ x: 0, y: 0, width: width!, height: height! });
        p.view.setVisible(true);
        continue;
      }
      p.used = Date.now();
      const wc = p.view.webContents;
      // covered by a menu, or nothing opened in it yet: the window's own empty start shows
      if (!place || (!wc.getURL() && !wc.isLoading())) {
        p.view.setVisible(false);
        continue;
      }
      const z = panel!.webContents.getZoomFactor();
      p.view.setBounds({
        x: Math.round(place.x * z),
        y: Math.round(place.y * z),
        width: Math.max(1, Math.round(place.width * z)),
        height: Math.max(1, Math.round(place.height * z)),
      });
      p.view.setVisible(true);
    }
  }

  /** The main window goes: its page back out of sight, before it's destroyed with the window. */
  function windowGoes() {
    if (quitting) return; // the pages go with the app
    const p = pageOf(tabs.active(viewed));
    panel = null;
    place = null; // the next window says its own
    if (p) {
      const h = hostWindow();
      h.contentView.addChildView(p.view);
      const [width, height] = h.getContentSize();
      p.view.setBounds({ x: 0, y: 0, width: width!, height: height! });
      p.view.setVisible(true);
    }
  }

  /** Everything after a change: the pages placed, the window told. */
  const moved = () => {
    // the tab on screen is awake
    if (tabs.peek(viewed)?.open && o.main()) {
      const tab = tabs.active(viewed);
      if (tab?.url && !pageOf(tab)) wake(tab);
    }
    layout();
    o.changed();
  };

  /** A page may open another: a link for a new tab, or a site's own window. */
  const popups = (wc: Electron.WebContents, p: Page) => {
    wc.setWindowOpenHandler(({ url, disposition }) => {
      if (!web(url)) return { action: "deny" };
      const chat = tabs.chatOf(p.tab);
      const onScreen = !!panel && chat === viewed && tabs.active(viewed) === p.tab;
      // "Sign in with…": a window beside the chat on screen, its page talking to the one that opened it as it
      // expects. In a chat no one looks at, a tab: nothing comes up by itself.
      if (disposition === "new-window" && onScreen)
        return {
          action: "allow",
          overrideBrowserWindowOptions: { width: 520, height: 720, icon: o.icon, autoHideMenuBar: true },
        };
      const tab =
        chat === undefined || wc !== p.view.webContents
          ? null
          : tabs.add(chat, url, disposition !== "background-tab");
      // no room for one more tab, or a link in a site's own window: here
      if (!tab) void wc.loadURL(url).catch(() => {});
      else {
        if (disposition !== "background-tab") p.opened = tab;
        load(tab, url);
        moved();
      }
      return { action: "deny" };
    });
    wc.on("did-create-window", (w) => {
      p.popups.add(w);
      w.on("closed", () => p.popups.delete(w));
      popups(w.webContents, p);
    });
    wc.on("will-navigate", (e, url) => {
      if (!web(url)) e.preventDefault();
    });
  };

  /** A tab's page, made when it isn't there: nothing in it yet. */
  const pageFor = (tab: Tab): Page => {
    const there = pageOf(tab);
    if (there) return there;
    const view = new WebContentsView({
      webPreferences: {
        partition: PARTITION,
        sandbox: true,
        contextIsolation: true,
        nodeIntegration: false,
        // it reads and draws pages while no one looks at it
        backgroundThrottling: false,
      },
    });
    view.setBackgroundColor("#ffffff");
    const p: Page = {
      tab,
      view,
      loads: 0,
      used: Date.now(),
      working: 0,
      opened: null,
      away: false,
      popups: new Set(),
    };
    const wc = view.webContents;
    const now = () => {
      const url = wc.getURL();
      if (url) tabs.went(tab, url, wc.getTitle());
      const chat = tabs.chatOf(tab);
      if (chat !== viewed) return;
      // the first page: the panel's empty start gives way to it
      layout();
      o.changed();
    };
    wc.on("did-finish-load", () => p.loads++);
    wc.on("did-fail-load", (_e, _code, _desc, _url, mainFrame) => {
      if (mainFrame) p.loads++;
    });
    for (const ev of [
      "did-start-loading",
      "did-stop-loading",
      "did-navigate",
      "did-navigate-in-page",
    ] as const)
      wc.on(ev as "did-start-loading", now);
    wc.on("page-title-updated", (_e, title) => {
      if (host && !host.isDestroyed()) host.setTitle(title || TITLE);
      now();
    });
    // its process died (out of memory, a crash): asleep, and loaded again when it's used
    wc.on("render-process-gone", () => setImmediate(() => rest(p)));
    popups(wc, p);
    pages.set(tab, p);
    layout();
    tidySoon();
    return p;
  };

  const load = (tab: Tab, url: string) => {
    const p = pageFor(tab);
    p.used = Date.now();
    tabs.went(tab, url, tab.url === url ? tab.title : "");
    histories.delete(tab);
    void p.view.webContents.loadURL(url).catch(() => {}); // an error page is read as it is
    return p;
  };

  /** A sleeping tab loads again, with where it had been behind and ahead of it. */
  function wake(tab: Tab): Page {
    const there = pageOf(tab);
    if (there) return there;
    const history = histories.get(tab);
    histories.delete(tab);
    if (!history) return load(tab, tab.url);
    const p = pageFor(tab);
    void p.view.webContents.navigationHistory.restore(history).catch(() => {});
    return p;
  }

  /** Ends a tab's page; the tab stays. */
  function rest(p: Page) {
    if (pages.get(p.tab) !== p) return;
    pages.delete(p.tab);
    for (const w of p.popups) if (!w.isDestroyed()) w.destroy();
    if (!alive(p)) return;
    const wc = p.view.webContents;
    const entries = wc.navigationHistory.getAllEntries();
    if (entries.length) histories.set(p.tab, { entries, index: wc.navigationHistory.getActiveIndex() });
    for (const w of [host, panel])
      if (w && !w.isDestroyed() && w.contentView.children.includes(p.view))
        w.contentView.removeChildView(p.view);
    wc.close();
  }

  /** Puts pages to sleep (src/tabs.ts says which). */
  const tidy = () => {
    const now = Date.now();
    const live: (Live & { page: Page })[] = [];
    for (const p of pages.values()) {
      if (p.view.webContents.isDestroyed()) {
        pages.delete(p.tab);
        continue;
      }
      const chat = tabs.chatOf(p.tab);
      const wc = p.view.webContents;
      const active = chat !== undefined && tabs.active(chat) === p.tab;
      const onScreen = active && ((!!panel && chat === viewed) || (host?.isVisible() ?? false));
      live.push({
        page: p,
        used: p.used,
        busy:
          onScreen ||
          p.working > 0 ||
          p.popups.size > 0 ||
          (active && o.answering(chat)) ||
          wc.isLoading() ||
          wc.isCurrentlyAudible(),
      });
    }
    for (const s of sleepers(live, now)) rest(s.page);
  };
  let tidying: ReturnType<typeof setTimeout> | undefined;
  /** Once the new page had time to load: right away it would be the busy one of too many. */
  const tidySoon = () => {
    tidying ??= setTimeout(() => {
      tidying = undefined;
      tidy();
    }, 3000);
  };
  setInterval(tidy, 60_000).unref();

  /**
   * What a script gives in the page as it is now. Not webContents.executeJavaScript: with a page still loading,
   * it waits for the end of that, which a page full of ads may never reach. And a page left meanwhile, or stuck
   * in its own scripts, never answers: hence the limit.
   */
  const js = async <T>(p: Page, script: string, most = 10_000): Promise<T> => {
    let timer: ReturnType<typeof setTimeout> | undefined;
    const late = new Promise<never>((_, reject) => {
      timer = setTimeout(() => reject(new Error("the page doesn't answer")), most);
    });
    try {
      return (await Promise.race([p.view.webContents.mainFrame.executeJavaScript(script, true), late])) as T;
    } finally {
      clearTimeout(timer);
    }
  };

  /**
   * What the page shows. Through the DevTools protocol: capturePage() needs a window that was shown at least
   * once ("Current display surface not available for capture"), and most pages are in one that never is. There,
   * a page that doesn't move draws no frame to capture either, but moved to a window just made and resized by a
   * pixel it does, each time (tried on Wayland, 2026-12-22: resizing alone works once, raising it never).
   */
  const picture = async (p: Page): Promise<Electron.NativeImage> => {
    const onScreen = !!place && panel?.contentView.children.includes(p.view) && !panel.isMinimized();
    // in a window behind others it may not draw either
    if (onScreen) {
      const image = await capture(p, 2000).catch(() => null);
      if (image) return image;
    }
    if (!alive(p)) throw new Error("the tab was closed");
    const box = { ...p.view.getBounds(), x: 0, y: 0 };
    const studio = new BaseWindow({ width: box.width, height: box.height, show: false });
    p.away = true;
    studio.contentView.addChildView(p.view);
    p.view.setVisible(true);
    let by = 0;
    const nudge = setInterval(() => {
      if (alive(p)) p.view.setBounds({ ...box, height: box.height + (by = 1 - by) });
    }, 100);
    try {
      return await capture(p, 10_000);
    } finally {
      clearInterval(nudge);
      p.away = false;
      layout(); // back where it belongs, before its window goes
      studio.destroy();
    }
  };

  const capture = async (p: Page, within: number): Promise<Electron.NativeImage> => {
    const d = p.view.webContents.debugger;
    const attached = d.isAttached();
    if (!attached) d.attach("1.3");
    try {
      const shot = (await Promise.race([
        d.sendCommand("Page.captureScreenshot", { format: "jpeg", quality: 90 }),
        sleep(within).then(() => {
          throw new Error("the page didn't draw; try again");
        }),
      ])) as { data: string };
      const image = nativeImage.createFromBuffer(Buffer.from(shot.data, "base64"));
      if (image.isEmpty()) throw new Error("the page didn't draw; try again");
      return image;
    } finally {
      if (!attached && alive(p)) d.detach();
    }
  };

  /**
   * Waits for the page to load and its text to stop changing (scripts filling it in), and gives the page to
   * read: the tab a click opened, when it opened one. A browser check ("Just a moment…") usually passes by
   * itself within seconds; it gets longer to.
   */
  const settle = async (page: Page, before: number, navigation = true): Promise<Page> => {
    // a click may or may not navigate: give it a moment to start
    let p = page;
    let start = Date.now();
    for (;;) {
      const opened = pageOf(p.opened ?? undefined);
      p.opened = null;
      if (opened) {
        p = opened;
        before = 0;
        navigation = true;
        start = Date.now();
      }
      if (p.loads !== before || Date.now() - start > (navigation ? 20_000 : 1_500)) break;
      await sleep(200);
    }
    const end = Date.now() + 25_000;
    let last = -1;
    let steady = 0;
    // one still loading something (a picture, an ad) is read once its text hasn't changed for longer
    let needed = 2;
    while (steady < needed && Date.now() < end) {
      await sleep(600);
      if (!alive(p)) throw new Error("the tab was closed");
      let state: { r: string; n: number; c: boolean };
      try {
        state = JSON.parse(await js<string>(p, STATE, 3000)) as typeof state;
      } catch {
        steady = 0; // between two pages
        continue;
      }
      needed = state.r === "complete" ? 2 : 6;
      // a clock or a ticker may go on changing a little
      const still = Math.abs(state.n - last) <= state.n / 100;
      steady = state.r !== "loading" && state.n > 0 && still && !state.c ? steady + 1 : 0;
      last = state.n;
    }
    return p;
  };

  const list = (chat: string): TabInfo[] => {
    const c = tabs.peek(chat);
    return (c?.tabs ?? []).map((t) => ({
      id: t.id,
      url: t.url,
      title: t.title,
      active: t.id === c!.active,
      loading: pageOf(t)?.view.webContents.isLoading() ?? false,
    }));
  };

  const read = async (chat: string, p: Page): Promise<BrowserPage> => {
    const c = tabs.of(chat);
    // again when it was between two pages
    const script = extract(c.numbers.next);
    const r = await js<BrowserPage & Numbered>(p, script).catch(() => js<BrowserPage & Numbered>(p, script));
    c.numbers.take(r);
    tabs.save(); // the last number given
    const tab = c.tabs.length > 1 ? { tab: p.tab.id } : {};
    return { url: r.url, title: r.title, text: r.text, check: r.check, ...tab };
  };

  /** What follows a step of the model's in a page: waited for, the page kept awake meanwhile, then read. */
  const after = async (chat: string, p: Page, before: number, navigation: boolean): Promise<BrowserPage> => {
    p.working++;
    let at = p;
    try {
      at = await settle(p, before, navigation);
      return await read(chat, at);
    } finally {
      p.working--;
      p.used = at.used = Date.now();
    }
  };

  const active = (chat: string): Page => {
    const tab = tabs.active(chat);
    if (!tab?.url && !pageOf(tab)) throw new Error("no page is open: browse to one first");
    return wake(tab!);
  };

  /**
   * Opens [url] in the chat's active tab, or in a new one (its first, or asked for and there's room). Gives the
   * page, and how many loads it had before this one.
   */
  const openIn = (chat: string, url: string, newTab: boolean): [Page, number] => {
    const now = tabs.active(chat);
    const tab = (now && (!newTab || !now.url) ? now : tabs.add(chat)) ?? now!;
    const before = pageFor(tab).loads;
    const p = load(tab, url);
    p.opened = null;
    if (chat === viewed) moved();
    return [p, before];
  };

  /** The chat's live pages, the active one first: a [number] is one thing in all of them. */
  const live = (chat: string): Page[] => {
    const first = active(chat);
    const others = (tabs.peek(chat)?.tabs ?? []).map(pageOf).filter((p) => p !== undefined);
    return [first, ...others.filter((p) => p !== first)];
  };

  /** The tab the model just clicked or typed in is the active one, unless that opened another. */
  const used = (chat: string, p: Page) => {
    if (p.opened || tabs.active(chat) === p.tab) return;
    tabs.select(chat, p.tab.id);
    if (chat === viewed) moved();
  };

  const front = (w: BrowserWindow) => {
    if (w.isMinimized()) w.restore();
    w.show();
    w.focus();
  };

  const chatBrowser = (chat: string): ChatBrowser => ({
    open: async (url, newTab = false) => after(chat, ...openIn(chat, url, newTab), true),

    click: async (n) => {
      for (const p of live(chat)) {
        const before = p.loads;
        p.opened = null;
        // no answer, but another page: the click left before it could say
        if (!(await js<boolean>(p, clickScript(n)).catch(() => p.loads !== before))) continue;
        used(chat, p);
        return after(chat, p, before, false);
      }
      // a link from a page left behind: opened from where it goes
      const to = tabs.of(chat).numbers.link(n);
      if (!to || !web(to)) throw new Error(`there is no [${n}] on the page any more: read it again`);
      return after(chat, ...openIn(chat, to, false), true);
    },

    type: async (n, text, submit) => {
      for (const p of live(chat)) {
        const before = p.loads;
        p.opened = null;
        const typed = await js<boolean | string>(p, typeScript(n, text, submit)).catch(
          () => p.loads !== before,
        );
        if (typed === "not a field")
          throw new Error(`[${n}] isn't a field: type into one shown as [number: … field]`);
        if (!typed) continue;
        used(chat, p);
        return after(chat, p, before, false);
      }
      throw new Error(`there is no field [${n}] on the page any more: read it again`);
    },

    screenshot: async () => {
      const asleep = !pageOf(tabs.active(chat));
      const p = active(chat);
      p.working++;
      try {
        if (asleep) await settle(p, 0);
        await sleep(300);
        const image = await picture(p);
        const size = image.getSize();
        const small = size.width > 1024 ? image.resize({ width: 1024, quality: "good" }) : image;
        return `data:image/jpeg;base64,${small.toJPEG(80).toString("base64")}`;
      } finally {
        p.working--;
        p.used = Date.now();
      }
    },

    show: (url) => {
      const c = tabs.of(chat);
      c.dismissed = false;
      if (url && web(url)) {
        const has = c.tabs.find((t) => (pageOf(t)?.view.webContents.getURL() ?? t.url) === url);
        if (has) tabs.select(chat, has.id);
        else openIn(chat, url, true);
      }
      c.open = true;
      moved();
      const win = o.main();
      // a chat no one looks at waits until it's opened
      if (win) return void (chat === viewed && front(win));
      const p = pageOf(tabs.active(chat));
      const h = hostWindow();
      if (p) h.contentView.addChildView(p.view); // over the others
      front(h);
    },

    follow: () => {
      const c = tabs.of(chat);
      if (c.dismissed || c.open) return;
      c.open = true;
      if (chat === viewed) moved();
    },

    tabs: () => list(chat),

    select: async (id) => {
      const tab = tabs.select(chat, id);
      if (!tab) throw new Error(`there is no tab ${id}`);
      if (!tab.url) throw new Error(`tab ${id} is empty: browse to a page`);
      const asleep = !pageOf(tab);
      const p = wake(tab);
      if (chat === viewed) moved();
      // one that slept loads first; one awake is read as it is
      return after(chat, p, asleep ? 0 : p.loads - 1, true);
    },

    close: (id) => closeTab(chat, id),
  });

  const closeTab = (chat: string, id: number) => {
    const tab = tabs.close(chat, id);
    const p = tab && pages.get(tab);
    if (p) rest(p);
    if (chat === viewed) moved();
  };

  /** Each chat's, the same one each time: what it read is remembered by it (src/browser.ts remember). */
  const made = new Map<string, ChatBrowser>();
  const wcInView = () => pageOf(tabs.active(viewed))?.view.webContents;

  return {
    of(chat) {
      let b = made.get(chat);
      if (!b) made.set(chat, (b = chatBrowser(chat)));
      return b;
    },

    view(chat) {
      viewed = chat;
      moved();
      tidySoon();
    },

    turn(chat) {
      const c = tabs.peek(chat);
      if (c) c.dismissed = false;
    },

    adopt(chat) {
      tabs.adopt(chat);
      if (viewed === DRAFT) viewed = chat;
      moved();
    },

    forget(chat) {
      made.delete(chat);
      for (const tab of tabs.forget(chat)) {
        const p = pages.get(tab);
        if (p) rest(p);
      }
      if (chat === viewed) moved();
    },

    chats: () => tabs.chats(),

    state(): BrowserState {
      const wc = wcInView();
      const tab = tabs.active(viewed);
      return {
        chat: viewed,
        tabs: list(viewed),
        open: panel !== null,
        url: wc?.getURL() || tab?.url || "",
        title: wc?.getTitle() || tab?.title || "",
        back: wc?.navigationHistory.canGoBack() ?? false,
        forward: wc?.navigationHistory.canGoForward() ?? false,
        loading: wc?.isLoading() ?? false,
      };
    },

    place(at) {
      place = at;
      layout();
    },

    close() {
      const c = tabs.of(viewed);
      c.open = false;
      c.dismissed = true;
      moved();
    },

    go(input) {
      const url = address(input);
      if (url && web(url)) openIn(viewed, url, false);
    },

    back() {
      wcInView()?.navigationHistory.goBack();
    },

    forward() {
      wcInView()?.navigationHistory.goForward();
    },

    reload() {
      wcInView()?.reload();
    },

    external() {
      const url = wcInView()?.getURL() ?? "";
      if (/^https?:\/\//i.test(url)) void shell.openExternal(url);
    },

    newTab() {
      // one empty tab at a time is enough
      const empty = tabs.peek(viewed)?.tabs.find((t) => !t.url);
      if (empty) tabs.select(viewed, empty.id);
      else tabs.add(viewed);
      tabs.of(viewed).open = true;
      moved();
    },

    pickTab(id) {
      tabs.select(viewed, id);
      moved();
    },

    closeTab: (id) => closeTab(viewed, id),
  };
}
