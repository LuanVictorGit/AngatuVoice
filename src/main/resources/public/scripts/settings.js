"use strict";
/* The settings panel: every control maps one-to-one to a key of the server's allow-list. */
(function () {
  const E = AV.el;
  const UPDATE_TEXT = {
    idle: "Aguardando a primeira verificação.",
    checking: "Verificando atualizações…",
    current: "O Angatu Voice está atualizado.",
    available: "Há uma nova versão disponível.",
    downloading: "Baixando a atualização…",
    validating: "Validando o pacote…",
    ready: "Atualização pronta para instalar.",
    installing: "Preparando a instalação…",
    restarting: "Reiniciando o aplicativo…",
    updated: "Atualização concluída.",
    failed: "Falha na atualização.",
    rolledback: "A versão anterior foi restaurada.",
    "installer-required": "Esta versão exige um novo instalador.",
  };
  const KEY_TOKENS = {
    Space: "SPACE", Enter: "ENTER", Tab: "TAB", Backquote: "BACKQUOTE", Minus: "MINUS", Equal: "EQUALS", ArrowUp: "UP",
    ArrowDown: "DOWN", ArrowLeft: "LEFT", ArrowRight: "RIGHT", Home: "HOME", End: "END", PageUp: "PAGE_UP",
    PageDown: "PAGE_DOWN", Insert: "INSERT", Delete: "DELETE", CapsLock: "CAPS_LOCK", Backslash: "BACK_SLASH",
    Semicolon: "SEMICOLON", Quote: "QUOTE", Comma: "COMMA", Period: "PERIOD", Slash: "SLASH",
    BracketLeft: "OPEN_BRACKET", BracketRight: "CLOSE_BRACKET",
  };
  let panel = null;
  let release = null;
  let current = "app";
  let drawing = 0;
  let stopMicTest = null;
  let stopCameraTest = null;
  let stopCapture = null;

  const value = (key) => AV.state.settings[key];

  async function save(key, next) {
    const before = value(key);
    AV.state.settings[key] = next;
    try {
      await AV.api("PUT", "/api/settings", { [key]: next });
      AV.applySettings(key);
    } catch (e) {
      AV.state.settings[key] = before;
      AV.fail(e);
      render();
    }
  }

  function row(title, desc, control) {
    return E("div", { class: "row" }, E("div", { class: "row-text min-w-0" }, E("div", { class: "font-semibold" }, title), desc && E("small", {}, desc)), control);
  }

  function toggle(key, title, desc, disabled) {
    const input = E("input", { type: "checkbox", "aria-label": title, disabled: disabled || false, onchange: (e) => save(key, String(e.target.checked)) });
    input.checked = value(key) === "true";
    return row(title, desc, E("label", { class: "switch" }, input, E("span")));
  }

  function select(key, title, desc, options, after) {
    const node = E("select", { class: "input w-56", "aria-label": title, onchange: (e) => save(key, e.target.value).then(after) },
      options.map(([v, label]) => E("option", { value: v, selected: v === value(key) }, label)));
    return row(title, desc, node);
  }

  function range(key, title, desc, min, max, unit, step, preview) {
    const out = E("span", { class: "mono w-14 text-right" }, value(key) + unit);
    const input = E("input", { type: "range", min, max, step: step || 1, class: "w-44", "aria-label": title,
      oninput: (e) => { out.textContent = e.target.value + unit; if (preview) preview(e.target.value); },
      onchange: (e) => save(key, e.target.value) });
    input.value = value(key);
    return row(title, desc, E("div", { class: "flex items-center gap-3" }, input, out));
  }

  function hotkey(key, title, desc) {
    const button = E("button", { class: "btn w-44 mono", "aria-label": title });
    const show = () => { button.textContent = value(key) || "Não definido"; };
    show();
    button.addEventListener("click", () => {
      if (stopCapture) stopCapture();
      button.textContent = "Pressione as teclas…";
      const onKey = (e) => {
        e.preventDefault();
        if (["Control", "Shift", "Alt", "Meta"].includes(e.key)) return;
        stopCapture();
        if (e.key === "Escape") { show(); return; }
        if (e.key === "Backspace") { save(key, "").then(show); return; }
        const token = tokenOf(e.code);
        if (!token) { AV.toast("Essa tecla não pode ser usada como atalho.", "error"); show(); return; }
        const mods = [e.ctrlKey && "Ctrl", e.altKey && "Alt", e.shiftKey && "Shift", e.metaKey && "Meta"].filter(Boolean);
        const combo = [...mods, token].join("+");
        const clash = HOTKEYS.find((a) => "hotkeys." + a !== key && value("hotkeys." + a) === combo);
        if (clash) { AV.toast("Essas teclas já são usadas por outro atalho.", "error"); show(); return; }
        save(key, [...mods, token].join("+")).then(show);
      };
      stopCapture = () => { document.removeEventListener("keydown", onKey, true); stopCapture = null; show(); };
      document.addEventListener("keydown", onKey, true);
    });
    return row(title, desc, button);
  }

  function tokenOf(code) {
    if (/^Key[A-Z]$/.test(code)) return code.slice(3);
    if (/^Digit\d$/.test(code)) return code.slice(5);
    if (/^F([1-9]|1\d|2[0-4])$/.test(code)) return code;
    return KEY_TOKENS[code] || null;
  }

  async function devices() {
    let list = await navigator.mediaDevices.enumerateDevices();
    if (list.some((d) => d.kind === "audioinput" && !d.label)) {
      try { (await AV.capture({ audio: true })).getTracks().forEach((t) => t.stop()); } catch (e) { return list; }
      list = await navigator.mediaDevices.enumerateDevices();
    }
    return list;
  }

  async function audioTab(body) {
    const list = await devices();
    const opts = (kind) => [["", "Padrão do sistema"], ...list.filter((d) => d.kind === kind && d.deviceId !== "default" && d.deviceId !== "communications")
      .map((d) => [d.deviceId, d.label || "Dispositivo sem nome"])];
    body.append(
      select("audio.input", "Microfone", "O dispositivo usado nas chamadas.", opts("audioinput")),
      select("audio.output", "Saída de áudio", "Onde você ouve as pessoas.", opts("audiooutput")),
      range("audio.inputVolume", "Volume de entrada", "Ganho aplicado ao seu microfone.", 0, 200, "%"),
      range("audio.outputVolume", "Volume de saída", "Volume geral da chamada.", 0, 200, "%"),
      range("audio.sensitivity", "Sensibilidade do microfone", "Quanto mais alta, mais fácil é abrir o microfone. Em 100%, ele fica sempre aberto.", 0, 100, "%"),
      toggle("audio.ptt", "Apertar para falar", "Só transmite enquanto o atalho estiver pressionado."),
      E("p", { class: "py-3 text-sm text-muted" }, "As teclas de apertar para falar ficam na aba Atalhos."),
      toggle("audio.echo", "Cancelamento de eco", "Evita que sua voz volte pelas caixas de som."),
      toggle("audio.noise", "Supressão de ruído", "Reduz ruídos constantes, como ventilador e teclado."),
      micTest());
  }

  function micTest() {
    const meter = E("i");
    const status = E("small", { class: "text-muted" }, "Fale para ver o nível do microfone.");
    const start = E("button", { class: "btn" }, "Testar microfone");
    const chime = E("button", { class: "btn" }, "Testar áudio");
    let running = null;
    let loopback = false;
    const loopbackToggle = E("input", {
      type: "checkbox",
      "aria-label": "Escutar o próprio áudio",
      onchange: (e) => {
        loopback = e.target.checked;
        if (running && running.monitorGain) {
          running.monitorGain.gain.value = loopback ? 1 : 0;
        }
      }
    });
    const loopbackOption = E("label", { class: "flex cursor-pointer flex-wrap items-center gap-2 text-sm pointer-coarse:min-h-11" },
      loopbackToggle,
      E("span", { class: "font-semibold" }, "Escutar o próprio áudio"),
      E("span", { class: "text-xs text-muted" }, "(ideal usar fones de ouvido para evitar microfonia)")
    );
    const stop = () => {
      if (!running) return;
      running.stream.getTracks().forEach((t) => t.stop());
      running.ctx.close();
      cancelAnimationFrame(running.frame);
      running = null;
      meter.style.width = "0";
      start.textContent = "Testar microfone";
    };
    stopMicTest = stop;
    start.addEventListener("click", async () => {
      if (running) { stop(); return; }
      try {
        const device = value("audio.input");
        const stream = await AV.capture({ audio: { deviceId: device ? { exact: device } : undefined,
          echoCancellation: value("audio.echo") === "true", noiseSuppression: value("audio.noise") === "true" } });
        const ctx = new AudioContext();
        const analyser = ctx.createAnalyser();
        const gain = ctx.createGain();
        gain.gain.value = Number(value("audio.inputVolume")) / 100;
        ctx.createMediaStreamSource(stream).connect(gain);
        gain.connect(analyser);
        const monitorGain = ctx.createGain();
        monitorGain.gain.value = loopback ? 1 : 0;
        gain.connect(monitorGain);
        monitorGain.connect(ctx.destination);
        if (ctx.setSinkId) await ctx.setSinkId(value("audio.output") || "").catch(() => {});
        const buffer = new Float32Array(analyser.fftSize);
        running = { stream, ctx, frame: 0, monitorGain };
        const tick = () => {
          analyser.getFloatTimeDomainData(buffer);
          let sum = 0;
          for (const v of buffer) sum += v * v;
          meter.style.width = Math.min(100, Math.sqrt(sum / buffer.length) * 400) + "%";
          running.frame = requestAnimationFrame(tick);
        };
        tick();
        start.textContent = "Parar teste";
        status.textContent = "O microfone está captando.";
      } catch (e) {
        status.textContent = "Não foi possível acessar o microfone selecionado.";
      }
    });
    chime.addEventListener("click", async () => {
      const ctx = new AudioContext();
      if (ctx.setSinkId) await ctx.setSinkId(value("audio.output") || "").catch(() => {});
      const gain = ctx.createGain();
      gain.gain.value = 0.18 * Number(value("audio.outputVolume")) / 100;
      gain.connect(ctx.destination);
      [523.25, 659.25].forEach((freq, i) => {
        const osc = ctx.createOscillator();
        osc.frequency.value = freq;
        osc.connect(gain);
        osc.start(ctx.currentTime + i * 0.22);
        osc.stop(ctx.currentTime + i * 0.22 + 0.2);
      });
      setTimeout(() => ctx.close(), 900);
    });
    return E("div", { class: "row flex-col items-stretch gap-2" }, E("div", { class: "font-semibold" }, "Teste de microfone e áudio"),
      E("div", { class: "meter" }, meter), status, loopbackOption, E("div", { class: "flex gap-2 pt-1" }, start, chime));
  }

  /* ---- appearance ---- */

  const THEMES = [["dark", "Escuro"], ["light", "Claro"], ["midnight", "Meia-noite"]];
  const ACCENTS = [["amber", "Âmbar"], ["coral", "Coral"], ["pink", "Rosa"], ["violet", "Violeta"], ["blue", "Azul"], ["teal", "Turquesa"], ["green", "Verde"]];

  /* Radio buttons with a face of their own: the browser already gives them arrows, focus and the group name. */
  function choices(key, title, options, face, after) {
    return E("div", { class: "row flex-col !items-stretch" }, E("div", { class: "font-semibold", id: "label-" + key }, title),
      E("div", { class: "choice-group" + (key === "theme" ? " themes" : ""), role: "radiogroup", "aria-labelledby": "label-" + key }, options.map(([v, label]) => {
        const input = E("input", { type: "radio", name: key, value: v, "aria-label": label, onchange: () => { save(key, v); if (after) after(v); } });
        input.checked = value(key) === v;
        return E("label", { class: "choice", title: label }, input, face(v, label));
      })));
  }

  function appearanceTab(body) {
    const themeFace = (v, label) => E("span", { class: "theme-card", "data-theme": v, "data-accent": value("ui.accent"), "aria-hidden": "true" },
      E("span", { class: "theme-sample" }, E("i"), E("span", {}, E("b"), E("b"))), label);
    const accentFace = (v) => E("span", { class: "swatch", "data-accent": v, "aria-hidden": "true" }, AV.icon("check", "ic-sm"));
    const showAccent = (v) => body.querySelectorAll(".theme-card").forEach((card) => { card.dataset.accent = v; });
    const gifNote = AV.display.gifMode() === "hover" ? "só com o mouse em cima" : "sempre animados";
    body.append(
      choices("theme", "Tema", THEMES, themeFace),
      choices("ui.accent", "Cor de destaque", ACCENTS, accentFace, showAccent),
      range("ui.fontScale", "Tamanho da fonte", "Vale para os textos do aplicativo inteiro.", 90, 125, "%", 5,
        (v) => AV.display.apply({ ...AV.state.settings, "ui.fontScale": v })),
      E("p", { class: "type-sample mt-1 mb-2 text-sm" }, E("b", {}, "Amostra: "), "é assim que as mensagens aparecem na conversa."),
      select("ui.density", "Densidade", "Compacta mostra mais mensagens e conversas na mesma tela.", [["comfortable", "Confortável"], ["compact", "Compacta"]]),
      toggle("ui.reduceMotion", "Reduzir movimento", "Desliga animações e transições. O modo leve e a opção de acessibilidade do Windows fazem o mesmo."),
      E("h3", { class: "mt-6 mb-1 font-bold" }, "Desempenho"),
      select("ui.performance", "Modo de desempenho", "O modo leve corta animações, sombras e transições e guarda menos mensagens na tela. No automático, este computador usa o modo "
        + (AV.display.weakMachine ? "leve." : "completo."), [["auto", "Automático"], ["full", "Completo"], ["light", "Leve"]], render),
      select("ui.gifs", "GIFs animados", "Fora da tela ou com a janela sem foco, eles sempre ficam parados. Agora: " + (value("ui.gifs") === "never" ? "sempre parados" : gifNote) + ".",
        [["", "Automático"], ["always", "Sempre animados"], ["hover", "Só com o mouse em cima"], ["never", "Sempre parados"]], render));
  }

  /* Listing never opens the camera; only the test does, and leaving the tab releases it. */
  function cameraSection() {
    const preview = AV.camera.preview();
    const picker = E("select", { class: "input w-56", "aria-label": "Câmera" });
    const button = E("button", { class: "btn" });
    let testing = false;
    const draw = () => {
      AV.fill(button, AV.icon(testing ? "camera-off" : "camera", "ic-sm"), testing ? "Parar teste" : "Testar câmera");
      preview.node.hidden = !testing;
    };
    const run = async () => {
      await preview.show(value("video.camera"));
      // The names of the cameras only show once one was opened.
      await AV.camera.fillSelect(picker, () => value("video.camera"));
    };
    button.addEventListener("click", () => {
      testing = !testing;
      draw();
      if (testing) run(); else preview.stop();
    });
    picker.addEventListener("change", () => save("video.camera", picker.value).then(() => { if (testing) run(); }));
    stopCameraTest = () => { testing = false; preview.stop(); };
    AV.camera.fillSelect(picker, () => value("video.camera"));
    draw();
    const automatic = AV.display.light() ? "leve" : "média";
    return [
      row("Dispositivo", "Usado quando você liga a câmera em uma chamada. Ela nunca liga sozinha.", picker),
      select("video.cameraQuality", "Qualidade da câmera", "Reduz sozinha com computador ou rede lentos e em chamadas com muita gente.",
        [["auto", "Automática (aqui: " + automatic + ")"], ["low", "Leve: 320×240 a 15 FPS"], ["medium", "Média: 640×360 a 24 FPS"], ["high", "Alta: 1280×720 a 30 FPS"]]),
      toggle("video.receiveCameras", "Receber vídeo das câmeras", "Desligado, você não vê as câmeras das outras pessoas, o que poupa o computador e a internet. A sua continua funcionando."),
      E("div", { class: "row flex-col !flex-nowrap !items-stretch gap-3" }, E("div", { class: "flex flex-wrap items-center justify-between gap-3" },
        E("div", { class: "row-text min-w-0" }, E("div", { class: "font-semibold" }, "Teste da câmera"), E("small", {}, "Só você vê, espelhada.")), button), preview.node),
    ];
  }

  function videoTab(body) {
    const monitors = (AV.state.monitors || []).map((m, i) => [String(i), "Monitor " + (i + 1) + (m.primary ? " (principal)" : "")]);
    body.append(
      E("h3", { class: "mt-2 mb-1 font-bold" }, "Câmera"),
      ...cameraSection(),
      E("h3", { class: "mt-8 mb-1 font-bold" }, "Compartilhamento de tela"),
      select("video.monitor", "Monitor", "Qual tela você compartilha.", monitors.length ? monitors : [["0", "Monitor 1"]]),
      select("video.resolution", "Resolução", "A resolução máxima da transmissão. A proporção da tela é sempre preservada.", [["720", "720p"], ["1080", "1080p Full HD"], ["1440", "1440p Quad HD"], ["native", "Original da tela"]]),
      select("video.fps", "Quadros por segundo", "60 FPS exige um computador e uma conexão que aguentem.", [["30", "30 FPS"], ["60", "60 FPS"]]),
      select("video.priority", "Prioridade", "Nitidez deixa textos e detalhes legíveis. Fluidez favorece jogos e vídeos com muito movimento.", [["detail", "Nitidez"], ["motion", "Fluidez"]]),
      toggle("video.auto", "Qualidade automática", "Reduz a resolução só para quem está com a rede ruim e volta quando melhora."),
      select("video.bitrate", "Taxa de bits máxima", "Automática respeita a resolução escolhida.", [["0", "Automática"], ["3000", "3 Mbps"], ["5000", "5 Mbps"], ["8000", "8 Mbps"], ["12000", "12 Mbps"], ["20000", "20 Mbps"], ["30000", "30 Mbps"]]),
      toggle("video.systemAudio", "Compartilhar áudio do sistema", "Envia o som do computador junto com a tela. O microfone continua separado e obedece ao botão de silenciar."));
  }

  /* ---- sounds: what each event plays ---- */

  const SOUND_ACCEPT = "audio/wav,audio/mpeg,audio/ogg,audio/flac,audio/mp4,.wav,.mp3,.ogg,.flac,.m4a";
  const SOUND_NAME_MAX = 80;
  // The same slack the app gives: encoders pad the end of a file.
  const DURATION_SLACK_S = 0.5;
  const seconds = (s) => s.toLocaleString("pt-BR", { maximumFractionDigits: 1 }) + " s";

  function savePreference(id, preference) {
    const all = AV.sounds.preferences();
    if (preference.src === "default" && preference.volume === 100) delete all[id];
    else all[id] = preference;
    return save("sounds.events", JSON.stringify(all));
  }

  /* The page checks the length before sending, since the app can only read it from some headers. Only the call
     ringtone takes a long file; a short one is kept as an ordinary sound, usable anywhere. */
  async function uploadSound(file, allowRing, limits) {
    const largest = limits[allowRing ? "ring" : "alert"];
    const tooBig = (limit) => "O arquivo passa de " + AV.bytes(limit.bytes) + ". Escolha um menor.";
    if (file.size > largest.bytes) throw new Error(tooBig(largest));
    let length;
    try {
      length = (await new OfflineAudioContext(1, 1, 44100).decodeAudioData(await file.arrayBuffer())).duration;
    } catch (e) {
      throw new Error("Não foi possível tocar este áudio neste computador. Use um arquivo WAV, MP3, OGG ou FLAC.");
    }
    const long = file.size > limits.alert.bytes || length > limits.alert.seconds + DURATION_SLACK_S;
    const kind = allowRing && long ? "ring" : "alert";
    if (file.size > limits[kind].bytes) throw new Error(tooBig(limits[kind]));
    if (length > limits[kind].seconds + DURATION_SLACK_S) throw new Error("O áudio tem " + seconds(length) + " e o limite é de " + limits[kind].seconds + " s.");
    const name = file.name.replace(/\.[^.]*$/, "").replace(/[\u0000-\u001f\u007f-\u009f]/g, "").trim()
      .slice(0, SOUND_NAME_MAX).replace(/[\ud800-\udbff]$/, "") || "Meu som";
    let response;
    try {
      response = await fetch("/api/sounds/" + crypto.randomUUID(), { method: "PUT", body: file,
        headers: { "Content-Type": "application/octet-stream", "X-Sound-Name": AV.headerText(name), "X-Sound-Kind": kind } });
    } catch (e) {
      throw new Error("Sem conexão com o aplicativo.");
    }
    // Refusals come back as plain text or as JSON, depending on who refused.
    const text = await response.text();
    let answer = null;
    try { answer = JSON.parse(text); } catch (e) { /* plain text */ }
    if (!response.ok) throw new Error((answer && (answer.title || answer.message)) || (text.length < 200 && text) || "Não foi possível guardar este arquivo.");
    return answer;
  }

  function soundRow(id, label, library) {
    const ring = id === "incoming";
    const preference = AV.sounds.preference(id);
    const own = (library ? library.sounds : []).filter((sound) => ring || sound.kind === "alert");
    const option = ([text, v]) => E("option", { value: v }, text);
    const group = (title, list) => list.length > 0 && E("optgroup", { label: title }, list.map(option));
    const select = E("select", { class: "input min-w-0 flex-1 basis-48", "aria-label": "Som: " + label,
      onchange: (e) => savePreference(id, { src: e.target.value, volume: AV.sounds.preference(id).volume }).then(render) },
    option(["Padrão da Angatu", "default"]), AV.sounds.alternatives(id).map(option), group("Outros sons da Angatu", AV.sounds.others(id)),
    group("Seus arquivos", own.map((sound) => [sound.name, "custom:" + sound.id])), option(["Desligado", "off"]));
    select.value = [...select.options].some((o) => o.value === preference.src) ? preference.src : "default";
    const off = select.value === "off";
    const shown = E("span", { class: "mono w-11 text-right" }, preference.volume + "%");
    const volume = E("input", { type: "range", min: 0, max: 100, step: 5, class: "min-w-0 flex-1 sm:w-28 sm:flex-none", "aria-label": "Volume: " + label, disabled: off,
      oninput: (e) => { shown.textContent = e.target.value + "%"; },
      onchange: (e) => savePreference(id, { src: AV.sounds.preference(id).src, volume: Number(e.target.value) }).then(render) });
    volume.value = preference.volume;
    const iconButton = (icon, text, run, disabled) => E("button", { class: "btn btn-ghost btn-icon", title: text, "aria-label": text + ": " + label, disabled: disabled || false, onclick: run }, AV.icon(icon, "ic-sm"));
    const file = E("input", { type: "file", accept: SOUND_ACCEPT, hidden: true, "aria-label": "Arquivo para: " + label });
    file.addEventListener("change", async () => {
      const chosen = file.files[0];
      file.value = "";
      if (!chosen) return;
      try {
        const saved = await uploadSound(chosen, ring, library.limits);
        await savePreference(id, { src: "custom:" + saved.id, volume: AV.sounds.preference(id).volume });
        AV.toast("Som guardado e escolhido para este aviso.", "ok");
        render();
      } catch (e) { AV.fail(e); }
    });
    const changed = preference.src !== "default" || preference.volume !== 100;
    // A column that may not wrap: wrapping columns measure the controls narrow and leave a hole under the name.
    return E("div", { class: "row flex-col !flex-nowrap !items-stretch gap-1", dataset: { sound: id } },
      E("div", { class: "font-semibold" }, label),
      E("div", { class: "flex flex-wrap items-center gap-2" }, select, E("div", { class: "flex min-w-0 flex-1 basis-32 items-center gap-2 sm:flex-none sm:basis-auto" }, volume, shown),
        E("div", { class: "ml-auto flex items-center gap-1" },
          iconButton("play", "Ouvir", () => AV.sounds.preview(id, AV.sounds.preference(id)), off),
          library && iconButton("paperclip", "Enviar um arquivo seu", () => file.click()),
          iconButton("refresh", "Restaurar o padrão", () => savePreference(id, { src: "default", volume: 100 }).then(render), !changed)),
        file));
  }

  function ownSounds(library) {
    const chosen = AV.sounds.preferences();
    const list = library.sounds.map((sound) => {
      const src = "custom:" + sound.id;
      const used = Object.keys(chosen).filter((id) => chosen[id] && chosen[id].src === src).map((id) => AV.sounds.label(id)).filter(Boolean);
      const facts = [sound.durationMs ? seconds(sound.durationMs / 1000) : "", AV.bytes(sound.size), used.length ? "em: " + used.join(", ") : "sem uso"].filter(Boolean).join(" · ");
      return E("div", { class: "row !flex-nowrap" },
        E("div", { class: "min-w-0 flex-1" }, E("div", { class: "truncate font-semibold" }, sound.name), E("small", { class: "block text-muted" }, facts)),
        E("div", { class: "flex flex-none gap-1" },
          E("button", { class: "btn btn-ghost btn-icon", title: "Ouvir", "aria-label": "Ouvir " + sound.name,
            onclick: () => AV.sounds.preview(sound.kind === "ring" ? "incoming" : "message", { src, volume: 100 }) }, AV.icon("play", "ic-sm")),
          E("button", { class: "btn btn-ghost btn-icon text-danger", title: "Apagar", "aria-label": "Apagar " + sound.name, onclick: async () => {
            if (!(await AV.confirm("Apagar " + sound.name + "?", used.length ? "Os avisos que usam este arquivo voltam ao som padrão." : "O arquivo sai deste computador.", "Apagar", true))) return;
            try {
              AV.sounds.stopPreview();
              const answer = await AV.api("DELETE", "/api/sounds/" + sound.id);
              AV.state.settings["sounds.events"] = answer.events;
              render();
            } catch (e) { AV.fail(e); }
          } }, AV.icon("trash", "ic-sm"))));
    });
    const limits = library.limits;
    return [E("h3", { class: "mt-8 mb-1 font-bold" }, "Seus arquivos (" + library.sounds.length + " de " + limits.files + ")"),
      E("p", { class: "mb-2 text-sm text-muted" }, "WAV, MP3, OGG, FLAC ou M4A de até " + AV.bytes(limits.alert.bytes) + " e " + limits.alert.seconds
        + " s; o toque de chamada aceita até " + AV.bytes(limits.ring.bytes) + " e " + limits.ring.seconds + " s. Ficam só neste computador."),
      list.length ? E("div", { class: "card px-4" }, list) : E("p", { class: "text-muted" }, "Nenhum arquivo enviado ainda.")];
  }

  async function soundsTab(body) {
    const library = await AV.api("GET", "/api/sounds").catch((e) => { console.warn("own sounds unavailable", e); return null; });
    // E() skips what is false; append() would write it on the page.
    body.append(...[
      toggle("sounds.enabled", "Sons do aplicativo", "Avisos de microfone, fone, chamadas, transmissões, mensagens e erros. Ensurdecido, você não ouve os avisos sobre outras pessoas nem as mensagens."),
      toggle("sounds.ring", "Toque de chamada", "A música quando alguém chama você, o tom de chamada enquanto você espera e os bipes de uma segunda chamada."),
      range("sounds.volume", "Volume geral dos sons", "Cada aviso ainda tem o próprio volume logo abaixo.", 0, 100, "%"),
      E("div", { class: "row" }, E("div", { class: "row-text" }, E("div", { class: "font-semibold" }, "Restaurar todos os sons"), E("small", {}, "Volta cada aviso ao som da Angatu, no volume cheio. Seus arquivos continuam guardados.")),
        E("button", { class: "btn", disabled: !Object.keys(AV.sounds.preferences()).length, onclick: () => save("sounds.events", "{}").then(render) }, "Restaurar")),
      !library && E("p", { class: "mt-3 text-sm text-danger", role: "status" }, "Não foi possível ler os seus arquivos de som agora."),
      ...AV.sounds.groups.flatMap(([group, events]) => [E("h3", { class: "mt-8 mb-1 font-bold" }, group),
        E("div", { class: "card px-4" }, events.map(([id, label]) => soundRow(id, label, library)))]),
      ...(library ? ownSounds(library) : [])].filter(Boolean));
  }

  function photoRow() {
    const preview = E("div", { class: "flex items-center gap-4" });
    const input = E("input", { type: "file", accept: "image/png,image/jpeg,image/webp,image/gif", class: "hidden", "aria-label": "Escolher foto" });
    const draw = () => AV.fill(preview, AV.avatar(AV.state.me.id, AV.state.me.name, "avatar-lg"),
      E("div", { class: "flex flex-wrap gap-2" },
        E("button", { class: "btn", onclick: () => input.click() }, "Escolher foto"),
        AV.state.me.avatar && E("button", { class: "btn btn-ghost", onclick: () => upload("") }, "Remover")));
    const upload = async (data) => {
      try {
        await AV.api("PUT", "/api/me/avatar", { data });
        await AV.refresh();
        draw();
        AV.toast(data ? "Foto atualizada." : "Foto removida.", "ok");
      } catch (e) { AV.fail(e); }
    };
    input.addEventListener("change", async () => {
      const file = input.files[0];
      input.value = "";
      if (!file) return;
      if (file.size > 5 * 1024 * 1024) { AV.toast("Escolha uma imagem de até 5 MB.", "error"); return; }
      try { upload(await AV.cropToWebp(file)); } catch (e) { AV.toast("Não foi possível ler essa imagem.", "error"); }
    });
    draw();
    return row("Foto de perfil", "Recortada em quadrado e reduzida antes de ser enviada aos outros participantes.", E("div", {}, preview, input));
  }

  function appTab(body) {
    const name = E("input", { class: "input w-56", maxlength: 32, value: AV.state.me.name, "aria-label": "Seu nome" });
    name.addEventListener("change", async () => {
      try { await AV.api("PUT", "/api/me", { name: name.value }); AV.toast("Nome atualizado. Ele aparece para os outros na próxima conexão.", "ok"); AV.refresh(); } catch (e) { AV.fail(e); }
    });
    body.append(
      photoRow(),
      row("Seu nome", "É como os outros participantes veem você.", name),
      select("presence.idleMinutes", "Ficar ausente automaticamente", "Sem usar o teclado e o mouse por esse tempo, você aparece como ausente, e volta ao normal assim que usar de novo. Em chamada, nada muda.",
        [["0", "Nunca"], ["5", "Depois de 5 minutos"], ["10", "Depois de 10 minutos"], ["15", "Depois de 15 minutos"], ["30", "Depois de 30 minutos"]]),
      toggle("autostart", "Iniciar com o Windows", AV.state.autostartAvailable ? "O aplicativo abre com a janela principal e já se conecta à rede quando você entra no Windows." : "Disponível apenas na versão instalada.", !AV.state.autostartAvailable),
      toggle("startMinimized", "Iniciar escondido na bandeja", "Abre sem mostrar a janela, mas já conectado e recebendo chamadas."),
      toggle("minimizeToTray", "Minimizar para a bandeja", "Ao minimizar, a janela sai também da barra de tarefas e fica só na bandeja."),
      toggle("closeToTray", "Fechar para a bandeja", "O botão de fechar só esconde a janela, e você continua recebendo chamadas. Para encerrar de verdade, use Sair no ícone da bandeja."),
      toggle("overlay.enabled", "Mostrar quem está falando no canto da tela", "Durante uma chamada, com o Angatu Voice em segundo plano, um aviso discreto mostra quem fala."),
      toggle("overlay.transparent", "Fundo transparente nos avisos", "Remove a caixa escura de fundo, exibindo apenas as fotos e os nomes sobre a tela."),
      select("overlay.corner", "Posição do aviso", "", [["tr", "Canto superior direito"], ["tl", "Canto superior esquerdo"], ["br", "Canto inferior direito"], ["bl", "Canto inferior esquerdo"]]));
  }

  /* ---- notifications ---- */

  const QUIETER = { none: "Sem notificações", mentions: "Só menções" };

  /* The conversations and servers that notify less than everything, as the "notify.chats" setting keeps them. */
  function quietChats() {
    let rules = {};
    try { rules = JSON.parse(value("notify.chats") || "{}") || {}; } catch (e) { console.warn("broken notification rules", e); }
    return Object.entries(rules).filter(([, level]) => QUIETER[level]).map(([id, level]) => {
      const name = AV.chatName(id);
      return { id, level, name: name || (id.startsWith("s_") ? "Servidor de que você não participa" : "Conversa fora da sua lista"), unknown: !name };
    }).sort((a, b) => Number(a.unknown) - Number(b.unknown) || a.name.localeCompare(b.name, "pt-BR"));
  }

  function quietRow(item) {
    return E("div", { class: "row !flex-nowrap" },
      E("div", { class: "min-w-0 flex-1" }, E("div", { class: "truncate font-semibold" }, item.name),
        E("small", { class: "block text-muted" }, QUIETER[item.level]), item.unknown && E("small", { class: "mono block truncate text-faint" }, item.id)),
      E("button", { class: "btn flex-none", "aria-label": "Reativar as notificações de " + item.name,
        onclick: async () => {
          await AV.notify.set(item.id, "all");
          await render();
          // The row left the list: the keyboard goes on to the next one, or back to the tab.
          const next = panel && (panel.querySelector('[data-content] [aria-label^="Reativar"]') || panel.querySelector('[role="tab"][aria-selected="true"]'));
          if (next) next.focus({ preventScroll: true });
        } }, "Reativar"));
  }

  function notificationsTab(body) {
    const quiet = quietChats();
    body.append(...[
      AV.notify.dnd() && E("p", { class: "mb-2 rounded-md border border-line bg-bg1 p-3 text-sm", role: "status" },
        "Seu status é Não perturbe: balões, toques e sons de mensagem ficam silenciados até você mudar o status."),
      toggle("notifications", "Notificações do Windows", "Avisa sobre mensagens e entradas quando a janela está em segundo plano."),
      toggle("privacy.preview", "Mostrar o texto nas notificações", "Desligado, a notificação só diz que chegou uma mensagem."),
      toggle("notify.sounds", "Sons de mensagens", "Toca um som quando chega mensagem, menção ou conversa privada. Os sons de chamada e os demais ficam na aba Sons."),
      E("h3", { class: "mt-8 mb-1 font-bold" }, "Conversas e servidores silenciados"),
      E("p", { class: "mb-2 text-sm text-muted" }, "Para silenciar, use o menu da conversa ou do servidor. Aqui você volta a receber tudo."),
      quiet.length ? E("div", { class: "card px-4" }, quiet.map(quietRow)) : E("p", { class: "text-muted" }, "Nada silenciado: todas as conversas notificam normalmente."),
    ].filter(Boolean));
  }

  const HOTKEYS = ["ptt", "mic", "deafen", "muteAll", "call", "share", "show"];

  function hotkeysTab(body) {
    body.append(
      E("p", { class: "mb-2 text-sm text-muted" }, "Funcionam em qualquer janela, até com o Angatu Voice minimizado. Clique em um atalho e pressione as teclas; Backspace remove e Esc cancela."),
      hotkey("hotkeys.mic", "Silenciar ou ativar o microfone", "Liga e desliga o seu microfone."),
      hotkey("hotkeys.deafen", "Silenciar ou ativar o áudio", "Corta o som da chamada para você. Ao ativar de novo, o som volta."),
      hotkey("hotkeys.ptt", "Apertar para falar", "Só transmite enquanto as teclas estiverem pressionadas. Ative em Áudio."),
      hotkey("hotkeys.muteAll", "Silenciar todos", "Corta o som de todas as pessoas sem desligar o seu microfone."),
      hotkey("hotkeys.call", "Entrar ou sair da chamada", "Usa a última conversa aberta."),
      hotkey("hotkeys.share", "Compartilhar ou parar de compartilhar a tela", "Funciona durante uma chamada."),
      hotkey("hotkeys.show", "Abrir o Angatu Voice", "Traz a janela para a frente."),
      E("div", { class: "row" }, E("div", { class: "row-text" }, E("div", { class: "font-semibold" }, "Restaurar atalhos padrão"), E("small", {}, "Volta ao conjunto original de teclas.")),
        E("button", { class: "btn", onclick: async () => {
          const defaults = { "hotkeys.mic": "Ctrl+Shift+M", "hotkeys.deafen": "Ctrl+Shift+D", "hotkeys.ptt": "", "hotkeys.muteAll": "", "hotkeys.call": "", "hotkeys.share": "", "hotkeys.show": "" };
          try { await AV.api("PUT", "/api/settings", defaults); Object.assign(AV.state.settings, defaults); render(); } catch (e) { AV.fail(e); }
        } }, "Restaurar")));
  }

  function networkTab(body) {
    const n = AV.state.net;
    body.append(E("div", { class: "mb-3" },
      E("div", { class: "font-semibold" }, "Servidor do Angatu Voice"),
      E("div", { class: "text-sm text-muted" }, n.connected ? "Conectado. Mensagens, voz e tela passam pelo servidor." : "Sem conexão. O aplicativo continua tentando sozinho.")));
    body.append(row("Mensagens no servidor", "Todas as conversas ficam no servidor e aparecem igual em qualquer computador com a sua identidade. Nada é apagado sozinho: só o administrador apaga mensagens.", E("span", { class: "chip" }, n.connected ? "Conectado" : "Offline")));

    const peers = AV.state.peers;
    body.append(E("h3", { class: "mt-6 mb-2 font-bold" }, "Participantes conhecidos (" + peers.filter((p) => p.online).length + " online)"),
      peers.length ? E("div", { class: "card px-4" }, peers.map((p) => E("div", { class: "row" },
        E("div", { class: "flex items-center gap-3" }, AV.avatar(p.id, p.name, "avatar-sm", p.online),
          E("div", {}, E("div", { class: "font-semibold" }, p.name, p.duplicateName && E("span", { class: "chip ml-2" }, "nome repetido")),
            E("small", { class: "mono text-muted" }, p.id))),
        E("span", { class: "chip" }, p.online ? "Conectado" : "Offline")))) : E("p", { class: "text-muted" }, "Ninguém foi encontrado ainda. Peça para as outras pessoas abrirem o Angatu Voice."));
    body.append(
      E("button", { class: "btn mt-6", onclick: async () => {
        try {
          const d = await AV.api("GET", "/api/system/diagnostics");
          d.call = AV.rtc.diagnostics();
          AV.modal("Diagnóstico", (b) => b.append(E("pre", { class: "selectable mono whitespace-pre-wrap" }, JSON.stringify(d, null, 2))), [{ label: "Fechar", run: (close) => close() }]);
        } catch (e) { AV.fail(e); }
      } }, "Executar diagnóstico"));
  }

  async function updateTab(body) {
    const u = AV.state.update;
    const history = await AV.api("GET", "/api/update").then((d) => d.history).catch(() => []);
    const busy = ["checking", "downloading", "validating", "installing", "restarting"].includes(u.state);
    const last = u.lastCheck ? new Date(u.lastCheck).toLocaleString("pt-BR") : "Nunca";
    const bar = E("i");
    bar.style.width = Math.round(u.progress * 100) + "%";
    body.append(
      E("div", { class: "card p-4" },
        E("div", { class: "flex items-center justify-between" },
          E("div", {}, E("div", { class: "text-lg font-bold" }, "Versão " + u.current), E("div", { class: "text-muted" }, u.message || UPDATE_TEXT[u.state] || "")),
          E("span", { class: "chip" }, "Canal " + (value("update.channel") === "beta" ? "beta" : "estável"))),
        u.available && E("div", { class: "mt-3" }, "Versão disponível: ", E("b", {}, u.available), u.size ? " (" + AV.bytes(u.size) + ")" : ""),
        u.state === "downloading" && E("div", { class: "mt-3" }, E("div", { class: "progress", "data-update-progress": true }, bar), E("small", { class: "text-muted" }, AV.bytes(u.received) + " de " + AV.bytes(u.size))),
        u.notes && E("pre", { class: "selectable mt-3 whitespace-pre-wrap text-sm text-muted" }, u.notes),
        E("div", { class: "mt-4 flex flex-wrap gap-2" },
          E("button", { class: "btn", disabled: busy, onclick: () => AV.api("POST", "/api/update/check").catch(AV.fail) }, AV.icon("refresh", "ic-sm"), "Verificar atualizações")),
        E("small", { class: "mt-3 block text-faint" }, "Última verificação: " + last)),
      E("p", { class: "mt-2 text-sm text-muted" }, "Toda nova versão é instalada sozinha assim que sai, mesmo durante uma chamada, para ninguém ficar em uma versão antiga."),
      row("Canal de atualização", "O canal Beta recebe versões em teste, que podem ter falhas.",
        E("select", { class: "input w-56", "aria-label": "Canal", onchange: async (e) => {
          if (e.target.value === "beta" && !(await AV.confirm("Entrar no canal Beta?", "Versões beta ainda estão em teste e podem ter falhas.", "Entrar no Beta"))) { e.target.value = "stable"; return; }
          await save("update.channel", e.target.value);
        } }, [["stable", "Estável (recomendado)"], ["beta", "Beta"]].map(([v, l]) => E("option", { value: v, selected: v === value("update.channel") }, l)))),
      E("h3", { class: "mt-6 mb-2 font-bold" }, "Histórico de atualizações"),
      history.length ? E("div", { class: "card px-4" }, history.map((h) => E("div", { class: "row" },
        E("div", {}, E("div", { class: "font-semibold" }, "Versão " + h.version), E("small", { class: "text-muted" }, new Date(h.at).toLocaleString("pt-BR"))),
        E("span", { class: "chip" }, h.outcome === "ok" ? "Concluída" : h.outcome === "rolled_back" ? "Revertida" : "Falhou")))) : E("p", { class: "text-muted" }, "Nenhuma atualização instalada ainda."));
  }

  function aboutTab(body) {
    body.append(E("div", { class: "flex flex-col items-center gap-3 py-8 text-center" },
      E("img", { src: "/assets/icon-256.png", width: 96, height: 96, alt: "Angatu Voice", draggable: "false", loading: "lazy", decoding: "async" }),
      E("div", { class: "text-xl font-bold" }, "Angatu Voice"), E("div", { class: "text-muted" }, "Versão " + AV.state.version),
      E("p", { class: "max-w-sm text-muted" }, "Conversa por voz, texto e tela."),
      AV.brandMark("mt-2 flex items-center gap-2"),
      E("button", { class: "btn btn-danger mt-4", onclick: async () => { if (await AV.confirm("Sair do Angatu Voice?", "Você deixará de receber mensagens e chamadas até abrir o aplicativo de novo.", "Sair", true)) AV.api("POST", "/api/app/quit").catch(() => {}); } }, AV.icon("power", "ic-sm"), "Sair do aplicativo")));
  }

  /* The password and every power are checked by the server; this tab only asks and shows what the server answered. */
  async function adminTab(body) {
    const a = AV.state.me.admin || { admin: false, active: false };
    if (!a.admin) {
      const password = E("input", { class: "input w-56", type: "password", autocomplete: "off", maxlength: 200, "aria-label": "Senha de administrador" });
      const enter = async () => {
        const r = await AV.admin("login", { password: password.value });
        password.value = "";
        if (r && r.admin) { AV.state.me.admin = r.admin; AV.toast("Modo administrador liberado.", "ok"); render(); }
      };
      password.addEventListener("keydown", (e) => { if (e.key === "Enter") enter(); });
      body.append(E("p", { class: "mb-2 text-sm text-muted" }, "Administradores apagam mensagens de qualquer pessoa, limpam conversas, silenciam, expulsam e banem participantes."),
        row("Senha de administrador", "Conferida pelo servidor. Depois de cinco tentativas erradas, espere dez minutos.", E("div", { class: "flex gap-2" }, password, E("button", { class: "btn btn-primary", onclick: enter }, "Entrar"))));
      return;
    }
    const mode = E("input", { type: "checkbox", "aria-label": "Modo administrador", onchange: async (e) => {
      const r = await AV.admin("mode", { active: e.target.checked });
      if (r && r.admin) AV.state.me.admin = r.admin;
      render();
    } });
    mode.checked = a.active;
    body.append(row("Modo administrador", a.active ? "Ligado: as ações de moderação aparecem no menu das mensagens e no topo das conversas." : "Desligado: você usa o Angatu Voice como qualquer participante.", E("label", { class: "switch" }, mode, E("span"))));
    if (!a.active) return;
    body.append(row("Painel de administração", AV.state.server
      ? "Visão geral, pessoas, servidores, denúncias, configurações do servidor, banidos e auditoria."
      : "Armazenamento do servidor, apagar todas as mensagens e banidos.",
    E("button", { class: "btn btn-primary", "aria-label": "Abrir o painel de administração", onclick: () => AV.adminPanel.open() },
      AV.icon("shield", "ic-sm"), "Abrir painel", AV.adminPanel.badge())));
  }

  const TABS = [["app", "Aplicativo", appTab], ["appearance", "Aparência", appearanceTab], ["notifications", "Notificações", notificationsTab], ["audio", "Áudio", audioTab], ["sounds", "Sons", soundsTab], ["hotkeys", "Atalhos", hotkeysTab], ["video", "Vídeo", videoTab],
    ["network", "Rede", networkTab], ["admin", "Administração", adminTab], ["update", "Atualizações", updateTab], ["about", "Sobre", aboutTab]];

  function letGo() {
    if (stopMicTest) stopMicTest();
    if (stopCameraTest) stopCameraTest();
    stopCameraTest = null;
    if (stopCapture) stopCapture();
    AV.sounds.stopPreview();
  }

  /* Some tabs wait for the app or for the devices: only the latest request reaches the screen. */
  async function render() {
    if (!panel) return;
    letGo();
    const ticket = ++drawing;
    const content = panel.querySelector("[data-content]");
    const body = E("div", { class: "mx-auto max-w-2xl" });
    const [, title, build] = TABS.find((t) => t[0] === current);
    body.append(E("h2", { class: "mb-2 text-xl font-bold" }, title));
    panel.querySelectorAll("[role=tab]").forEach((t) => {
      const on = t.dataset.tab === current;
      t.setAttribute("aria-selected", String(on));
      t.tabIndex = on ? 0 : -1;
      if (on) t.scrollIntoView({ block: "nearest", inline: "nearest" });
    });
    await build(body);
    if (!panel || ticket !== drawing) return;
    // A redraw keeps the reader where they were, and the keyboard on the same control.
    const same = content.dataset.tab === current;
    const at = same ? content.scrollTop : 0;
    const active = document.activeElement;
    const label = same && content.contains(active) ? active.getAttribute("aria-label") : null;
    content.dataset.tab = current;
    content.replaceChildren(body);
    content.scrollTop = at;
    if (label) {
      const next = body.querySelector('[aria-label="' + CSS.escape(label) + '"]');
      if (next) next.focus({ preventScroll: true });
    }
  }

  function open(id) {
    current = id;
    render();
  }

  /* A list of tabs is one stop for Tab; the arrows move between them, here and in the administrator's panel. */
  AV.tabKeys = function (e, ids, selected, go) {
    const step = { ArrowRight: 1, ArrowDown: 1, ArrowLeft: -1, ArrowUp: -1 }[e.key];
    if (!step && e.key !== "Home" && e.key !== "End") return;
    e.preventDefault();
    const at = ids.indexOf(selected);
    go(ids[e.key === "Home" ? 0 : e.key === "End" ? ids.length - 1 : (at + step + ids.length) % ids.length]);
  };

  const onTabKey = (e) => AV.tabKeys(e, TABS.map((t) => t[0]), current, (id) => {
    open(id);
    panel.querySelector('[data-tab="' + id + '"]').focus();
  });

  function close() {
    if (!panel) return;
    letGo();
    // A size dragged but never saved goes back to the stored one.
    AV.display.apply(AV.state.settings);
    panel.remove();
    panel = null;
    release();
  }

  AV.openSettings = function (tab) {
    if (panel) return;
    current = tab || "app";
    const closeButton = (cls) => E("button", { class: "btn btn-ghost btn-icon " + cls, title: "Fechar (Esc)", "aria-label": "Fechar configurações", onclick: close }, AV.icon("x"));
    panel = E("div", { class: "fixed inset-0 z-40 flex flex-col bg-bg0 pt-[env(safe-area-inset-top)] md:flex-row", role: "dialog", "aria-modal": "true", "aria-label": "Configurações" },
      E("div", { class: "flex flex-none items-center justify-between border-b border-line bg-bg1 py-1 pl-4 pr-2 md:hidden" },
        E("div", { class: "text-base font-bold" }, "Configurações"), closeButton("")),
      E("nav", { class: "flex flex-none gap-1 overflow-x-auto border-b border-line bg-bg1 p-2 md:w-56 md:flex-col md:overflow-y-auto md:border-b-0 md:border-r md:p-3 lg:w-64", role: "tablist", "aria-label": "Seções das configurações", onkeydown: onTabKey },
        E("div", { class: "hidden px-3 pb-2 pt-3 text-xs font-bold uppercase tracking-wider text-faint md:block", "aria-hidden": "true" }, "Configurações"),
        TABS.map(([id, label]) => E("button", { class: "tab flex-none whitespace-nowrap", role: "tab", dataset: { tab: id }, onclick: () => open(id) },
          label, id === "admin" && AV.adminPanel.badge()))),
      E("div", { class: "relative min-h-0 flex-1 overflow-y-auto overscroll-contain px-4 pb-[calc(env(safe-area-inset-bottom)+1.5rem)] pt-4 md:p-10 md:pr-16", "data-content": "" }),
      closeButton("absolute right-4 top-4 max-md:hidden"));
    document.getElementById("overlay-root").append(panel);
    release = AV.layer(panel, close);
    render();
    panel.querySelector('[data-tab="' + current + '"]').focus();
  };

  AV.closeSettings = close;
  AV.refreshSettings = function () { if (panel) render(); };
  AV.settingsOpen = () => !!panel;
})();
