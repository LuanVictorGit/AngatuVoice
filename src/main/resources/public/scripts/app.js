"use strict";
/* The application: reads state from the local server, renders it, and reacts to live events. */
(function () {
  const E = AV.el;
  const LATENCY_STALE_MS = 8000;
  const CALL_RTT_STALE_MS = 6000;
  const PING_EVERY_MS = 3000;
  const BOOT_FADE_MS = 400;
  let callView = null;
  let focusedTile = null;
  let stageMinimised = false;
  // null: automatic, which is a grid when there are only cameras.
  let gridChoice = null;
  let incomingKey = "";
  let linkDown = false;
  let lastUpdateState = "";
  let activeFullscreenTile = null;

  AV.state = null;
  AV.chat = "publico";
  AV.latency = null;

  const $ = (id) => document.getElementById(id);
  const me = () => AV.state.me;
  const setting = (key) => AV.state.settings[key];
  const flag = (key) => setting(key) === "true";
  const isDm = (chat) => chat.startsWith("dm:");
  const peerOf = (id) => AV.state.peers.find((p) => p.id === id);
  const groupOf = (id) => AV.state.groups.find((g) => g.id === id);
  const dmRoom = (a, b) => (a < b ? "dm:" + a + "+" + b : "dm:" + b + "+" + a);
  const roomOf = (chat) => (isDm(chat) ? dmRoom(me().id, chat.slice(3)) : chat);
  const chatOfRoom = (room) => (room.startsWith("dm:") ? "dm:" + room.slice(3).split("+").find((id) => id !== me().id) : room);
  // The nickname of a server is used where that server is the context: its channels and its voice rooms.
  const nameOf = (id, chat) => AV.people.name(id, chat || AV.rtc.room || AV.chat);
  const adminOn = () => !!(me().admin && me().admin.active);
  const modern = () => AV.spaces.modern();
  const isChannel = (chat) => chat.startsWith("c_");
  const status = () => AV.people.status(me().id);

  // null until the first connection: opening the app connected is not news, coming back after a drop is.
  let online = null;
  AV.refresh = async function () {
    AV.state = await AV.api("GET", "/api/state");
    const connected = !!AV.state.net.connected;
    if (connected && online === false) AV.sound("connected");
    if (connected || online !== null) online = connected;
    AV.latency = { peers: Object.fromEntries(AV.state.peers.map((p) => [p.id, p.rtt])), at: Date.now() };
    AV.display.apply(AV.state.settings);
    if (AV.conv.current()) AV.conv.refit();
    renderAll();
    cleanStaleCalls();
    returnToChannel();
  };
  const refreshSoon = AV.debounce(() => AV.refresh().catch(AV.fail), 200);
  const CONNECT_GRACE_MS = 6000;
  setTimeout(() => { if (AV.state) refreshSoon(); }, CONNECT_GRACE_MS + 100);

  // The channel of the last session, when the servers arrive only after the window opened.
  let awaited = null;
  /* A channel can be waited for, or be gone: either way the conversation on screen ends up being one that exists. */
  function returnToChannel() {
    if (!modern() || !AV.conv.current()) return;
    if (awaited && known(awaited)) selectChat(awaited);
    else if (isChannel(AV.chat) && !known(AV.chat)) selectChat("publico");
  }

  function cleanStaleCalls() {
    Object.entries(AV.state.calls).forEach(([room, members]) => {
      if (members.includes(me().id) && AV.rtc.room !== room) AV.api("POST", "/api/call/state", { room, joined: false }).catch(() => {});
    });
  }

  const APPEARANCE = new Set(["theme", "ui.accent", "ui.fontScale", "ui.density", "ui.reduceMotion", "ui.performance", "ui.gifs"]);

  AV.applySettings = function (key) {
    if (APPEARANCE.has(key)) { AV.display.apply(AV.state.settings); AV.conv.refit(); }
    if (key.startsWith("audio.")) { AV.rtc.applyOutput(); AV.rtc.applyInput(); }
    if (key === "audio.input") AV.rtc.switchInput();
    // The performance mode also sizes the camera on automatic quality.
    if (key.startsWith("video.camera") || key === "video.receiveCameras" || key === "ui.performance") AV.rtc.applyCamera();
    else if (key.startsWith("video.")) AV.rtc.applyVideo();
    if (key === "ui.lastChat") return;
    renderBottom();
  };

  function renderAll() {
    renderNav();
    renderHeader();
    renderMembers();
    renderCall();
    renderBottom();
    renderBanners();
    renderIncoming();
  }

  const DRAW = { header: () => renderHeader(), call: () => renderCall(), bottom: () => renderBottom(), nav: () => renderNav(), members: () => renderMembers(), banners: () => renderBanners() };
  /* Live events ask for redraws; they happen at most once per frame, and not at all while the window is hidden. */
  const redraw = (...parts) => parts.forEach((part) => AV.frame(part, DRAW[part]));

  /* One keyed list per container: each node is built again only when what it shows changed. */
  const lists = {};
  const list = (id) => lists[id] || (lists[id] = AV.keyed($(id)));

  /* Mentions get a count in their own colour; other unread messages get a plain count and a brighter name. */
  function navEntry(id, label, pictureKey, picture) {
    const u = (AV.state.unread || {})[id];
    const count = u ? (u.mentions || u.count) : 0;
    const unread = !!(u && u.count);
    const typing = AV.conv.typingIn(id).length > 0;
    const inCall = (AV.state.calls[roomOf(id)] || []).length > 0;
    const current = AV.chat === id;
    const signature = [label, pictureKey, unread, count, !!(u && u.mentions), typing, inCall, current].join("|");
    return ["chat:" + id, signature, () => E("button", { class: "nav-item flex-none" + (unread ? " nav-unread" : ""), "aria-current": String(current),
      title: label + (unread ? " (" + u.count + " não lidas)" : ""), onclick: () => selectChat(id) },
    picture(), E("span", { class: "min-w-0 flex-1 truncate" }, label,
      typing && E("span", { class: "nav-typing", title: "Digitando" }, E("span", { class: "typing-dots", "aria-hidden": "true" }, E("i"), E("i"), E("i")), "digitando")),
    count > 0 && E("span", { class: "badge" + (u.mentions ? " badge-mention" : ""), "aria-label": u.mentions ? AV.plural(count, "menção", "menções") : AV.plural(count, "não lida", "não lidas") }, count >= 100 ? "99+" : count),
    inCall && E("span", { class: "flex", title: "Em chamada", role: "img", "aria-label": "Em chamada" }, AV.icon("volume", "ic-sm text-ok")))];
  }

  const navTitle = (text) => E("div", { class: "nav-title flex-none" }, text);

  function groupsTitle() {
    const tool = (icon, label, run) => E("button", { class: "btn btn-ghost btn-icon !h-6 !w-6", title: label, "aria-label": label, onclick: run }, AV.icon(icon, "ic-sm"));
    return E("div", { class: "nav-title flex flex-none items-center justify-between" }, "Grupos",
      E("span", { class: "flex gap-1" }, tool("lock", "Entrar com um convite", joinGroupDialog), tool("plus", "Criar grupo", createGroupDialog)));
  }

  /* A server with spaces gets the rail and its lists; an older one keeps the plain list below. */
  function renderNav() {
    renderUnreadDot();
    if (modern()) { AV.sidebar.render(list("nav")); return; }
    AV.sidebar.hide();
    const network = AV.state.groups.filter((g) => g.kind === "public");
    const groups = AV.state.groups.filter((g) => g.kind !== "public");
    const peers = [...AV.state.peers].sort((a, b) => Number(b.online) - Number(a.online) || a.name.localeCompare(b.name));
    list("nav")([
      ["title:network", "", () => navTitle("Rede")],
      ...network.map((g) => navEntry(g.id, g.name, "network", () => AV.icon("network"))),
      ["title:groups", "", groupsTitle],
      ...groups.map((g) => navEntry(g.id, g.name, "group", () => AV.icon("users"))),
      ["title:direct", "", () => navTitle("Conversas privadas")],
      peers.length === 0 && ["empty", "", () => E("div", { class: "px-2 py-2 text-xs text-faint" }, "Quando alguém entrar na rede, aparece aqui.")],
      ...peers.map((p) => navEntry("dm:" + p.id, p.name, p.online + AV.avatarVersion(p.id), () => AV.avatar(p.id, p.name, "avatar-sm", p.online))),
    ]);
  }

  /* On a phone the list is behind the menu button, which says when another conversation has something new. */
  function renderUnreadDot() {
    const waiting = modern() ? AV.sidebar.waiting() : Object.entries(AV.state.unread || {}).some(([id, u]) => id !== AV.chat && u.count);
    $("sidebar-unread").classList.toggle("hidden", !waiting);
    $("btn-sidebar").setAttribute("aria-label", waiting ? "Abrir conversas (há mensagens novas)" : "Abrir conversas");
  }

  /* The name of any conversation, as titles, notices and searches show it. */
  function chatName(chat) {
    if (isDm(chat)) return AV.people.name(chat.slice(3), chat, "Conversa");
    if (isChannel(chat)) return (AV.spaces.channel(chat) || { name: "canal" }).name;
    const group = groupOf(chat);
    return group ? group.name : "Conversa";
  }
  const chatTitle = () => chatName(AV.chat);

  /* The actions of the conversation. On a phone the secondary ones move into "Mais opções". */
  function conversationActions(dm, peer, group) {
    const full = !!document.fullscreenElement;
    const pins = AV.conv.pinsOpen();
    const space = AV.spaces.ofChannel(AV.chat);
    const muted = modern() && AV.notify.muted(AV.chat);
    return [
      group && group.hasInvite && { key: "invite", icon: "copy", label: "Convidar", text: "Convidar", run: () => inviteDialog(group) },
      space && AV.spaces.has(space, AV.spaces.P.invite) && { key: "space-invite", icon: "user-plus", label: "Convidar para o servidor", run: () => AV.spaces.inviteDialog(space.id) },
      adminOn() && { key: "clear", icon: "eraser", label: "Apagar todas as mensagens desta conversa", danger: true, run: clearChat },
      group && group.kind !== "public" && { key: "leave-group", icon: "trash", label: "Sair do grupo", danger: true, run: () => deleteGroup(group) },
      dm && peer && { key: "remove-peer", icon: "trash", label: "Remover da lista", danger: true, run: () => removePeer(peer) },
      modern() && AV.search && { key: "search", icon: "search", label: "Buscar (Ctrl + F)", run: () => AV.search.open(AV.chat) },
      modern() && { key: "notify", icon: muted ? "bell-off" : "bell", label: "Notificações", menu: true, run: notifyMenu },
      { key: "pins", icon: "pin", label: "Mensagens fixadas", pressed: pins, run: () => AV.conv.togglePins() },
      { key: "fullscreen", icon: full ? "minimize" : "maximize", label: full ? "Sair da tela cheia (Esc)" : "Tela cheia", run: toggleChatFullscreen },
    ].filter(Boolean);
  }

  function notifyMenu(e) {
    // From "Mais opções" the button is already gone: the menu opens where the click was.
    const x = (e && e.clientX) || window.innerWidth - 8;
    const y = (e && e.clientY) || 56;
    AV.menu("Notificações desta conversa", AV.notify.menuItems(AV.chat), x, y);
  }

  function actionButton(action) {
    const kind = action.text ? "" : "btn-ghost btn-icon " + (action.danger ? "text-muted hover:text-danger" : "");
    return E("button", { class: "btn max-sm:hidden " + kind + (action.pressed ? " btn-on" : ""), title: action.label, "aria-label": action.label,
      "aria-pressed": action.pressed === undefined ? null : String(action.pressed), "aria-haspopup": action.menu ? "menu" : null, onclick: action.run },
    AV.icon(action.icon, action.text ? "ic-sm" : ""), action.text && E("span", { class: "hidden xl:inline" }, action.text));
  }

  function moreButton(actions) {
    return E("button", { class: "btn btn-ghost btn-icon sm:hidden", title: "Mais opções", "aria-label": "Mais opções", "aria-haspopup": "menu", onclick: (e) => {
      const r = e.currentTarget.getBoundingClientRect();
      AV.menu("Mais opções", actions.map((a) => AV.menuItem(a.icon, a.key === "pins" && a.pressed ? "Fechar mensagens fixadas" : a.label, a.run, a.danger)), r.right, r.bottom + 4);
    } }, AV.icon("more"));
  }

  // What stands beside a title (topic, status, typing) takes only the room the name leaves: its base width is zero.
  function channelTitle(channel) {
    const topic = channel.topic;
    return [
      ["icon", channel.type, () => AV.icon(channel.type === "voice" ? "volume" : "hash", "text-muted")],
      ["name", channel.id + channel.name, () => E("h1", { class: "min-w-0 truncate" }, channel.name)],
      topic && ["topic", [channel.id, channel.name, topic].join("|"), () => E("button", { class: "chat-topic min-w-0 grow basis-0 truncate max-lg:hidden", title: "Ver o assunto do canal",
        onclick: () => AV.modal("#" + channel.name, (body) => body.append(E("p", { class: "selectable whitespace-pre-wrap break-words" }, topic)), []) }, topic)],
    ];
  }

  const beside = (visibility, chip) => E("div", { class: "ml-1 flex min-w-0 grow basis-0 overflow-hidden " + visibility }, chip);

  function directTitle(id, peer, title) {
    const typing = AV.conv.typingIn(AV.chat).length > 0;
    const online = !!(peer && peer.online);
    const state = AV.people.status(id);
    const text = AV.people.statusText(id);
    const word = modern() ? AV.people.statusLabel(state) : online ? "Online" : "Offline";
    const open = () => AV.openProfileCard(id, { chat: AV.chat });
    const picture = () => AV.avatar(id, title, "avatar-sm", online);
    return [
      (peer || modern()) && ["avatar:" + id, [online, state, AV.avatarVersion(id), title].join("|"), () => (modern()
        ? E("button", { class: "title-face flex-none", title: "Ver perfil de " + title, "aria-label": "Ver perfil de " + title, onclick: open }, picture()) : picture())],
      // Two people may share a name: the button opens the profile of this one, so the id is part of what it is.
      ["name", [id, title, modern()].join("|"), () => E("h1", { class: "min-w-0 truncate" }, modern() ? E("button", { class: "title-name max-w-full truncate", title: "Ver perfil", onclick: open }, title) : title)],
      (typing || peer) && ["presence", [typing, word, text].join("|"), () => (typing
        ? beside("max-sm:hidden", E("span", { class: "chip chip-typing min-w-0" }, E("span", { class: "typing-dots flex-none", "aria-hidden": "true" }, E("i"), E("i"), E("i")), E("span", { class: "truncate" }, "digitando…")))
        : beside("max-lg:hidden", E("span", { class: "chip min-w-0 max-w-48", title: text }, E("span", { class: "truncate" }, text ? word + " · " + text : word))))],
    ];
  }

  function renderHeader() {
    const dm = isDm(AV.chat);
    const peer = dm ? peerOf(AV.chat.slice(3)) : null;
    const group = dm ? null : groupOf(AV.chat);
    const channel = AV.spaces.channel(AV.chat);
    const room = roomOf(AV.chat);
    const inThisCall = AV.rtc.room === room;
    const title = chatTitle();
    const connected = AV.state.net.connected;
    list("chat-title")(channel ? channelTitle(channel) : dm ? directTitle(AV.chat.slice(3), peer, title) : [
      ["name", title + false, () => E("h1", { class: "min-w-0 truncate" }, title)],
      group && group.kind === "public" && ["net", String(connected), () => E("span", { class: "chip ml-1 flex-none max-lg:hidden" }, E("span", { class: "dot " + (connected ? "dot-on" : "dot-off") }), connected ? "Conectado" : "Sem conexão")],
    ]);
    const actions = conversationActions(dm, peer, group);
    // Someone who is not on the list (or offline) cannot be rung.
    const callDisabled = !inThisCall && (channel ? !AV.spaces.mayConnect(AV.chat) : dm && !(peer && peer.online));
    const callLabel = inThisCall ? (channel ? "Sair do canal" : "Sair da chamada") : channel ? "Entrar no canal" : "Chamar";
    const callTitle = !callDisabled ? callLabel : channel ? "Você não tem permissão para entrar neste canal de voz" : "Essa pessoa está offline";
    // A text channel has no call; the person on the other side of an unknown direct conversation cannot be rung.
    const callable = channel ? channel.type === "voice" : !isChannel(AV.chat);
    list("chat-tools")([
      // The actions keep the group or person they act on, so a rename rebuilds them.
      ...actions.map((a) => [a.key, AV.chat + title + a.label + a.icon + a.pressed, () => actionButton(a)]),
      ["more", AV.chat + title + actions.map((a) => a.label + a.icon + a.pressed).join(), () => moreButton(actions)],
      ["members", "", () => E("button", { class: "btn btn-ghost btn-icon xl:hidden", title: "Participantes", "aria-label": "Participantes", "aria-controls": "members", "aria-expanded": "false", onclick: () => openDrawer("members") }, AV.icon("users"))],
      callable && ["call", AV.chat + inThisCall + callTitle, () => E("button", { class: "btn max-lg:w-11 max-lg:px-0 " + (inThisCall ? "btn-danger" : "btn-primary"), title: callTitle, "aria-label": callLabel, disabled: callDisabled,
        onclick: () => (inThisCall ? AV.rtc.leave() : startCall(AV.chat)) },
      AV.icon(inThisCall ? "phone-off" : channel ? "volume" : "phone", "ic-sm"), E("span", { class: "hidden lg:inline" }, callLabel))],
    ]);
    AV.conv.placeholder("Mensagem para " + (dm || (channel && channel.type === "voice") ? "" : "#") + title);
  }

  /* The whole interface goes full screen, not a box drawn inside it; Esc is the browser's own way out. */
  function toggleChatFullscreen() {
    if (document.fullscreenElement) document.exitFullscreen().catch(() => {});
    else document.documentElement.requestFullscreen().catch(() => AV.toast("Não foi possível entrar em tela cheia."));
  }

  async function clearChat() {
    if (!(await AV.confirm("Apagar todas as mensagens de " + chatTitle() + "?", "Elas somem para todos e não podem ser recuperadas.", "Apagar tudo", true))) return;
    try {
      const r = await AV.api("POST", "/api/admin/clear", { chat: AV.chat });
      AV.toast(AV.plural(r && r.removed ? r.removed : 0, "mensagem apagada", "mensagens apagadas") + ".", "ok");
    } catch (e) { AV.fail(e); }
  }

  /* One person in the list. With a newer server a click opens their profile, and their status replaces the code. */
  function memberEntry(id, name, online, duplicate) {
    const self = id === me().id;
    const muted = !self && AV.rtc.isPeerMuted(id);
    const inCall = (AV.state.calls[roomOf(AV.chat)] || []).includes(id);
    const detail = modern() ? AV.people.statusText(id) : "";
    const color = AV.spaces.nameColor(AV.chat, id);
    const signature = [name, online, !!duplicate, muted, inCall, AV.avatarVersion(id), AV.people.status(id), detail, color, modern()].join("|");
    const flag = (icon, label, cls) => E("span", { class: "flex", title: label, role: "img", "aria-label": label }, AV.icon(icon, "ic-sm " + cls));
    return ["member:" + id, signature, () => {
      const row = E(modern() ? "button" : "div", { class: "member-row flex items-center gap-2 rounded-md px-2 py-1.5" + (AV.rtc.speaking[id] ? " speaking" : ""), dataset: { peer: id },
        title: modern() ? "Ver perfil de " + name : null, onclick: modern() ? () => AV.openProfileCard(id, { chat: AV.chat }) : null });
      row.append(...[AV.avatar(id, name, "avatar-sm", online, row),
        E("div", { class: "min-w-0 flex-1 text-left" }, AV.spaces.paint(E("div", { class: "truncate font-semibold " + (online ? "" : "text-faint") }, name), online ? color : ""),
          // The warning sits beside the code to check, so that it never takes the room of the name.
          E("div", { class: "flex min-w-0 items-center gap-1 text-xs text-faint" },
            duplicate && E("span", { class: "flex flex-none text-warn", title: "Outro participante usa o mesmo nome. Confira o código antes de confiar.", role: "img", "aria-label": "Nome repetido: confira o código" }, AV.icon("alert", "ic-sm")),
            E("span", { class: "truncate" }, duplicate || !detail ? id.slice(0, 8) : detail))),
        !self && online && pingSlot(id),
        muted && flag("volume-x", "Silenciado por você", "text-danger"),
        inCall && flag("volume", "Em chamada", "text-ok")].filter(Boolean));
      return row;
    }];
  }

  const countedTitle = (key, title, count) => ["title:" + key, title + count, () => navTitle(title + " — " + count)];

  /* The people of a server: online ones under their highest role, then the rest. */
  function spaceMembers(space) {
    const members = AV.spaces.cachedMembers(space.id);
    const error = AV.spaces.membersError(space.id);
    // Asked again on its own only while nothing failed, so a refusal never loops.
    if (!error) AV.spaces.members(space.id).catch(() => {});
    if (!members) {
      return [error ? ["members-error", error, () => E("div", { class: "empty" }, E("div", {}, error), E("button", { class: "btn btn-sm", onclick: () => { AV.spaces.members(space.id).catch(AV.fail); renderMembers(); } }, "Tentar de novo"))]
        : ["members-loading", "", () => E("div", { class: "chat-more", role: "status" }, E("div", { class: "spinner", "aria-hidden": "true" }), "Carregando membros…")]];
    }
    const people = members.map((member) => {
      const peer = peerOf(member.id);
      const role = AV.spaces.rolesOf(space, member.roles)[0];
      return { id: member.id, name: AV.people.name(member.id, AV.chat, member.name), online: member.id === me().id || (peer ? peer.online : !!member.online),
        role: role ? role.id : "", duplicate: !!(peer && peer.duplicateName) };
    }).sort((a, b) => a.name.localeCompare(b.name, "pt-BR"));
    const section = (key, title, found) => (found.length ? [countedTitle(key, title, found.length), ...found.map((p) => memberEntry(p.id, p.name, p.online, p.duplicate))] : []);
    const online = people.filter((p) => p.online);
    return [
      ...space.roles.flatMap((role) => section(role.id, role.name, online.filter((p) => p.role === role.id))),
      ...section("online", "Online", online.filter((p) => !p.role)),
      ...section("offline", "Offline", people.filter((p) => !p.online)),
    ];
  }

  function renderMembers() {
    const space = AV.spaces.ofChannel(AV.chat);
    if (space) { list("members-list")(spaceMembers(space)); return; }
    const group = isDm(AV.chat) ? null : groupOf(AV.chat);
    const others = AV.state.peers.filter((p) => (isDm(AV.chat) ? "dm:" + p.id === AV.chat : group && group.kind === "public" ? true : p.online && p.groups.includes(AV.chat)));
    const section = (key, title, people) => (people.length ? [countedTitle(key, title, people.length), ...people.map((p) => memberEntry(p.id, p.name, p.online, p.duplicateName))] : []);
    list("members-list")([
      ["title:you", "", () => navTitle("Você")],
      memberEntry(me().id, me().name, true, false),
      ...section("online", "Online", others.filter((p) => p.online)),
      ...section("offline", "Offline", others.filter((p) => !p.online)),
    ]);
  }

  /* ---- drawers: the conversation list on a phone, the participants below the widest layout ---- */

  const DOCKED = { sidebar: window.matchMedia("(min-width: 48rem)"), members: window.matchMedia("(min-width: 80rem)") };
  let drawer = null;

  /* Every button that opens a drawer says whether its drawer is open. */
  function markDrawers() {
    document.querySelectorAll('[aria-controls="sidebar"], [aria-controls="members"]').forEach((b) =>
      b.setAttribute("aria-expanded", String(!!drawer && b.getAttribute("aria-controls") === drawer.node.id)));
  }

  function closeDrawer() {
    if (!drawer) return;
    const { node, release } = drawer;
    drawer = null;
    node.removeAttribute("data-open");
    node.removeAttribute("aria-modal");
    node.removeAttribute("role");
    $("scrim").classList.add("hidden");
    markDrawers();
    release();
  }

  function openDrawer(id) {
    const again = drawer && drawer.node.id === id;
    closeDrawer();
    if (again || DOCKED[id].matches) return;
    const node = $(id);
    // Only an opening or closing drawer slides: crossing a breakpoint places it at once.
    node.classList.add("drawer-anim");
    node.setAttribute("data-open", "");
    node.setAttribute("role", "dialog");
    node.setAttribute("aria-modal", "true");
    $("scrim").classList.remove("hidden");
    drawer = { node, release: AV.layer(node, closeDrawer) };
    markDrawers();
    const target = node.querySelector('#nav [aria-current="true"]') || node.querySelector('[aria-current="true"]') || node.querySelector("[data-drawer-close]");
    const focus = () => { if (drawer && drawer.node === node) target.focus({ preventScroll: true }); };
    focus();
    // The drawer becomes focusable on its first frame of sliding in.
    if (!node.contains(document.activeElement)) requestAnimationFrame(() => requestAnimationFrame(focus));
  }

  function wireDrawers() {
    $("btn-sidebar").addEventListener("click", () => openDrawer("sidebar"));
    $("scrim").addEventListener("click", closeDrawer);
    document.querySelectorAll("[data-drawer-close]").forEach((b) => b.addEventListener("click", closeDrawer));
    Object.entries(DOCKED).forEach(([id, query]) => query.addEventListener("change", () => {
      $(id).classList.remove("drawer-anim");
      if (query.matches && drawer && drawer.node.id === id) closeDrawer();
    }));
  }

  function renderBanners() {
    const r = AV.state.net;
    const banner = (cls, ...children) => E("div", { class: "banner " + cls }, children);
    const text = (...children) => E("div", { class: "min-w-0 flex-1 basis-56" }, children);
    const u = AV.state.update;
    list("banners")([
      // The connection takes a moment after opening: that is not an outage worth a red banner.
      !r.connected && performance.now() > CONNECT_GRACE_MS && ["offline", "", () => banner("error", AV.icon("alert"),
        text(E("b", {}, "Sem conexão com o servidor. "), "Tentando de novo. As mensagens ficam no servidor e aparecem assim que a conexão voltar."),
        E("button", { class: "btn", onclick: () => AV.openSettings("network") }, "Ver rede"))],
      linkDown && ["link", "", () => banner("", AV.icon("refresh"), text("Reconectando ao aplicativo…"))],
      AV.social.motd(),
      ...callsElsewhere().map(([room, members]) => {
        const sentence = members.map((id) => nameOf(id, room)).join(", ") + (members.length > 1 ? " estão" : " está") + " em chamada em " + roomName(room) + ".";
        return ["call:" + room, sentence, () => banner("info", AV.icon("phone"), text(sentence),
          E("button", { class: "btn", onclick: () => selectChat(chatOfRoom(room)) }, "Ver"),
          E("button", { class: "btn btn-primary", onclick: () => startCall(chatOfRoom(room)) }, "Entrar"))];
      }),
      u.state === "rolledback" && ["rolledback", u.message, () => banner("error", AV.icon("alert"), text(u.message))],
    ]);
  }

  function roomName(room) {
    if (room.startsWith("dm:")) return "uma conversa privada";
    if (isChannel(room)) return AV.spaces.chatLabel(room);
    const group = groupOf(room);
    return group ? group.name : "um grupo";
  }

  // A voice channel is not a call to announce: who is inside shows in its server's list.
  function callsElsewhere() {
    return Object.entries(AV.state.calls).filter(([room, members]) => members.length > 0 && !members.includes(me().id)
      && !isChannel(room) && room !== roomOf(AV.chat) && !(AV.state.incoming || []).some((c) => c.room === room));
  }

  /* ---- latency ---- */

  function peerPing(id) {
    const stats = AV.rtc.peerStats(id);
    if (stats && stats.rtt !== null && performance.now() - stats.at < CALL_RTT_STALE_MS && AV.rtc.connectionState(id) === "connected") return stats.rtt;
    const fresh = AV.latency && Date.now() - AV.latency.at < LATENCY_STALE_MS;
    const value = fresh ? AV.latency.peers[id] : undefined;
    return value === undefined || value < 0 ? null : value;
  }

  function networkPing() {
    if (!AV.state.net.connected) return { ms: null, text: "Sem rede", title: "Sem conexão com o servidor, não há como medir a latência." };
    const room = AV.rtc.room;
    const ids = room ? (AV.state.calls[room] || []).filter((id) => id !== me().id) : AV.state.peers.filter((p) => p.online).map((p) => p.id);
    if (!ids.length) return { ms: null, text: "—", title: "Ninguém conectado para medir a latência." };
    const samples = ids.map(peerPing).filter((v) => v !== null).sort((a, b) => a - b);
    if (!samples.length) return { ms: null, text: "Sem medição", title: "A latência não pôde ser medida agora. A conexão pode estar instável." };
    const ms = samples[Math.floor(samples.length / 2)];
    return { ms, text: ms + " ms", title: "Latência " + AV.pingWord(ms) + ": " + ms + " ms até " + (room ? "a chamada" : "a rede") + ". Clique para ver por pessoa." };
  }

  /* In a call on a phone the controls need the whole bar; the latency stays in the participants list. */
  function pingEntry(inCall) {
    return ["ping", String(inCall), () => E("button", { class: "ping-chip max-sm:[&_.mono]:hidden" + (inCall ? " max-sm:!hidden" : ""), onclick: latencyDialog })];
  }

  /* Says your screen is on air, how it leaves and how many are watching; your own picture only shows when you open the preview. */
  function shareEntry() {
    if (!AV.rtc.localShare) return null;
    return ["share", "", () => E("button", { class: "chip min-w-0 text-danger max-sm:hidden", "data-share": true, title: "Sua tela está sendo transmitida. Clique para ver quem assiste.", onclick: () => viewersDialog(me().id) },
      AV.icon("eye", "ic-sm"), E("span", {}), E("span", { class: "hidden truncate lg:inline" }))];
  }

  function paintLive() {
    const bar = $("bottombar");
    const chip = bar.querySelector(".ping-chip");
    if (chip) {
      const ping = networkPing();
      const signature = ping.ms + "|" + ping.title;
      if (chip.dataset.signature !== signature) {
        chip.dataset.signature = signature;
        chip.title = ping.title;
        chip.setAttribute("aria-label", ping.title);
        AV.fill(chip, AV.pingBadge(ping.ms, ping.text));
      }
    }
    const share = bar.querySelector("[data-share]");
    if (!share) return;
    const info = AV.rtc.shareInfo();
    const watching = AV.rtc.viewers().length;
    const mbps = info && info.totalKbps ? " · " + bitrate(info.totalKbps) : "";
    write(share.children[1], String(watching));
    write(share.children[2], "· Transmitindo" + (info ? " · " + info.width + "×" + info.height + " · " + info.fps + " FPS" + mbps : ""));
    attribute(share, "aria-label", "Transmitindo para " + AV.plural(watching, "pessoa", "pessoas") + ". Ver quem assiste");
  }

  function pingSlot(id) {
    const ms = peerPing(id);
    return E("span", { dataset: { pingPeer: id, ms: String(ms) } }, AV.pingBadge(ms));
  }

  function renderPing() {
    if (!AV.state) return;
    renderBottom();
    document.querySelectorAll("[data-ping-peer]").forEach((node) => {
      const ms = peerPing(node.dataset.pingPeer);
      if (node.dataset.ms === String(ms)) return;
      node.dataset.ms = String(ms);
      AV.fill(node, AV.pingBadge(ms));
    });
  }

  function latencyDialog() {
    const online = AV.state.peers.filter((p) => p.online);
    AV.modal("Qualidade da conexão", (body) => {
      body.append(E("p", { class: "mb-3 text-sm text-muted" }, "O ping é o tempo de ida e volta até cada pessoa. Até 100 ms é bom, até 200 ms é intermediário e acima disso a conversa começa a atrasar."));
      if (!online.length) body.append(E("p", { class: "text-muted" }, "Ninguém conectado para medir a latência."));
      online.forEach((p) => body.append(E("div", { class: "row !flex-nowrap" },
        E("div", { class: "flex min-w-0 items-center gap-3" }, AV.avatar(p.id, p.name, "avatar-sm", p.online), E("span", { class: "truncate font-semibold" }, p.name)),
        pingSlot(p.id))));
    }, [{ label: "Fechar", run: (close) => close() }]);
  }

  /* ---- incoming calls ---- */

  function incomingCard(call) {
    const where = call.room.startsWith("dm:") ? "Chamada privada" : "Chamada em " + roomName(call.room);
    return E("div", { class: "incoming", role: "alertdialog", "aria-label": call.callerName + " está chamando você" },
      E("div", { class: "flex min-w-0 items-center gap-4" },
        E("div", { class: "incoming-avatar" }, AV.avatar(call.callerId, call.callerName, "avatar-lg")),
        E("div", { class: "min-w-0 flex-1" },
          E("div", { class: "text-xs font-bold uppercase tracking-wider text-ok" }, "Chamada recebida"),
          E("div", { class: "truncate text-lg font-bold" }, call.callerName),
          E("div", { class: "truncate text-sm text-muted" }, where))),
      E("div", { class: "mt-4 grid grid-cols-2 gap-2" },
        E("button", { class: "btn btn-answer", onclick: () => answerCall(call) }, AV.icon("phone", "ic-sm"), "Atender"),
        E("button", { class: "btn btn-danger", onclick: () => declineCall(call) }, AV.icon("phone-off", "ic-sm"), "Recusar")));
  }

  function syncRingtone() {
    if ((AV.state.incoming || []).length) AV.ringtone.start(AV.rtc.room ? "waiting" : "incoming");
    else if (AV.rtc.calling) AV.ringtone.start("outgoing");
    else AV.ringtone.stop();
  }

  function renderIncoming() {
    const calls = AV.state.incoming || [];
    const key = calls.map((c) => c.room + "|" + c.callerName).join(",");
    if (key !== incomingKey) {
      // Rebuilding the card restarts its pulse, so it only happens when the list of calls really changes.
      incomingKey = key;
      AV.fill($("incoming"), ...calls.map(incomingCard));
      renderBanners();
    }
    syncRingtone();
  }

  function dropIncoming(call) {
    AV.state.incoming = (AV.state.incoming || []).filter((c) => c.room !== call.room);
    renderIncoming();
  }

  async function answerCall(call) {
    dropIncoming(call);
    await startCall(chatOfRoom(call.room));
  }

  function declineCall(call) {
    dropIncoming(call);
    AV.api("POST", "/api/call/decline", { room: call.room }).catch(AV.fail);
  }

  function onCallAction({ action, room }) {
    const call = (AV.state.incoming || []).find((c) => c.room === room);
    if (!call) return;
    if (action === "answer") answerCall(call);
    else declineCall(call);
  }

  function renderBottom() {
    const rtc = AV.rtc;
    const inCall = !!rtc.room;
    const connected = AV.state.net.connected;
    const tool = (key, signature, icon, title, onclick, cls, disabled) => [key, signature, () => E("button", { class: "btn btn-icon flex-none " + (cls || ""), title, "aria-label": title, onclick, disabled: disabled || false }, AV.icon(icon))];
    list("bottombar")([
      meEntry(connected),
      ["spacer", "", () => E("div", { class: "flex-1" })],
      shareEntry(),
      pingEntry(inCall),
      tool("mic", String(rtc.muted), rtc.muted ? "mic-off" : "mic", rtc.muted ? "Ativar microfone" : "Silenciar microfone", () => rtc.toggleMute(), rtc.muted ? "btn-off" : ""),
      tool("deafen", String(rtc.deafened), rtc.deafened ? "headphones-off" : "headphones", rtc.deafened ? "Ativar áudio" : "Silenciar áudio", () => rtc.toggleDeafen(), rtc.deafened ? "btn-off" : ""),
      tool("screen", !!rtc.localShare + "|" + inCall, "screen", rtc.localShare ? "Parar compartilhamento" : "Compartilhar tela", shareToggle, rtc.localShare ? "btn-live" : "", !inCall),
      tool("camera", rtc.cameraOn() + "|" + inCall, "camera", rtc.cameraOn() ? "Desligar câmera" : "Ligar câmera", cameraToggle, rtc.cameraOn() ? "btn-live" : "", !inCall),
      inCall && ["leave", "", () => E("button", { class: "btn btn-danger flex-none max-sm:w-11 max-sm:px-0", title: "Desligar", "aria-label": "Desligar", onclick: () => rtc.leave() }, AV.icon("phone-off", "ic-sm"), E("span", { class: "hidden sm:inline" }, "Desligar"))],
      tool("settings", "", "settings", "Configurações", () => AV.openSettings("audio"), "max-md:hidden"),
    ]);
    paintLive();
  }

  /* ---- you, at the left of the bar: status with a newer server, the profile editor otherwise ---- */

  function meEntry(connected) {
    const own = me();
    const state = status();
    const detail = !connected ? "Sem conexão" : modern() ? AV.people.statusText(own.id) || AV.people.statusLabel(state) : "Conectado";
    const label = modern() ? "Status e perfil de " + own.name : "Editar perfil de " + own.name;
    return ["me", [own.name, AV.avatarVersion(own.id), connected, state, detail, modern()].join("|"), () => {
      const card = E("button", { class: "me-card min-w-0 flex-none sm:flex-initial", title: modern() ? "Status e perfil" : "Editar perfil", "aria-label": label, "aria-haspopup": modern() ? "menu" : "dialog",
        onclick: () => {
          if (!modern()) { AV.openProfile(); return; }
          const r = card.getBoundingClientRect();
          AV.openStatusMenu(r.left, r.top - 4);
        } });
      card.append(AV.avatar(own.id, own.name, "", connected && state !== "invisible", card),
        E("div", { class: "hidden min-w-0 max-w-56 text-left sm:block" }, E("div", { class: "truncate font-semibold" }, own.name),
          E("div", { class: "flex items-center gap-2 text-xs text-muted" }, modern() && connected ? AV.people.dot(state) : E("span", { class: "dot " + (connected ? "dot-on" : "dot-off") }), E("span", { class: "truncate" }, detail))),
        E("span", { class: "me-card-edit max-lg:hidden", "aria-hidden": "true" }, AV.icon("edit", "ic-sm")));
      return card;
    }];
  }

  /* Off at once; on only after the preview, where the person sees the picture and confirms. */
  function cameraToggle() {
    if (AV.rtc.cameraOn()) AV.rtc.stopCamera();
    else AV.camera.dialog();
  }

  async function shareToggle() {
    try {
      if (AV.rtc.localShare) { AV.rtc.stopShare(); return; }
      const source = await pickShareSource(AV.rtc.shareSources());
      if (source && AV.rtc.room && !AV.rtc.localShare) await AV.rtc.startShare(source.id, source.window);
    } catch (e) {
      // The first capture of a session often fails while this window is not in front; saying so is the whole fix.
      AV.toast(e && (e.name === "AbortError" || e.name === "NotAllowedError")
        ? "Não consegui capturar a tela. Traga a janela do Angatu Voice para a frente e tente de novo."
        : "Não foi possível compartilhar a tela.", "error");
    }
  }

  /* As in Discord: the whole screen, or one app or game on its own. Previews load a few at a time, since each one is a
     short capture of its own. */
  function pickShareSource(screens) {
    return new Promise((resolve) => {
      let chosen = null;
      let tab = "screens";
      let windows = null;
      const grid = E("div", { class: "share-grid" });
      const queue = [];
      let running = 0;
      const pump = () => {
        while (running < 2 && queue.length) {
          const [source, preview] = queue.shift();
          running++;
          AV.rtc.previewSource(source.id)
            .then((url) => AV.fill(preview, E("img", { src: url, alt: "Prévia de " + source.label, decoding: "async" })))
            .catch(() => AV.fill(preview, AV.icon(source.window ? "panel" : "screen")))
            .finally(() => { running--; pump(); });
        }
      };
      let done = null;
      const card = (source) => {
        const preview = E("div", { class: "share-preview" }, E("span", { class: "text-xs text-muted" }, "Carregando prévia…"));
        queue.push([source, preview]);
        return E("button", { class: "share-source", title: source.label, onclick: () => { chosen = source; done(); } },
          preview, E("span", { class: "truncate font-semibold" }, source.label), source.app && E("small", { class: "truncate text-muted" }, source.app));
      };
      const draw = async () => {
        queue.length = 0;
        tabs.querySelectorAll("button").forEach((b) => b.setAttribute("aria-selected", String(b.dataset.tab === tab)));
        if (tab === "screens") {
          AV.fill(grid, screens.map(card));
        } else {
          AV.fill(grid, E("div", { class: "col-span-full py-6 text-center text-sm text-muted" }, "Procurando janelas abertas…"));
          try {
            windows = await AV.rtc.shareWindows();
          } catch (e) {
            windows = [];
          }
          if (tab !== "apps") return;
          AV.fill(grid, windows.length ? windows.map(card)
            : E("div", { class: "col-span-full py-6 text-center text-sm text-muted" }, "Nenhuma janela aberta para compartilhar. Abra o aplicativo ou o jogo, deixe a janela visível e clique em Atualizar."));
        }
        pump();
      };
      const tabs = E("div", { class: "share-tabs", role: "tablist" },
        E("button", { class: "tab", role: "tab", dataset: { tab: "screens" }, onclick: () => { tab = "screens"; draw(); } }, AV.icon("screen", "ic-sm"), "Tela inteira"),
        E("button", { class: "tab", role: "tab", dataset: { tab: "apps" }, onclick: () => { tab = "apps"; draw(); } }, AV.icon("panel", "ic-sm"), "Aplicativo ou jogo"),
        E("button", { class: "btn btn-ghost btn-sm ml-auto", onclick: () => draw() }, AV.icon("refresh", "ic-sm"), "Atualizar"));
      AV.modal("O que você quer transmitir?", (body, close) => {
        done = close;
        body.dataset.wide = "1";
        body.append(tabs, E("p", { class: "mb-3 text-xs text-muted" }, "Num aplicativo ou jogo, só a janela dele aparece, e com o áudio do sistema ligado vai só o som dele. Janelas minimizadas não aparecem na lista."), grid);
        draw();
      }, [{ label: "Cancelar", run: (close) => close() }], () => { queue.length = 0; resolve(chosen); });
    });
  }

  /* Full-screen video: controls appear on mouse movement and hide after a short pause, so only the picture stays. */
  const HUD_IDLE_MS = 2200;
  let hudTimer = 0;
  function showHud(tile) {
    tile.classList.add("hud");
    clearTimeout(hudTimer);
    hudTimer = setTimeout(() => { if (tile.querySelector(".tile-video-header:hover")) showHud(tile); else tile.classList.remove("hud"); }, HUD_IDLE_MS);
  }
  /* Only a real move counts: Chromium sends a still "mousemove" when the controls fade, which would bring them back forever. */
  let lastPointer = "";
  function wakeHud(e) {
    if (!activeFullscreenTile) return;
    const at = e.screenX + "," + e.screenY;
    if (e.type === "mousemove" && at === lastPointer) return;
    lastPointer = at;
    const tile = document.querySelector(".tile-video.fullscreen");
    if (tile) showHud(tile);
  }
  document.addEventListener("mousemove", wakeHud, { passive: true });
  // A finger has no hover: a tap on the picture brings the controls back.
  document.addEventListener("pointerdown", wakeHud, { passive: true });
  document.addEventListener("mouseleave", () => { const tile = document.querySelector(".tile-video.fullscreen.hud"); if (tile) tile.classList.remove("hud"); });

  function toggleFullscreen(tileKey) {
    if (activeFullscreenTile === tileKey) {
      activeFullscreenTile = null;
      if (document.fullscreenElement) {
        document.exitFullscreen().catch(() => {});
      }
    } else {
      activeFullscreenTile = tileKey;
      if (!document.fullscreenElement) {
        document.documentElement.requestFullscreen?.().catch(() => {});
      }
    }
    renderCall();
  }

  function buildCallView(room) {
    const bar = E("div", { class: "stage-bar" });
    const status = E("div", { class: "call-status hidden", role: "status" });
    const offers = E("div", { class: "share-offers hidden" });
    // In a narrow panel (a phone, or the side layout) the pictures stack in one column, the chosen one first and large;
    // the grid takes the columns fitGrid() picks.
    const stage = E("div", { class: "stage hidden @max-[640px]:[&:not(.grid-view)]:auto-rows-[110px] @max-[640px]:[&:not(.grid-view)]:grid-cols-1 @max-[640px]:[&:not(.grid-view)]:grid-rows-[100%] @max-[640px]:overflow-y-auto" });
    // On a short screen the pictures need the height more than the list of people does.
    const people = E("div", { class: "people" });
    const root = E("div", { class: "call-view @container" }, bar, status, offers, stage, people);
    gridSize.observe(stage);
    return { room, root, bar: AV.keyed(bar), status, offers, offerList: AV.keyed(offers), stage, people, videos: new Map(), tiles: new Map(), focus: null, grid: false, gridShape: "", mode: "panel" };
  }

  /* The columns that give each picture, at 16:9, the largest size in the room there is. */
  function fitGrid() {
    if (!callView || !callView.grid) return;
    const { stage } = callView;
    const count = callView.videos.size;
    const { clientWidth: width, clientHeight: height } = stage;
    let columns = 1;
    let widest = 0;
    for (let n = 1; n <= count; n++) {
      const shown = Math.min(width / n, (height / Math.ceil(count / n)) * 16 / 9);
      if (shown > widest) { widest = shown; columns = n; }
    }
    stage.style.setProperty("--av-cols", String(columns));
  }
  const gridSize = new ResizeObserver(() => fitGrid());

  function iconButton(onclick) {
    return E("button", { class: "btn btn-ghost btn-icon !h-7 !w-7", onclick: (e) => { e.stopPropagation(); onclick(); } });
  }

  function setIconButton(button, icon, label, on) {
    if (button.dataset.icon !== icon) {
      AV.fill(button, AV.icon(icon, "ic-sm"));
      button.dataset.icon = icon;
    }
    attribute(button, "title", label);
    attribute(button, "aria-label", label);
    button.classList.toggle("btn-off", !!on);
  }

  function setVideoStream(view, stream) {
    if (view.video.srcObject === stream) return;
    view.video.srcObject = stream;
    view.root.classList.toggle("waiting", !!stream);
  }

  /* A camera picture scrolled out of sight stops playing, and after a moment stops being sent here. */
  const sightViews = new WeakMap();
  const cameraSight = new IntersectionObserver((entries) => {
    entries.forEach((entry) => {
      const view = sightViews.get(entry.target);
      if (view) view.onScreen = entry.isIntersecting;
    });
    AV.frame("playback", syncPlayback);
  });

  /* Video nodes are created once and only ever updated: rebuilding them on every state change is what made the picture blink. */
  function videoTile(tile) {
    let view = callView.videos.get(tile.key);
    if (view) {
      setVideoStream(view, tile.stream);
      return view;
    }
    const camera = tile.kind === "camera";
    // Every sound goes through Web Audio, where mute and volume apply; audio from this element would play on top of it.
    const video = E("video", { autoplay: true, playsinline: true, muted: true, "aria-label": tileName(tile) });
    video.muted = true;
    const title = E("div", { class: "tile-name truncate" });
    const info = E("span", { class: "mono min-w-0 truncate text-muted @max-[640px]:hidden" });
    const actions = E("div", { class: "flex flex-none items-center gap-1" });
    const view0 = { kind: tile.kind, id: tile.id, local: tile.local, video, title, info, actions, onScreen: true };
    if (!camera) view0.viewers = E("button", { class: "tile-viewers", onclick: (e) => { e.stopPropagation(); viewersDialog(tile.id); } });
    if (camera) {
      if (tile.local) {
        view0.swap = iconButton(() => AV.camera.dialog());
        view0.preview = iconButton(() => AV.rtc.toggleCameraSelfView());
        view0.stop = iconButton(() => AV.rtc.stopCamera());
        actions.append(view0.swap, view0.preview, view0.stop);
      }
    } else if (tile.local) {
      view0.preview = iconButton(() => AV.rtc.toggleSelfPreview());
      view0.stop = iconButton(() => AV.rtc.stopShare());
      actions.append(view0.preview, view0.stop);
    } else {
      view0.sound = iconButton(() => AV.rtc.toggleShareMute(tile.id));
      view0.level = E("span", { class: "mono w-9 text-right text-xs text-muted" });
      view0.volume = E("input", { type: "range", min: 0, max: 100, class: "w-24", value: AV.rtc.shareVolume(tile.id),
        "aria-label": "Volume da transmissão",
        onclick: (e) => e.stopPropagation(), ondblclick: (e) => e.stopPropagation(),
        oninput: (e) => { AV.rtc.setShareVolume(tile.id, Number(e.target.value)); view0.level.textContent = e.target.value + "%"; } });
      // The slider only opens over the speaker icon, on a solid card, so it never sits half-visible over the picture.
      const volumeGroup = E("div", { class: "tile-volume" }, view0.sound,
        E("div", { class: "tile-volume-pop" }, E("div", { class: "tile-volume-card" }, view0.volume, view0.level)));
      view0.close = iconButton(() => AV.rtc.watch(tile.id, false));
      actions.append(volumeGroup, view0.close);
    }
    view0.expand = iconButton(() => toggleFullscreen(tile.key));
    actions.append(view0.expand);
    const header = E("div", { class: "tile-video-header" },
      E("div", { class: "flex min-w-0 items-center gap-2" }, !camera && E("span", { class: "live-badge @max-[640px]:hidden" }, "Ao vivo"), title, info, view0.viewers), actions);
    view0.cover = E("div", { class: "tile-cover" });
    view0.loading = E("div", { class: "tile-loading", role: "status" }, camera ? "Abrindo a câmera…" : "Carregando transmissão…");
    // The name stays on a camera picture, so people are told apart without pointing at anyone.
    view0.label = camera && E("div", { class: "tile-label", "aria-hidden": "true" });
    const shape = "@max-[640px]:col-auto @max-[640px]:row-auto @max-[640px]:[&.focused]:-order-1 in-[.minimized]:[@media(max-height:480px)]:!h-14 in-[.minimized]:[@media(max-height:480px)]:!w-24";
    const kind = camera ? (tile.local ? "tile-camera tile-self " : "tile-camera ") : "";
    // data-peer lets the speaking light reach the camera picture as it does the person.
    const root = E("div", { class: "tile tile-video " + kind + shape, dataset: camera ? { tile: tile.key, peer: tile.id } : { tile: tile.key }, tabindex: 0,
      onclick: () => chooseTile(tile.key),
      onkeydown: (e) => { if (e.target === root && (e.key === "Enter" || e.key === " ")) { e.preventDefault(); chooseTile(tile.key); } },
      ondblclick: () => { if (view0.video.srcObject) toggleFullscreen(tile.key); } }, header, video, view0.loading, view0.cover, view0.label);
    // In a window of its own the picture leaves the column to the conversation, and comes back when that window closes.
    video.addEventListener("enterpictureinpicture", () => { stageMinimised = true; renderCall(); });
    video.addEventListener("leavepictureinpicture", () => { stageMinimised = false; redraw("call"); });
    view = { root, ...view0 };
    const shown = () => { if (video.videoWidth) root.classList.remove("waiting"); };
    video.addEventListener("resize", shown);
    video.addEventListener("playing", shown);
    setVideoStream(view, tile.stream);
    callView.videos.set(tile.key, view);
    callView.stage.append(root);
    if (camera) {
      sightViews.set(root, view);
      cameraSight.observe(root);
    }
    return view;
  }

  /* A click chooses the picture: it also brings back a minimised stage and leaves the grid for a close look. Without
     room to stack, the close look is full screen. */
  function chooseTile(key) {
    focusedTile = key;
    if (AV.stage.cramped() && !activeFullscreenTile) { toggleFullscreen(key); return; }
    if (stageMinimised) stageMinimised = false;
    else gridChoice = false;
    renderCall();
  }

  function coverFor(tile) {
    const name = nameOf(tile.id);
    const button = (cls, icon, label, run) => E("button", { class: "btn " + cls, onclick: (e) => { e.stopPropagation(); run(); } }, AV.icon(icon, "ic-sm"), label);
    const title = (text) => E("div", { class: "tile-cover-title font-semibold" }, text);
    if (tile.kind === "camera") {
      if (!tile.local) return [AV.avatar(tile.id, name, "avatar-lg"), title("Abrindo a câmera de " + name + "…")];
      return [AV.avatar(tile.id, name, "avatar-lg"), title("Sua câmera está ligada"),
        E("div", { class: "tile-cover-note text-sm text-muted" }, "Os outros veem você. Só a sua imagem está oculta aqui."),
        E("div", { class: "tile-cover-actions" },
          button("", "eye", "Mostrar minha imagem", () => AV.rtc.toggleCameraSelfView()),
          button("btn-danger", "camera-off", "Desligar câmera", () => AV.rtc.stopCamera()))];
    }
    if (tile.local) {
      return [AV.avatar(tile.id, name, "avatar-lg"), title("Você está transmitindo"),
        E("div", { class: "tile-cover-note text-sm text-muted" }, "A prévia fica desligada para poupar o computador."),
        E("div", { class: "tile-cover-actions" },
          button("", "eye", "Ver minha transmissão", () => AV.rtc.toggleSelfPreview()),
          button("btn-danger", "x", "Parar transmissão", () => AV.rtc.stopShare()))];
    }
    return [AV.avatar(tile.id, name, "avatar-lg"), title(name + " está transmitindo"),
      button("btn-primary", "eye", "Assistir transmissão", () => { focusedTile = tile.key; AV.rtc.watch(tile.id, true); })];
  }

  function viewersDialog(id) {
    const ids = AV.rtc.shareViewers(id);
    const title = id === me().id ? "Quem está assistindo você" : "Assistindo " + nameOf(id);
    AV.modal(title, (body) => {
      if (!ids.length) body.append(E("p", { class: "text-muted" }, "Ninguém está assistindo esta transmissão agora."));
      ids.forEach((v) => body.append(E("div", { class: "flex items-center gap-3 py-2" }, AV.avatar(v, nameOf(v), "avatar-sm"),
        E("span", { class: "truncate font-semibold" }, v === me().id ? "Você" : nameOf(v)))));
    }, [{ label: "Fechar", run: (close) => close() }]);
  }

  function fillViewers(node, id) {
    const ids = AV.rtc.shareViewers(id);
    const names = ids.map((v) => (v === me().id ? "Você" : nameOf(v)));
    const key = ids.join(",") + "|" + names.join(",");
    if (node.dataset.key === key) return;
    node.dataset.key = key;
    const label = ids.length ? (ids.length === 1 ? "1 pessoa assistindo: " : ids.length + " pessoas assistindo: ") + names.join(", ") : "Ninguém assistindo";
    node.title = label;
    node.setAttribute("aria-label", label);
    AV.fill(node, AV.icon("eye", "ic-sm"), E("span", { class: "mono" }, String(ids.length)),
      E("span", { class: "tile-viewer-faces @max-[640px]:hidden" }, ids.slice(0, 3).map((v) => AV.avatar(v, nameOf(v), "avatar-xs"))));
  }

  const bitrate = (kbps) => (kbps >= 1000 ? (kbps / 1000).toLocaleString("pt-BR", { maximumFractionDigits: 1 }) + " Mbps" : kbps ? kbps + " kbps" : "");
  const pictureLine = (...parts) => parts.filter(Boolean).join(" · ");

  function videoInfo(tile) {
    if (!tile.stream) return "";
    if (tile.kind === "camera") {
      const info = AV.rtc.cameraInfo(tile.id);
      return info && info.height ? pictureLine(info.width + "×" + info.height, info.fps + " FPS", bitrate(info.kbps)) : "";
    }
    if (tile.local) {
      const info = AV.rtc.shareInfo();
      return info ? pictureLine(info.width + "×" + info.height, info.fps + " FPS", bitrate(info.kbps), info.codec) : "";
    }
    const data = AV.rtc.peerStats(tile.id);
    return data && data.inHeight ? pictureLine(data.inWidth + "×" + data.inHeight, data.inFps + " FPS", bitrate(data.inKbps), data.codec) : "";
  }

  /* A screen being shown comes first; otherwise the first picture with something to show. */
  const pickFocus = (tiles) => (tiles.find((t) => t.kind === "screen" && t.stream) || tiles.find((t) => t.stream) || tiles[0] || {}).key || null;

  function syncVideos(tiles) {
    const keys = new Set(tiles.map((t) => t.key));
    callView.videos.forEach((view, key) => {
      if (keys.has(key)) return;
      if (document.pictureInPictureElement === view.video) document.exitPictureInPicture().catch(() => {});
      cameraSight.unobserve(view.root);
      view.video.srcObject = null;
      view.root.remove();
      callView.videos.delete(key);
      if (activeFullscreenTile === key) {
        activeFullscreenTile = null;
        if (document.fullscreenElement) document.exitFullscreen().catch(() => {});
      }
    });
    tiles.forEach((tile) => {
      const view = videoTile(tile);
      if (!tile.stream && activeFullscreenTile === tile.key) {
        activeFullscreenTile = null;
        if (document.fullscreenElement) document.exitFullscreen().catch(() => {});
      }
      const full = activeFullscreenTile === tile.key;
      const open = !!tile.stream;
      view.root.classList.toggle("focused", tile.key === callView.focus);
      // Only entering full screen shows the controls; every later redraw (the FPS line updates each second) must not.
      const entering = full && !view.root.classList.contains("fullscreen");
      view.root.classList.toggle("fullscreen", full);
      if (entering) showHud(view.root);
      view.root.classList.toggle("closed", !open);
      write(view.title, tileName(tile));
      write(view.info, videoInfo(tile));
      if (view.viewers) fillViewers(view.viewers, tile.id);
      if (view.label) {
        write(view.label, tile.local ? "Você" : nameOf(tile.id));
        view.root.classList.toggle("speaking", !!AV.rtc.speaking[tile.id]);
      }
      const coverKey = open ? "" : (tile.local ? "self" : "peer") + "|" + nameOf(tile.id) + "|" + AV.avatarVersion(tile.id);
      if (view.coverKey !== coverKey) { view.coverKey = coverKey; AV.fill(view.cover, open ? [] : coverFor(tile)); }
      view.expand.classList.toggle("hidden", !open);
      if (tile.kind === "camera") {
        if (tile.local) {
          setIconButton(view.swap, "refresh", "Trocar de câmera", false);
          setIconButton(view.preview, AV.rtc.cameraSelfView ? "eye-off" : "eye", AV.rtc.cameraSelfView ? "Ocultar minha imagem" : "Mostrar minha imagem", false);
          setIconButton(view.stop, "camera-off", "Desligar câmera", true);
        }
      } else if (tile.local) {
        setIconButton(view.preview, AV.rtc.selfPreview ? "eye-off" : "eye", AV.rtc.selfPreview ? "Ocultar minha transmissão" : "Ver minha transmissão", false);
        setIconButton(view.stop, "x", "Parar transmissão", true);
      } else {
        const muted = AV.rtc.isShareMuted(tile.id);
        if (document.activeElement !== view.volume) view.volume.value = AV.rtc.shareVolume(tile.id);
        write(view.level, view.volume.value + "%");
        setIconButton(view.sound, muted ? "volume-x" : "volume", muted ? "Reativar som da transmissão" : "Silenciar som da transmissão", muted);
        view.close.classList.toggle("hidden", !open);
        setIconButton(view.close, "eye-off", "Fechar transmissão", false);
      }
      setIconButton(view.expand, full ? "minimize" : "maximize", full ? "Sair da tela cheia (Esc)" : "Abrir em tela cheia", false);
    });
    callView.stage.classList.toggle("single", tiles.length === 1);
    // The side rail splits its height among the other pictures, two rows at least.
    callView.stage.style.setProperty("--av-rail", String(Math.max(2, tiles.length - 1)));
    callView.stage.classList.toggle("grid-view", callView.grid);
    // The size changes reach fitGrid() by themselves; here only a change of how many pictures there are.
    const shape = callView.grid + "|" + tiles.length;
    if (shape !== callView.gridShape) { callView.gridShape = shape; fitGrid(); }
  }

  /* Writing the same text again would still count as a change to the page: only what differs is touched. */
  function write(node, text) {
    if (node.textContent !== text) node.textContent = text;
  }

  function attribute(node, name, value) {
    if (node.getAttribute(name) !== value) node.setAttribute(name, value);
  }

  function personTile(id) {
    let view = callView.tiles.get(id);
    if (view) return view;
    const avatarSlot = E("div", {});
    const name = E("div", { class: "tile-name max-w-full truncate" });
    const flags = E("div", { class: "tile-flags" });
    const root = E("div", { class: "tile person", dataset: { peer: id } }, avatarSlot, name, flags);
    view = { root, avatarSlot, name, flags, avatarKey: null, flagsKey: null };
    if (id !== me().id) {
      view.mute = E("button", { class: "btn btn-ghost btn-icon !h-8 !w-8", onclick: () => AV.rtc.togglePeerMute(id) });
      view.slider = E("input", { type: "range", min: 0, max: 200, class: "w-24 min-w-0", "aria-label": "Volume de " + nameOf(id),
        title: "Volume de " + nameOf(id), oninput: (e) => AV.rtc.setPeerVolume(id, Number(e.target.value)) });
      view.ping = pingSlot(id);
      root.append(view.ping, E("div", { class: "flex max-w-full items-center justify-center gap-1" }, view.mute, view.slider));
    }
    callView.tiles.set(id, view);
    callView.people.append(root);
    return view;
  }

  function flagIcon(icon, label, tone) {
    return E("span", { title: label, "aria-label": label, role: "img" }, AV.icon(icon, "ic-sm " + (tone || "text-danger")));
  }

  function personFlags(id, self) {
    const rtc = AV.rtc;
    if (self) {
      return [rtc.localShare && E("span", { class: "live-badge" }, "Ao vivo"), rtc.cameraOn() && flagIcon("camera", "Sua câmera está ligada", "text-ok"),
        rtc.muted && flagIcon("mic-off", "Seu microfone está silenciado"), rtc.deafened && flagIcon("headphones-off", "Seu áudio está silenciado")];
    }
    const state = rtc.peerState(id);
    const link = rtc.connectionState(id);
    return [
      state && state.muted && flagIcon("mic-off", "Microfone desligado"),
      state && state.deafened && flagIcon("headphones-off", "Áudio desligado"),
      state && state.camera && flagIcon("camera", rtc.receivesCameras() ? "Câmera ligada" : "Câmera ligada. Receber câmeras está desligado em Configurações › Vídeo.", "text-ok"),
      rtc.isSharing(id) && E("span", { class: "live-badge" }, "Ao vivo"),
      rtc.isPeerMuted(id) && E("span", { class: "chip !h-5 !px-2 text-danger" }, "Silenciado por você"),
      link !== "connected" && E("span", { class: "chip !h-5 !px-2" }, link === "failed" || link === "disconnected" ? "Reconectando…" : "Conectando…"),
    ];
  }

  function updatePerson(id) {
    const rtc = AV.rtc;
    const self = id === me().id;
    const view = personTile(id);
    const label = nameOf(id);
    const avatarKey = label + "|" + AV.avatarVersion(id);
    if (view.avatarKey !== avatarKey) {
      AV.fill(view.avatarSlot, AV.avatar(id, label, "avatar-lg"));
      view.avatarKey = avatarKey;
    }
    write(view.name, self ? "Você" : label);
    view.root.classList.toggle("speaking", !!rtc.speaking[id]);
    const state = self ? null : rtc.peerState(id);
    const flagsKey = self ? [!!rtc.localShare, rtc.cameraOn(), rtc.muted, rtc.deafened].join()
      : [state && state.muted, state && state.deafened, state && state.camera, rtc.receivesCameras(), rtc.isSharing(id), rtc.isPeerMuted(id), rtc.connectionState(id)].join();
    if (view.flagsKey !== flagsKey) {
      view.flagsKey = flagsKey;
      AV.fill(view.flags, ...personFlags(id, self).filter(Boolean));
    }
    if (!self) {
      const muted = rtc.isPeerMuted(id);
      view.root.classList.toggle("muted-local", muted);
      setIconButton(view.mute, muted ? "volume-x" : "volume", muted ? "Reativar o áudio de " + label : "Silenciar " + label + " só para você", muted);
      attribute(view.mute, "aria-pressed", String(muted));
      if (view.slider.disabled !== muted) view.slider.disabled = muted;
      if (document.activeElement !== view.slider) view.slider.value = rtc.peerVolume(id);
    }
  }

  function syncPeople(ids) {
    const wanted = new Set(ids);
    callView.tiles.forEach((view, id) => {
      if (!wanted.has(id)) { view.root.remove(); callView.tiles.delete(id); }
    });
    ids.forEach(updatePerson);
  }

  function renderCallStatus() {
    const calling = AV.rtc.calling;
    callView.status.classList.toggle("hidden", !calling);
    const peer = calling && isDm(callView.room) ? peerOf(chatOfRoom(callView.room).slice(3)) : null;
    const sentence = !calling ? "" : peer ? "Chamando " + peer.name + "…" : "Chamando os participantes…";
    if (callView.status.textContent !== sentence) AV.fill(callView.status, calling && AV.icon("phone", "ic-sm"), sentence);
  }

  const tileName = (tile) => (tile.kind === "camera" ? (tile.local ? "Sua câmera" : "Câmera de " + nameOf(tile.id))
    : tile.local ? "Sua tela" : "Tela de " + nameOf(tile.id));

  /* A screen nobody opened, or your own hidden picture, takes a line, not the conversation's height. */
  function offerEntry(tile) {
    const name = nameOf(tile.id);
    const waiting = tile.kind === "screen" && !tile.local && AV.rtc.watching.has(tile.id);
    return ["offer:" + tile.key, [name, AV.avatarVersion(tile.id), waiting].join("|"), () => {
      const action = (cls, icon, label, run) => E("button", { class: "btn btn-sm " + cls, onclick: run }, AV.icon(icon, "ic-sm"), label);
      const actions = tile.kind === "camera"
        ? [action("", "eye", "Mostrar minha imagem", () => AV.rtc.toggleCameraSelfView()), action("btn-danger", "camera-off", "Desligar", () => AV.rtc.stopCamera())]
        : tile.local ? [action("", "eye", "Ver minha transmissão", () => AV.rtc.toggleSelfPreview()), action("btn-danger", "x", "Parar", () => AV.rtc.stopShare())]
          : waiting ? [E("span", { class: "text-xs text-muted", role: "status" }, "Abrindo…"), action("", "x", "Cancelar", () => AV.rtc.watch(tile.id, false))]
            : action("btn-primary", "eye", "Assistir", () => { focusedTile = tile.key; AV.rtc.watch(tile.id, true); });
      const text = tile.kind === "camera" ? "Sua câmera está ligada" : tile.local ? "Você está transmitindo" : name + " está transmitindo";
      return E("div", { class: "share-offer" }, AV.avatar(tile.id, name, "avatar-sm"), E("div", { class: "min-w-0 flex-1 basis-40 truncate font-semibold" }, text), actions);
    }];
  }

  /* The controls of the room the pictures take: which conversation, grid, side, own window, minimise. */
  function renderStageBar(pictures, mode) {
    const elsewhere = roomOf(AV.chat) !== callView.room;
    if (mode === "panel") { callView.bar([]); return; }
    const chosen = pictures.find((t) => t.key === callView.focus);
    const many = pictures.every((t) => t.kind === "camera") ? " câmeras" : pictures.every((t) => t.kind === "screen") ? " telas" : " vídeos";
    const title = (elsewhere ? "Chamada em " + roomName(callView.room) + " · " : "") + (callView.grid ? pictures.length + many : tileName(chosen));
    const split = mode === "split";
    const side = AV.stage.isSide();
    const view = callView.videos.get(chosen.key);
    const popped = !!view && document.pictureInPictureElement === view.video;
    // The signature carries the chosen picture: the buttons act on it.
    const tool = (key, icon, label, run, pressed) => [key, chosen.key + label + pressed, () => E("button", { class: "btn btn-ghost btn-icon btn-sm flex-none" + (pressed ? " btn-on" : ""), title: label, "aria-label": label,
      "aria-pressed": pressed === undefined ? null : String(pressed), onclick: run }, AV.icon(icon, "ic-sm"))];
    callView.bar([
      ["title", title, () => E("div", { class: "min-w-0 flex-1 basis-24 truncate text-sm font-semibold" }, title)],
      elsewhere && ["go", callView.room, () => E("button", { class: "btn btn-sm flex-none", title: "Abrir a conversa da chamada", onclick: () => selectChat(chatOfRoom(callView.room)) }, AV.icon("chat", "ic-sm"), "Abrir")],
      split && pictures.length > 1 && tool("grid", "grid", "Ver em grade", () => { gridChoice = !callView.grid; renderCall(); }, callView.grid),
      split && AV.stage.sideFits() && tool("layout", side ? "split-stack" : "split-side", side ? "Vídeo acima da conversa" : "Vídeo ao lado da conversa", () => { AV.stage.toggleLayout(); renderCall(); }),
      document.pictureInPictureEnabled && !!view && !!view.video.srcObject && tool("pip", "pip", popped ? "Trazer de volta para o aplicativo" : "Abrir em janela separada", () => popOut(view.video)),
      split ? tool("minimise", "minus", "Minimizar o vídeo", () => { stageMinimised = true; renderCall(); })
        // Without room to stack, the way to see it large is full screen.
        : AV.stage.cramped() ? !!view && !!view.video.srcObject && tool("full", "maximize", "Abrir em tela cheia", () => toggleFullscreen(chosen.key))
          : ["restore", "", () => E("button", { class: "btn btn-sm btn-primary flex-none", onclick: () => { stageMinimised = false; renderCall(); } }, AV.icon("maximize", "ic-sm"), "Mostrar")],
    ]);
  }

  async function popOut(video) {
    try {
      if (document.pictureInPictureElement === video) await document.exitPictureInPicture();
      else await video.requestPictureInPicture();
    } catch (e) {
      console.warn("picture in picture refused", e);
      AV.toast("Não foi possível abrir o vídeo em janela separada neste computador.", "error");
    }
  }

  /* A picture nobody can see is not painted. Pausing the element changes nothing that is heard (all sound goes through
     Web Audio) and a screen keeps arriving, so it resumes at once; a camera nobody sees also stops being sent here. A
     window of its own keeps playing. */
  function syncPlayback() {
    if (!callView) return;
    const hidden = AV.display.hidden();
    const light = AV.display.light();
    const small = callView.mode === "min";
    callView.videos.forEach((view, key) => {
      const { video } = view;
      const popped = document.pictureInPictureElement === video;
      const full = activeFullscreenTile === key;
      // Minimised, only the thumbnail plays, and not even that on a light computer. Full screen always plays.
      let seen = popped || (!hidden && (full || !(small && (light || key !== callView.focus))));
      if (view.kind === "camera") {
        seen = seen && (popped || full || view.onScreen);
        if (!view.local) AV.rtc.seeCamera(view.id, seen);
      }
      if (!video.srcObject) return;
      if (!seen) { if (!video.paused) video.pause(); } else if (video.paused) video.play().catch(() => {});
    });
  }

  /* Leaving the call: its pictures leave their own window and full screen with it. */
  function dropCallView() {
    if (!callView) return;
    if (document.pictureInPictureElement) document.exitPictureInPicture().catch(() => {});
    if (activeFullscreenTile) {
      activeFullscreenTile = null;
      if (document.fullscreenElement) document.exitFullscreen().catch(() => {});
    }
    cameraSight.disconnect();
    gridSize.disconnect();
    callView.videos.forEach(({ video }) => { video.srcObject = null; });
    callView = null;
    stageMinimised = false;
    gridChoice = null;
  }

  /* The call you are in, with its pictures. It stays while you read another conversation, so no video is built again. */
  function showCall(panel, tiles) {
    if (callView && callView.room !== AV.rtc.room) dropCallView();
    if (!callView) callView = buildCallView(AV.rtc.room);
    if (callView.root.parentNode !== panel) {
      delete panel.dataset.signature;
      AV.fill(panel, callView.root);
    }
    panel.classList.remove("hidden");
    // Another person's camera opens the stage while it is still arriving; your own only while its picture is shown.
    const live = tiles.filter((t) => t.stream || (t.kind === "camera" && !t.local));
    const open = live.length > 0;
    const screens = tiles.some((t) => t.kind === "screen" && t.stream);
    // With only cameras open, screens nobody opened wait in a line instead of taking the place of a picture.
    const pictures = !open ? [] : screens ? tiles : live;
    const offers = tiles.filter((t) => !pictures.includes(t));
    if (!open) { stageMinimised = false; gridChoice = null; }
    const mode = !open ? "panel" : stageMinimised || AV.stage.cramped() ? "min" : "split";
    callView.mode = mode;
    // The person's choice is kept while it exists, even before its picture arrives.
    if (!tiles.some((t) => t.key === focusedTile)) focusedTile = pickFocus(tiles);
    callView.focus = pictures.some((t) => t.key === focusedTile) ? focusedTile : pickFocus(pictures);
    callView.grid = pictures.length > 1 && (gridChoice === null ? !screens : gridChoice);
    renderCallStatus();
    syncVideos(pictures);
    syncPeople([...new Set([me().id, ...(AV.state.calls[callView.room] || [])])]);
    callView.offerList(offers.map(offerEntry));
    callView.offers.classList.toggle("hidden", !offers.length);
    callView.stage.classList.toggle("hidden", !open);
    callView.root.classList.toggle("minimized", mode === "min");
    callView.root.classList.toggle("compact", tiles.length > 0);
    // With pictures on a phone or a short window, their height matters more than the row of people (still in Participants).
    ["max-md:!hidden", "[@media(max-height:520px)]:!hidden"].forEach((cls) => callView.people.classList.toggle(cls, mode === "split"));
    AV.stage.update(mode);
    renderStageBar(pictures, mode);
    syncPlayback();
  }

  function renderCall() {
    const panel = $("call-panel");
    const rtc = AV.rtc;
    const room = roomOf(AV.chat);
    const tiles = rtc.room ? rtc.videoTiles() : [];
    if (rtc.room && (rtc.room === room || tiles.length)) { showCall(panel, tiles); return; }
    if (!rtc.room) dropCallView();
    const active = AV.state.calls[room] || [];
    // A voice channel always offers its door, even with nobody inside.
    const voice = (AV.spaces.channel(AV.chat) || {}).type === "voice";
    const empty = active.length === 0 && !rtc.room && !voice;
    panel.classList.toggle("hidden", empty);
    AV.stage.update(empty ? "none" : "panel");
    const inside = active.map((id) => nameOf(id, room)).join(", ");
    const allowed = !voice || AV.spaces.mayConnect(AV.chat);
    const here = rtc.room ? (voice ? "Você está em outra chamada." + (inside ? " Aqui: " + inside + "." : "") : "Você está em outra chamada.")
      : voice ? (!allowed ? "Você não tem permissão para entrar neste canal de voz." : inside ? inside + (active.length > 1 ? " estão" : " está") + " no canal de voz." : "Ninguém está neste canal de voz.")
        : inside + (active.length > 1 ? " estão" : " está") + " em chamada.";
    const signature = empty ? "empty" : [AV.chat, rtc.room, here, allowed].join("|");
    if (panel.dataset.signature === signature) return;
    panel.dataset.signature = signature;
    if (empty) { AV.fill(panel); return; }
    AV.fill(panel, E("div", { class: "flex flex-wrap items-center gap-3" }, AV.icon("volume", "text-ok"), E("div", { class: "min-w-0 flex-1 basis-48 break-words" }, here),
      !rtc.room && allowed && E("button", { class: "btn btn-primary", onclick: () => startCall(AV.chat) }, voice ? "Entrar no canal" : "Entrar na chamada"),
      rtc.room && voice && allowed && E("button", { class: "btn btn-primary", onclick: () => startCall(AV.chat) }, "Mudar para este canal"),
      rtc.room && E("button", { class: "btn", onclick: () => selectChat(chatOfRoom(rtc.room)) }, "Ir para a chamada")));
  }

  async function startCall(chat) {
    if (isChannel(chat)) {
      if ((AV.spaces.channel(chat) || {}).type !== "voice") { AV.toast("Entre em um canal de voz para falar."); return; }
      if (!AV.spaces.mayConnect(chat)) { AV.toast("Você não tem permissão para entrar neste canal de voz.", "error"); return; }
    }
    if (status() === "invisible") {
      if (!(await AV.confirm("Você está invisível", "Quem está invisível não entra em chamadas. Quer ficar online e entrar?", "Ficar online e entrar"))) return;
      await AV.setStatus("online");
      if (status() === "invisible") return;
    }
    try {
      await AV.rtc.join(roomOf(chat));
      if (AV.chat !== chat) selectChat(chat);
    } catch (e) {
      AV.fail(e);
    }
  }

  /* One click on a voice channel walks into it; clicking the one you are in only shows it. */
  function joinVoice(chat) {
    if (AV.rtc.room === chat) selectChat(chat);
    else if (AV.spaces.mayConnect(chat)) startCall(chat);
    else { selectChat(chat); AV.toast("Você não tem permissão para entrar neste canal de voz."); }
  }

  /* The app already took you out (permission lost, or you went invisible): the page leaves too. */
  function onCallRemoved({ room, reason }) {
    if (AV.rtc.room !== room) return;
    AV.rtc.leave();
    AV.toast(reason === "invisible" ? "Você ficou invisível e saiu da chamada." : "Você perdeu o acesso a este canal de voz e saiu da chamada.");
  }

  // The ringtone follows the call at once, hidden or not; drawing waits for the next frame.
  AV.rtc.onchange = () => {
    // A call that ended takes the camera preview with it.
    if (!AV.rtc.room) AV.camera.closeDialog();
    syncRingtone();
    redraw("header", "call", "bottom", "nav", "members");
  };
  AV.rtc.onstats = () => {
    if (AV.display.hidden()) return;
    redraw("call");
    AV.frame("ping", renderPing);
  };
  AV.rtc.onspeaking = (id, value) => {
    document.querySelectorAll('[data-peer="' + id + '"]').forEach((n) => n.classList.toggle("speaking", value));
    pushOverlay();
  };

  let lastOverlay = "";
  const pushOverlay = AV.debounce(() => {
    const speaking = AV.rtc.room ? Object.entries(AV.rtc.speaking).filter(([id, on]) => on && AV.rtc.isAudible(id)).map(([id]) => ({ id, name: nameOf(id) })) : [];
    const key = JSON.stringify(speaking);
    if (key === lastOverlay) return;
    lastOverlay = key;
    AV.api("POST", "/api/overlay", { speaking }).catch(() => {});
  }, 60);

  function createGroupDialog() {
    const input = E("input", { class: "input", maxlength: 40, placeholder: "Nome do grupo", "aria-label": "Nome do grupo" });
    AV.modal("Criar grupo", (body) => body.append(E("label", { class: "label" }, "Nome"), input,
      E("p", { class: "mt-3 text-sm text-muted" }, "Só entra quem tiver o convite do grupo. Você poderá copiá-lo depois.")), [
      { label: "Cancelar", run: (close) => close() },
      { label: "Criar", primary: true, run: async (close) => {
        try {
          const created = await AV.api("POST", "/api/groups", { name: input.value });
          close();
          await AV.refresh();
          selectChat(created.id);
        } catch (e) { AV.fail(e); }
      } }]);
  }

  async function joinGroup(code) {
    const joined = await AV.api("POST", "/api/groups/join", { code });
    await AV.refresh();
    selectChat(joined.id);
  }

  function joinGroupDialog() {
    const input = E("input", { class: "input mono", placeholder: "AV1.…", "aria-label": "Código do convite" });
    AV.modal("Entrar com um convite", (body) => body.append(E("label", { class: "label" }, "Código do convite"), input), [
      { label: "Cancelar", run: (close) => close() },
      { label: "Entrar", primary: true, run: async (close) => {
        try {
          await joinGroup(input.value.trim());
          close();
        } catch (e) { AV.fail(e); }
      } }]);
  }

  async function inviteDialog(group) {
    try {
      const { code } = await AV.api("GET", "/api/groups/" + group.id + "/invite");
      AV.modal("Convite para " + group.name, (body) => body.append(
        E("p", { class: "mb-3 text-sm text-muted" }, "Envie este código só para quem deve participar. Quem o tiver entra no grupo."),
        E("textarea", { class: "input mono selectable", rows: 4, readonly: true, "aria-label": "Código do convite" }, code)), [
        { label: "Fechar", run: (close) => close() },
        { label: "Copiar código", primary: true, run: async (close) => { await navigator.clipboard.writeText(code); AV.toast("Código copiado.", "ok"); close(); } }]);
    } catch (e) { AV.fail(e); }
  }

  async function removePeer(peer) {
    if (!(await AV.confirm("Remover " + peer.name + " da lista?", "A conversa continua no servidor e volta para a lista quando essa pessoa escrever de novo.", "Remover", true))) return;
    try {
      await AV.api("DELETE", "/api/peers/" + peer.id);
      AV.chat = "publico";
      await AV.refresh();
      selectChat("publico");
    } catch (e) { AV.fail(e); }
  }

  async function deleteGroup(group) {
    if (!(await AV.confirm("Sair de " + group.name + "?", "Você deixa de receber as mensagens dele. Para voltar, use um convite.", "Sair do grupo", true))) return;
    try {
      await AV.api("DELETE", "/api/groups/" + group.id);
      AV.chat = "publico";
      await AV.refresh();
      selectChat("publico");
      AV.toast("Você saiu do grupo.", "ok");
    } catch (e) { AV.fail(e); }
  }

  /* ---- messages: the conversation pane lives in chat.js ---- */

  function selectChat(chat) {
    closeDrawer();
    awaited = null;
    AV.chat = chat;
    AV.spaces.remember(chat);
    renderAll();
    AV.conv.select(chat);
    AV.api("PUT", "/api/settings", { "ui.lastChat": chat }).catch(() => {});
    // On a touch screen, focusing the box would open the on-screen keyboard over the conversation just chosen.
    if (!window.matchMedia("(pointer: coarse)").matches) $("composer").focus();
  }

  async function openLink(url) {
    if (await AV.confirm("Abrir este link?", url, "Abrir no navegador")) AV.api("POST", "/api/system/open", { url }).catch(AV.fail);
  }

  /* Administrator actions go to the server, which decides; the page only says what happened. */
  async function admin(action, body, done) {
    try {
      const r = await AV.api("POST", "/api/admin/" + action, body || {});
      if (done) AV.toast(done, "ok");
      return r;
    } catch (e) { AV.fail(e); return null; }
  }

  function banDialog(id) {
    const reason = E("input", { class: "input", maxlength: 200, placeholder: "Motivo (opcional)", "aria-label": "Motivo do banimento" });
    AV.modal("Banir " + nameOf(id) + "?", (body) => body.append(
      E("p", { class: "mb-3 text-sm text-muted" }, "A pessoa é desconectada e não consegue voltar, nem por esta identidade nem pelo endereço de internet de onde conectou."), reason), [
      { label: "Cancelar", run: (close) => close() },
      { label: "Banir", danger: true, run: async (close) => { close(); await admin("ban", { id, reason: reason.value.trim() }, nameOf(id) + " foi banido."); } }]);
  }

  /* Ctrl+K: jump to any conversation by typing part of its name. */
  function quickSwitcher() {
    const targets = [...AV.state.groups.map((g) => ({ id: g.id, name: g.name, icon: () => AV.icon(g.kind === "public" ? "network" : "users", "ic-sm") })),
      ...AV.state.peers.map((p) => ({ id: "dm:" + p.id, name: p.name, icon: () => AV.avatar(p.id, p.name, "avatar-xs", p.online) })),
      ...AV.spaces.all().flatMap((space) => (space.channels || []).map((c) => ({ id: c.id, name: "#" + c.name + " · " + space.name,
        icon: () => AV.icon(c.type === "voice" ? "volume" : "hash", "ic-sm") })))];
    let index = 0;
    let close = null;
    const list = E("div", { class: "mt-3 flex max-h-80 flex-col gap-1 overflow-y-auto", role: "listbox" });
    const input = E("input", { class: "input", placeholder: "Para onde você quer ir?", "aria-label": "Buscar conversa" });
    const matches = () => targets.filter((t) => AV.emoji.fold(t.name).includes(AV.emoji.fold(input.value.trim())));
    const go = (t) => { close(); selectChat(t.id); };
    const draw = () => {
      const found = matches();
      index = Math.min(index, Math.max(0, found.length - 1));
      AV.fill(list, found.length ? found.map((t, i) => E("button", { class: "nav-item", role: "option", "aria-current": String(i === index), onclick: () => go(t) }, t.icon(), E("span", { class: "truncate" }, t.name)))
        : E("div", { class: "px-2 py-3 text-sm text-muted" }, "Nenhuma conversa com esse nome."));
    };
    input.addEventListener("input", () => { index = 0; draw(); });
    input.addEventListener("keydown", (e) => {
      const found = matches();
      if (e.key === "ArrowDown") { e.preventDefault(); index = Math.min(index + 1, found.length - 1); draw(); }
      if (e.key === "ArrowUp") { e.preventDefault(); index = Math.max(index - 1, 0); draw(); }
      if (e.key === "Enter" && found[index]) { e.preventDefault(); go(found[index]); }
    });
    close = AV.modal("Ir para uma conversa", (body) => { body.append(input, list); draw(); }, []);
    input.focus();
  }

  AV.renderNav = () => redraw("nav");
  AV.renderHeaderSoon = () => redraw("header");
  /* Names, pictures, permissions or presence changed: everything that shows them is drawn again, where it changed. */
  AV.repaint = () => {
    redraw("header", "call", "bottom", "nav", "members", "banners");
    AV.conv.refresh();
  };
  AV.openLink = openLink;
  AV.selectChat = selectChat;
  AV.admin = admin;
  AV.banDialog = banDialog;
  AV.startCall = startCall;
  AV.joinVoice = joinVoice;
  AV.createGroup = createGroupDialog;
  AV.joinGroup = joinGroup;
  AV.groupInvite = inviteDialog;
  AV.removePeer = removePeer;
  AV.leaveGroup = deleteGroup;

  /* ---- live events ---- */

  function onHotkey({ action, state }) {
    const rtc = AV.rtc;
    if (action === "ptt") { rtc.setPtt(state === "down"); return; }
    if (state !== "down") return;
    if (action === "mic") { rtc.toggleMute(); AV.toast(rtc.muted ? "Microfone silenciado." : "Microfone ativado."); }
    if (action === "deafen") { rtc.toggleDeafen(); AV.toast(rtc.deafened ? "Áudio e microfone silenciados." : rtc.muted ? "Áudio ativado. O microfone continua silenciado." : "Áudio e microfone ativados."); }
    if (action === "muteAll") { rtc.toggleMuteAll(); AV.toast(rtc.muteAll ? "Todos silenciados." : "Todos reativados."); }
    if (action === "call") {
      const ringing = (AV.state.incoming || [])[0];
      if (ringing) answerCall(ringing);
      else if (rtc.room) rtc.leave();
      else startCall(AV.chat);
    }
    if (action === "share") {
      if (!rtc.room) { AV.toast("Entre em uma chamada para compartilhar a tela."); return; }
      shareToggle();
    }
  }

  let releaseLock = () => {};

  /* Every update is mandatory and Java drives it. This only leaves the call on time and says what is happening; there is nothing to choose. */
  function enforceUpdateStatus(u) {
    if (!u) return;
    const updating = u.available && u.available !== u.current && ["available", "downloading", "validating", "ready", "installing", "restarting"].includes(u.state);
    let lock = document.getElementById("update-lock");
    if (!updating) {
      if (lock) { lock.remove(); releaseLock(); }
      return;
    }
    if (AV.rtc.room) AV.rtc.leave();
    if (AV.ringtone) AV.ringtone.stop();
    if (!lock) {
      lock = E("div", { id: "update-lock", class: "overlay update-lock", role: "status" });
      document.body.append(lock);
      releaseLock = AV.layer(lock, () => {});
      if (document.activeElement) document.activeElement.blur();
    }
    const progress = Math.round((u.progress || 0) * 100);
    const bar = E("i");
    bar.style.width = progress + "%";
    AV.fill(lock, E("div", { class: "card max-w-md p-6 text-center" },
      E("div", { class: "text-lg font-bold" }, "Atualizando para a versão " + u.available),
      E("p", { class: "mt-2 text-sm text-muted" }, "Todos precisam estar na mesma versão. O Angatu Voice reinicia sozinho em instantes."),
      u.state === "downloading" && E("div", { class: "mt-4" }, E("div", { class: "progress" }, bar), E("small", { class: "text-muted" }, progress + "%"))));
  }

  function onUpdate(update) {
    const sameState = lastUpdateState === update.state;
    lastUpdateState = update.state;
    AV.state.update = update;
    renderBanners();
    enforceUpdateStatus(update);
    if (sameState && update.state === "downloading") {
      document.querySelectorAll("#update-lock .progress > i, [data-update-progress] > i").forEach((bar) => { bar.style.width = Math.round(update.progress * 100) + "%"; });
    } else {
      AV.refreshSettings();
    }
  }

  function wire() {
    AV.on("open", () => { linkDown = false; if (AV.rtc) AV.rtc.setPtt(false); AV.refresh().then(() => AV.conv.render()).catch(AV.fail); });
    AV.on("link", (up) => { if (!up) { linkDown = true; redraw("banners"); } });
    AV.on("expired", () => AV.modal("Sessão encerrada", (b) => b.append(E("p", { class: "text-muted" }, "Feche e abra o Angatu Voice de novo para continuar.")), []));
    AV.on("peer.online", ({ id, name }) => { AV.toast(name + " entrou na rede."); AV.rtc.resync(id); refreshSoon(); });
    AV.on("peer.offline", ({ name }) => { AV.toast(name + " saiu da rede."); refreshSoon(); });
    AV.on("peer.changed", () => refreshSoon());
    AV.on("peer.relinked", ({ id }) => { AV.rtc.resync(id); refreshSoon(); });
    AV.on("net.latency", ({ peers }) => { AV.latency = { peers, at: Date.now() }; AV.frame("ping", renderPing); });
    AV.on("net", () => refreshSoon());
    AV.on("group.changed", () => refreshSoon());
    AV.on("peer.profile", () => refreshSoon());
    AV.on("admin", (a) => { AV.state.me.admin = a; redraw("header"); AV.refreshSettings(); });
    AV.on("net.refused", ({ reason }) => AV.modal(reason === "banned" ? "Você foi banido" : "Você foi desconectado",
      (b) => b.append(E("p", { class: "text-muted" }, reason === "banned" ? "Um administrador baniu você do servidor do Angatu Voice." : "Um administrador desconectou você. O aplicativo tenta voltar em um minuto.")),
      [{ label: "Entendi", primary: true, run: (close) => close() }]));
    AV.on("chat.new", (m) => { if (m.chat.startsWith("dm:") && !peerOf(m.chat.slice(3))) refreshSoon(); });
    AV.on("peer.removed", ({ id }) => { if (AV.chat === "dm:" + id) { selectChat("publico"); } refreshSoon(); });
    AV.on("call.state", (d) => { AV.rtc.handleRoom(d); redraw("header", "call", "nav", "members", "banners"); });
    AV.on("call.incoming", ({ calls }) => { AV.state.incoming = calls; renderIncoming(); });
    AV.on("call.action", onCallAction);
    AV.on("call.declined", (d) => AV.rtc.onDeclined(d));
    AV.on("chat.focus", ({ chat }) => {
      if (chat && known(chat) && chat !== AV.chat) selectChat(chat);
    });
    AV.on("call.removed", onCallRemoved);
    AV.on("profile.update", (profile) => { AV.people.update(profile); syncRingtone(); AV.repaint(); });
    AV.on("presence.away", (d) => { AV.state.me.away = d.away; AV.repaint(); });
    AV.on("server.settings", (server) => { AV.state.server = server; redraw("banners"); });
    AV.spaces.wire();
    AV.on("call.missed", ({ name }) => { AV.sound("missed"); AV.toast("Chamada perdida de " + name + "."); });
    AV.on("call.signal", (d) => AV.rtc.handleSignal(d));
    AV.on("update", onUpdate);
    AV.on("hotkey", onHotkey);
    document.addEventListener("keydown", (e) => {
      if (e.key === "Escape" && activeFullscreenTile) {
        activeFullscreenTile = null;
        if (document.fullscreenElement) document.exitFullscreen().catch(() => {});
        renderCall();
      }
    });
    /* Leaving full screen (Esc, or the button) must leave the conversation exactly where it was: only the header icon changes. */
    document.addEventListener("fullscreenchange", () => {
      if (!document.fullscreenElement && activeFullscreenTile) {
        activeFullscreenTile = null;
        renderCall();
      }
      document.documentElement.classList.toggle("is-fullscreen", !!document.fullscreenElement);
      renderHeader();
    });
    document.addEventListener("keydown", (e) => {
      if (!(e.ctrlKey || e.metaKey) || e.altKey || AV.topLayer()) return;
      const key = e.key.toLowerCase();
      if (key === "k") { e.preventDefault(); quickSwitcher(); }
      // Searching needs the newer server.
      if (key === "f" && modern() && AV.search) { e.preventDefault(); AV.search.open(AV.chat); }
    });
    $("btn-open-settings").addEventListener("click", () => { closeDrawer(); AV.openSettings("app"); });
    $("brand-link").addEventListener("click", AV.openBrandSite);
    wireDrawers();
    AV.conv.wire();
    AV.on("window.state", ({ hidden }) => AV.display.setWindowHidden(hidden));
    AV.stage.wire(() => redraw("call"));
    AV.display.onVisibility(followAttention);
    followAttention();
  }

  /* A hidden window keeps no clock and paints no video; what is heard (calls, voice detection, ringtones, message
     sounds) goes on. Everything is drawn again when it is shown. */
  let pingTimer = 0;
  function followAttention() {
    clearInterval(pingTimer);
    pingTimer = 0;
    syncPlayback();
    if (AV.display.hidden()) return;
    pingTimer = setInterval(renderPing, PING_EVERY_MS);
    AV.frame("all", renderAll);
  }

  /* A conversation this person can open: a group, someone known or written to before, or a channel of their servers. */
  function known(chat) {
    if (!chat) return false;
    if (isDm(chat)) return !!(peerOf(chat.slice(3)) || (AV.state.recent || {})[chat]);
    return isChannel(chat) ? !!AV.spaces.channel(chat) : !!groupOf(chat);
  }

  async function init() {
    try {
      await AV.refresh();
      if (AV.state && AV.state.version) {
        document.title = "Angatu Voice v" + AV.state.version;
      }
      wire();
      lastUpdateState = AV.state.update.state;
      enforceUpdateStatus(AV.state.update);
      const last = setting("ui.lastChat");
      const reachable = known(last);
      await selectChat(reachable ? last : "publico");
      if (!reachable && isChannel(last || "")) awaited = last;
      AV.live.start();
      const boot = document.getElementById("boot");
      boot.classList.add("done");
      // Removed once faded: an invisible bar would keep animating for the whole session.
      setTimeout(() => boot.remove(), BOOT_FADE_MS);
    } catch (e) {
      document.getElementById("boot-text").textContent = "Não foi possível carregar o aplicativo. Feche e abra o Angatu Voice de novo.";
      document.querySelector(".boot-bar").remove();
    }
  }

  document.addEventListener("DOMContentLoaded", init);
})();
