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
  intro.textContent = `Version ${version} is out. Add this repository to Obtainium to install it and get updates, or pick the APK for your phone on the release page. Needs Android 10 or later, 64-bit.`;
  const link = document.createElement("a");
  link.className = "btn";
  link.href = release.html_url;
  link.textContent = "Get the Android app";
  body.replaceChildren(intro, link);
}

updateWindows().catch(() => {});
updateAndroid().catch(() => {});
