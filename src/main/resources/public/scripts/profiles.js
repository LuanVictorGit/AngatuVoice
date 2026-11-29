"use strict";
/* People as the interface shows them: names (with the nickname of a server), still or moving pictures, presence, the
   profile card, the status menu and the editor of your own profile. Everything a person writes is shown as text, and a
   colour only after it proves to be one. */
(function () {
  const E = AV.el;
  const PERSON_ID = /^[0-9a-f]{20}$/;
  const MEDIA_ID = /^[0-9a-f]{32}$/;
  const COLOR = /^#[0-9a-f]{6}$/i;
  const KEPT_MEDIA = 160;
  const KEPT_PROFILES = 1500;
  const PROFILE_BATCH = 100;
  const MB = 1048576;
  const STATUS = { online: "Online", idle: "Ausente", dnd: "Não perturbe", invisible: "Invisível", offline: "Offline" };
  const MEDIA_LIMITS = {
    avatar: { bytes: MB, width: 512, height: 512 },
    icon: { bytes: MB, width: 512, height: 512 },
    banner: { bytes: 3 * MB, width: 1920, height: 1080 },
  };
  const BANNER_FIT = { width: 1280, height: 720 };
  const ACCENTS = ["#f2a33a", "#e5645a", "#ef8fb8", "#b7a4f7", "#73b2f7", "#52cbbd", "#8ccc6e", "#a29a90"];

  const isSelf = (id) => !!(AV.state && AV.state.me && AV.state.me.id === id);
  const own = () => (AV.state && AV.state.profile) || null;
  const color = (value) => (COLOR.test(value || "") ? value : "");

  /* ---- who is who ---- */

  let indexed = null;
  let byId = new Map();
  function peerOf(id) {
    const list = (AV.state && AV.state.peers) || [];
    if (list !== indexed) {
      indexed = list;
      byId = new Map(list.map((p) => [p.id, p]));
    }
    return byId.get(id);
  }

  // Profiles of people who are not in the list of peers (members of a server never seen), and fresher ones of anyone.
  const known = new Map();
  // Asked for already (or being asked): an id the server does not know is not asked about again.
  const asked = new Set();

  function remember(profile) {
    if (!profile || !PERSON_ID.test(profile.id || "") || isSelf(profile.id)) return;
    known.delete(profile.id);
    known.set(profile.id, profile);
    if (known.size > KEPT_PROFILES) known.delete(known.keys().next().value);
  }

  const profileOf = (id) => (isSelf(id) ? own() : known.get(id)) || null;

  const people = AV.people = {
    statusLabel: (status) => STATUS[status] || STATUS.offline,
    peer: peerOf,
    /* The name shown in a conversation: the nickname given in its server comes first. */
    name(id, chat, fallback) {
      const space = chat && AV.spaces && AV.spaces.ofChannel(chat);
      const member = space ? AV.spaces.member(space.id, id) : null;
      if (member && member.nick) return member.nick;
      if (isSelf(id)) return (space && space.me && space.me.nick) || AV.state.me.name;
      const peer = peerOf(id);
      if (peer) return peer.name;
      const profile = known.get(id);
      return (profile && profile.name) || (member && member.name) || fallback || "Participante";
    },
    // The still picture older versions understand, and the one that may move.
    look(id) {
      if (isSelf(id)) return { legacy: AV.state.me.avatar || "", media: (own() || {}).avatar || "" };
      const peer = peerOf(id);
      const profile = known.get(id);
      return { legacy: (peer && peer.avatar) || "", media: (peer ? peer.avatarMedia : profile && profile.avatar) || "" };
    },
    status(id) {
      if (isSelf(id)) {
        const chosen = (own() && own().status) || "online";
        // This computer went unused: the others already see it, so does the person.
        return chosen === "online" && AV.state.me.away ? "idle" : chosen;
      }
      const peer = peerOf(id);
      if (peer) return peer.online ? peer.status || "online" : "offline";
      const profile = known.get(id);
      return (profile && profile.status) || "offline";
    },
    statusText(id) {
      if (isSelf(id)) return (own() && own().statusText) || "";
      const peer = peerOf(id);
      if (peer) return peer.online ? peer.statusText || "" : "";
      const profile = known.get(id);
      return (profile && profile.status !== "offline" && profile.statusText) || "";
    },
    /* Asks once for the profiles not known yet, a hundred at a time, and repaints when they arrive. */
    ensure(ids) {
      if (!AV.spaces || !AV.spaces.modern()) return;
      const wanted = [...new Set(ids)].filter((id) => PERSON_ID.test(id || "") && !isSelf(id) && !known.has(id) && !peerOf(id) && !asked.has(id));
      if (asked.size > KEPT_PROFILES) asked.clear();
      for (let at = 0; at < wanted.length; at += PROFILE_BATCH) {
        const batch = wanted.slice(at, at + PROFILE_BATCH);
        batch.forEach((id) => asked.add(id));
        AV.api("POST", "/api/net/profile.many", { ids: batch }).then((answer) => {
          const found = answer.profiles || [];
          found.forEach(remember);
          if (found.length) AV.repaint();
        }, (e) => {
          // A refusal for now (offline, too many questions) may be asked again later.
          console.warn("profiles unavailable", e);
          batch.forEach((id) => asked.delete(id));
        });
      }
    },
    /* A profile changed somewhere: the lists, which read the peers, follow at once. */
    update(profile) {
      if (!profile || !PERSON_ID.test(profile.id || "")) return;
      if (isSelf(profile.id)) AV.state.profile = profile;
      else {
        remember(profile);
        const peer = peerOf(profile.id);
        if (peer) {
          peer.status = profile.status === "offline" ? "" : profile.status;
          peer.statusText = profile.statusText;
          peer.accent = profile.accent;
          peer.avatarMedia = profile.avatar;
          peer.bannerMedia = profile.banner;
        }
      }
      if (card) card.refresh(profile.id);
    },
    dot(status) {
      return E("span", { class: "status-dot is-" + (STATUS[status] ? status : "offline"), role: "img", "aria-label": people.statusLabel(status), title: people.statusLabel(status) });
    },
  };

  /* ---- pictures from the server: a media id never changes its content, so a few are kept in memory ---- */

  const media = new Map();

  function load(id) {
    let entry = media.get(id);
    if (entry) {
      media.delete(id);
      media.set(id, entry);
      return entry;
    }
    entry = { value: null };
    entry.promise = fetch("/api/media/" + id).then((response) => {
      if (!response.ok) throw new Error("media unavailable " + response.status);
      return response.blob();
    }).then(async (blob) => {
      entry.value = { url: URL.createObjectURL(blob), animated: await isAnimated(blob) };
      return entry.value;
    });
    entry.promise.catch(() => media.delete(id));
    media.set(id, entry);
    evict();
    return entry;
  }

  // The oldest pictures that nothing on the page uses give their memory back.
  function evict() {
    for (const [id, entry] of media) {
      if (media.size <= KEPT_MEDIA) return;
      if (!entry.value || document.querySelector('[data-media="' + id + '"]')) continue;
      URL.revokeObjectURL(entry.value.url);
      media.delete(id);
    }
  }

  function gifFrames(bytes) {
    let at = 13 + ((bytes[10] & 0x80) ? 3 * (2 << (bytes[10] & 7)) : 0);
    let frames = 0;
    const skipBlocks = () => { while (at < bytes.length && bytes[at]) at += bytes[at] + 1; at++; };
    while (at < bytes.length && frames < 2) {
      const block = bytes[at++];
      if (block === 0x21) { at++; skipBlocks(); } else if (block === 0x2c) {
        frames++;
        const flags = bytes[at + 8];
        at += 10 + ((flags & 0x80) ? 3 * (2 << (flags & 7)) : 0);
        skipBlocks();
      } else break;
    }
    return frames;
  }

  async function isAnimated(blob) {
    const bytes = new Uint8Array(await blob.arrayBuffer());
    const tag = (from) => String.fromCharCode(...bytes.subarray(from, from + 4));
    if (tag(0) === "RIFF") return tag(12) === "VP8X" && (bytes[20] & 0x02) !== 0;
    return tag(0) === "GIF8" && gifFrames(bytes) > 1;
  }

  AV.media = {
    /* Puts the picture of a media id in place of `placeholder` inside `holder`, once it comes near the screen. Options:
       alt, width and height (the size shown, which sizes the still frame) and hover (see AV.gif). */
    into(holder, placeholder, id, options) {
      if (!MEDIA_ID.test(id || "")) return;
      holder.dataset.media = id;
      const show = (value) => {
        if (!holder.contains(placeholder)) return;
        const alt = (options && options.alt) || "";
        // A row kept aside may meet a picture already let go from memory: it is fetched once more.
        const again = () => { if (holder.dataset.again) return; holder.dataset.again = "1"; AV.media.into(holder, node, id, options); };
        const node = value.animated
          ? AV.gif({ src: value.url, alt, width: options.width, height: options.height, badge: false, hover: options.hover, onerror: again })
          : E("img", { src: value.url, alt, draggable: "false", decoding: "async", onerror: again });
        node.classList.add("media-fill");
        placeholder.replaceWith(node);
      };
      const entry = media.get(id);
      if (entry && entry.value) { show(entry.value); return; }
      AV.whenNear(holder, () => load(id).promise.then(show).catch(() => { /* the placeholder stays */ }));
    },
    /* A strip for a banner picture, on a colour of its own while there is none. `extra` is the class that sizes it. */
    banner(mediaId, accent, width, height, extra) {
      const holder = E("span", { class: "block h-full w-full" }, E("span", {}));
      const node = E("div", { class: extra || "profile-banner" }, holder);
      if (color(accent)) node.style.setProperty("--person", accent);
      AV.media.into(holder, holder.firstChild, mediaId, { width, height });
      return node;
    },
    /* Makes a chosen file fit the server's limits: still pictures are resized here, moving ones must already fit. Returns
       what to send and the first frame, which older versions show. */
    async prepare(file, kind) {
      const limit = MEDIA_LIMITS[kind];
      if (!/^image\/(png|jpeg|webp|gif)$/.test(file.type)) throw new Error("Escolha uma imagem PNG, JPG, WebP ou GIF.");
      if (file.size > 10 * MB) throw new Error("Escolha uma imagem de até 10 MB.");
      const moving = await isAnimated(file);
      const bitmap = await createImageBitmap(file).catch(() => { throw new Error("Não foi possível ler essa imagem."); });
      const tooBig = "Imagens animadas precisam ter até " + limit.bytes / MB + " MB e " + limit.width + " × " + limit.height + " pixels.";
      if (moving) {
        if (file.size > limit.bytes || bitmap.width > limit.width || bitmap.height > limit.height) { bitmap.close(); throw new Error(tooBig); }
        return { blob: file, still: bitmap };
      }
      const square = kind !== "banner";
      const side = Math.min(bitmap.width, bitmap.height);
      const sw = square ? side : bitmap.width;
      const sh = square ? side : bitmap.height;
      const scale = square ? Math.min(1, limit.width / side) : Math.min(1, BANNER_FIT.width / sw, BANNER_FIT.height / sh);
      const canvas = document.createElement("canvas");
      canvas.width = Math.max(1, Math.round(sw * scale));
      canvas.height = Math.max(1, Math.round(sh * scale));
      const g = canvas.getContext("2d");
      g.imageSmoothingQuality = "high";
      g.drawImage(bitmap, (bitmap.width - sw) / 2, (bitmap.height - sh) / 2, sw, sh, 0, 0, canvas.width, canvas.height);
      for (const quality of [0.85, 0.65]) {
        const blob = await new Promise((resolve) => canvas.toBlob(resolve, "image/webp", quality));
        if (blob && blob.size <= limit.bytes) return { blob, still: bitmap };
      }
      bitmap.close();
      throw new Error("Não foi possível reduzir essa imagem o bastante. Escolha outra.");
    },
    async upload(blob, kind) {
      let response;
      try {
        response = await fetch("/api/media", { method: "POST", headers: { "Content-Type": "application/octet-stream", "X-Media-Kind": kind }, body: blob });
      } catch (e) {
        throw new Error("Sem conexão com o aplicativo.");
      }
      const text = await response.text();
      let data = null;
      try { data = JSON.parse(text); } catch (e) { data = null; }
      if (!response.ok || !data || !MEDIA_ID.test(data.id || "")) throw new Error((data && (data.title || data.message)) || text || "Não foi possível enviar a imagem.");
      return data.id;
    },
  };

  /* ---- the profile card ---- */

  let card = null;

  const since = (ts) => new Date(ts).toLocaleDateString("pt-BR", { day: "2-digit", month: "long", year: "numeric" });

  function section(title, ...children) {
    return E("section", { class: "profile-section" }, E("h3", { class: "profile-heading" }, title), children);
  }

  function cardContent(id, context, close) {
    const self = isSelf(id);
    const modern = AV.spaces && AV.spaces.modern();
    const space = context.space ? AV.spaces.get(context.space) : null;
    const member = space ? AV.spaces.member(space.id, id) : null;
    const profile = profileOf(id) || {};
    const peer = peerOf(id);
    const name = people.name(id, context.chat);
    const account = self ? AV.state.me.name : (peer && peer.name) || profile.name || name;
    const status = people.status(id);
    const text = people.statusText(id);
    const accent = color(self ? profile.accent : (peer && peer.accent) || profile.accent);
    const roles = space ? AV.spaces.rolesOf(space, member ? member.roles : self ? space.me.roles : []) : [];
    const act = (icon, label, run, cls) => E("button", { class: "btn " + (cls || ""), onclick: () => { close(); run(); } }, AV.icon(icon, "ic-sm"), label);
    const inConversation = !self && context.chat && !context.chat.startsWith("dm:") && context.chat === AV.chat;
    const moderation = space && !self ? AV.spaces.moderation(space.id, id) : [];
    return [
      AV.media.banner(self ? profile.banner : (peer && peer.bannerMedia) || profile.banner, accent, 380, 108),
      E("button", { class: "btn btn-icon profile-close", title: "Fechar (Esc)", "aria-label": "Fechar perfil", onclick: close }, AV.icon("x")),
      E("div", { class: "profile-face" }, AV.avatar(id, name, "avatar-xl", status !== "offline" && status !== "invisible")),
      E("div", { class: "profile-body selectable" },
        E("div", { class: "min-w-0" },
          E("h2", { class: "break-words text-xl font-bold" }, name),
          account !== name && E("div", { class: "break-words text-sm text-muted" }, account),
          E("div", { class: "mt-1 flex flex-wrap items-center gap-2 text-sm text-muted" }, people.dot(status), people.statusLabel(status),
            E("span", { class: "mono break-all text-faint", title: "Código desta pessoa" }, id.slice(0, 8)),
            E("button", { class: "btn btn-ghost btn-sm", "aria-label": "Copiar código de " + name, onclick: () => navigator.clipboard.writeText(id).then(() => AV.toast("Código copiado.", "ok")) }, AV.icon("copy", "ic-sm"), "Copiar código")),
          text && E("div", { class: "profile-status-text" }, text)),
        peer && peer.duplicateName && E("div", { class: "profile-warning", role: "note" }, AV.icon("alert", "ic-sm"), "Outra pessoa usa o mesmo nome. Confira o código antes de confiar."),
        profile.bio && section("Sobre mim", E("p", { class: "whitespace-pre-wrap break-words" }, profile.bio)),
        space && section("Cargos em " + space.name, roles.length
          ? E("div", { class: "flex flex-wrap gap-1.5" }, roles.map((r) => AV.spaces.roleChip(r)))
          : E("p", { class: "text-sm text-muted" }, "Nenhum cargo.")),
        member && member.joinedAt > 0 && E("p", { class: "profile-note" }, "No servidor desde " + since(member.joinedAt) + "."),
        member && member.mutedUntil > Date.now() && E("p", { class: "profile-note text-warn" }, "Silenciado no servidor até " + AV.moment(member.mutedUntil) + "."),
        !self && !peer && profile.lastSeen > 0 && E("p", { class: "profile-note" }, "Visto por último em " + since(profile.lastSeen) + "."),
        E("div", { class: "mt-4 flex flex-wrap gap-2" },
          self ? act("edit", "Editar perfil", () => AV.openProfile(), "btn-primary") : [
            act("chat", "Mensagem", () => AV.selectChat("dm:" + id), "btn-primary"),
            peer && peer.online && act("phone", "Chamar", () => AV.startCall("dm:" + id)),
            inConversation && act("at", "Mencionar", () => AV.conv.mention(id)),
            modern && act("flag", "Denunciar", () => AV.social.report({ person: id, name }), "btn-ghost"),
          ]),
        moderation.length > 0 && section("Moderação", E("div", { class: "flex flex-wrap gap-2" },
          moderation.map((a) => act(a.icon, a.label, a.run, "btn-sm " + (a.danger ? "btn-danger" : "")))))),
    ];
  }

  /* The card of one person. `context.chat` says where it was opened from (nickname and roles of that server). */
  AV.openProfileCard = function (id, context) {
    if (!PERSON_ID.test(id || "")) return;
    if (card) card.close();
    AV.closeMenu();
    const chat = (context && context.chat) || AV.chat;
    const space = context && context.space ? context.space : (AV.spaces && AV.spaces.ofChannel(chat) || {}).id;
    const where = { chat, space };
    // A sheet rising from the bottom on a phone, a card in the middle on wider screens.
    const node = E("div", { class: "profile-card w-full max-h-[92dvh] rounded-t-xl pb-[env(safe-area-inset-bottom)] md:max-w-[380px] md:rounded-xl", role: "dialog", "aria-modal": "true",
      "aria-label": "Perfil de " + people.name(id, chat), tabindex: -1 });
    const host = E("div", { class: "fixed inset-0 z-[52] flex items-end justify-center bg-black/65 md:items-center md:p-4", onmousedown: (e) => { if (e.target === host) close(); } }, node);
    let release = null;
    const close = () => {
      if (!card || card.host !== host) return;
      card = null;
      host.remove();
      release();
    };
    const draw = () => {
      const focused = node.contains(document.activeElement) ? document.activeElement.textContent : null;
      const shade = color(isSelf(id) ? (own() || {}).accent : (peerOf(id) || profileOf(id) || {}).accent);
      node.style.setProperty("--ring", shade || "transparent");
      AV.fill(node, cardContent(id, where, close).filter(Boolean));
      if (focused === null) return;
      const again = [...node.querySelectorAll("button")].find((b) => b.textContent === focused);
      (again || node).focus({ preventScroll: true });
    };
    card = { host, close, refresh: (changed) => { if (!changed || changed === id) draw(); } };
    document.getElementById("overlay-root").append(host);
    release = AV.layer(host, close);
    draw();
    node.focus({ preventScroll: true });
    if (!AV.spaces || !AV.spaces.modern()) return;
    if (space) AV.spaces.members(space).then(() => card && card.host === host && draw()).catch(() => {});
    AV.api("POST", "/api/net/profile.get", { id }).then((answer) => { if (answer.profile) { people.update(answer.profile); AV.repaint(); } })
      .catch((e) => console.warn("profile unavailable", e));
  };
  AV.refreshProfileCard = () => { if (card) card.refresh(); };

  /* ---- status ---- */

  async function saveProfile(changes) {
    const answer = await AV.api("POST", "/api/net/profile.set", changes);
    if (answer.profile) people.update(answer.profile);
    AV.repaint();
    return answer;
  }

  AV.setStatus = (status) => saveProfile({ status }).catch(AV.fail);

  function statusTextDialog() {
    const input = E("input", { class: "input", maxlength: 128, value: (own() || {}).statusText || "", placeholder: "O que você está fazendo?", "aria-label": "Texto de status" });
    const save = async (close, text) => {
      try { await saveProfile({ statusText: text }); close(); } catch (e) { AV.fail(e); }
    };
    AV.modal("Texto de status", (body, close) => {
      input.addEventListener("keydown", (e) => { if (e.key === "Enter") { e.preventDefault(); save(close, input.value.trim()); } });
      body.append(input, E("small", { class: "mt-2 block text-faint" }, "Aparece ao lado do seu nome para quem está nos mesmos lugares que você."));
    }, [
      { label: "Limpar", run: (close) => save(close, "") },
      { label: "Salvar", primary: true, run: (close) => save(close, input.value.trim()) },
    ]);
  }

  AV.openStatusMenu = function (x, y) {
    const current = people.status(AV.state.me.id);
    const choice = (value, hint) => AV.menuChoice(STATUS[value], value === current, () => AV.setStatus(value), { lead: people.dot(value), hint });
    AV.menu("Seu status", [
      choice("online"),
      choice("idle"),
      choice("dnd", "Sem toque e sem sons de mensagem"),
      choice("invisible", "Aparece offline e não entra em chamadas"),
      E("div", { class: "ctx-sep", role: "separator" }),
      AV.menuItem("smile", "Texto de status", statusTextDialog),
      AV.menuItem("user", "Ver meu perfil", () => AV.openProfileCard(AV.state.me.id)),
      AV.menuItem("edit", "Editar perfil", () => AV.openProfile()),
    ], x, y);
  };

  /* ---- editing your own profile ---- */

  /* Nickname and photo work with any server; pictures that move, banner, colour, bio and status need the new one. */
  AV.openProfile = function () {
    const modern = !!own() && AV.spaces.modern();
    let busy = false;
    const me = () => AV.state.me;
    const profile = () => own() || {};
    const preview = E("div", {});
    const name = E("input", { class: "input", maxlength: 32, value: me().name, placeholder: "Como os outros vão ver você", id: "profile-name" });
    const counter = E("small", { class: "text-faint" });
    const picker = (accept, label) => E("input", { type: "file", accept, hidden: true, "aria-label": label });
    const photoFile = picker("image/png,image/jpeg,image/webp,image/gif", "Escolher foto");
    const bannerFile = picker("image/png,image/jpeg,image/webp,image/gif", "Escolher banner");
    const photoActions = E("div", { class: "flex flex-wrap gap-2" });
    const bannerActions = E("div", { class: "flex flex-wrap gap-2" });
    const grid = E("div", { class: "monster-grid", role: "radiogroup", "aria-label": "Monstros" });
    const status = E("select", { class: "input", id: "profile-status" },
      ["online", "idle", "dnd", "invisible"].map((s) => E("option", { value: s, selected: s === (profile().status || "online") }, STATUS[s])));
    const statusNote = E("small", { class: "mt-1 block text-faint" });
    const statusText = E("input", { class: "input", maxlength: 128, value: profile().statusText || "", placeholder: "O que você está fazendo?", id: "profile-status-text" });
    const bio = E("textarea", { class: "input", rows: 3, maxlength: 190, id: "profile-bio", placeholder: "Conte um pouco sobre você" });
    bio.value = profile().bio || "";
    const bioCounter = E("small", { class: "text-faint" });
    let accent = color(profile().accent);
    const swatches = E("div", { class: "flex flex-wrap items-center gap-2", role: "radiogroup", "aria-label": "Cor do perfil" });

    const drawPreview = () => {
      const shown = name.value.trim() || me().name;
      AV.fill(preview, E("div", { class: "profile-preview-card" },
        modern && AV.media.banner(profile().banner, accent, 380, 108),
        E("div", { class: modern ? "profile-face" : "p-3" }, AV.avatar(me().id, shown, "avatar-xl")),
        E("div", { class: "min-w-0 px-4 pb-3" },
          E("div", { class: "break-words text-lg font-bold" }, shown),
          modern && statusText.value.trim() && E("div", { class: "break-words text-sm text-muted" }, statusText.value.trim()),
          E("div", { class: "flex flex-wrap items-center gap-2 text-xs text-muted" }, E("span", { class: "mono break-all" }, me().id),
            E("button", { class: "btn btn-ghost btn-sm", onclick: () => navigator.clipboard.writeText(me().id).then(() => AV.toast("Código copiado.", "ok")) }, AV.icon("copy", "ic-sm"), "Copiar código")))));
    };
    const drawSwatches = () => {
      const custom = E("input", { type: "color", class: "profile-color", value: accent || "#a29a90", "aria-label": "Outra cor",
        onchange: (e) => { accent = color(e.target.value); drawSwatches(); drawPreview(); } });
      AV.fill(swatches,
        E("button", { class: "btn btn-sm" + (accent ? "" : " btn-on"), role: "radio", "aria-checked": String(!accent), onclick: () => { accent = ""; drawSwatches(); drawPreview(); } }, "Sem cor"),
        ACCENTS.map((value) => {
          const on = accent.toLowerCase() === value;
          const swatch = E("button", { class: "profile-swatch" + (on ? " on" : ""), role: "radio", "aria-checked": String(on), title: value, "aria-label": "Cor " + value,
            onclick: () => { accent = value; drawSwatches(); drawPreview(); } }, on && AV.icon("check", "ic-sm"));
          swatch.style.background = value;
          return swatch;
        }), E("label", { class: "flex items-center gap-2 text-sm text-muted" }, custom, "Outra"));
    };
    const drawPictures = () => {
      const has = !!(me().avatar || profile().avatar);
      AV.fill(photoActions,
        E("button", { class: "btn", disabled: busy, onclick: () => photoFile.click() }, AV.icon("image", "ic-sm"), "Enviar foto ou GIF"),
        has && E("button", { class: "btn btn-ghost", disabled: busy, onclick: () => setPhoto(null, "Foto removida. Você voltou ao seu monstro padrão.") }, AV.icon("trash", "ic-sm"), "Remover foto"));
      if (modern) {
        AV.fill(bannerActions,
          E("button", { class: "btn", disabled: busy, onclick: () => bannerFile.click() }, AV.icon("image", "ic-sm"), "Enviar banner"),
          profile().banner && E("button", { class: "btn btn-ghost", disabled: busy, onclick: () => work(() => saveProfile({ banner: "" }), "Banner removido.") }, AV.icon("trash", "ic-sm"), "Remover banner"));
      }
      const standard = AV.avatarIndex(me().id);
      // A chosen monster is stored as a photo, so which one it was is remembered apart to keep it marked here.
      const monster = AV.state.settings["profile.monster"];
      const chosen = profile().avatar ? -1 : me().avatar ? Number(monster === "" ? -1 : monster) : standard;
      AV.fill(grid, Array.from({ length: 10 }, (_, i) => E("button", { class: "monster" + (i === chosen ? " on" : ""), role: "radio", disabled: busy,
        "aria-checked": String(i === chosen), title: i === standard ? "Seu monstro padrão" : "Usar este monstro",
        onclick: () => pickMonster(i) }, E("img", { src: "/assets/avatars/avatar-" + i + ".svg", alt: "Monstro " + (i + 1), draggable: "false", loading: "lazy", decoding: "async" }),
        i === standard && E("span", { class: "monster-tag" }, "padrão"))));
    };
    const draw = () => { drawPreview(); drawPictures(); };

    // One change of picture at a time, with the buttons off until the server answers.
    async function work(run, done) {
      if (busy) return;
      busy = true;
      drawPictures();
      try {
        await run();
        await AV.refresh();
        AV.toast(done, "ok");
      } catch (e) { AV.fail(e); } finally { busy = false; draw(); }
    }

    /* `photo` is what AV.media.prepare returned, a drawn monster ({legacy}) or null to go back to the default. */
    function setPhoto(photo, done, monster) {
      return work(async () => {
        if (modern) {
          const id = photo && photo.blob ? await AV.media.upload(photo.blob, "avatar") : "";
          await saveProfile({ avatar: id });
        }
        const legacy = !photo ? "" : photo.legacy || await AV.cropToWebp(photo.still);
        await AV.api("PUT", "/api/me/avatar", { data: legacy });
        await AV.api("PUT", "/api/settings", { "profile.monster": monster === undefined ? "" : String(monster) });
      }, done);
    }

    /* The standard monster is simply no photo; any other one is drawn and sent as a photo, so everyone sees it. */
    async function pickMonster(i) {
      if (i === AV.avatarIndex(me().id)) { if (me().avatar || profile().avatar) setPhoto(null, "Você voltou ao seu monstro padrão."); return; }
      const img = new Image();
      img.src = "/assets/avatars/avatar-" + i + ".svg";
      try {
        await img.decode();
        setPhoto({ legacy: await AV.cropToWebp(img) }, "Monstro escolhido.", i);
      } catch (e) { AV.toast("Não foi possível usar este monstro.", "error"); }
    }

    photoFile.addEventListener("change", async () => {
      const file = photoFile.files[0];
      photoFile.value = "";
      if (!file) return;
      try {
        if (modern) await setPhoto(await AV.media.prepare(file, "avatar"), "Foto atualizada.");
        else if (file.size > 5 * MB) AV.toast("Escolha uma imagem de até 5 MB.", "error");
        else await setPhoto({ legacy: await AV.cropToWebp(file) }, "Foto atualizada.");
      } catch (e) { AV.toast(e.message || "Não foi possível ler essa imagem.", "error"); }
    });
    bannerFile.addEventListener("change", async () => {
      const file = bannerFile.files[0];
      bannerFile.value = "";
      if (!file) return;
      try {
        const ready = await AV.media.prepare(file, "banner");
        ready.still.close();
        await work(async () => saveProfile({ banner: await AV.media.upload(ready.blob, "banner") }), "Banner atualizado.");
      } catch (e) { AV.toast(e.message, "error"); }
    });

    const count = () => { counter.textContent = name.value.length + "/32"; bioCounter.textContent = bio.value.length + "/190"; };
    const noteStatus = () => {
      statusNote.textContent = status.value === "invisible" ? "Invisível: você aparece offline e não pode entrar em chamadas. Se estiver em uma, sai dela."
        : status.value === "dnd" ? "Não perturbe: sem toque e sem sons ou balões de mensagem." : "";
    };
    name.addEventListener("input", () => { count(); drawPreview(); });
    statusText.addEventListener("input", drawPreview);
    bio.addEventListener("input", count);
    status.addEventListener("change", noteStatus);

    const save = async () => {
      const next = name.value.trim();
      if (!next) { AV.toast("Escreva um apelido.", "error"); return false; }
      try {
        if (next !== me().name) await AV.api("PUT", "/api/me", { name: next });
        if (modern) {
          const wanted = { status: status.value, statusText: statusText.value.trim(), bio: bio.value.trim(), accent };
          const current = { status: "online", statusText: "", bio: "", accent: "", ...profile() };
          const changes = Object.fromEntries(Object.entries(wanted).filter(([key, v]) => v !== current[key]));
          if (Object.keys(changes).length) await saveProfile(changes);
        }
        await AV.refresh();
        AV.toast("Perfil salvo.", "ok");
        return true;
      } catch (e) { AV.fail(e); return false; }
    };

    const field = (label, control, ...extra) => E("div", { class: "mt-4" }, E("label", { class: "label", for: control.id }, label), control, extra);
    AV.modal("Seu perfil", (body) => {
      body.dataset.wide = "1";
      body.append(preview,
        field("Apelido", name, E("div", { class: "mt-1 flex justify-between gap-2" }, E("small", { class: "text-faint" }, "É o nome que aparece para todos, nas conversas e nas chamadas."), counter)),
        ...(modern ? [
          field("Status", status, statusNote),
          field("Texto de status", statusText),
          field("Sobre mim", bio, E("div", { class: "mt-1 flex justify-end" }, bioCounter)),
          E("div", { class: "label mt-4" }, "Cor do perfil"), swatches,
          E("div", { class: "label mt-5" }, "Banner"), bannerActions, bannerFile,
          E("small", { class: "mt-1 block text-faint" }, "Imagem larga. GIF e WebP animados de até 3 MB e 1920 × 1080."),
        ] : []),
        E("div", { class: "label mt-5" }, "Foto"), photoActions, photoFile,
        E("small", { class: "mt-1 block text-faint" }, modern ? "PNG, JPG, WebP ou GIF. Imagens animadas de até 1 MB e 512 × 512; as paradas são recortadas no centro."
          : "PNG, JPG, WebP ou GIF de até 5 MB. O centro da imagem vira um quadrado de 128 px."),
        E("div", { class: "label mt-5" }, "Ou escolha um monstro"), grid);
      count();
      noteStatus();
      drawSwatches();
      draw();
    }, [
      { label: "Fechar", run: (close) => close() },
      { label: "Salvar", primary: true, run: async (close) => { if (await save()) close(); } },
    ]);
  };
})();
