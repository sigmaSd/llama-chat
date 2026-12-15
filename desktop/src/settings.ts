// The settings, in <data>/settings.json. The API key is kept encrypted when the shell can (Electron's
// safeStorage: the system keyring), the way the Android app keeps it in the Android Keystore; without one
// (tests, the browser mode) it is written as it is.

import { readFileSync, writeFileSync } from "node:fs";

export type Theme = "auto" | "light" | "dark";

export interface Settings {
  /** The server, with its /v1 (llamatop's gateway: http://<pc>.<tailnet>.ts.net:9931/v1). */
  baseUrl: string;
  apiKey: string;
  /** The model requests go to; empty until one is picked (or the first one listed is taken). */
  model: string;
  /** The models whose answers start with thinking on: the Thinking switch is remembered for each model. */
  thinking: string[];
  /** The user's own instructions, put on top of the system prompt. */
  instructions: string;
  theme: Theme;
}

export const defaults: Settings = {
  baseUrl: "",
  apiKey: "",
  model: "",
  thinking: [],
  instructions: "",
  theme: "auto",
};

/** Encrypts and decrypts the key (the shell's safeStorage); absent, the key is stored as it is. */
export interface Protect {
  encrypt(text: string): Promise<string>;
  decrypt(text: string): Promise<string>;
}

/** The settings from the file, cleaned: anything missing or of the wrong type gets its default. */
export async function readSettings(file: string, protect?: Protect): Promise<Settings> {
  let raw: Record<string, unknown> = {};
  try {
    raw = JSON.parse(readFileSync(file, "utf8")) as Record<string, unknown>;
  } catch {
    /* first start */
  }
  const str = (k: keyof Settings) =>
    typeof raw[k] === "string" ? (raw[k] as string) : (defaults[k] as string);
  let apiKey = str("apiKey");
  if (typeof raw.apiKeyProtected === "string" && protect) {
    try {
      apiKey = await protect.decrypt(raw.apiKeyProtected);
    } catch {
      apiKey = ""; // the keyring changed: asked again in Settings
    }
  }
  const theme = raw.theme === "light" || raw.theme === "dark" ? raw.theme : "auto";
  return {
    baseUrl: str("baseUrl"),
    apiKey,
    model: str("model"),
    thinking: Array.isArray(raw.thinking) ? raw.thinking.map(String) : [],
    instructions: str("instructions"),
    theme,
  };
}

export async function writeSettings(file: string, s: Settings, protect?: Protect) {
  const { apiKey, ...rest } = s;
  const out = protect && apiKey ? { ...rest, apiKeyProtected: await protect.encrypt(apiKey) } : s;
  writeFileSync(file, JSON.stringify(out, null, 2));
}
