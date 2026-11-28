"use strict";
/* How the interface looks and how hard it works: theme, accent, type size, density, motion, the light mode for weak
   computers, and moving pictures that only move while someone can see them. Everything lands on <html> as data attributes
   that ds.css reads. */
(function () {
  const E = AV.el;
  const WEAK_CORES = 4;
  const WEAK_MEMORY_GB = 4;
  const root = document.documentElement;
  const reduceQuery = window.matchMedia("(prefers-reduced-motion: reduce)");
  const listeners = new Set();
  const visibility = new Set();
  let prefs = {};
  let windowHidden = false;
  let wasHidden = document.hidden;

  const display = AV.display = {};
  display.weakMachine = (navigator.hardwareConcurrency || 8) <= WEAK_CORES || (navigator.deviceMemory || 8) <= WEAK_MEMORY_GB;
  display.light = () => prefs["ui.performance"] === "light" || (prefs["ui.performance"] !== "full" && display.weakMachine);
  /* "" (automatic) means moving pictures follow the performance mode. */
  display.gifMode = () => prefs["ui.gifs"] || (display.light() ? "hover" : "always");
  display.reducedMotion = () => reduceQuery.matches || prefs["ui.reduceMotion"] === "true" || display.light();
  /* Nobody can see the page: either Chromium says so, or the desktop window said it went to the tray or was minimised,
     which this Chromium is configured not to notice by itself. */
  display.hidden = () => windowHidden || document.hidden;
  display.setWindowHidden = (hidden) => { windowHidden = !!hidden; attention(); };
  /* Someone can be looking: the window is on screen and has the focus. */
  display.watching = () => !display.hidden() && document.hasFocus();
  display.onChange = (fn) => { listeners.add(fn); return () => listeners.delete(fn); };
  /* Only when the page goes out of sight or comes back. */
  display.onVisibility = (fn) => { visibility.add(fn); return () => visibility.delete(fn); };

  const changed = () => listeners.forEach((fn) => fn());

  display.apply = function (settings) {
    prefs = settings || {};
    root.dataset.theme = prefs.theme || "dark";
    root.dataset.accent = prefs["ui.accent"] || "amber";
    root.dataset.density = prefs["ui.density"] || "comfortable";
    root.dataset.perf = display.light() ? "light" : "full";
    root.dataset.motion = display.reducedMotion() ? "reduce" : "full";
    root.style.setProperty("--av-fs", String(Number(prefs["ui.fontScale"] || 100) / 100));
    changed();
  };

  function attention() {
    const hidden = display.hidden();
    root.toggleAttribute("data-away", hidden);
    if (hidden !== wasHidden) {
      wasHidden = hidden;
      visibility.forEach((fn) => fn(hidden));
    }
    changed();
  }
  document.addEventListener("visibilitychange", attention);
  window.addEventListener("focus", attention);
  window.addEventListener("blur", attention);
  reduceQuery.addEventListener("change", () => display.apply(prefs));

  /* ---- moving pictures ---- */

  const gifs = new WeakMap();
  // Only the pictures on screen are kept here: they are the only ones a change of focus or preference can set moving.
  const onScreen = new Set();
  const sight = new IntersectionObserver((entries) => entries.forEach((entry) => {
    const item = gifs.get(entry.target);
    if (!item) return;
    item.visible = entry.isIntersecting;
    if (item.visible) {
      onScreen.add(item);
      if (!item.requested) { item.requested = true; item.img.src = item.src; }
    } else {
      onScreen.delete(item);
    }
    paint(item);
  }), { rootMargin: "100px" });

  function wanted(item) {
    const mode = display.gifMode();
    return mode !== "never" && item.visible && display.watching() && (mode === "always" || item.pointed);
  }

  function paint(item) {
    if (!item.ready) return;
    const play = wanted(item);
    // A picture the browser does not paint does not animate: hiding it is what stops the work.
    item.img.hidden = !play;
    item.still.hidden = play;
    item.node.classList.toggle("playing", play);
  }

  /* The first frame, which is what a canvas draws of an animated picture, at the size it is shown. */
  function freeze(item) {
    const w = item.img.naturalWidth;
    const h = item.img.naturalHeight;
    if (!w || !h) return;
    const shown = item.width ? item.width * Math.min(2, window.devicePixelRatio || 1) : w;
    const k = Math.min(1, shown / w);
    item.still.width = Math.max(1, Math.round(w * k));
    item.still.height = Math.max(1, Math.round(h * k));
    item.still.style.width = item.width ? item.width + "px" : "";
    item.still.getContext("2d").drawImage(item.img, 0, 0, item.still.width, item.still.height);
    item.ready = true;
    paint(item);
  }

  display.onChange(() => onScreen.forEach((item) => {
    if (!item.node.isConnected) { onScreen.delete(item); item.visible = false; }
    paint(item);
  }));

  /* A moving picture (GIF or animated WebP), fetched when it comes near the screen. Options: src, alt, width, height,
     class, hover (what the pointer or the keyboard focus must be on in "hover" mode; the picture itself by default),
     badge (false hides the "GIF" mark) and onerror. */
  AV.gif = function ({ src, alt, width, height, class: extra, hover, badge, onerror }) {
    const img = E("img", { alt: alt || "", width, height, decoding: "async", draggable: "false" });
    const still = E("canvas", { role: "img", "aria-label": alt || "Imagem animada", hidden: true });
    const node = E("span", { class: "gif" + (extra ? " " + extra : "") }, img, still, badge !== false && E("span", { class: "gif-badge", "aria-hidden": "true" }, "GIF"));
    const item = { node, img, still, src, width, visible: false, requested: false, ready: false, pointed: false };
    gifs.set(node, item);
    img.addEventListener("load", () => { if (!item.ready) freeze(item); });
    if (onerror) img.addEventListener("error", onerror);
    const point = (on) => { item.pointed = on; paint(item); };
    const target = hover || node;
    target.addEventListener("pointerenter", () => point(true));
    target.addEventListener("pointerleave", () => point(false));
    target.addEventListener("focusin", (e) => point(e.target.matches(":focus-visible")));
    target.addEventListener("focusout", () => point(false));
    sight.observe(node);
    return node;
  };

  display.apply({});
})();
