// 실제 Canvas의 CSS 좌표계에서 격자 없는 타일과 별도로 그리는 선택 테두리 검증
import test from "node:test";
import assert from "node:assert/strict";
import { Viewport, ZOOM_LEVELS } from "../board-model.mjs";
import { drawBoardOverlays } from "../board-overlays.mjs";

const metadata = { boardSize: 8192, tileSize: 256, tileCountX: 32, tileCountY: 32 };

function capture(view, selected = null) {
  const rectangles = [];
  let clip;
  const context = {
    save() {}, restore() {}, beginPath() {},
    rect(...bounds) { this.path = bounds; },
    clip() { clip = this.path; },
    stroke() { assert.fail("보드 위에 격자선을 그리면 안 됨"); },
    strokeRect(...bounds) {
      rectangles.push({ bounds, width: this.lineWidth, color: this.strokeStyle });
    },
  };
  drawBoardOverlays(context, view, selected);
  return { rectangles, clip };
}

test("모든 배율에서 선택 전에는 선이 없고 선택한 칸에만 두 겹의 테두리 표시", () => {
  const view = new Viewport(metadata, 800, 600);
  const selected = { x: 4096, y: 4096 };
  for (const scale of ZOOM_LEVELS) {
    view.scale = scale;
    assert.deepEqual(capture(view).rectangles, []);
    const bounds = [400, 300, scale, scale];
    assert.deepEqual(capture(view, selected).rectangles, [
      { bounds, width: 3, color: "#fff" },
      { bounds, width: 1, color: "#173b64" },
    ]);
  }
});

test("이동·휠 확대·창 너비 변경 뒤에도 선택 테두리가 클릭한 CSS 좌표를 포함", () => {
  const view = new Viewport(metadata, 800, 600);
  view.pan(13.5, -21.25);
  const pointer = { x: 123.25, y: 215.5 };
  for (const width of [800, 1159.5, 800]) {
    view.resize(width, 561.5);
    for (const scale of ZOOM_LEVELS) {
      while (view.scale !== scale) view.zoom(Math.sign(scale - view.scale), pointer.x, pointer.y);
      const selected = view.screenToBoard(pointer.x, pointer.y);
      const { clip, rectangles } = capture(view, selected);
      assert.deepEqual(clip, [0, 0, width, view.height]);
      const [x, y, w, h] = rectangles[0].bounds;
      assert.deepEqual([w, h], [scale, scale]);
      assert.ok(x <= pointer.x && pointer.x < x + w);
      assert.ok(y <= pointer.y && pointer.y < y + h);
      assert.deepEqual(view.screenToBoard(x + w / 2, y + h / 2), selected);
    }
  }
});

test("보드가 화면보다 작으면 선택 테두리를 실제 보드에 맞춰 자르고 화면 밖 선택은 생략", () => {
  const small = new Viewport({ ...metadata, boardSize: 16 }, 800, 600);
  for (const edge of [0, 15]) {
    const selection = capture(small, { x: edge, y: edge });
    assert.deepEqual(selection.clip, [336, 236, 128, 128]);
    assert.equal(selection.rectangles.length, 2);
  }
  const view = new Viewport(metadata, 800, 600);
  assert.deepEqual(capture(view, { x: 0, y: 0 }).rectangles, []);
});
