package io.paper.reader;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public final class MainActivity extends Activity {
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService foreground = Executors.newSingleThreadExecutor();
    private final ExecutorService discussion = Executors.newSingleThreadExecutor();
    private final ExecutorService downloads = Executors.newSingleThreadExecutor();
    private final Fanqie fanqie = new Fanqie();
    private final Ink.Counts inkCounts = new Ink.Counts();
    private SharedPreferences prefs, account;
    private Library library;
    private Books books;
    private LinearLayout root;
    private TextView notice, readingLabel, pageLabel, downloadLabel;
    private FrameLayout readerFrame, commentSlot;
    private LinearLayout chapterActions;
    private ReaderPage reader;
    private Ink ink;
    private JSONObject openBook, body, commentData;
    private JSONArray chapters;
    private Set<String> offlineChapters = Collections.emptySet();
    private int chapterIndex, paragraph, offset, screenVersion, readerVersion;
    private final ArrayList<String> commentCursors = new ArrayList<>();
    private int panelVersion;
    private Future<?> commentLoad, panelLoad;
    private String screen = "";
    private boolean localTab, loadingChapter, includeComments = true;
    private String commentError = "";
    private volatile boolean cancelDownload;
    private boolean downloading, destroyed;
    private String downloadingBook, downloadStatus = "";
    private boolean syncing;
    private Runnable qrPoll;

    interface Job<T> { T get() throws Exception; }
    interface Result<T> { void show(T result); }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("reader", MODE_PRIVATE);
        account = getSharedPreferences("fanqie-account", MODE_PRIVATE);
        library = new Library(getApplicationContext());
        books = new Books(library, fanqie, BuiltInText.shared(this), prefs.getInt("cache", 4));
        home();
    }

    private <T> Future<?> run(ExecutorService executor, Job<T> work, Result<T> success, Result<String> error) {
        return runWithFailure(executor, work, success, failure -> error.show(errorMessage(failure)));
    }

    private <T> Future<?> runWithFailure(ExecutorService executor, Job<T> work, Result<T> success, Result<Exception> error) {
        return executor.submit(() -> {
            try {
                T result = work.get();
                ui.post(() -> { if (!destroyed) success.show(result); });
            } catch (Exception e) {
                ui.post(() -> { if (!destroyed) error.show(e); });
            }
        });
    }

    private String errorMessage(Exception e) {
        if (e instanceof org.json.JSONException || e instanceof ClassCastException) return "接口或本地数据格式无法识别";
        if (e instanceof java.net.SocketTimeoutException) return "连接超时，请重试";
        if (e instanceof java.net.UnknownHostException || e instanceof java.net.ConnectException) return "无法联网，请检查网络";
        if ((e instanceof IOException || e instanceof IllegalArgumentException) && e.getMessage() != null) return e.getMessage();
        return "操作失败，请重试";
    }

    private int dp(int value) {
        return Math.round(getResources().getDisplayMetrics().density * value);
    }

    private LinearLayout column() {
        LinearLayout result = new LinearLayout(this);
        result.setOrientation(LinearLayout.VERTICAL);
        return result;
    }

    private LinearLayout row() {
        LinearLayout result = new LinearLayout(this);
        result.setGravity(Gravity.CENTER_VERTICAL);
        return result;
    }

    private TextView text(String content, int size) {
        TextView view = new TextView(this);
        view.setText(content);
        view.setTextColor(Color.BLACK);
        view.setTextSize(size);
        return view;
    }

    private TextView action(String label, boolean filled, Runnable click) {
        TextView view = text(label, 15);
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(dp(45));
        view.setPadding(dp(9), dp(6), dp(9), dp(6));
        GradientDrawable background = new GradientDrawable();
        background.setColor(filled ? Color.BLACK : Color.WHITE);
        background.setStroke(dp(1), Color.BLACK);
        view.setBackground(background);
        if (filled) view.setTextColor(Color.WHITE);
        view.setOnClickListener(v -> click.run());
        view.setFocusable(true);
        return view;
    }

    private void rowAction(LinearLayout row, String label, boolean filled, Runnable click) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
        if (row.getChildCount() != 0) params.leftMargin = dp(7);
        row.addView(action(label, filled, click), params);
    }

    private void rule(LinearLayout container) {
        View line = new View(this);
        line.setBackgroundColor(Color.BLACK);
        container.addView(line, new LinearLayout.LayoutParams(-1, dp(1)));
    }

    private ScrollView scroller(LinearLayout content) {
        ScrollView scroll = new ScrollView(this) {
            @Override public void fling(int velocityY) { }
        };
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(content, new ScrollView.LayoutParams(-1, -2));
        return scroll;
    }

    private void show(String page, boolean padding) {
        screen = page;
        screenVersion++;
        cancelCommentWork();
        if (qrPoll != null) ui.removeCallbacks(qrPoll);
        qrPoll = null;
        if (ink != null) ink.close();
        ink = null;
        reader = null;
        commentSlot = null;
        downloadLabel = null;
        root = column();
        root.setBackgroundColor(Color.WHITE);
        if (padding) root.setPadding(dp(19), dp(12), dp(19), dp(12));
        setContentView(root);
    }

    private void heading(String eyebrow, String title, String subtitle) {
        TextView overline = text(eyebrow, 12);
        overline.setLetterSpacing(0.11f);
        root.addView(overline);
        TextView heading = text(title, 30);
        heading.setTypeface(Typeface.SERIF, Typeface.BOLD);
        heading.setPadding(0, dp(6), 0, dp(7));
        root.addView(heading);
        TextView support = text(subtitle, 14);
        support.setPadding(0, 0, 0, dp(13));
        root.addView(support);
        rule(root);
    }

    private void status(String message) {
        notice.setText(message);
        notice.setVisibility(message.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void statusLine() {
        notice = text("", 14);
        notice.setPadding(0, dp(8), 0, dp(8));
        root.addView(notice);
        status("");
    }

    private void home() {
        show("home", true);
        heading("纸页 / PAPER READER", "我的书架", "黑白排版 · 番茄只读同步 · 离线阅读");
        LinearLayout tabs = row();
        tabs.setPadding(0, dp(12), 0, dp(8));
        rowAction(tabs, "番茄书架", !localTab, () -> { localTab = false; home(); });
        rowAction(tabs, "本地下载", localTab, () -> { localTab = true; home(); });
        rowAction(tabs, "设置", false, this::settings);
        root.addView(tabs);
        if (!localTab) {
            LinearLayout tools = row();
            rowAction(tools, account.contains("session") ? "同步书架与进度" : "扫码连接番茄", false,
                    () -> { if (account.contains("session")) sync(); else login(); });
            rowAction(tools, "按书号打开", false, this::openById);
            root.addView(tools);
        }
        statusLine();
        if (syncing) status("正在读取番茄书架和进度…");
        LinearLayout entries = column();
        root.addView(scroller(entries), new LinearLayout.LayoutParams(-1, 0, 1));
        boolean serveLocal = localTab;
        int generation = screenVersion;
        run(foreground, () -> serveLocal ? library.downloadedBooks() : library.array("shelf", "", ""),
                records -> {
                    if (screenVersion != generation) return;
                    try {
                        if (!serveLocal) bookRow(entries, Books.sampleBook());
                        for (int i = 0; i < records.length(); i++) bookRow(entries, records.getJSONObject(i));
                        if (serveLocal && records.length() == 0) {
                            entries.addView(text("暂无下载。打开一本书后，点右上角「更多」下载。", 16));
                        }
                    } catch (Exception malformed) {
                        status("本地书架无法读取");
                    }
                }, error -> { if (screenVersion == generation) status(error); });
    }

    private void bookRow(LinearLayout entries, JSONObject book) {
        LinearLayout item = column();
        item.setPadding(dp(4), dp(15), dp(4), dp(15));
        TextView title = text(book.optString("title"), 20);
        title.setTypeface(Typeface.SERIF, Typeface.BOLD);
        item.addView(title);
        String author = Data.value(book, "author");
        String cloud = Data.value(book, "cloudChapter");
        String extra = cloud.isEmpty() ? "" : "番茄进度：" + book.optString("cloudTitle", cloud);
        if (!cloud.isEmpty() && Data.value(book, "cloudTitle").isEmpty()) extra = "番茄进度：章节 " + cloud;
        if (book.optBoolean("cloudOnly")) extra += " · 云端阅读记录";
        String description = author.isEmpty() ? extra : extra.isEmpty() ? author : author + "  ·  " + extra;
        if (!description.isEmpty()) item.addView(text(description, 14));
        item.setFocusable(true);
        item.setOnClickListener(v -> open(book, localTab));
        entries.addView(item, new LinearLayout.LayoutParams(-1, -2));
        rule(entries);
    }

    private void sync() {
        if (syncing) return;
        String session = account.getString("session", "");
        if (session.isEmpty()) { login(); return; }
        syncing = true;
        status("正在读取番茄书架和进度…");
        run(foreground, () -> {
            JSONArray result = fanqie.shelf(session);
            library.put("shelf", "", "", result.toString());
            return result.length();
        }, count -> {
            syncing = false;
            if ("home".equals(screen)) {
                home();
                status("已同步 " + count + " 本书及可用章节进度");
            }
        }, error -> {
            syncing = false;
            if ("home".equals(screen)) status(error);
        });
    }

    private void login() {
        show("login", true);
        heading("番茄小说 / 账号", "扫码连接", "打开手机番茄小说，扫描二维码并确认登录。");
        statusLine();
        status("正在申请二维码…");
        ImageView image = new ImageView(this);
        image.setContentDescription("番茄登录二维码");
        LinearLayout.LayoutParams qrSize = new LinearLayout.LayoutParams(dp(210), dp(210));
        qrSize.gravity = Gravity.CENTER_HORIZONTAL;
        root.addView(image, qrSize);
        LinearLayout actions = row();
        rowAction(actions, "返回", false, this::home);
        rowAction(actions, "换一张二维码", false, this::login);
        root.addView(actions);
        int generation = screenVersion;
        run(foreground, fanqie::startLogin, request -> {
            if (screenVersion != generation) return;
            image.setImageBitmap(request.qr);
            status("等待手机扫码");
            pollLogin(request, generation);
        }, error -> { if (screenVersion == generation) status(error); });
    }

    private void pollLogin(Fanqie.Login request, int generation) {
        qrPoll = () -> run(foreground, () -> {
            String result = fanqie.poll(request);
            return new String[]{result, "connected".equals(result) ? fanqie.serialize(request) : ""};
        }, result -> {
            if (generation != screenVersion) return;
            switch (result[0]) {
                case "connected":
                    status("已确认，正在连接书架…");
                    run(foreground, () -> {
                        library.clearShelf();
                        return true;
                    }, ignored -> {
                        if (generation != screenVersion) return;
                        account.edit().putString("session", result[1]).apply();
                        localTab = false;
                        home();
                        sync();
                    }, error -> { if (generation == screenVersion) status(error); });
                    break;
                case "expired":
                case "cancelled":
                case "canceled":
                    status("二维码已失效，请换一张。");
                    break;
                default:
                    if ("scanned".equals(result[0]) || "confirming".equals(result[0])
                            || "confirm".equals(result[0])) status("已扫码，请在手机上确认。");
                    pollLogin(request, generation);
            }
        }, error -> { if (screenVersion == generation) status(error + "。可换一张二维码重试。"); });
        ui.postDelayed(qrPoll, 3000);
    }

    private void openById() {
        show("book-id", true);
        heading("番茄小说 / 公开目录", "按书号打开", "输入番茄作品分享链接中的书号（纯数字）。");
        EditText field = new EditText(this);
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_NUMBER);
        field.setHint("作品书号");
        root.addView(field);
        statusLine();
        LinearLayout actions = row();
        rowAction(actions, "返回", false, this::home);
        rowAction(actions, "打开", true, () -> {
            String id = field.getText().toString().trim();
            if (!id.matches("[0-9]{1,24}")) { status("请输入有效书号"); return; }
            ((android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
                    .hideSoftInputFromWindow(field.getWindowToken(), 0);
            try { open(Data.object("id", id, "title", "番茄作品 " + id), false); }
            catch (Exception ignored) { status("无法打开作品"); }
        });
        root.addView(actions);
    }

    private static final class OpenedBook {
        final JSONArray directory;
        final Set<String> saved;

        OpenedBook(JSONArray directory, Set<String> saved) {
            this.directory = directory;
            this.saved = saved;
        }
    }

    private void open(JSONObject book, boolean preferOffline) {
        status("正在打开目录…");
        int generation = ++screenVersion;
        String id = book.optString("id");
        run(foreground, () -> new OpenedBook(books.directory(id, false), library.savedChapters(id)), result -> {
            if (screenVersion != generation) return;
            openBook = book;
            chapters = result.directory;
            offlineChapters = result.saved;
            chapterIndex = 0;
            paragraph = offset = 0;
            String local = prefs.getString("position/" + id, "");
            String[] saved = local.split(":", -1);
            int localIndex = saved.length == 3 ? locate(saved[0]) : -1;
            int cloudIndex = locate(Data.value(book, "cloudChapter"));
            int available = -1;
            if (preferOffline && !offlineChapters.isEmpty()) {
                for (int i = 0; i < chapters.length(); i++) {
                    if (offlineChapters.contains(chapterId(i))) {
                        available = i;
                        break;
                    }
                }
                if (localIndex >= 0 && !offlineChapters.contains(chapterId(localIndex))) localIndex = -1;
                if (cloudIndex >= 0 && !offlineChapters.contains(chapterId(cloudIndex))) cloudIndex = -1;
            }
            body = null;
            commentData = null;
            commentError = "";
            chapterIndex = localIndex >= 0 ? localIndex : cloudIndex >= 0 ? cloudIndex : Math.max(available, 0);
            reading();
            if (localIndex >= 0) {
                load(chapterIndex, nonnegative(saved[1]), nonnegative(saved[2]), false, false);
            } else {
                load(chapterIndex, 0, 0, false, false);
            }
        }, error -> { if (screenVersion == generation) status(error); });
    }

    private static int nonnegative(String value) {
        try { return Math.max(0, Integer.parseInt(value)); }
        catch (NumberFormatException invalid) { return 0; }
    }

    private int locate(String chapter) {
        for (int i = 0; i < chapters.length(); i++) {
            if (chapter.equals(chapters.optJSONObject(i).optString("id"))) return i;
        }
        return -1;
    }

    private String bookId() {
        return openBook.optString("id");
    }

    private String chapterId(int index) {
        return chapters.optJSONObject(index).optString("id");
    }

    private void reading() {
        show("reader", false);
        loadingChapter = false;
        LinearLayout bar = row();
        bar.setPadding(dp(10), dp(7), dp(10), dp(7));
        bar.addView(action("书架", false, this::home));
        LinearLayout labels = column();
        labels.setPadding(dp(5), 0, dp(5), 0);
        readingLabel = text("", 15);
        readingLabel.setGravity(Gravity.CENTER);
        readingLabel.setSingleLine(true);
        readingLabel.setEllipsize(android.text.TextUtils.TruncateAt.END);
        labels.addView(readingLabel);
        pageLabel = text("", 12);
        pageLabel.setGravity(Gravity.CENTER);
        labels.addView(pageLabel);
        bar.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        bar.addView(action("更多", false, this::readerMenu));
        root.addView(bar);
        rule(root);

        readerFrame = new FrameLayout(this);
        readerFrame.addOnLayoutChangeListener((view, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            if (view == readerFrame && commentSlot != null && b - t != oldB - oldT) {
                FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) commentSlot.getLayoutParams();
                params.height = Math.max(dp(1), (b - t) * 2 / 5);
                commentSlot.setLayoutParams(params);
            }
        });
        root.addView(readerFrame, new LinearLayout.LayoutParams(-1, 0, 1));
        ink = new Ink(ui, readerFrame, prefs.getInt("merge", 45), prefs.getInt("full", 6), inkCounts);
        reader = new ReaderPage(this, prefs.getInt("font", 21), new ReaderPage.Actions() {
            @Override public void step(int direction) { turn(direction); }
            @Override public void showComments(int index) { openComments(index); }
            @Override public void changes(Rect area, boolean turnedPage) { if (ink != null) ink.change(area, turnedPage); }
            @Override public void position(int currentParagraph, int currentOffset) {
                paragraph = currentParagraph;
                offset = currentOffset;
                prefs.edit().putString("position/" + bookId(), chapterId(chapterIndex) + ":" + paragraph + ":" + offset).apply();
                updateReadingLabel();
            }
        });
        readerFrame.addView(reader, new FrameLayout.LayoutParams(-1, -1));
        rule(root);
        LinearLayout footer = row();
        footer.setPadding(dp(10), dp(7), dp(10), dp(7));
        rowAction(footer, "上一页", false, () -> turn(-1));
        rowAction(footer, "目录", false, () -> {
            if (!loadingChapter) catalog(chapterIndex / 40);
        });
        rowAction(footer, "下一页", true, () -> turn(1));
        statusLine();
        notice.setPadding(dp(14), dp(4), dp(14), dp(4));
        chapterActions = row();
        chapterActions.setPadding(dp(10), 0, dp(10), dp(7));
        chapterActions.setVisibility(View.GONE);
        root.addView(chapterActions);
        root.addView(footer);
        if (body != null) renderChapter(paragraph, offset, false, false);
        else updateReadingLabel();
    }

    private void updateReadingLabel() {
        String title = body == null ? openBook.optString("title") : body.optString("title");
        String page = reader == null || body == null ? "" : reader.label();
        readingLabel.setText(title);
        pageLabel.setText(page);
    }

    private void load(int index, int start, int at, boolean end, boolean turnedPage) {
        if (loadingChapter || index < 0 || index >= chapters.length()) return;
        cancelCommentWork();
        loadingChapter = true;
        notice.setOnClickListener(null);
        chapterActions.setVisibility(View.GONE);
        status(body == null ? "正在打开章节…" : "");
        int generation = screenVersion;
        String book = bookId();
        JSONObject chapter = chapters.optJSONObject(index);
        String session = account.getString("session", "");
        FullTextSource fullText = fullTextSource();
        runWithFailure(foreground, () -> books.readChapter(book, chapter, session, fullText), value -> {
            if (generation != screenVersion) return;
            loadingChapter = false;
            chapterIndex = index;
            body = value;
            if (!Data.value(value, "bookTitle").isEmpty() && openBook.optString("title").equals("番茄作品 " + bookId())) {
                try {
                    openBook.put("title", value.getString("bookTitle"));
                    if (!Data.value(value, "author").isEmpty()) openBook.put("author", value.getString("author"));
                } catch (org.json.JSONException malformed) {
                    // Title metadata is optional; keep the book ID label if it is unavailable.
                }
            }
            commentData = null;
            commentError = "";
            ++readerVersion;
            renderChapter(start, at, end, turnedPage);
            loadComments();
        }, error -> {
            if (generation != screenVersion) return;
            loadingChapter = false;
            if (error instanceof Fanqie.ChapterUnavailable) {
                showChapterUnavailable(index, error.getMessage());
            } else {
                status(errorMessage(error) + " · 点击重试");
                notice.setOnClickListener(v -> load(index, start, at, end, turnedPage));
            }
        });
    }

    private void showChapterUnavailable(int index, String message) {
        status(chapters.optJSONObject(index).optString("title") + "：\n" + message);
        chapterActions.removeAllViews();
        rowAction(chapterActions, "打开番茄链接", true, () -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(Fanqie.chapterLink(chapterId(index))))
                        .addCategory(Intent.CATEGORY_BROWSABLE));
            } catch (ActivityNotFoundException unavailable) {
                status("设备上没有可打开番茄章节链接的应用");
            }
        });
        rowAction(chapterActions, "查看目录", false, () -> catalog(index / 40));
        chapterActions.setVisibility(View.VISIBLE);
    }

    private void renderChapter(int start, int at, boolean end, boolean turnedPage) {
        status("");
        reader.content(body.optJSONArray("paragraphs"), start, at, end, turnedPage);
        if (commentData != null) reader.comments(commentData.optJSONArray("groups"));
        updateReadingLabel();
    }

    private String commentSource() {
        return prefs.getString("comments", "");
    }

    private FullTextSource fullTextSource() {
        return new FullTextSource(prefs.getString("textEndpoint", ""), prefs.getString("textToken", ""));
    }

    private void loadComments() {
        int generation = screenVersion;
        int version = readerVersion;
        String book = bookId(), chapter = chapterId(chapterIndex), source = commentSource();
        JSONObject current = body;
        commentLoad = run(discussion, () -> books.comments(book, chapter, current, source), value -> {
            if (generation != screenVersion || version != readerVersion) return;
            commentData = value;
            commentError = "";
            if (value != null) reader.comments(value.optJSONArray("groups"));
        }, error -> {
            if (generation == screenVersion && version == readerVersion) {
                commentError = error;
            }
        });
    }

    private void turn(int direction) {
        if (reader == null || body == null || loadingChapter) return;
        closeComments();
        if (reader.turn(direction)) {
            chapterActions.setVisibility(View.GONE);
            status("");
            return;
        }
        int index = chapterIndex + direction;
        if (index >= 0 && index < chapters.length()) load(index, 0, 0, direction < 0, true);
    }

    private void openComments(int index) {
        if (commentData == null) return;
        JSONArray groups = commentData.optJSONArray("groups");
        for (int i = 0; i < groups.length(); i++) {
            JSONObject group = groups.optJSONObject(i);
            if (group.optInt("paragraph") == index) {
                if (group.has("upstreamIndex")) {
                    commentCursors.clear();
                    commentCursors.add("");
                    loadCommentPage(index, group, 0);
                } else {
                    showComments(index, group, 0);
                }
                return;
            }
        }
    }

    private void showComments(int index, JSONObject group, int page) {
        JSONArray items = group.optJSONArray("items");
        JSONArray displayed = new JSONArray();
        for (int i = page; i < Math.min(items.length(), page + 3); i++) displayed.put(items.optJSONObject(i));
        Runnable previous = page > 0 ? () -> showComments(index, group, page - 3) : null;
        Runnable next = page + 3 < items.length() ? () -> showComments(index, group, page + 3) : null;
        renderCommentPanel(index, group.optInt("count"), displayed, "此段暂未提供评论正文。", previous, next, null);
    }

    private void loadCommentPage(int index, JSONObject group, int page) {
        if (panelLoad != null) panelLoad.cancel(true);
        int generation = ++panelVersion;
        int screenGeneration = screenVersion;
        String book = bookId(), chapter = chapterId(chapterIndex), cursor = commentCursors.get(page);
        JSONObject metadata = commentData;
        JSONObject current = body;
        int count = group.optInt("count");
        Runnable previous = page > 0 ? () -> loadCommentPage(index, group, page - 1) : null;
        renderCommentPanel(index, count, new JSONArray(), "正在加载本段评论…", previous, null, null);
        panelLoad = run(discussion, () -> books.commentPage(book, chapter, current, metadata, group, cursor, false), value -> {
            if (screenGeneration != screenVersion || generation != panelVersion) return;
            while (commentCursors.size() > page + 1) commentCursors.remove(commentCursors.size() - 1);
            String nextCursor = Data.value(value, "nextCursor");
            Runnable next = null;
            if (!nextCursor.isEmpty() && !commentCursors.contains(nextCursor)) {
                commentCursors.add(nextCursor);
                next = () -> loadCommentPage(index, group, page + 1);
            }
            renderCommentPanel(index, count, value.optJSONArray("items"), "本次没有可显示的评论。", previous, next, null);
        }, error -> {
            if (screenGeneration != screenVersion || generation != panelVersion) return;
            renderCommentPanel(index, count, new JSONArray(), error, previous, null,
                    () -> loadCommentPage(index, group, page));
        });
    }

    private void renderCommentPanel(int index, int count, JSONArray items, String empty,
                                    Runnable previous, Runnable next, Runnable retry) {
        if (commentSlot == null) {
            commentSlot = new FrameLayout(this);
            commentSlot.setBackgroundColor(Color.WHITE);
            commentSlot.setClickable(true);
            readerFrame.addView(commentSlot, new FrameLayout.LayoutParams(-1, Math.max(dp(1), readerFrame.getHeight() * 2 / 5), Gravity.BOTTOM));
        }
        commentSlot.removeAllViews();
        LinearLayout panel = column();
        rule(panel);
        LinearLayout header = row();
        header.setPadding(dp(13), dp(5), dp(13), dp(5));
        TextView commentLabel = text("第 " + (index + 1) + " 段  /  " + count + " 条段评", 16);
        commentLabel.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        header.addView(commentLabel, new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(action("关闭", false, this::closeComments));
        panel.addView(header);
        LinearLayout list = column();
        list.setPadding(dp(14), 0, dp(14), 0);
        if (items.length() == 0) list.addView(text(empty, 15));
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            TextView message = text(item.optString("author", "读者") + "  ·  " + item.optString("text"), 16);
            message.setPadding(0, dp(7), 0, dp(7));
            list.addView(message);
        }
        panel.addView(scroller(list), new LinearLayout.LayoutParams(-1, 0, 1));
        if (previous != null || next != null || retry != null) {
            LinearLayout paging = row();
            paging.setPadding(dp(13), 0, dp(13), dp(5));
            if (previous != null) rowAction(paging, "上一组", false, previous);
            if (next != null) rowAction(paging, "下一组", false, next);
            if (retry != null) rowAction(paging, "重试", false, retry);
            panel.addView(paging);
        }
        commentSlot.addView(panel, new FrameLayout.LayoutParams(-1, -1));
        refreshPanel();
    }

    private void refreshPanel() {
        int height = readerFrame.getHeight();
        ink.change(new Rect(0, height - height * 2 / 5, readerFrame.getWidth(), height), false);
    }

    private void closeComments() {
        cancelPanelLoad();
        if (commentSlot == null) return;
        readerFrame.removeView(commentSlot);
        commentSlot = null;
        refreshPanel();
    }

    private void cancelPanelLoad() {
        panelVersion++;
        if (panelLoad != null) panelLoad.cancel(true);
        panelLoad = null;
    }

    private void cancelCommentWork() {
        cancelPanelLoad();
        if (commentLoad != null) commentLoad.cancel(true);
        commentLoad = null;
    }

    private void selectChapter(int index) {
        body = null;
        commentData = null;
        commentError = "";
        chapterIndex = index;
        paragraph = offset = 0;
        reading();
        load(index, 0, 0, false, false);
    }

    private void returnToReader() {
        reading();
        if (body == null) load(chapterIndex, 0, 0, false, false);
        else if (commentData == null) loadComments();
    }

    private void catalog(int page) {
        show("catalog", true);
        heading("纸页 / 目录", openBook.optString("title"), "共 " + chapters.length() + " 章");
        LinearLayout actions = row();
        rowAction(actions, "返回正文", true, this::returnToReader);
        if (page > 0) rowAction(actions, "上一组", false, () -> catalog(page - 1));
        if ((page + 1) * 40 < chapters.length()) rowAction(actions, "下一组", false, () -> catalog(page + 1));
        root.addView(actions);
        if (!Books.SAMPLE.equals(bookId())) {
            root.addView(action("更新目录与网页可读状态", false, () -> refreshCatalog(page)));
            statusLine();
        }
        LinearLayout list = column();
        for (int i = page * 40; i < Math.min(chapters.length(), (page + 1) * 40); i++) {
            final int index = i;
            JSONObject chapter = chapters.optJSONObject(i);
            String restriction = chapter.optString("webRestriction");
            String availability = offlineChapters.contains(chapterId(i)) ? "已下载"
                    : Fanqie.APP_ONLY.equals(restriction) ? "通过完整正文源读取" : restriction;
            String label = chapter.optString("title");
            if (!availability.isEmpty()) label += "\n" + availability;
            TextView item = text((i == chapterIndex ? "●  " : "") + label, 17);
            item.setPadding(dp(3), dp(11), dp(3), dp(11));
            item.setOnClickListener(v -> selectChapter(index));
            item.setFocusable(true);
            list.addView(item);
            rule(list);
        }
        root.addView(scroller(list), new LinearLayout.LayoutParams(-1, 0, 1));
    }

    private void refreshCatalog(int page) {
        String id = bookId(), current = chapterId(chapterIndex);
        int generation = screenVersion;
        status("正在更新目录…");
        run(foreground, () -> books.directory(id, true), result -> {
            if (screenVersion != generation) return;
            JSONArray previous = chapters;
            chapters = result;
            int updated = locate(current);
            if (updated < 0) {
                chapters = previous;
                status("当前章节已不在云端目录中。");
                return;
            }
            chapterIndex = updated;
            catalog(Math.min(page, (chapters.length() - 1) / 40));
        }, error -> { if (screenVersion == generation) status(error); });
    }

    private void readerMenu() {
        String refresh = ink.status();
        show("menu", true);
        heading("纸页 / 阅读工具", openBook.optString("title"), refresh);
        LinearLayout actions = row();
        rowAction(actions, "返回正文", true, this::returnToReader);
        rowAction(actions, "全刷请求", false, () -> { returnToReader(); readerFrame.post(() -> { if (ink != null) ink.full(); }); });
        root.addView(actions);
        statusLine();
        if (!commentError.isEmpty()) {
            status("段评：" + commentError);
            root.addView(action("重试段评", false, this::returnToReader));
        }
        int cloudIndex = locate(Data.value(openBook, "cloudChapter"));
        if (cloudIndex >= 0) root.addView(action("跳至番茄云端章节", false, () -> selectChapter(cloudIndex)));
        root.addView(action("本地下载", false, this::downloadScreen));
        if (!Books.SAMPLE.equals(bookId())) root.addView(action("章节目录", false, () -> catalog(chapterIndex / 40)));
    }

    private void downloadScreen() {
        show("download", true);
        heading("纸页 / 离线", "下载到本地", openBook.optString("title"));
        boolean nativeComments = !Books.SAMPLE.equals(bookId()) && commentSource().isEmpty();
        if (!downloading) {
            String with = nativeComments ? "当前章含段评首批（点击切换）" : "含段评（点击切换）";
            root.addView(action(includeComments ? with : "仅正文（点击切换）", includeComments,
                    () -> { includeComments = !includeComments; downloadScreen(); }));
        }
        LinearLayout choices = row();
        if (!downloading) {
            rowAction(choices, "当前章", false, () -> startDownload(false));
            rowAction(choices, nativeComments ? "整本正文" : "整本书", true, () -> startDownload(true));
        } else {
            rowAction(choices, "停止下载", false, () -> {
                cancelDownload = true;
                downloadLabel.setText("正在停止，已保存内容仍可阅读…");
            });
        }
        root.addView(choices);
        downloadLabel = text(bookId().equals(downloadingBook) ? downloadStatus : downloading ? "正在下载另一本书…" : "", 15);
        downloadLabel.setPadding(0, dp(10), 0, dp(10));
        root.addView(downloadLabel);
        root.addView(action("返回正文", false, this::returnToReader));
    }

    private void startDownload(boolean entireBook) {
        if (downloading) return;
        downloading = true;
        cancelDownload = false;
        downloadingBook = bookId();
        downloadStatus = !entireBook && includeComments ? "正在保存当前章正文和段评…" : "正在准备下载…";
        downloadScreen();
        JSONObject book = openBook;
        JSONArray directory = chapters;
        int current = chapterIndex;
        String id = bookId(), source = commentSource();
        FullTextSource fullText = fullTextSource();
        boolean include = includeComments && (!entireBook || Books.SAMPLE.equals(id) || !source.isEmpty());
        run(downloads, () -> {
            JSONArray target = entireBook ? books.directory(id, true) : directory;
            int skipped = 0;
            if (entireBook) {
                int total = target.length();
                target = books.downloadable(id, target, fullText);
                skipped = total - target.length();
                if (target.length() == 0) throw new IOException("这本书没有可下载的已开放章节");
            }
            int first = entireBook ? 0 : current, end = entireBook ? target.length() : first + 1;
            books.download(book, target, first, end, source, include, fullText, () -> cancelDownload, (saved, count) ->
                    ui.post(() -> {
                        if (!destroyed && !cancelDownload) reportDownload("已保存 " + saved + " / " + count + " 章");
                    }));
            return "下载完成 · " + (end - first) + " 章" + (skipped == 0 ? "" : "；跳过需解锁的 " + skipped + " 章");
        }, result -> finishDownload(cancelDownload ? "下载已停止，已保存内容可离线阅读。" : result),
                error -> finishDownload(cancelDownload ? "下载已停止，已保存内容可离线阅读。" : error + "。已保存内容可离线阅读，重试将跳过已保存章节。"));
    }

    private void reportDownload(String message) {
        downloadStatus = message;
        if (downloadLabel != null && bookId().equals(downloadingBook)) downloadLabel.setText(message);
    }

    private void finishDownload(String message) {
        downloading = false;
        reportDownload(message);
        if (!"home".equals(screen) && bookId().equals(downloadingBook)) {
            String id = bookId();
            run(foreground, () -> library.savedChapters(id), saved -> {
                if (openBook != null && id.equals(bookId())) offlineChapters = saved;
            }, ignored -> { });
        }
        if ("download".equals(screen)) downloadScreen();
        if ("home".equals(screen) && localTab) home();
    }

    private void settings() {
        show("settings", true);
        heading("纸页 / 设置", "墨水屏设置", "自动全刷依赖设备接口；未提供接口时由系统管理刷新。");
        LinearLayout content = column();
        root.addView(scroller(content), new LinearLayout.LayoutParams(-1, 0, 1));
        setting(content, "正文字号", "font", 21, new int[]{18, 21, 24, 27}, " sp");
        setting(content, "合并刷新窗口", "merge", 45, new int[]{16, 30, 45, 70, 100}, " ms");
        setting(content, "自动全刷间隔", "full", 6, new int[]{0, 4, 6, 8, 12, 20}, " 页");
        setting(content, "最近章节缓存", "cache", 4, new int[]{2, 4, 8}, " 章");
        TextView linkLabel = text("段评源（留空使用番茄段评）", 16);
        content.addView(linkLabel);
        EditText source = new EditText(this);
        source.setText(commentSource());
        source.setSingleLine(true);
        source.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        source.setHint("https://…/comments");
        content.addView(source);
        statusLine();
        content.addView(action("保存段评源", false, () -> {
            try {
                String address = Books.endpoint(source.getText().toString().trim());
                prefs.edit().putString("comments", address).apply();
                status(address.isEmpty() ? "已使用内置番茄段评" : "段评源已保存");
            } catch (IllegalArgumentException error) {
                status("请输入不含账号、参数或片段的 HTTPS 段评接口地址");
            }
        }));
        content.addView(text("自定义正文源（留空使用内置番茄正文）", 16));
        EditText endpoint = new EditText(this);
        endpoint.setSingleLine(true);
        endpoint.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        endpoint.setText(fullTextSource().endpoint);
        endpoint.setHint("https://…/chapter");
        content.addView(endpoint);
        EditText token = new EditText(this);
        token.setSingleLine(true);
        token.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        token.setText(prefs.getString("textToken", ""));
        token.setHint("正文源 Bearer 令牌（可选）");
        content.addView(token);
        content.addView(action("保存正文源", false, () -> {
            try {
                String address = Books.endpoint(endpoint.getText().toString().trim());
                String secret = token.getText().toString().trim();
                if (!secret.isEmpty() && !secret.matches("[A-Za-z0-9._~+/=-]+")) throw new IllegalArgumentException("正文源令牌格式无效");
                prefs.edit().putString("textEndpoint", address)
                        .putString("textToken", address.isEmpty() ? "" : secret).apply();
                status(address.isEmpty() ? "已使用内置番茄正文" : "自定义正文源已保存");
            } catch (IllegalArgumentException invalid) {
                status(invalid.getMessage());
            }
        }));
        content.addView(action("重新扫码连接番茄", false, this::login));
        if (account.contains("session")) content.addView(action("退出番茄账号", false, () -> {
            int generation = screenVersion;
            account.edit().remove("session").apply();
            run(foreground, () -> { library.clearShelf(); return true; },
                    ignored -> { if (generation == screenVersion) home(); },
                    error -> { if (generation == screenVersion) status(error); });
        }));
        root.addView(action("返回书架", true, this::home));
    }

    private void setting(LinearLayout content, String label, String key, int initial, int[] choices, String unit) {
        int current = prefs.getInt(key, initial);
        int next = 0;
        for (int i = 0; i < choices.length; i++) if (choices[i] == current) next = choices[(i + 1) % choices.length];
        int value = next;
        content.addView(action(label + "  ·  " + (current == 0 ? "停用" : current + unit), false, () -> {
            prefs.edit().putInt(key, value).apply();
            if ("cache".equals(key)) books.cacheSize(value);
            settings();
        }));
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if ("reader".equals(screen)) {
            int code = event.getKeyCode();
            boolean pressed = event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0;
            if (code == KeyEvent.KEYCODE_PAGE_DOWN || code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (pressed) turn(1);
                return true;
            }
            if (code == KeyEvent.KEYCODE_PAGE_UP || code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (pressed) turn(-1);
                return true;
            }
            if (code == KeyEvent.KEYCODE_REFRESH) {
                if (pressed) ink.full();
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @Override public void onBackPressed() {
        switch (screen) {
            case "reader":
                if (commentSlot != null) closeComments();
                else home();
                break;
            case "catalog":
            case "download":
            case "menu":
                returnToReader();
                break;
            case "home":
                super.onBackPressed();
                break;
            default:
                home();
        }
    }

    @Override protected void onDestroy() {
        destroyed = true;
        cancelDownload = true;
        if (ink != null) ink.close();
        ui.removeCallbacksAndMessages(null);
        foreground.shutdownNow();
        discussion.shutdownNow();
        downloads.shutdownNow();
        super.onDestroy();
    }
}
