(function () {
  const ua = navigator.userAgent || "";
  const platform = navigator.platform || "";
  const hint = navigator.userAgentData && navigator.userAgentData.platform
    ? navigator.userAgentData.platform
    : "";
  let id = null;
  if (/Win/i.test(ua) || /Windows/i.test(hint) || /Win32|Win64/i.test(platform)) {
    id = "windows";
  } else if (/Mac/i.test(ua) || /macOS/i.test(hint) || /Mac/i.test(platform)) {
    id = "macos";
  } else if ((/Linux/i.test(ua) || /Linux/i.test(hint)) && !/Android/i.test(ua)) {
    id = "linux";
  }
  fetch("../latest.json", { cache: "no-store" }).then(r => r.json()).then(latest => {
    for (const [key, kind, manager, pattern] of [
      ["linux", "deb", "apt", /^jAER_linux-amd64_[0-9_]+\.deb$/],
      ["fedora", "rpm", "dnf", /^jaer-[0-9.]+-[0-9]+\.x86_64\.rpm$/]
    ]) {
      const asset = latest[key];
      if (!asset || !pattern.test(asset.name) || !asset.url) continue;
      const link = document.getElementById(kind + "-link");
      link.href = asset.url;
      link.textContent = "Download " + asset.name;
      document.getElementById(kind + "-command").textContent = "sudo " + manager + " install ./" + asset.name;
    }
  }).catch(() => {}); // The static links still reach the releases page offline.
  if (!id) {
    return;
  }
  const section = document.getElementById(id);
  if (!section) {
    return;
  }
  section.classList.add("section-current");
})();
