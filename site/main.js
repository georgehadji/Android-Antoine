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
  const releases = await getJson("Android-Antoine/releases?per_page=30");
  const release = releases.find(
    (r) => !r.draft && !r.prerelease && r.tag_name?.startsWith("android-v") &&
      r.assets?.some((a) => a.name.endsWith(".apk")),
  );
  if (!release || !fromGitHub(release.html_url)) return;

  const version = release.tag_name.slice("android-v".length);
  const body = document.getElementById("android-body");
  const intro = document.createElement("p");
  intro.textContent = `Version ${version} is out. Add it to Obtainium to install it and get updates, or download the APK for your phone. Needs Android 10 or later, 64-bit.`;
  const link = document.createElement("a");
  link.className = "btn";
  link.href = release.html_url;
  link.textContent = "Get the Android app";
  body.replaceChildren(intro, link);
}

// The demo's pick step: show the file a format would save.
const savedName = document.getElementById("saved-name");
const savedBadge = document.querySelector("#done-line .ok");
document.querySelector(".picks").addEventListener("change", (event) => {
  savedName.textContent = `Downloads\\video.${event.target.value}`;
  savedBadge.classList.remove("pop");
  void savedBadge.offsetWidth; // restart the animation
  savedBadge.classList.add("pop");
});

// Confirm the download started. The link itself downloads; this only adds feedback.
document.getElementById("win-link").addEventListener("click", (event) => {
  if (event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
  document.getElementById("win-status").textContent =
    "Download started. Open the installer from your Downloads folder when it finishes.";
});

updateWindows().catch(() => {});
updateAndroid().catch(() => {});
