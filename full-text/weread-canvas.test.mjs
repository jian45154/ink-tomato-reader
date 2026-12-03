import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import vm from 'node:vm';

test('captures text from visible Canvas layers and reports capture diagnostics', () => {
  const source = readFileSync(new URL('../assets/weread-canvas.js', import.meta.url), 'utf8');
  const canvases = [];
  class CanvasRenderingContext2D {
    constructor(canvas) {
      this.canvas = canvas;
    }

    getTransform() {
      return { a: 1, b: 0, c: 0, d: 1, e: 0, f: 0 };
    }

    fillText() {}
    strokeText() {}
    clearRect() {}
  }
  const window = { CanvasRenderingContext2D };
  vm.runInNewContext(source, {
    window,
    CanvasRenderingContext2D,
    document: { querySelectorAll: () => canvases },
    location: { pathname: '/web/reader/bookkchapter' },
    Number,
    String,
    Map,
    WeakMap,
    Array,
    Math
  });

  for (const [left, top, text] of [[0, 0, '第一行'], [0, 32, '第二行']]) {
    const canvas = {
      width: 200,
      height: 200,
      getBoundingClientRect: () => ({ left, top, width: 200, height: 200 })
    };
    const context = new CanvasRenderingContext2D(canvas);
    canvases.push(canvas);
    context.fillText(text, 10, 20);
  }

  const paragraphs = window.paperReadDrawnChapter();
  assert.deepEqual(Array.from(paragraphs), ['第一行', '第二行']);
  assert.equal(paragraphs.captureStats.canvasCount, 2);
  assert.equal(paragraphs.captureStats.capturedTextCalls, 2);
});
