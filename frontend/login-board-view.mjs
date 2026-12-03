import { ZOOM_LEVELS } from "./board-model.mjs";

// 로그인 왕복에만 쓰는 탭별 화면 상태. 인증 키·배치 요청·팔레트 선택은 포함하지 않음
const STORAGE_KEY = "pixel-place.login-board-view";

export function saveLoginBoardView(view, panelOpen, selected) {
  try {
    const storage = globalThis.sessionStorage;
    storage.removeItem(STORAGE_KEY);
    if (view) {
      const { centerX, centerY, scale } = view;
      storage.setItem(STORAGE_KEY, JSON.stringify({ centerX, centerY, scale, panelOpen, selected }));
    }
  } catch { /* 선택적인 화면 저장 실패로 카카오 이동을 막지 않음 */ }
}

export function takeLoginBoardView() {
  try {
    const storage = globalThis.sessionStorage;
    const raw = storage.getItem(STORAGE_KEY);
    if (raw === null) return null;
    storage.removeItem(STORAGE_KEY);
    return JSON.parse(raw);
  } catch { return null; }
}

export function validLoginBoardView(value, boardSize) {
  if (!value || typeof value.panelOpen !== "boolean" || !ZOOM_LEVELS.includes(value.scale)) return false;
  const inBoard = (axis) => Number.isFinite(axis) && axis >= 0 && axis < boardSize;
  if (!inBoard(value.centerX) || !inBoard(value.centerY)) return false;
  const pixel = value.selected;
  return pixel === null || (Number.isInteger(pixel?.x) && Number.isInteger(pixel?.y)
    && inBoard(pixel.x) && inBoard(pixel.y));
}
