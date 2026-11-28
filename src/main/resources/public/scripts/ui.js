"use strict";
/* Shared helpers: API client, DOM builder, icons, avatars, toasts and modals. */
window.AV = window.AV || {};

/* The app has one size: Ctrl + wheel and Ctrl +/-/0 would zoom the whole window and break the layout. Images have
   their own zoom in the viewer, which handles its wheel before this. */
window.addEventListener("wheel", (e) => { if (e.ctrlKey) e.preventDefault(); }, { passive: false, capture: true });
/* Browser shortcuts (reload, print, view source, history) make no sense in an app. Only the default action is cancelled:
   the event still reaches the page, so a global hotkey can still be recorded with these keys in the settings. */
window.addEventListener("keydown", (e) => {
  const ctrl = e.ctrlKey || e.metaKey;
  const key = e.key.toLowerCase();
  if (ctrl && !e.altKey && ["+", "-", "=", "0", "_"].includes(e.key)) e.preventDefault();
  else if (e.key === "F5" || e.key === "BrowserBack" || e.key === "BrowserForward" || e.key === "BrowserRefresh") e.preventDefault();
  else if (e.altKey && (e.key === "ArrowLeft" || e.key === "ArrowRight" || e.key === "Home")) e.preventDefault();
  else if (ctrl && ["r", "p", "u", "s", "o"].includes(key)) e.preventDefault();
}, { capture: true });
window.addEventListener("mouseup", (e) => { if (e.button === 3 || e.button === 4) e.preventDefault(); }, { capture: true });

AV.api = async function (method, path, body) {
  const options = { method, headers: {} };
  if (body !== undefined) {
    options.headers["Content-Type"] = "application/json";
    options.body = JSON.stringify(body);
  }
  let response;
  try {
    response = await fetch(path, options);
  } catch (e) {
    throw new Error("Sem conexão com o aplicativo.");
  }
  const text = await response.text();
  let data = null;
  try { data = text ? JSON.parse(text) : null; } catch (e) { data = null; }
  if (!response.ok) {
    const error = new Error((data && (data.title || data.message)) || text || "Falha na operação.");
    error.status = response.status;
    throw error;
  }
  return data;
};

AV.el = function (tag, attrs, ...children) {
  const node = document.createElement(tag);
  for (const [key, value] of Object.entries(attrs || {})) {
    if (value === false || value === null || value === undefined) continue;
    if (key === "class") node.className = value;
    else if (key === "text") node.textContent = value;
    else if (key.startsWith("on")) node.addEventListener(key.slice(2), value);
    else if (key === "dataset") Object.assign(node.dataset, value);
    else node.setAttribute(key, value === true ? "" : value);
  }
  for (const child of children.flat(3)) {
    if (child === null || child === undefined || child === false) continue;
    node.append(child.nodeType ? child : document.createTextNode(String(child)));
  }
  return node;
};

AV.fill = function (node, ...children) {
  node.replaceChildren();
  for (const child of children.flat(3)) {
    if (child === null || child === undefined || child === false) continue;
    node.append(child.nodeType ? child : document.createTextNode(String(child)));
  }
  return node;
};

/* ---- redrawing only what changed ---- */

/* Puts the children of a node in order, touching only what differs: nodes that stay are never detached, so a playing
   video keeps playing and assistive technology does not read the whole list again. */
AV.place = function (parent, nodes) {
  const wanted = new Set(nodes);
  [...parent.childNodes].forEach((child) => { if (!wanted.has(child)) child.remove(); });
  let ref = parent.firstChild;
  for (const node of nodes) {
    if (node === ref) { ref = ref.nextSibling; continue; }
    parent.insertBefore(node, ref);
  }
};

/* A list with one node per key, built again only when its signature changes. Items are [key, signature, build]; falsy
   items are skipped. The focus follows a rebuilt node, so the keyboard does not lose its place. */
AV.keyed = function (parent) {
  let cache = new Map();
  return function (items) {
    const active = document.activeElement;
    let focused = null;
    if (active && parent.contains(active)) cache.forEach((entry, key) => { if (entry.node.contains(active)) focused = { key, entry }; });
    const next = new Map();
    const nodes = items.filter(Boolean).map(([key, signature, build]) => {
      const had = cache.get(key);
      const entry = had && had.signature === signature ? had : { signature, node: build() };
      next.set(key, entry);
      return entry.node;
    });
    cache = next;
    AV.place(parent, nodes);
    if (!focused || document.activeElement === active) return;
    const now = next.get(focused.key);
    if (!now) return;
    const index = [...focused.entry.node.querySelectorAll("button, input")].indexOf(active);
    const target = now === focused.entry ? active : index >= 0 ? now.node.querySelectorAll("button, input")[index] : now.node;
    if (target && !target.disabled) target.focus({ preventScroll: true });
  };
};

