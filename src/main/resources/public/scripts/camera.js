"use strict";
/* The webcam: which one, how big a picture this computer sends, and the preview people see before it goes on. It never
   opens by itself: only the preview and the settings test open it, and each releases it when it closes. Sending it into
   a call is rtc.js. */
(function () {
  const E = AV.el;
  const camera = AV.camera = {};
  const LIGHT = 2;
  const MEDIUM = 1;
  // From the largest down. The chosen quality is the ceiling; rtc.js steps below it for a slow computer or network and in a crowded call.
  camera.RUNGS = [
    { id: "high", width: 1280, height: 720, fps: 30, kbps: 1600 },
    { id: "medium", width: 640, height: 360, fps: 24, kbps: 700 },
    { id: "low", width: 320, height: 240, fps: 15, kbps: 250 },
    { id: "tiny", width: 240, height: 180, fps: 10, kbps: 120 },
  ];

  const setting = (key) => (AV.state && AV.state.settings[key]) || "";

  /* The rung of the chosen quality; automatic is small on a light computer and medium on the others. */
  camera.ceiling = function () {
    const chosen = camera.RUNGS.findIndex((rung) => rung.id === setting("video.cameraQuality"));
    return chosen >= 0 ? chosen : AV.display.light() ? LIGHT : MEDIUM;
  };

  camera.constraints = function (index) {
    const rung = camera.RUNGS[index];
    return { width: { ideal: rung.width }, height: { ideal: rung.height }, frameRate: { ideal: rung.fps, max: rung.fps } };
  };

  /* A video track of the chosen camera; one that is gone gives way to the default camera. The caller stops it. */
  camera.open = async function (device, index) {
    const video = camera.constraints(index);
    let stream;
    try {
      stream = await AV.capture({ video: device ? { ...video, deviceId: { exact: device } } : video, audio: false });
    } catch (e) {
      if (!device || (e.name !== "OverconstrainedError" && e.name !== "NotFoundError")) throw e;
      stream = await AV.capture({ video, audio: false });
    }
    return stream.getVideoTracks()[0];
  };

  const ERRORS = {
    NotFoundError: "Nenhuma câmera foi encontrada. Conecte uma câmera e tente de novo.",
    OverconstrainedError: "Nenhuma câmera foi encontrada. Conecte uma câmera e tente de novo.",
    NotReadableError: "A câmera está em uso por outro programa ou bloqueada pelo Windows. Feche o outro programa ou libere a câmera em Configurações do Windows › Privacidade e segurança › Câmera.",
    NotAllowedError: "O acesso à câmera foi negado. Libere a câmera em Configurações do Windows › Privacidade e segurança › Câmera e tente de novo.",
    AbortError: "Não consegui abrir a câmera. Traga a janela do Angatu Voice para a frente e tente de novo.",
  };
  camera.errorText = (error) => (error && ERRORS[error.name]) || "Não foi possível abrir a câmera.";

  /* [deviceId, name] of each camera. Windows only tells the names after a camera was opened once. */
  camera.list = async function () {
    try {
      const all = await navigator.mediaDevices.enumerateDevices();
      return all.filter((d) => d.kind === "videoinput" && d.deviceId).map((d, i) => [d.deviceId, d.label || "Câmera " + (i + 1)]);
    } catch (e) {
      console.warn("camera list unavailable", e);
      return [];
    }
  };

  /* Fills a select with the cameras, keeping the choice while it exists; returns the choice that is shown. The choice
     is asked after listing, so one made meanwhile is kept. */
  camera.fillSelect = async function (select, choice) {
    const list = await camera.list();
    const chosen = choice();
    const value = list.some(([id]) => id === chosen) ? chosen : "";
    AV.fill(select, [["", "Câmera padrão"], ...list].map(([id, label]) => E("option", { value: id }, label)));
    select.value = value;
    return value;
  };

  /* Your own picture, mirrored as in a mirror, before anyone else sees it. `onState` hears "opening", "live", "error"
     or "off". `take` hands the live track over to whoever sends it; `stop` releases the camera. */
  camera.preview = function (onState) {
    const video = E("video", { autoplay: true, playsinline: true, muted: true, "aria-label": "Prévia da sua câmera" });
    video.muted = true;
    const note = E("div", { class: "camera-preview-note", role: "status" });
    const node = E("div", { class: "camera-preview" }, video, note);
    let track = null;
    let ticket = 0;
    const set = (state, text) => {
      node.dataset.state = state;
      note.textContent = text;
      if (onState) onState(state);
    };
    const release = () => {
      if (track) { track.onended = null; track.stop(); track = null; }
      video.srcObject = null;
    };
    set("off", "A câmera está desligada.");
    return {
      node,
      live: () => !!track,
      async show(device) {
        const mine = ++ticket;
        release();
        set("opening", "Abrindo a câmera…");
        try {
          const opened = await camera.open(device, camera.ceiling());
          // The dialog closed, or another camera was chosen, while this one was opening.
          if (mine !== ticket) { opened.stop(); return; }
          track = opened;
          opened.onended = () => { release(); set("error", "A câmera foi desconectada."); };
          video.srcObject = new MediaStream([opened]);
          set("live", "");
        } catch (e) {
          if (mine !== ticket) return;
          console.warn("camera unavailable", e);
          set("error", camera.errorText(e));
        }
      },
      take() {
        const taken = track;
        if (!taken) return null;
        ticket++;
        taken.onended = null;
        track = null;
        video.srcObject = null;
        set("off", "");
        return taken;
      },
      stop() {
        ticket++;
        release();
        set("off", "A câmera está desligada.");
      },
    };
  };

  function remember(device) {
    if (setting("video.camera") === device) return;
    AV.state.settings["video.camera"] = device;
    AV.api("PUT", "/api/settings", { "video.camera": device }).catch(AV.fail);
  }

  let closeOpen = null;
  camera.closeDialog = () => { if (closeOpen) closeOpen(); };

  /* The step before the camera goes on, and the way to change it while on: see the picture, pick the camera, confirm. */
  camera.dialog = function () {
    if (closeOpen || !AV.rtc.room) return;
    const switching = AV.rtc.cameraOn();
    let confirm = null;
    let chosen = setting("video.camera");
    const select = E("select", { class: "input", "aria-label": "Câmera" });
    const preview = camera.preview((state) => { if (confirm) confirm.disabled = state !== "live"; });
    const fill = async () => { chosen = await camera.fillSelect(select, () => chosen); };
    const show = async () => { await preview.show(chosen); await fill(); };
    select.addEventListener("change", () => { chosen = select.value; show(); });
    navigator.mediaDevices.addEventListener("devicechange", fill);
    closeOpen = AV.modal(switching ? "Trocar de câmera" : "Ligar a câmera", (body) => body.append(
      preview.node,
      E("label", { class: "label mt-4" }, "Câmera"), select,
      E("p", { class: "mt-2 text-sm text-muted" }, switching ? "A chamada continua enquanto você troca."
        : "Só você vê esta prévia, espelhada. Os outros passam a ver você quando clicar em Ligar câmera.")), [
      { label: "Cancelar", run: (close) => close() },
      { label: switching ? "Usar esta câmera" : "Ligar câmera", primary: true,
        ref: (button) => { confirm = button; button.disabled = !preview.live(); },
        run: (close) => {
          const track = preview.take();
          if (!track) return;
          remember(chosen);
          AV.rtc.startCamera(track, chosen);
          close();
        } },
    ], () => {
      closeOpen = null;
      navigator.mediaDevices.removeEventListener("devicechange", fill);
      preview.stop();
    });
    fill();
    show();
  };
})();
