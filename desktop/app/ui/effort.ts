// The effort menu beside the model picker in the top bar: a chip saying the picked model's effort ("Effort
// High"), opening a short menu with only the levels that model takes, the one in use checked. It is always the
// picked model's (never a model the mouse passes over in the picker), hidden when the model has none, and
// remembered per model by the core. Reached with Tab; Enter, Space or Down opens it, Up and Down move, Enter or
// Space picks, Esc closes. main.ts gives it the efforts and hears the choice.

import { effortName } from "../../src/picker.ts";

/** The picked model's efforts: the levels it takes, the one picked ("" its own), and why they can't be changed now (Thinking off). */
export interface Efforts {
  levels: string[];
  current: string;
  locked: string | null;
}

const chevron = '<svg viewBox="0 0 24 24" class="chevron"><path d="m6 9 6 6 6-6"/></svg>';
const check = '<svg viewBox="0 0 24 24" class="check"><path d="M5 12.5 10 17.5 19 7"/></svg>';

export class EffortMenu {
  #chip: HTMLButtonElement;
  #menu: HTMLDivElement;
  #efforts: Efforts | null = null;
  #onPick: (effort: string) => void;

  constructor(chip: HTMLButtonElement, onPick: (effort: string) => void) {
    this.#chip = chip;
    this.#onPick = onPick;
    this.#menu = document.createElement("div");
    this.#menu.id = "effort-menu";
    this.#menu.setAttribute("role", "menu");
    this.#menu.hidden = true;
    document.body.append(this.#menu);
    chip.setAttribute("aria-haspopup", "menu");
    chip.onclick = () => (this.#menu.hidden ? this.open() : this.close());
    chip.onkeydown = (e) => {
      if (this.#menu.hidden && (e.key === "ArrowDown" || e.key === "ArrowUp")) {
        e.preventDefault();
        this.open();
      }
    };
    this.#menu.onkeydown = (e) => this.#key(e);
    document.addEventListener("mousedown", (e) => {
      const t = e.target as Node;
      if (!this.#menu.hidden && !this.#menu.contains(t) && !chip.contains(t)) this.close();
    });
    window.addEventListener("resize", () => this.close());
    window.addEventListener("blur", () => this.close());
  }

  /** The picked model's efforts; null or no levels: the chip is hidden. */
  update(efforts: Efforts | null) {
    this.#efforts = efforts;
    const shown = Boolean(efforts?.levels.length);
    this.#chip.hidden = !shown;
    if (!shown) return this.close();
    const e = efforts!;
    const value = e.locked ? "Off" : effortName(e.current);
    this.#chip.innerHTML = `<span class="label">Effort</span><span class="value"></span>${chevron}`;
    this.#chip.querySelector(".value")!.textContent = value;
    this.#chip.classList.toggle("set", Boolean(e.current) && !e.locked);
    this.#chip.title = e.locked
      ? `${e.locked}: turn it on to choose how hard the model thinks`
      : "How hard the model thinks before it answers";
    if (!this.#menu.hidden) this.#render();
  }

  open() {
    if (!this.#efforts?.levels.length) return;
    this.#render();
    this.#menu.hidden = false;
    this.#chip.setAttribute("aria-expanded", "true");
    const r = this.#chip.getBoundingClientRect();
    const width = this.#menu.offsetWidth;
    this.#menu.style.top = `${r.bottom + 6}px`;
    this.#menu.style.left = `${Math.max(8, Math.min(r.right - width, window.innerWidth - width - 8))}px`;
    (this.#menu.querySelector<HTMLElement>("[aria-checked=true]") ?? this.#items()[0])?.focus();
  }

  close() {
    if (this.#menu.hidden) return;
    const inside = this.#menu.contains(document.activeElement);
    this.#menu.hidden = true;
    this.#chip.setAttribute("aria-expanded", "false");
    if (inside) this.#chip.focus();
  }

  #items() {
    return [...this.#menu.querySelectorAll<HTMLButtonElement>("button:not(:disabled)")];
  }

  #key(e: KeyboardEvent) {
    const items = this.#items();
    const at = items.indexOf(document.activeElement as HTMLButtonElement);
    if (e.key === "ArrowDown") items[Math.min(items.length - 1, at + 1)]?.focus();
    else if (e.key === "ArrowUp") items[Math.max(0, at - 1)]?.focus();
    else if (e.key === "Home") items[0]?.focus();
    else if (e.key === "End") items.at(-1)?.focus();
    else if (e.key === "Escape" || e.key === "Tab") {
      if (e.key === "Tab") return this.close();
      this.close();
    } else return;
    e.preventDefault();
    e.stopPropagation();
  }

  #render() {
    const e = this.#efforts;
    if (!e) return;
    const out: HTMLElement[] = [];
    if (e.locked) {
      const note = document.createElement("div");
      note.className = "effort-note";
      note.textContent = `${e.locked}: turn it on to choose.`;
      out.push(note);
    }
    for (const level of ["", ...e.levels]) {
      const b = document.createElement("button");
      b.type = "button";
      b.setAttribute("role", "menuitemradio");
      const on = level === e.current && !e.locked;
      b.setAttribute("aria-checked", String(on));
      b.disabled = Boolean(e.locked);
      b.innerHTML = check;
      const name = document.createElement("span");
      name.textContent = level ? effortName(level) : "Default";
      b.append(name);
      if (!level) {
        const hint = document.createElement("span");
        hint.className = "hint";
        hint.textContent = "the model's own";
        b.append(hint);
      }
      b.onclick = () => {
        this.close();
        this.#chip.focus();
        if (level !== e.current) this.#onPick(level);
      };
      out.push(b);
    }
    this.#menu.replaceChildren(...out);
  }
}
