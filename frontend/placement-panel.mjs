// 고정 팔레트의 색 ID. 남색·파랑·보라·시안·청록·초록·노랑·빨강 순서
const DEFAULT_SHORTCUTS = [4, 12, 93, 45, 44, 34, 220, 9];
const SHORTCUTS_KEY = "pixel-place.color-shortcuts";
const PANEL_KEY = "pixel-place.panel-open";

// 손상된 목록은 통째로 기본값 복원. 중복 색과 저장한 순서는 사용자 선택으로 보존
export function readShortcutIds(size, storage) {
  try {
    const ids = JSON.parse((storage ?? window.localStorage).getItem(SHORTCUTS_KEY));
    if (Array.isArray(ids) && ids.length === DEFAULT_SHORTCUTS.length
        && ids.every((id) => Number.isInteger(id) && id >= 0 && id < size)) return ids;
  } catch { /* 저장소 접근 거부·손상된 JSON도 기본 팔레트 사용 */ }
  return DEFAULT_SHORTCUTS.map((id, slot) => id < size ? id : slot % size);
}

export function formatCooldown(millis) {
  const seconds = Math.ceil(Math.max(0, millis) / 1000);
  return [Math.floor(seconds / 60), seconds % 60].map((n) => String(n).padStart(2, "0")).join(":");
}

