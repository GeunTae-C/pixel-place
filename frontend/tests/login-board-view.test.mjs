// 로그인 왕복에 필요한 화면 상태의 검증·일회 소비·인증 저장소 격리
import test from "node:test";
import assert from "node:assert/strict";
import { AUTH_STORAGE_KEYS } from "../auth-session.mjs";
import { saveLoginBoardView, takeLoginBoardView, validLoginBoardView } from "../login-board-view.mjs";

const boardSize = 8192;
const snapshot = { centerX: 4096.125, centerY: 4033.875, scale: 128, panelOpen: false, selected: null };
const viewKey = "pixel-place.login-board-view";

function useStorage(t) {
  const original = Object.getOwnPropertyDescriptor(globalThis, "sessionStorage");
  const values = new Map([[AUTH_STORAGE_KEYS.session, "keep-session"], [AUTH_STORAGE_KEYS.pending, "pending"]]);
  const storage = {
    getItem: (key) => values.get(key) ?? null,
    setItem: (key, value) => values.set(key, value),
    removeItem: (key) => values.delete(key),
  };
  Object.defineProperty(globalThis, "sessionStorage", { configurable: true, value: storage });
  t.after(() => {
    if (original) Object.defineProperty(globalThis, "sessionStorage", original);
    else delete globalThis.sessionStorage;
  });
  return { storage, values };
}

test("분수 중심·128/256배·패널 양쪽 상태·선택 전과 가장자리 픽셀 허용", () => {
  assert.ok(validLoginBoardView(snapshot, boardSize));
  for (const selected of [{ x: 0, y: boardSize - 1 }, { x: boardSize - 1, y: 0 }]) {
    assert.ok(validLoginBoardView({ ...snapshot, scale: 256, panelOpen: true, selected }, boardSize));
  }
});

test("누락·잘못된 형식·보드 밖 중심 또는 픽셀·미지원 배율 거부", () => {
  for (const field of Object.keys(snapshot)) {
    const incomplete = { ...snapshot };
    delete incomplete[field];
    assert.equal(validLoginBoardView(incomplete, boardSize), false, field);
  }
  for (const value of [null, 0, "", [], {}, { ...snapshot, panelOpen: 1 }, { ...snapshot, panelOpen: "false" },
    { ...snapshot, scale: "256" }, { ...snapshot, scale: 96 }, { ...snapshot, scale: 512 }]) {
    assert.equal(validLoginBoardView(value, boardSize), false);
  }
  for (const field of ["centerX", "centerY"]) {
    for (const value of [-0.001, boardSize, NaN, Infinity, "4096"]) {
      assert.equal(validLoginBoardView({ ...snapshot, [field]: value }, boardSize), false, field);
    }
  }
  for (const selected of [{}, { x: 0 }, { x: -1, y: 0 }, { x: 0, y: boardSize }, { x: 1.5, y: 0 },
    { x: 0, y: "2" }, [0, 0]]) {
    assert.equal(validLoginBoardView({ ...snapshot, selected }, boardSize), false);
  }
});

test("로그인 재시도는 이번 화면으로 교체하고 직렬화한 화면만 한 번 소비", (t) => {
  const { values } = useStorage(t);
  saveLoginBoardView(snapshot, false, null);
  const next = { ...snapshot, scale: 256, width: 1440, height: 900, palette: ["#fff"] };
  const selected = { x: 0, y: boardSize - 1 };
  saveLoginBoardView(next, true, selected);
  const expected = { ...snapshot, scale: 256, panelOpen: true, selected };
  assert.deepEqual(takeLoginBoardView(), expected);
  assert.equal(takeLoginBoardView(), null);
  assert.equal(values.get(AUTH_STORAGE_KEYS.session), "keep-session");
  assert.equal(values.get(AUTH_STORAGE_KEYS.pending), "pending");
});

test("뷰 준비 전 재시도는 오래된 화면을 지우고 JSON 파싱 실패도 다시 소비하지 않음", (t) => {
  const { values } = useStorage(t);
  saveLoginBoardView(snapshot, false, null);
  saveLoginBoardView(null, true, null);
  assert.equal(takeLoginBoardView(), null);
  values.set(viewKey, "{");
  assert.equal(takeLoginBoardView(), null);
  assert.equal(values.has(viewKey), false);
});

test("저장소 접근 차단·쓰기 실패·소비 실패가 인증 키를 변경하지 않음", (t) => {
  const { storage, values } = useStorage(t);
  const blocked = () => { throw new Error("synthetic storage failure"); };
  saveLoginBoardView(snapshot, false, null);
  storage.setItem = blocked;
  saveLoginBoardView(snapshot, true, null);
  assert.equal(takeLoginBoardView(), null);
  values.set(viewKey, JSON.stringify(snapshot));
  storage.removeItem = blocked;
  assert.equal(takeLoginBoardView(), null);
  Object.defineProperty(globalThis, "sessionStorage", { configurable: true, get: blocked });
  assert.doesNotThrow(() => saveLoginBoardView(snapshot, false, null));
  assert.equal(takeLoginBoardView(), null);
  assert.equal(values.get(AUTH_STORAGE_KEYS.session), "keep-session");
  assert.equal(values.get(AUTH_STORAGE_KEYS.pending), "pending");
});
