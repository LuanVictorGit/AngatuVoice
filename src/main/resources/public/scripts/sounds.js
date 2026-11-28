"use strict";
/*
 * Every sound the app makes: the catalogue, what the person chose for each event (the platform's sound, another of
 * them, a file of their own or nothing, each with its own volume), the one-shot player and the ringtones that loop
 * during a call. A sound is fetched and decoded only when it plays or is tested, and let go after a while unused.
 */
(function () {
  const CUSTOM = "custom:";
  const CUSTOM_ID = /^[a-z0-9][a-z0-9-]{0,39}$/;
  const KEEP_MS = 60000;
  const KEEP_MAX = 8;
  const PREVIEW_MS = 6000;

  // [event, when it plays, the platform's sound]. Rising means on, in or started; falling means off, out or ended.
  const GROUPS = [
    ["Mensagens", [
      ["message", "Mensagem recebida", "/assets/audio/notifications/message-received.mp3"],
      ["mention", "Menção a você", "/assets/audio/notifications/mention.mp3"],
      ["direct", "Mensagem direta", "/assets/audio/notifications/direct-message.mp3"],
    ]],
    ["Chamadas e canais de voz", [
      ["incoming", "Alguém está chamando você", "/assets/ringtone.mp3"],
      ["outgoing", "Aguardando ser atendido", "/assets/audio/calls/call-ringback.mp3"],
      ["waiting", "Outra chamada durante a conversa", "/assets/audio/calls/call-waiting.mp3"],
      ["join", "Você entrou na chamada", "/assets/audio/calls/call-joined.mp3"],
      ["leave", "Você saiu da chamada", "/assets/audio/calls/call-ended.mp3"],
      ["voiceJoin", "Você entrou em um canal de voz", "/assets/audio/calls/voice-joined.mp3"],
      ["voiceLeave", "Você saiu de um canal de voz", "/assets/audio/calls/voice-left.mp3"],
      ["busy", "Chamada recusada", "/assets/audio/calls/call-busy.mp3"],
      ["missed", "Chamada perdida", "/assets/audio/notifications/call-missed.mp3"],
      ["peerJoin", "Alguém entrou na chamada", "/assets/audio/calls/peer-joined.mp3"],
      ["peerLeave", "Alguém saiu da chamada", "/assets/audio/calls/peer-left.mp3"],
    ]],
    ["Microfone e fone", [
      ["mute", "Microfone desligado", "/assets/audio/interface/mute.mp3"],
      ["unmute", "Microfone ligado", "/assets/audio/interface/unmute.mp3"],
      ["deafen", "Fone desligado (ensurdecido)", "/assets/audio/interface/deafen.mp3"],
      ["undeafen", "Fone ligado", "/assets/audio/interface/undeafen.mp3"],
      ["peerMuted", "Você silenciou alguém", "/assets/audio/interface/peer-muted.mp3"],
      ["peerUnmuted", "Você voltou a ouvir alguém", "/assets/audio/interface/peer-unmuted.mp3"],
    ]],
    ["Transmissão de tela", [
      ["streamStart", "Transmissão iniciada", "/assets/audio/notifications/stream-started.mp3"],
      ["streamStop", "Transmissão encerrada", "/assets/audio/notifications/stream-stopped.mp3"],
      ["viewerJoin", "Alguém começou a assistir à sua tela", "/assets/audio/notifications/viewer-joined.mp3"],
      ["viewerLeave", "Alguém parou de assistir à sua tela", "/assets/audio/notifications/viewer-left.mp3"],
    ]],
    ["Avisos do aplicativo", [
      ["connected", "Conexão com o servidor restabelecida", "/assets/audio/notifications/network-connected.mp3"],
      ["error", "Algo deu errado", "/assets/audio/interface/error.mp3"],
    ]],
  ];
  // The same events in other instruments, offered first for them.
  const JOIN = ["/assets/audio/alternatives/calls/join-celesta.mp3", "/assets/audio/alternatives/calls/join-marimba.mp3", "/assets/audio/alternatives/calls/join-glass.mp3"];
  const LEAVE = ["/assets/audio/alternatives/calls/leave-celesta.mp3", "/assets/audio/alternatives/calls/leave-marimba.mp3", "/assets/audio/alternatives/calls/leave-glass.mp3"];
  const ALTERNATIVES = {
    message: ["/assets/audio/alternatives/notifications/message-received-marimba.mp3", "/assets/audio/alternatives/notifications/message-received-harp.mp3",
      "/assets/audio/alternatives/notifications/message-received-glass.mp3"],
    mention: ["/assets/audio/alternatives/notifications/mention-marimba.mp3", "/assets/audio/alternatives/notifications/mention-harp.mp3",
      "/assets/audio/alternatives/notifications/mention-glass.mp3"],
    direct: ["/assets/audio/alternatives/notifications/direct-message-celesta.mp3", "/assets/audio/alternatives/notifications/direct-message-harp.mp3",
      "/assets/audio/alternatives/notifications/direct-message-kalimba.mp3"],
    outgoing: ["/assets/audio/alternatives/calls/call-ringback-marimba.mp3", "/assets/audio/alternatives/calls/call-ringback-harp.mp3",
      "/assets/audio/alternatives/calls/call-ringback-celesta.mp3"],
    waiting: ["/assets/audio/alternatives/calls/call-waiting-marimba.mp3", "/assets/audio/alternatives/calls/call-waiting-celesta.mp3"],
    join: JOIN, voiceJoin: JOIN, peerJoin: JOIN,
    leave: LEAVE, voiceLeave: LEAVE, peerLeave: LEAVE,
    missed: ["/assets/audio/alternatives/notifications/call-missed-marimba.mp3", "/assets/audio/alternatives/notifications/call-missed-harp.mp3"],
    streamStart: ["/assets/audio/alternatives/notifications/stream-started-marimba.mp3", "/assets/audio/alternatives/notifications/stream-started-kalimba.mp3"],
    streamStop: ["/assets/audio/alternatives/notifications/stream-stopped-marimba.mp3", "/assets/audio/alternatives/notifications/stream-stopped-kalimba.mp3"],
    connected: ["/assets/audio/alternatives/notifications/network-connected-harp.mp3", "/assets/audio/alternatives/notifications/network-connected-marimba.mp3"],
    error: ["/assets/audio/alternatives/interface/error-woodblock.mp3", "/assets/audio/alternatives/interface/error-marimba.mp3", "/assets/audio/alternatives/interface/error-harp.mp3"],
  };
  const INSTRUMENTS = { marimba: "Marimba", harp: "Harpa", glass: "Vidro", celesta: "Celesta", kalimba: "Kalimba", woodblock: "Bloco de madeira" };
  // What the setting stores for a platform sound: its path inside this folder.
  const AUDIO = "/assets/audio/";

  // These loop while a call rings, and follow the call ringtone switch instead of the interface sounds one.
  const RINGS = new Set(["incoming", "outgoing", "waiting"]);
  // About other people, not about what you did: a deafened person asked for silence, so these stay quiet.
  const AMBIENT = new Set(["peerJoin", "peerLeave", "message", "mention", "direct", "streamStart", "streamStop", "viewerJoin", "viewerLeave"]);
  // "Do not disturb": nothing that calls for attention. What you do yourself (calling, muting) is still heard.
  const DISTURBING = new Set(["message", "mention", "direct", "missed", "incoming", "waiting"]);
  // A burst of messages or repeated failures is heard once, not as a machine gun.
  const MIN_GAP_MS = { message: 1500, mention: 1500, direct: 1500, error: 1000 };
  const DEFAULT_GAP_MS = 150;

  const events = GROUPS.flatMap(([, list]) => list);
  const files = new Map(events.map(([id, , file]) => [id, file]));
  const labels = new Map(events.map(([id, label]) => [id, label]));
  const platform = new Set([...files.values(), ...Object.values(ALTERNATIVES).flat()].filter((file) => file.startsWith(AUDIO)));
  const setting = (key) => (AV.state && AV.state.settings && AV.state.settings[key]) || "";
  const master = () => Number(setting("sounds.volume") || 100) / 100;

  const instrument = (file) => INSTRUMENTS[file.slice(file.lastIndexOf("-") + 1, -4)];
  const choice = (label, file) => [label, file.slice(AUDIO.length)];

  /* Every platform sound that plays once, named by the event it was made for and, for a variant, its instrument. */
  function library() {
    return [...platform].flatMap((file) => {
      const own = events.find(([, , f]) => f === file);
      const family = own ? null : Object.keys(ALTERNATIVES).find((id) => ALTERNATIVES[id].includes(file));
      const owner = own ? own[0] : family;
      return RINGS.has(owner) ? [] : [[own ? own[1] : labels.get(family) + " · " + instrument(file), file]];
    });
  }

  const sounds = AV.sounds = {
    groups: GROUPS,
    label: (id) => labels.get(id),
    /* [name shown, value stored] of the sounds made for this event in other instruments. */
    alternatives: (id) => (ALTERNATIVES[id] || []).map((file) => choice(instrument(file), file)),
    /* An event without variants of its own can borrow any other platform sound that plays once. */
    others: (id) => (ALTERNATIVES[id] || RINGS.has(id) ? [] : library().filter(([, file]) => file !== files.get(id)).map(([label, file]) => choice(label, file))),
  };

  /* Only the events the person changed are stored; a broken value means none were. */
  sounds.preferences = function () {
    try {
      const all = JSON.parse(setting("sounds.events") || "{}");
      return all && typeof all === "object" ? all : {};
    } catch (e) {
      return {};
    }
  };

  sounds.preference = function (id) {
    const chosen = sounds.preferences()[id];
    const volume = chosen ? Number(chosen.volume) : 100;
    return { src: (chosen && String(chosen.src)) || "default", volume: Number.isFinite(volume) ? Math.min(100, Math.max(0, volume)) : 100 };
  };

  /* Anything this version does not know (a removed sound, a bad id) plays the platform's own. */
  function urlOf(id, src) {
    if (src.startsWith(CUSTOM)) {
      const own = src.slice(CUSTOM.length);
      if (CUSTOM_ID.test(own)) return "/api/sounds/" + own;
    }
    return platform.has(AUDIO + src) ? AUDIO + src : files.get(id);
  }

  /* ---- one-shot sounds ---- */

  const decoded = new Map();

  function load(url) {
    let entry = decoded.get(url);
    if (!entry) {
      entry = {
        buffer: fetch(url, { cache: "no-store" }).then((response) => {
          if (!response.ok) throw new Error("sound unavailable " + response.status);
          return response.arrayBuffer();
        }).then((data) => AV.cueContext().decodeAudioData(data)),
      };
      entry.buffer.catch(() => decoded.delete(url));
    }
    clearTimeout(entry.timer);
    entry.timer = setTimeout(() => decoded.delete(url), KEEP_MS);
    // The most recently used goes last; past the limit the oldest is let go.
    decoded.delete(url);
    decoded.set(url, entry);
    if (decoded.size > KEEP_MAX) {
      const [oldest, dropped] = decoded.entries().next().value;
      clearTimeout(dropped.timer);
      decoded.delete(oldest);
    }
    return entry.buffer;
  }

  /* A file of the person's own that is gone or unreadable gives way to the platform's sound. */
  function playOnce(id, preference) {
    const url = urlOf(id, preference.src);
    const volume = master() * preference.volume / 100;
    load(url).catch((e) => {
      if (url === files.get(id)) throw e;
      return load(files.get(id));
    }).then((buffer) => {
      const ctx = AV.cueContext();
      const source = ctx.createBufferSource();
      source.buffer = buffer;
      const gain = ctx.createGain();
      gain.gain.value = volume;
      source.connect(gain);
      gain.connect(ctx.destination);
      source.onended = () => gain.disconnect();
      source.start();
    }).catch((e) => console.warn("sound not played", id, e));
  }

  /* ---- looping sounds, one element at a time, released when it stops ---- */

  function loop(id, preference) {
    const audio = new Audio(urlOf(id, preference.src));
    audio.loop = true;
    audio.volume = master() * preference.volume / 100;
    const start = () => audio.play().catch((e) => {
      if (e.name !== "AbortError" && e.name !== "NotSupportedError") console.warn("ringtone not played", id, e);
    });
    audio.onerror = () => {
      const fallback = files.get(id);
      if (audio.getAttribute("src") === fallback) return;
      audio.src = fallback;
      start();
    };
    if (audio.setSinkId) audio.setSinkId(setting("audio.output")).catch(() => {});
    start();
    return () => {
      audio.onerror = null;
      audio.pause();
      audio.removeAttribute("src");
      audio.load();
    };
  }

  /* The sounds of a call in progress: the song when someone calls you, the ringback while you wait to be answered, and
     soft beeps when a second call arrives during a conversation. */
  AV.ringtone = (function () {
    let playing = null;
    function stop(kind) {
      if (!playing || (kind && playing.kind !== kind)) return;
      const current = playing;
      playing = null;
      current.release();
    }
    function start(kind) {
      if (DISTURBING.has(kind) && AV.notify.dnd()) { stop(); return; }
      if (playing && playing.kind === kind) return;
      stop();
      const preference = sounds.preference(kind);
      if (setting("sounds.ring") !== "true" || preference.src === "off") return;
      sounds.stopPreview();
      playing = { kind, release: loop(kind, preference) };
    }
    return { start, stop, active: () => (playing ? playing.kind : null) };
  })();

  const lastPlayed = new Map();

  AV.sound = function (id) {
    if (setting("sounds.enabled") !== "true" || !files.has(id) || RINGS.has(id)) return;
    if (AMBIENT.has(id) && AV.rtc && AV.rtc.deafened) return;
    if (DISTURBING.has(id) && AV.notify.dnd()) return;
    const preference = sounds.preference(id);
    if (preference.src === "off") return;
    const now = performance.now();
    if (now - (lastPlayed.get(id) ?? -Infinity) < (MIN_GAP_MS[id] ?? DEFAULT_GAP_MS)) return;
    lastPlayed.set(id, now);
    playOnce(id, preference);
  };

  /* ---- listening from the settings: plays even with the sounds off, because the person asked for it ---- */

  let stopCurrent = null;
  let previewTimer = 0;

  sounds.stopPreview = function () {
    clearTimeout(previewTimer);
    if (stopCurrent) stopCurrent();
    stopCurrent = null;
  };

  /* A custom file by itself (not yet chosen for an event) is heard through `url`. */
  sounds.preview = function (id, preference) {
    sounds.stopPreview();
    if (preference.src === "off") return;
    if (!RINGS.has(id)) { playOnce(id, preference); return; }
    stopCurrent = loop(id, preference);
    previewTimer = setTimeout(sounds.stopPreview, PREVIEW_MS);
  };
})();
