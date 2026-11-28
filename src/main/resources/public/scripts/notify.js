"use strict";
/* How loud each conversation may be (everything, only mentions or nothing), per conversation or per server, read from
   the same "notify.chats" setting the app uses for its balloons, so sounds and balloons always agree. "Do not disturb"
   silences ringing and message sounds whatever the level. */
(function () {
  const LEVELS = ["all", "mentions", "none"];
  const MAX_LENGTH = 32000;
  const LABELS = { all: "Todas as mensagens", mentions: "Só menções", none: "Nada" };
  let source = null;
  let parsed = {};

  // The setting is parsed again only when its text changes: every list entry asks for it.
  function rules() {
    const text = (AV.state && AV.state.settings && AV.state.settings["notify.chats"]) || "{}";
    if (text === source) return parsed;
    source = text;
    parsed = {};
    try {
      const value = JSON.parse(text);
      if (value && typeof value === "object" && !Array.isArray(value)) parsed = value;
    } catch (e) { /* a broken value means no rules */ }
    return parsed;
  }

  const read = (id) => (id && Object.prototype.hasOwnProperty.call(rules(), id) && LEVELS.includes(rules()[id]) ? rules()[id] : null);
  const spaceId = (chat) => {
    const space = AV.spaces && AV.spaces.ofChannel(chat);
    return space ? space.id : "";
  };

  const notify = AV.notify = {
    level: (chat) => read(chat) || read(spaceId(chat)) || "all",
    muted: (chat) => notify.level(chat) === "none",
    allows(chat, mentioned) {
      const level = notify.level(chat);
      return level === "all" || (level === "mentions" && !!mentioned);
    },
    dnd: () => !!(AV.state && AV.state.profile && AV.state.profile.status === "dnd"),
    sounds: () => !AV.state || AV.state.settings["notify.sounds"] !== "false",
  };

  /* A null level follows the default again. A channel keeps "all" as its own choice, since its server may be quieter. */
  notify.set = async function (id, level) {
    const next = { ...rules() };
    if (level === null || (level === "all" && !/^c_/.test(id))) delete next[id];
    else next[id] = level;
    const text = JSON.stringify(next);
    if (text.length > MAX_LENGTH) { AV.toast("Há conversas demais com aviso próprio. Volte algumas ao padrão.", "error"); return; }
    try {
      await AV.api("PUT", "/api/settings", { "notify.chats": text });
      AV.state.settings["notify.chats"] = text;
      AV.repaint();
    } catch (e) { AV.fail(e); }
  };

  /* The three levels as menu entries; a channel can also go back to following its server. */
  notify.menuItems = function (id) {
    const channel = /^c_/.test(id);
    const chosen = read(id) || (channel ? null : "all");
    const item = (level, label) => AV.menuChoice(label, level === chosen, () => notify.set(id, level));
    return [
      AV.el("div", { class: "menu-title" }, "Notificações"),
      channel && item(null, "Padrão do servidor"),
      ...LEVELS.map((level) => item(level, LABELS[level])),
    ];
  };
})();
