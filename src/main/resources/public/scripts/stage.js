"use strict";
/* The room a shared screen takes in the conversation column: above the chat or beside it (chosen by the shape of the
   window, or by hand), resized by a divider and remembered. It only lays out; app.js decides what goes inside the call
   panel and says which of the four modes applies: "none", "panel" (the call as a list), "split" (pictures with their
   own area) or "min" (a thumbnail). */
(function () {
  const LIMITS = { side: { key: "ui.stageSide", min: 25, max: 75, base: 62 }, stack: { key: "ui.stageStack", min: 20, max: 70, base: 50 } };
  // Beside each other only when there is width for both and the window is clearly wider than tall.
  const SIDE_WIDTH = 560;
  const SIDE_RATIO = 1.35;
  const KEY_STEP = 2;
  const SAVE_AFTER_MS = 400;
  // Less height than this, stacked (a phone with the keyboard open), and pictures would crush the conversation.
  const CRAMPED_HEIGHT = 380;
  const $ = (id) => document.getElementById(id);
  const stage = AV.stage = {};
  let mode = "none";
  let side = false;
  let percent = 0;

  const setting = (key) => (AV.state && AV.state.settings[key]) || "";
  const limits = () => (side ? LIMITS.side : LIMITS.stack);

  function save(key, value) {
    if (setting(key) === value) return;
    AV.state.settings[key] = value;
    AV.api("PUT", "/api/settings", { [key]: value }).catch(() => {});
  }
  const saveSoon = AV.debounce(() => save(limits().key, String(percent)), SAVE_AFTER_MS);

  function automaticSide() {
    const box = $("workspace");
    return box.clientWidth / Math.max(1, box.clientHeight) >= SIDE_RATIO;
  }

  stage.sideFits = () => $("workspace").clientWidth >= SIDE_WIDTH;
  /* No room to stack: the pictures stay as a thumbnail until there is. */
  stage.cramped = () => !stage.sideFits() && $("workspace").clientHeight < CRAMPED_HEIGHT;

  function wantsSide() {
    if (!stage.sideFits()) return false;
    const choice = setting("ui.stageLayout");
    return choice === "side" || (choice !== "stack" && automaticSide());
  }

  function resize(value) {
    const { min, max } = limits();
    percent = Math.round(Math.max(min, Math.min(max, value)));
    $("workspace").style.setProperty("--av-stage", percent + "%");
    const divider = $("stage-divider");
    divider.setAttribute("aria-valuemin", String(min));
    divider.setAttribute("aria-valuemax", String(max));
    divider.setAttribute("aria-valuenow", String(percent));
    divider.setAttribute("aria-valuetext", "Transmissão com " + percent + "% da área");
  }

  function apply() {
    const box = $("workspace");
    side = mode === "split" && wantsSide();
    box.dataset.stage = mode;
    box.classList.toggle("stage-side", side);
    // A separator that stands upright divides left from right.
    $("stage-divider").setAttribute("aria-orientation", side ? "vertical" : "horizontal");
    if (mode === "split") resize(Number(setting(limits().key)) || limits().base);
  }

  /* Every change goes through the conversation, which keeps what the reader is looking at where it is. */
  const settle = () => AV.conv.keepPosition(apply);

  stage.update = function (next) {
    if (next === mode) return;
    mode = next;
    settle();
  };
  stage.refresh = settle;
  stage.isSide = () => side;

  /* By hand: the other arrangement. Choosing what the window would pick anyway goes back to automatic. */
  stage.toggleLayout = function () {
    const next = side ? "stack" : "side";
    save("ui.stageLayout", (next === "side") === automaticSide() ? "auto" : next);
    settle();
  };

  /* `reshape` is called when the room becomes too small for pictures, or large enough again. */
  stage.wire = function (reshape) {
    const box = $("workspace");
    const divider = $("stage-divider");
    let cramped = stage.cramped();
    // The window changed shape: the automatic arrangement may flip.
    new ResizeObserver(() => {
      if (mode === "split" && wantsSide() !== side) settle();
      if (stage.cramped() === cramped) return;
      cramped = !cramped;
      reshape();
    }).observe(box);
    /* The conversation keeps its minimum: a size that does not fit settles on the one that does, which is what is
       announced and remembered. */
    const move = (value) => AV.conv.keepPosition(() => {
      resize(value);
      const panel = $("call-panel");
      const shown = Math.round((side ? panel.offsetWidth / box.clientWidth : panel.offsetHeight / box.clientHeight) * 100);
      if (shown > 0 && shown < percent) resize(shown);
    });
    let dragging = false;
    divider.addEventListener("pointerdown", (e) => {
      if (e.button !== 0) return;
      e.preventDefault();
      dragging = true;
      divider.setPointerCapture(e.pointerId);
      divider.classList.add("dragging");
    });
    divider.addEventListener("pointermove", (e) => {
      if (!dragging) return;
      const r = box.getBoundingClientRect();
      move(side ? ((e.clientX - r.left) / r.width) * 100 : ((e.clientY - r.top) / r.height) * 100);
    });
    const end = () => {
      if (!dragging) return;
      dragging = false;
      divider.classList.remove("dragging");
      save(limits().key, String(percent));
    };
    divider.addEventListener("pointerup", end);
    divider.addEventListener("pointercancel", end);
    divider.addEventListener("dblclick", () => { move(limits().base); saveSoon(); });
    divider.addEventListener("keydown", (e) => {
      const step = (e.shiftKey ? 5 : 1) * KEY_STEP;
      const to = { ArrowLeft: side ? percent - step : null, ArrowRight: side ? percent + step : null,
        ArrowUp: side ? null : percent - step, ArrowDown: side ? null : percent + step, Home: limits().min, End: limits().max }[e.key];
      if (to === null || to === undefined) return;
      e.preventDefault();
      move(to);
      saveSoon();
    });
  };
})();
