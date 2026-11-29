"use strict";
/* The settings of one server: overview, channels, roles, members, bans, invite, audit log and leaving it. Each tab
   shows only to whoever may use it, and the server checks every request again. */
(function () {
  const E = AV.el;
  const MEMBERS_PAGE = 100;
  const AUDIT_PAGE = 100;
  const ROLE_COLORS = ["#e5645a", "#f2a33a", "#e3c77d", "#8ccc6e", "#52cbbd", "#73b2f7", "#b7a4f7", "#ef8fb8", "#9aa4b2"];
  const ACTIONS = {
    "space.update": "editou o servidor", "space.media": "trocou uma imagem do servidor", "space.invite.reset": "gerou um convite novo",
    "space.delete": "apagou o servidor", "space.transfer": "transferiu o servidor para", "space.kick": "expulsou", "space.ban": "baniu",
    "space.unban": "desfez o banimento de", "space.mute": "silenciou", "member.nick": "mudou o apelido de", "member.roles": "mudou os cargos de",
    "channel.create": "criou o canal", "channel.update": "editou o canal", "channel.delete": "apagou o canal", "channel.reorder": "reordenou os canais",
    "role.create": "criou o cargo", "role.update": "editou o cargo", "role.delete": "apagou o cargo", "role.reorder": "reordenou os cargos",
    "chat.delete": "apagou uma mensagem de", "chat.pin": "fixou uma mensagem de", "chat.unpin": "desafixou uma mensagem de",
  };

  let panel = null;

  const me = () => AV.state.me;
  const current = () => panel && AV.spaces.get(panel.id);
  const P = () => AV.spaces.P;
  const owner = (space) => space.owner === me().id;
  const adminOn = () => !!(me().admin && me().admin.active);
  const channelIn = (space) => ((space.channels || [])[0] || {}).id || "publico";
  const nameIn = (space, id, fallback) => AV.people.name(id, channelIn(space), fallback);

  const TABS = [
    ["overview", "Visão geral", (s) => AV.spaces.has(s, P().space)],
    ["channels", "Canais", (s) => AV.spaces.has(s, P().channels)],
    ["roles", "Cargos", (s) => AV.spaces.has(s, P().roles) || AV.spaces.has(s, P().space)],
    ["members", "Membros", () => true],
    ["bans", "Banidos", (s) => AV.spaces.has(s, P().ban)],
    ["invite", "Convite", (s) => AV.spaces.has(s, P().invite) || AV.spaces.has(s, P().space)],
    ["audit", "Registro", (s) => AV.spaces.has(s, P().space)],
    ["leave", "Sair ou apagar", () => true],
  ];

  const title = (text, hint) => E("div", { class: "mb-4" }, E("h2", { class: "text-lg font-bold" }, text), hint && E("p", { class: "mt-1 text-sm text-muted" }, hint));
  const loading = () => E("div", { class: "chat-more", role: "status" }, E("div", { class: "spinner", "aria-hidden": "true" }), "Carregando…");
  const failed = (message, retry) => E("div", { class: "empty" }, AV.icon("alert"), E("div", {}, message), E("button", { class: "btn", onclick: retry }, "Tentar de novo"));
  const small = (icon, label, run, disabled, cls) => E("button", { class: "btn btn-ghost btn-icon flex-none " + (cls || ""), title: label, "aria-label": label, disabled: !!disabled, onclick: run }, AV.icon(icon, "ic-sm"));

  /* One request at a time per button: a double click never repeats it. */
  const once = (run) => async (e) => {
    const button = e.currentTarget;
    if (button.disabled) return;
    button.disabled = true;
    try { await run(e); } finally { button.disabled = false; }
  };

  /* ---- overview ---- */

  function pictureRow(space, kind) {
    const icon = kind === "icon";
    const file = E("input", { type: "file", accept: "image/png,image/jpeg,image/webp,image/gif", hidden: true, "aria-label": icon ? "Escolher ícone" : "Escolher banner" });
    const send = once(async () => file.click());
    file.addEventListener("change", async () => {
      const chosen = file.files[0];
      file.value = "";
      if (!chosen) return;
      try {
        const ready = await AV.media.prepare(chosen, kind);
        ready.still.close();
        AV.toast("Enviando imagem…");
        const id = await AV.media.upload(ready.blob, kind);
        await AV.spaces.request("space.media", { space: space.id, kind, media: id });
        AV.toast(icon ? "Ícone atualizado." : "Banner atualizado.", "ok");
      } catch (e) { AV.fail(e); }
    });
    const preview = icon ? AV.spaces.icon(space, 80) : AV.media.banner(space.banner, "", 480, 150, "profile-banner settings-banner");
    return E("div", { class: "mt-5" }, E("div", { class: "label" }, icon ? "Ícone" : "Banner"),
      E("div", { class: "flex flex-wrap items-center gap-3" }, preview,
        E("div", { class: "flex flex-wrap gap-2" },
          E("button", { class: "btn", onclick: send }, AV.icon("image", "ic-sm"), "Enviar imagem ou GIF"),
          space[kind] && E("button", { class: "btn btn-ghost", onclick: once(() => AV.spaces.attempt("space.media", { space: space.id, kind, media: "" }, icon ? "Ícone removido." : "Banner removido.")) }, AV.icon("trash", "ic-sm"), "Remover"))), file,
      E("small", { class: "mt-1 block text-faint" }, icon ? "Quadrado. GIF e WebP animados de até 1 MB e 512 × 512." : "Imagem larga. GIF e WebP animados de até 3 MB e 1920 × 1080."));
  }

  function overview(space) {
    const draft = panel.draft || (panel.draft = { name: space.name, description: space.description || "" });
    const name = E("input", { class: "input", maxlength: 40, value: draft.name, id: "space-settings-name", oninput: (e) => { draft.name = e.target.value; panel.dirty = true; } });
    const description = E("textarea", { class: "input", rows: 3, maxlength: 300, id: "space-settings-description", oninput: (e) => { draft.description = e.target.value; panel.dirty = true; } });
    description.value = draft.description;
    return [title("Visão geral"),
      E("label", { class: "label", for: name.id }, "Nome"), name,
      E("label", { class: "label mt-4", for: description.id }, "Descrição"), description,
      E("button", { class: "btn btn-primary mt-3", onclick: once(async () => {
        if (!draft.name.trim()) { AV.toast("Dê um nome ao servidor.", "error"); return; }
        if (await AV.spaces.attempt("space.update", { space: space.id, name: draft.name.trim(), description: draft.description.trim() }, "Servidor salvo.")) { panel.draft = null; panel.dirty = false; draw(); }
      }) }, "Salvar alterações"),
      pictureRow(space, "icon"),
      pictureRow(space, "banner")];
  }

  /* ---- channels ---- */

  function channels(space) {
    const all = space.channels || [];
    const texts = all.filter((c) => c.type === "text").length;
    const move = (channel, step) => once(async () => {
      const group = all.filter((c) => (c.category || "") === (channel.category || ""));
      const other = group[group.indexOf(channel) + step];
      if (!other) return;
      const ids = all.map((c) => c.id);
      const a = ids.indexOf(channel.id);
      const b = ids.indexOf(other.id);
      [ids[a], ids[b]] = [ids[b], ids[a]];
      await AV.spaces.attempt("channel.reorder", { space: space.id, channels: ids });
    });
    const groups = [...new Set(all.map((c) => c.category || ""))].sort((a, b) => Number(a !== "") - Number(b !== ""));
    return [title("Canais", "A ordem vale para todos. Setas movem o canal dentro da categoria."),
      E("button", { class: "btn btn-primary mb-3", onclick: () => AV.spaces.channelDialog(space.id, null) }, AV.icon("plus", "ic-sm"), "Criar canal"),
      ...groups.flatMap((category) => {
        const inside = all.filter((c) => (c.category || "") === category);
        return [category && E("div", { class: "nav-title !px-0" }, category), ...inside.map((channel, i) => E("div", { class: "list-row" },
          AV.icon(channel.type === "voice" ? "volume" : "hash", "ic-sm text-muted"),
          E("div", { class: "min-w-0 flex-1 basis-32" }, E("div", { class: "truncate font-semibold" }, channel.name),
            (channel.topic || channel.readOnly) && E("div", { class: "truncate text-xs text-faint" }, [channel.readOnly && "Só leitura", channel.topic].filter(Boolean).join(" · "))),
          E("div", { class: "flex flex-none gap-1" },
            small("arrow-up", "Subir " + channel.name, move(channel, -1), i === 0),
            small("arrow-down", "Descer " + channel.name, move(channel, 1), i === inside.length - 1),
            small("edit", "Editar " + channel.name, () => AV.spaces.channelDialog(space.id, channel)),
            small("trash", channel.type === "text" && texts === 1 ? "O último canal de texto não pode ser apagado" : "Apagar " + channel.name,
              () => AV.spaces.deleteChannel(space.id, channel), channel.type === "text" && texts === 1, "text-danger"))))];
      })];
  }

  /* ---- roles ---- */

  function permissionBoxes(space, value) {
    const mine = (space.me && space.me.permissions) || 0;
    return AV.spaces.PERMISSIONS.map(([bit, label, hint]) => {
      const may = owner(space) || (mine & bit) !== 0;
      const input = E("input", { type: "checkbox", value: bit, disabled: !may });
      input.checked = (value & bit) !== 0;
      return E("label", { class: "check-row" + (may ? "" : " disabled"), title: may ? "" : "Você não tem esta permissão." }, input,
        E("span", { class: "min-w-0 flex-1" }, label, hint && E("small", { class: "block text-faint" }, hint)));
    });
  }

  // Bits you cannot change keep the value they had.
  const permissionsOf = (body) => [...body.querySelectorAll('input[type="checkbox"]')].reduce((sum, box) => (box.checked ? sum | Number(box.value) : sum), 0);

  function roleDialog(space, role) {
    const name = E("input", { class: "input", maxlength: 32, value: role ? role.name : "", placeholder: "Nome do cargo", id: "role-name" });
    const picker = E("input", { type: "color", class: "profile-color", value: role ? role.color : ROLE_COLORS[0], "aria-label": "Outra cor", id: "role-color" });
    const swatches = E("div", { class: "flex flex-wrap items-center gap-2" }, ROLE_COLORS.map((value) => {
      const swatch = E("button", { class: "profile-swatch", type: "button", "aria-label": "Cor " + value, title: value, onclick: () => { picker.value = value; } });
      swatch.style.background = value;
      return swatch;
    }), picker);
    let busy = false;
    AV.modal(role ? "Editar cargo" : "Criar cargo", (body) => body.append(
      E("label", { class: "label", for: name.id }, "Nome"), name,
      E("div", { class: "label mt-4" }, "Cor"), swatches,
      E("div", { class: "label mt-4" }, "Permissões"), ...permissionBoxes(space, role ? role.permissions : 0)), [
      { label: "Cancelar", run: (close) => close() },
      { label: role ? "Salvar" : "Criar cargo", primary: true, run: async (close, body) => {
        if (busy) return;
        if (!name.value.trim()) { AV.toast("Dê um nome ao cargo.", "error"); name.focus(); return; }
        busy = true;
        const fields = { space: space.id, name: name.value.trim(), color: picker.value, permissions: permissionsOf(body) };
        const answer = role ? await AV.spaces.attempt("role.update", { ...fields, role: role.id }, "Cargo salvo.") : await AV.spaces.attempt("role.create", fields, "Cargo criado.");
        busy = false;
        if (answer) close();
      } },
    ]);
  }

  function everyoneDialog(space) {
    AV.modal("Permissões de todos", (body) => body.append(E("p", { class: "mb-2 text-sm text-muted" }, "Valem para quem entra no servidor, com ou sem cargo."),
      ...permissionBoxes(space, space.defaultPermissions || 0)), [
      { label: "Cancelar", run: (close) => close() },
      { label: "Salvar", primary: true, run: async (close, body) => {
        if (await AV.spaces.attempt("space.update", { space: space.id, defaultPermissions: permissionsOf(body) }, "Permissões salvas.")) close();
      } },
    ]);
  }

  function roles(space) {
    const manage = AV.spaces.has(space, P().roles);
    const top = AV.spaces.myHeight(space);
    const all = space.roles || [];
    const members = AV.spaces.cachedMembers(space.id);
    const count = (id) => (members ? AV.plural(members.filter((m) => m.roles.includes(id)).length, "pessoa", "pessoas") : "");
    const move = (role, step) => once(async () => {
      const ids = all.map((r) => r.id);
      const at = ids.indexOf(role.id);
      if (!ids[at + step]) return;
      [ids[at], ids[at + step]] = [ids[at + step], ids[at]];
      await AV.spaces.attempt("role.reorder", { space: space.id, roles: ids });
    });
    const remove = async (role) => {
      if (!(await AV.confirm("Apagar o cargo " + role.name + "?", "Quem tem este cargo perde as permissões dele.", "Apagar cargo", true))) return;
      AV.spaces.attempt("role.delete", { space: space.id, role: role.id }, "Cargo apagado.");
    };
    return [title("Cargos", "Do mais alto ao mais baixo. Você só mexe nos cargos abaixo do seu."),
      manage && E("button", { class: "btn btn-primary mb-3", disabled: !owner(space) && top === 0, title: !owner(space) && top === 0 ? "Quem não tem cargo não cria cargos." : "", onclick: () => roleDialog(space, null) }, AV.icon("plus", "ic-sm"), "Criar cargo"),
      all.length === 0 && E("p", { class: "py-2 text-sm text-muted" }, "Nenhum cargo ainda."),
      ...all.map((role, i) => {
        const mine = manage && role.position < top;
        const below = all[i + 1];
        const above = all[i - 1];
        return E("div", { class: "list-row" }, AV.spaces.roleDot(role.color),
          E("div", { class: "min-w-0 flex-1 basis-32" }, AV.spaces.paint(E("div", { class: "truncate font-semibold" }, role.name), role.color),
            E("div", { class: "text-xs text-faint" }, count(role.id))),
          manage && E("div", { class: "flex flex-none gap-1" },
            small("arrow-up", "Subir " + role.name, move(role, -1), !mine || !above || above.position >= top),
            small("arrow-down", "Descer " + role.name, move(role, 1), !mine || !below),
            small("edit", "Editar " + role.name, () => roleDialog(space, role), !mine),
            small("trash", "Apagar " + role.name, () => remove(role), !mine, "text-danger")));
      }),
      E("div", { class: "list-row" }, AV.icon("users", "ic-sm text-muted"), E("div", { class: "min-w-0 flex-1 basis-32" }, E("div", { class: "font-semibold" }, "Todos"), E("div", { class: "text-xs text-faint" }, "Permissões de quem entra no servidor")),
        AV.spaces.has(space, P().space) && E("button", { class: "btn btn-sm", onclick: () => everyoneDialog(space) }, "Permissões"))];
  }

  /* ---- members ---- */

  function memberRow(space, member) {
    const name = nameIn(space, member.id, member.name);
    const found = AV.spaces.rolesOf(space, member.roles);
    const actions = (e) => {
      const r = e.currentTarget.getBoundingClientRect();
      AV.menu("Ações para " + name, [
        AV.menuItem("user", "Ver perfil", () => AV.openProfileCard(member.id, { space: space.id, chat: channelIn(space) })),
        ...AV.spaces.moderation(space.id, member.id).map((a) => AV.menuItem(a.icon, a.label, a.run, a.danger)),
      ], r.right, r.bottom + 4);
    };
    const account = member.name && member.name !== name ? member.name : member.id.slice(0, 8);
    return E("div", { class: "list-row member-line" },
      E("button", { class: "flex min-w-0 flex-1 basis-40 items-center gap-3 text-left pointer-coarse:min-h-11", title: "Ver perfil de " + name, onclick: () => AV.openProfileCard(member.id, { space: space.id, chat: channelIn(space) }) },
        AV.avatar(member.id, name, "avatar-sm", member.online),
        E("span", { class: "min-w-0 flex-1" }, AV.spaces.paint(E("span", { class: "block truncate font-semibold" }, name + (space.owner === member.id ? " · dono" : "")), found.length ? found[0].color : ""),
          E("span", { class: "block truncate text-xs text-faint" }, account))),
      found.slice(0, 2).map((r) => AV.spaces.roleChip(r)),
      found.length > 2 && E("span", { class: "chip" }, "+" + (found.length - 2)),
      member.mutedUntil > Date.now() && E("span", { class: "chip text-warn", title: "Silenciado até " + AV.moment(member.mutedUntil) }, AV.icon("clock", "ic-sm"), "Silenciado"),
      small("more", "Ações para " + name, actions));
  }

  function members(space) {
    const list = AV.spaces.cachedMembers(space.id);
    const search = E("input", { class: "input", type: "search", placeholder: "Buscar por nome ou código", "aria-label": "Buscar membro", value: panel.query || "" });
    const host = E("div", { class: "mt-3" });
    const draw = () => {
      if (!list) { AV.fill(host, loading()); return; }
      const query = AV.emoji.fold((panel.query || "").trim());
      const found = list.filter((m) => !query || AV.emoji.fold(nameIn(space, m.id, m.name) + " " + m.name + " " + m.id).includes(query));
      found.sort((a, b) => Number(b.online) - Number(a.online) || nameIn(space, a.id, a.name).localeCompare(nameIn(space, b.id, b.name), "pt-BR"));
      const shown = found.slice(0, panel.shown || MEMBERS_PAGE);
      AV.fill(host, ...shown.map((m) => memberRow(space, m)),
        !found.length && E("p", { class: "py-3 text-sm text-muted" }, "Ninguém com esse nome."),
        found.length > shown.length && E("button", { class: "btn mt-3", onclick: () => { panel.shown = shown.length + MEMBERS_PAGE; draw(); } }, "Mostrar mais " + Math.min(MEMBERS_PAGE, found.length - shown.length)));
    };
    search.addEventListener("input", AV.debounce(() => { if (panel) { panel.query = search.value; panel.shown = 0; draw(); } }, 120));
    draw();
    AV.spaces.members(space.id).catch((e) => { if (panel && panel.tab === "members" && !AV.spaces.cachedMembers(space.id)) AV.fill(host, failed(e.message, drawTab)); });
    return [title("Membros", AV.plural(list ? list.length : space.memberCount || 0, "pessoa", "pessoas") + " no servidor."), search, host];
  }

  /* ---- tabs that ask the server when they open ---- */

  /* The answer fills `host` only while the same tab is still the one shown. */
  function ask(host, type, body, build) {
    const shown = panel;
    const tab = panel.tab;
    const run = () => {
      AV.fill(host, loading());
      AV.api("POST", "/api/net/" + type, body).then((answer) => {
        if (panel === shown && panel.tab === tab) AV.fill(host, build(answer).filter(Boolean));
      }, (e) => { if (panel === shown && panel.tab === tab) AV.fill(host, failed(e.message, run)); });
    };
    run();
    return host;
  }

  function bans(space) {
    return [title("Banidos", "Quem está aqui não consegue voltar, nem com um convite."), ask(E("div", {}), "space.bans", { space: space.id }, (answer) => {
      const list = answer.bans || [];
      if (!list.length) return [E("p", { class: "text-sm text-muted" }, "Ninguém banido.")];
      return list.map((ban) => E("div", { class: "list-row" },
        AV.avatar(ban.id, ban.name, "avatar-sm"),
        E("div", { class: "min-w-0 flex-1 basis-40" }, E("div", { class: "truncate font-semibold" }, ban.name || ban.id.slice(0, 8)),
          E("div", { class: "break-words text-xs text-faint" }, [ban.reason || "Sem motivo", "por " + (ban.byName || String(ban.by || "").slice(0, 8)), AV.moment(ban.at)].join(" · "))),
        E("button", { class: "btn btn-sm flex-none", onclick: once(async () => {
          if (await AV.spaces.attempt("space.unban", { space: space.id, person: ban.id }, "Banimento desfeito.")) drawTab();
        }) }, "Desfazer banimento")));
    })];
  }

  function invite(space) {
    return [title("Convite", "Quem tiver este código entra no servidor. Envie só para quem deve participar."), ask(E("div", {}), "space.invite", { space: space.id }, (answer) => {
      const code = E("textarea", { class: "input mono selectable", rows: 2, readonly: true, "aria-label": "Código do convite" });
      code.value = answer.invite || "";
      return [code, E("div", { class: "mt-3 flex flex-wrap gap-2" },
        E("button", { class: "btn btn-primary", onclick: () => navigator.clipboard.writeText(code.value).then(() => AV.toast("Código copiado.", "ok")) }, AV.icon("copy", "ic-sm"), "Copiar código"),
        AV.spaces.has(space, P().space) && E("button", { class: "btn", onclick: once(async () => {
          if (!(await AV.confirm("Gerar um convite novo?", "O código atual deixa de funcionar na hora.", "Gerar novo", false))) return;
          if (await AV.spaces.attempt("space.invite.reset", { space: space.id }, "Convite novo gerado.")) drawTab();
        }) }, AV.icon("refresh", "ic-sm"), "Gerar convite novo"))];
    })];
  }

  function auditLine(space, entry) {
    const verb = ACTIONS[entry.action] || entry.action;
    const aboutPerson = /^(space\.(kick|ban|unban|mute|transfer)|member\.|chat\.)/.test(entry.action);
    const target = aboutPerson ? entry.targetName || String(entry.target || "").slice(0, 8) : "";
    const detail = aboutPerson && entry.action.startsWith("chat.") ? "" : entry.detail || "";
    return E("div", { class: "audit-line" },
      E("div", { class: "min-w-0 flex-1 break-words" }, E("b", {}, entry.byName || String(entry.by || "").slice(0, 8)), " " + verb, target && [" ", E("b", {}, target)], detail && E("span", { class: "text-muted" }, " · " + detail)),
      E("time", { class: "flex-none text-xs text-faint" }, AV.moment(entry.at)));
  }

  function audit(space) {
    const host = E("div", {});
    const page = (answer) => {
      const list = answer.entries || [];
      const more = list.length >= AUDIT_PAGE && E("button", { class: "btn mt-3", onclick: once(async (e) => {
        const button = e.currentTarget;
        try {
          const next = await AV.api("POST", "/api/net/space.audit", { space: space.id, before: list[list.length - 1].at });
          button.replaceWith(...page(next));
        } catch (error) { AV.fail(error); }
      }) }, "Carregar mais");
      return [...list.map((entry) => auditLine(space, entry)), more].filter(Boolean);
    };
    return [title("Registro", "Ações de moderação e mudanças no servidor, da mais nova para a mais antiga."),
      ask(host, "space.audit", { space: space.id }, (answer) => ((answer.entries || []).length ? page(answer) : [E("p", { class: "text-sm text-muted" }, "Nada registrado ainda.")]))];
  }

  /* ---- leaving, handing over and deleting ---- */

  function deleteDialog(space) {
    const input = E("input", { class: "input", "aria-label": "Nome do servidor", placeholder: space.name, autocomplete: "off" });
    let busy = false;
    let button = null;
    input.addEventListener("input", () => { button.disabled = input.value !== space.name; });
    AV.modal("Apagar " + space.name + "?", (body) => body.append(
      E("p", { class: "mb-3 text-sm text-muted" }, "O servidor, os canais, as mensagens e os anexos somem para todos e não podem ser recuperados. Para confirmar, digite o nome: ", E("b", { class: "selectable break-words text-ink" }, space.name)), input), [
      { label: "Cancelar", run: (close) => close() },
      { label: "Apagar servidor", danger: true, ref: (b) => { button = b; b.disabled = true; }, run: async (close) => {
        if (busy || input.value !== space.name) return;
        busy = true;
        // The notice that it is gone comes with the removal itself.
        const done = await AV.spaces.attempt("space.delete", { space: space.id, confirm: input.value });
        busy = false;
        if (done) { close(); closePanel(); AV.refresh().catch(AV.fail); }
      } },
    ]);
  }

  function leave(space) {
    const mine = owner(space);
    const others = () => (AV.spaces.cachedMembers(space.id) || []).filter((m) => m.id !== me().id);
    if (mine) AV.spaces.members(space.id).catch(() => {});
    const select = E("select", { class: "input", "aria-label": "Quem vai ser o dono" },
      others().map((m) => E("option", { value: m.id }, nameIn(space, m.id, m.name) + " (" + m.id.slice(0, 8) + ")")));
    const block = (heading, text, ...controls) => E("section", { class: "danger-block" }, E("h3", { class: "font-bold" }, heading), E("p", { class: "mt-1 text-sm text-muted" }, text), E("div", { class: "mt-3 flex flex-wrap items-center gap-2" }, controls));
    return [title("Sair ou apagar"),
      !mine && block("Sair do servidor", "Você deixa de ver os canais. Para voltar, use um convite.",
        E("button", { class: "btn btn-danger", onclick: () => AV.spaces.leave(space.id) }, AV.icon("logout", "ic-sm"), "Sair do servidor")),
      mine && block("Transferir o servidor", others().length ? "Quem receber vira o dono, e você perde os poderes de dono. O dono não sai sem transferir ou apagar o servidor."
        : "Ainda não há outra pessoa no servidor para receber. Convide alguém primeiro.",
        others().length > 0 && [E("div", { class: "min-w-0 flex-1 basis-48" }, select),
          E("button", { class: "btn", onclick: () => AV.spaces.transfer(space.id, select.value) }, AV.icon("crown", "ic-sm"), "Transferir")]),
      (mine || adminOn()) && block("Apagar o servidor", "Apaga tudo o que está nele, para todos.",
        E("button", { class: "btn btn-danger", onclick: () => deleteDialog(space) }, AV.icon("trash", "ic-sm"), "Apagar o servidor"))];
  }

  /* ---- the panel ---- */

  const CONTENT = { overview, channels, roles, members, bans, invite, audit, leave };

  function drawTab() {
    if (!panel) return;
    const space = current();
    if (!space) return;
    const content = panel.node.querySelector("[data-content]");
    const scroll = content.scrollTop;
    AV.fill(content, E("div", { class: "mx-auto w-full max-w-2xl" }, CONTENT[panel.tab](space).filter(Boolean)));
    content.scrollTop = scroll;
  }

  function draw() {
    if (!panel) return;
    const space = current();
    if (!space) { closePanel(); return; }
    const visible = TABS.filter(([, , may]) => may(space));
    if (!visible.some(([id]) => id === panel.tab)) panel.tab = visible[0][0];
    const nav = panel.node.querySelector('[role="tablist"]');
    const focused = nav.contains(document.activeElement);
    AV.fill(nav, E("div", { class: "hidden truncate px-3 pb-2 pt-3 text-xs font-bold uppercase tracking-wider text-faint md:block", "aria-hidden": "true" }, space.name),
      visible.map(([id, label]) => E("button", { class: "tab flex-none whitespace-nowrap", role: "tab", "aria-selected": String(id === panel.tab), tabindex: id === panel.tab ? 0 : -1,
        dataset: { tab: id }, onclick: () => open(id) }, label)));
    panel.node.querySelector("[data-title]").textContent = space.name;
    panel.node.setAttribute("aria-label", "Configurações de " + space.name);
    if (focused) nav.querySelector('[data-tab="' + panel.tab + '"]').focus();
    drawTab();
  }

  function open(id) {
    if (panel.tab === id) return;
    panel.tab = id;
    panel.query = "";
    panel.shown = 0;
    draw();
    panel.node.querySelector("[data-content]").scrollTop = 0;
  }

  function onTabKey(e) {
    const step = { ArrowRight: 1, ArrowDown: 1, ArrowLeft: -1, ArrowUp: -1 }[e.key];
    if (!step && e.key !== "Home" && e.key !== "End") return;
    e.preventDefault();
    const tabs = [...panel.node.querySelectorAll('[role="tab"]')].map((b) => b.dataset.tab);
    const at = tabs.indexOf(panel.tab);
    open(tabs[e.key === "Home" ? 0 : e.key === "End" ? tabs.length - 1 : (at + step + tabs.length) % tabs.length]);
    panel.node.querySelector('[data-tab="' + panel.tab + '"]').focus();
  }

  function closePanel() {
    if (!panel) return;
    const { node, release } = panel;
    panel = null;
    node.remove();
    release();
  }

  AV.openSpaceSettings = function (id, tab) {
    if (!AV.spaces.get(id)) return;
    closePanel();
    AV.closeMenu();
    const closeButton = (cls) => E("button", { class: "btn btn-ghost btn-icon " + cls, title: "Fechar (Esc)", "aria-label": "Fechar configurações do servidor", onclick: closePanel }, AV.icon("x"));
    const node = E("div", { class: "fixed inset-0 z-40 flex flex-col bg-bg0 pt-[env(safe-area-inset-top)] md:flex-row", role: "dialog", "aria-modal": "true" },
      E("div", { class: "flex flex-none items-center justify-between gap-2 border-b border-line bg-bg1 py-1 pl-4 pr-2 md:hidden" },
        E("div", { class: "min-w-0 truncate text-base font-bold", "data-title": "" }), closeButton("")),
      E("nav", { class: "flex flex-none gap-1 overflow-x-auto border-b border-line bg-bg1 p-2 md:w-56 md:flex-col md:overflow-y-auto md:border-b-0 md:border-r md:p-3 lg:w-64", role: "tablist", "aria-label": "Seções do servidor", onkeydown: onTabKey }),
      E("div", { class: "relative min-h-0 flex-1 overflow-y-auto overscroll-contain px-4 pb-[calc(env(safe-area-inset-bottom)+1.5rem)] pt-4 md:p-10 md:pr-16", "data-content": "" }),
      closeButton("absolute right-4 top-4 max-md:hidden"));
    document.getElementById("overlay-root").append(node);
    panel = { id, tab: tab || (AV.spaces.manages(AV.spaces.get(id)) ? "overview" : "members"), node, release: AV.layer(node, closePanel) };
    draw();
    const selected = node.querySelector('[aria-selected="true"]');
    if (selected) selected.focus();
    // The roles tab counts people, and the member list is the most visited one.
    AV.spaces.members(id).catch(() => {});
  };

  AV.spaceSettingsOpen = () => (panel ? panel.id : null);

  /* A change from the server redraws the open tab, except while you are typing into it. */
  AV.refreshSpaceSettings = function (id) {
    if (!panel || panel.id !== id) return;
    if (!current()) { closePanel(); return; }
    if ((panel.tab === "overview" && panel.dirty) || ["bans", "invite", "audit"].includes(panel.tab)) return;
    // Nothing typed yet: the overview shows what the server says now.
    if (!panel.dirty) panel.draft = null;
    const active = document.activeElement;
    const searching = !!active && active.type === "search" && panel.node.contains(active);
    draw();
    if (!searching) return;
    const search = panel.node.querySelector('input[type="search"]');
    if (search) { search.focus(); search.setSelectionRange(search.value.length, search.value.length); }
  };
})();
