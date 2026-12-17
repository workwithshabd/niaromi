(() => {
  const RELEASE_API = "https://api.github.com/repos/workwithshabd/niaromi/releases/latest";
  const FALLBACK_PAGE = "https://github.com/workwithshabd/niaromi/releases/latest";

  const ABI_MATCHERS = [
    { key: "universal", test: (name) => /^niaromi-v.+\.apk$/i.test(name) },
    { key: "arm64-v8a", test: (name) => /^niaromi-arm64-v8a-v.+\.apk$/i.test(name) },
    { key: "armeabi-v7a", test: (name) => /^niaromi-armeabi-v7a-v.+\.apk$/i.test(name) },
    { key: "x86_64", test: (name) => /^niaromi-x86_64-v.+\.apk$/i.test(name) },
    { key: "x86", test: (name) => /^niaromi-x86-v.+\.apk$/i.test(name) },
  ];

  function formatSize(bytes) {
    if (!Number.isFinite(bytes) || bytes <= 0) return "";
    return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
  }

  function formatDate(iso) {
    if (!iso) return "";
    const parsed = new Date(iso);
    if (Number.isNaN(parsed.getTime())) return "";
    return new Intl.DateTimeFormat("en-US", {
      month: "short",
      day: "numeric",
      year: "numeric",
    }).format(parsed);
  }

  function findAsset(assets, test) {
    return assets.find((asset) => asset && typeof asset.name === "string" && test(asset.name));
  }

  function applyRelease(release) {
    if (!release || !release.tag_name) return;

    const tag = release.tag_name;
    const pageUrl = release.html_url || FALLBACK_PAGE;
    const published = formatDate(release.published_at);
    const assets = Array.isArray(release.assets) ? release.assets : [];

    const byKey = new Map();
    for (const entry of ABI_MATCHERS) {
      const match = findAsset(assets, entry.test);
      if (match && match.browser_download_url) {
        byKey.set(entry.key, match);
      }
    }

    const primaryAsset = byKey.get("universal") || byKey.get("arm64-v8a") || assets.find((a) => /\.apk$/i.test(a.name || ""));
    const primaryUrl = primaryAsset ? primaryAsset.browser_download_url : pageUrl;
    const primarySize = primaryAsset ? formatSize(primaryAsset.size) : "";

    document.querySelectorAll("[data-release-tag]").forEach((el) => {
      el.textContent = tag;
    });

    document.querySelectorAll("[data-release-date]").forEach((el) => {
      if (published) el.textContent = published;
    });

    document.querySelectorAll("[data-release-size]").forEach((el) => {
      if (primarySize) el.textContent = primarySize;
    });

    document.querySelectorAll("[data-release-page]").forEach((el) => {
      el.setAttribute("href", pageUrl);
    });

    document.querySelectorAll("[data-release-download]").forEach((el) => {
      el.setAttribute("href", primaryUrl);
      if (primaryAsset) {
        el.setAttribute("download", primaryAsset.name);
      }
    });

    document.querySelectorAll("[data-abi]").forEach((el) => {
      const key = el.getAttribute("data-abi");
      const asset = key ? byKey.get(key) : null;
      const meta = el.querySelector("[data-abi-meta]");
      if (asset) {
        el.setAttribute("href", asset.browser_download_url);
        el.setAttribute("download", asset.name);
        if (meta) {
          const size = formatSize(asset.size);
          meta.textContent = size ? `${tag} · ${size}` : tag;
        }
      } else {
        el.setAttribute("href", pageUrl);
        if (meta) meta.textContent = `${tag} · Open on GitHub`;
      }
    });

    document.documentElement.dataset.releaseReady = "true";
  }

  async function loadLatestRelease() {
    try {
      const response = await fetch(RELEASE_API, {
        headers: { Accept: "application/vnd.github+json" },
        cache: "no-cache",
      });
      if (!response.ok) return;
      const data = await response.json();
      applyRelease(data);
    } catch {
      // Keep the static fallback URLs targeting /releases/latest when offline or rate-limited.
    }
  }

  if (document.readyState === "loading") {
    document.addEventListener("DOMContentLoaded", loadLatestRelease, { once: true });
  } else {
    loadLatestRelease();
  }
})();