// 보드·인증 수명과 독립인 패널 표시와 바로가기 편집. 배치 가능 여부는 기존 컨트롤러에서만 받음
export function createPlacementPanel(onColorChange) {
  const byId = (id) => document.getElementById(id);
  const panel = byId("tools-panel");
  const boardInfo = byId("board-info-popover");
  const infoToggle = byId("board-info-toggle");
  const infoClose = byId("board-info-close");
  const launcher = byId("panel-toggle");
  const timer = byId("panel-timer");
  const close = byId("panel-close");
  const edit = byId("edit-shortcuts");
  const hint = byId("edit-hint");
  const shortcuts = byId("shortcuts");
  const palette = byId("palette");
  const expand = byId("toggle-palette");
  const save = byId("save-shortcuts");
  const cancel = byId("cancel-edit");
  const place = byId("place-button");
  const feedback = byId("panel-feedback");
  const placementNotice = byId("placement-notice");
  const chip = byId("selected-color");
  let colors = [];
  let saved = [];
  let draft = null;
  let slot = null;
  let selectedColor = null;
  let placementWarning = "";
  let saveWarning = "";

  function updateFeedback() {
    const message = draft ? saveWarning : placementWarning;
    if (feedback.textContent !== message) feedback.textContent = message;
    feedback.hidden = panel.hidden || !message;
  }

  function renderColors() {
    const ids = draft ?? saved;
    for (const [i, button] of Array.from(shortcuts.children).entries()) {
      const id = ids[i];
      button.dataset.color = String(id);
      button.style.backgroundColor = colors[id];
      button.title = `바로가기 ${i + 1} · ${id}번 색상 ${colors[id]}`;
      button.setAttribute("aria-label", button.title);
      button.setAttribute("aria-pressed", String(draft ? slot === i : selectedColor === id));
    }
    if (!palette.hidden) {
      const marked = draft ? draft[slot] : selectedColor;
      for (const button of palette.children) {
        button.disabled = Boolean(draft && slot === null);
        button.setAttribute("aria-pressed", String(Number(button.dataset.color) === marked));
      }
    }
    hint.textContent = slot === null ? "바꿀 칸 선택" : `${slot + 1}번 칸`;
    save.disabled = !draft || draft.every((id, i) => id === saved[i]);
  }

  function setMode(mode) {
    const editing = mode === "edit";
    draft = editing ? saved.slice() : null;
    slot = null;
    saveWarning = "";
    panel.dataset.mode = mode;
    byId("tools-title").textContent = editing ? "색상 편집" : "픽셀 배치";
    infoToggle.hidden = editing;
    hint.hidden = !editing;
    edit.hidden = editing;
    panel.querySelector(".selection-row").hidden = editing;
    palette.hidden = mode === "basic";
    expand.setAttribute("aria-expanded", String(mode === "palette"));
    expand.textContent = mode === "palette" ? "색상 접기" : "전체 색상";
    expand.hidden = place.hidden = editing;
    save.hidden = cancel.hidden = !editing;
    palette.scrollTop = 0;
    renderColors();
    updateFeedback();
  }

  function setInfoOpen(open) {
    const restoreFocus = !open && !panel.hidden && boardInfo.contains(document.activeElement);
    boardInfo.hidden = !open;
    infoToggle.setAttribute("aria-expanded", String(open));
    if (open) infoClose.focus({ preventScroll: true });
    else if (restoreFocus) (infoToggle.hidden ? close : infoToggle).focus({ preventScroll: true });
  }

  function setOpen(open, remember = false) {
    panel.hidden = !open;
    launcher.hidden = open;
    panel.closest(".workspace").dataset.panelOpen = String(open);
    launcher.setAttribute("aria-expanded", String(open));
    if (!open) {
      setInfoOpen(false);
      setMode("basic");
    }
    updateFeedback();
    if (remember) {
      try { window.localStorage.setItem(PANEL_KEY, String(open)); }
      catch { /* 현재 탭에서는 패널 개폐를 계속 허용 */ }
      (open ? close : launcher).focus({ preventScroll: true });
    }
  }

  function selectColor(id) {
    selectedColor = id;
    chip.style.backgroundColor = colors[id];
    chip.dataset.empty = "false";
    chip.dataset.color = String(id);
    chip.title = `선택 색상 ${id}번 ${colors[id]}`;
    chip.setAttribute("aria-label", chip.title);
    renderColors();
    onColorChange();
  }

  function setPalette(values) {
    colors = values;
    saved = readShortcutIds(colors.length);
    shortcuts.replaceChildren(...saved.map((_, i) => {
      const button = document.createElement("button");
      button.type = "button";
      button.className = "shortcut-color";
      button.addEventListener("click", () => {
        if (!draft) return selectColor(saved[i]);
        slot = i;
        renderColors();
      });
      return button;
    }));
    palette.replaceChildren(...colors.map((color, id) => {
      const button = document.createElement("button");
      button.type = "button";
      button.className = "palette-color";
      button.dataset.color = String(id);
      button.style.backgroundColor = color;
      button.title = `${id}번 색상 ${color}`;
      button.setAttribute("aria-label", button.title);
      button.addEventListener("click", () => {
        if (!draft) return selectColor(id);
        if (slot !== null) draft[slot] = id;
        renderColors();
      });
      return button;
    }));
    edit.disabled = expand.disabled = false;
    renderColors();
  }

  function showPlacement(state) {
    const time = state.remainingMillis > 0 ? formatCooldown(state.remainingMillis) : "";
    place.disabled = !state.canPlace;
    const label = time ? `${time} 후 배치 가능` : state.pending ? "배치 요청 중…" : "픽셀 배치";
    if (place.textContent !== label) place.textContent = label;
    if (timer.textContent !== time) timer.textContent = time;
    timer.hidden = !time;
    launcher.querySelector("svg").toggleAttribute("hidden", Boolean(time));
    const openLabel = time ? `픽셀 배치 패널 열기 · ${time} 후 배치 가능` : "픽셀 배치 패널 열기";
    if (launcher.title !== openLabel) {
      launcher.title = openLabel;
      launcher.setAttribute("aria-label", openLabel);
    }
    if (placementNotice.textContent !== state.message) placementNotice.textContent = state.message;
    const showWarning = state.acceptedNeedsReload
      || ["invalid", "unknown", "rejected", "forbidden", "unauthorized", "cooldown"].includes(state.status);
    placementWarning = showWarning ? state.message : "";
    updateFeedback();
  }

  launcher.addEventListener("click", () => setOpen(true, true));
  close.addEventListener("click", () => setOpen(false, true));
  infoToggle.addEventListener("click", () => setInfoOpen(boardInfo.hidden));
  infoClose.addEventListener("click", () => setInfoOpen(false));
  expand.addEventListener("click", () => setMode(palette.hidden ? "palette" : "basic"));
  edit.addEventListener("click", () => {
    setMode("edit");
    shortcuts.firstElementChild?.focus({ preventScroll: true });
  });
  function finishEdit() {
    setMode("basic");
    edit.focus({ preventScroll: true });
  }
  cancel.addEventListener("click", finishEdit);
  save.addEventListener("click", () => {
    try { window.localStorage.setItem(SHORTCUTS_KEY, JSON.stringify(draft)); }
    catch {
      // 저장되지 않은 변경을 완료로 표시하지 않고 재시도 또는 취소할 수 있게 유지
      saveWarning = "바로가기를 저장하지 못했습니다. 브라우저 저장 공간을 확인해 주세요.";
      updateFeedback();
      return;
    }
    saved = draft;
    finishEdit();
  });
  // 패널 조작 중에는 정보창을 유지하고 두 창 밖을 누르면 정보창만 닫음
  document.addEventListener("pointerdown", (event) => {
    if (!boardInfo.hidden && !panel.parentElement.contains(event.target)) {
      setInfoOpen(false);
    }
  });
  document.addEventListener("keydown", (event) => {
    if (event.key !== "Escape" || event.defaultPrevented) return;
    if (!boardInfo.hidden) {
      event.preventDefault();
      setInfoOpen(false);
    } else if (!panel.hidden && panel.parentElement.contains(event.target)) {
      event.preventDefault();
      setOpen(false, true);
    }
  });
  let initiallyOpen = false;
  try { initiallyOpen = window.localStorage.getItem(PANEL_KEY) === "true"; }
  catch { /* 표시 설정이 없으면 닫힌 상태 */ }
  setOpen(initiallyOpen);
  return {
    get open() { return !panel.hidden; },
    get selectedColor() { return selectedColor; },
    setOpen, setPalette, showPlacement,
  };
}
