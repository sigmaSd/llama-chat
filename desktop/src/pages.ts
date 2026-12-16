// The model's pages, served to their own windows (shell/electron/pages.ts) the way Android's WebView serves them
// (Files.kt serve, Artifacts.kt serve): a file of the storage, or of an artifact's version, by its path; an HTML
// page gets `window.llamachat` first (SHIM), so a page made on the phone runs here as it is. The shim calls the
// app on the page's own origin (`/__llamachat/<call>`), answered by Core.pageCall: the files (read, write, list
// and remove answer at once, as Android's do, through a synchronous request), ask (the model answers for the
// page), tool (the model's tools that need no one's OK), and notify.

import { statSync } from "node:fs";
import { extname, join, normalize, sep } from "node:path";

/** Where the shim's calls go, on the page's own origin. */
export const BRIDGE = "/__llamachat/";

/**
 * `window.llamachat` for the model's pages: read/write/list/remove synchronous and with Android's return values
 * (read: the text or null; write and remove: true or false; list: a JSON string), ask and tool as Promises.
 * Waking a page on a schedule and a page's own reminders are Android's alone: they say so.
 */
const SHIM = `(function(){if(window.llamachat)return;
var B=${JSON.stringify(BRIDGE)};
var now=function(op,body){try{var x=new XMLHttpRequest();x.open('POST',B+op,false);x.send(JSON.stringify(body));var j=JSON.parse(x.responseText);return j.error?null:j.result}catch(_){return null}};
var later=function(op,body){return fetch(B+op,{method:'POST',body:JSON.stringify(body)}).then(function(r){return r.json()}).then(function(j){if(j.error)throw new Error(j.error);return j.result})};
var no=function(){return Promise.reject(new Error('Only on the phone: a page can be woken on a schedule only in the Android app'))};
window.llamachat={read:function(p){return now('read',{path:String(p)})},
write:function(p,t){return now('write',{path:String(p),text:String(t)})===true},
list:function(){return now('list',{})||'[]'},remove:function(p){return now('remove',{path:String(p)})===true},
ask:function(prompt,o){o=o||{};return later('ask',{prompt:String(prompt),system:String(o.system||'')})},
tool:function(name,args){return later('tool',{name:String(name),arguments:JSON.stringify(args||{})})},
notify:function(title,text){return now('notify',{title:String(title==null?'':title),text:String(text==null?'':text)})===true},
hidden:false,onWake:function(){},
wake:{daily:no,weekly:no,status:function(){return null}},
reminders:{list:function(){return []},replace:no}};
if(window.Notification&&Notification.permission!=='granted'){var N=function(title,o){o=o||{};window.llamachat.notify(title,o.body||'')};
N.permission='granted';N.requestPermission=function(cb){if(cb)cb('granted');return Promise.resolve('granted')};window.Notification=N}})();`;

/** The page with the shim first: after <head> (or <html>, or the doctype: a script before it would mean quirks mode). */
export function withShim(html: string): string {
  const m = /<head\b[^>]*>|<html\b[^>]*>|<!doctype[^>]*>/i.exec(html);
  const at = m ? m.index + m[0].length : 0;
  return `${html.slice(0, at)}<script>${SHIM}</script>${html.slice(at)}`;
}

const TYPES: Record<string, string> = {
  ".html": "text/html",
  ".htm": "text/html",
  ".js": "text/javascript",
  ".mjs": "text/javascript",
  ".css": "text/css",
  ".json": "application/json",
  ".svg": "image/svg+xml",
  ".png": "image/png",
  ".jpg": "image/jpeg",
  ".jpeg": "image/jpeg",
  ".gif": "image/gif",
  ".webp": "image/webp",
  ".ico": "image/x-icon",
  ".mp3": "audio/mpeg",
  ".wav": "audio/wav",
  ".ogg": "audio/ogg",
  ".mp4": "video/mp4",
  ".webm": "video/webm",
  ".woff2": "font/woff2",
  ".woff": "font/woff",
  ".ttf": "font/ttf",
  ".wasm": "application/wasm",
  ".md": "text/plain",
  ".txt": "text/plain",
  ".csv": "text/plain",
};

export function mime(path: string): string {
  return TYPES[extname(path).toLowerCase()] ?? "application/octet-stream";
}

/** The file an address's path stands for inside [root] (a folder: its index.html), or null outside it or missing. */
export function resolve(root: string, urlPath: string): string | null {
  let rel: string;
  try {
    rel = decodeURIComponent(urlPath.split(/[?#]/)[0]).replace(/^\/+/, "");
  } catch {
    return null;
  }
  const full = normalize(join(root, rel));
  if (full !== root && !full.startsWith(root.endsWith(sep) ? root : root + sep)) return null;
  const s = statSync(full, { throwIfNoEntry: false });
  if (s?.isDirectory()) {
    const index = join(full, "index.html");
    return statSync(index, { throwIfNoEntry: false })?.isFile() ? index : null;
  }
  return s?.isFile() ? full : null;
}