/* Redraws asked for several times in the same frame happen once. A hidden window gets no frames, so it draws nothing
   until it is shown again; whatever must happen while hidden (sounds, calls) is never put here. */
(function () {
  const queued = new Map();
  let frame = 0;
  AV.frame = function (key, fn) {
    queued.set(key, fn);
    if (frame) return;
    frame = requestAnimationFrame(() => {
      frame = 0;
      // Hidden in the tray, frames may keep coming: the jobs wait for the call that shows the window again.
      if (AV.display.hidden()) return;
      const jobs = [...queued.values()];
      queued.clear();
      jobs.forEach((job) => { try { job(); } catch (e) { console.error("redraw failed", e); } });
    });
  };
})();

/* Runs once, when the node comes near the screen: attachments are only fetched when someone is about to see them. */
(function () {
  const waiting = new WeakMap();
  const near = new IntersectionObserver((entries) => entries.forEach((entry) => {
    if (!entry.isIntersecting) return;
    const run = waiting.get(entry.target);
    near.unobserve(entry.target);
    waiting.delete(entry.target);
    if (run) run();
  }), { rootMargin: "300px" });
  AV.whenNear = function (node, run) {
    waiting.set(node, run);
    near.observe(node);
  };
})();

AV.icon = function (name, extra) {
  const svg = document.createElementNS("http://www.w3.org/2000/svg", "svg");
  svg.setAttribute("class", "ic" + (extra ? " " + extra : ""));
  svg.setAttribute("aria-hidden", "true");
  const use = document.createElementNS("http://www.w3.org/2000/svg", "use");
  use.setAttribute("href", "#i-" + name);
  svg.append(use);
  return svg;
};

/* One of the ten default pictures, chosen by FNV-1a of the id: the same in AvatarService, so the page and the native
   windows always agree, and the same on every load. */
AV.avatarIndex = function (id) {
  let hash = 0x811c9dc5;
  for (const ch of String(id)) {
    hash ^= ch.charCodeAt(0);
    hash = Math.imul(hash, 0x01000193) >>> 0;
  }
  return hash % 10;
};

AV.avatarVersion = function (id) {
  const s = AV.state;
  if (!s) return "";
  if (s.me && s.me.id === id) return s.me.avatar || "";
  const peer = (s.peers || []).find((p) => p.id === id);
  return peer ? peer.avatar || "" : "";
};

AV.avatar = function (id, name, size, online) {
  const version = AV.avatarVersion(id);
  const src = version ? "/api/avatar/" + id + "?v=" + version : "/assets/avatars/avatar-" + AV.avatarIndex(id) + ".svg";
  const node = AV.el("div", { class: "avatar " + (size || ""), "aria-hidden": "true", title: name || "" },
    AV.el("img", { src, alt: "", draggable: "false", class: "avatar-img", loading: "lazy", decoding: "async" }));
  if (online !== undefined) node.append(AV.el("span", { class: "presence" + (online ? " on" : "") }));
  return node;
};

/* A profile picture as the project stores it: the centre square of any image (or a default monster), 128 px, WebP 0.8. */
AV.cropToWebp = async function (source) {
  const bitmap = source instanceof Blob ? await createImageBitmap(source) : source;
  const width = bitmap.naturalWidth || bitmap.width;
  const height = bitmap.naturalHeight || bitmap.height;
  const side = Math.min(width, height);
  const canvas = document.createElement("canvas");
  canvas.width = 128;
  canvas.height = 128;
  const g = canvas.getContext("2d");
  g.imageSmoothingQuality = "high";
  g.drawImage(bitmap, (width - side) / 2, (height - side) / 2, side, side, 0, 0, 128, 128);
  if (bitmap.close) bitmap.close();
  const url = canvas.toDataURL("image/webp", 0.8);
  if (!url.startsWith("data:image/webp;base64,")) throw new Error("webp unsupported");
  return url.slice("data:image/webp;base64,".length);
};

AV.plural = (n, one, many) => n.toLocaleString("pt-BR") + " " + (n === 1 ? one : many);

