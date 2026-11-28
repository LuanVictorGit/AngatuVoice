"use strict";
/* Forwarding a message to other conversations, reporting a message or a person, and the server's message of the day. */
(function () {
  const E = AV.el;
  const MAX_TARGETS = 5;
  const MOTD_KEY = "av.motdSeen";
  // Kept besides the browser storage, which may be unavailable.
  let dismissed = "";

  /* Every conversation you can write in: the network, groups, people and text or voice channels. */
  function destinations() {
    const state = AV.state;
    return [
      ...state.groups.map((g) => ({ id: g.id, name: g.name, detail: g.kind === "public" ? "Rede" : "Grupo", icon: () => AV.icon(g.kind === "public" ? "network" : "users", "ic-sm") })),
      ...state.peers.map((p) => ({ id: "dm:" + p.id, name: p.name, detail: "Conversa privada", icon: () => AV.avatar(p.id, p.name, "avatar-xs") })),
      ...AV.spaces.all().flatMap((space) => (space.channels || []).filter((c) => !AV.spaces.blocked(c.id)).map((c) => ({
        id: c.id, name: "#" + c.name, detail: space.name, icon: () => AV.icon(c.type === "voice" ? "volume" : "hash", "ic-sm") }))),
    ];
  }

  function forward(message) {
    const chosen = new Set();
    const recent = (id) => ((AV.state.recent || {})[id] || { ts: 0 }).ts;
    const all = destinations().sort((a, b) => recent(b.id) - recent(a.id));
    const search = E("input", { class: "input", placeholder: "Buscar conversa, grupo ou canal", "aria-label": "Buscar conversa", type: "search" });
    const list = E("div", { class: "mt-2 flex max-h-72 flex-col gap-0.5 overflow-y-auto max-md:max-h-none", role: "group", "aria-label": "Para onde encaminhar" });
    const count = E("p", { class: "mt-3 text-sm text-muted", "aria-live": "polite" });
    // Above the list, so the limit stays in sight on a phone, where the list takes the rest of the screen.
    let button = null;
    let sending = false;
    const nonce = crypto.randomUUID();
    const update = () => {
      count.textContent = chosen.size ? AV.plural(chosen.size, "conversa escolhida", "conversas escolhidas") + " de no máximo " + MAX_TARGETS : "Escolha até " + MAX_TARGETS + " conversas.";
      button.disabled = !chosen.size || sending;
    };
    const rows = new Map();
    const row = (target) => {
      if (!rows.has(target.id)) {
        const input = E("input", { type: "checkbox", onchange: (e) => {
          if (!e.target.checked) chosen.delete(target.id);
          else if (chosen.size >= MAX_TARGETS) { e.target.checked = false; AV.toast("No máximo " + MAX_TARGETS + " conversas por vez."); }
          else chosen.add(target.id);
          update();
        } });
        rows.set(target.id, E("label", { class: "check-row flex-none" }, input, target.icon(),
          E("span", { class: "min-w-0 flex-1 truncate" }, target.name), E("small", { class: "min-w-0 max-w-[40%] truncate text-faint" }, target.detail)));
      }
      return rows.get(target.id);
    };
    const draw = () => {
      const query = AV.emoji.fold(search.value.trim());
      const found = all.filter((t) => AV.emoji.fold(t.name + " " + t.detail).includes(query)).slice(0, 60);
      if (found.length) AV.place(list, found.map(row));
      else AV.fill(list, E("p", { class: "px-2 py-3 text-sm text-muted" }, "Nenhuma conversa com esse nome."));
    };
    search.addEventListener("input", draw);
    const preview = message.text ? AV.md.plain(message.text, (id) => AV.people.name(id, message.chat)) : AV.plural((message.attachments || []).length, "anexo", "anexos");
    AV.modal("Encaminhar mensagem", (body) => {
      body.append(E("blockquote", { class: "quote-box" }, preview.slice(0, 200)), search, count, list);
      draw();
    }, [
      { label: "Cancelar", run: (close) => close() },
      { label: "Encaminhar", primary: true, ref: (b) => { button = b; }, run: async (close) => {
        if (sending || !chosen.size) return;
        sending = true;
        update();
        try {
          const answer = await AV.api("POST", "/api/net/chat.forward", { id: message.id, chats: [...chosen], nonce });
          (answer.messages || []).forEach((m) => AV.conv.accept(m));
          close();
          AV.toast("Mensagem encaminhada para " + AV.plural(chosen.size, "conversa", "conversas") + ".", "ok");
        } catch (e) { AV.fail(e); sending = false; update(); }
      } },
    ]);
    update();
  }

  /* `target` is {message} or {person, name}; the administrators get a copy of the reported message. */
  function report(target) {
    const reason = E("textarea", { class: "input", rows: 4, maxlength: 500, placeholder: "O que aconteceu?", id: "report-reason" });
    const counter = E("small", { class: "text-faint" }, "0/500");
    let sending = false;
    reason.addEventListener("input", () => { counter.textContent = reason.value.length + "/500"; });
    const name = target.message ? AV.people.name(target.message.from, target.message.chat) : target.name;
    AV.modal(target.message ? "Denunciar mensagem de " + name : "Denunciar " + name, (body) => body.append(
      E("p", { class: "mb-3 text-sm text-muted" }, target.message ? "Quem administra o Angatu Voice recebe uma cópia desta mensagem e o seu motivo."
        : "Quem administra o Angatu Voice recebe o seu motivo e o nome desta pessoa."),
      E("label", { class: "label", for: "report-reason" }, "Motivo"), reason, E("div", { class: "mt-1 flex justify-end" }, counter)), [
      { label: "Cancelar", run: (close) => close() },
      { label: "Enviar denúncia", danger: true, run: async (close) => {
        const text = reason.value.trim();
        if (text.length < 3) { AV.toast("Escreva o motivo com pelo menos 3 caracteres.", "error"); reason.focus(); return; }
        if (sending) return;
        sending = true;
        try {
          await AV.api("POST", "/api/net/report.create", target.message ? { message: target.message.id, reason: text } : { person: target.person, reason: text });
          close();
          AV.toast("Denúncia enviada.", "ok");
        } catch (e) { AV.fail(e); } finally { sending = false; }
      } },
    ]);
  }

  /* The message of the day, shown until dismissed; a new text shows again. */
  function motd() {
    const text = AV.spaces.modern() && AV.state.server ? String(AV.state.server.motd || "").trim() : "";
    if (!text) return null;
    let seen = "";
    try { seen = localStorage.getItem(MOTD_KEY) || ""; } catch (e) { seen = ""; }
    if (seen === text || dismissed === text) return null;
    return ["motd", text, () => E("div", { class: "banner info" }, AV.icon("megaphone"),
      E("div", { class: "motd min-w-0 flex-1 basis-56 selectable" }, E("b", {}, "Mensagem do dia"), E("div", { class: "msg-text" }, AV.md.render(text, { me: AV.state.me.id, nameOf: (id) => AV.people.name(id), openLink: AV.openLink }))),
      E("button", { class: "btn", onclick: () => {
        dismissed = text;
        try { localStorage.setItem(MOTD_KEY, text); } catch (e) { /* shown again next time */ }
        AV.repaint();
      } }, "Dispensar"))];
  }

  AV.social = { forward, report, motd };
})();
