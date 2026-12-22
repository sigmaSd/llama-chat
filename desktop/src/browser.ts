// The model's own browser, as the Android app has it (Browser.kt): pages out of sight whose scripts run, so it
// reads what plain fetching can't (pages built by scripts, sites behind a browser check). Its links, buttons
// and fields get [numbers] in the text it gives, for browser_click and browser_type. One browser for the whole
// app (the same sign-ins everywhere), each chat with tabs of its own in it (src/tabs.ts). The pages themselves
// are the shell's (shell/electron/browser.ts); what's here has no Electron in it: the script that reads a page,
// and the page as the model reads it.

/** A page read in the browser. `check`: a site's check for a human is still up. */
export interface BrowserPage {
  url: string;
  title: string;
  text: string;
  check: boolean;
  /** Its tab, when the chat has more than one. */
  tab?: number;
}

/** A chat's tab, as the model and the panel's strip list it. */
export interface TabInfo {
  id: number;
  url: string;
  title: string;
  active: boolean;
  loading: boolean;
}

/** The browser panel, as the window draws it: beside the chat, on the right. */
export interface BrowserState {
  /** The chat it's about ("" the new one), and its tabs. */
  chat: string;
  tabs: TabInfo[];
  /** The panel is open. */
  open: boolean;
  url: string;
  title: string;
  back: boolean;
  forward: boolean;
  loading: boolean;
}

/** Where the window has room for the page, in its CSS pixels; null while something covers it (a menu, a sheet). */
export type BrowserPlace = { x: number; y: number; width: number; height: number } | null;

/** What the tools use: the browser, as one chat has it (its own tabs). */
export interface ChatBrowser {
  /** Opens a page in the active tab, or in a new one, and reads it once it settles. */
  open: (url: string, newTab?: boolean) => Promise<BrowserPage>;
  /** Clicks a numbered link or button, in whichever tab has it, and reads what follows (a tab it opened too). */
  click: (n: number) => Promise<BrowserPage>;
  /** Types into a numbered field (Enter after it with submit), and reads what follows. */
  type: (n: number, text: string, submit: boolean) => Promise<BrowserPage>;
  /** The visible part of the active tab, as a JPEG data URL. */
  screenshot: () => Promise<string>;
  /** Opens the chat's panel (a step's card, a site's check), at [url] when given: the tab that has it, else a new one. */
  show: (url?: string) => void;
  /** The panel comes up beside the chat while the model uses the browser, unless the user just closed it. */
  follow?: () => void;
  tabs: () => TabInfo[];
  /** Makes a tab the active one and reads it. */
  select: (tab: number) => Promise<BrowserPage>;
  close: (tab: number) => void;
}

/** What the shell's browser does (absent in tests and the browser mode): each chat's, and the window's panel. */
export interface Browser {
  of: (chat: string) => ChatBrowser;
  /** The chat the window shows ("" the new one): the panel is that chat's. */
  view?: (chat: string) => void;
  /** The user sent a message in the chat: its panel may come up by itself again. */
  turn?: (chat: string) => void;
  /** The new chat has its id now: what was open in it is the chat's. */
  adopt?: (chat: string) => void;
  /** The chat was deleted: its tabs go. */
  forget?: (chat: string) => void;
  /** The chats with tabs (to forget those deleted meanwhile). */
  chats?: () => string[];
  /** For the window's panel: its state, where the page goes, and its buttons; all about the chat in view. */
  state?: () => BrowserState;
  place?: (at: BrowserPlace) => void;
  close?: () => void;
  go?: (input: string) => void;
  back?: () => void;
  forward?: () => void;
  reload?: () => void;
  /** The page the panel shows, in the user's own browser. */
  external?: () => void;
  newTab?: () => void;
  pickTab?: (tab: number) => void;
  closeTab?: (tab: number) => void;
}