AV.toast = function (message, kind) {
  const node = AV.el("div", { class: "toast " + (kind || ""), role: "status" }, message);
  document.getElementById("toasts").append(node);
  setTimeout(() => {
    node.classList.add("leaving");
    setTimeout(() => node.remove(), 220);
  }, kind === "error" ? 6000 : 3600);
};

AV.fail = function (error) {
  if (AV.sound) AV.sound("error");
  AV.toast(error && error.message ? error.message : "Algo deu errado.", "error");
};

/* ---- layers: dialogs, menus, drawers and full-screen views ---- */

/* Everything that opens over the page registers here. Escape closes only the top one, Tab stays inside it, and closing
   it gives the focus back to whatever opened it. The returned function releases the layer. */
(function () {
  const layers = [];
  const FOCUSABLE = 'a[href], button:not([disabled]), input:not([disabled]):not([type="hidden"]), select:not([disabled]), textarea:not([disabled]), [tabindex]:not([tabindex="-1"])';

  AV.layer = function (node, close) {
    const entry = { node, close, from: document.activeElement };
    layers.push(entry);
    return function release() {
      const at = layers.indexOf(entry);
      if (at < 0) return;
      layers.splice(at, 1);
      const active = document.activeElement;
      const lost = !active || active === document.body || node.contains(active);
      if (lost && entry.from && entry.from !== document.body && entry.from.isConnected) entry.from.focus({ preventScroll: true });
    };
  };
  AV.topLayer = () => (layers.length ? layers[layers.length - 1].node : null);

  window.addEventListener("keydown", (e) => {
    const top = layers[layers.length - 1];
    if (!top || e.defaultPrevented) return;
    if (e.key === "Escape") { e.preventDefault(); top.close(); return; }
    if (e.key !== "Tab") return;
    e.preventDefault();
    // A call ringing over the layer can still be answered with the keyboard.
    const stops = [top.node, document.getElementById("incoming")].flatMap((zone) => [...zone.querySelectorAll(FOCUSABLE)]).filter(reachable);
    if (!stops.length) return;
    const at = stops.indexOf(document.activeElement);
    const next = at < 0 ? (e.shiftKey ? stops.length - 1 : 0) : (at + (e.shiftKey ? -1 : 1) + stops.length) % stops.length;
    stops[next].focus();
  });

  /* What the browser itself would stop at: shown, in the tab order, and only the chosen one of a group of radios. */
  function reachable(node) {
    if (node.tabIndex < 0 || !node.getClientRects().length || getComputedStyle(node).visibility === "hidden") return false;
    if (node.type !== "radio" || node.checked) return true;
    const group = node.closest('[role="radiogroup"]');
    return !group || !group.querySelector("input:checked");
  }
})();

AV.modal = function (title, build, actions, onClose) {
  const root = document.getElementById("overlay-root");
  let release = null;
  const close = () => {
    if (!overlay.isConnected) return;
    overlay.remove();
    release();
    if (onClose) onClose();
  };
  const body = AV.el("div", { class: "modal-body mt-4" });
  build(body, close);
  const footer = AV.el("div", { class: "mt-5 flex flex-wrap justify-end gap-2" },
    (actions || []).map((a) => AV.el("button", {
      class: "btn " + (a.primary ? "btn-primary" : a.danger ? "btn-danger" : ""),
      onclick: () => a.run(close, body),
    }, a.label)));
  // On a phone the dialog takes the whole screen, with its buttons within reach of the thumb.
  const size = "max-md:h-dvh max-md:max-h-dvh max-md:w-screen max-md:rounded-none max-md:border-0 max-md:pt-[calc(env(safe-area-inset-top)+16px)] max-md:pb-[calc(env(safe-area-inset-bottom)+16px)]";
  const dialog = AV.el("div", { class: "modal card " + size + (body.dataset.wide ? " modal-wide" : ""), role: "dialog", "aria-modal": "true", "aria-label": title, tabindex: -1 },
    AV.el("div", { class: "flex flex-none items-center justify-between gap-3" },
      AV.el("h2", { class: "min-w-0 text-lg font-bold" }, title),
      AV.el("button", { class: "btn btn-ghost btn-icon", title: "Fechar (Esc)", "aria-label": "Fechar", onclick: close }, AV.icon("x"))),
    body, footer);
  const overlay = AV.el("div", { class: "overlay", onmousedown: (e) => { if (e.target === overlay) close(); } }, dialog);
  root.append(overlay);
  release = AV.layer(overlay, close);
  // The focus goes to what the person will most likely do; a dialog with nothing to fill in focuses itself.
  const field = [...body.querySelectorAll("input, textarea, select")].find((n) => !n.hidden && n.type !== "hidden");
  (field || footer.querySelector(".btn-primary") || footer.querySelector("button") || dialog).focus();
  return close;
};

