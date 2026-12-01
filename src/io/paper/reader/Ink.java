package io.paper.reader;

import android.graphics.Rect;
import android.os.Handler;
import android.view.View;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

final class Ink {
    private final Handler handler;
    private final View view;
    private final Rect dirty = new Rect();
    private final int mergeMs, fullEvery;
    static final class Counts {
        int turns, requests, calls;
    }
    private final Counts counts;
    private Method regional, rockchip;
    private Object fullMode;
    private int partialMode, fullWaveform;
    private boolean fullPending;
    private final Runnable dispatch = this::flush;

    Ink(Handler handler, View view, int mergeMs, int fullEvery, Counts counts) {
        this.handler = handler;
        this.view = view;
        this.mergeMs = mergeMs;
        this.fullEvery = fullEvery;
        this.counts = counts;
        try {
            Method method = View.class.getMethod("invalidate", Rect.class, int.class);
            partialMode = constant("EINK_WAVEFORM_MODE_DU") | constant("EINK_UPDATE_MODE_PARTIAL");
            fullWaveform = constant("EINK_WAVEFORM_MODE_GC16") | constant("EINK_UPDATE_MODE_FULL");
            regional = method;
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            regional = null;
        }
        for (Method method : View.class.getMethods()) {
            Class<?>[] args = method.getParameterTypes();
            if (!method.getName().equals("requestEpdMode") || args.length != 2
                    || !args[0].isEnum() || args[1] != boolean.class) continue;
            for (Object value : args[0].getEnumConstants()) {
                if ("EPD_FULL".equals(((Enum<?>) value).name())) {
                    rockchip = method;
                    fullMode = value;
                }
            }
        }
    }

    private static int constant(String name) throws ReflectiveOperationException {
        Field field = View.class.getField(name);
        return field.getInt(null);
    }

    void change(Rect region, boolean turnedPage) {
        if (region != null) dirty.union(region);
        if (turnedPage && fullEvery > 0 && ++counts.turns >= fullEvery) fullPending = true;
        if (!handler.hasCallbacks(dispatch)) handler.postDelayed(dispatch, mergeMs);
    }

    void full() {
        fullPending = true;
        handler.removeCallbacks(dispatch);
        handler.post(dispatch);
    }

    private void flush() {
        if (!view.isAttachedToWindow()) return;
        Rect bounds = new Rect(0, 0, view.getWidth(), view.getHeight());
        if (fullPending) {
            counts.requests++;
            if (applyFull(bounds)) counts.calls++;
            else view.invalidate();
            counts.turns = 0;
        } else if (regional != null && !dirty.isEmpty() && dirty.intersect(bounds)) {
            applyRegional(new Rect(dirty), partialMode);
        }
        dirty.setEmpty();
        fullPending = false;
    }

    private boolean applyFull(Rect bounds) {
        if (applyRegional(bounds, fullWaveform)) return true;
        if (rockchip == null) return false;
        try {
            Object result = rockchip.invoke(view, fullMode, true);
            return !Boolean.FALSE.equals(result);
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            rockchip = null;
            return false;
        }
    }

    private boolean applyRegional(Rect region, int mode) {
        if (regional == null) return false;
        try {
            regional.invoke(view, region, mode);
            return true;
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            regional = null;
            return false;
        }
    }

    String status() {
        String mode = regional != null ? "厂商局刷接口" : rockchip != null ? "厂商全刷接口" : "系统刷新模式";
        String offset = fullEvery == 0 ? "定时全刷已停用" : ("翻页 " + counts.turns + "/" + fullEvery);
        return mode + " · " + offset + " · 全刷请求 " + counts.requests + "（已调用接口 " + counts.calls + "）";
    }

    void close() {
        handler.removeCallbacks(dispatch);
    }
}
