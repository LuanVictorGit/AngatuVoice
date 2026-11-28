"use strict";
/* The sidebar with a server that has spaces: the rail of servers beside either the conversations (direct and groups,
   latest first, with a preview) or the channels of one server, voice channels showing who is inside. */
(function () {
  const E = AV.el;
  const COLLAPSED_KEY = "av.collapsed";
  const DOCKED = window.matchMedia("(min-width: 48rem)");
  // "home" or the id of the server whose channels are listed.
  let view = "home";
  let shownChat = null;
  let homeChat = "publico";
  let rail = null;
  let title = null;
  let collapsed = null;

  const $ = (id) => document.getElementById(id);
  const me = () => AV.state.me;
  const calls = (room) => (AV.state.calls || {})[room] || [];
  const dmRoom = (other) => "dm:" + (me().id < other ? me().id + "+" + other : other + "+" + me().id);

  /* ---- unread ---- */

  function unreadOf(id) {
    const u = (AV.state.unread || {})[id];
    const muted = AV.notify.muted(id);
    return { count: (u && u.count) || 0, mentions: (u && u.mentions) || 0, muted, news: !muted && !!(u && u.count) };
  }

  /* A direct message counts one by one, as a mention; groups and channels only light up unless someone mentions you. */
  function totals(ids) {
    return ids.reduce((sum, id) => {
      const u = unreadOf(id);
      return { badge: sum.badge + (id.startsWith("dm:") && !u.muted ? u.count : u.mentions), news: sum.news || u.news };
    }, { badge: 0, news: false });
  }

  const badge = (n, mention, label) => n > 0 && E("span", { class: "badge" + (mention ? " badge-mention" : ""), "aria-label": label }, n >= 100 ? "99+" : n);
  const countBadge = (u) => (u.mentions > 0 ? badge(u.mentions, true, AV.plural(u.mentions, "menção", "menções"))
    : !u.muted && badge(u.count, false, AV.plural(u.count, "não lida", "não lidas")));
  const spoken = (label, u) => label + (u.mentions ? " (" + AV.plural(u.mentions, "menção", "menções") + ")" : u.news ? " (" + AV.plural(u.count, "não lida", "não lidas") + ")" : "");
  const mutedIcon = () => E("span", { class: "flex flex-none text-faint", role: "img", "aria-label": "Silenciado", title: "Silenciado" }, AV.icon("bell-off", "ic-sm"));
  const callIcon = () => E("span", { class: "flex flex-none", role: "img", "aria-label": "Em chamada", title: "Em chamada" }, AV.icon("volume", "ic-sm text-ok"));

  /* Opens the menu of an item with the right button, a long press or the keyboard's menu key. */
  const menuAt = (open) => (e) => {
    e.preventDefault();
    const r = e.currentTarget.getBoundingClientRect();
    open(e.clientX || r.right, e.clientY || r.bottom);
  };

  /* ---- the rail ---- */

  function railItem(key, { label, content, current, news, count, inCall, muted, onclick, menu }) {
    const signature = [label, current, news, count, inCall, muted, key.signature || ""].join("|");
    return [key.id, signature, () => E("div", { class: "rail-item" + (current ? " current" : "") + (news ? " news" : "") },
      E("span", { class: "rail-pill", "aria-hidden": "true" }),
      E("button", { class: "rail-button" + (muted ? " muted" : ""), title: label, "aria-current": String(!!current),
        "aria-label": label + (count ? " (" + AV.plural(count, "aviso", "avisos") + ")" : news ? " (há mensagens novas)" : "") + (inCall ? " (em chamada)" : ""),
        onclick, oncontextmenu: menu && menuAt(menu) }, content()),
      count > 0 && E("span", { class: "badge badge-mention rail-badge", "aria-hidden": "true" }, count >= 100 ? "99+" : count),
      inCall && E("span", { class: "rail-call", "aria-hidden": "true" }, AV.icon("volume", "ic-sm")))];
  }

  function conversationIds() {
    return [...new Set([...AV.state.groups.map((g) => g.id), ...Object.keys(AV.state.unread || {}).filter((id) => !id.startsWith("c_"))])];
  }

  function renderRail() {
    const home = totals(conversationIds());
    rail([
      railItem({ id: "home" }, { label: "Conversas", content: () => AV.icon("chat"), current: view === "home", news: home.news, count: home.badge,
        onclick: () => show("home") }),
      ["sep", "", () => E("div", { class: "rail-sep", role: "separator" })],
      ...AV.spaces.all().map((space) => {
        const ids = (space.channels || []).map((c) => c.id);
        const sum = totals(ids);
        return railItem({ id: "space:" + space.id, signature: space.icon + space.name }, { label: space.name, content: () => AV.spaces.icon(space, 48),
          current: view === space.id, news: sum.news, count: sum.badge, muted: AV.notify.muted(space.id), inCall: ids.includes(AV.rtc.room),
          onclick: () => show(space.id), menu: (x, y) => AV.spaces.menu(space.id, x, y) });
      }),
      railItem({ id: "add" }, { label: "Adicionar servidor", content: () => AV.icon("plus"), onclick: (e) => {
        const r = e.currentTarget.getBoundingClientRect();
        AV.menu("Adicionar servidor", [
          AV.menuItem("plus", "Criar um servidor", AV.spaces.createDialog),
          AV.menuItem("link", "Entrar com um convite", AV.spaces.joinDialog),
        ], r.right + 4, r.top);
      } }),
    ]);
  }

  /* On a wide screen choosing a server opens its channel, as in Discord; in the drawer of a phone it only lists it. */
  function show(next) {
    view = next;
    if (DOCKED.matches) {
      const chat = next === "home" ? homeChat : AV.spaces.entrance(next);
      if (chat && chat !== AV.chat) { AV.selectChat(chat); return; }
    }
    if (next !== "home") AV.spaces.members(next).catch(() => {});
    AV.renderNav();
  }

  function renderTitle() {
    const space = view === "home" ? null : AV.spaces.get(view);
    if (!space) {
      title([["app", "", () => E("div", { class: "flex min-w-0 flex-1 items-center gap-3" },
        E("img", { src: "/assets/icon-64.png", width: 28, height: 28, alt: "", draggable: "false" }),
        E("span", { class: "min-w-0 flex-1 truncate text-base font-bold tracking-tight" }, "Angatu Voice"))]]);
      return;
    }
    title([["space:" + space.id, space.name, () => E("button", { class: "side-title-button", "aria-haspopup": "menu", title: "Ações de " + space.name,
      onclick: (e) => { const r = e.currentTarget.getBoundingClientRect(); AV.spaces.menu(space.id, r.left, r.bottom + 4); } },
    E("span", { class: "min-w-0 flex-1 truncate text-left text-base font-bold tracking-tight" }, space.name), AV.icon("chevron-down", "ic-sm"))]]);
  }

  /* ---- conversations, latest first ---- */

  const recentOf = (id) => (AV.state.recent || {})[id] || null;

  function preview(id, recent) {
    if (!recent) return "";
    const who = recent.from === me().id ? "Você" : id.startsWith("dm:") ? "" : AV.people.name(recent.from, id, recent.name);
    const body = recent.text ? AV.md.plain(recent.text, (person) => AV.people.name(person, id)).replace(/\s+/g, " ")
      : recent.attachments ? AV.plural(recent.attachments, "anexo", "anexos") : "";
    return (who && body ? who + ": " : "") + body;
  }

  /* One row of the list, as in phone messengers: picture, name and time, then the last message and what is unread. */
  function conversation(id) {
    const dm = id.startsWith("dm:");
    const person = dm ? id.slice(3) : null;
    const group = dm ? null : AV.state.groups.find((g) => g.id === id);
    const recent = recentOf(id);
    const peer = dm ? AV.people.peer(person) : null;
    const name = dm ? AV.people.name(person, id, recent && recent.from === person ? recent.name : "") : group.name;
    const status = dm ? AV.people.status(person) : "";
    const u = unreadOf(id);
    const typing = AV.conv.typingIn(id).length > 0;
    const inCall = calls(dm ? dmRoom(person) : id).length > 0;
    const current = AV.chat === id;
    const text = preview(id, recent) || (dm ? AV.people.statusText(person) : "");
    const when = recent ? AV.shortTime(recent.ts) : "";
    const signature = [name, status, dm ? AV.avatarVersion(person) : group.kind, text, when, u.count, u.mentions, u.muted, typing, inCall, current].join("|");
    return ["conv:" + id, signature, () => {
      const row = E("button", { class: "conv" + (u.news || u.mentions ? " unread" : ""), "aria-current": String(current), "aria-label": spoken(name, u) + (text ? ". " + text : ""),
        onclick: () => AV.selectChat(id), oncontextmenu: menuAt((x, y) => conversationMenu(id, name, x, y)) });
      row.append(dm ? AV.avatar(person, name, "avatar-md", peer ? peer.online : status !== "offline", row) : E("span", { class: "conv-icon" }, AV.icon(group.kind === "public" ? "network" : "users")),
        E("span", { class: "conv-text" },
          E("span", { class: "conv-line" }, E("span", { class: "conv-name" }, name), inCall && callIcon(), when && E("span", { class: "conv-time" }, when)),
          E("span", { class: "conv-line" },
            typing ? E("span", { class: "conv-preview text-ok" }, "digitando…") : (text || u.muted || u.count > 0) && E("span", { class: "conv-preview" }, text),
            u.muted && mutedIcon(), countBadge(u))));
      return row;
    }];
  }

  function conversationMenu(id, name, x, y) {
    const dm = id.startsWith("dm:");
    const peer = dm ? AV.people.peer(id.slice(3)) : null;
    const group = dm ? null : AV.state.groups.find((g) => g.id === id);
    AV.menu("Ações de " + name, [
      dm && AV.menuItem("user", "Ver perfil", () => AV.openProfileCard(id.slice(3), { chat: id })),
      group && group.hasInvite && AV.menuItem("copy", "Convidar", () => AV.groupInvite(group)),
      ...AV.notify.menuItems(id),
      (peer || (group && group.kind !== "public")) && E("div", { class: "ctx-sep", role: "separator" }),
      peer && AV.menuItem("trash", "Remover da lista", () => AV.removePeer(peer), true),
      group && group.kind !== "public" && AV.menuItem("trash", "Sair do grupo", () => AV.leaveGroup(group), true),
    ], x, y);
  }

  const heading = (key, text, ...tools) => [key, text, () => E("div", { class: "nav-title flex flex-none items-center justify-between gap-2" }, E("span", { class: "truncate" }, text),
    tools.length > 0 && E("span", { class: "flex gap-1" }, tools))];
  const tool = (icon, label, run) => E("button", { class: "btn btn-ghost btn-icon nav-tool", title: label, "aria-label": label, onclick: run }, AV.icon(icon, "ic-sm"));

  function homeItems() {
    const ids = new Set(AV.state.groups.map((g) => g.id));
    // A direct conversation is listed once it has something to show; everyone else waits under "Pessoas". Someone
    // removed from the list stays out until they write again.
    const direct = (id) => !!id && id.startsWith("dm:");
    Object.keys(AV.state.recent || {}).filter((id) => direct(id) && AV.people.peer(id.slice(3))).forEach((id) => ids.add(id));
    [...Object.keys(AV.state.unread || {}), AV.chat].filter(direct).forEach((id) => ids.add(id));
    const when = (id) => (recentOf(id) || { ts: 0 }).ts;
    const label = (id) => (id.startsWith("dm:") ? AV.people.name(id.slice(3), id) : AV.state.groups.find((g) => g.id === id).name);
    const talks = [...ids].sort((a, b) => when(b) - when(a) || label(a).localeCompare(label(b), "pt-BR"));
    const others = AV.state.peers.filter((p) => !ids.has("dm:" + p.id)).sort((a, b) => Number(b.online) - Number(a.online) || a.name.localeCompare(b.name, "pt-BR"));
    return [
      heading("title:talks", "Conversas",
        tool("link", "Entrar com um convite", AV.spaces.joinDialog),
        tool("plus", "Criar grupo", AV.createGroup)),
      ...talks.map(conversation),
      others.length > 0 && heading("title:people", "Pessoas"),
      ...others.map((p) => conversation("dm:" + p.id)),
      AV.state.peers.length === 0 && ["empty", "", () => E("div", { class: "px-2 py-2 text-xs text-faint" }, "Quando alguém entrar na rede, aparece aqui.")],
    ];
  }

  /* ---- the channels of one server ---- */

  function folded() {
    if (collapsed) return collapsed;
    try { collapsed = new Set(JSON.parse(localStorage.getItem(COLLAPSED_KEY) || "[]")); } catch (e) { collapsed = new Set(); }
    return collapsed;
  }

  function fold(key) {
    const set = folded();
    if (!set.delete(key)) set.add(key);
    try { localStorage.setItem(COLLAPSED_KEY, JSON.stringify([...set].slice(-200))); } catch (e) { /* only a convenience */ }
    AV.renderNav();
  }

  function channelRow(space, channel) {
    const voice = channel.type === "voice";
    const u = unreadOf(channel.id);
    const current = AV.chat === channel.id;
    const inside = voice ? calls(channel.id) : [];
    const here = AV.rtc.room === channel.id;
    const locked = voice ? !AV.spaces.has(space, AV.spaces.P.voice) : channel.readOnly;
    const typing = !voice && AV.conv.typingIn(channel.id).length > 0;
    // The row's menu edits the channel it holds, so any change to it builds the row again.
    const signature = [JSON.stringify(channel), locked, u.count, u.mentions, u.muted, current, here, inside.length, typing].join("|");
    const label = (voice ? "Canal de voz " : "Canal ") + channel.name;
    return ["ch:" + channel.id, signature, () => E("button", {
      class: "nav-item channel flex-none" + (u.news || u.mentions ? " nav-unread" : "") + (u.muted ? " muted" : "") + (here ? " here" : ""),
      "aria-current": String(current), "aria-label": spoken(label, u) + (inside.length ? ", " + AV.plural(inside.length, "pessoa", "pessoas") + " dentro" : "") + (locked ? voice ? ", sem permissão para entrar" : ", só leitura" : ""),
      title: voice && !here ? "Entrar em " + channel.name : channel.topic || channel.name,
      onclick: () => (voice ? AV.joinVoice(channel.id) : AV.selectChat(channel.id)), oncontextmenu: menuAt((x, y) => AV.spaces.channelMenu(space.id, channel, x, y)) },
    AV.icon(voice ? "volume" : locked ? "lock" : "hash", "ic-sm"),
    E("span", { class: "min-w-0 flex-1 truncate" }, channel.name),
    typing && E("span", { class: "typing-dots", role: "img", "aria-label": "Alguém digitando" }, E("i"), E("i"), E("i")),
    voice && locked && AV.icon("lock", "ic-sm text-faint"),
    u.muted && mutedIcon(), countBadge(u))];
  }

  function voiceMember(channel, id) {
    const name = AV.people.name(id, channel.id);
    const self = id === me().id;
    return ["vm:" + channel.id + ":" + id, [name, AV.avatarVersion(id), self].join("|"), () => {
      const row = E("button", { class: "voice-member" + (AV.rtc.speaking[id] ? " speaking" : ""), dataset: { peer: id }, title: "Ver perfil de " + name,
        onclick: () => AV.openProfileCard(id, { chat: channel.id }) });
      row.append(AV.avatar(id, name, "avatar-xs", undefined, row), E("span", { class: "min-w-0 flex-1 truncate" }, self ? name + " (você)" : name));
      return row;
    }];
  }

  function channelItems(space) {
    const manage = AV.spaces.has(space, AV.spaces.P.channels);
    const groups = new Map([["", []]]);
    (space.channels || []).forEach((channel) => {
      const category = channel.category || "";
      if (!groups.has(category)) groups.set(category, []);
      groups.get(category).push(channel);
    });
    const items = [];
    if (space.banner) {
      items.push(["banner", space.banner, () => AV.media.banner(space.banner, "", 280, 88, "side-banner flex-none")]);
    }
    if ((space.memberCount || 0) <= 1 && AV.spaces.has(space, AV.spaces.P.invite)) {
      items.push(["invite", "", () => E("button", { class: "btn btn-primary mt-2 flex-none", onclick: () => AV.spaces.inviteDialog(space.id) }, AV.icon("user-plus", "ic-sm"), "Convidar pessoas")]);
    }
    for (const [category, channels] of groups) {
      if (!channels.length) continue;
      const key = space.id + "|" + category;
      const closed = !!category && folded().has(key);
      if (category) {
        items.push(["cat:" + category, [closed, manage].join(), () => E("div", { class: "nav-category flex-none" },
          E("button", { class: "nav-category-button", "aria-expanded": String(!closed), onclick: () => fold(key) },
            AV.icon(closed ? "chevron-right" : "chevron-down", "ic-sm"), E("span", { class: "truncate" }, category)),
          manage && tool("plus", "Criar canal em " + category, () => AV.spaces.channelDialog(space.id, null, category)))]);
      } else items.push(["top", "", () => E("div", { class: "h-2 flex-none" })]);
      for (const channel of channels) {
        const inside = channel.type === "voice" ? calls(channel.id) : [];
        // A folded category still shows what needs attention: the open one, unread ones and rooms with people.
        if (closed && channel.id !== AV.chat && !inside.length && !unreadOf(channel.id).news && !unreadOf(channel.id).mentions) continue;
        items.push(channelRow(space, channel), ...inside.map((id) => voiceMember(channel, id)));
      }
    }
    if (manage) {
      items.push(["new-channel", "", () => E("button", { class: "nav-item mt-2 flex-none", onclick: () => AV.spaces.channelDialog(space.id, null) }, AV.icon("plus", "ic-sm"), E("span", {}, "Criar canal"))]);
    }
    return items;
  }

  /* ---- drawing ---- */

  function onRailKey(e) {
    if (!["ArrowDown", "ArrowUp", "Home", "End"].includes(e.key)) return;
    const buttons = [...$("rail").querySelectorAll(".rail-button")];
    const at = buttons.indexOf(document.activeElement);
    if (at < 0) return;
    e.preventDefault();
    const next = e.key === "Home" ? 0 : e.key === "End" ? buttons.length - 1 : (at + (e.key === "ArrowDown" ? 1 : -1) + buttons.length) % buttons.length;
    buttons[next].focus();
  }

  function dock(on) {
    const node = $("rail");
    if (node.hidden === !on) return;
    node.hidden = !on;
    $("shell").toggleAttribute("data-rail", on);
    $("sidebar").toggleAttribute("data-rail", on);
    $("nav").setAttribute("aria-label", on ? "Conversas e canais" : "Conversas");
  }

  AV.sidebar = {
    /* `draw` is the keyed list of the navigation, shared with the plain list an older server gets. */
    render(draw) {
      if (!rail) {
        rail = AV.keyed($("rail"));
        title = AV.keyed($("side-title"));
        $("rail").addEventListener("keydown", onRailKey);
      }
      dock(true);
      // Opening another conversation brings its list along; browsing the rail does not move the conversation.
      if (AV.chat !== shownChat) {
        shownChat = AV.chat;
        const space = AV.spaces.ofChannel(AV.chat);
        view = space ? space.id : "home";
        if (!space) homeChat = AV.chat;
        else AV.spaces.members(space.id).catch(() => {});
      }
      if (view !== "home" && !AV.spaces.get(view)) view = "home";
      renderRail();
      renderTitle();
      draw(view === "home" ? homeItems() : channelItems(AV.spaces.get(view)));
    },
    // Back to the plain list of an older server.
    hide() {
      if ($("rail").hidden) return;
      view = "home";
      shownChat = null;
      renderTitle();
      dock(false);
    },
    /* Whether something outside the conversation on screen waits to be read. */
    waiting: () => Object.keys(AV.state.unread || {}).some((id) => id !== AV.chat && (unreadOf(id).news || unreadOf(id).mentions > 0)),
  };
})();