/* Resolves true only through the confirming button; closing it any other way is a "no". */
AV.confirm = function (title, text, label, danger) {
  return new Promise((resolve) => {
    let answer = false;
    AV.modal(title, (body) => body.append(AV.el("p", { class: "whitespace-pre-wrap break-words text-muted" }, text)), [
      { label: "Cancelar", run: (close) => close() },
      { label, primary: !danger, danger: !!danger, run: (close) => { answer = true; close(); } },
    ], () => resolve(answer));
  });
};

/* ---- the one floating menu ---- */

(function () {
  let open = null;

  AV.closeMenu = function () {
    if (!open) return;
    const { node, release } = open;
    open = null;
    node.remove();
    release();
  };

  /* Shows a menu at a point, always fully on screen: it opens upwards when the space below is short, and scrolls if even
     the whole height is not enough. Arrows move between its items. */
  AV.menu = function (label, children, x, y) {
    AV.closeMenu();
    const node = AV.el("div", { class: "ctx-menu card", role: "menu", "aria-label": label }, children);
    node.addEventListener("keydown", (e) => {
      if (!["ArrowDown", "ArrowUp", "Home", "End"].includes(e.key)) return;
      e.preventDefault();
      const items = [...node.querySelectorAll("button:not([disabled])")];
      const at = items.indexOf(document.activeElement);
      const next = e.key === "Home" ? 0 : e.key === "End" ? items.length - 1 : (at + (e.key === "ArrowDown" ? 1 : -1) + items.length) % items.length;
      if (items[next]) items[next].focus();
    });
    document.body.append(node);
    open = { node, release: AV.layer(node, AV.closeMenu) };
    const view = window.visualViewport || { width: window.innerWidth, height: window.innerHeight };
    node.style.maxHeight = Math.max(120, view.height - 16) + "px";
    const r = node.getBoundingClientRect();
    const top = y + r.height + 8 > view.height ? y - r.height : y;
    node.style.left = Math.max(8, Math.min(x, view.width - r.width - 8)) + "px";
    node.style.top = Math.max(8, Math.min(top, view.height - r.height - 8)) + "px";
    const first = node.querySelector(".ctx-item") || node.querySelector("button");
    if (first) first.focus();
  };

  AV.menuItem = (icon, label, run, danger) => AV.el("button", { class: "ctx-item" + (danger ? " danger" : ""), role: "menuitem", onclick: (e) => { AV.closeMenu(); run(e); } }, AV.icon(icon, "ic-sm"), label);

  document.addEventListener("pointerdown", (e) => { if (open && !open.node.contains(e.target)) AV.closeMenu(); }, true);
  window.addEventListener("resize", AV.closeMenu);
})();

AV.time = function (ts) {
  return new Date(ts).toLocaleTimeString("pt-BR", { hour: "2-digit", minute: "2-digit" });
};

AV.day = function (ts) {
  const d = new Date(ts);
  const today = new Date();
  const yesterday = new Date(Date.now() - 86400000);
  if (d.toDateString() === today.toDateString()) return "Hoje";
  if (d.toDateString() === yesterday.toDateString()) return "Ontem";
  return d.toLocaleDateString("pt-BR", { day: "2-digit", month: "long", year: "numeric" });
};

AV.bytes = function (n) {
  if (n >= 1048576) return (n / 1048576).toFixed(1).replace(".", ",") + " MB";
  return Math.max(1, Math.round(n / 1024)) + " KB";
};

AV.debounce = function (fn, ms) {
  let timer = null;
  return (...args) => {
    clearTimeout(timer);
    timer = setTimeout(() => fn(...args), ms);
  };
};

/* Chromium refuses the first capture of a session with AbortError unless the window is in front, and grants the very same request right after. */
AV.capture = async function (constraints) {
  for (let attempt = 0; ; attempt++) {
    try {
      return await navigator.mediaDevices.getUserMedia(constraints);
    } catch (e) {
      if (e.name !== "AbortError" || attempt >= 3) throw e;
      await new Promise((resolve) => setTimeout(resolve, 150));
    }
  }
};

/* Latency is judged by what a voice call tolerates: under 100 ms it goes unnoticed, past 200 ms people talk over each other. */
AV.pingLevel = (ms) => (ms === null ? "none" : ms <= 100 ? "good" : ms <= 200 ? "mid" : "bad");
AV.pingWord = (ms) => ({ none: "indisponível", good: "boa", mid: "intermediária", bad: "ruim" }[AV.pingLevel(ms)]);

