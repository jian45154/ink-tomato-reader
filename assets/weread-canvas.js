// The site can paint readable chapter text instead of exposing it as HTML paragraphs.
// Observe its normal drawing calls; leave drawing and navigation to the page.
(() => {
    if (window.paperReadDrawnChapter || !window.CanvasRenderingContext2D) return;
    const prototype = CanvasRenderingContext2D.prototype;
    const clearRect = prototype.clearRect;
    const drawings = new WeakMap();
    const recordText = function (context, value, x, y) {
        if (!Number.isFinite(x) || !Number.isFinite(y)) return;
        const canvas = context.canvas;
        const path = location.pathname;
        let drawing = drawings.get(canvas);
        if (!drawing || drawing.path !== path || drawing.height !== canvas.height || drawing.width !== canvas.width) {
            drawing = {path, width: canvas.width, height: canvas.height, words: []};
            drawings.set(canvas, drawing);
        }
        if (!drawing.oversize) {
            const text = String(value);
            if (drawing.words.length >= 20000 || text.length > 10000) {
                drawing.oversize = true;
                drawing.words.length = 0;
            } else if (text.trim() || text.length > 0) {
                const matrix = context.getTransform();
                drawing.words.push({
                    text,
                    x: matrix.a * x + matrix.c * y + matrix.e,
                    y: matrix.b * x + matrix.d * y + matrix.f,
                });
            }
        }
    };
    for (const method of ['fillText', 'strokeText']) {
        const original = prototype[method];
        if (typeof original !== 'function') continue;
        prototype[method] = function (value, x, y) {
            const result = original.apply(this, arguments);
            try {
                recordText(this, value, x, y);
            } catch (_) {
                // Text capture must never interfere with the website's own drawing.
            }
            return result;
        };
    }
    prototype.clearRect = function (x, y, width, height) {
        const result = clearRect.apply(this, arguments);
        if (x <= 0 && y <= 0 && width >= this.canvas.width && height >= this.canvas.height) {
            drawings.delete(this.canvas);
        }
        return result;
    };
    window.paperReadDrawnChapter = () => {
        const canvases = Array.from(document.querySelectorAll('canvas'));
        const lines = new Map();
        let captured = 0;
        for (const canvas of canvases) {
            const drawing = drawings.get(canvas);
            if (!drawing || drawing.path !== location.pathname || drawing.oversize) continue;
            const bounds = canvas.getBoundingClientRect();
            if (bounds.width <= 0 || bounds.height <= 0) continue;
            const scaleX = bounds.width / canvas.width;
            const scaleY = bounds.height / canvas.height;
            for (const word of drawing.words) {
                const key = Math.round((bounds.top + word.y * scaleY) / 2) * 2;
                if (!lines.has(key)) lines.set(key, new Map());
                lines.get(key).set(Math.round((bounds.left + word.x * scaleX) * 2), word.text);
                captured++;
            }
        }
        const paragraphs = Array.from(lines.entries()).sort((first, second) => first[0] - second[0])
            .map(([, words]) => Array.from(words.entries()).sort((first, second) => first[0] - second[0])
                .map(([, value]) => value).join('').trim())
            .filter(Boolean);
        paragraphs.captureStats = {canvasCount: canvases.length, capturedTextCalls: captured};
        return paragraphs;
    };
})();
