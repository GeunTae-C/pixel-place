// 타일 원본과 분리한 선택 표시. 클릭과 같은 CSS 좌표를 사용해 보이는 칸에만 테두리를 그림
export function drawBoardOverlays(context, view, selected) {
  if (!selected) return;

  const origin = view.boardToScreen(0, 0);
  const end = view.boardToScreen(view.metadata.boardSize, view.metadata.boardSize);
  const left = Math.max(0, origin.x);
  const top = Math.max(0, origin.y);
  const right = Math.min(view.width, end.x);
  const bottom = Math.min(view.height, end.y);
  const position = view.boardToScreen(selected.x, selected.y);
  if (position.x + view.scale <= left || position.y + view.scale <= top
      || position.x >= right || position.y >= bottom) return;

  context.save();
  context.beginPath();
  context.rect(left, top, right - left, bottom - top);
  context.clip();
  context.lineWidth = 3;
  context.strokeStyle = "#fff";
  context.strokeRect(position.x, position.y, view.scale, view.scale);
  context.lineWidth = 1;
  context.strokeStyle = "#173b64";
  context.strokeRect(position.x, position.y, view.scale, view.scale);
  context.restore();
}