AV.pingBadge = function (ms, text) {
  return AV.el("span", { class: "ping ping-" + AV.pingLevel(ms) },
    AV.el("span", { class: "ping-bars", "aria-hidden": "true" }, AV.el("i"), AV.el("i"), AV.el("i")),
    AV.el("span", { class: "mono" }, text || (ms === null ? "—" : ms + " ms")));
};

AV.cueContext = (function () {
  let ctx = null;
  return function () {
    if (!ctx) ctx = new AudioContext();
    if (ctx.state === "suspended") ctx.resume();
    const s = AV.state && AV.state.settings;
    if (s && ctx.setSinkId) ctx.setSinkId(s["audio.output"] || "").catch(() => {});
    return ctx;
  };
})();

/* The sounds that loop during a call: the song when someone calls you, the Brazilian ringback while you wait to be answered, and two soft beeps when a second call arrives during a conversation. */
AV.ringtone = (function () {
  const SONG = "/assets/ringtone.mp3";
  const PREVIEW_MS = 6000;
  const TONES = {
    outgoing: "/assets/audio/calls/call-ringback.mp3",
    waiting: "/assets/audio/calls/call-waiting.mp3",
  };
  let playing = null;
  let song = null;
  let toneAudio = null;
  let previewTimer = null;

  function playSong() {
    if (!song) {
      song = new Audio(SONG);
      song.loop = true;
      song.preload = "auto";
    }
    const settings = (AV.state && AV.state.settings) || {};
    if (song.setSinkId) song.setSinkId(settings["audio.output"] || "").catch(() => {});
    song.volume = Number(settings["sounds.volume"] ?? 100) / 100;
    song.currentTime = 0;
    song.play().catch((e) => {
      if (e.name !== "AbortError") console.warn("ringtone not played", e);
    });
    playing = {
      kind: "incoming",
      stop() {
        song.pause();
      },
    };
  }

  function playTone(kind) {
    if (!toneAudio) {
      toneAudio = new Audio();
      toneAudio.loop = true;
    }
    const settings = (AV.state && AV.state.settings) || {};
    if (toneAudio.setSinkId) toneAudio.setSinkId(settings["audio.output"] || "").catch(() => {});
    toneAudio.src = TONES[kind];
    toneAudio.volume = Number(settings["sounds.volume"] ?? 100) / 100;
    toneAudio.currentTime = 0;
    toneAudio.play().catch((e) => {
      if (e.name !== "AbortError") console.warn("tone not played", e);
    });
    playing = {
      kind,
      stop() {
        toneAudio.pause();
      },
    };
  }

  function play(kind) {
    if (kind === "incoming") playSong();
    else playTone(kind);
  }

  function stop(kind) {
    if (!playing || (kind && playing.kind !== kind)) return;
    const current = playing;
    playing = null;
    current.stop();
  }

  function start(kind) {
    if (playing && playing.kind === kind) return;
    stop();
    if (AV.state && AV.state.settings && AV.state.settings["sounds.ring"] === "true") play(kind);
  }

  function preview(kind = "incoming") {
    clearTimeout(previewTimer);
    stop();
    play(kind);
    previewTimer = setTimeout(() => stop(kind), PREVIEW_MS);
  }

  return { start, stop, preview, active: () => (playing ? playing.kind : null) };
})();

/*
 * One-shot interface sounds, generated by tools/SoundGen.java. Rising means on, in or started and falling means off, out or ended.
 * Timbre tells who it is about: your own controls, other people, screen sharing, or a bell that asks for attention.
 */
