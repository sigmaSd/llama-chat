// Menus: the right-click menu (spelling suggestions, cut / copy / paste in a text field, copy on a selection;
// nothing elsewhere), and the application menu (none on Linux and Windows; on macOS the usual one, which
// carries copy/paste's keys). As in llamatop's shell/electron/menu.ts.

import { Menu, type MenuItemConstructorOptions, type WebContents } from "electron";

export function contextMenu(wc: WebContents, params: Electron.ContextMenuParams): Menu | null {
  const items: MenuItemConstructorOptions[] = [];
  const f = params.editFlags;
  if (params.isEditable) {
    if (params.misspelledWord) {
      for (const word of params.dictionarySuggestions.slice(0, 5))
        items.push({ label: word, click: () => wc.replaceMisspelling(word) });
      items.push(
        {
          label: "Add to dictionary",
          click: () => wc.session.addWordToSpellCheckerDictionary(params.misspelledWord),
        },
        { type: "separator" },
      );
    }
    items.push(
      { label: "Cut", role: "cut", enabled: f.canCut },
      { label: "Copy", role: "copy", enabled: f.canCopy },
      { label: "Paste", role: "paste", enabled: f.canPaste },
      { type: "separator" },
      { label: "Select all", role: "selectAll", enabled: f.canSelectAll },
    );
  } else if (params.selectionText.trim()) {
    items.push({ label: "Copy", role: "copy" });
  }
  return items.length ? Menu.buildFromTemplate(items) : null;
}

export function appMenu(): Menu | null {
  if (process.platform !== "darwin") return null;
  return Menu.buildFromTemplate([{ role: "appMenu" }, { role: "editMenu" }, { role: "windowMenu" }]);
}
