"use strict";
/* The administrator's panel. The server decides every power; the page only asks and shows what it answered. An older
   server gets only what it already knew (storage, bans and wiping), and nothing is asked again and again except the
   overview while someone is looking at it. */
(function () {
  const E = AV.el;
  const OVERVIEW_EVERY_MS = 30000;
  const SEARCH_DELAY_MS = 350;
  const REPORT_TOAST_MS = 9000;
  const CALL_JOIN_MS = 1500;
  const AUDIT_PAGE = 100;
  const BAN_ROWS = 50;
  // The server lists this many bans at most.
  const BANS_LISTED = 500;
  const PROFILES_PER_ASK = 100;
  const NOTE_MAX = 500;
  const REASON_MAX = 200;
  const MOTD_MAX = 500;
  const LOCATE_PAGES = 4;
  const WIPE_PHRASE = "APAGAR TUDO";
  const MIB = 1048576;
  const GIB = MIB * 1024;
  const TIB = GIB * 1024;
  const PERSON = /^[0-9a-f]{20}$/;
  const MENTION = /<@([0-9a-f]{20})>/g;
  const MUTES = [[10, "10 minutos"], [60, "1 hora"], [720, "12 horas"], [1440, "24 horas"], [10080, "7 dias"], [43200, "30 dias"]];
  const SETTING_NAMES = { motd: "mensagem do dia", spaceCreation: "quem cria servidores", maxUploadBytes: "tamanho máximo de anexo",
    attachmentLimitBytes: "espaço para anexos", mediaLimitBytes: "espaço para fotos e GIFs", sendsPerTenSeconds: "limite de envio" };
  const ACTIONS = {
    "admin.kick": "Pessoa expulsa", "admin.ban": "Pessoa banida", "admin.unban": "Banimento removido", "admin.mute": "Silêncio de uma pessoa",
    "admin.clear": "Conversa apagada", "admin.wipe": "Todas as mensagens apagadas", "admin.report.resolve": "Denúncia analisada",
    "admin.settings.set": "Configurações alteradas", "admin.space.delete": "Servidor apagado pela administração",
    "space.delete": "Servidor apagado", "space.update": "Servidor alterado", "space.media": "Imagem do servidor alterada",
    "space.invite.reset": "Convite renovado", "space.transfer": "Servidor transferido", "space.kick": "Expulsão de um servidor",
    "space.ban": "Banimento em um servidor", "space.unban": "Banimento removido em um servidor", "space.mute": "Silêncio em um servidor",
    "member.nick": "Apelido alterado", "member.roles": "Cargos de um membro alterados", "role.create": "Cargo criado", "role.update": "Cargo alterado",
    "role.delete": "Cargo apagado", "role.reorder": "Cargos reordenados", "channel.create": "Canal criado", "channel.update": "Canal alterado",
    "channel.delete": "Canal apagado", "channel.reorder": "Canais reordenados", "chat.edit": "Mensagem de outra pessoa editada",
    "chat.replaceFile": "Anexo de outra pessoa trocado", "chat.delete": "Mensagem de outra pessoa apagada", "chat.pin": "Mensagem fixada",
    "chat.unpin": "Mensagem desafixada",
  };

  let panel = null;
  let release = null;
  let section = "overview";
  let view = null;
  let openReports = 0;
  // Names asked of the server for people the app does not know, kept for the session.
  const profileNames = new Map();

  const modern = () => !!(AV.state && AV.state.server);
  const myId = () => AV.state.me.id;
  const net = (type, body) => AV.api("POST", "/api/net/" + type, body || {});
  const count = (n) => Number(n || 0).toLocaleString("pt-BR");
  const when = (ts) => (ts ? AV.moment(ts) : "data desconhecida");
  const shortId = (id) => String(id || "").slice(0, 8);

  /* Sizes up to terabytes, without a useless ",0": the limits of a server are far above what AV.bytes was made for. */
  function size(bytes) {
    const n = Number(bytes) || 0;
    const [unit, name] = n >= TIB ? [TIB, "TB"] : n >= GIB ? [GIB, "GB"] : n >= MIB ? [MIB, "MB"] : [1024, "KB"];
    const amount = unit === 1024 && n > 0 ? Math.max(1, n / unit) : n / unit;
    return amount.toLocaleString("pt-BR", { maximumFractionDigits: unit === 1024 ? 0 : 1 }) + " " + name;
  }

  function lasted(ms) {
    const minutes = Math.floor((Number(ms) || 0) / 60000);
    const d = Math.floor(minutes / 1440);
    const h = Math.floor((minutes % 1440) / 60);
    if (d) return d + " d " + h + " h";
    if (h) return h + " h " + (minutes % 60) + " min";
    return minutes ? minutes + " min" : "menos de 1 min";
  }

  const personName = (id, fallback) => AV.people.name(id, null, fallback || profileNames.get(id) || "Participante " + shortId(id));

  async function learnNames(ids) {
    if (!modern()) return;
    const unknown = [...new Set(ids)].filter((id) => PERSON.test(id) && !profileNames.has(id));
    for (let at = 0; at < unknown.length; at += PROFILES_PER_ASK) {
      const answer = await net("profile.many", { ids: unknown.slice(at, at + PROFILES_PER_ASK) });
      (answer.profiles || []).forEach((p) => profileNames.set(p.id, p.name));
    }
  }

  /* ---- pieces shared by the sections ---- */

  const loading = () => E("div", { class: "chat-more" }, E("span", { class: "spinner", "aria-hidden": "true" }), "Carregando…");

  const failure = (error, retry) => E("div", { class: "flex flex-col items-center gap-3 py-6 text-center" },
    E("p", { class: "text-danger", role: "alert" }, error.message || "Não foi possível carregar."),
    E("button", { class: "btn", onclick: retry }, AV.icon("refresh", "ic-sm"), "Tentar de novo"));

  const heading = (title, ...tools) => E("div", { class: "mb-4 flex flex-wrap items-center justify-between gap-3 md:pr-12" },
    E("h2", { class: "text-xl font-bold" }, title), E("div", { class: "flex flex-wrap items-center gap-3" }, tools));

  const chip = (text, tone) => E("span", { class: "chip" + (tone ? " chip-" + tone : "") }, text);

  const anchored = (button, label, items) => {
    const r = button.getBoundingClientRect();
    AV.menu(label, items, r.left, r.bottom + 4);
  };

  /* When what held the focus left the screen, the keyboard goes back to the section's tab instead of nowhere. */
  function regainFocus() {
    if (panel && document.activeElement === document.body) panel.querySelector('[role="tab"][aria-selected="true"]').focus();
  }

  /* A list read page by page. Rows are built again only when what they show changes, and an answer to an older request
     (an earlier search, a section already left) never reaches the screen. `offset` says the server counts rows, so a
     row that comes or goes moves the next page with it. */
  function paged(ctx, { ask, key, sign, row, empty, label, more, offset }) {
    const list = E("ul", { class: "admin-list card", "aria-label": label, hidden: true });
    const status = E("div", { role: "status" });
    const button = E("button", { class: "btn mt-3 w-full sm:w-auto", hidden: true, onclick: () => next() }, more || "Carregar mais");
    const node = E("div", {}, list, status, button);
    const draw = AV.keyed(list);
    let items = [];
    let cursor = 0;
    let ticket = 0;

    const paint = () => {
      draw(items.map((item) => [key(item), sign ? sign(item) : JSON.stringify(item), () => E("li", { class: "admin-item" }, row(item))]));
      list.hidden = !items.length;
    };
    const settle = () => {
      paint();
      button.hidden = !cursor;
      AV.fill(status, !items.length && !cursor && E("p", { class: "py-8 text-center text-muted" }, empty()));
      if (!items.length && cursor) next();
    };
    async function next() {
      const mine = ticket;
      button.disabled = true;
      if (!items.length) AV.fill(status, loading());
      try {
        const answer = await ask(cursor);
        if (!ctx.alive() || mine !== ticket) return;
        const known = new Set(items.map(key));
        items = items.concat(answer.items.filter((item) => !known.has(key(item))));
        cursor = answer.next;
        button.disabled = false;
        settle();
      } catch (e) {
        if (!ctx.alive() || mine !== ticket) return;
        button.disabled = false;
        button.hidden = true;
        AV.fill(status, failure(e, next));
      }
    }
    return {
      node,
      paint,
      reset() {
        ticket++;
        items = [];
        cursor = 0;
        button.hidden = true;
        paint();
        next();
      },
      put(item, front) {
        const at = items.findIndex((other) => key(other) === key(item));
        if (at >= 0) items[at] = item;
        else if (front) {
          items.unshift(item);
          if (offset && cursor) cursor++;
        } else return;
        settle();
      },
      drop(id) {
        const at = items.findIndex((item) => key(item) === id);
        if (at < 0) return;
        const held = list.children[at] && list.children[at].contains(document.activeElement);
        items.splice(at, 1);
        if (offset && cursor) cursor--;
        settle();
        if (!held) return;
        // The row under the keyboard is gone: the focus moves to its neighbour.
        const near = list.children[Math.min(at, items.length - 1)];
        const target = near && near.querySelector("button, summary");
        if (target) target.focus();
        else regainFocus();
      },
    };
  }

  /* A dialog that sends something stays open, with what was typed, until the server accepts it; a second click while it
     is on the way does nothing. `send` answers what to do once the dialog is gone, or nothing if it was refused. */
  function sending(send) {
    let busy = false;
    return async (close) => {
      if (busy) return;
      busy = true;
      const then = await send();
      if (!then) { busy = false; return; }
      // Closed first, so the focus is back on the row before the row changes under it. The server's own event may have
      // taken the row away already, while the dialog was open.
      close();
      then();
      regainFocus();
    };
  }

  /* ---- moderation, the same from every section ---- */

  function muteDialog(person, after) {
    const choice = E("select", { class: "input", "aria-label": "Por quanto tempo" }, MUTES.map(([m, text]) => E("option", { value: m }, text)));
    AV.modal("Silenciar " + person.name + "?", (body) => body.append(
      E("p", { class: "mb-3 text-sm text-muted" }, "A pessoa continua lendo, mas não envia, edita nem reage até o prazo acabar."), choice), [
      { label: "Cancelar", run: (close) => close() },
      { label: "Silenciar", primary: true, run: sending(async () => {
        const minutes = Number(choice.value);
        const text = choice.options[choice.selectedIndex].textContent;
        const done = await AV.admin("mute", { id: person.id, minutes }, person.name + " foi silenciado por " + text + ".");
        return done && (() => after({ mutedUntil: Date.now() + minutes * 60000 }));
      }) }]);
  }

  async function unmute(person, after) {
    if (await AV.admin("mute", { id: person.id, minutes: 0 }, person.name + " voltou a poder escrever.")) after({ mutedUntil: 0 });
  }

  async function kick(person, after) {
    if (!(await AV.confirm("Expulsar " + person.name + "?", "A pessoa é desconectada agora. O aplicativo dela tenta voltar em um minuto.", "Expulsar", true))) return;
    if (await AV.admin("kick", { id: person.id }, person.name + " foi desconectado.")) after({ online: false });
  }

  function banDialog(person, after) {
    const reason = E("input", { class: "input", maxlength: REASON_MAX, placeholder: "Motivo (opcional)", "aria-label": "Motivo do banimento" });
    AV.modal("Banir " + person.name + "?", (body) => body.append(
      E("p", { class: "mb-3 text-sm text-muted" }, "A pessoa é desconectada e não consegue voltar, nem por esta identidade nem pelo endereço de internet de onde conectou."), reason), [
      { label: "Cancelar", run: (close) => close() },
      { label: "Banir", danger: true, run: sending(async () => {
        const done = await AV.admin("ban", { id: person.id, reason: reason.value.trim() }, person.name + " foi banido.");
        return done && (() => after({ banned: true, online: false }));
      }) }]);
  }

  async function unban(person, after) {
    if (!(await AV.confirm("Remover o banimento de " + person.name + "?", "A pessoa volta a poder se conectar ao servidor.", "Remover banimento"))) return;
    if (await AV.admin("unban", { id: person.id }, "Banimento removido.")) after({ banned: false });
  }

  /* A card opened over the panel can take the person to a conversation, at once ("Mensagem") or after joining a call
     ("Chamar"): the panel then gets out of the way. The direct conversation is given as the card's context, so it does
     not offer to mention the person in whatever conversation lies behind. */
  function showProfile(id) {
    const before = AV.chat;
    const moved = () => { if (panel && AV.chat !== before) leave(); };
    AV.openProfileCard(id, { chat: "dm:" + id });
    const card = AV.topLayer();
    if (card && card !== panel) card.addEventListener("click", () => { moved(); setTimeout(moved, CALL_JOIN_MS); });
  }

  /* `person` is a row of the server's list of people; `after` receives what changed. */
  function moderationItems(person, after) {
    const items = [];
    if (AV.openProfileCard) items.push(AV.menuItem("users", "Ver perfil", () => showProfile(person.id)));
    if (person.admin || person.id === myId()) return items;
    items.push(person.mutedUntil > Date.now()
      ? AV.menuItem("volume", "Retirar o silêncio", () => unmute(person, after))
      : AV.menuItem("clock", "Silenciar…", () => muteDialog(person, after)));
    if (person.online) items.push(AV.menuItem("logout", "Expulsar", () => kick(person, after), true));
    items.push(person.banned
      ? AV.menuItem("check", "Remover banimento", () => unban(person, after))
      : AV.menuItem("ban", "Banir", () => banDialog(person, after), true));
    return items;
  }

  /* ---- overview ---- */

  function statTile(label, run) {
    const value = E("span", { class: "admin-stat-value" }, "…");
    const node = E(run ? "button" : "div", { class: "admin-stat card", type: run ? "button" : null, onclick: run || null },
      E("span", { class: "admin-stat-label flex items-center justify-between gap-1" }, label, run && AV.icon("chevron-right", "ic-sm")), value);
    return { node, set: (text) => { value.textContent = text; } };
  }

  /* How much of a limit is taken: the bar, the figures in words, and a warning in words too, never by colour alone. */
  function usage(label) {
    const figures = E("span", { class: "text-muted" }, "…");
    const warning = E("small", { class: "font-semibold", hidden: true });
    const fill = E("i");
    const bar = E("div", { class: "admin-usage", role: "meter", "aria-label": label, "aria-valuemin": 0, "aria-valuemax": 100 }, fill);
    const node = E("div", { class: "py-3" }, E("div", { class: "mb-1.5 flex flex-wrap justify-between gap-x-3 text-sm" }, E("span", { class: "font-semibold" }, label), figures), bar, warning);
    return {
      node,
      set(used, limit) {
        const share = limit > 0 ? Math.min(1, used / limit) : 0;
        const percent = Math.round(share * 100);
        const part = used > 0 && percent < 1 ? "menos de 1%" : percent + "%";
        figures.textContent = limit > 0 ? size(used) + " de " + size(limit) + " (" + part + ")" : size(used);
        bar.hidden = !(limit > 0);
        fill.style.width = (used > 0 ? Math.max(1, percent) : 0) + "%";
        const level = share >= 0.95 ? "full" : share >= 0.8 ? "warn" : "";
        bar.dataset.level = level;
        bar.setAttribute("aria-valuenow", percent);
        bar.setAttribute("aria-valuetext", figures.textContent);
        warning.hidden = !level;
        warning.className = "mt-1 block " + (level === "full" ? "text-danger" : "text-warn");
        warning.textContent = level === "full" ? "No limite." : "Perto do limite.";
      },
    };
  }

  function wipeDialog(done) {
    const input = E("input", { class: "input", autocomplete: "off", "aria-label": "Digite " + WIPE_PHRASE + " para confirmar" });
    let confirm = null;
    input.addEventListener("input", () => { confirm.disabled = input.value.trim() !== WIPE_PHRASE; });
    AV.modal("Apagar todas as mensagens?", (body) => body.append(
      E("p", { class: "mb-3 text-sm text-muted" }, "Todas as conversas ficam vazias para todos, com os anexos. Não dá para desfazer. Para confirmar, digite ", E("b", {}, WIPE_PHRASE), "."), input), [
      { label: "Cancelar", run: (close) => close() },
      { label: "Apagar tudo", danger: true, ref: (button) => { confirm = button; button.disabled = true; }, run: sending(async () => {
        const answer = await AV.admin("wipe", { confirm: WIPE_PHRASE });
        if (!answer) return null;
        AV.toast(AV.plural(answer.removed || 0, "mensagem apagada", "mensagens apagadas") + ".", "ok");
        return done;
      }) }]);
  }

  function overviewSection(ctx) {
    const full = modern();
    const stamp = E("span", { class: "text-xs text-faint" });
    const problem = E("p", { class: "mb-3 text-sm text-danger", role: "alert", hidden: true });
    const tiles = full ? [
      ["online", "Pessoas online", count],
      ["sessions", "Aparelhos conectados", count],
      ["people", "Pessoas cadastradas", count],
      ["spaces", "Servidores", count],
      ["messageCount", "Mensagens", count],
      ["openReports", "Denúncias abertas", count, () => show("reports")],
      ["uptimeMs", "Servidor no ar há", lasted],
    ] : [["messageCount", "Mensagens", count]];
    const built = tiles.map(([key, label, format, run]) => ({ key, format, ...statTile(label, run) }));
    const meters = [
      ["attachmentBytes", "attachmentLimit", usage("Anexos")],
      full && ["mediaBytes", "mediaLimit", usage("Fotos e GIFs de perfis e servidores")],
      ["messageBytes", null, usage("Texto das mensagens")],
      full && ["memoryUsed", "memoryMax", usage("Memória do servidor")],
    ].filter(Boolean);
    ctx.root.append(
      heading("Visão geral", stamp, E("button", { class: "btn", onclick: () => read() }, AV.icon("refresh", "ic-sm"), "Atualizar")),
      problem,
      E("div", { class: "grid grid-cols-2 gap-3 sm:grid-cols-3 xl:grid-cols-4" }, built.map((t) => t.node)),
      E("h3", { class: "mt-8 mb-2 font-bold" }, full ? "Armazenamento e memória" : "Armazenamento"),
      E("div", { class: "card px-4 py-1" }, meters.map(([, , meter]) => meter.node),
        E("p", { class: "py-3 text-sm text-faint" }, "Nenhuma mensagem é apagada sozinha. Só os anexos mais antigos saem quando passam do limite.")),
      E("h3", { class: "mt-8 mb-2 font-bold" }, "Zona de risco"),
      E("div", { class: "card px-4" }, E("div", { class: "row" }, E("div", { class: "row-text" }, E("div", { class: "font-semibold" }, "Apagar todas as mensagens"),
        E("small", {}, "Remove do servidor as mensagens e os anexos de todas as conversas, para todos.")),
      E("button", { class: "btn btn-danger", onclick: () => wipeDialog(read) }, AV.icon("trash", "ic-sm"), "Apagar tudo"))));

    let timer = 0;
    let reading = false;
    async function read() {
      clearTimeout(timer);
      if (reading) return;
      reading = true;
      try {
        const data = full ? await net("admin.overview") : await AV.api("POST", "/api/admin/stats", {});
        if (!ctx.alive()) return;
        built.forEach((t) => t.set(t.format(data[t.key])));
        meters.forEach(([used, limit, meter]) => meter.set(data[used] || 0, limit ? data[limit] || 0 : 0));
        if (full) setCount(data.openReports);
        problem.hidden = true;
        stamp.textContent = "Atualizado às " + new Date().toLocaleTimeString("pt-BR");
      } catch (e) {
        if (!ctx.alive()) return;
        problem.textContent = e.message;
        problem.hidden = false;
      } finally {
        reading = false;
        // Read again only while someone can be looking at it.
        if (ctx.alive() && !AV.display.hidden()) timer = setTimeout(read, OVERVIEW_EVERY_MS);
      }
    }
    const unwatch = AV.display.onVisibility((hidden) => { if (hidden) clearTimeout(timer); else read(); });
    read();
    return {
      dispose() { clearTimeout(timer); unwatch(); },
      report(report, open) { built.filter((t) => t.key === "openReports").forEach((t) => t.set(count(open))); },
    };
  }

  /* ---- people ---- */

  function peopleSection(ctx) {
    const input = E("input", { class: "input", type: "search", maxlength: 64, placeholder: "Buscar por nome ou identificador", "aria-label": "Buscar pessoas por nome ou identificador" });
    const people = paged(ctx, {
      ask: async (offset) => {
        const answer = await net("admin.people", { q: input.value.trim(), offset });
        return { items: answer.people || [], next: answer.next };
      },
      key: (p) => p.id,
      label: "Pessoas",
      offset: true,
      empty: () => (input.value.trim() ? "Ninguém encontrado com essa busca." : "Ninguém se conectou ainda."),
      row: (p) => {
        const mine = p.id === myId();
        const items = () => moderationItems(p, (change) => people.put({ ...p, ...change }));
        const actionable = !!AV.openProfileCard || !(p.admin || mine);
        return E("div", { class: "flex flex-wrap items-center gap-3" },
          AV.avatar(p.id, p.name, "", p.online),
          E("div", { class: "min-w-0 flex-1 basis-44" },
            E("div", { class: "flex flex-wrap items-center gap-2" }, E("span", { class: "font-semibold" }, p.name),
              mine && chip("Você"), p.admin && chip("Administrador"), p.banned && chip("Banido", "danger"),
              p.mutedUntil > Date.now() && chip("Silenciado até " + when(p.mutedUntil), "warn")),
            E("small", { class: "block text-muted" }, (p.online ? "Online agora" : "Visto em " + when(p.lastSeen)) + " · desde " + new Date(p.firstSeen).toLocaleDateString("pt-BR")),
            E("small", { class: "mono selectable block text-faint" }, p.id)),
          actionable && E("button", { class: "btn ml-auto", "aria-haspopup": "menu", "aria-label": "Ações para " + p.name,
            onclick: (e) => anchored(e.currentTarget, "Ações para " + p.name, items()) }, AV.icon("more", "ic-sm"), "Ações"));
      },
    });
    const search = AV.debounce(() => { if (ctx.alive()) people.reset(); }, SEARCH_DELAY_MS);
    input.addEventListener("input", search);
    ctx.root.append(heading("Pessoas"), E("div", { class: "mb-3" }, input), people.node);
    people.reset();
    return {};
  }

  /* ---- spaces ---- */

  function deleteSpaceDialog(space, done) {
    const input = E("input", { class: "input", autocomplete: "off", "aria-label": "Digite o nome do servidor para confirmar" });
    let confirm = null;
    input.addEventListener("input", () => { confirm.disabled = input.value !== space.name; });
    AV.modal("Apagar o servidor?", (body) => body.append(
      E("p", { class: "mb-3 break-words text-sm text-muted" }, "Os canais, as mensagens e os anexos somem para todos (",
        AV.plural(space.memberCount, "membro", "membros"), "). Não dá para desfazer. Para confirmar, digite o nome exato: ", E("b", { class: "selectable" }, space.name)), input), [
      { label: "Cancelar", run: (close) => close() },
      { label: "Apagar servidor", danger: true, ref: (button) => { confirm = button; button.disabled = true; }, run: sending(async () => {
        try {
          await net("admin.space.delete", { space: space.id, confirm: space.name });
        } catch (e) { AV.fail(e); return null; }
        AV.toast("Servidor apagado.", "ok");
        return done;
      }) }]);
  }

  function spacesSection(ctx) {
    const spaces = paged(ctx, {
      ask: async (offset) => {
        const answer = await net("admin.spaces", { offset });
        return { items: answer.spaces || [], next: answer.next };
      },
      key: (s) => s.id,
      label: "Servidores",
      offset: true,
      empty: () => "Nenhum servidor foi criado ainda.",
      row: (s) => E("div", { class: "flex flex-wrap items-center gap-3" },
        E("div", { class: "min-w-0 flex-1 basis-52" }, E("div", { class: "font-semibold" }, s.name),
          E("small", { class: "block text-muted" }, "De " + (s.ownerName || personName(s.owner)) + " · " + AV.plural(s.memberCount, "membro", "membros")
            + " · " + AV.plural(s.channels, "canal", "canais") + " · criado em " + new Date(s.createdAt).toLocaleDateString("pt-BR"))),
        E("button", { class: "btn btn-danger ml-auto", "aria-label": "Apagar o servidor " + s.name, onclick: () => deleteSpaceDialog(s, () => spaces.drop(s.id)) },
          AV.icon("trash", "ic-sm"), "Apagar")),
    });
    ctx.root.append(heading("Servidores"), spaces.node);
    spaces.reset();
    return {};
  }

  /* ---- reports ---- */

  const REPORT_FILTERS = [["open", "Abertas"], ["resolved", "Resolvidas"], ["dismissed", "Descartadas"]];
  const EMPTY_REPORTS = { open: "Nenhuma denúncia esperando análise.", resolved: "Nenhuma denúncia resolvida.", dismissed: "Nenhuma denúncia descartada." };

  const withNames = (text) => String(text || "").replace(MENTION, (all, id) => "@" + personName(id));

  function chatLabel(chat) {
    if (chat.includes("+")) return "Conversa privada de outras pessoas";
    return AV.chatName(chat) || "Conversa de que você não participa";
  }

  const reachable = (chat) => !!chat && !chat.includes("+") && AV.chatName(chat) !== null;

  /* A report filed before the server recorded positions carries none: the search finds the message by the words
     reported, in that conversation. */
  async function positionOf(report) {
    const line = String(report.text || "").replace(MENTION, "\n").split("\n").map((part) => part.trim()).find((part) => part.length >= 2);
    if (!line) return 0;
    const q = line.slice(0, 80).replace(/[\ud800-\udbff]$/, "").trim();
    let before = 0;
    for (let page = 0; page < LOCATE_PAGES; page++) {
      const answer = await net("chat.search", { q, chat: report.chat, from: report.person, limit: 50, ...(before ? { before } : {}) });
      const hit = answer.messages.find((m) => m.id === report.message);
      if (hit) return hit.seq;
      if (!answer.next) break;
      before = answer.next;
    }
    return 0;
  }

  async function goToReported(report, button) {
    let seq = Number(report.seq) || 0;
    if (!seq) {
      button.disabled = true;
      // Without a position the message is still found if it is among the latest ones.
      try { seq = await positionOf(report); } catch (e) { console.warn("reported message not located", e); }
      button.disabled = false;
    }
    if (!panel) return;
    leave();
    AV.search.goTo(report.chat, report.message, seq);
  }

  /* Back to the conversations: the panel and the settings behind it both close. */
  function leave() {
    close(true);
    AV.closeSettings();
  }

  async function moderateReported(report, button) {
    button.disabled = true;
    let person = null;
    try {
      const answer = await net("admin.people", { q: report.person });
      person = (answer.people || []).find((p) => p.id === report.person);
    } catch (e) { AV.fail(e); }
    button.disabled = false;
    if (!button.isConnected) return;
    // This screen shows nothing of the person's state, so nothing needs redrawing afterwards.
    const items = moderationItems(person || { id: report.person, name: report.personName }, () => {});
    if (!items.length) { AV.toast(person && person.admin ? "Não é possível agir sobre um administrador." : "Não há ações para esta pessoa."); return; }
    // Disabled while the server answered, the button lost the focus the menu has to give back.
    button.focus({ preventScroll: true });
    anchored(button, "Ações para " + report.personName, items);
  }

  function resolveDialog(report, status, done) {
    const dismiss = status === "dismissed";
    const note = E("textarea", { class: "input", rows: 3, maxlength: NOTE_MAX, "aria-label": "Anotação (opcional)", placeholder: "Anotação (opcional)" });
    AV.modal(dismiss ? "Descartar a denúncia?" : "Marcar como resolvida?", (body) => body.append(
      E("p", { class: "mb-3 text-sm text-muted" }, (dismiss ? "Use quando não houver o que fazer." : "Use quando o caso já tiver sido tratado.")
        + " A anotação fica registrada para os administradores."), note), [
      { label: "Cancelar", run: (close) => close() },
      { label: dismiss ? "Descartar" : "Resolver", primary: true, run: sending(async () => {
        let answer;
        try {
          answer = await net("admin.report.resolve", { id: report.id, status, note: note.value.trim() });
        } catch (e) { AV.fail(e); return null; }
        AV.toast(dismiss ? "Denúncia descartada." : "Denúncia resolvida.", "ok");
        return () => done(answer.report);
      }) }]);
  }

  function reportRow(report, changed) {
    const open = report.status === "open";
    const text = withNames(report.text);
    const files = report.attachments ? AV.plural(report.attachments, "anexo", "anexos") : "";
    return E("article", { class: "flex flex-col gap-2", "aria-label": "Denúncia contra " + report.personName },
      E("div", { class: "flex flex-wrap items-baseline justify-between gap-x-3" },
        E("div", {}, E("span", { class: "text-muted" }, "Contra "), E("b", {}, report.personName)),
        E("small", { class: "text-faint" }, when(report.at))),
      E("p", { class: "selectable whitespace-pre-wrap" }, report.reason),
      E("small", { class: "text-muted" }, "Denunciado por " + report.reporterName),
      report.message && E("details", { class: "admin-disclosure" }, E("summary", {}, "Ver a mensagem denunciada"),
        E("div", { class: "admin-quote" }, E("small", { class: "block text-faint" }, chatLabel(report.chat || "") + " · " + when(report.messageTs)),
          E("div", { class: "selectable" }, text || "Mensagem sem texto."), files && E("small", { class: "block text-muted" }, "Com " + files + "."))),
      !open && E("div", { class: "text-sm text-muted" },
        E("div", {}, (report.status === "resolved" ? "Resolvida por " : "Descartada por ")
          + (report.resolvedBy === myId() ? "você" : personName(report.resolvedBy)) + " em " + when(report.resolvedAt)),
        report.note && E("div", { class: "selectable whitespace-pre-wrap" }, "Anotação: " + report.note)),
      E("div", { class: "mt-1 flex flex-wrap gap-2" },
        report.message && reachable(report.chat) && E("button", { class: "btn", onclick: (e) => goToReported(report, e.currentTarget) }, AV.icon("chat", "ic-sm"), "Ir até a mensagem"),
        E("button", { class: "btn", "aria-haspopup": "menu", onclick: (e) => moderateReported(report, e.currentTarget) }, AV.icon("shield", "ic-sm"), "Moderar"),
        // The two ways of closing a report stay together when the line wraps.
        open && E("div", { class: "ml-auto flex gap-2" },
          E("button", { class: "btn", onclick: () => resolveDialog(report, "dismissed", changed) }, "Descartar"),
          E("button", { class: "btn btn-primary", onclick: () => resolveDialog(report, "resolved", changed) }, AV.icon("check", "ic-sm"), "Resolver"))));
  }

  function reportsSection(ctx) {
    let filter = "open";
    const changed = (report) => { if (report.status === filter) reports.put(report, true); else reports.drop(report.id); };
    const reports = paged(ctx, {
      ask: async (offset) => {
        const asked = filter;
        const answer = await net("admin.reports", { status: asked, offset });
        const list = answer.reports || [];
        learnNames(list.map((r) => r.resolvedBy).filter(Boolean)).then(() => { if (ctx.alive()) reports.paint(); })
          .catch((e) => console.warn("names unavailable", e));
        return { items: list, next: answer.next };
      },
      key: (r) => r.id,
      sign: (r) => JSON.stringify(r) + (r.resolvedBy ? personName(r.resolvedBy) : ""),
      label: "Denúncias",
      offset: true,
      empty: () => EMPTY_REPORTS[filter],
      row: (r) => reportRow(r, changed),
    });
    const buttons = REPORT_FILTERS.map(([status, label]) => E("button", { class: "tab flex-1 sm:flex-none", type: "button", "aria-pressed": String(status === filter),
      onclick: () => {
        if (filter === status) return;
        filter = status;
        buttons.forEach((b, i) => b.setAttribute("aria-pressed", String(REPORT_FILTERS[i][0] === filter)));
        reports.reset();
      } }, label, status === "open" && countBadge()));
    ctx.root.append(heading("Denúncias"), E("div", { class: "segmented mb-3 sm:w-fit", role: "group", "aria-label": "Situação das denúncias" }, buttons), reports.node);
    reports.reset();
    return { report: changed };
  }

  /* ---- global settings ---- */

  const decimal = (n) => String(Math.round(n * 100) / 100).replace(".", ",");

  /* A size typed in readable units. `read` answers the bytes, or what is wrong with the text. */
  function sizeField({ key, label, help, units, min, max }, bytes) {
    const unit = units.includes("GB") && bytes >= GIB ? "GB" : units[0];
    const scale = (name) => (name === "GB" ? GIB : MIB);
    const input = E("input", { class: "input w-32", inputmode: "decimal", autocomplete: "off", maxlength: 12, "aria-label": label });
    input.value = decimal(bytes / scale(unit));
    const select = units.length > 1 ? E("select", { class: "input w-24", "aria-label": "Unidade: " + label }, units.map((u) => E("option", { value: u, selected: u === unit }, u))) : null;
    const first = input.value + unit;
    return {
      key,
      label,
      help,
      input,
      control: E("div", { class: "flex items-center gap-2" }, input, select || E("span", { class: "text-muted" }, unit)),
      dirty: () => input.value.trim() + (select ? select.value : unit) !== first,
      read() {
        const text = input.value.trim().replace(",", ".");
        const value = /^\d+(\.\d+)?$/.test(text) ? Math.round(Number(text) * scale(select ? select.value : unit)) : NaN;
        if (Number.isNaN(value)) return { error: "Digite um número, como 25 ou 1,5." };
        if (value < min) return { error: "O mínimo é " + size(min) + "." };
        if (value > max) return { error: "O máximo é " + size(max) + "." };
        return { value };
      },
    };
  }

  function settingsFields(settings) {
    const motd = E("textarea", { class: "input", rows: 3, maxlength: MOTD_MAX, "aria-label": "Mensagem do dia" });
    motd.value = settings.motd || "";
    const counter = E("small", { class: "block text-right text-faint" });
    const tally = () => { counter.textContent = motd.value.length + " de " + MOTD_MAX; };
    motd.addEventListener("input", tally);
    tally();
    const creation = E("select", { class: "input w-full sm:w-64", "aria-label": "Quem pode criar servidores" },
      [["anyone", "Qualquer pessoa"], ["admins", "Só administradores"]].map(([v, text]) => E("option", { value: v, selected: v === settings.spaceCreation }, text)));
    const sends = E("input", { class: "input w-32", inputmode: "numeric", autocomplete: "off", maxlength: 3, "aria-label": "Mensagens por pessoa a cada 10 segundos" });
    sends.value = String(settings.sendsPerTenSeconds);
    return [
      { key: "motd", label: "Mensagem do dia", help: "Aviso mostrado a todos. Deixe em branco para não mostrar nenhum.", input: motd,
        control: E("div", {}, motd, counter), dirty: () => motd.value !== (settings.motd || ""), read: () => ({ value: motd.value.trim() }) },
      { key: "spaceCreation", label: "Quem pode criar servidores", help: "", input: creation, control: creation,
        dirty: () => creation.value !== settings.spaceCreation, read: () => ({ value: creation.value }) },
      sizeField({ key: "maxUploadBytes", label: "Tamanho máximo de cada anexo", help: "Até 25 MB.", units: ["MB"], min: MIB / 10, max: 25 * MIB }, settings.maxUploadBytes),
      sizeField({ key: "attachmentLimitBytes", label: "Espaço para anexos", help: "Pelo menos 100 MB. Ao passar do limite, os anexos mais antigos são apagados.",
        units: ["MB", "GB"], min: 100 * MIB, max: TIB }, settings.attachmentLimitBytes),
      sizeField({ key: "mediaLimitBytes", label: "Espaço para fotos e GIFs", help: "Pelo menos 50 MB. Cheio, o servidor recusa imagens novas.",
        units: ["MB", "GB"], min: 50 * MIB, max: TIB }, settings.mediaLimitBytes),
      { key: "sendsPerTenSeconds", label: "Mensagens por pessoa a cada 10 segundos", help: "De 1 a 60.", input: sends, control: sends,
        dirty: () => sends.value.trim() !== String(settings.sendsPerTenSeconds),
        read: () => {
          const text = sends.value.trim();
          return /^\d+$/.test(text) && Number(text) >= 1 && Number(text) <= 60 ? { value: Number(text) } : { error: "Digite um número de 1 a 60." };
        } },
    ];
  }

  function settingsSection(ctx) {
    const holder = E("div");
    let fields = [];
    let used = null;
    let shown = null;
    const dirty = () => fields.some((f) => f.dirty());

    function draw(settings) {
      shown = settings;
      fields = settingsFields(settings);
      const save = E("button", { class: "btn btn-primary", type: "submit", disabled: true }, "Salvar alterações");
      const discard = E("button", { class: "btn", type: "button", disabled: true, onclick: () => draw(settings) }, "Descartar");
      const check = (f) => {
        const problem = f.dirty() ? f.read().error || "" : "";
        f.problem.textContent = problem;
        f.problem.hidden = !problem;
        if (problem) f.input.setAttribute("aria-invalid", "true"); else f.input.removeAttribute("aria-invalid");
        return !problem;
      };
      const form = E("form", { novalidate: true }, E("div", { class: "card px-4" }, fields.map((f) => {
        const id = "admin-setting-" + f.key;
        f.problem = E("small", { class: "block text-danger", id, role: "alert", hidden: true });
        f.input.setAttribute("aria-describedby", id);
        return E("div", { class: "flex flex-col gap-1.5 border-b border-line py-3 last:border-b-0" },
          E("div", { class: "font-semibold" }, f.label), f.help && E("small", { class: "text-muted" }, f.help), f.control, f.problem);
      })),
      // Stuck to the very bottom of the screen, over the padding the content keeps around itself.
      E("div", { class: "sticky -bottom-6 mt-3 flex flex-wrap justify-end gap-2 border-t border-line bg-bg0 pb-[calc(env(safe-area-inset-bottom)+0.75rem)] pt-3 md:-bottom-8 md:pb-3" }, discard, save));
      const update = (e) => {
        const field = e && fields.find((f) => f.control.contains(e.target));
        if (field) check(field);
        save.disabled = discard.disabled = !dirty();
      };
      form.addEventListener("input", update);
      form.addEventListener("change", update);
      form.addEventListener("submit", async (e) => {
        e.preventDefault();
        const wrong = fields.filter((f) => !check(f));
        if (wrong.length) { wrong[0].input.focus(); return; }
        const changed = Object.fromEntries(fields.filter((f) => f.dirty()).map((f) => [f.key, f.read().value]));
        if (!Object.keys(changed).length) return;
        // Less room than what is already taken: the server deletes the oldest attachments at once.
        const limit = changed.attachmentLimitBytes;
        if (limit !== undefined && limit < settings.attachmentLimitBytes && (used === null || limit < used)
            && !(await AV.confirm("Reduzir o espaço para anexos?", (used === null ? "Se os anexos ocuparem mais que " + size(limit) + ", os mais antigos são apagados agora."
              : "Os anexos ocupam " + size(used) + ". Os mais antigos serão apagados agora até caber em " + size(limit) + ".") + " Não dá para desfazer.", "Reduzir e apagar", true))) return;
        save.disabled = true;
        try {
          const answer = await net("admin.settings.set", changed);
          AV.toast("Configurações salvas.", "ok");
          if (ctx.alive()) draw(answer.settings);
        } catch (error) {
          save.disabled = false;
          AV.fail(error);
        }
      });
      AV.fill(holder, form);
    }

    const read = () => load(ctx, holder, async () => {
      const [answer, overview] = await Promise.all([net("admin.settings.get"),
        net("admin.overview").catch((e) => { console.warn("storage figures unavailable", e); return null; })]);
      used = overview ? overview.attachmentBytes : null;
      return answer.settings;
    }, draw);
    // Someone else changed them: shown at once, unless that would throw away what is being typed here.
    const unwatch = AV.on("server.settings", (changed) => {
      if (shown && !dirty() && Object.entries(changed).some(([key, value]) => shown[key] !== value)) read();
    });
    ctx.root.append(heading("Configurações do servidor"), holder);
    read();
    return { dirty, dispose: unwatch };
  }

  async function load(ctx, holder, ask, draw) {
    AV.fill(holder, loading());
    try {
      const data = await ask();
      if (ctx.alive()) draw(data);
    } catch (e) {
      if (ctx.alive()) AV.fill(holder, failure(e, () => load(ctx, holder, ask, draw)));
    }
  }

  /* ---- bans ---- */

  function bansSection(ctx) {
    let all = null;
    const total = E("p", { class: "mb-3 text-sm text-muted", hidden: true });
    const bans = paged(ctx, {
      ask: async (from) => {
        if (!all) {
          const answer = await AV.api("POST", "/api/admin/bans", {});
          all = answer.bans || [];
          // Names are a courtesy: without them the identifiers still say who is who.
          await learnNames(all.flatMap((b) => [b.id, b.by])).catch((e) => console.warn("names unavailable", e));
          total.hidden = all.length < BANS_LISTED;
          total.textContent = "Mostrando os " + BANS_LISTED + " banimentos mais recentes.";
        }
        const end = from + BAN_ROWS;
        return { items: all.slice(from, end), next: end < all.length ? end : 0 };
      },
      key: (b) => b.id,
      sign: (b) => JSON.stringify(b) + personName(b.id, b.name) + personName(b.by),
      label: "Pessoas banidas",
      more: "Mostrar mais",
      offset: true,
      empty: () => "Ninguém está banido.",
      row: (b) => {
        const name = personName(b.id, b.name);
        return E("div", { class: "flex flex-wrap items-center gap-3" },
          E("div", { class: "min-w-0 flex-1 basis-52" },
            E("div", { class: "flex flex-wrap items-center gap-2" }, E("span", { class: "font-semibold" }, name), b.address && chip("Endereço bloqueado")),
            E("small", { class: "block text-muted" }, (b.reason ? b.reason + " · " : "Sem motivo registrado · ") + "por " + (b.by === myId() ? "você" : personName(b.by)) + " em " + when(b.at)),
            E("small", { class: "mono selectable block text-faint" }, b.id)),
          E("button", { class: "btn ml-auto", "aria-label": "Remover o banimento de " + name,
            onclick: () => unban({ id: b.id, name }, () => { all.splice(all.findIndex((other) => other.id === b.id), 1); bans.drop(b.id); }) }, "Remover banimento"));
      },
    });
    const reload = E("button", { class: "btn", onclick: () => { all = null; bans.reset(); } }, AV.icon("refresh", "ic-sm"), "Atualizar");
    ctx.root.append(heading("Banidos", reload), total, bans.node);
    bans.reset();
    return {};
  }

  /* ---- audit log ---- */

  function auditDetails(entry) {
    const parts = ["por " + (entry.by === myId() ? "você" : entry.byName || personName(entry.by))];
    if (PERSON.test(entry.target || "")) parts.push("sobre " + (entry.targetName || personName(entry.target)));
    if (entry.action === "admin.clear") parts.push(chatLabel(entry.target || ""));
    const space = entry.space && AV.spaces.get(entry.space);
    if (space) parts.push("no servidor " + space.name);
    // The detail of a moderated message is only its internal identifier.
    if (entry.detail && !entry.action.startsWith("chat.")) {
      parts.push(entry.action === "admin.settings.set"
        ? entry.detail.split(", ").map((key) => SETTING_NAMES[key] || key).join(", ")
        : entry.detail);
    }
    return parts.join(" · ");
  }

  function auditSection(ctx) {
    const entries = paged(ctx, {
      ask: async (before) => {
        const answer = await net("admin.audit", before ? { before } : {});
        const list = answer.entries || [];
        return { items: list, next: list.length === AUDIT_PAGE ? list[list.length - 1].at : 0 };
      },
      // The server keeps these times strictly rising, so each names one entry.
      key: (e) => e.at,
      label: "Registro de auditoria",
      more: "Carregar mais antigos",
      empty: () => "Nenhuma ação de moderação registrada ainda.",
      row: (e) => E("div", {}, E("div", { class: "flex flex-wrap items-baseline justify-between gap-x-3" },
        E("span", { class: "font-semibold" }, ACTIONS[e.action] || e.action), E("small", { class: "text-faint" }, when(e.at))),
      E("small", { class: "block text-muted" }, auditDetails(e))),
    });
    ctx.root.append(heading("Auditoria", E("button", { class: "btn", onclick: () => entries.reset() }, AV.icon("refresh", "ic-sm"), "Atualizar")), entries.node);
    entries.reset();
    return {};
  }

  /* ---- the panel ---- */

  const SECTIONS = [
    { id: "overview", label: "Visão geral", icon: "grid", build: overviewSection },
    { id: "people", label: "Pessoas", icon: "users", build: peopleSection, modern: true },
    { id: "spaces", label: "Servidores", icon: "network", build: spacesSection, modern: true },
    { id: "reports", label: "Denúncias", icon: "alert", build: reportsSection, modern: true },
    { id: "settings", label: "Configurações", icon: "settings", build: settingsSection, modern: true },
    { id: "bans", label: "Banidos", icon: "ban", build: bansSection },
    { id: "audit", label: "Auditoria", icon: "clock", build: auditSection, modern: true },
  ];
  const available = () => SECTIONS.filter((s) => !s.modern || modern());

  /* How many reports wait, wherever that is shown. */
  function paintCount(node) {
    node.textContent = openReports > 99 ? "99+" : String(openReports);
    node.hidden = !openReports;
    node.setAttribute("aria-label", AV.plural(openReports, "denúncia aberta", "denúncias abertas"));
  }

  function countBadge() {
    const node = E("span", { class: "badge badge-mention ml-2", role: "img", "data-admin-count": true });
    paintCount(node);
    return node;
  }

  function setCount(next) {
    openReports = Number(next) || 0;
    document.querySelectorAll("[data-admin-count]").forEach(paintCount);
  }

  /* Unsaved settings are only thrown away when the person says so. */
  const mayLeave = async () => !(view && view.dirty && view.dirty())
    || AV.confirm("Descartar as alterações?", "As configurações do servidor que você mudou ainda não foram salvas.", "Descartar", true);

  async function show(id) {
    // Choosing the section already shown keeps it as it is, typed text included.
    if (!panel || (view && id === section) || !(await mayLeave()) || !panel) return;
    const list = available();
    const next = list.find((s) => s.id === id) || list[0];
    if (view && view.dispose) view.dispose();
    section = next.id;
    panel.querySelectorAll("[role=tab]").forEach((tab) => {
      const on = tab.dataset.tab === section;
      tab.setAttribute("aria-selected", String(on));
      tab.tabIndex = on ? 0 : -1;
      if (on) tab.scrollIntoView({ block: "nearest", inline: "nearest" });
    });
    const root = E("div", { class: "mx-auto w-full max-w-4xl" });
    const content = panel.querySelector("[data-content]");
    content.setAttribute("aria-label", next.label);
    content.replaceChildren(root);
    content.scrollTop = 0;
    const ctx = { root, alive: () => root.isConnected };
    view = next.build(ctx);
  }

  async function close(force) {
    if (!panel || (force !== true && !(await mayLeave())) || !panel) return;
    if (view && view.dispose) view.dispose();
    view = null;
    panel.remove();
    panel = null;
    release();
  }

  function open(id) {
    const admin = AV.state && AV.state.me.admin;
    if (!admin || !admin.active) { AV.toast("Ligue o modo administrador para abrir o painel.", "error"); return; }
    if (panel) { show(id || section); return; }
    const closeButton = (extra) => E("button", { class: "btn btn-ghost btn-icon " + extra, title: "Fechar (Esc)", "aria-label": "Fechar o painel de administração", onclick: () => close() }, AV.icon("x"));
    const tabs = available();
    const focusTab = () => { if (panel && AV.topLayer() === panel) panel.querySelector('[role="tab"][aria-selected="true"]').focus(); };
    const keys = (e) => AV.tabKeys(e, tabs.map((s) => s.id), section, (next) => show(next).then(focusTab));
    panel = E("div", { class: "fixed inset-0 z-40 flex flex-col bg-bg0 pt-[env(safe-area-inset-top)] md:flex-row", role: "dialog", "aria-modal": "true", "aria-label": "Painel de administração" },
      E("div", { class: "flex flex-none items-center justify-between border-b border-line bg-bg1 py-1 pl-4 pr-2 md:hidden" },
        E("div", { class: "text-base font-bold" }, "Administração"), closeButton("")),
      E("nav", { class: "flex flex-none gap-1 overflow-x-auto border-b border-line bg-bg1 p-2 md:w-56 md:flex-col md:overflow-y-auto md:border-b-0 md:border-r md:p-3 lg:w-64", role: "tablist", "aria-label": "Seções da administração", onkeydown: keys },
        E("div", { class: "hidden px-3 pb-2 pt-3 text-xs font-bold uppercase tracking-wider text-faint md:block", "aria-hidden": "true" }, "Administração"),
        tabs.map((s) => E("button", { class: "tab flex flex-none items-center gap-2.5 whitespace-nowrap", role: "tab", dataset: { tab: s.id }, onclick: () => show(s.id) },
          AV.icon(s.icon, "ic-sm"), E("span", { class: "md:flex-1" }, s.label), s.id === "reports" && countBadge()))),
      E("div", { class: "relative min-h-0 flex-1 overflow-y-auto overscroll-contain px-4 pb-[calc(env(safe-area-inset-bottom)+1.5rem)] pt-4 md:p-8", role: "tabpanel", "data-content": "" }),
      closeButton("absolute right-4 top-6 max-md:hidden"));
    document.getElementById("overlay-root").append(panel);
    release = AV.layer(panel, () => close());
    show(id || "overview").then(focusTab);
  }

  /* ---- what arrives on its own ---- */

  function announce(report) {
    const node = E("div", { class: "toast", role: "status" });
    const leave = () => node.remove();
    node.append(E("div", { class: "mb-2" }, "Nova denúncia contra " + report.personName + "."),
      E("button", { class: "btn btn-sm", onclick: () => { leave(); open("reports"); } }, "Ver denúncia"));
    document.getElementById("toasts").append(node);
    setTimeout(leave, REPORT_TOAST_MS);
  }

  function refreshCount() {
    if (modern()) net("admin.overview").then((data) => setCount(data.openReports)).catch((e) => console.warn("report count unavailable", e));
  }

  // The other scripts are all loaded by now, whatever the order of their tags.
  document.addEventListener("DOMContentLoaded", () => {
    // Once per connection of the page: how many reports were already waiting.
    AV.on("link", (up) => { if (up && AV.state.me.admin && AV.state.me.admin.active) refreshCount(); });
    AV.on("admin", (admin) => {
      if (admin.active) { refreshCount(); return; }
      setCount(0);
      if (panel) {
        close(true);
        AV.toast("O modo administrador foi desligado.");
      }
    });
    AV.on("admin.report", ({ report, openReports: waiting }) => {
      setCount(waiting);
      if (view && view.report) view.report(report, waiting);
      if (report.status === "open" && !(panel && section === "reports")) announce(report);
    });
  });

  AV.adminPanel = { open, badge: countBadge };
})();
