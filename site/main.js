// Keep the download links current from GitHub releases. The HTML already holds
// working fallback links, so any failure here just leaves them as they are.
const API = "https://api.github.com/repos/georgehadji/";
const GITHUB = "https://github.com/";

const megabytes = (bytes) => `${Math.round(bytes / 1e6)} MB`;
const fromGitHub = (url) => typeof url === "string" && url.startsWith(GITHUB);

async function getJson(path) {
  const res = await fetch(API + path, { headers: { Accept: "application/vnd.github+json" } });
  if (!res.ok) throw new Error(`${res.status} ${path}`);
  return res.json();
}

async function updateWindows() {
  const release = await getJson("Antoine/releases/latest");
  if (!release.tag_name?.startsWith("desktop-v")) return;
  const exe = release.assets?.find((a) => /^Antoine-Setup-.+\.exe$/.test(a.name));
  if (!exe || !fromGitHub(exe.browser_download_url)) return;
  document.getElementById("win-link").href = exe.browser_download_url;
  document.getElementById("win-version").textContent = `Version ${release.tag_name.slice("desktop-v".length)}`;
  document.getElementById("win-size").textContent = megabytes(exe.size);
}

async function updateAndroid() {
  // Betas count: until a stable version is out, they are the only releases.
  const releases = await getJson("Android-Antoine/releases?per_page=30");
  for (const release of releases) {
    if (release.draft || !release.tag_name?.startsWith("android-v")) continue;
    const apk = release.assets?.find((a) => a.name.endsWith("-arm64-v8a.apk"));
    if (!apk || !fromGitHub(apk.browser_download_url)) continue;
    document.getElementById("apk-link").href = apk.browser_download_url;
    document.getElementById("apk-version").textContent = `Version ${release.tag_name.slice("android-v".length)}`;
    document.getElementById("apk-size").textContent = megabytes(apk.size);
    return;
  }
}

// The demo's pick step: show the file a format would save.
const savedName = document.getElementById("saved-name");
document.querySelector(".picks").addEventListener("change", (event) => {
  savedName.textContent = `video.${event.target.value}`;
  savedName.classList.remove("pop");
  void savedName.offsetWidth; // restart the animation
  savedName.classList.add("pop");
});

// Confirm the download started. The link itself downloads; this only adds feedback.
document.getElementById("win-link").addEventListener("click", (event) => {
  if (event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
  document.getElementById("win-status").textContent =
    "Download started. Open the installer from your Downloads folder when it finishes.";
});

updateWindows().catch(() => {});
updateAndroid().catch(() => {});
