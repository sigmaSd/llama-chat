// The download link, from the latest GitHub release. Without JavaScript (or if GitHub can't be reached), the
// links go to the releases page.
(async () => {
  const REPO = "sigmaSd/llama-chat";
  let release;
  try {
    const r = await fetch(`https://api.github.com/repos/${REPO}/releases/latest`, {
      headers: { accept: "application/vnd.github+json" },
    });
    if (!r.ok) return;
    release = await r.json();
  } catch {
    return;
  }
  const apk = (release.assets || []).find((a) => /\.apk$/.test(a.name));
  if (!apk) return;
  const url = new URL(apk.browser_download_url);
  if (url.origin !== "https://github.com" || !url.pathname.startsWith(`/${REPO}/releases/download/`)) return;
  const version = String(release.tag_name || "").replace(/^v/, "");
  const mb = `${Math.round(apk.size / 1e6)} MB`;
  document.getElementById("primary").href = url.href;
  document.getElementById("primaryNote").textContent =
    `Version ${version} · ${mb} · Free and open source · Android 10 and newer`;
  const link = document.createElement("a");
  link.className = "button";
  link.href = url.href;
  link.append(apk.name);
  const small = document.createElement("small");
  small.textContent = mb;
  link.append(small);
  document.getElementById("dl-apk").replaceChildren(link);
  const v = document.getElementById("version");
  v.textContent = `Version ${version}, `;
  const notes = document.createElement("a");
  notes.href = release.html_url;
  notes.textContent = "what's new";
  v.append(notes, ".");
})();
