/* own-apps.js: the app menu shared by the self-hosted apps.
   Source: selfhosting/design/own-apps.js, copied into each app by design/sync.sh.

   To use it in an app:
     1. Load this script (defer is fine). It loads own-apps.css and the icons in
        own-apps/ from its own folder; own.css is optional (colors fall back).
     2. Put a button where the menu should open, usually top left:
          <button type="button" class="own-icon-button clickable" data-own-apps aria-label="Apps"></button>
        An empty button gets the grid icon; a button with its own content keeps it.
     3. If the page draws such buttons later (rendered by JavaScript), call
        window.ownApps?.refresh() after drawing them.

   Links open in the same window. The current app is marked by comparing origins. */
(() => {
  "use strict";

  // name: shown under the icon; url: where the app lives; icon: file in own-apps/.
  // id is the OWN service ID. Filled from OWN's list_services (see CLAUDE.md):
  // every service with a public domain, OWN first, then by name.
  const APPS = [
    { id: "own", name: "OWN", url: "https://own.oproj.de/", icon: "own.svg" },
    { id: "gotify", name: "Gotify", url: "https://onotify.de/", icon: "gotify.png" },
    { id: "immich", name: "Immich", url: "https://immich.oproj.de/", icon: "immich.svg" },
    { id: "nextcloud", name: "Nextcloud", url: "https://ocld.de/", icon: "nextcloud.png" },
    { id: "oabos", name: "OAbos", url: "https://oabos.de/", icon: "oabos.svg" },
    { id: "ofridge", name: "oFridge", url: "https://fridge.oproj.de/", icon: "ofridge.png" },
    { id: "osend", name: "OSend", url: "https://osend.de/", icon: "osend.png" },
    { id: "osurl", name: "OwnShortUrl", url: "https://osurl.de/", icon: "osurl.png" },
    { id: "pangolin", name: "Pangolin", url: "https://pangolin.oproj.de/", icon: "pangolin.png" },
    { id: "paperless-ngx", name: "Paperless", url: "https://odocs.de/", icon: "paperless-ngx.png" },
    { id: "postfalcon", name: "Postfalcon", url: "https://social.oproj.de/", icon: "postfalcon.svg" },
    { id: "taxes", name: "taxDesk", url: "https://ofinanzen.de/", icon: "taxes.svg" },
    { id: "translator", name: "Translator", url: "https://translate.oproj.de/", icon: "translator.svg" },
    { id: "vaultwarden", name: "Vaultwarden", url: "https://passwords.oproj.de/", icon: "vaultwarden.png" },
    { id: "wg-easy", name: "WireGuard", url: "https://vpn.oproj.de/", icon: "wg-easy.png" },
  ];

  const script = document.currentScript;
  const base = script ? script.src : location.href;
  const iconBase = new URL("own-apps/", base);

  // The menu's styles live next to this script, so an app needs no CSS for it.
  // They go first in <head>, so an app's own rules can still override them.
  const styleHref = new URL("own-apps.css", base).href;
  if (document.head && ![...document.querySelectorAll('link[rel="stylesheet"]')].some((link) => link.href === styleHref)) {
    const link = document.createElement("link");
    link.rel = "stylesheet";
    link.href = styleHref;
    document.head.prepend(link);
  }
  const GRID_ICON =
    '<svg class="icon" width="18" height="18" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">' +
    [5, 12, 19].flatMap((y) => [5, 12, 19].map((x) => `<circle cx="${x}" cy="${y}" r="2"/>`)).join("") +
    "</svg>";

  const apps = APPS.filter((app) => app.url);
  let panel = null;
  let opener = null;

  function isCurrent(app) {
    try {
      return new URL(app.url).origin === location.origin;
    } catch {
      return false;
    }
  }

  function buildPanel() {
    const element = document.createElement("div");
    element.className = "own-apps-panel";
    element.id = "own-apps-panel";
    element.hidden = true;
    const list = document.createElement("nav");
    list.className = "own-apps-grid";
    list.setAttribute("aria-label", "Apps");
    for (const app of apps) {
      const link = document.createElement("a");
      link.className = "own-apps-item clickable";
      link.href = app.url;
      if (isCurrent(app)) link.setAttribute("aria-current", "page");
      const icon = document.createElement("img");
      icon.className = "own-apps-icon";
      icon.src = new URL(app.icon, iconBase).href;
      icon.alt = "";
      icon.width = icon.height = 32;
      icon.decoding = "async";
      const name = document.createElement("span");
      name.className = "own-apps-name";
      name.textContent = app.name;
      link.append(icon, name);
      list.append(link);
    }
    element.append(list);
    // Tabbing out of the menu closes it, like clicking elsewhere.
    element.addEventListener("focusout", (event) => {
      if (event.relatedTarget && !element.contains(event.relatedTarget) && event.relatedTarget !== opener) close(false);
    });
    document.body.append(element);
    return element;
  }

  function place() {
    if (!panel || !opener) return;
    const box = opener.getBoundingClientRect();
    const margin = 8;
    const width = panel.offsetWidth;
    const left = Math.max(margin, Math.min(box.left, window.innerWidth - width - margin));
    panel.style.left = `${left}px`;
    panel.style.top = `${box.bottom + 8}px`;
  }

  function open(button) {
    panel = panel || buildPanel();
    opener = button;
    panel.hidden = false;
    button.setAttribute("aria-expanded", "true");
    place();
    (panel.querySelector('[aria-current="page"]') || panel.querySelector("a"))?.focus({ preventScroll: true });
  }

  function close(returnFocus) {
    if (!panel || panel.hidden) return;
    panel.hidden = true;
    opener?.setAttribute("aria-expanded", "false");
    if (returnFocus) opener?.focus();
  }

  // Up and down jump a whole row: as many links as the grid has columns.
  function columns() {
    const grid = panel.querySelector(".own-apps-grid");
    const template = grid && window.getComputedStyle ? getComputedStyle(grid).gridTemplateColumns : "";
    return Math.max(1, template ? template.split(" ").length : 4);
  }

  function moveFocus(step) {
    const links = [...panel.querySelectorAll("a")];
    const index = links.indexOf(document.activeElement);
    links[(index + step + links.length) % links.length]?.focus();
  }

  // Gives every new menu button its icon and ARIA state. Apps that draw their
  // page after loading (like OWN) call window.ownApps.refresh() afterwards.
  function refresh() {
    for (const button of document.querySelectorAll("[data-own-apps]:not([data-own-apps-ready])")) {
      button.dataset.ownAppsReady = "";
      if (!button.innerHTML.trim()) button.innerHTML = GRID_ICON;
      if (!button.hasAttribute("aria-label")) button.setAttribute("aria-label", "Apps");
      button.setAttribute("aria-haspopup", "true");
      button.setAttribute("aria-expanded", "false");
      button.setAttribute("aria-controls", "own-apps-panel");
    }
    // The button the menu belongs to was replaced: the menu goes with it.
    if (panel && !panel.hidden && opener && !opener.isConnected) close(false);
  }

  function init() {
    if (!apps.length) return;
    refresh();
    // One listener for all buttons, so buttons added later work without binding.
    document.addEventListener("click", (event) => {
      const button = event.target.closest?.("[data-own-apps]");
      if (button) {
        if (panel && !panel.hidden && opener === button) close(false);
        else open(button);
      } else if (panel && !panel.hidden && !panel.contains(event.target)) {
        close(false);
      }
    });
    document.addEventListener("keydown", (event) => {
      if (!panel || panel.hidden) return;
      if (event.key === "Escape") {
        event.preventDefault();
        close(true);
      } else if (["ArrowRight", "ArrowDown"].includes(event.key)) {
        event.preventDefault();
        moveFocus(event.key === "ArrowDown" ? columns() : 1);
      } else if (["ArrowLeft", "ArrowUp"].includes(event.key)) {
        event.preventDefault();
        moveFocus(event.key === "ArrowUp" ? -columns() : -1);
      }
    });
    window.addEventListener("resize", place);
    // Coming back through the browser's back button restores the page with the menu open.
    window.addEventListener("pageshow", () => close(false));
  }

  window.ownApps = { apps, open, close, refresh };
  if (document.readyState === "loading") document.addEventListener("DOMContentLoaded", init);
  else init();
})();