/** What the user typed in the panel's address bar: an address opens, anything else is searched. */
export function address(input: string): string | null {
  const t = input.trim();
  if (!t) return null;
  if (/^[a-z][a-z0-9+.-]*:\/\//i.test(t)) return t;
  if (!t.includes(" ") && /^[^/]+\.[a-z]{2,}(:\d+)?(\/.*)?$/i.test(t)) return `https://${t}`;
  return `https://duckduckgo.com/?q=${encodeURIComponent(t)}`;
}

/** A site's check for a human, by the title it shows meanwhile. */
export const CHECK =
  /just a moment|attention required|verify you are human|checking your browser|un instant/i;

/** The model's reading of a check that didn't pass by itself: the window is up for the user to pass it. */
export const CHECK_NOTE =
  "The site shows a check for a human that didn't pass by itself. It's open in the browser beside the chat now: tell the user to pass the check there, then ask you again.";

/** As unattended (a scheduled task): no one is there to pass it. */
export const CHECK_NOTE_UNATTENDED =
  "The site shows a check for a human that didn't pass by itself, and no one is here to pass it: use another source.";

const PART = 12_000;

/** What the page script gives besides the page: the last number used, and each numbered element. */
export interface Numbered {
  last: number;
  els: { n: number; k: string; l: string; h: string }[];
}

/**
 * The [numbers] of every page a chat read, in all its tabs, counted on from one page to the next, and where each
 * link goes: browser_click opens a link's number from a page it has left (the feed's posts, from a post).
 */
export class Numbers {
  next = 0;
  #links = new Map<number, string>();

  take(read: Numbered) {
    this.next = Math.max(this.next, read.last);
    for (const e of read.els) {
      if (!e.h) continue;
      this.#links.delete(e.n);
      this.#links.set(e.n, e.h);
    }
    while (this.#links.size > 5000) this.#links.delete(this.#links.keys().next().value!);
  }

  /** Where the link numbered n goes, on whichever page it was. */
  link(n: number): string | undefined {
    return this.#links.get(n);
  }
}

/**
 * Pages read in the browser, by address: read_page reads on from them rather than fetching them again. Each
 * chat's apart (its browser): the [numbers] in them are the chat's own.
 */
const pages = new WeakMap<ChatBrowser, Map<string, { page: BrowserPage; at: number }>>();

/** How long a page read stands for itself when it's asked for from the start: past it, it's read again. */
export const FRESH = 3 * 60_000;

export function remember(by: ChatBrowser, page: BrowserPage, now = Date.now()) {
  const kept = pages.get(by) ?? new Map<string, { page: BrowserPage; at: number }>();
  pages.set(by, kept);
  kept.delete(page.url);
  kept.set(page.url, { page, at: now });
  while (kept.size > 20) kept.delete(kept.keys().next().value!);
}

/**
 * The page at [url] as the chat's browser read it: whenever it was, for reading on from [offset] (its parts stay
 * parts of one text), else only just now (a news site asked for again tomorrow is read again).
 */
export function remembered(
  by: ChatBrowser,
  url: string,
  offset = 0,
  now = Date.now(),
): BrowserPage | undefined {
  const kept = pages.get(by)?.get(url);
  return kept && (offset > 0 || now - kept.at < FRESH) ? kept.page : undefined;
}

/** One part of a page for the model, ending at a line break when one is near, with how to read on. */
export function part(page: BrowserPage, offset: number): string {
  const text = page.text;
  const from = Math.max(0, Math.min(offset, text.length));
  let to = Math.min(from + PART, text.length);
  if (to < text.length) {
    const nl = text.lastIndexOf("\n", to);
    if (nl > from + (PART * 2) / 3) to = nl;
  }
  const more =
    to < text.length
      ? `\n\n[Characters ${from}-${to} of ${text.length}. To read on: read_page with offset ${to}.]`
      : from > 0
        ? "\n\n[End of the page.]"
        : "";
  return (
    `Title: ${page.title}\nAddress: ${page.url}\n${page.tab ? `Tab: ${page.tab} (browser_tabs lists the others)\n` : ""}(In the browser: browser_click and browser_type take the [numbers].)\n\n` +
    (text.slice(from, to) || "(The page shows no text.)") +
    more
  );
}

/** The page's state while it settles: loaded, how much text, a check up. */
export const STATE = `JSON.stringify({r:document.readyState,n:(document.body&&document.body.innerText||'').length,c:${CHECK}.test(document.title)})`;

/** Clicks the element numbered n: false when it's gone. */
export const clickScript = (n: number) =>
  `(function(){var e=document.querySelector('[data-llama="${n}"]');if(!e)return false;e.scrollIntoView({block:'center'});e.click();return true})()`;

/** Types into the field numbered n, as a person would (the frameworks see input and change), then Enter. */
export const typeScript = (n: number, text: string, submit: boolean) => `(function(){
var e=document.querySelector('[data-llama="${n}"]');if(!e)return false;
if(!/^(INPUT|TEXTAREA)$/.test(e.tagName))return 'not a field';
e.focus();
var proto=e.tagName==='TEXTAREA'?HTMLTextAreaElement.prototype:HTMLInputElement.prototype;
var set=Object.getOwnPropertyDescriptor(proto,'value');if(set&&set.set)set.set.call(e,${JSON.stringify(text)});else e.value=${JSON.stringify(text)};
e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}));
if(${submit}){
var k={key:'Enter',code:'Enter',keyCode:13,which:13,bubbles:true};
e.dispatchEvent(new KeyboardEvent('keydown',k));e.dispatchEvent(new KeyboardEvent('keypress',k));e.dispatchEvent(new KeyboardEvent('keyup',k));
if(e.form){if(e.form.requestSubmit)e.form.requestSubmit();else e.form.submit();}
}
return true})()`;

/**
 * The page as text for the model: the main content when it has some (the biggest `<main>`, else the biggest
 * `<article>`: a feed's first article is one post), else the page
 * without its menus, header, footer and blocks that are nearly all links. Links, buttons and fields get
 * [numbers]; in the left-out parts only the fields do (a shop's search box sits in its header). Android's.
 * The numbers count on from [base], through every page read: an element keeps its number when the page is
 * read again, and a link's number still opens it once the browser has left its page (Numbers).
 */
export const extract = (base: number) => `(function(){
var SKIP='script,style,noscript,svg,template,iframe,canvas';
var CHROME='nav,header,footer,aside,[role=navigation],[role=banner],[role=contentinfo],[role=menu],[role=menubar],[aria-hidden=true],dialog:not([open])';
var n=${base},out=[],els=[];
function vis(e){var s=getComputedStyle(e);if(s.display==='none'||s.visibility==='hidden')return false;var r=e.getBoundingClientRect();return r.width>0||r.height>0||s.display==='contents'}
function dense(e){if(e.querySelector('main,[role=main]'))return false;var t=(e.innerText||'').length;if(t<300)return false;var a=e.querySelectorAll('a'),l=0;if(a.length<15)return false;a.forEach(function(x){l+=(x.innerText||'').length});return l/t>0.75}
function label(e){return((e.innerText||e.value||e.getAttribute('aria-label')||e.title||e.placeholder||e.alt||'')+'').replace(/\\s+/g,' ').trim().slice(0,80)}
function where(h){try{var u=new URL(h),p=decodeURIComponent(u.pathname+u.search);if(p.length>70)p=p.slice(0,40)+'…'+p.slice(-28);return(u.host===location.host?'':u.host)+p}catch(e){return h.slice(0,70)}}
function number(c,kind){var k=+c.getAttribute('data-llama');if(!k){k=++n;c.setAttribute('data-llama',k)}els.push({n:k,k:kind,l:label(c),h:c.tagName==='A'?c.href:''});return k}
function field(c){var t=c.tagName==='SELECT'?'choice':c.tagName==='TEXTAREA'?'text box':(c.type||'text')+' field';
 if(c.type==='submit'||c.type==='button'){out.push(' ['+number(c,'button')+': '+label(c)+'] ');return}
 var k=number(c,'field');var d=c.placeholder||c.getAttribute('aria-label')||c.name||'';
 var v=c.tagName==='SELECT'?(c.options[c.selectedIndex]||{}).text:(c.type==='checkbox'||c.type==='radio')?(c.checked?'ticked':'not ticked'):c.value;
 out.push(' ['+k+': '+t+(d?' “'+d+'”':'')+(v?' = '+v:'')+'] ')}
function biggest(sel){var b=null,m=0;document.querySelectorAll(sel).forEach(function(e){var l=(e.innerText||'').trim().length;if(l>m){m=l;b=e}});return m>400?b:null}
var root=biggest('main,[role=main]')||biggest('article')||document.body;
function walk(e,chrome){
 for(var c=e.firstChild;c;c=c.nextSibling){
  if(c.nodeType===3){if(!chrome){var t=c.textContent.replace(/\\s+/g,' ');if(t.trim())out.push(t)}continue}
  if(c.nodeType!==1||c.matches(SKIP)||!vis(c))continue;
  var tag=c.tagName;
  if(/^(INPUT|SELECT|TEXTAREA)$/.test(tag)){if(c.type!=='hidden')field(c);continue}
  var ch=chrome||(root===document.body&&(c.matches(CHROME)||dense(c)));
  if(ch){walk(c,true);continue}
  var block=/^(P|DIV|LI|H[1-6]|TR|SECTION|ARTICLE|UL|OL|TABLE|BR|DD|DT|FORM|FIGURE|BLOCKQUOTE|PRE)$/.test(tag);
  if(block)out.push('\\n');
  if(/^H[1-6]$/.test(tag))out.push('#'.repeat(+tag[1])+' ');
  if(tag==='IMG'&&c.alt)out.push('[image: '+c.alt.trim()+'] ');
  if(tag==='A'&&c.href&&/^https?:/.test(c.href)){var k=number(c,'link');out.push('['+k+((c.innerText||'').trim()?'':': '+(c.getAttribute('aria-label')||where(c.href)))+'] ')}
  else if(tag==='BUTTON'||c.getAttribute('role')==='button'){
   if(!(c.innerText||'').trim()){var l=label(c);if(l)out.push(' ['+number(c,'button')+': '+l+'] ');continue}
   out.push('['+number(c,'button')+': ');walk(c,false);out.push('] ');continue}
  walk(c,false);
  if(block)out.push('\\n');
  if(tag==='TD'||tag==='TH')out.push(' | ');
 }
}
if(root!==document.body){
 document.querySelectorAll('input,select,textarea').forEach(function(c){
  if(root.contains(c)||c.type==='hidden'||c.type==='submit'||c.type==='button'||!vis(c))return;
  field(c);out.push('\\n');
 });
 out.push('\\n');
}
walk(root,false);
var text=out.join('').replace(/[ \\t\\u00a0]+/g,' ').replace(/ *\\n */g,'\\n').replace(/\\n{3,}/g,'\\n\\n').trim();
return {url:location.href,title:document.title,text:text,check:${CHECK}.test(document.title),last:n,els:els};
})()`;
