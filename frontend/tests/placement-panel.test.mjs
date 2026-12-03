import test from "node:test";
import assert from "node:assert/strict";
import { formatCooldown, readShortcutIds } from "../placement-panel.mjs";

const storageWith = (raw) => ({ getItem: () => raw });
const defaults = [4, 12, 93, 45, 44, 34, 220, 9];

test("기본 바로가기는 서버 팔레트의 여덟 ID, 저장한 ID는 중복과 순서까지 복원", () => {
  assert.deepEqual(readShortcutIds(256, storageWith(null)), defaults);
  const saved = [4, 4, 255, 0, 93, 2, 3, 1];
  assert.deepEqual(readShortcutIds(256, storageWith(JSON.stringify(saved))), saved);
});

test("손상된 바로가기와 저장소 차단은 현재 팔레트 범위의 기본 목록으로 복원", () => {
  for (const raw of ["invalid", "{}", "[4,12,93]", "[4,12,256,45,44,34,220,9]",
    '[4,12,"93",45,44,34,220,9]', "[4,12,-1,45,44,34,220,9]"]) {
    assert.deepEqual(readShortcutIds(256, storageWith(raw)), defaults);
  }
  const blocked = { getItem() { throw new Error("저장소 차단"); } };
  assert.deepEqual(readShortcutIds(256, blocked), defaults);
  assert.deepEqual(readShortcutIds(3, blocked), [0, 1, 2, 0, 1, 2, 0, 1]);
});

test("패널 안팎의 시간은 같은 종료 시각을 초 단위로 올림하고 마지막 1ms까지 표시", () => {
  for (const [millis, expected] of [[180000, "03:00"], [135001, "02:16"], [60000, "01:00"],
    [59999, "01:00"], [1000, "00:01"], [1, "00:01"], [0, "00:00"]]) {
    assert.equal(formatCooldown(millis), expected);
  }
});