AV.sound = (function () {
  const SOUND_FILES = {
    mute: "/assets/audio/interface/mute.mp3",
    unmute: "/assets/audio/interface/unmute.mp3",
    deafen: "/assets/audio/interface/deafen.mp3",
    undeafen: "/assets/audio/interface/undeafen.mp3",
    peerMuted: "/assets/audio/interface/peer-muted.mp3",
    peerUnmuted: "/assets/audio/interface/peer-unmuted.mp3",
    error: "/assets/audio/interface/error.mp3",
    join: "/assets/audio/calls/call-joined.mp3",
    leave: "/assets/audio/calls/call-ended.mp3",
    busy: "/assets/audio/calls/call-busy.mp3",
    peerJoin: "/assets/audio/calls/peer-joined.mp3",
    peerLeave: "/assets/audio/calls/peer-left.mp3",
    message: "/assets/audio/notifications/message-received.mp3",
    missed: "/assets/audio/notifications/call-missed.mp3",
    connected: "/assets/audio/notifications/network-connected.mp3",
    streamStart: "/assets/audio/notifications/stream-started.mp3",
    streamStop: "/assets/audio/notifications/stream-stopped.mp3",
    viewerJoin: "/assets/audio/notifications/viewer-joined.mp3",
    viewerLeave: "/assets/audio/notifications/viewer-left.mp3",
  };
  // A mention or a direct message is the same bell a fifth higher, so it reads as "for you" without a new sound to learn.
  const VARIANTS = { mention: { of: "message", rate: 1.5 } };
  // About other people, not about what you did: a deafened user asked for silence, so these stay quiet.
  const AMBIENT = new Set(["peerJoin", "peerLeave", "message", "mention", "streamStart", "streamStop", "viewerJoin", "viewerLeave"]);
  // A burst of messages or repeated failures is heard once, not as a machine gun.
  const MIN_GAP_MS = { message: 1500, mention: 1500, error: 1000 };
  const DEFAULT_GAP_MS = 150;

  const bufferCache = new Map();
  const lastPlayed = new Map();

  async function load(ctx, url) {
    if (bufferCache.has(url)) return bufferCache.get(url);
    try {
      const resp = await fetch(url, { cache: "no-store" });
      const data = await resp.arrayBuffer();
      const decoded = await ctx.decodeAudioData(data);
      bufferCache.set(url, decoded);
      return decoded;
    } catch (e) {
      return null;
    }
  }

  // Preload sound files in the background once the page has loaded
  window.addEventListener("DOMContentLoaded", () => {
    setTimeout(() => {
      try {
        const ctx = AV.cueContext();
        Object.values(SOUND_FILES).forEach((url) => load(ctx, url));
      } catch (ignored) {}
    }, 1500);
  });

  function play(name) {
    const s = (AV.state && AV.state.settings) || {};
    const ctx = AV.cueContext();
    const variant = VARIANTS[name];
    const url = SOUND_FILES[variant ? variant.of : name];
    const playBuf = (buf) => {
      if (!buf) return;
      const src = ctx.createBufferSource();
      src.buffer = buf;
      if (variant) src.playbackRate.value = variant.rate;
      const gain = ctx.createGain();
      gain.gain.value = Number(s["sounds.volume"] ?? 100) / 100;
      src.connect(gain);
      gain.connect(ctx.destination);
      src.start();
    };
    if (bufferCache.has(url)) playBuf(bufferCache.get(url));
    else load(ctx, url).then(playBuf);
  }

  function sound(name) {
    const s = AV.state && AV.state.settings;
    if (!s || s["sounds.enabled"] !== "true" || !(SOUND_FILES[name] || VARIANTS[name])) return;
    if (AMBIENT.has(name) && AV.rtc && AV.rtc.deafened) return;
    const now = performance.now();
    if (now - (lastPlayed.get(name) ?? -Infinity) < (MIN_GAP_MS[name] ?? DEFAULT_GAP_MS)) return;
    lastPlayed.set(name, now);
    play(name);
  }

  // The settings test: plays even with the sounds turned off, because the person asked for it.
  sound.preview = (name) => { if (SOUND_FILES[name] || VARIANTS[name]) play(name); };
  return sound;
})();

(function () {
  /* The official credit: never a redrawn logo, and always leading to the site, in the person's own browser. */
  AV.openBrandSite = (e) => {
    e.preventDefault();
    AV.api("POST", "/api/system/open", { url: "https://angatusistemas.com.br" }).catch(AV.fail);
  };
  AV.brandMark = (classes) => AV.el("a", { class: "brand-mark " + classes, href: "https://angatusistemas.com.br", target: "_blank", rel: "noopener",
    title: "Abrir o site da Angatu Sistemas", onclick: AV.openBrandSite },
    AV.el("span", { class: "brand-label" }, "Desenvolvido por"),
    AV.el("img", { class: "brand-on-dark brand-logo", src: "/assets/angatu-sistemas.png", width: 76, height: 26, alt: "Angatu Sistemas", draggable: "false", loading: "lazy", decoding: "async" }),
    AV.el("img", { class: "brand-on-light brand-logo", src: "/assets/angatu-sistemas-escuro.png", width: 76, height: 26, alt: "Angatu Sistemas", draggable: "false", loading: "lazy", decoding: "async" }));
})();
