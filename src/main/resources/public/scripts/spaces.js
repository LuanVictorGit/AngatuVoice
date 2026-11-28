"use strict";
/* The servers you take part in: what the app last described of them, what you may do there, who is in each one, and
   the dialogs to create, join and moderate. The server decides everything again; this only hides what would be refused.
   An older server sends no "spaces" at all, and then none of this shows. */
(function () {
  const E = AV.el;
  const COLOR = /^#[0-9a-f]{6}$/i;
  const LAST_KEY = "av.lastChannel";
  const MEMBERS_SETTLE_MS = 300;
  const P = { space: 1, channels: 2, roles: 4, kick: 8, ban: 16, mute: 32, messages: 64, send: 128, voice: 256, invite: 512 };
  const MANAGING = P.space | P.channels | P.roles | P.ban;
  const PERMISSIONS = [
    [P.send, "Enviar mensagens", "Escrever nos canais de texto."],
    [P.voice, "Entrar em canais de voz", ""],
    [P.invite, "Convidar pessoas", "Ver e compartilhar o convite do servidor."],
    [P.messages, "Gerenciar mensagens", "Apagar e fixar mensagens de outras pessoas e escrever em canal só de leitura."],
    [P.mute, "Silenciar membros", ""],
    [P.kick, "Expulsar membros", ""],
    [P.ban, "Banir membros", "Também ver e desfazer banimentos."],
    [P.channels, "Gerenciar canais", "Criar, editar, apagar e reordenar canais."],
    [P.roles, "Gerenciar cargos", "Criar cargos e dar cargos abaixo do seu."],
    [P.space, "Gerenciar o servidor", "Nome, imagens, permissões de todos, convite e registro."],
  ];
  const MUTES = [[5, "5 minutos"], [10, "10 minutos"], [60, "1 hora"], [1440, "1 dia"], [10080, "1 semana"]];
  const roster = new Map();
  let indexed = null;
  let channelIndex = new Map();

  const me = () => AV.state.me;
  const list = () => (AV.state && AV.state.spaces) || [];
  const get = (id) => list().find((s) => s.id === id) || null;
  const owns = (space, person) => space.owner === person;

  function index() {
    if (indexed === list()) return channelIndex;
    indexed = list();
    channelIndex = new Map(indexed.flatMap((space) => (space.channels || []).map((channel) => [channel.id, { space, channel }])));
    return channelIndex;
  }

  const entryOf = (chat) => (chat && chat.startsWith("c_") ? index().get(chat) || null : null);
  const has = (space, permission) => !!space && (owns(space, me().id) || ((space.me && space.me.permissions) & permission) !== 0);

  /* Roles come from the highest to the lowest. */
  const rolesOf = (space, ids) => (space.roles || []).filter((role) => (ids || []).includes(role.id));
  const height = (space, person, ids) => (owns(space, person) ? Infinity : rolesOf(space, ids).reduce((top, role) => Math.max(top, role.position), 0));
  const myHeight = (space) => height(space, me().id, space.me && space.me.roles);
  const outranks = (space, member) => !owns(space, member.id) && myHeight(space) > height(space, member.id, member.roles);

  const spaces = AV.spaces = {
    P, PERMISSIONS,
    modern: () => !!AV.state && Array.isArray(AV.state.spaces),
    all: list,
    get,
    ofChannel: (chat) => (entryOf(chat) || {}).space || null,
    channel: (chat) => (entryOf(chat) || {}).channel || null,
    has,
    manages: (space) => !!space && (owns(space, me().id) || ((space.me && space.me.permissions) & MANAGING) !== 0),
    rolesOf,
    myHeight,
    textChannel: (space) => (space.channels || []).find((c) => c.type === "text") || (space.channels || [])[0] || null,
    chatLabel(chat) {
      const found = entryOf(chat);
      return found ? "#" + found.channel.name + " (" + found.space.name + ")" : "um canal";
    },
  };

  /* ---- what may be done in a channel ---- */

  /* Why the box to write in is closed here, or null. */
  spaces.blocked = function (chat) {
    const found = entryOf(chat);
    if (!found) return chat && chat.startsWith("c_") ? { text: "Este canal não está mais disponível." } : null;
    const { space, channel } = found;
    const until = (space.me && space.me.mutedUntil) || 0;
    if (until > Date.now()) return { text: "Você está silenciado neste servidor até " + AV.moment(until) + ".", until };
    if (!has(space, P.send)) return { text: "Você não tem permissão para escrever neste servidor." };
    if (channel.readOnly && !has(space, P.messages)) return { text: "Este canal é só de leitura." };
    return null;
  };
  // The owner's messages are only the owner's to delete.
  spaces.mayDelete = (message) => {
    const space = spaces.ofChannel(message.chat);
    return !!space && has(space, P.messages) && (message.from !== space.owner || owns(space, me().id));
  };
  spaces.mayPin = (chat) => !chat.startsWith("c_") || has(spaces.ofChannel(chat), P.messages);
  spaces.mayConnect = (chat) => has(spaces.ofChannel(chat), P.voice);

  /* ---- members, fetched for the server being looked at ---- */

  function rosterOf(id) {
    if (!roster.has(id)) roster.set(id, { list: null, byId: new Map(), asked: 0, got: 0, promise: null, timer: 0 });
    return roster.get(id);
  }

  spaces.member = (spaceId, person) => (roster.has(spaceId) && roster.get(spaceId).byId.get(person)) || null;
  spaces.cachedMembers = (spaceId) => (roster.has(spaceId) ? roster.get(spaceId).list : null);

  spaces.members = function (id) {
    const entry = rosterOf(id);
    if (entry.promise) return entry.promise;
    if (entry.list && entry.got === entry.asked) return Promise.resolve(entry.list);
    const wanted = entry.asked;
    entry.error = null;
    entry.promise = AV.api("POST", "/api/net/space.members", { space: id }).then((answer) => {
      entry.promise = null;
      entry.list = answer.members || [];
      entry.byId = new Map(entry.list.map((member) => [member.id, member]));
      entry.got = wanted;
      const space = get(id);
      if (space) space.memberCount = entry.list.length;
      AV.people.ensure(entry.list.map((member) => member.id));
      AV.repaint();
      AV.refreshProfileCard();
      AV.refreshSpaceSettings(id);
      // Something changed while the answer was on its way.
      if (entry.got !== entry.asked) return spaces.members(id);
      return entry.list;
    }, (e) => {
      entry.promise = null;
      entry.error = e.message;
      AV.repaint();
      throw e;
    });
    return entry.promise;
  };
  spaces.membersError = (id) => (roster.has(id) ? roster.get(id).error : null);

  const watched = (id) => (spaces.ofChannel(AV.chat) || {}).id === id || AV.spaceSettingsOpen() === id;

  function membersChanged(id) {
    const entry = roster.get(id);
    if (!entry) return;
    entry.asked++;
    clearTimeout(entry.timer);
    // Several changes in a row become one question; a list nobody is looking at waits until someone does.
    if (watched(id)) entry.timer = setTimeout(() => spaces.members(id).catch(() => {}), MEMBERS_SETTLE_MS);
  }

  /* ---- keeping the views current ---- */

  spaces.apply = function (view) {
    if (!view || !view.id || !spaces.modern()) return;
    const all = list();
    AV.state.spaces = all.some((s) => s.id === view.id) ? all.map((s) => (s.id === view.id ? view : s)) : [...all, view];
  };

  function forget(id) {
    const space = get(id);
    if (!space) return;
    (space.channels || []).forEach((channel) => {
      delete (AV.state.unread || {})[channel.id];
      delete (AV.state.recent || {})[channel.id];
      delete AV.state.calls[channel.id];
      AV.conv.reset(channel.id);
    });
    AV.state.spaces = list().filter((s) => s.id !== id);
    roster.delete(id);
  }

  /* Takes a newer view of a server in, from an event or from the answer to a request. */
  function follow(view) {
    spaces.apply(view);
    // The channel on screen may be gone with it: go to one that exists.
    if (AV.chat && AV.chat.startsWith("c_") && !entryOf(AV.chat)) {
      AV.toast("O canal em que você estava não existe mais.");
      AV.selectChat(spaces.entrance(view.id) || "publico");
    }
    AV.refreshSpaceSettings(view.id);
    AV.conv.permissions();
    AV.repaint();
  }

  /* A request about a server. The answer already reflects it, and the page follows without waiting for the event. */
  spaces.request = async function (type, body) {
    const answer = await AV.api("POST", "/api/net/" + type, body);
    if (answer && answer.space) follow(answer.space);
    return answer || {};
  };

  const attempt = async (type, body, done) => {
    try {
      const answer = await spaces.request(type, body);
      if (done) AV.toast(done, "ok");
      return answer;
    } catch (e) { AV.fail(e); return null; }
  };
  spaces.attempt = attempt;

  /* ---- where you were ---- */

  function lastChannels() {
    try { return JSON.parse(localStorage.getItem(LAST_KEY) || "{}") || {}; } catch (e) { return {}; }
  }
  spaces.remember = function (chat) {
    const space = spaces.ofChannel(chat);
    if (!space) return;
    try { localStorage.setItem(LAST_KEY, JSON.stringify({ ...lastChannels(), [space.id]: chat })); } catch (e) { /* only a convenience */ }
  };
  spaces.entrance = function (id) {
    const space = get(id);
    if (!space) return null;
    const last = lastChannels()[id];
    const channel = (space.channels || []).find((c) => c.id === last) || spaces.textChannel(space);
    return channel ? channel.id : null;
  };
  spaces.open = function (id) {
    const chat = spaces.entrance(id);
    if (chat) AV.selectChat(chat);
  };

  /* ---- drawing ---- */

  function initials(name) {
    return String(name || "?").split(/\s+/).filter(Boolean).slice(0, 2).map((word) => Array.from(word)[0].toUpperCase()).join("") || "?";
  }

  spaces.icon = function (view, size, hover) {
    const holder = E("span", { class: "space-icon", "aria-hidden": "true" }, E("span", {}, initials(view.name)));
    holder.style.setProperty("--size", size + "px");
    AV.media.into(holder, holder.firstChild, view.icon, { width: size, height: size, hover });
    return holder;
  };

  /* The colour of the highest role that has one; the style sheet keeps it readable in every theme. */
  spaces.nameColor = function (chat, person) {
    const space = spaces.ofChannel(chat);
    const member = space && spaces.member(space.id, person);
    if (!member) return "";
    const role = rolesOf(space, member.roles).find((r) => COLOR.test(r.color));
    return role ? role.color : "";
  };
  spaces.paint = function (node, color) {
    if (!COLOR.test(color || "")) return node;
    node.classList.add("role-name");
    node.style.setProperty("--role", color);
    return node;
  };
  spaces.roleDot = function (color) {
    const dot = E("span", { class: "role-dot", "aria-hidden": "true" });
    if (COLOR.test(color || "")) dot.style.background = color;
    return dot;
  };
  spaces.roleChip = (role) => E("span", { class: "role-chip" }, spaces.roleDot(role.color), E("span", { class: "truncate" }, role.name));

  /* ---- creating and joining ---- */

  const adminOn = () => !!(me().admin && me().admin.active);
  const connected = () => {
    if (AV.state.net.connected) return true;
    AV.toast("Sem conexão com o servidor. Tente de novo em instantes.", "error");
    return false;
  };

  spaces.createDialog = function () {
    if (!connected()) return;
    if (AV.state.server && AV.state.server.spaceCreation === "admins" && !adminOn()) {
      AV.toast("Neste Angatu Voice, só administradores podem criar servidores.");
      return;
    }
    const name = E("input", { class: "input", maxlength: 40, placeholder: "Nome do servidor", id: "space-name" });
    const description = E("textarea", { class: "input", rows: 2, maxlength: 300, placeholder: "Sobre o que é (opcional)", id: "space-description" });
    let busy = false;
    const create = async (close) => {
      if (busy) return;
      if (!name.value.trim()) { AV.toast("Dê um nome ao servidor.", "error"); name.focus(); return; }
      busy = true;
      const answer = await attempt("space.create", { name: name.value.trim(), description: description.value.trim() }, "Servidor criado.");
      busy = false;
      if (!answer || !answer.space) return;
      close();
      spaces.open(answer.space.id);
    };
    AV.modal("Criar um servidor", (body, close) => {
      name.addEventListener("keydown", (e) => { if (e.key === "Enter") { e.preventDefault(); create(close); } });
      body.append(E("p", { class: "mb-3 text-sm text-muted" }, "Um servidor reúne canais de texto e de voz. Ele nasce com o canal geral e um canal de voz; só entra quem tiver o convite."),
        E("label", { class: "label", for: "space-name" }, "Nome"), name,
        E("label", { class: "label mt-4", for: "space-description" }, "Descrição"), description);
    }, [
      { label: "Cancelar", run: (close) => close() },
      { label: "Criar servidor", primary: true, run: create },
    ]);
  };

  /* One box for every invite: a group code ("AV1.…") joins the group, anything else is looked up as a server. */
  spaces.joinDialog = function () {
    const input = E("input", { class: "input mono", placeholder: "Cole aqui o código", id: "invite-code", maxlength: 4000 });
    const result = E("div", { "aria-live": "polite" });
    let found = null;
    let joinButton = null;
    let busy = false;
    const reset = () => { found = null; AV.fill(result); joinButton.textContent = "Continuar"; };
    const go = async (close) => {
      const code = input.value.trim();
      if (!code) { input.focus(); return; }
      if (busy || !connected()) return;
      busy = true;
      try {
        if (code.startsWith("AV1.")) {
          await AV.joinGroup(code);
          close();
        } else if (!found) {
          const { preview } = await AV.api("POST", "/api/net/space.preview", { invite: code });
          found = preview;
          AV.fill(result, invitePreview(preview));
          joinButton.textContent = preview.member ? "Abrir servidor" : "Entrar no servidor";
        } else if (found.member && get(found.id)) {
          close();
          spaces.open(found.id);
        } else {
          const answer = await spaces.request("space.join", { invite: code });
          close();
          if (answer.space) { AV.toast("Você entrou em " + answer.space.name + ".", "ok"); spaces.open(answer.space.id); }
        }
      } catch (e) { AV.fail(e); } finally { busy = false; }
    };
    AV.modal("Entrar com um convite", (body, close) => {
      input.addEventListener("input", reset);
      input.addEventListener("keydown", (e) => { if (e.key === "Enter") { e.preventDefault(); go(close); } });
      body.append(E("label", { class: "label", for: "invite-code" }, "Convite de servidor ou de grupo"), input, E("div", { class: "mt-4" }, result));
    }, [
      { label: "Cancelar", run: (close) => close() },
      { label: "Continuar", primary: true, run: go, ref: (button) => { joinButton = button; } },
    ]);
  };

  function invitePreview(preview) {
    return E("div", { class: "invite-preview" }, preview.banner && AV.media.banner(preview.banner, "", 420, 120),
      E("div", { class: "flex items-center gap-3 p-3" }, spaces.icon(preview, 56),
        E("div", { class: "min-w-0 flex-1" },
          E("div", { class: "break-words text-base font-bold" }, preview.name),
          preview.description && E("div", { class: "break-words text-sm text-muted" }, preview.description),
          E("div", { class: "text-xs text-faint" }, AV.plural(preview.memberCount || 0, "membro", "membros") + (preview.member ? " · você já participa" : "")))));
  }

  spaces.inviteDialog = async function (id) {
    const space = get(id);
    if (!space) return;
    const answer = await attempt("space.invite", { space: id });
    if (!answer) return;
    const code = E("textarea", { class: "input mono selectable", rows: 2, readonly: true, "aria-label": "Código do convite" });
    code.value = answer.invite;
    AV.modal("Convite para " + space.name, (body) => body.append(
      E("p", { class: "mb-3 text-sm text-muted" }, "Envie este código para quem você quer no servidor. A pessoa usa “Entrar com um convite”."), code), [
      { label: "Fechar", run: (close) => close() },
      { label: "Copiar código", primary: true, run: async (close) => { await navigator.clipboard.writeText(answer.invite); AV.toast("Código copiado.", "ok"); close(); } },
    ]);
  };

  /* ---- moderation ---- */

  const nameIn = (spaceId, person) => AV.people.name(person, ((get(spaceId) || {}).channels || [{}])[0].id);

  function nickDialog(spaceId, person) {
    const self = person === me().id;
    const space = get(spaceId);
    const member = spaces.member(spaceId, person);
    const current = self ? (space.me && space.me.nick) || "" : (member && member.nick) || "";
    const input = E("input", { class: "input", maxlength: 32, value: current, placeholder: "Deixe vazio para usar o nome da pessoa", "aria-label": "Apelido no servidor" });
    const save = async (close) => {
      const answer = await attempt("member.nick", { space: spaceId, person, nick: input.value.trim() }, "Apelido salvo.");
      if (!answer) return;
      membersChanged(spaceId);
      close();
    };
    AV.modal(self ? "Seu apelido em " + space.name : "Apelido de " + nameIn(spaceId, person), (body, close) => {
      input.addEventListener("keydown", (e) => { if (e.key === "Enter") { e.preventDefault(); save(close); } });
      body.append(input);
    }, [{ label: "Cancelar", run: (close) => close() }, { label: "Salvar", primary: true, run: save }]);
  }

  async function rolesDialog(spaceId, person) {
    await spaces.members(spaceId).catch(AV.fail);
    const space = get(spaceId);
    const member = spaces.member(spaceId, person);
    if (!space || !member) return;
    const top = myHeight(space);
    const mine = (space.me && space.me.permissions) || 0;
    const boxes = (space.roles || []).map((role) => {
      const held = member.roles.includes(role.id);
      // Only roles below your own, and only ones whose permissions you hold can be given.
      const allowed = role.position < top && (held || owns(space, me().id) || (role.permissions & ~mine) === 0);
      const input = E("input", { type: "checkbox", value: role.id, disabled: !allowed });
      input.checked = held;
      return E("label", { class: "check-row" + (allowed ? "" : " disabled") }, input, spaces.roleDot(role.color), E("span", { class: "min-w-0 flex-1 truncate" }, role.name));
    });
    AV.modal("Cargos de " + nameIn(spaceId, person), (body) => body.append(...boxes,
      E("p", { class: "mt-3 text-xs text-faint" }, "Cargos acima do seu aparecem desativados.")), [
      { label: "Cancelar", run: (close) => close() },
      { label: "Salvar", primary: true, run: async (close, body) => {
        const roles = [...body.querySelectorAll("input:checked")].map((input) => input.value);
        if (await attempt("member.roles", { space: spaceId, person, roles }, "Cargos salvos.")) { membersChanged(spaceId); close(); }
      } },
    ]);
  }

  function muteDialog(spaceId, person) {
    const member = spaces.member(spaceId, person);
    const muted = member && member.mutedUntil > Date.now();
    const select = E("select", { class: "input", "aria-label": "Por quanto tempo" }, MUTES.map(([minutes, label]) => E("option", { value: minutes, selected: minutes === 10 }, label)));
    const send = async (close, minutes, done) => {
      if (await attempt("space.mute", { space: spaceId, person, minutes }, done)) { membersChanged(spaceId); close(); }
    };
    const name = nameIn(spaceId, person);
    AV.modal("Silenciar " + name, (body) => body.append(
      E("p", { class: "mb-3 text-sm text-muted" }, "A pessoa continua lendo, mas não escreve nem reage neste servidor até o fim do prazo."), select), [
      { label: "Cancelar", run: (close) => close() },
      muted && { label: "Tirar o silêncio", run: (close) => send(close, 0, name + " pode escrever de novo.") },
      { label: "Silenciar", danger: true, run: (close) => send(close, Number(select.value), name + " foi silenciado.") },
    ].filter(Boolean));
  }

  function expelDialog(spaceId, person, ban) {
    const reason = E("input", { class: "input", maxlength: 200, placeholder: "Motivo (opcional)", "aria-label": "Motivo" });
    const name = nameIn(spaceId, person);
    const space = get(spaceId);
    AV.modal((ban ? "Banir " : "Expulsar ") + name + "?", (body) => body.append(
      E("p", { class: "mb-3 text-sm text-muted" }, ban ? "A pessoa sai de " + space.name + " e não volta, nem com um convite, até você desfazer o banimento."
        : "A pessoa sai de " + space.name + " e pode voltar com um convite."), reason), [
      { label: "Cancelar", run: (close) => close() },
      { label: ban ? "Banir" : "Expulsar", danger: true, run: async (close) => {
        close();
        if (await attempt(ban ? "space.ban" : "space.kick", { space: spaceId, person, reason: reason.value.trim() }, name + (ban ? " foi banido." : " foi expulso."))) membersChanged(spaceId);
      } },
    ]);
  }

  async function transfer(spaceId, person) {
    if (!person) return;
    const name = nameIn(spaceId, person);
    const space = get(spaceId);
    if (!(await AV.confirm("Passar " + space.name + " para " + name + "?", "Essa pessoa vira dona do servidor e você perde os poderes de dono. Só ela poderá devolver.", "Transferir", true))) return;
    if (await attempt("space.transfer", { space: spaceId, person }, name + " agora é o dono do servidor.")) AV.refresh().catch(AV.fail);
  }

  spaces.transfer = transfer;

  /* What you may do to one member of a server, in the order people look for it. */
  spaces.moderation = function (spaceId, person) {
    const space = get(spaceId);
    const member = space && spaces.member(spaceId, person);
    if (!member) return [];
    const self = person === me().id;
    const below = !self && outranks(space, member);
    return [
      (self || (below && (has(space, P.roles) || has(space, P.kick)))) && { icon: "edit", label: self ? "Mudar meu apelido" : "Apelido", run: () => nickDialog(spaceId, person) },
      has(space, P.roles) && (self || below) && (space.roles || []).length > 0 && { icon: "shield", label: "Cargos", run: () => rolesDialog(spaceId, person) },
      below && has(space, P.mute) && { icon: "clock", label: "Silenciar", run: () => muteDialog(spaceId, person) },
      below && has(space, P.kick) && { icon: "logout", label: "Expulsar", danger: true, run: () => expelDialog(spaceId, person, false) },
      below && has(space, P.ban) && { icon: "ban", label: "Banir", danger: true, run: () => expelDialog(spaceId, person, true) },
      !self && owns(space, me().id) && { icon: "crown", label: "Transferir o servidor", run: () => transfer(spaceId, person) },
    ].filter(Boolean);
  };

  spaces.leave = async function (id) {
    const space = get(id);
    if (!space) return;
    if (!(await AV.confirm("Sair de " + space.name + "?", "Você deixa de ver os canais dele. Para voltar, use um convite.", "Sair do servidor", true))) return;
    if (await attempt("space.leave", { space: id }, "Você saiu de " + space.name + ".")) removed(id, "left");
  };

  /* ---- channels ---- */

  spaces.channelDialog = function (spaceId, channel, category) {
    const space = get(spaceId);
    if (!space) return;
    const name = E("input", { class: "input", maxlength: 32, value: channel ? channel.name : "", placeholder: "nome-do-canal", id: "channel-name" });
    const types = E("div", { class: "flex flex-wrap gap-2", role: "radiogroup", "aria-label": "Tipo de canal" },
      [["text", "hash", "Texto"], ["voice", "volume", "Voz"]].map(([value, icon, label], i) => {
        const input = E("input", { type: "radio", name: "channel-type", value });
        input.checked = i === 0;
        return E("label", { class: "check-row flex-1" }, input, AV.icon(icon, "ic-sm"), label);
      }));
    const categories = [...new Set((space.channels || []).map((c) => c.category).filter(Boolean))];
    const group = E("input", { class: "input", maxlength: 32, value: channel ? channel.category || "" : category || "", placeholder: "Sem categoria", list: "channel-categories", id: "channel-category" });
    const topic = E("input", { class: "input", maxlength: 200, value: channel ? channel.topic || "" : "", placeholder: "Assunto do canal (opcional)", id: "channel-topic" });
    const readOnly = E("input", { type: "checkbox" });
    readOnly.checked = !!(channel && channel.readOnly);
    let busy = false;
    const save = async (close, body) => {
      if (busy) return;
      if (!name.value.trim()) { AV.toast("Dê um nome ao canal.", "error"); name.focus(); return; }
      const fields = { space: spaceId, name: name.value.trim(), category: group.value.trim(), topic: topic.value.trim(), readOnly: readOnly.checked };
      busy = true;
      const answer = channel ? await attempt("channel.update", { ...fields, channel: channel.id }, "Canal salvo.")
        : await attempt("channel.create", { ...fields, type: body.querySelector('input[name="channel-type"]:checked').value }, "Canal criado.");
      busy = false;
      if (answer) close();
    };
    AV.modal(channel ? "Editar canal" : "Criar canal", (body, close) => {
      name.addEventListener("keydown", (e) => { if (e.key === "Enter") { e.preventDefault(); save(close, body); } });
      body.append(...[
        !channel && E("div", { class: "mb-4" }, E("div", { class: "label" }, "Tipo"), types),
        E("label", { class: "label", for: "channel-name" }, "Nome"), name,
        E("label", { class: "label mt-4", for: "channel-category" }, "Categoria"), group,
        E("datalist", { id: "channel-categories" }, categories.map((c) => E("option", { value: c }))),
        E("label", { class: "label mt-4", for: "channel-topic" }, "Assunto"), topic,
        E("label", { class: "check-row mt-4" }, readOnly, E("span", { class: "min-w-0" }, "Só leitura", E("small", { class: "block text-faint" }, "Só quem gerencia mensagens escreve aqui."))),
      ].filter(Boolean));
    }, [{ label: "Cancelar", run: (close) => close() }, { label: channel ? "Salvar" : "Criar canal", primary: true, run: save }]);
  };

  spaces.deleteChannel = async function (spaceId, channel) {
    if (!(await AV.confirm("Apagar o canal " + channel.name + "?", "As mensagens e os anexos dele somem para todos e não podem ser recuperados.", "Apagar canal", true))) return;
    await attempt("channel.delete", { space: spaceId, channel: channel.id }, "Canal apagado.");
  };

  spaces.channelMenu = function (spaceId, channel, x, y) {
    const space = get(spaceId);
    const manage = has(space, P.channels);
    AV.menu("Ações do canal", [
      ...AV.notify.menuItems(channel.id),
      manage && E("div", { class: "ctx-sep", role: "separator" }),
      manage && AV.menuItem("edit", "Editar canal", () => spaces.channelDialog(spaceId, channel)),
      manage && AV.menuItem("plus", "Criar canal", () => spaces.channelDialog(spaceId, null, channel.category)),
      manage && AV.menuItem("trash", "Apagar canal", () => spaces.deleteChannel(spaceId, channel), true),
    ], x, y);
  };

  spaces.menu = function (spaceId, x, y) {
    const space = get(spaceId);
    if (!space) return;
    const sep = () => E("div", { class: "ctx-sep", role: "separator" });
    AV.menu("Ações de " + space.name, [
      (has(space, P.invite) || has(space, P.space)) && AV.menuItem("user-plus", "Convidar pessoas", () => spaces.inviteDialog(spaceId)),
      AV.menuItem("settings", spaces.manages(space) ? "Configurações do servidor" : "Membros e informações", () => AV.openSpaceSettings(spaceId)),
      has(space, P.channels) && AV.menuItem("plus", "Criar canal", () => spaces.channelDialog(spaceId, null)),
      AV.menuItem("edit", "Mudar meu apelido", () => { spaces.members(spaceId).then(() => nickDialog(spaceId, me().id), AV.fail); }),
      sep(),
      ...AV.notify.menuItems(spaceId),
      !owns(space, me().id) && sep(),
      !owns(space, me().id) && AV.menuItem("logout", "Sair do servidor", () => spaces.leave(spaceId), true),
    ], x, y);
  };

  /* ---- live events ---- */


  function removed(id, reason) {
    const space = get(id);
    if (!space) return;
    const here = (spaces.ofChannel(AV.chat) || {}).id === id;
    const inCall = (space.channels || []).some((c) => c.id === AV.rtc.room);
    if (inCall) AV.rtc.leave();
    forget(id);
    if (here) AV.selectChat("publico");
    AV.refreshSpaceSettings(id);
    const sentence = { kicked: "Você foi expulso de " + space.name + ".", banned: "Você foi banido de " + space.name + ".", deleted: "O servidor " + space.name + " foi apagado." }[reason];
    if (sentence) AV.toast(sentence);
    AV.repaint();
  }

  spaces.wire = function () {
    AV.on("space.update", follow);
    AV.on("space.remove", ({ id, reason }) => removed(id, reason));
    AV.on("space.members", ({ space }) => membersChanged(space));
    AV.on("net", ({ connected: up }) => { if (up) [...roster.keys()].forEach(membersChanged); });
  };
})();
