package io.paper.reader;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Arrays;

final class ReaderPage extends FrameLayout {
    interface Actions {
        void step(int direction);
        void position(int paragraph, int offset);
        void showComments(int index);
        void toggleChrome();
        void changes(Rect area, boolean turnedPage);
    }

    private final Actions actions;
    private final View paper;
    private final FrameLayout markers;
    private final TextPaint paint = new TextPaint(TextPaint.ANTI_ALIAS_FLAG);
    private final ArrayList<Integer> pages = new ArrayList<>();
    private final int pad, gutter;
    private String text = "";
    private int[] starts = new int[0];
    private StaticLayout layout;
    private JSONArray groups = new JSONArray();
    private int page, anchor, stateVersion;
    private boolean opening, openAtEnd, openingTurn;

    ReaderPage(Context context, int fontSize, boolean bold, int contrast, Actions actions) {
        super(context);
        this.actions = actions;
        pad = dp(19);
        gutter = dp(56);
        paint.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, fontSize, getResources().getDisplayMetrics()));
        paint.setTypeface(Typeface.create(Typeface.SERIF, bold ? Typeface.BOLD : Typeface.NORMAL));
        paint.setColor(contrast == 1 ? Color.BLACK : Color.rgb(34, 34, 34));
        paper = new View(context) {
            @Override protected void onDraw(Canvas canvas) {
                if (layout == null) return;
                int top = layout.getLineTop(pages.get(page));
                int bottom = layout.getLineTop(endLine());
                canvas.save();
                canvas.clipRect(pad, pad, getWidth() - gutter, Math.min(getHeight() - pad, pad + bottom - top));
                canvas.translate(pad, pad - top);
                layout.draw(canvas);
                canvas.restore();
            }
        };
        paper.setOnTouchListener(new OnTouchListener() {
            float x, y;
            @Override public boolean onTouch(View target, MotionEvent event) {
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    x = event.getX();
                    y = event.getY();
                    return true;
                }
                if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                    float distance = event.getX() - x;
                    if (Math.abs(distance) >= dp(36) || Math.abs(event.getY() - y) >= dp(26)) {
                        actions.step(distance < 0 ? 1 : -1);
                    } else if (x >= getWidth() / 3f && x <= getWidth() * 2f / 3f) {
                        actions.toggleChrome();
                    } else {
                        actions.step(x < getWidth() / 2f ? -1 : 1);
                    }
                }
                return true;
            }
        });
        paper.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        addView(paper, new LayoutParams(-1, -1));
        markers = new FrameLayout(context);
        addView(markers, new LayoutParams(-1, -1));
    }

    private int dp(int dp) {
        return Math.round(dp * getResources().getDisplayMetrics().density);
    }

    void content(JSONArray paragraphs, int paragraph, int offset, boolean end, boolean turnedPage) {
        StringBuilder value = new StringBuilder();
        starts = new int[paragraphs.length()];
        for (int i = 0; i < starts.length; i++) {
            if (i > 0) value.append("\n\n");
            starts[i] = value.length();
            value.append("　　").append(paragraphs.optString(i));
        }
        text = value.toString();
        if (starts.length == 0) return;
        int index = Math.max(0, Math.min(paragraph, starts.length - 1));
        int start = starts[index];
        int limit = index + 1 < starts.length ? starts[index + 1] : text.length();
        anchor = start + Math.max(0, Math.min(offset, limit - start - 1));
        opening = true;
        openAtEnd = end;
        openingTurn = turnedPage;
        groups = new JSONArray();
        paginate();
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        paginate();
    }

    private void paginate() {
        int width = getWidth() - pad - gutter;
        int height = getHeight() - pad * 2;
        if (width < dp(40) || height < dp(50) || text.isEmpty()) return;
        layout = StaticLayout.Builder.obtain(text, 0, text.length(), paint, width)
                .setIncludePad(false).setLineSpacing(0, 1.28f)
                .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE).build();
        pages.clear();
        int target = openAtEnd ? layout.getLineCount() - 1 : layout.getLineForOffset(anchor);
        for (int line = 0; line < layout.getLineCount(); ) {
            pages.add(line);
            int next = line + 1;
            while (next < layout.getLineCount()
                    && (openAtEnd || next != target)
                    && layout.getLineTop(next + 1) - layout.getLineTop(line) <= height) next++;
            line = next;
        }
        page = 0;
        while (page + 1 < pages.size() && pages.get(page + 1) <= target) page++;
        if (openAtEnd) anchor = layout.getLineStart(pages.get(page));
        boolean save = opening;
        boolean turned = opening && openingTurn;
        opening = openAtEnd = false;
        render(turned, save);
    }

    private int endLine() {
        return page + 1 < pages.size() ? pages.get(page + 1) : layout.getLineCount();
    }

    boolean turn(int direction) {
        int next = page + direction;
        if (layout == null || next < 0 || next >= pages.size()) return false;
        page = next;
        anchor = layout.getLineStart(pages.get(page));
        render(true, true);
        return true;
    }

    String label() {
        return pages.isEmpty() ? "" : (page + 1) + " / " + pages.size();
    }

    int[] visibleParagraphs() {
        return paragraphsOn(page);
    }

    int[] nextPageParagraphs() {
        return page + 1 < pages.size() ? paragraphsOn(page + 1) : new int[0];
    }

    private int[] paragraphsOn(int targetPage) {
        if (layout == null || targetPage < 0 || targetPage >= pages.size()) return new int[0];
        int first = pages.get(targetPage);
        int last = targetPage + 1 < pages.size() ? pages.get(targetPage + 1) : layout.getLineCount();
        java.util.ArrayList<Integer> result = new ArrayList<>();
        for (int i = 0; i < groups.length(); i++) {
            JSONObject group = groups.optJSONObject(i);
            if (group == null || group.optInt("count") <= 0) continue;
            int paragraph = group.optInt("paragraph", -1);
            if (paragraph < 0 || paragraph >= starts.length) continue;
            int line = layout.getLineForOffset(starts[paragraph]);
            if (line >= first && line < last) result.add(paragraph);
        }
        int[] positions = new int[result.size()];
        for (int i = 0; i < positions.length; i++) positions[i] = result.get(i);
        return positions;
    }

    private void render(boolean turnedPage, boolean save) {
        int paragraph = Arrays.binarySearch(starts, anchor);
        if (paragraph < 0) paragraph = Math.max(0, -paragraph - 2);
        int end = endLine();
        int textEnd = end == layout.getLineCount() ? text.length() : layout.getLineStart(end);
        paper.setContentDescription(text.substring(layout.getLineStart(pages.get(page)), textEnd).trim());
        paper.invalidate();
        renderMarkers();
        if (save) actions.position(paragraph, anchor - starts[paragraph]);
        actions.changes(new Rect(0, 0, getWidth(), getHeight()), turnedPage);
    }

    void comments(JSONArray groups) {
        this.groups = groups;
        renderMarkers();
        actions.changes(new Rect(Math.max(0, getWidth() - gutter), 0, getWidth(), getHeight()), false);
    }

    private void renderMarkers() {
        int version = ++stateVersion;
        post(() -> {
            if (stateVersion != version) return;
            markers.removeAllViews();
            if (layout == null) return;
            int firstLine = pages.get(page), endLine = endLine();
            int top = layout.getLineTop(firstLine);
            for (int i = 0; i < groups.length(); i++) {
                JSONObject group = groups.optJSONObject(i);
                if (group == null || group.optInt("count") <= 0) continue;
                int index = group.optInt("paragraph", -1);
                if (index < 0 || index >= starts.length) continue;
                int line = layout.getLineForOffset(starts[index]);
                if (line < firstLine || line >= endLine) continue;
                TextView bubble = new TextView(getContext());
                int count = group.optInt("count");
                bubble.setText(count > 99 ? "99+" : Integer.toString(count));
                bubble.setTextColor(Color.BLACK);
                bubble.setTextSize(13);
                bubble.setGravity(android.view.Gravity.CENTER);
                bubble.setContentDescription("第 " + (index + 1) + " 段，" + count + " 条段评");
                GradientDrawable shape = new GradientDrawable();
                shape.setColor(Color.WHITE);
                shape.setStroke(dp(1), Color.BLACK);
                shape.setCornerRadius(dp(5));
                bubble.setBackground(shape);
                int height = Math.min(dp(30), layout.getLineTop(line + 1) - layout.getLineTop(line));
                LayoutParams placement = new LayoutParams(dp(39), height);
                placement.leftMargin = getWidth() - gutter + dp(7);
                placement.topMargin = pad + layout.getLineTop(line) - top;
                markers.addView(bubble, placement);
                bubble.setOnClickListener(v -> actions.showComments(index));
                bubble.setFocusable(true);
            }
        });
    }
}
