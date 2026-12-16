// Small formatting shared by the core and the window (no Node imports, so the window can take it).

/** A file's size as people read it: "820 bytes", "12 KB", "1.4 MB". */
export function size(n: number): string {
  if (n >= 1_000_000) return `${(n / 1e6).toFixed(1)} MB`;
  if (n >= 1000) return `${Math.floor(n / 1000)} KB`;
  return `${n} bytes`;
}
