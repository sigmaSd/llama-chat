// The Thinking menu beside the model picker in the top bar, the window's one thinking control: a chip saying
// how the picked model thinks ("Thinking High", "Thinking Off"), opening a short menu of only what that model
// really does (src/thinking.ts: Default, its levels, Off where it can stop thinking; or On and Off), the one in
// use checked. It is always the picked model's (never a model the mouse passes over in the picker), hidden when
// there is nothing to choose, and remembered per model by the core. Reached with Tab; Enter, Space or Down opens
// it, Up and Down move, Enter or Space picks, Esc closes. main.ts gives it the choices and hears the pick.

import { effortName } from "../../src/picker.ts";

/** The picked model's choices (src/thinking.ts choices), the one in use, and whether they are only On and Off. */
export interface Efforts {
  options: string[];
  current: string;
  onOff: boolean;
}

/** A choice as the menu names it. */
export const nameOf = (o: string, onOff: boolean) =>
  o === "" ? (onOff ? "On" : "Default") : o === "off" ? "Off" : effortName(o);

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

  /** The picked model's choices; null or none: the chip is hidden. */
  update(efforts: Efforts | null) {
    this.#efforts = efforts;
    const shown = Boolean(efforts?.options.length);
    this.#chip.hidden = !shown;
    if (!shown) return this.close();
    const e = efforts!;
    this.#chip.innerHTML = `<span class="label">Thinking</span><span class="value"></span>${chevron}`;
    this.#chip.querySelector(".value")!.textContent = nameOf(e.current, e.onOff);
    this.#chip.classList.toggle("set", e.current !== "" && e.current !== "off");
    this.#chip.classList.toggle("off", e.current === "off");
    this.#chip.title = "Whether and how hard the model thinks before it answers";
    if (!this.#menu.hidden) this.#render();
  }

  open() {
    if (!this.#efforts?.options.length) return;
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
    return [...this.#menu.querySelectorAll<HTMLButtonElement>("button")];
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
    for (const level of e.options) {
      const b = document.createElement("button");
      b.type = "button";
      b.setAttribute("role", "menuitemradio");
      b.setAttribute("aria-checked", String(level === e.current));
      b.innerHTML = check;
      const name = document.createElement("span");
      name.textContent = nameOf(level, e.onOff);
      b.append(name);
      const said =
        level === "" && !e.onOff ? "the model's own" : level === "off" && !e.onOff ? "no thinking" : "";
      if (said) {
        const hint = document.createElement("span");
        hint.className = "hint";
        hint.textContent = said;
        b.append(hint);
      }
      // Off apart from the levels
      if (level === "off" && !e.onOff) b.classList.add("apart");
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
