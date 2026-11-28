"use strict";
/* Searching what was said, in one conversation or in all of them. On a wide screen the panel stands beside the
   conversation, which stays usable; on a narrow one it covers it. Only the latest question reaches the screen. */
(function () {
  const E = AV.el;
  const TYPING_PAUSE_MS = 600;
  const MIN_QUERY = 2;
  const MAX_QUERY = 100;
  const PAGE = 30;
  // Empty pages followed before asking whether to go on: the server limits how often each person searches.
  const AUTO_PAGES = 3;
  const BEFORE_HIT = 60;
  const SNIPPET = 220;
  const MENTION = /<@([0-9a-f]{20})>/g;
  const REFUSED = "O sistema de segurança não aceita buscas com trechos que parecem código. Tente outras palavras.";
  // The width of the "xl" utilities below: narrower, the conversation left beside the panel would be too tight.
  const wide = window.matchMedia("(min-width: 1280px)");

  // What was asked and found survives closing the panel, so going to a message and coming back loses nothing.
  const memory = { query: "", chat: null, here: true, from: "", results: [], next: 0, selected: null, state: "idle", error: null };
  const authors = new Map();
  let panel = null;
  let running = null;
  let pause = 0;

  /* The name of a conversation or of a server wherever it is listed out of context, or null for one this person is not
     part of. */
  AV.chatName = function (id) {
    if (id.startsWith("dm:")) {
      const peer = AV.people.peer(id.slice(3));
      return peer ? "Conversa com " + peer.name : null;
    }
    if (id.startsWith("c_")) return AV.spaces.channel(id) ? AV.spaces.chatLabel(id) : null;
    if (id.startsWith("s_")) {
      const space = AV.spaces.get(id);
      return space ? "Servidor " + space.name : null;
    }
    const group = AV.state.groups.find((g) => g.id === id);
    return group ? group.name : null;
  };

  /* Opens a conversation at one message. Without a position only the latest messages can be searched for it. */
  function goTo(chat, id, seq) {
    if (AV.conv.jumpTo) return AV.conv.jumpTo(id, seq, chat);
    return AV.selectChat(chat);
  }

  /* ---- the highlighted piece of a message ---- */

  /* The text without accents and capitals, as the server compares it, and where each of its characters came from. */
  function folded(text) {
    let flat = "";
    const from = [];
    const to = [];
    for (let at = 0; at < text.length;) {
      const char = String.fromCodePoint(text.codePointAt(at));
      for (const unit of AV.emoji.fold(char).split("")) {
        flat += unit;
        from.push(at);
        to.push(at + char.length);
      }
      at += char.length;
    }
    return { flat, from, to };
  }

  /* A window of the message around the first match, every match inside it marked. Built from text nodes only. */
  function snippet(raw, query, chat) {
    // Mentions read as names and the doubled formatting marks go, as in the conversation.
    const text = String(raw || "").replace(MENTION, (all, id) => "@" + AV.people.name(id, chat)).replace(/\*\*|__|~~|\|\||```/g, "").replace(/\s+/g, " ").trim();
    const needle = AV.emoji.fold(query.trim()).replace(/\s+/g, " ");
    const { flat, from, to } = folded(text);
    const hits = [];
    for (let at = needle ? flat.indexOf(needle) : -1; at >= 0; at = flat.indexOf(needle, at + needle.length)) {
      hits.push([from[at], to[at + needle.length - 1]]);
    }
    let start = hits.length ? Math.max(0, hits[0][0] - BEFORE_HIT) : 0;
    if (start > 0) {
      const space = text.indexOf(" ", start);
      if (space >= 0 && space < hits[0][0]) start = space + 1;
    }
    let end = Math.min(text.length, start + SNIPPET);
    if (hits.length) end = Math.max(end, hits[0][1]);
    // Never in the middle of a character that takes two units.
    const whole = (at) => (/[\udc00-\udfff]/.test(text.charAt(at)) ? at - 1 : at);
    start = whole(start);
    end = whole(end);
    const nodes = [start > 0 ? "…" : ""];
    let done = start;
    for (const [a, b] of hits) {
      if (a < done || b > end) continue;
      nodes.push(text.slice(done, a), E("mark", {}, text.slice(a, b)));
      done = b;
    }
    nodes.push(text.slice(done, end), end < text.length ? "…" : "");
    return nodes;
  }

  /* ---- asking ---- */

  /* AV.api cannot be cancelled, and an older question has to be. */
  async function ask(body, signal) {
    let response;
    try {
      response = await fetch("/api/net/chat.search", { method: "POST", signal, body: JSON.stringify(body),
        headers: { "Content-Type": "application/json", Accept: "application/json" } });
    } catch (e) {
      if (e.name === "AbortError") throw e;
      throw new Error("Sem conexão com o aplicativo.");
    }
    const text = await response.text();
    let data = null;
    try { data = JSON.parse(text); } catch (e) { data = null; }
    if (response.ok && data) return data;
    if (response.status === 403) throw Object.assign(new Error(REFUSED), { final: true });
    const message = (data && (data.title || data.message)) || text;
    throw new Error(message === "Este pedido não existe." ? "A busca precisa de uma versão mais nova do servidor." : message || "Não foi possível buscar agora.");
  }

  function cancel() {
    clearTimeout(pause);
    pause = 0;
    if (running) running.abort();
    running = null;
  }

  function forget(state) {
    cancel();
    Object.assign(memory, { results: [], next: 0, selected: null, error: null, state: state || "idle" });
  }

  /* Searches from the newest message, or goes on from where the last answer stopped. */
  async function search(older) {
    const q = memory.query.trim();
    if (q.length < MIN_QUERY) { forget(); paint(); return; }
    if (older) cancel(); else forget();
    const mine = running = new AbortController();
    Object.assign(memory, { state: "busy", error: null });
    paint();
    try {
      let found = 0;
      let asked = 0;
      do {
        const answer = await ask({ q, limit: PAGE, ...(memory.here ? { chat: memory.chat } : {}), ...(memory.from ? { from: memory.from } : {}),
          ...(memory.next ? { before: memory.next } : {}) }, mine.signal);
        if (running !== mine) return;
        const known = new Set(memory.results.map((m) => m.id));
        const fresh = (answer.messages || []).filter((m) => !known.has(m.id));
        memory.results.push(...fresh);
        memory.next = answer.next || 0;
        found += fresh.length;
        asked++;
        paint();
      } while (!found && memory.next && asked < AUTO_PAGES);
      memory.state = "done";
    } catch (e) {
      if (running !== mine) return;
      memory.state = "failed";
      memory.error = e;
    }
    running = null;
    fillPeople();
    paint();
  }

  /* ---- the panel ---- */

  function resultRow(m) {
    const name = AV.people.name(m.from, m.chat, m.name);
    const files = (m.attachments || []).map((a) => a.name).join(", ");
    return E("li", {}, E("button", { class: "search-result", type: "button", "aria-current": memory.selected === m.id ? "true" : null, onclick: () => choose(m) },
      E("span", { class: "flex items-center gap-2" }, AV.avatar(m.from, name, "avatar-xs"),
        E("span", { class: "min-w-0 flex-1 truncate font-semibold" }, name),
        E("time", { class: "flex-none text-xs text-faint", datetime: new Date(m.ts).toISOString(), title: AV.moment(m.ts) }, AV.shortTime(m.ts))),
      !memory.here && E("span", { class: "mt-0.5 block truncate text-xs text-muted" }, AV.chatName(m.chat) || "Outra conversa"),
      E("span", { class: "mt-1 line-clamp-3 break-words text-sm" }, snippet(m.text, memory.query, m.chat)),
      files && E("span", { class: "mt-1 block truncate text-xs text-muted" }, "Anexo: " + files)));
  }

  function choose(m) {
    memory.selected = m.id;
    paint();
    if (!wide.matches) close();
    goTo(m.chat, m.id, m.seq);
  }

  function statusLine() {
    const n = memory.results.length;
    if (memory.state === "busy") {
      return E("span", { class: "flex items-center gap-2" }, E("span", { class: "spinner", "aria-hidden": "true" }), "Procurando…");
    }
    if (memory.state === "failed") return E("span", { class: "text-danger" }, memory.error.message);
    if (memory.state === "done") {
      if (n) return AV.plural(n, "mensagem encontrada", "mensagens encontradas") + (memory.next ? " até aqui." : ".");
      return memory.next ? "Nada nas mensagens mais recentes." : "Nenhuma mensagem encontrada.";
    }
    return "Digite pelo menos 2 letras. Maiúsculas e acentos não fazem diferença.";
  }

  function paint() {
    if (!panel) return;
    // A screen reader hears the status once, not on every repaint.
    const text = statusLine();
    const said = typeof text === "string" ? text : text.textContent;
    if (panel.status.textContent !== said) AV.fill(panel.status, text);
    panel.draw(memory.results.map((m) => [m.id, [m.text, m.name, memory.selected === m.id, memory.query, memory.here].join("|"), () => resultRow(m)]));
    const failed = memory.state === "failed";
    // Words the security filter refuses would be refused again: only another search helps.
    panel.more.hidden = memory.state === "busy" || (failed ? !!memory.error.final : !memory.next);
    panel.more.textContent = failed ? "Tentar de novo" : memory.results.length ? "Mostrar mais antigas" : "Continuar procurando em mensagens mais antigas";
    panel.list.setAttribute("aria-busy", String(memory.state === "busy"));
  }

  /* The people who can be chosen: me, everyone the app knows and whoever else has shown up in results. */
  function fillPeople() {
    if (!panel) return;
    memory.results.forEach((m) => authors.set(m.from, m.name || "Participante"));
    const people = new Map([...authors, ...AV.state.peers.map((p) => [p.id, p.name])]);
    people.delete(AV.state.me.id);
    const sorted = [...people].sort((a, b) => a[1].localeCompare(b[1], "pt-BR"));
    AV.fill(panel.from, [["", "Qualquer pessoa"], [AV.state.me.id, "Eu"], ...sorted].map(([id, name]) => E("option", { value: id }, name)));
    panel.from.value = memory.from;
  }

  function paintScope() {
    panel.here.textContent = AV.chatName(memory.chat) || "Esta conversa";
    panel.here.title = "Buscar só em: " + panel.here.textContent;
    panel.here.setAttribute("aria-pressed", String(memory.here));
    panel.everywhere.setAttribute("aria-pressed", String(!memory.here));
  }

  function scope(here) {
    if (memory.here === here) return;
    memory.here = here;
    paintScope();
    search(false);
  }

  function onListKey(e) {
    const items = [...panel.list.querySelectorAll("button")];
    const at = items.indexOf(document.activeElement);
    if (at < 0 || !["ArrowDown", "ArrowUp", "Home", "End"].includes(e.key)) return;
    e.preventDefault();
    if (e.key === "ArrowUp" && at === 0) { panel.input.focus(); return; }
    const next = e.key === "Home" ? 0 : e.key === "End" ? items.length - 1 : Math.max(0, Math.min(items.length - 1, at + (e.key === "ArrowDown" ? 1 : -1)));
    items[next].focus();
  }

  function build() {
    const input = E("input", { class: "input", type: "search", maxlength: MAX_QUERY, autocomplete: "off", spellcheck: "false", enterkeyhint: "search",
      placeholder: "Buscar nas mensagens", "aria-label": "Buscar nas mensagens" });
    input.value = memory.query;
    input.addEventListener("input", () => {
      memory.query = input.value;
      // What is on screen answers the previous words: it goes at once, the new search after a pause in the typing.
      forget();
      paint();
      pause = setTimeout(() => { pause = 0; search(false); }, TYPING_PAUSE_MS);
    });
    input.addEventListener("keydown", (e) => {
      if (e.key !== "ArrowDown") return;
      const first = list.querySelector("button");
      if (first) { e.preventDefault(); first.focus(); }
    });
    const from = E("select", { class: "input", "aria-label": "Mensagens de quem", onchange: () => { memory.from = from.value; search(false); } });
    const here = E("button", { class: "tab min-w-0 flex-1 truncate", type: "button", onclick: () => scope(true) });
    const everywhere = E("button", { class: "tab flex-none", type: "button", onclick: () => scope(false) }, "Todas as conversas");
    const status = E("div", { class: "px-4 py-2 text-sm text-muted", role: "status" });
    const list = E("ul", { class: "search-list", "aria-label": "Resultados da busca", onkeydown: onListKey });
    const more = E("button", { class: "btn mx-2 mb-3", type: "button", hidden: true, onclick: () => search(memory.next > 0) });
    const form = E("form", { class: "flex flex-none flex-col gap-2 border-b border-line px-3 pb-3", role: "search",
      onsubmit: (e) => { e.preventDefault(); search(false); } },
    input, E("div", { class: "segmented", role: "group", "aria-label": "Onde buscar" }, here, everywhere), from);
    const node = E("section", { class: "search-panel fixed inset-0 z-40 flex flex-col border-line pt-[env(safe-area-inset-top)] xl:left-auto xl:z-10 xl:w-[360px] xl:border-l 2xl:w-[420px]",
      role: "dialog", "aria-label": "Busca de mensagens" },
    E("div", { class: "flex h-14 flex-none items-center justify-between gap-2 pl-4 pr-2" }, E("h2", { class: "text-base font-bold" }, "Buscar"),
      E("button", { class: "btn btn-ghost btn-icon", type: "button", title: "Fechar (Esc)", "aria-label": "Fechar a busca", onclick: close }, AV.icon("x"))),
    form, status,
    E("div", { class: "flex min-h-0 flex-1 flex-col overflow-y-auto overscroll-contain px-1 pb-[env(safe-area-inset-bottom)]" }, list, more));
    // Beside the conversation the panel is not a layer, so it answers Escape itself.
    node.addEventListener("keydown", (e) => { if (e.key === "Escape" && !panel.release) { e.preventDefault(); close(); } });
    return { node, input, from, here, everywhere, status, list, more, draw: AV.keyed(list), release: null, opener: document.activeElement };
  }

  /* Beside the conversation, the panel covers the column of participants where there is one, and whatever else its width
     needs comes off the conversation. The bar with the call controls stays in sight. */
  function fit() {
    const main = document.getElementById("main-col");
    main.style.marginRight = "";
    if (!panel) return;
    panel.node.style.bottom = wide.matches ? document.getElementById("bottombar").offsetHeight + "px" : "";
    if (!wide.matches) return;
    const members = document.getElementById("members");
    const covered = getComputedStyle(members).position === "static" ? members.offsetWidth : 0;
    main.style.marginRight = Math.max(0, panel.node.offsetWidth - covered) + "px";
  }

  /* Beside the conversation on a wide screen, over it as a dialog on a narrow one. */
  function place() {
    const focused = document.activeElement;
    if (panel.release) { panel.release(); panel.release = null; }
    panel.node.setAttribute("aria-modal", String(!wide.matches));
    if (!wide.matches) panel.release = AV.layer(panel.node, close);
    if (panel.node.contains(focused)) focused.focus({ preventScroll: true });
    fit();
  }

  function close() {
    if (!panel) return;
    const { node, release, opener } = panel;
    const held = node.contains(document.activeElement);
    // A search cut short by closing runs again on the next opening, unless there is already something to show.
    const interrupted = !!(running || pause);
    cancel();
    if (interrupted) memory.state = memory.results.length ? "done" : "stale";
    panel = null;
    wide.removeEventListener("change", place);
    window.removeEventListener("resize", fit);
    fit();
    if (release) release();
    node.remove();
    if (held && opener && opener.isConnected && opener !== document.body) opener.focus({ preventScroll: true });
  }

  function open(chat) {
    if (!AV.state) return;
    const asked = chat || AV.chat;
    if (memory.chat !== asked) {
      memory.chat = asked;
      // A search inside one conversation moves to the one asked about; a search everywhere stays as it is.
      if (memory.here) forget("stale");
    }
    if (!panel) {
      panel = build();
      document.getElementById("overlay-root").append(panel.node);
      wide.addEventListener("change", place);
      window.addEventListener("resize", fit);
      place();
    }
    fillPeople();
    paintScope();
    panel.input.focus();
    panel.input.select();
    if (memory.state === "stale") search(false);
    else paint();
  }

  /* A message that stops existing leaves the results at once. */
  function drop(gone) {
    const before = memory.results.length;
    memory.results = memory.results.filter((m) => !gone(m));
    if (memory.results.length !== before) paint();
  }

  document.addEventListener("DOMContentLoaded", () => {
    AV.on("chat.delete", ({ id }) => drop((m) => m.id === id));
    AV.on("chat.cleared", ({ chat }) => drop((m) => m.chat === chat));
    AV.on("chat.wiped", () => drop(() => true));
  });

  AV.search = { open, close, goTo };
})();
