// Reading what the user attaches (the + button, a drop on the composer, a pasted image) into what the core
// takes (src/attach.ts): images scaled to 1280 px as JPEG data URLs, as on Android; PDFs' text with pdf.js
// (loaded only when a PDF comes), or their first pages as images when they have no text; any other file whose
// bytes read as text.

import type { Attached, Doc } from "../../src/attach.ts";

const MAX_SIDE = 1280;
const MAX_DOC = 60_000;
const MAX_PDF_IMAGES = 4;
const MAX_FILE = 20 << 20;

function jpeg(canvas: HTMLCanvasElement) {
  return canvas.toDataURL("image/jpeg", 0.85);
}

/** A canvas of [w]×[h] scaled to fit MAX_SIDE, on white (a transparent PNG would turn black in a JPEG). */
function canvasFor(w: number, h: number) {
  const scale = Math.min(1, MAX_SIDE / Math.max(w, h));
  const c = document.createElement("canvas");
  c.width = Math.max(1, Math.round(w * scale));
  c.height = Math.max(1, Math.round(h * scale));
  const g = c.getContext("2d")!;
  g.fillStyle = "#fff";
  g.fillRect(0, 0, c.width, c.height);
  return { c, g };
}

async function image(file: Blob): Promise<string> {
  const bitmap = await createImageBitmap(file).catch(() => {
    throw new Error("That image can't be read");
  });
  const { c, g } = canvasFor(bitmap.width, bitmap.height);
  g.drawImage(bitmap, 0, 0, c.width, c.height);
  bitmap.close();
  return jpeg(c);
}

async function pdf(file: File): Promise<Doc> {
  const pdfjs = await import("pdfjs-dist");
  const worker = (await import("pdfjs-dist/build/pdf.worker.min.mjs?url")).default;
  pdfjs.GlobalWorkerOptions.workerSrc = worker;
  const task = pdfjs.getDocument({ data: new Uint8Array(await file.arrayBuffer()) });
  const doc = await task.promise;
  try {
    let text = "";
    for (let i = 1; i <= doc.numPages && text.length < MAX_DOC; i++) {
      const page = await doc.getPage(i);
      const content = await page.getTextContent();
      const t = content.items
        .map((it) => ("str" in it ? it.str + (it.hasEOL ? "\n" : "") : ""))
        .join("")
        .trim();
      if (t) text += `[page ${i}]\n${t}\n\n`;
    }
    if (text.trim())
      return { name: file.name, text: text.slice(0, MAX_DOC), pages: [], pageCount: doc.numPages };
    // no text layer (a scan): the model reads the first pages
    const pages: string[] = [];
    for (let i = 1; i <= Math.min(doc.numPages, MAX_PDF_IMAGES); i++) {
      const page = await doc.getPage(i);
      const base = page.getViewport({ scale: 1 });
      const { c } = canvasFor(base.width, base.height);
      const viewport = page.getViewport({ scale: c.width / base.width });
      await page.render({ canvas: c, viewport, background: "#fff" }).promise;
      pages.push(jpeg(c));
    }
    return { name: file.name, text: "", pages, pageCount: doc.numPages };
  } finally {
    void task.destroy();
  }
}

/** The file's text, or null when it isn't text (a NUL byte, or not UTF-8). */
async function text(file: File): Promise<string | null> {
  const bytes = new Uint8Array(await file.slice(0, MAX_DOC * 4).arrayBuffer());
  if (bytes.includes(0)) return null;
  try {
    return new TextDecoder("utf-8", { fatal: true }).decode(bytes).slice(0, MAX_DOC);
  } catch {
    return null;
  }
}

/** Adds [file] to [into]; throws a message for the user when it can't be. */
export async function add(into: Attached, file: File) {
  if (file.size > MAX_FILE && !file.type.startsWith("image/"))
    throw new Error(`${file.name} is too big (20 MB at most)`);
  if (file.type.startsWith("image/")) return void into.images.push(await image(file));
  if (file.type === "application/pdf" || /\.pdf$/i.test(file.name))
    return void into.docs.push(
      await pdf(file).catch(() => Promise.reject(new Error(`${file.name} can't be read`))),
    );
  const t = await text(file);
  if (t === null) throw new Error(`${file.name} isn't an image, a PDF or text`);
  into.files.push({ name: file.name, text: t });
}

/** What's attached, one entry each, for the composer's row (and removing one). */
export function entries(a: Attached): { label: string; image?: string; remove: () => void }[] {
  return [
    ...a.images.map((url, i) => ({ label: "Image", image: url, remove: () => void a.images.splice(i, 1) })),
    ...a.docs.map((d, i) => ({ label: d.name, remove: () => void a.docs.splice(i, 1) })),
    ...a.files.map((f, i) => ({ label: f.name, remove: () => void a.files.splice(i, 1) })),
  ];
}
