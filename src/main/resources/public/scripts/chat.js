"use strict";
/* The conversation pane. Every message shown here came from the server: pages are fetched, changes arrive as live events
   and are applied by id. The only local state is what a screen needs between answers: the loaded window of each
   conversation, where it was scrolled, and messages still on their way ("enviando"), matched to the server copy by nonce. */
(function () {
  const E = AV.el;
  const PAGE = 50;
  const GROUP_MS = 7 * 60000;
  const TYPING_SEND_MS = 8000;
  const TYPING_SHOW_MS = 10000;
  const MAX_FILES = 10;
  const MAX_FILE_BYTES = 25 * 1024 * 1024;
  const MAX_IMAGE_SIDE = 2560;
  const NEAR_EDGE = 120;
  const RECENT_KEY = "av.recentEmoji";
  const LONG_TEXT = 2000;
  const LONG_LINES = 40;
  const PREVIEW_BYTES = 512 * 1024;
  // Rows kept in the page for one conversation: older or newer ones leave as pages come in, and return by scrolling.
  const WINDOW = 250;
  const LIGHT_WINDOW = 150;
  const NEAR_ANCHOR = 5;
  const FLASH_MS = 1600;

  const states = new Map();
  const pending = new Map();
  const drafts = new Map();
  const rowCache = new Map();
  const typing = new Map();
  let chat = null;
  let reply = null;
  let editing = null;
  let files = [];
  let mentionNames = new Map();
  let suggest = null;
  let panel = null;
  let typingSentAt = 0;
  let newBelow = 0;
  let atBottom = true;
  let busyOlder = false;
  let busyNewer = false;
  let pinsOpen = false;
  let pinsList = null;
  let pinIndex = 0;
  /* Rows put back on the page are drawn a little later, with their real heights: until the reader moves, the place
     asked for is held while the list settles. */
  let settling = null;

  const $ = (id) => document.getElementById(id);
  const me = () => AV.state.me;
  const isDm = (c) => c.startsWith("dm:");
  const peerOf = (id) => AV.state.peers.find((p) => p.id === id);
  // In a channel the nickname of that server comes first; `fallback` is the name the message itself carries.
  const nameOf = (id, fallback) => AV.people.name(id, chat, fallback);
  const adminOn = () => !!(me().admin && me().admin.active);
  const modern = () => AV.spaces.modern();
  /* The author edits their own; an administrator in admin mode edits anyone's. The server checks the same rule. */
  const canEdit = (m) => m.from === me().id || adminOn();
  const canDelete = (m) => canEdit(m) || AV.spaces.mayDelete(m);
  const canPin = (c) => adminOn() || AV.spaces.mayPin(c);
  const mutedUntil = () => (me().mutedUntil > Date.now() ? me().mutedUntil : 0);
  /* Why nothing can be written here, or null: silenced everywhere, or what the channel's server says. */
  const blocked = () => (mutedUntil() ? { text: "Você está silenciado até " + AV.moment(mutedUntil()) + ".", until: mutedUntil() } : AV.spaces.blocked(chat));
  const maxUpload = () => Math.min(MAX_FILE_BYTES, (AV.state.server && AV.state.server.maxUploadBytes) || MAX_FILE_BYTES);
  const megabytes = (bytes) => Math.floor(bytes / 1048576) + " MB";
  const fmt = { me: null, nameOf: (id) => nameOf(id), openLink: (url) => AV.openLink(url) };
  const profileOf = (id) => AV.openProfileCard(id, { chat });

  function state(c) {
    if (!states.has(c)) states.set(c, { msgs: [], hasOlder: false, hasNewer: false, loaded: false, error: null, anchor: null, unreadFrom: null });
    return states.get(c);
  }

  const pendingOf = (c) => pending.get(c) || [];
  const lastSeq = (s) => (s.msgs.length ? s.msgs[s.msgs.length - 1].seq : 0);

  function merge(s, list) {
    const byId = new Map(s.msgs.map((m) => [m.id, m]));
    list.forEach((m) => byId.set(m.id, m));
    s.msgs = [...byId.values()].sort((a, b) => a.seq - b.seq);
  }

  const windowSize = () => (AV.display.light() ? LIGHT_WINDOW : WINDOW);

  /* Cuts the far side of the window; what leaves comes back from the server when the reader scrolls that way. */
  function trim(s, side) {
    const excess = s.msgs.length - windowSize();
    if (excess <= 0) return;
    if (side === "newer") {
      s.msgs = s.msgs.slice(0, -excess);
      s.hasNewer = true;
    } else {
      s.msgs = s.msgs.slice(excess);
      s.hasOlder = true;
    }
  }

  /* New messages at the end. Someone reading near the top of a full window keeps their place: the newcomers are left
     for the next page down instead of pushing out the rows on screen. */
  function appendLive(c, s, list) {
    const fresh = list.filter((m) => !s.msgs.some((x) => x.id === m.id)).length;
    const excess = s.msgs.length + fresh - windowSize();
    if (excess > 0 && c === chat && !atBottom) {
      const anchor = captureAnchor();
      const at = anchor ? s.msgs.findIndex((x) => x.id === anchor.id) : -1;
      if (at >= 0 && at < excess + NEAR_ANCHOR) {
        s.hasNewer = true;
        return;
      }
    }
    merge(s, list);
    trim(s, "older");
  }

  async function page(c, params) {
    const q = new URLSearchParams({ chat: c, limit: String(PAGE), ...params });
    const res = await AV.api("GET", "/api/messages?" + q);
    applyReceipts(c, res.receipts || []);
    return res.messages || [];
  }

  /* ---- ticks: sending, sent, delivered, read ---- */

  const receipts = new Map();
  const shownTick = new Map();

  function applyReceipts(c, list) {
    if (!receipts.has(c)) receipts.set(c, new Map());
    const map = receipts.get(c);
    list.forEach((r) => {
      if (!r || !r.person) return;
      const old = map.get(r.person) || { d: 0, r: 0 };
      map.set(r.person, { d: Math.max(old.d, r.d || 0), r: Math.max(old.r, r.r || 0) });
    });
  }

  /* A direct message follows the other person; in a group, the ticks turn blue once someone has read it, and the
     tooltip says who. Never shown on other people's messages. */
  function tickOf(m) {
    if (m.from !== me().id) return null;
    const others = [...(receipts.get(m.chat) || new Map()).entries()].filter(([person]) => person !== me().id);
    if (isDm(m.chat)) {
      const o = (receipts.get(m.chat) || new Map()).get(m.chat.slice(3)) || { d: 0, r: 0 };
      if (o.r >= m.seq) return { state: "read", title: "Lida" };
      if (o.d >= m.seq) return { state: "delivered", title: "Entregue" };
      return { state: "sent", title: "Enviada" };
    }
    const readers = others.filter(([, v]) => v.r >= m.seq).map(([person]) => nameOf(person));
    const got = others.filter(([, v]) => v.d >= m.seq).length;
    if (readers.length) return { state: "read", title: "Vista por " + readers.slice(0, 10).join(", ") + (readers.length > 10 ? " e mais " + (readers.length - 10) : "") };
    if (got) return { state: "delivered", title: got === 1 ? "Entregue a 1 pessoa" : "Entregue a " + got + " pessoas" };
    return { state: "sent", title: "Enviada" };
  }

  function tickNode(id, tick) {
    if (!tick) return null;
    const before = shownTick.get(id);
    shownTick.set(id, tick.state);
    const changed = before && before !== tick.state;
    const icon = tick.state === "sending" ? "clock" : tick.state === "failed" ? "alert" : tick.state === "sent" ? "check" : "check2";
    return E("span", { class: "tick tick-" + tick.state + (changed ? " tick-pop" : ""), title: tick.title, "aria-label": tick.title, role: "img" }, AV.icon(icon, "ic-sm"));
  }

  /* ---- selecting and loading ---- */

  function select(c) {
    if (AV.voice.recording()) AV.voice.finish(false);
    if (chat) {
      drafts.set(chat, { text: $("composer").value, names: mentionNames });
      state(chat).anchor = atBottom ? null : captureAnchor();
      state(chat).unreadFrom = null;
    }
    chat = c;
    reply = null;
    editing = null;
    suggest = null;
    panel = null;
    files.forEach(dropFile);
    files = [];
    newBelow = 0;
    const draft = drafts.get(c);
    mentionNames = draft ? draft.names : new Map();
    AV.closeMenu();
    pinsList = null;
    pinIndex = 0;
    renderPins();
    loadPins();
    $("composer").value = draft ? draft.text : "";
    autosize();
    renderComposer();
    const s = state(c);
    if (s.loaded) {
      render();
      restoreAnchor(s.anchor);
      refreshTail(c);
      markRead();
    } else {
      render();
      load(c);
    }
  }

  // Whoever needs the page of a conversation (a jump to one of its messages) waits on the same request.
  function load(c) {
    const s = state(c);
    s.loading = fetchLatest(c);
    return s.loading;
  }

  async function fetchLatest(c) {
    const s = state(c);
    s.error = null;
    try {
      const msgs = await page(c, {});
      s.msgs = msgs;
      s.hasOlder = msgs.length === PAGE;
      s.hasNewer = false;
      s.loaded = true;
      s.unreadFrom = firstUnread(c, msgs);
    } catch (e) {
      s.error = e.message;
    }
    if (c !== chat) return;
    render();
    const divider = s.unreadFrom && document.querySelector('[data-id="' + CSS.escape(s.unreadFrom) + '"]');
    if (divider) scrollToNode(divider, false); else scrollBottom();
    markRead();
    // Live events that came while this page was on its way were not merged into it: catch up once.
    if (s.loaded) refreshTail(c);
  }

  /* Where the "novas" line goes: before the last unread messages from others, as many as the server counted. */
  function firstUnread(c, msgs) {
    const u = (AV.state.unread || {})[c];
    if (!u || !u.count) return null;
    let left = u.count;
    for (let i = msgs.length - 1; i >= 0; i--) {
      if (msgs[i].mine) continue;
      if (--left === 0) return msgs[i].id;
    }
    return msgs.length ? msgs[0].id : null;
  }

  async function refreshTail(c) {
    const s = state(c);
    if (!s.loaded || s.hasNewer) return;
    try {
      const msgs = await page(c, { after: String(lastSeq(s)), limit: "100" });
      // A jump to an older message may have moved the window while this was on its way.
      if (s.hasNewer) return;
      if (msgs.length === 100) { await load(c); return; }
      appendLive(c, s, msgs);
      if (c === chat && msgs.length) render();
    } catch (e) { /* The banner already says the server is unreachable; the page keeps what it has. */ }
  }

  async function loadOlder() {
    const c = chat;
    const s = state(c);
    if (busyOlder || !s.hasOlder || !s.msgs.length) return;
    if (s.olderFailed) return;
    busyOlder = true;
    try {
      const msgs = await page(c, { before: String(s.msgs[0].seq) });
      if (c !== chat) return;
      s.hasOlder = msgs.length === PAGE;
      const anchor = captureAnchor();
      merge(s, msgs);
      trim(s, "newer");
      render();
      restoreAnchor(anchor);
    } catch (e) {
      s.olderFailed = true;
      if (c === chat) render();
    } finally { busyOlder = false; }
  }

  async function loadNewer() {
    const c = chat;
    const s = state(c);
    if (busyNewer || !s.hasNewer) return;
    busyNewer = true;
    try {
      const msgs = await page(c, { after: String(lastSeq(s)) });
      if (c !== chat) return;
      s.hasNewer = msgs.length === PAGE;
      const anchor = captureAnchor();
      merge(s, msgs);
      trim(s, "older");
      render();
      restoreAnchor(anchor);
    } catch (e) { AV.fail(e); } finally { busyNewer = false; }
  }

  /* Shows one message, opening its conversation first when `target` is another one (search results come from any). */
  async function jumpTo(id, seq, target) {
    if (target && target !== chat) AV.selectChat(target);
    const here = chat;
    if (target && here !== target) return;
    const s = state(here);
    // The latest page may still be on its way: it would otherwise replace the window and scroll to the end afterwards.
    await s.loading;
    if (chat !== here) return;
    let node = document.querySelector('.msg[data-id="' + CSS.escape(id) + '"]');
    if (!node && seq) {
      try {
        const msgs = await page(here, { around: String(seq) });
        if (chat !== here) return;
        s.msgs = msgs;
        s.loaded = true;
        s.hasOlder = true;
        s.hasNewer = true;
        render();
        node = document.querySelector('.msg[data-id="' + CSS.escape(id) + '"]');
      } catch (e) { AV.fail(e); return; }
    }
    if (!node) { AV.toast("Essa mensagem não está mais disponível."); return; }
    scrollToNode(node, true);
    node.classList.remove("msg-flash");
    void node.offsetWidth;
    node.classList.add("msg-flash");
    setTimeout(() => node.classList.remove("msg-flash"), FLASH_MS);
    node.focus({ preventScroll: true });
  }

  function jumpToPresent() {
    const s = state(chat);
    if (s.hasNewer) { s.loaded = false; load(chat); } else scrollBottom();
    newBelow = 0;
    renderJump();
  }

  /* ---- scrolling ---- */

  const box = () => $("messages");

  function scrollBottom() {
    settling = null;
    const b = box();
    b.scrollTop = b.scrollHeight;
    atBottom = true;
  }

  const topIn = (node) => node.getBoundingClientRect().top - box().getBoundingClientRect().top + box().scrollTop;

  function scrollToNode(node, center) {
    settling = null;
    const b = box();
    const to = () => { b.scrollTop = topIn(node) - (center ? (b.clientHeight - node.offsetHeight) / 2 : 24); };
    to();
    // Rows that were off screen get their real height only now, which moves the target: aim once more.
    to();
    onScroll();
  }

  function captureAnchor() {
    const b = box();
    for (const node of b.querySelectorAll(".msg[data-id]")) {
      const top = topIn(node);
      if (top + node.offsetHeight > b.scrollTop) return { id: node.dataset.id, offset: top - b.scrollTop };
    }
    return null;
  }


  function restoreAnchor(anchor) {
    settling = anchor;
    if (!anchor) { scrollBottom(); return; }
    const node = box().querySelector('.msg[data-id="' + CSS.escape(anchor.id) + '"]');
    if (node) box().scrollTop = topIn(node) - anchor.offset; else scrollBottom();
    onScroll();
  }

  function onScroll() {
    if (!chat) return;
    const b = box();
    const s = state(chat);
    atBottom = b.scrollHeight - b.scrollTop - b.clientHeight < NEAR_EDGE;
    if (b.scrollTop < 400 && s.hasOlder) loadOlder();
    if (atBottom && s.hasNewer) loadNewer();
    if (atBottom && !s.hasNewer) { newBelow = 0; markRead(); }
    renderJump();
  }

  /* ---- reading ---- */

  function markRead() {
    if (!chat || !AV.display.watching() || !atBottom) return;
    const s = state(chat);
    if (s.hasNewer || !s.msgs.length) return;
    const unread = (AV.state.unread || {})[chat];
    const seq = lastSeq(s);
    if (!unread && s.readSeq >= seq) return;
    s.readSeq = seq;
    if (AV.state.unread) delete AV.state.unread[chat];
    AV.renderNav();
    AV.api("POST", "/api/messages/read", { chat, seq }).catch(() => {});
  }

  /* ---- rendering the list ---- */

  function full(ts) {
    return new Date(ts).toLocaleString("pt-BR", { dateStyle: "full", timeStyle: "short" });
  }

  function intro() {
    const channel = AV.spaces.channel(chat);
    const voice = !!channel && channel.type === "voice";
    const title = channel ? (voice ? "" : "#") + channel.name : isDm(chat) ? nameOf(chat.slice(3)) : (AV.state.groups.find((g) => g.id === chat) || { name: "conversa" }).name;
    const icon = channel ? (voice ? "volume" : "hash") : chat === "publico" ? "network" : "users";
    const beginning = isDm(chat) ? "Este é o começo da sua conversa com " + title + "." : "Este é o começo da conversa " + (voice ? "do canal de voz " : "em ") + title + ".";
    return E("div", { class: "chat-intro" },
      isDm(chat) ? AV.avatar(chat.slice(3), title, "avatar-lg") : E("div", { class: "chat-intro-icon" }, AV.icon(icon, "!h-7 !w-7")),
      E("div", { class: "break-words text-xl font-bold" }, isDm(chat) ? title : "Bem-vindo a " + title),
      E("div", { class: "break-words text-muted" }, beginning),
      channel && channel.topic && E("div", { class: "selectable break-words text-muted" }, channel.topic));
  }

  function render() {
    if (!chat) return;
    fmt.me = me().id;
    const s = state(chat);
    const nodes = [];
    if (s.error) {
      nodes.push(E("div", { class: "empty" }, AV.icon("alert", "!h-8 !w-8"), E("div", { class: "font-semibold text-ink" }, "Não foi possível carregar as mensagens."),
        E("div", {}, s.error), E("button", { class: "btn", onclick: () => load(chat) }, "Tentar de novo")));
    } else if (!s.loaded) {
      nodes.push(E("div", { class: "empty" }, E("div", { class: "spinner", "aria-hidden": "true" }), "Carregando mensagens…"));
    } else {
      nodes.push(s.olderFailed ? fixed("older-failed:" + chat, () => E("div", { class: "chat-more" }, "Não foi possível carregar as mensagens anteriores.",
        E("button", { class: "btn btn-sm", onclick: () => { s.olderFailed = false; render(); loadOlder(); } }, "Tentar de novo")))
        : s.hasOlder ? fixed("older", () => E("div", { class: "chat-more" }, E("div", { class: "spinner", "aria-hidden": "true" }), "Carregando mensagens anteriores…"))
          : fixed("intro:" + chat + ":" + JSON.stringify(AV.spaces.channel(chat)), intro));
      let prev = null;
      for (const m of s.msgs) {
        if (!prev || new Date(prev.ts).toDateString() !== new Date(m.ts).toDateString()) {
          const day = AV.day(m.ts);
          nodes.push(fixed("day:" + new Date(m.ts).toDateString() + ":" + day, () => E("div", { class: "day-sep", role: "separator" }, day)));
        }
        if (s.unreadFrom === m.id) nodes.push(fixed("unread", () => E("div", { class: "unread-sep", role: "separator" }, E("span", {}, "Novas"))));
        nodes.push(row(m, prev));
        prev = m;
      }
      if (s.hasNewer) nodes.push(fixed("newer", () => E("div", { class: "chat-more" }, E("div", { class: "spinner", "aria-hidden": "true" }), "Carregando mensagens mais novas…")));
      else pendingOf(chat).forEach((p) => { nodes.push(pendingRow(p, prev)); prev = { from: me().id, ts: p.ts }; });
    }
    const keep = atBottom;
    // Whoever is reading further up stays on the same message when rows above come and go.
    const anchor = keep ? null : captureAnchor();
    const active = document.activeElement;
    const focused = active && active.matches("#msg-list .msg[data-id]") ? active.dataset.id : null;
    AV.place($("msg-list"), nodes);
    // Authors, quoted and mentioned people who left the list of peers still get their names and pictures.
    AV.people.ensure(s.msgs.flatMap((m) => [m.from, m.ref && m.ref.from, ...(m.mentions || [])]));
    if (keep && !s.hasNewer && s.loaded) scrollBottom();
    else if (anchor) holdAnchor(anchor);
    // A focused row that was built again, or moved, keeps the keyboard.
    if (focused && document.activeElement === document.body) {
      const again = $("msg-list").querySelector('.msg[data-id="' + CSS.escape(focused) + '"]');
      if (again) again.focus({ preventScroll: true });
    }
    markTabStop();
    forgetOldRows();
    renderJump();
    renderTyping();
  }

  /* Live events can come in bursts: one drawing per frame is enough, and none while the window is hidden. */
  const renderSoon = () => AV.frame("conversation", render);

  function holdAnchor(anchor) {
    const node = box().querySelector('.msg[data-id="' + CSS.escape(anchor.id) + '"]');
    if (!node) return;
    const top = topIn(node) - anchor.offset;
    if (Math.abs(top - box().scrollTop) > 1) box().scrollTop = top;
  }

  /* A change of the layout around the conversation (the room of a shared screen, its divider) must not move what the
     reader is looking at: the end stays the end, and further up the same message stays in place. */
  function keepPosition(change) {
    const anchor = chat && !atBottom ? captureAnchor() : null;
    change();
    if (!chat) return;
    settling = anchor;
    if (anchor) holdAnchor(anchor);
    else if (atBottom) scrollBottom();
  }

  /* One message at a time is in the Tab order (the focused one, or else the last); the arrows move between them. */
  let tabStop = null;
  function markTabStop(next) {
    const wanted = next || (tabStop && tabStop.isConnected && tabStop.contains(document.activeElement) ? tabStop : [...$("msg-list").querySelectorAll(".msg[data-id]")].pop());
    if (tabStop && tabStop !== wanted) tabStop.tabIndex = -1;
    tabStop = wanted || null;
    if (tabStop) tabStop.tabIndex = 0;
  }

  function onListKey(e) {
    const row = e.target;
    if (!row.matches || !row.matches(".msg[data-id]")) return;
    const rows = [...$("msg-list").querySelectorAll(".msg[data-id]")];
    const at = rows.indexOf(row);
    const to = e.key === "ArrowUp" ? rows[at - 1] : e.key === "ArrowDown" ? rows[at + 1] : e.key === "Home" ? rows[0] : e.key === "End" ? rows[rows.length - 1] : null;
    if (to) {
      e.preventDefault();
      markTabStop(to);
      to.focus();
    } else if (e.key === "Enter") {
      e.preventDefault();
      const m = state(chat).msgs.find((x) => x.id === row.dataset.id);
      const r = row.getBoundingClientRect();
      if (m) openMenu(m, r.left + 64, r.top + Math.min(40, r.height));
    } else if (e.key === "Escape") {
      e.preventDefault();
      $("composer").focus();
    }
  }

  /* Rows of other conversations are kept for a quick return, up to twice the window: past that the oldest go. */
  function forgetOldRows() {
    const limit = windowSize() * 2;
    if (rowCache.size <= limit) return;
    for (const [id, entry] of rowCache) {
      if (rowCache.size <= limit) break;
      if (!entry.node.isConnected) rowCache.delete(id);
    }
  }

  /* Separators and banners are reused like rows, so that only what changed ever moves in the list. */
  const fixedCache = new Map();
  function fixed(key, build) {
    if (!fixedCache.has(key)) fixedCache.set(key, build());
    return fixedCache.get(key);
  }

  /* A row is rebuilt only when something it shows changed, so images and videos are not loaded again on every event.
     The ticks change often and are painted in place; a row being edited is left alone so the draft is never lost. */
  function row(m, prev) {
    const compact = !!(prev && prev.from === m.from && !m.replyTo && m.ts - prev.ts < GROUP_MS
      && new Date(prev.ts).toDateString() === new Date(m.ts).toDateString());
    const key = [compact, m.edited, m.text, JSON.stringify(m.reactions || []), JSON.stringify(m.embeds || []), JSON.stringify(m.attachments || []),
      JSON.stringify(m.ref || null), m.pinned, editing === m.id, adminOn(), modern(), canDelete(m), AV.avatarVersion(m.from), nameOf(m.from, m.name), AV.spaces.nameColor(m.chat, m.from), m.ref ? quotedName(m.chat, m.ref.from) : "",
      (m.mentions || []).map((id) => nameOf(id)).join()].join("|");
    const cached = rowCache.get(m.id);
    let node;
    if (cached && (cached.key === key || (cached.editing && editing === m.id))) {
      node = cached.node;
      // Reinserted so the order of the map is the order of use.
      rowCache.delete(m.id);
      rowCache.set(m.id, cached);
    } else {
      node = buildRow(m, compact);
      rowCache.delete(m.id);
      rowCache.set(m.id, { key, node, editing: editing === m.id });
    }
    paintTick(node, m);
    return node;
  }

  function paintTick(node, m) {
    const slot = node.querySelector(".tick-slot");
    const tick = tickOf(m);
    if (!slot || !tick) return;
    const sig = tick.state + "|" + tick.title;
    if (slot.dataset.sig === sig) return;
    slot.dataset.sig = sig;
    AV.fill(slot, tickNode(m.id, tick));
  }

  function buildRow(m, compact) {
    const mentioned = (m.mentions || []).includes(me().id) || (m.ref && m.ref.from === me().id && !m.mine);
    const author = nameOf(m.from, m.name);
    const node = E("div", { class: "msg" + (compact ? " msg-compact" : "") + (mentioned ? " msg-mention" : ""), dataset: { id: m.id }, role: "article", tabindex: -1,
      "aria-label": author + ", " + full(m.ts), onfocus: (e) => { if (e.target === node) markTabStop(node); },
      oncontextmenu: (e) => { e.preventDefault(); openMenu(m, e.clientX, e.clientY); } });
    // With a newer server the picture and the name open the profile; with an older one the picture mentions, as before.
    const picture = () => {
      const button = E("button", { class: "msg-avatar", "aria-label": (modern() ? "Ver perfil de " : "Mencionar ") + author, onclick: () => (modern() ? profileOf(m.from) : insertMention(m.from)) });
      button.append(AV.avatar(m.from, author, "", undefined, node));
      return button;
    };
    node.append(...[m.replyTo && refBar(m),
    E("div", { class: "msg-row" },
      compact ? E("span", { class: "msg-gutter-time", title: full(m.ts) }, AV.time(m.ts)) : picture(),
      E("div", { class: "msg-body" },
        !compact && E("div", { class: "msg-head" },
          // The picture beside it is the keyboard's way in; the name is for the pointer.
          modern() ? AV.spaces.paint(E("button", { class: "msg-name", type: "button", tabindex: -1, title: "Ver perfil", onclick: () => profileOf(m.from) }, author), AV.spaces.nameColor(m.chat, m.from))
            : E("span", { class: "msg-name" }, author),
          E("time", { class: "msg-time", datetime: new Date(m.ts).toISOString(), title: full(m.ts) }, AV.day(m.ts) === "Hoje" ? "Hoje às " + AV.time(m.ts) : AV.day(m.ts) + " às " + AV.time(m.ts)),
          m.pinned > 0 && E("span", { class: "msg-pin", title: "Fixada por " + nameOf(m.pinnedBy || m.from) }, AV.icon("pin", "ic-sm"), "Fixada")),
        compact && m.pinned > 0 && E("span", { class: "msg-pin", title: "Fixada por " + nameOf(m.pinnedBy || m.from) }, AV.icon("pin", "ic-sm"), "Fixada"),
        m.forwarded && E("div", { class: "msg-forwarded" }, AV.icon("forward", "ic-sm"), "Encaminhada"),
        editing === m.id ? editBox(m) : m.text && E("div", { class: "msg-text selectable" }, AV.md.render(m.text, fmt),
          m.edited ? E("span", { class: "msg-edited", title: "Editada em " + full(m.edited) }, " (editada)") : null,
          m.from === me().id && E("span", { class: "tick-slot" })),
        attachmentsOf(m), embedsOf(m), !m.text && m.from === me().id && E("div", { class: "msg-ticks" }, E("span", { class: "tick-slot" })), reactionsOf(m))),
    toolbar(m)].filter(Boolean));
    return node;
  }

  // Someone quoted who left every list is still named as their own messages on screen name them.
  const quotedName = (c, id) => nameOf(id, (state(c).msgs.find((x) => x.from === id) || {}).name);

  function refBar(m) {
    const r = m.ref;
    if (!r || r.missing) {
      return E("div", { class: "msg-ref msg-ref-missing" }, E("span", { class: "msg-ref-line" }), AV.icon("x", "ic-sm"), E("em", {}, "A mensagem original foi apagada."));
    }
    const text = AV.md.plain(r.text || "", nameOf) || (r.attachments ? "Clique para ver o anexo" : "");
    return E("button", { class: "msg-ref", title: "Ir para a mensagem respondida", onclick: () => jumpTo(r.id, r.seq) },
      E("span", { class: "msg-ref-line" }), AV.avatar(r.from, quotedName(m.chat, r.from), "avatar-xs"), E("b", {}, "@" + quotedName(m.chat, r.from)),
      E("span", { class: "truncate" }, text));
  }

  function toolbar(m) {
    const mine = m.from === me().id;
    const b = (icon, label, run) => E("button", { class: "btn btn-ghost btn-icon", title: label, "aria-label": label, onclick: (e) => { e.stopPropagation(); run(e); } }, AV.icon(icon, "ic-sm"));
    return E("div", { class: "msg-toolbar card" },
      b("smile", "Adicionar reação", () => openPicker(m)),
      b("reply", "Responder", () => startReply(m)),
      modern() && b("forward", "Encaminhar", () => AV.social.forward(m)),
      canEdit(m) && m.text && b("edit", "Editar", () => startEdit(m)),
      canDelete(m) && b("trash", deleteLabel(m, mine), (e) => remove(m, e.shiftKey)),
      b("more", "Mais opções", (e) => { const r = e.currentTarget.getBoundingClientRect(); openMenu(m, r.left, r.bottom + 4); }));
  }

  const deleteLabel = (m, mine) => (mine || AV.spaces.mayDelete(m) ? "Apagar mensagem" : "Apagar mensagem (administrador)");

  function attachmentsOf(m) {
    const list = m.attachments || [];
    if (!list.length) return null;
    const images = list.filter((a) => a.type.startsWith("image/") && !a.expired);
    return E("div", { class: "msg-files" }, list.map((a) => {
      if (a.expired) return E("div", { class: "att-file att-expired" }, AV.icon("alert", "ic-sm"), E("span", {}, a.name + " — anexo expirado"));
      const src = "/api/files/" + encodeURIComponent(a.id);
      if (a.type.startsWith("image/")) {
        const size = fit(a.width, a.height, 400, 320);
        const button = E("button", { class: "att-media", title: a.name, "aria-label": "Abrir imagem " + a.name, onclick: () => lightbox(images, images.indexOf(a)),
          oncontextmenu: (e) => { e.preventDefault(); e.stopPropagation(); openMenu(m, e.clientX, e.clientY, a, images); } });
        button.append(a.type === "image/gif"
          ? AV.gif({ src, alt: a.name, width: size.w, height: size.h, hover: button })
          : E("img", { src, alt: a.name, width: size.w, height: size.h, loading: "lazy", decoding: "async", draggable: "false" }));
        return button;
      }
      if (a.type.startsWith("video/")) {
        const size = fit(a.width || 640, a.height || 360, 400, 320);
        return E("div", { class: "att-media" }, E("video", { src, controls: true, preload: "metadata", width: size.w, height: size.h }), fileCard(a, true));
      }
      if (/\.(md|markdown|txt)$/i.test(a.name) || /^text\/(markdown|plain)/.test(a.type)) return textCard(a, m);
      if (a.type.startsWith("audio/")) {
        const voice = a.name.startsWith("Mensagem de voz");
        return E("div", { class: "att-audio" }, AV.voice.player(a, { id: m.from, name: nameOf(m.from) }), !voice && fileCard(a, true));
      }
      return fileCard(a, false);
    }));
  }

  function fileCard(a, slim) {
    return E("div", { class: "att-file" + (slim ? " att-file-slim" : "") }, AV.icon("file", "ic-sm"),
      E("div", { class: "min-w-0 flex-1" }, E("div", { class: "truncate font-semibold" }, a.name), E("small", { class: "text-muted" }, AV.bytes(a.size))),
      E("button", { class: "btn btn-ghost btn-icon", title: "Salvar em Downloads", "aria-label": "Salvar " + a.name + " em Downloads", onclick: () => saveFile(a) }, AV.icon("download", "ic-sm")));
  }

  /* A text file shows inside the conversation: Markdown formatted, plain text as it is, long ones folded. */
  function textCard(a, m) {
    const md = /\.(md|markdown)$/i.test(a.name) || a.type.startsWith("text/markdown");
    const body = E("div", { class: "md-file-body msg-text selectable" }, E("div", { class: "chat-more" }, E("div", { class: "spinner", "aria-hidden": "true" }), "Abrindo o texto…"));
    const more = E("button", { class: "linkish md-file-more", hidden: true }, "Mostrar tudo");
    let text = null;
    const shown = (t) => (md ? AV.md.document(t, fmt) : E("pre", { class: "md-plain" }, t));
    const readBtn = E("button", { class: "btn btn-ghost btn-sm", title: "Ler em tela cheia", "aria-label": "Ler " + a.name + " em tela cheia", disabled: true,
      onclick: () => reader(a, text, md) }, AV.icon("maximize", "ic-sm"), E("span", { class: "hidden lg:inline" }, "Tela cheia"));
    const editBtn = m && canEdit(m) ? E("button", { class: "btn btn-ghost btn-sm", title: "Editar o arquivo", "aria-label": "Editar " + a.name, disabled: true, onclick: () => openEditor() }, AV.icon("edit", "ic-sm"), E("span", { class: "hidden sm:inline" }, "Editar")) : null;
    const copy = E("button", { class: "btn btn-ghost btn-sm", title: "Copiar o texto", "aria-label": "Copiar o texto", disabled: true, onclick: () => navigator.clipboard.writeText(text).then(() => AV.toast("Texto copiado.", "ok")) }, AV.icon("copy", "ic-sm"), E("span", { class: "hidden sm:inline" }, "Copiar"));
    const card = E("div", { class: "md-file card" },
      E("div", { class: "md-file-head" }, AV.icon("file", "ic-sm"), E("div", { class: "min-w-0 flex-1 basis-40" }, E("div", { class: "truncate font-semibold" }, a.name), E("small", { class: "text-muted" }, AV.bytes(a.size) + (md ? " · Markdown" : " · Texto"))),
        readBtn, editBtn, copy, E("button", { class: "btn btn-ghost btn-sm", title: "Salvar em Downloads", "aria-label": "Baixar " + a.name, onclick: () => saveFile(a) }, AV.icon("download", "ic-sm"), E("span", { class: "hidden sm:inline" }, "Baixar"))),
      body, more);
    /* Editing in place: the new text goes up as a new version of the same file, which replaces the old one for everyone. */
    function openEditor() {
      const area = E("textarea", { class: "input md-file-editor", spellcheck: "false", "aria-label": "Editar " + a.name });
      area.value = text;
      const status = E("small", { class: "text-muted" }, "Ctrl + Enter salva, Esc cancela.");
      const cancel = () => { card.classList.remove("editing"); AV.fill(body, shown(text)); editBtn.disabled = false; };
      const save = async () => {
        if (area.value === text) { cancel(); return; }
        if (!area.value.trim()) { AV.toast("O arquivo não pode ficar vazio.", "error"); return; }
        status.textContent = "Salvando…";
        area.disabled = true;
        try {
          const up = await upload(new File([area.value], a.name, { type: md ? "text/markdown" : "text/plain" }), () => {});
          accept(await AV.api("PUT", "/api/messages/" + encodeURIComponent(m.id) + "/files/" + encodeURIComponent(a.id), { with: up.id }));
          AV.toast(a.name + " foi atualizado.", "ok");
        } catch (e) {
          area.disabled = false;
          status.textContent = "Ctrl + Enter salva, Esc cancela.";
          AV.fail(e);
        }
      };
      area.addEventListener("keydown", (e) => {
        if (e.key === "Escape") { e.preventDefault(); e.stopPropagation(); cancel(); }
        if (e.key === "Enter" && (e.ctrlKey || e.metaKey)) { e.preventDefault(); save(); }
      });
      card.classList.add("editing", "open");
      editBtn.disabled = true;
      AV.fill(body, area, E("div", { class: "mt-2 flex flex-wrap items-center gap-2" }, status, E("span", { class: "flex-1" }),
        E("button", { class: "btn btn-sm", onclick: cancel }, "Cancelar"), E("button", { class: "btn btn-primary btn-sm", onclick: save }, "Salvar")));
      area.focus();
    }
    more.addEventListener("click", () => { const open = card.classList.toggle("open"); more.textContent = open ? "Mostrar menos" : "Mostrar tudo"; });
    if (a.size > PREVIEW_BYTES) {
      AV.fill(body, E("div", { class: "text-sm text-muted" }, "Arquivo grande demais para mostrar aqui. Baixe para ler."));
      return card;
    }
    AV.whenNear(card, () => fetch("/api/files/" + encodeURIComponent(a.id)).then((r) => { if (!r.ok) throw new Error(); return r.text(); }).then((t) => {
      text = t;
      copy.disabled = false;
      if (editBtn) editBtn.disabled = false;
      AV.fill(body, shown(t));
      readBtn.disabled = false;
      requestAnimationFrame(() => { more.hidden = body.scrollHeight <= body.clientHeight + 4; });
    }).catch(() => AV.fill(body, E("div", { class: "text-sm text-muted" }, "Não foi possível abrir o texto."))));
    return card;
  }

  /* The file on the whole screen, in a reading column: the window goes full screen too, and Esc or Fechar comes back. */
  function reader(a, text, md) {
    if (text == null) return;
    const before = !!document.fullscreenElement;
    let release = null;
    const close = () => {
      overlay.remove();
      release();
      if (!before && document.fullscreenElement) document.exitFullscreen().catch(() => {});
    };
    const copy = E("button", { class: "btn btn-ghost btn-sm", onclick: () => navigator.clipboard.writeText(text).then(() => AV.toast("Texto copiado.", "ok")) }, AV.icon("copy", "ic-sm"), E("span", { class: "hidden sm:inline" }, "Copiar"));
    const words = text.trim() ? text.trim().split(/\s+/).length : 0;
    const overlay = E("div", { class: "reader", role: "dialog", "aria-modal": "true", "aria-label": a.name },
      E("div", { class: "reader-bar" }, AV.icon("file", "ic-sm"),
        E("div", { class: "min-w-0 flex-1" }, E("div", { class: "truncate font-semibold" }, a.name),
          E("small", { class: "text-muted" }, AV.bytes(a.size) + " · " + words.toLocaleString("pt-BR") + " palavras · cerca de " + Math.max(1, Math.round(words / 200)) + " min de leitura")),
        copy,
        E("button", { class: "btn btn-ghost btn-sm", onclick: () => saveFile(a) }, AV.icon("download", "ic-sm"), E("span", { class: "hidden sm:inline" }, "Baixar")),
        E("button", { class: "btn btn-ghost btn-icon", title: "Fechar (Esc)", "aria-label": "Fechar", onclick: close }, AV.icon("x"))),
      E("div", { class: "reader-scroll", tabindex: 0 }, E("article", { class: "reader-page msg-text selectable" }, md ? AV.md.document(text, fmt) : E("pre", { class: "md-plain" }, text))));
    document.getElementById("overlay-root").append(overlay);
    release = AV.layer(overlay, close);
    overlay.querySelector(".reader-scroll").focus();
    if (!before) document.documentElement.requestFullscreen().catch(() => {});
  }

  async function saveFile(a) {
    try {
      await AV.api("POST", "/api/files/" + encodeURIComponent(a.id) + "/save", { name: a.name });
      AV.toast(a.name + " foi salvo em Downloads.", "ok");
    } catch (e) { AV.fail(e); }
  }

  function fit(w, h, maxW, maxH) {
    if (!w || !h) return { w: maxW, h: Math.round(maxW * 0.6) };
    const k = Math.min(1, maxW / w, maxH / h);
    return { w: Math.max(1, Math.round(w * k)), h: Math.max(1, Math.round(h * k)) };
  }

  function embedsOf(m) {
    const list = m.embeds || [];
    if (!list.length) return null;
    return list.map((em, i) => {
      const size = em.image ? fit(em.imageWidth || 400, em.imageHeight || 210, 400, 300) : null;
      const node = E("div", { class: "embed" },
        em.site && E("div", { class: "embed-site" }, em.site),
        em.title && E("a", { class: "embed-title md-link", href: em.url, onclick: (e) => { e.preventDefault(); AV.openLink(em.url); } }, em.title),
        em.description && E("div", { class: "embed-desc" }, em.description));
      if (em.image) node.append(embedImage("/api/embeds/" + encodeURIComponent(m.id) + "/" + i, em, size, node));
      if (/^#[0-9a-fA-F]{6}$/.test(em.color || "")) node.style.borderLeftColor = em.color;
      return node;
    });
  }

  /* The server only says that there is a picture; a link straight to a GIF is the one that is known to move. */
  function embedImage(src, em, size, card) {
    if (/\.gif(?:[?#]|$)/i.test(em.url || "")) return AV.gif({ src, alt: em.title || "", width: size.w, height: size.h, class: "embed-img", hover: card, onerror: (e) => e.target.parentElement.remove() });
    return E("img", { class: "embed-img", src, alt: em.title || "", width: size.w, height: size.h, loading: "lazy", decoding: "async", draggable: "false", onerror: (e) => e.target.remove() });
  }

  function reactionsOf(m) {
    const list = m.reactions || [];
    if (!list.length) return null;
    return E("div", { class: "reactions" }, list.map((r) => {
      const mine = (r.users || []).includes(me().id);
      const who = (r.users || []).slice(0, 12).map((id) => nameOf(id)).join(", ") + (r.count > 12 ? " e mais " + (r.count - 12) : "");
      return E("button", { class: "react" + (mine ? " on" : ""), "aria-pressed": String(mine), title: who + " reagiu com " + r.emoji, "aria-label": r.emoji + " " + r.count + ": " + who,
        onclick: () => react(m, r.emoji, !mine) }, E("span", { class: "react-emoji" }, r.emoji), E("span", {}, r.count));
    }), E("button", { class: "react react-add", title: "Adicionar reação", "aria-label": "Adicionar reação", onclick: () => openPicker(m) }, AV.icon("smile", "ic-sm")));
  }

  function pendingRow(p, prev) {
    const compact = !!(prev && prev.from === me().id && !p.replyTo && p.ts - prev.ts < GROUP_MS);
    const failed = p.status === "failed";
    return E("div", { class: "msg" + (compact ? " msg-compact" : "") + (failed ? " msg-failed" : " msg-pending"), dataset: { nonce: p.nonce } },
      p.replyTo && p.ref && E("div", { class: "msg-ref" }, E("span", { class: "msg-ref-line" }), E("b", {}, "@" + nameOf(p.ref.from)), E("span", { class: "truncate" }, AV.md.plain(p.ref.text || "", nameOf))),
      E("div", { class: "msg-row" },
        compact ? E("span", { class: "msg-gutter-time" }, AV.time(p.ts)) : E("div", { class: "msg-avatar" }, AV.avatar(me().id, me().name)),
        E("div", { class: "msg-body" },
          !compact && E("div", { class: "msg-head" }, E("span", { class: "msg-name" }, me().name), E("span", { class: "msg-time" }, failed ? "Não enviada" : "Enviando…")),
          p.text && E("div", { class: "msg-text" }, AV.md.render(p.text, fmt), tickNode("p:" + p.nonce, failed ? { state: "failed", title: "Não enviada" } : { state: "sending", title: "Enviando" })),
          !p.text && E("div", { class: "msg-ticks" }, tickNode("p:" + p.nonce, failed ? { state: "failed", title: "Não enviada" } : { state: "sending", title: "Enviando" })),
          p.voice ? E("div", { class: "text-sm text-muted" }, AV.icon("mic", "ic-sm"), " Mensagem de voz")
            : p.upload ? E("div", { class: "text-sm text-muted" }, AV.icon("file", "ic-sm"), " Texto longo, enviado como " + p.upload.name)
            : p.files.length > 0 && E("div", { class: "text-sm text-muted" }, p.files.length === 1 ? "1 anexo" : p.files.length + " anexos"),
          failed && E("div", { class: "msg-fail" }, AV.icon("alert", "ic-sm"), E("span", {}, p.error || "Não foi possível enviar."),
            E("button", { class: "btn btn-sm", onclick: () => deliver(p) }, "Tentar de novo"),
            E("button", { class: "btn btn-ghost btn-sm", onclick: () => { pending.set(chat, pendingOf(chat).filter((x) => x !== p)); render(); } }, "Descartar")))));
  }

  function renderJump() {
    const s = chat ? state(chat) : null;
    const bar = $("chat-jump");
    const kind = !s ? "" : newBelow > 0 && !atBottom ? "new:" + newBelow : s.hasNewer ? "old" : !atBottom && farFromEnd() ? "up" : "";
    if (bar.dataset.kind === kind) return;
    bar.dataset.kind = kind;
    bar.hidden = !kind;
    const say = (sentence, label, primary) => AV.fill(bar, E("span", { class: "min-w-0 flex-1 truncate" }, sentence),
      E("button", { class: "btn btn-sm" + (primary ? " btn-primary" : ""), onclick: jumpToPresent }, AV.icon("arrow-down", "ic-sm"), label));
    if (kind === "old") say("Você está vendo mensagens antigas.", "Ir para o presente");
    else if (kind === "up") say("Você está vendo mensagens anteriores.", "Ir para a mais recente");
    else if (kind) say(newBelow === 1 ? "1 nova mensagem" : newBelow + " novas mensagens", "Ver agora", true);
  }

  /* More than half a screen above the end: worth offering the way back. */
  function farFromEnd() {
    const b = box();
    return b.scrollHeight - b.scrollTop - b.clientHeight > Math.max(300, b.clientHeight * 0.5);
  }

  function renderTyping() {
    const line = $("typing-line");
    const now = Date.now();
    const who = [...((typing.get(chat) || new Map()).entries())].filter(([, t]) => t.until > now).map(([, t]) => t.name);
    const text = !who.length ? "" : who.length === 1 ? who[0] + " está digitando…" : who.length <= 3 ? who.slice(0, -1).join(", ") + " e " + who[who.length - 1] + " estão digitando…" : "Várias pessoas estão digitando…";
    if (line.textContent === text) return;
    AV.fill(line, text && E("span", { class: "typing-dots", "aria-hidden": "true" }, E("i"), E("i"), E("i")), text);
  }

  /* ---- writing ---- */

  function autosize() {
    const c = $("composer");
    c.style.height = "auto";
    c.style.height = Math.min(c.scrollHeight, 220) + "px";
  }

  function renderComposer() {
    const block = chat ? blocked() : null;
    const closed = !!block;
    const c = $("composer");
    c.disabled = closed;
    $("btn-send").disabled = closed;
    $("btn-attach").disabled = closed;
    $("btn-mic").disabled = closed;
    $("btn-emoji").disabled = closed;
    syncSendButton();
    if (block) c.placeholder = block.text;
    AV.fill($("composer-reply"), reply && [
      E("span", { class: "flex-1 truncate" }, "Respondendo a ", E("b", {}, nameOf(reply.from))),
      E("button", { class: "btn btn-ghost btn-icon !h-7 !w-7", title: "Cancelar resposta", "aria-label": "Cancelar resposta", onclick: cancelReply }, AV.icon("x", "ic-sm"))]);
    $("composer-reply").hidden = !reply;
    renderFiles();
    renderSuggest();
    renderPanel();
    clearTimeout(mutedTimer);
    // Being silenced ends on its own: the composer opens again at that moment, even without a word from the server.
    if (block && block.until) mutedTimer = setTimeout(() => { renderComposer(); AV.renderHeaderSoon(); }, Math.min(2 ** 31 - 1, block.until - Date.now() + 500));
  }

  let mutedTimer = 0;

  function dropFile(f) {
    if (f.xhr && f.status !== "done") f.xhr.abort();
    if (f.preview) URL.revokeObjectURL(f.preview);
  }

  function renderFiles() {
    AV.fill($("composer-files"), files.map((f) => E("div", { class: "file-chip" + (f.status === "error" ? " error" : "") },
      f.preview ? filePreview(f) : AV.icon("file", "ic-sm"),
      E("div", { class: "min-w-0 flex-1" }, E("div", { class: "truncate text-sm font-semibold" }, f.name),
        E("small", { class: f.status === "error" ? "text-danger" : "text-muted" }, f.status === "error" ? f.error : f.status === "done" ? AV.bytes(f.size) : f.status === "preparing" ? "Preparando…" : "Enviando " + Math.round(f.progress * 100) + "%"),
        f.status === "uploading" && E("div", { class: "progress mt-1" }, E("i", { style: "width:" + Math.round(f.progress * 100) + "%" }))),
      E("button", { class: "btn btn-ghost btn-icon !h-7 !w-7", title: "Remover anexo", "aria-label": "Remover " + f.name, onclick: () => { dropFile(f); files = files.filter((x) => x !== f); renderComposer(); } }, AV.icon("x", "ic-sm")))));
    $("composer-files").hidden = files.length === 0;
    syncSendButton();
  }

  function filePreview(f) {
    if (!f.node) {
      f.node = f.type === "image/gif" ? AV.gif({ src: f.preview, alt: "", width: 40, height: 40, class: "file-thumb", badge: false })
        : E("img", { class: "file-thumb", src: f.preview, alt: "", decoding: "async", draggable: "false" });
    }
    return f.node;
  }

  /* As in phone messengers: an empty composer offers the microphone, anything typed or attached offers send. */
  function syncSendButton() {
    $("composer-box").classList.toggle("has-content", !!($("composer").value.trim() || files.length));
  }

  function startReply(m) {
    const block = blocked();
    if (block) { AV.toast(block.text); return; }
    reply = { id: m.id, from: m.from, text: m.text, seq: m.seq };
    editing = null;
    renderComposer();
    $("composer").focus();
  }

  function cancelReply() {
    reply = null;
    renderComposer();
  }

  /* People are typed as @Name and travel as <@id>: the names chosen in this draft are remembered to convert them back. */
  function encodeMentions(text, names) {
    let out = text;
    [...names.entries()].sort((a, b) => b[0].length - a[0].length).forEach(([name, id]) => {
      const escaped = name.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
      out = out.replace(new RegExp("(^|[^\\p{L}\\p{N}_.@])@" + escaped + "(?![\\p{L}\\p{N}_])", "gu"), (_, lead) => lead + "<@" + id + ">");
    });
    return AV.emoji.shortcodes(out);
  }

  function decodeMentions(text, names) {
    return text.replace(/<@([0-9a-f]{20})>/g, (_, id) => { const n = nameOf(id); names.set(n, id); return "@" + n; });
  }

  function insertMention(id) {
    const c = $("composer");
    const name = nameOf(id);
    mentionNames.set(name, id);
    c.setRangeText("@" + name + " ", c.selectionStart, c.selectionEnd, "end");
    c.focus();
    autosize();
  }

  async function send() {
    const c = $("composer");
    if (suggest) { pickSuggest(); return; }
    if (files.some((f) => f.status === "uploading" || f.status === "preparing")) { AV.toast("Espere os anexos terminarem de enviar."); return; }
    if (files.some((f) => f.status === "error")) { AV.toast("Remova os anexos que falharam antes de enviar."); return; }
    const typed = c.value.trim();
    /* A long text travels as a formatted .md file, which the conversation shows with copy and download, as people expect. */
    const long = typed.length > LONG_TEXT || typed.split("\n").length > LONG_LINES;
    const text = long ? "" : encodeMentions(typed, mentionNames);
    const ready = files.filter((f) => f.status === "done");
    if (!typed && !ready.length) return;
    const fileName = long ? await askFileName(typed) : null;
    if (long && !fileName) return;
    const p = { nonce: crypto.randomUUID(), chat, text, replyTo: reply ? reply.id : null, ref: reply, files: ready.map((f) => f.att.id), ts: Date.now(), status: "sending",
      upload: long ? new File([AV.emoji.shortcodes(typed)], fileName, { type: "text/markdown" }) : null };
    pending.set(chat, [...pendingOf(chat), p]);
    c.value = "";
    drafts.delete(chat);
    reply = null;
    files.forEach(dropFile);
    files = [];
    mentionNames = new Map();
    typingSentAt = 0;
    autosize();
    renderComposer();
    const s = state(chat);
    if (s.hasNewer) { s.loaded = false; await load(chat); }
    atBottom = true;
    render();
    scrollBottom();
    deliver(p);
  }

  /* A retry reuses the nonce, so the server can never store the same message twice. */
  async function deliver(p) {
    p.status = "sending";
    if (p.chat === chat) render();
    try {
      if (p.upload && !p.uploaded) { p.files = [...p.files, (await upload(p.upload, () => {})).id]; p.uploaded = true; }
      const m = await AV.api("POST", "/api/messages", { chat: p.chat, text: p.text, nonce: p.nonce, replyTo: p.replyTo, attachments: p.files });
      accept(m);
    } catch (e) {
      p.status = "failed";
      p.error = e.message;
      p.offline = !e.status || e.status === 503;
      AV.sound("error");
      if (p.chat === chat) render();
    }
  }

  /* `draw` is render for what the person just did, renderSoon for what arrives on its own. */
  function accept(m, draw = render) {
    const list = pendingOf(m.chat);
    if (m.nonce && list.some((p) => p.nonce === m.nonce)) pending.set(m.chat, list.filter((p) => p.nonce !== m.nonce));
    const s = states.get(m.chat);
    if (s && s.loaded) {
      if (s.msgs.some((x) => x.id === m.id)) merge(s, [m]);
      else if (!s.hasNewer) appendLive(m.chat, s, [m]);
    }
    if (m.chat === chat) draw();
  }

  /* The name of a long text's file: suggested from its title or first line, always ending in .md, never with folder characters. */
  function suggestName(text) {
    const first = (text.split("\n").find((l) => l.trim()) || "").replace(/^#+\s*/, "").replace(/[*_~`|>]/g, "");
    return cleanName(first.slice(0, 50)) || "mensagem";
  }

  function cleanName(name) {
    return name.replace(/\.md$/i, "").replace(/[\\/:*?"<>|\u0000-\u001f]/g, "").replace(/\s+/g, " ").trim().replace(/[. ]+$/, "").slice(0, 80);
  }

  function askFileName(text) {
    return new Promise((resolve) => {
      let done = false;
      const finish = (value) => { if (!done) { done = true; resolve(value); } };
      const input = E("input", { class: "input", maxlength: 80, "aria-label": "Nome do arquivo", value: suggestName(text) });
      const confirm = (close) => {
        const name = cleanName(input.value);
        if (!name) { AV.toast("Dê um nome ao arquivo.", "error"); return; }
        finish(name + ".md");
        close();
      };
      AV.modal("Nome do arquivo", (body, closeIt) => {
        body.append(E("p", { class: "mb-3 text-sm text-muted" }, "O texto é longo e vai como um arquivo Markdown, mostrado formatado na conversa."),
          E("div", { class: "flex items-center gap-2" }, input, E("span", { class: "text-muted" }, ".md")));
        input.addEventListener("keydown", (e) => { if (e.key === "Enter") { e.preventDefault(); confirm(closeIt); } });
      }, [
        { label: "Cancelar", run: (c) => c() },
        { label: "Enviar", primary: true, run: (c) => confirm(c) },
      ], () => finish(null));
      input.select();
    });
  }

  /* A finished recording is sent at once, as its own message, keeping the reply it was recorded for. */
  async function sendVoice(file) {
    const target = chat;
    const s = state(target);
    if (s.hasNewer) { s.loaded = false; await load(target); }
    const p = { nonce: crypto.randomUUID(), chat: target, text: "", replyTo: reply ? reply.id : null, ref: reply, files: [], upload: file, voice: true, ts: Date.now(), status: "sending" };
    reply = null;
    renderComposer();
    pending.set(target, [...pendingOf(target), p]);
    atBottom = true;
    render();
    scrollBottom();
    deliver(p);
  }

  function startEdit(m) {
    if (!canEdit(m)) return;
    editing = m.id;
    render();
    const area = document.querySelector('.msg[data-id="' + CSS.escape(m.id) + '"] textarea');
    if (area) { area.focus(); area.setSelectionRange(area.value.length, area.value.length); }
  }

  function editBox(m) {
    const names = new Map();
    const area = E("textarea", { class: "input msg-edit", spellcheck: "false", rows: 1, maxlength: 4000, "aria-label": "Editar mensagem" });
    area.value = decodeMentions(m.text || "", names);
    const size = () => { area.style.height = "auto"; area.style.height = Math.min(area.scrollHeight, 300) + "px"; };
    const cancel = () => { editing = null; render(); $("composer").focus(); };
    const save = async () => {
      const text = encodeMentions(area.value.trim(), names);
      if (text === m.text) { cancel(); return; }
      if (!text && !(m.attachments || []).length) { editing = null; remove(m, false); return; }
      try {
        accept(await AV.api("PATCH", "/api/messages/" + encodeURIComponent(m.id), { text }));
        editing = null;
        render();
        $("composer").focus();
      } catch (e) { AV.fail(e); }
    };
    area.addEventListener("input", size);
    area.addEventListener("keydown", (e) => {
      if (e.key === "Escape") { e.preventDefault(); e.stopPropagation(); cancel(); }
      if (e.key === "Enter" && !e.shiftKey && !e.isComposing) { e.preventDefault(); save(); }
    });
    requestAnimationFrame(size);
    return E("div", { class: "msg-edit-box" }, area,
      E("small", { class: "text-muted" }, "Esc para ", E("button", { class: "linkish", onclick: cancel }, "cancelar"), " · Enter para ", E("button", { class: "linkish", onclick: save }, "salvar")));
  }

  async function remove(m, skipConfirm) {
    if (!skipConfirm && !(await AV.confirm("Apagar mensagem?", "Ela some para todos e não pode ser recuperada.", "Apagar", true))) return;
    try {
      await AV.api("DELETE", "/api/messages/" + encodeURIComponent(m.id));
      dropMessage(m.chat, m.id);
    } catch (e) { AV.fail(e); }
  }

  async function react(m, emoji, on) {
    try {
      accept(await AV.api("PUT", "/api/messages/" + encodeURIComponent(m.id) + "/reactions", { emoji, on }));
      if (on) rememberEmoji(emoji);
    } catch (e) { AV.fail(e); }
  }

  function sendTyping() {
    const now = Date.now();
    if (!$("composer").value.trim() || now - typingSentAt < TYPING_SEND_MS) return;
    typingSentAt = now;
    AV.api("POST", "/api/messages/typing", { chat }).catch(() => {});
  }

  /* ---- autocomplete: @people and :emoji ---- */

  function participants() {
    if (isDm(chat)) return [chat.slice(3)].filter(peerOf);
    const space = AV.spaces.ofChannel(chat);
    if (space) {
      const members = AV.spaces.cachedMembers(space.id) || [];
      return members.filter((m) => m.id !== me().id).sort((a, b) => Number(b.online) - Number(a.online) || nameOf(a.id).localeCompare(nameOf(b.id), "pt-BR")).map((m) => m.id);
    }
    const peers = [...AV.state.peers].sort((a, b) => Number(b.online) - Number(a.online) || a.name.localeCompare(b.name));
    const inGroup = chat === "publico" ? peers : peers.filter((p) => p.groups.includes(chat) || !p.online);
    return inGroup.map((p) => p.id);
  }

  function updateSuggest() {
    const c = $("composer");
    const before = c.value.slice(0, c.selectionStart);
    let m;
    if ((m = /(^|\s)@([^@\n]{0,32})$/.exec(before))) {
      const q = AV.emoji.fold(m[2]);
      const items = participants().filter((id) => AV.emoji.fold(nameOf(id)).includes(q)).slice(0, 8)
        .map((id) => ({ label: nameOf(id), id, avatar: true }));
      suggest = items.length ? { kind: "mention", items, index: 0, start: before.length - m[2].length - 1 } : null;
    } else if ((m = /(^|\s):([a-z0-9_]{2,30})$/i.exec(before))) {
      const items = AV.emoji.search(m[2], 8).map((e) => ({ label: ":" + e.code + ":", char: e.char }));
      suggest = items.length ? { kind: "emoji", items, index: 0, start: before.length - m[2].length - 1 } : null;
    } else {
      suggest = null;
    }
    renderSuggest();
  }

  function renderSuggest() {
    const host = $("composer-suggest");
    host.hidden = !suggest;
    if (!suggest) { host.replaceChildren(); return; }
    AV.fill(host, E("div", { class: "suggest-title" }, suggest.kind === "mention" ? "Pessoas" : "Emojis"),
      suggest.items.map((it, i) => E("button", { class: "suggest-item", role: "option", "aria-selected": String(i === suggest.index),
        onmousedown: (e) => { e.preventDefault(); suggest.index = i; pickSuggest(); } },
      it.avatar ? AV.avatar(it.id, it.label, "avatar-xs") : E("span", { class: "text-lg" }, it.char), E("span", { class: "truncate" }, it.label))));
  }

  function pickSuggest() {
    const c = $("composer");
    const it = suggest.items[suggest.index];
    const insert = suggest.kind === "mention" ? "@" + it.label + " " : it.char + " ";
    if (suggest.kind === "mention") mentionNames.set(it.label, it.id);
    c.setRangeText(insert, suggest.start, c.selectionStart, "end");
    suggest = null;
    renderSuggest();
    autosize();
    c.focus();
  }

  /* ---- emoji panel (in the composer area, not floating) ---- */

  function recentEmoji() {
    try { return JSON.parse(localStorage.getItem(RECENT_KEY) || "[]").slice(0, 16); } catch (e) { return []; }
  }

  function rememberEmoji(char) {
    try { localStorage.setItem(RECENT_KEY, JSON.stringify([char, ...recentEmoji().filter((x) => x !== char)].slice(0, 16))); } catch (e) { /* only a convenience */ }
  }

  function openPicker(m) {
    panel = { target: m || null, query: "" };
    renderPanel();
    const input = $("emoji-panel").querySelector("input");
    if (input) input.focus();
  }

  function closePicker() {
    panel = null;
    renderPanel();
  }

  function renderPanel() {
    const host = $("emoji-panel");
    host.hidden = !panel;
    if (!panel) { host.replaceChildren(); return; }
    const choose = (char) => {
      if (panel.target) { const target = panel.target; closePicker(); react(target, char, true); return; }
      rememberEmoji(char);
      const c = $("composer");
      c.setRangeText(char, c.selectionStart, c.selectionEnd, "end");
      autosize();
      c.focus();
    };
    const grid = E("div", { class: "emoji-grid", role: "listbox", "aria-label": "Emojis" });
    const fillGrid = () => AV.fill(grid, AV.emoji.search(panel.query, 400).map((e) => E("button", { class: "emoji-btn", title: ":" + e.code + ":", "aria-label": e.code.replace(/_/g, " "), onclick: () => choose(e.char) }, e.char)));
    const search = E("input", { class: "input", placeholder: "Buscar emoji", "aria-label": "Buscar emoji", value: panel.query,
      oninput: (e) => { panel.query = e.target.value; fillGrid(); },
      onkeydown: (e) => { if (e.key === "Escape") { e.stopPropagation(); closePicker(); $("composer").focus(); } if (e.key === "Enter") { const first = grid.querySelector("button"); if (first) first.click(); } } });
    fillGrid();
    const recent = recentEmoji();
    AV.fill(host, E("div", { class: "flex items-center gap-2" },
      E("div", { class: "min-w-0 flex-1 truncate text-sm font-semibold" }, panel.target ? "Reagir à mensagem de " + nameOf(panel.target.from) : "Emojis"),
      E("button", { class: "btn btn-ghost btn-icon !h-7 !w-7", title: "Fechar", "aria-label": "Fechar emojis", onclick: closePicker }, AV.icon("x", "ic-sm"))),
    search, recent.length > 0 && !panel.query && E("div", { class: "emoji-recent" }, E("small", { class: "text-faint" }, "Recentes"),
      E("div", { class: "flex flex-wrap gap-1" }, recent.map((char) => E("button", { class: "emoji-btn", onclick: () => choose(char) }, char)))), grid);
  }

  /* ---- attachments ---- */

  function addFiles(list) {
    const block = blocked();
    if (block) { AV.toast(block.text); return; }
    for (const file of list) {
      if (files.length >= MAX_FILES) { AV.toast("No máximo " + MAX_FILES + " anexos por mensagem."); break; }
      if (file.size > maxUpload()) { AV.toast(file.name + " passa de " + megabytes(maxUpload()) + ".", "error"); continue; }
      const entry = { name: file.name, size: file.size, status: "preparing", progress: 0, preview: null };
      files.push(entry);
      prepare(entry, file);
    }
    renderComposer();
  }

  /* Photos are stored as WebP, at most 2560 px on the longest side, as decided for the project; GIFs keep their motion. */
  async function asStoredImage(file) {
    if (!/^image\/(png|jpeg|webp|bmp)$/.test(file.type)) return file;
    const bitmap = await createImageBitmap(file);
    const k = Math.min(1, MAX_IMAGE_SIDE / Math.max(bitmap.width, bitmap.height));
    if (file.type === "image/webp" && k === 1) { bitmap.close(); return file; }
    const canvas = document.createElement("canvas");
    canvas.width = Math.round(bitmap.width * k);
    canvas.height = Math.round(bitmap.height * k);
    canvas.getContext("2d").drawImage(bitmap, 0, 0, canvas.width, canvas.height);
    bitmap.close();
    const blob = await new Promise((resolve) => canvas.toBlob(resolve, "image/webp", 0.85));
    if (!blob) throw new Error("Não foi possível converter a imagem.");
    return new File([blob], file.name.replace(/\.[^.]+$/, "") + ".webp", { type: "image/webp" });
  }

  async function prepare(entry, file) {
    try {
      const ready = await asStoredImage(file);
      entry.name = ready.name;
      entry.size = ready.size;
      entry.type = ready.type;
      if (ready.type.startsWith("image/")) entry.preview = URL.createObjectURL(ready);
      if (ready.size > maxUpload()) throw new Error("Passa de " + megabytes(maxUpload()) + ".");
      entry.status = "uploading";
      renderFiles();
      entry.att = await upload(ready, (p) => { entry.progress = p; if (files.includes(entry)) renderFiles(); }, entry);
      entry.status = "done";
    } catch (e) {
      entry.status = "error";
      entry.error = e.message || "Falhou.";
    }
    if (files.includes(entry)) renderFiles();
  }

  function upload(file, progress, entry) {
    return new Promise((resolve, reject) => {
      const xhr = new XMLHttpRequest();
      if (entry) entry.xhr = xhr;
      xhr.onabort = () => reject(new Error("Envio cancelado."));
      xhr.open("POST", "/api/attachments");
      xhr.setRequestHeader("X-File-Name", AV.headerText(file.name));
      // Sent as binary with the real type beside it: a text body would be read by the input filter before the route.
      xhr.setRequestHeader("Content-Type", "application/octet-stream");
      xhr.setRequestHeader("X-File-Type", file.type || "application/octet-stream");
      xhr.upload.onprogress = (e) => { if (e.lengthComputable) progress(e.loaded / e.total); };
      xhr.onload = () => {
        let data = null;
        try { data = JSON.parse(xhr.responseText); } catch (e) { data = null; }
        if (xhr.status >= 200 && xhr.status < 300 && data && data.id) resolve(data);
        else reject(new Error((data && (data.title || data.message || data.error)) || "Não foi possível enviar o arquivo."));
      };
      xhr.onerror = () => reject(new Error("Sem conexão com o aplicativo."));
      xhr.send(file);
    });
  }

  /* ---- message and image menus ---- */

  /* The message menu; when it was opened on an image, the image's own actions come first, as in Discord. */
  function openMenu(m, x, y, image, images) {
    const mine = m.from === me().id;
    const item = AV.menuItem;
    const sep = () => E("div", { class: "ctx-sep", role: "separator" });
    const quick = E("div", { class: "ctx-quick" }, ["👍", "❤️", "😂", "🔥"].map((char) => {
      const mineAlready = (m.reactions || []).some((r) => r.emoji === char && (r.users || []).includes(me().id));
      const label = (mineAlready ? "Tirar reação " : "Reagir com ") + char;
      return E("button", { class: "emoji-btn" + (mineAlready ? " on" : ""), title: label, "aria-label": label, "aria-pressed": String(mineAlready), onclick: () => { AV.closeMenu(); react(m, char, !mineAlready); } }, char);
    }));
    AV.menu("Ações da mensagem", [
      quick,
      image && [...imageItems(image, images), sep()],
      item("smile", "Adicionar reação", () => openPicker(m)),
      item("reply", "Responder", () => startReply(m)),
      modern() && item("forward", "Encaminhar", () => AV.social.forward(m)),
      canEdit(m) && m.text && item("edit", mine ? "Editar mensagem" : "Editar mensagem (administrador)", () => startEdit(m)),
      canPin(m.chat) && item("pin", m.pinned ? "Desafixar mensagem" : "Fixar mensagem", () => pinMessage(m, !(m.pinned > 0))),
      m.text && item("copy", "Copiar texto", () => navigator.clipboard.writeText(AV.md.plain(m.text, nameOf)).then(() => AV.toast("Texto copiado.", "ok"))),
      item("copy", "Copiar ID da mensagem", () => navigator.clipboard.writeText(m.id).then(() => AV.toast("ID copiado.", "ok"))),
      !mine && modern() && [sep(),
        item("user", "Ver perfil", () => profileOf(m.from)),
        !isDm(m.chat) && !blocked() && item("at", "Mencionar", () => insertMention(m.from)),
        item("flag", "Denunciar mensagem", () => AV.social.report({ message: m }))],
      !mine && adminOn() && [sep(),
        item("clock", "Silenciar por 10 minutos", () => AV.admin("mute", { id: m.from, minutes: 10 }, nameOf(m.from) + " foi silenciado por 10 minutos.")),
        item("logout", "Expulsar " + nameOf(m.from), () => AV.admin("kick", { id: m.from }, nameOf(m.from) + " foi desconectado.")),
        item("ban", "Banir " + nameOf(m.from), () => AV.banDialog(m.from), true)],
      canDelete(m) && [sep(), item("trash", deleteLabel(m, mine), (e) => remove(m, e.shiftKey), true)]], x, y);
  }

  /* ---- image viewer ---- */

  /* ---- images: copy like Discord, and a viewer that really zooms ---- */

  /* The Windows clipboard takes PNG from a page, so WebP and GIF are redrawn as PNG first (a GIF gives its first frame). */
  async function copyImage(a) {
    try {
      const res = await fetch("/api/files/" + encodeURIComponent(a.id));
      if (!res.ok) throw new Error("Imagem indisponível.");
      let blob = await res.blob();
      if (blob.type !== "image/png") {
        const bitmap = await createImageBitmap(blob);
        const canvas = document.createElement("canvas");
        canvas.width = bitmap.width;
        canvas.height = bitmap.height;
        canvas.getContext("2d").drawImage(bitmap, 0, 0);
        bitmap.close();
        blob = await new Promise((resolve) => canvas.toBlob(resolve, "image/png"));
      }
      await navigator.clipboard.write([new ClipboardItem({ "image/png": blob })]);
      AV.toast("Imagem copiada.", "ok");
    } catch (e) {
      AV.toast("Não foi possível copiar a imagem.", "error");
    }
  }

  function imageItems(a, images) {
    return [
      AV.menuItem("copy", "Copiar imagem", () => copyImage(a)),
      AV.menuItem("download", "Salvar imagem em Downloads", () => saveFile(a)),
      images && AV.menuItem("maximize", "Abrir imagem", () => lightbox(images, Math.max(0, images.indexOf(a)))),
    ];
  }

  /* Fit on open; the wheel zooms around the cursor, a double click switches between fit and close-up, dragging pans. */
  function lightbox(images, start) {
    let index = start;
    let fit = 1;
    let scale = 1;
    let x = 0;
    let y = 0;
    let drag = null;
    const MAX = 8;
    const img = E("img", { class: "lightbox-img", alt: "", draggable: "false", decoding: "async" });
    const stage = E("div", { class: "lightbox-stage" }, img);
    const caption = E("div", { class: "min-w-0 flex-1 truncate text-sm" });
    const level = E("span", { class: "lightbox-level", "aria-live": "polite" }, "100%");
    const apply = (animate) => {
      img.style.transition = animate ? "transform 160ms var(--av-ease)" : "none";
      img.style.transform = "translate(" + x + "px, " + y + "px) scale(" + scale + ")";
      level.textContent = Math.round(scale * 100) + "%";
      stage.classList.toggle("zoomed", scale > fit * 1.01);
    };
    const clamp = () => {
      const w = img.naturalWidth * scale;
      const h = img.naturalHeight * scale;
      const r = stage.getBoundingClientRect();
      const mx = Math.max(0, (w - r.width) / 2);
      const my = Math.max(0, (h - r.height) / 2);
      x = Math.max(-mx, Math.min(mx, x));
      y = Math.max(-my, Math.min(my, y));
    };
    /* Zoom keeping the point under (cx, cy) in place; cx/cy are relative to the stage centre. */
    const zoomTo = (next, cx, cy, animate) => {
      const target = Math.max(Math.min(fit, 1), Math.min(MAX, next));
      const k = target / scale;
      x = cx - (cx - x) * k;
      y = cy - (cy - y) * k;
      scale = target;
      clamp();
      apply(animate);
    };
    const reset = () => {
      const r = stage.getBoundingClientRect();
      fit = Math.min(1, r.width / img.naturalWidth, r.height / img.naturalHeight) || 1;
      scale = fit;
      x = 0;
      y = 0;
      apply(false);
    };
    const show = () => {
      const a = images[index];
      img.src = "/api/files/" + encodeURIComponent(a.id);
      img.alt = a.name;
      caption.textContent = a.name + (images.length > 1 ? " · " + (index + 1) + " de " + images.length : "");
    };
    img.addEventListener("load", reset);
    const step = (d) => { index = (index + d + images.length) % images.length; show(); };
    let release = null;
    const close = () => {
      overlay.remove();
      release();
      document.removeEventListener("keydown", onKey, true);
      window.removeEventListener("resize", reset);
    };
    const onKey = (e) => {
      // Escape and Tab belong to the layer; the arrows and zoom keys only while nothing is open over the picture.
      if (AV.topLayer() !== overlay) return;
      if (e.key === "ArrowRight" && images.length > 1) step(1);
      if (e.key === "ArrowLeft" && images.length > 1) step(-1);
      if (e.key === "+" || e.key === "=") { e.preventDefault(); zoomTo(scale * 1.25, 0, 0, true); }
      if (e.key === "-" || e.key === "_") { e.preventDefault(); zoomTo(scale / 1.25, 0, 0, true); }
      if (e.key === "0") { e.preventDefault(); reset(); }
    };
    const point = (e) => {
      const r = stage.getBoundingClientRect();
      return { cx: e.clientX - r.left - r.width / 2, cy: e.clientY - r.top - r.height / 2 };
    };
    stage.addEventListener("wheel", (e) => {
      e.preventDefault();
      const p = point(e);
      zoomTo(scale * Math.pow(1.0018, -e.deltaY), p.cx, p.cy, false);
    }, { passive: false });
    stage.addEventListener("dblclick", (e) => {
      const p = point(e);
      if (scale > fit * 1.01) { scale = fit; x = 0; y = 0; apply(true); }
      else zoomTo(Math.max(fit * 2.5, 1), p.cx, p.cy, true);
    });
    stage.addEventListener("pointerdown", (e) => {
      if (e.button !== 0 || scale <= fit * 1.01) return;
      drag = { px: e.clientX, py: e.clientY, x, y };
      stage.setPointerCapture(e.pointerId);
      stage.classList.add("dragging");
    });
    stage.addEventListener("pointermove", (e) => {
      if (!drag) return;
      x = drag.x + e.clientX - drag.px;
      y = drag.y + e.clientY - drag.py;
      clamp();
      apply(false);
    });
    const endDrag = () => { drag = null; stage.classList.remove("dragging"); };
    stage.addEventListener("pointerup", endDrag);
    stage.addEventListener("pointercancel", endDrag);
    stage.addEventListener("contextmenu", (e) => { e.preventDefault(); AV.menu("Ações da imagem", imageItems(images[index]), e.clientX, e.clientY); });
    const tool = (icon, label, run, text) => E("button", { class: "btn btn-ghost " + (text ? "btn-sm" : "btn-icon"), title: label, "aria-label": label, onclick: run }, icon && AV.icon(icon, "ic-sm"), text);
    const overlay = E("div", { class: "lightbox", role: "dialog", "aria-modal": "true", "aria-label": "Imagem",
      onmousedown: (e) => { if (e.target === overlay) close(); } },
      E("div", { class: "lightbox-bar" }, caption,
        E("div", { class: "lightbox-zoom" },
          tool("minus", "Diminuir (−)", () => zoomTo(scale / 1.25, 0, 0, true)),
          level,
          tool("plus", "Aumentar (+)", () => zoomTo(scale * 1.25, 0, 0, true)),
          tool(null, "Tamanho real", () => zoomTo(1, 0, 0, true), "100%"),
          tool(null, "Caber na tela (0)", reset, "Ajustar")),
        tool("copy", "Copiar imagem", () => copyImage(images[index])),
        tool("download", "Salvar em Downloads", () => saveFile(images[index])),
        tool("x", "Fechar (Esc)", close)),
      stage,
      images.length > 1 && E("button", { class: "btn btn-icon lightbox-prev", "aria-label": "Imagem anterior", onclick: () => step(-1) }, AV.icon("chevron-left")),
      images.length > 1 && E("button", { class: "btn btn-icon lightbox-next", "aria-label": "Próxima imagem", onclick: () => step(1) }, AV.icon("chevron-right")));
    document.addEventListener("keydown", onKey, true);
    window.addEventListener("resize", reset);
    document.getElementById("overlay-root").append(overlay);
    release = AV.layer(overlay, close);
    overlay.querySelector('[aria-label="Fechar (Esc)"]').focus();
    show();
  }


  /* ---- pinned messages: a panel inside the conversation column, above the messages ---- */

  async function pinMessage(m, on) {
    try {
      accept(await AV.api("PUT", "/api/messages/" + encodeURIComponent(m.id) + "/pin", { on }));
      AV.toast(on ? "Mensagem fixada." : "Mensagem desafixada.", "ok");
      loadPins();
    } catch (e) { AV.fail(e); }
  }

  async function loadPins() {
    const c = chat;
    try {
      const list = await AV.api("GET", "/api/pins?chat=" + encodeURIComponent(c));
      if (c !== chat) return;
      pinsList = list;
      AV.people.ensure(list.map((m) => m.from));
    } catch (e) {
      pinsList = { error: e.message };
    }
    renderPins();
  }

  function togglePins() {
    pinsOpen = !pinsOpen;
    renderPins();
    if (pinsOpen) loadPins();
    AV.renderHeaderSoon();
  }

  /* Always in sight, as in phone messengers: a strip with the latest pin; a click goes to it and moves to the next. */
  function pinStrip(host) {
    const list = Array.isArray(pinsList) ? pinsList : [];
    host.hidden = list.length === 0;
    if (!list.length) { host.replaceChildren(); return; }
    pinIndex = pinIndex % list.length;
    const m = list[pinIndex];
    const text = AV.md.plain(m.text || "", nameOf) || ((m.attachments || []).length ? "Anexo: " + m.attachments.map((a) => a.name).join(", ") : "");
    AV.fill(host, E("div", { class: "pin-strip" },
      list.length > 1 && E("div", { class: "pin-dots", "aria-hidden": "true" }, list.slice(0, 6).map((_, i) => E("i", { class: i === Math.min(pinIndex, 5) ? "on" : "" }))),
      E("button", { class: "pin-strip-main", title: "Ir para a mensagem fixada", onclick: () => { jumpTo(m.id, m.seq); pinIndex = (pinIndex + 1) % list.length; renderPins(); } },
        AV.icon("pin", "ic-sm text-accent"),
        E("div", { class: "min-w-0 flex-1" },
          E("div", { class: "pin-strip-label" }, "Mensagem fixada" + (list.length > 1 ? " · " + (pinIndex + 1) + " de " + list.length : "")),
          E("div", { class: "truncate text-sm" }, E("b", {}, nameOf(m.from, m.name) + ": "), text))),
      E("button", { class: "btn btn-ghost btn-sm", title: "Ver todas as mensagens fixadas", onclick: togglePins }, list.length > 1 ? "Ver todas" : "Ver")));
  }

  // The names the pins show, so that a repaint only builds them again when one of those changed.
  let pinNames = "";
  const namesInPins = () => (Array.isArray(pinsList) ? pinsList.map((m) => nameOf(m.from, m.name)).join("|") : "");
  function refreshPins() {
    if (namesInPins() !== pinNames) renderPins();
  }

  function renderPins() {
    pinNames = namesInPins();
    const host = $("pins-panel");
    host.classList.toggle("pins-open", pinsOpen);
    if (!pinsOpen) { pinStrip(host); return; }
    host.hidden = false;
    const head = E("div", { class: "pins-head" }, AV.icon("pin", "ic-sm"), E("b", { class: "flex-1" }, "Mensagens fixadas"),
      E("button", { class: "btn btn-ghost btn-icon !h-7 !w-7", title: "Fechar", "aria-label": "Fechar mensagens fixadas", onclick: togglePins }, AV.icon("x", "ic-sm")));
    let body;
    if (!pinsList) body = E("div", { class: "chat-more" }, E("div", { class: "spinner", "aria-hidden": "true" }), "Carregando…");
    else if (pinsList.error) body = E("div", { class: "p-3 text-sm text-muted" }, pinsList.error);
    else if (!pinsList.length) body = E("div", { class: "p-4 text-sm text-muted" }, "Nenhuma mensagem fixada aqui. Para fixar, use o menu de uma mensagem (botão direito).");
    else {
      body = E("div", { class: "pins-list" }, pinsList.map((m) => E("div", { class: "pin-item" },
        AV.avatar(m.from, nameOf(m.from, m.name), "avatar-sm"),
        E("div", { class: "min-w-0 flex-1" },
          E("div", { class: "flex items-baseline gap-2" }, E("b", { class: "truncate" }, nameOf(m.from, m.name)), E("small", { class: "msg-time" }, AV.day(m.ts) + " às " + AV.time(m.ts))),
          E("div", { class: "pin-text" }, AV.md.plain(m.text || "", nameOf) || ((m.attachments || []).length ? "Anexo: " + m.attachments.map((a) => a.name).join(", ") : ""))),
        E("div", { class: "flex flex-none gap-1" },
          E("button", { class: "btn btn-sm", onclick: () => jumpTo(m.id, m.seq) }, "Ir"),
          canPin(chat) && E("button", { class: "btn btn-ghost btn-icon !h-7 !w-7", title: "Desafixar", "aria-label": "Desafixar mensagem", onclick: () => pinMessage(m, false) }, AV.icon("x", "ic-sm"))))));
    }
    AV.fill(host, head, body);
  }

  /* ---- live events ---- */

  function dropMessage(c, id) {
    const s = states.get(c);
    if (s) {
      s.msgs = s.msgs.filter((m) => m.id !== id);
      s.msgs.forEach((m) => { if (m.replyTo === id && m.ref) m.ref = { ...m.ref, missing: true }; });
    }
    rowCache.delete(id);
    if (editing === id) editing = null;
    if (reply && reply.id === id) reply = null;
    if (c === chat) { render(); renderComposer(); }
  }

  /* The line the conversation list shows: the newest message heard of, kept beside what the app sent with the state. */
  function remember(m) {
    const recent = AV.state.recent || (AV.state.recent = {});
    const held = recent[m.chat];
    if (held && held.ts > m.ts) return;
    recent[m.chat] = { from: m.from, name: m.name, text: (m.text || "").slice(0, 80), ts: m.ts, attachments: (m.attachments || []).length };
    AV.renderNav();
  }

  function onNew(m) {
    const s = states.get(m.chat);
    const here = m.chat === chat;
    remember(m);
    if (!m.mine) {
      const t = typing.get(m.chat);
      if (t && t.delete(m.from)) { AV.renderHeaderSoon(); AV.renderNav(); }
    }
    if (m.mine) { accept(m, renderSoon); return; }
    if (here && !atBottom) newBelow++;
    if (s && s.loaded && !s.hasNewer) appendLive(m.chat, s, [m]);
    const seen = here && atBottom && AV.display.watching() && !(s && s.hasNewer);
    if (!seen) {
      const u = AV.state.unread[m.chat] || { count: 0, mentions: 0 };
      const mentioned = (m.mentions || []).includes(me().id);
      AV.state.unread[m.chat] = { count: u.count + 1, mentions: u.mentions + (mentioned ? 1 : 0) };
      AV.renderNav();
      // The same rules as the app's balloons: the conversation's own level, then its server's.
      if (AV.notify.sounds() && AV.notify.allows(m.chat, mentioned)) AV.sound(mentioned ? "mention" : isDm(m.chat) ? "direct" : "message");
    }
    if (here) { renderSoon(); markRead(); }
  }

  function onUpdate(m) {
    const held = (AV.state.recent || {})[m.chat];
    if (held && held.ts === m.ts) remember(m);
    const listed = Array.isArray(pinsList) && pinsList.some((p) => p.id === m.id);
    if (m.chat === chat && (m.pinned > 0 || listed)) loadPins();
    states.forEach((s) => {
      const i = s.msgs.findIndex((x) => x.id === m.id);
      if (i >= 0) s.msgs[i] = m;
      s.msgs.forEach((x) => { if (x.replyTo === m.id && x.ref) x.ref = { ...x.ref, text: m.text }; });
    });
    if (states.has(chat)) renderSoon();
  }

  function onTyping({ chat: c, from, name }) {
    if (from === me().id) return;
    if (!typing.has(c)) typing.set(c, new Map());
    typing.get(c).set(from, { name, until: Date.now() + TYPING_SHOW_MS });
    if (c === chat) renderTyping();
    AV.renderHeaderSoon();
    AV.renderNav();
    setTimeout(() => { if (c === chat) renderTyping(); AV.renderHeaderSoon(); AV.renderNav(); }, TYPING_SHOW_MS + 50);
  }

  function wire() {
    AV.on("chat.new", onNew);
    AV.on("chat.update", onUpdate);
    AV.on("chat.delete", ({ chat: c, id }) => { dropMessage(c, id); if (c === chat && Array.isArray(pinsList) && pinsList.some((p) => p.id === id)) loadPins(); });
    AV.on("chat.cleared", ({ chat: c }) => { states.delete(c); pending.delete(c); delete (AV.state.recent || {})[c]; AV.renderNav(); if (c === chat) { render(); load(c); } });
    AV.on("chat.typing", onTyping);
    AV.on("chat.receipts", ({ chat: c, receipts: list }) => { applyReceipts(c, list); if (c === chat) renderSoon(); });
    AV.on("chat.wiped", () => { states.clear(); pending.clear(); rowCache.clear(); AV.state.unread = {}; AV.state.recent = {}; AV.renderNav(); if (chat) load(chat); });
    AV.on("chat.read", ({ chat: c }) => { delete AV.state.unread[c]; AV.renderNav(); });
    AV.on("chat.unread", ({ chats, recent }) => { AV.state.unread = chats; if (recent) AV.state.recent = recent; AV.renderNav(); });
    AV.on("chat.muted", ({ until }) => { me().mutedUntil = until; renderComposer(); });
    AV.on("admin", (a) => { me().admin = a; rowCache.clear(); render(); });
    /* After a reconnection the server's copy wins: other conversations reload when opened, this one catches up now. */
    AV.on("net", ({ connected }) => {
      if (!connected) return;
      [...states.keys()].filter((c) => c !== chat).forEach((c) => states.delete(c));
      if (chat) refreshTail(chat);
      pendingOf(chat).filter((p) => p.status === "failed" && p.offline).forEach(deliver);
    });

    const c = $("composer");
    box().addEventListener("scroll", onScroll, { passive: true });
    // Only the reader scrolling closes a menu: focus and re-layout move the list too.
    box().addEventListener("wheel", AV.closeMenu, { passive: true });
    $("msg-list").addEventListener("keydown", onListKey);
    /* Images and previews finish loading after the list is drawn: whoever was at the end stays at the end. */
    const stick = new ResizeObserver(() => {
      if (!chat) return;
      if (atBottom && !state(chat).hasNewer) scrollBottom();
      else if (settling) holdAnchor(settling);
    });
    ["wheel", "touchstart", "pointerdown", "keydown"].forEach((type) => box().addEventListener(type, () => { settling = null; }, { passive: true }));
    stick.observe($("msg-list"));
    // The box itself shrinks when the composer grows, the keyboard opens or a shared screen takes room.
    stick.observe(box());
    $("btn-send").addEventListener("click", send);
    $("btn-emoji").addEventListener("click", () => (panel && !panel.target ? closePicker() : openPicker(null)));
    $("btn-attach").addEventListener("click", () => $("file-input").click());
    $("file-input").addEventListener("change", (e) => { addFiles(e.target.files); e.target.value = ""; });
    c.addEventListener("input", () => { autosize(); updateSuggest(); sendTyping(); syncSendButton(); });
    AV.voice.bind($("btn-mic"), { box: $("composer-box"), strip: $("voice-strip"), onSend: sendVoice });
    c.addEventListener("click", updateSuggest);
    c.addEventListener("paste", (e) => {
      const list = [...(e.clipboardData ? e.clipboardData.files : [])];
      if (list.length) { e.preventDefault(); addFiles(list); }
    });
    c.addEventListener("keydown", (e) => {
      if (suggest) {
        if (e.key === "ArrowDown" || e.key === "ArrowUp") { e.preventDefault(); suggest.index = (suggest.index + (e.key === "ArrowDown" ? 1 : -1) + suggest.items.length) % suggest.items.length; renderSuggest(); return; }
        if (e.key === "Enter" || e.key === "Tab") { e.preventDefault(); pickSuggest(); return; }
        if (e.key === "Escape") { e.preventDefault(); suggest = null; renderSuggest(); return; }
      }
      if (e.key === "Enter" && !e.shiftKey && !e.isComposing) { e.preventDefault(); send(); return; }
      if (e.key === "ArrowUp" && !c.value) {
        const mine = [...state(chat).msgs].reverse().find((m) => m.from === me().id && m.text);
        if (mine) { e.preventDefault(); startEdit(mine); }
        return;
      }
      if (e.key === "PageUp" || e.key === "PageDown") { e.preventDefault(); settling = null; box().scrollBy({ top: (e.key === "PageUp" ? -1 : 1) * box().clientHeight * 0.85 }); return; }
      if (e.key === "Escape") {
        if (panel) { closePicker(); return; }
        if (reply) { cancelReply(); return; }
        jumpToPresent();
        markRead();
      }
    });
    const area = $("chat-pane");
    area.addEventListener("dragover", (e) => { if (e.dataTransfer && [...e.dataTransfer.types].includes("Files")) { e.preventDefault(); area.classList.add("dropping"); } });
    area.addEventListener("dragleave", (e) => { if (!area.contains(e.relatedTarget)) area.classList.remove("dropping"); });
    area.addEventListener("drop", (e) => { area.classList.remove("dropping"); if (e.dataTransfer && e.dataTransfer.files.length) { e.preventDefault(); addFiles(e.dataTransfer.files); } });
    window.addEventListener("focus", markRead);
  }

  AV.conv = {
    wire,
    select,
    render: () => { rowCache.clear(); render(); renderComposer(); },
    current: () => chat,
    typingIn: (c) => [...((typing.get(c) || new Map()).values())].filter((t) => t.until > Date.now()).map((t) => t.name),
    togglePins,
    pinsOpen: () => pinsOpen,
    placeholder: (text) => { if (!blocked()) $("composer").placeholder = text; },
    keepPosition,
    // After a change of type size or density.
    refit: () => { autosize(); if (atBottom && chat) scrollBottom(); },
    reset: (c) => { states.delete(c); pending.delete(c); },
    jumpTo,
    accept: (m) => accept(m, renderSoon),
    mention: insertMention,
    // What may be done here changed (permissions, a silence): the box and the rows follow.
    permissions: () => { if (chat) { renderComposer(); renderSoon(); } },
    // Names, colours and pictures arrive after the rows were drawn; only the rows that change are built again.
    refresh: () => { if (chat) { renderSoon(); AV.frame("pins", refreshPins); } },
  };
})();
