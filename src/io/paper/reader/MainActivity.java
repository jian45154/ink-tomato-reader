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
import android.os.SystemClock;
import android.text.InputType;
import android.text.Layout;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.StaticLayout;
import android.text.method.LinkMovementMethod;
import android.text.style.AbsoluteSizeSpan;
import android.text.style.ClickableSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Collections;
import java.util.HashSet;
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
    private LinearLayout root, topBar, bottomBar;
    private TextView notice, bookLabel, readingLabel, pageLabel, downloadLabel;
    private FrameLayout readerFrame, commentSlot, stylePanel;
    private LinearLayout chapterActions, styleBody;
    private ReaderPage reader;
    private Ink ink;
    private JSONObject openBook, body, commentData;
    private JSONArray chapters;
    private Set<String> offlineChapters = Collections.emptySet();
    private int chapterIndex, paragraph, offset, screenVersion;
    private int countsVersion, panelVersion, commentItemPage, commentTotal;
    private Future<?> commentLoad, panelLoad, warmLoad;
    private final ExecutorService prefetch = Executors.newSingleThreadExecutor();
    private final Set<String> commentCursors = new HashSet<>();
    private final ArrayList<CharSequence> commentMessages = new ArrayList<>(), commentPages = new ArrayList<>();
    private final Set<Integer> commentBatchStarts = new HashSet<>();
    private JSONObject panelGroup;
    private TextView panelTitle, panelMessage, panelStatus, panelPrevious, panelNext;
    private String panelHeading, panelCursor, panelError;
    private boolean panelLoading, panelInitial, outsideCommentGesture;
    private boolean panelReplyMode;
    private String panelReplyRoot = "";
    private Runnable pendingAfterLogin;
    private Runnable progressTask;
    private boolean chromeVisible = true;
    private String lastProgressSignature = "";
    private String screen = "";
    private boolean loadingChapter, includeComments = true;
    private boolean preferOfflineReading;
    private String commentError = "";
    private long nextCommentCountsAttempt;
    private volatile boolean cancelDownload;
    private boolean downloading, destroyed;
    private String downloadingBook, downloadStatus = "";
    private boolean sidebarExpanded;
    private String section = "home";
    private ShelfPages shelfPages;
    private SettingsPages settingsPages;
    private int settingsAnchor;
    private boolean syncing;
    private Runnable qrPoll;
    private WebView weReadPage;
    private boolean weReadSyncing;
    private boolean weReadKeySaving;
    private String weReadCaptureRetryUrl = "";
    private ScrollView pageScroll;
    private boolean downloadFromShelf;
    private final Set<String> deletingDownloads = new HashSet<>();

    interface Job<T> { T get() throws Exception; }
    interface Result<T> { void show(T result); }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("reader", MODE_PRIVATE);
        sidebarExpanded = prefs.getBoolean("sidebarExpanded", true);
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
        view.setTextColor(foregroundColor());
        view.setTextSize(size);
        return view;
    }

    private boolean nightMode() {
        return prefs.getBoolean("nightMode", false);
    }

    private int foregroundColor() {
        return nightMode() ? Color.WHITE : Color.BLACK;
    }

    private int paperColor() {
        return nightMode() ? Color.BLACK : Color.WHITE;
    }

    private EditText input() {
        EditText field = new EditText(this);
        field.setTextColor(foregroundColor());
        field.setHintTextColor(nightMode() ? Color.LTGRAY : Color.DKGRAY);
        return field;
    }

    private TextView action(String label, boolean filled, Runnable click) {
        TextView view = text(label, 15);
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(dp(45));
        view.setPadding(dp(9), dp(6), dp(9), dp(6));
        int[] pressed = {android.R.attr.state_pressed};
        int[] focused = {android.R.attr.state_focused};
        android.graphics.drawable.StateListDrawable background = new android.graphics.drawable.StateListDrawable();
        background.addState(pressed, buttonBorder(true, 1));
        background.addState(focused, buttonBorder(filled, 3));
        background.addState(new int[0], buttonBorder(filled, 1));
        view.setBackground(background);
        view.setTextColor(new android.content.res.ColorStateList(new int[][]{pressed, new int[0]},
                new int[]{paperColor(), filled ? paperColor() : foregroundColor()}));
        view.setOnClickListener(v -> click.run());
        view.setFocusable(true);
        return view;
    }

    private GradientDrawable buttonBorder(boolean filled, int stroke) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(filled ? foregroundColor() : paperColor());
        background.setStroke(dp(stroke), filled && stroke > 1 ? Color.GRAY : foregroundColor());
        return background;
    }

    private void rowAction(LinearLayout row, String label, boolean filled, Runnable click) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
        if (row.getChildCount() != 0) params.leftMargin = dp(7);
        row.addView(action(label, filled, click), params);
    }

    private void rule(LinearLayout container) {
        View line = new View(this);
        line.setBackgroundColor(foregroundColor());
        container.addView(line, new LinearLayout.LayoutParams(-1, dp(1)));
    }

    private ScrollView scroller(LinearLayout content) {
        ScrollView scroll = new ScrollView(this) {
            @Override public void fling(int velocityY) { }
        };
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(content, new ScrollView.LayoutParams(-1, -2));
        pageScroll = scroll;
        return scroll;
    }

    private void show(String page, boolean padding) {
        if ("reader".equals(screen) && !"reader".equals(page)) flushProgressNow();
        closeWeReadPage();
        screen = page;
        screenVersion++;
        cancelCommentWork();
        if (qrPoll != null) ui.removeCallbacks(qrPoll);
        qrPoll = null;
        if (ink != null) ink.close();
        ink = null;
        reader = null;
        commentSlot = null;
        stylePanel = null;
        styleBody = null;
        topBar = null;
        bottomBar = null;
        downloadLabel = null;
        progressTask = null;
        chromeVisible = true;
        root = column();
        pageScroll = null;
        shelfPages = null;
        settingsPages = null;
        root.setBackgroundColor(paperColor());
        getWindow().setStatusBarColor(paperColor());
        getWindow().setNavigationBarColor(paperColor());
        getWindow().getDecorView().setSystemUiVisibility(nightMode() ? 0
                : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        if (padding) root.setPadding(dp(19), dp(12), dp(19), dp(12));
        if (!isSection(page)) {
            setContentView(root);
            return;
        }
        section = page;
        LinearLayout shell = column();
        shell.setBackgroundColor(paperColor());
        LinearLayout masthead = row();
        TextView toggle = action("☰", false, () -> { });
        masthead.addView(toggle, new LinearLayout.LayoutParams(dp(48), -2));
        TextView brand = text("纸页", 21);
        brand.setPadding(dp(12), 0, 0, 0);
        masthead.addView(brand);
        shell.addView(masthead);
        rule(shell);

        LinearLayout panes = row();
        panes.setGravity(Gravity.TOP);
        LinearLayout menu = column();
        sidebarAction(menu, "首页", "home", this::home);
        sidebarAction(menu, "番茄小说", "fanqie-shelf", () -> shelf(false));
        sidebarAction(menu, "微信读书 · Beta", "weread-shelf", this::weReadShelf);
        sidebarAction(menu, "本地书籍", "local-shelf", () -> shelf(true));
        sidebarAction(menu, "设置", "settings", this::settings);
        sidebarAction(menu, "开源许可", "open-source-license", this::showOpenSourceLicense);
        ScrollView sidebar = scroller(menu);
        pageScroll = null;
        sidebar.setVisibility(sidebarExpanded ? View.VISIBLE : View.GONE);
        panes.addView(sidebar, new LinearLayout.LayoutParams(dp(104), -1));
        panes.addView(root, new LinearLayout.LayoutParams(0, -1, 1));
        shell.addView(panes, new LinearLayout.LayoutParams(-1, 0, 1));
        toggle.setContentDescription(sidebarExpanded ? "收起侧栏" : "展开侧栏");
        toggle.setOnClickListener(v -> {
            sidebarExpanded = !sidebarExpanded;
            prefs.edit().putBoolean("sidebarExpanded", sidebarExpanded).apply();
            sidebar.setVisibility(sidebarExpanded ? View.VISIBLE : View.GONE);
            toggle.setContentDescription(sidebarExpanded ? "收起侧栏" : "展开侧栏");
        });
        setContentView(shell);
    }

    private boolean isSection(String page) {
        return "home".equals(page) || "fanqie-shelf".equals(page) || "local-shelf".equals(page)
                || "weread-shelf".equals(page) || "settings".equals(page);
    }

    private void returnToSection() {
        switch (section) {
            case "fanqie-shelf": shelf(false); break;
            case "local-shelf": shelf(true); break;
            case "weread-shelf": weReadShelf(); break;
            case "settings": settings(); break;
            default: home();
        }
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
        notice.setVisibility(message.isEmpty() || "reader".equals(screen) && !chromeVisible ? View.GONE : View.VISIBLE);
    }

    private void statusLine() {
        notice = text("", 14);
        notice.setPadding(0, dp(8), 0, dp(8));
        root.addView(notice);
        status("");
    }

    private void home() {
        show("home", true);
        root.addView(text("最近阅读", 23));
        statusLine();
        ShelfPages pages = mountShelf();
        JSONArray recent = recentBooks();
        String weReadAccount = null;
        ArrayList<JSONObject> rows = new ArrayList<>();
        for (int i = 0; i < recent.length(); i++) {
            JSONObject book = recent.optJSONObject(i);
            if (book == null) continue;
            String url = book.optString("url");
            if (!url.isEmpty()) {
                if (weReadAccount == null) weReadAccount = WeRead.accountId();
                if (weReadAccount.isEmpty() || !weReadAccount.equals(book.optString("account"))
                        || !WeRead.isOfficialPage(Uri.parse(url))) continue;
                String id = WeRead.nativeBookId(weReadAccount, url);
                if (id.isEmpty()) continue;
                try { book.put("id", id); }
                catch (org.json.JSONException ignored) { }
            }
            rows.add(book);
        }
        if (rows.isEmpty()) {
            status("打开一本书后，可在这里继续阅读。");
            try { rows.add(Books.sampleBook().put("suggested", true)); }
            catch (Exception error) { status(errorMessage(error)); }
        }
        pages.setBooks(rows);
    }

    private JSONArray recentBooks() {
        try { return new JSONArray(prefs.getString("recentBooks", "[]")); }
        catch (org.json.JSONException malformed) { return new JSONArray(); }
    }

    private void rememberBook() {
        try {
            JSONObject book = Data.object("id", bookId(), "title", openBook.optString("title"),
                    "author", openBook.optString("author"), "offline", preferOfflineReading);
            if (WeRead.isNativeBook(bookId())) {
                String path = Uri.parse(openBook.optString("url")).getPath();
                book.put("url", "https://weread.qq.com" + path.split("k")[0]);
                book.put("account", WeRead.accountId());
            }
            rememberRecent(book);
        } catch (org.json.JSONException ignored) { }
    }

    private void rememberRecent(JSONObject book) {
        JSONArray history = recentBooks();
        JSONArray recent = new JSONArray().put(book);
        for (int i = 0; i < history.length() && recent.length() < 20; i++) {
            JSONObject previous = history.optJSONObject(i);
            if (previous == null) continue;
            if (book.optString("id").equals(previous.optString("id"))
                    && book.optString("account").equals(previous.optString("account"))) continue;
            recent.put(previous);
        }
        prefs.edit().putString("recentBooks", recent.toString()).apply();
    }

    private void openWeReadBook(JSONObject book, String url) {
        String id = WeRead.nativeBookId(WeRead.accountId(), url);
        if (id.isEmpty()) { status("请登录微信读书后重试"); return; }
        try {
            JSONObject nativeBook = Data.object("id", id, "title", book.optString("title"),
                    "author", book.optString("author"), "url", url, "account", WeRead.accountId());
            if (WeRead.isChapterPage(url)) {
                String path = Uri.parse(url).getPath();
                nativeBook.put("cloudChapter", path.substring(path.lastIndexOf('k') + 1));
            }
            open(nativeBook, true);
        } catch (Exception error) { status(errorMessage(error)); }
    }

    private void shelf(boolean serveLocal) {
        show(serveLocal ? "local-shelf" : "fanqie-shelf", true);
        statusLine();
        if (syncing && !serveLocal) status("正在读取番茄书架和进度…");
        root.addView(text(serveLocal ? "本地书籍" : "番茄小说", 23));
        LinearLayout actions = row();
        if (serveLocal) {
            rowAction(actions, "导入 TXT / EPUB", false, this::startLocalImport);
        } else {
            rowAction(actions, account.contains("session") ? "账号" : "扫码登录", false,
                    account.contains("session") ? this::loginManagement : () -> loginFor(null));
            if (account.contains("session")) rowAction(actions, "同步", false, this::sync);
            rowAction(actions, "按书号打开", false, this::openById);
        }
        root.addView(actions);
        ShelfPages pages = mountShelf();
        int generation = screenVersion;
        run(foreground, () -> serveLocal ? library.downloadedBooks() : library.array("shelf", "", ""),
                records -> {
                    if (screenVersion != generation) return;
                    try {
                        ArrayList<JSONObject> ordered = new ArrayList<>();
                        if (!serveLocal) ordered.add(Books.sampleBook());
                        for (int i = 0; i < records.length(); i++) ordered.add(records.getJSONObject(i));
                        pages.setBooks(ordered);
                        if (serveLocal && records.length() == 0) {
                            status("本地书架为空。");
                        }
                    } catch (Exception malformed) {
                        status("本地书架无法读取");
                    }
                }, error -> { if (screenVersion == generation) status(error); });
    }

    private void sidebarAction(LinearLayout menu, String title, String page, Runnable action) {
        menu.addView(action(title, page.equals(screen), action), new LinearLayout.LayoutParams(-1, -2));
    }

    private void showOpenSourceLicense() {
        try (java.io.InputStream input = getAssets().open("GPL-3.0.txt")) {
            String license = Web.read(input);
            String notice = "版权所有 © 2026 jian45154 及贡献者。\n"
                    + "本程序按 GNU GPL 第 3 版授权，不提供任何保证。\n"
                    + "许可证副本见下文；源代码和第三方组件许可证可在项目仓库中查看。\n\n"
                    + license;
            TextView text = text(notice, 13);
            text.setTextIsSelectable(true);
            text.setPadding(dp(14), dp(10), dp(14), dp(10));
            ScrollView content = new ScrollView(this);
            content.addView(text);
            new android.app.AlertDialog.Builder(this)
                    .setTitle("开源许可 · GPL-3.0")
                    .setView(content)
                    .setPositiveButton("关闭", null)
                    .show();
        } catch (IOException error) {
            status("许可证文本无法读取：" + errorMessage(error));
        }
    }

    private void weReadShelf() {
        weReadShelf(false);
    }

    private void weReadShelf(boolean syncAfterLogin) {
        show("weread-shelf", true);
        root.addView(text("微信读书", 23));
        root.addView(text("官方 API 同步书架、目录、进度和笔记；正文获取仍为 Beta。", 13));
        LinearLayout actions = row();
        String apiKey = prefs.getString("wereadApiKey", "");
        rowAction(actions, apiKey.isEmpty() ? "扫码授权并保存 Key" : "重新扫码授权", false,
                () -> weReadBrowser(WeRead.SKILLS, true));
        String vid = WeRead.accountId();
        rowAction(actions, "官方 API 同步", true, () -> syncWeReadShelf(vid, shelfPages));
        root.addView(actions);
        if (!apiKey.isEmpty()) {
            root.addView(action("移除本机 API Key", false, () -> {
                prefs.edit().remove("wereadApiKey").apply();
                weReadShelf();
            }));
        }
        statusLine();
        ShelfPages pages = mountShelf();
        if (vid.isEmpty()) {
            status("第一次使用请扫码登录。");
            return;
        }
        int generation = screenVersion;
        run(foreground, () -> library.array("weread-shelf", vid, ""), books -> {
            if (screenVersion != generation || !vid.equals(WeRead.accountId())) return;
            showWeReadBooks(pages, books, vid);
        }, error -> { if (screenVersion == generation) status(error); });
        if (syncAfterLogin) syncWeReadShelf(vid, pages);
    }

    private void syncWeReadShelf(String vid, ShelfPages pages) {
        if (weReadSyncing) { status("正在同步微信读书书架…"); return; }
        String apiKey = prefs.getString("wereadApiKey", "");
        if (vid.isEmpty() || !vid.equals(WeRead.accountId()) || apiKey.isEmpty()) {
            status("请先扫码授权并保存微信读书 API Key。");
            weReadBrowser(WeRead.SKILLS, true);
            return;
        }
        weReadSyncing = true;
        status("正在通过微信读书官方 API 同步书架…");
        int generation = screenVersion;
        runWithFailure(foreground, () -> {
            JSONArray books = WeRead.officialShelf(vid, apiKey, (completed, total, title) -> ui.post(() -> {
                if (generation == screenVersion && weReadSyncing) {
                    status(completed >= total ? "正在保存同步结果…"
                            : "正在读取阅读进度 " + completed + " / " + total + " · " + title);
                }
            }));
            library.put("weread-shelf", vid, "", books.toString());
            return books;
        }, books -> {
            weReadSyncing = false;
            if (generation != screenVersion || !vid.equals(WeRead.accountId())) return;
            showWeReadBooks(pages, books, vid);
            status("官方 API 已同步 " + books.length() + " 本电子书及阅读进度");
        }, error -> {
            weReadSyncing = false;
            if (generation == screenVersion) status(errorMessage(error));
        });
    }

    private void showWeReadBooks(ShelfPages pages, JSONArray books, String accountId) {
        ArrayList<JSONObject> rows = new ArrayList<>();
        for (int i = 0; i < books.length(); i++) {
            JSONObject book = books.optJSONObject(i);
            if (book == null) continue;
            String url = book.optString("url");
            String id = WeRead.nativeBookId(accountId, url);
            if (id.isEmpty()) continue;
            try { rows.add(new JSONObject(book.toString()).put("id", id)); }
            catch (org.json.JSONException ignored) { }
        }
        pages.setBooks(rows);
        if (rows.isEmpty()) status("暂无已导入的电子书。");
    }

    private void weReadBrowser(String url, boolean login) {
        show("weread-web", false);
        if (login) getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        LinearLayout actions = row();
        rowAction(actions, "返回", false, this::returnToSection);
        if (login) rowAction(actions, "重新打开官方授权页", false, () -> weReadPage.loadUrl(WeRead.SKILLS));
        rowAction(actions, login ? "重试获取并保存 Key" : "刷新", true,
                login ? () -> authorizeWeReadApiKey(weReadPage) : () -> weReadPage.reload());
        if (!login) rowAction(actions, "验证章节缓存", false, this::verifyWeReadChapter);
        if (!login) rowAction(actions, "纸页阅读", false, () -> {
            WebView active = weReadPage;
            if (active == null || active.getUrl() == null) return;
            try {
                openWeReadBook(Data.object("title", active.getTitle()), active.getUrl());
            } catch (Exception error) { status(errorMessage(error)); }
        });
        root.addView(actions);
        statusLine();
        if (login) status("在微信读书官方页面点击登录并扫码；授权成功后纸页会自动获取并保存 API Key。");
        WebView page = new WebView(this);
        weReadPage = page;
        page.getSettings().setUserAgentString(WeRead.browserUserAgent(page.getSettings().getUserAgentString()));
        page.getSettings().setJavaScriptEnabled(true);
        page.getSettings().setDomStorageEnabled(true);
        page.getSettings().setAllowFileAccess(false);
        page.getSettings().setAllowContentAccess(false);
        page.getSettings().setMixedContentMode(android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        page.getSettings().setUseWideViewPort(true);
        page.getSettings().setLoadWithOverviewMode(true);
        String captureScript = login ? "" : weReadCaptureScript();
        page.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return request.isForMainFrame() && !WeRead.isOfficialPage(request.getUrl());
            }

            @Override public void onReceivedError(WebView view, WebResourceRequest request,
                                                 android.webkit.WebResourceError error) {
                if (weReadPage == view && request.isForMainFrame()) status("微信读书网页加载失败，可返回后重试。");
            }

            @Override public void onPageFinished(WebView view, String loadedUrl) {
                installCapture(view, loadedUrl);
                if (!login && weReadPage == view && loadedUrl.equals(weReadCaptureRetryUrl)) {
                    ui.postDelayed(() -> {
                        if (weReadPage == view && loadedUrl.equals(view.getUrl())) verifyWeReadChapter();
                    }, 900);
                }
                if (login && weReadPage == view && WeRead.isOfficialPage(Uri.parse(loadedUrl))
                        && WeRead.hasSession()) authorizeWeReadApiKey(view);
            }

            @Override public void onPageCommitVisible(WebView view, String loadedUrl) {
                installCapture(view, loadedUrl);
            }

            @Override public void onPageStarted(WebView view, String loadedUrl, android.graphics.Bitmap icon) {
                if (!loadedUrl.equals(weReadCaptureRetryUrl)) weReadCaptureRetryUrl = "";
            }

            private void installCapture(WebView view, String loadedUrl) {
                if (weReadPage == view && !captureScript.isEmpty() && loadedUrl.equals(view.getUrl())
                        && WeRead.isOfficialPage(Uri.parse(loadedUrl))) {
                    view.evaluateJavascript(captureScript, null);
                }
            }
        });
        root.addView(page, new LinearLayout.LayoutParams(-1, 0, 1));
        page.loadUrl(url);
        if (login && !WeRead.hasSession()) {
            long deadline = SystemClock.elapsedRealtime() + 300_000;
            qrPoll = new Runnable() {
                @Override public void run() {
                    if (weReadPage != page) return;
                    if (WeRead.hasSession()) authorizeWeReadApiKey(page);
                    else if (SystemClock.elapsedRealtime() < deadline) ui.postDelayed(this, 1500);
                }
            };
            ui.postDelayed(qrPoll, 1500);
        }
    }

    private String weReadCaptureScript() {
        try (java.io.InputStream input = getAssets().open("weread-canvas.js")) {
            return Web.read(input);
        } catch (IOException unavailable) {
            return "";
        }
    }

    private void showWeReadQr() {
        WebView page = weReadPage;
        if (page == null || !WeRead.SHELF.equals(page.getUrl())) return;
        page.evaluateJavascript("(function(){const button=document.querySelector('.navBar_link_Login');"
                + "if(!button)return false;button.click();return true;})()", result -> {
            if (weReadPage == page && !"true".equals(result)) {
                status(WeRead.hasSession() ? "已登录，可以导入书架。" : "二维码尚未就绪，请稍后重试。");
            }
        });
    }

    private void authorizeWeReadApiKey(WebView page) {
        if (page == null || page != weReadPage || !WeRead.hasSession()) return;
        if (weReadKeySaving) return;
        weReadKeySaving = true;
        status("微信读书已授权，正在从官方页面获取 API Key…");
        page.evaluateJavascript("(function(){window.__paperWereadKeyResult='';"
                + "fetch('/api/skills/apikeyGet',{credentials:'include',"
                + "headers:{'Accept':'application/json,text/plain'}})"
                + ".then(async r=>window.__paperWereadKeyResult=JSON.stringify("
                + "{status:r.status,text:await r.text()}))"
                + ".catch(e=>window.__paperWereadKeyResult=JSON.stringify({status:0,text:String(e)}));"
                + "return true;})()", ignored -> pollWeReadApiKeyResult(page, 0));
    }

    private void pollWeReadApiKeyResult(WebView page, int attempt) {
        if (page != weReadPage || !weReadKeySaving) return;
        page.evaluateJavascript("window.__paperWereadKeyResult||''", value -> {
            String responseText = "";
            try {
                Object decoded = new JSONTokener(value).nextValue();
                if (decoded instanceof String) responseText = (String) decoded;
            } catch (Exception ignored) { }
            if (!responseText.isEmpty()) {
                weReadKeySaving = false;
                try {
                    JSONObject response = new JSONObject(responseText);
                    int http = response.optInt("status");
                    if (http < 200 || http >= 300) throw new IOException("官方 API Key 页面返回 HTTP " + http);
                    String key = WeRead.extractApiKey(response.optString("text"));
                    prefs.edit().putString("wereadApiKey", key).apply();
                    status("官方 API Key 已验证并保存在本机，正在同步书架…");
                    weReadShelf(true);
                } catch (Exception failure) {
                    status("暂未自动取得 API Key：" + errorMessage(failure)
                            + "。请在微信读书官方页面完成登录并点「重试获取并保存 Key」。");
                }
            } else if (attempt < 40) {
                ui.postDelayed(() -> pollWeReadApiKeyResult(page, attempt + 1), 250);
            } else {
                weReadKeySaving = false;
                status("官方页面未返回 API Key。请确认已完成扫码授权，再点「重试获取并保存 Key」。");
            }
        });
    }

    private void verifyWeReadChapter() {
        WebView page = weReadPage;
        String url = page == null ? null : page.getUrl();
        if (!WeRead.isChapterPage(url)) {
            status("请先从微信读书网页目录打开一个具体章节。");
            return;
        }
        String accountId = WeRead.accountId();
        if (accountId.isEmpty()) {
            status("请先登录微信读书，章节缓存按账号保存。");
            return;
        }
        String userAgent = page.getSettings().getUserAgentString();
        status("正在验证正文与章评缓存…");
        // Collect live text from the current chapter only, never from a preview or error screen.
        page.evaluateJavascript("(function(){"
                + "const reader=document.querySelector('.readerChapterContent');"
                + "const visible=e=>e.getClientRects().length>0&&getComputedStyle(e).visibility==='visible';"
                + "const target=reader?.querySelector('.renderTargetContainer');"
                + "const canvases=Array.from(document.querySelectorAll('canvas')).filter(visible);"
                + "const limited=/登录后阅读|购买后阅读|试读结束|仅供试读|本书已下架|内容不再支持阅读/.test(document.body.innerText);"
                + "const selected=document.querySelector('.readerCatalog_list_item_selected');"
                + "const chapters=Array.from(document.querySelectorAll('.readerCatalog_list_item'));"
                + "const title=selected?.innerText?.trim()||'';"
                + "const order=selected&&chapters.includes(selected)?chapters.indexOf(selected):2147483647;"
                + "const drawn=window.paperReadDrawnChapter?.()||[];"
                + "const plain=target&&!limited?Array.from(target.querySelectorAll('p')).filter(visible)"
                + ".map(e=>e.innerText.trim()).filter(Boolean):[];"
                + "const fallback=target&&!limited&&!plain.length?target.innerText.split(/\\n+/)"
                + ".map(s=>s.trim()).filter(s=>s.length>20):[];"
                + "const paragraphs=plain.length?plain:fallback.length?fallback:limited?[]:drawn;"
                + "if(paragraphs.join('').length>250000)return {canvasCount:canvases.length,"
                + "capturedTextCalls:drawn.captureStats?.capturedTextCalls||0,readerFound:!!reader,"
                + "targetFound:!!target,limited:false,paragraphs:[],title,order};"
                + "return {canvasCount:canvases.length,capturedTextCalls:drawn.captureStats?.capturedTextCalls||0,"
                + "readerFound:!!reader,targetFound:!!target,limited,paragraphs,title,order};})()", value -> {
            if (weReadPage != page || !url.equals(page.getUrl())) return;
            run(foreground, () -> {
                String bodyStatus;
                boolean retryCapture = false;
                int canvasCount = 0, capturedTextCalls = 0;
                try {
                    JSONObject probe = new JSONObject(value);
                    JSONArray paragraphs = probe.getJSONArray("paragraphs");
                    canvasCount = probe.optInt("canvasCount");
                    capturedTextCalls = probe.optInt("capturedTextCalls");
                    String title = probe.optString("title");
                    int count = WeRead.cacheChapterText(library, accountId, url, paragraphs,
                            title.isEmpty() ? "微信读书章节" : title, probe.optInt("order", Integer.MAX_VALUE));
                    bodyStatus = count > 0 ? (paragraphs.length() == 0 ? "正文：已有缓存 " : "正文：写入并读回 ")
                            + count + " 段" : probe.optBoolean("limited")
                            ? "正文：本章需要登录、购买或超出试读范围"
                            : paragraphs.length() > 0 ? "正文：没有捕获到有效段落"
                            : "正文：画布 " + canvasCount + " 个，捕获文字调用 " + capturedTextCalls
                            + " 次；阅读容器" + (probe.optBoolean("readerFound") ? "已找到" : "未找到");
                    retryCapture = paragraphs.length() == 0 && !probe.optBoolean("limited")
                            && canvasCount > 0 && capturedTextCalls == 0
                            && !url.equals(weReadCaptureRetryUrl);
                } catch (Exception error) {
                    bodyStatus = "正文：" + errorMessage(error);
                }
                try {
                    JSONObject reviews = WeRead.cacheChapterReviews(library, accountId, url, userAgent);
                    int count = reviews.getJSONArray("reviews").length();
                    return Data.object("report", bodyStatus + "\n章评："
                            + (reviews.optBoolean("cached") ? "读回已有缓存" : "写入并读回")
                            + "首批 " + count + " 条", "retryCapture", retryCapture);
                } catch (Exception error) {
                    return Data.object("report", bodyStatus + "\n章评：" + errorMessage(error),
                            "retryCapture", retryCapture);
                }
            }, result -> {
                if (weReadPage == page && url.equals(page.getUrl()) && accountId.equals(WeRead.accountId())) {
                    if (result.optBoolean("retryCapture")) {
                        weReadCaptureRetryUrl = url;
                        status("没有捕获到 Canvas 正文，正在重载本章并重新监听绘制…");
                        page.reload();
                    } else {
                        status(result.optString("report"));
                    }
                }
            }, error -> {
                if (weReadPage == page && url.equals(page.getUrl())) status(error);
            });
        });
    }

    private void importWeReadAfterLogin() {
        if (!WeRead.hasSession()) {
            status("等待微信扫码确认，登录成功后再导入。");
            return;
        }
        weReadShelf(true);
    }

    private void closeWeReadPage() {
        if (weReadPage == null) return;
        ((android.view.ViewGroup) weReadPage.getParent()).removeView(weReadPage);
        weReadPage.destroy();
        weReadPage = null;
        weReadKeySaving = false;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
    }

    private void startLocalImport() {
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        picker.addCategory(Intent.CATEGORY_OPENABLE);
        picker.setType("*/*");
        picker.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"text/plain", "application/epub+zip",
                "application/octet-stream"});
        startActivityForResult(picker, 4701);
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != 4701 || resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        status("正在导入本地书籍…");
        run(foreground, () -> LocalImporter.importDocument(this, uri, library), book -> {
            shelf(true);
            status("已导入《" + book.optString("title") + "》");
        }, error -> status(error));
    }

    private void pinBook(JSONObject book) {
        String id = book.optString("id"), key = "pin-order/" + id;
        boolean pinned = shelfPages.rank(book) == 0;
        SharedPreferences.Editor editor = prefs.edit().remove(shelfPages.bottomKey(id));
        if (pinned) editor.remove("pinned/" + id).remove(key).apply();
        else {
            int max = 0;
            for (String name : prefs.getAll().keySet()) if (name.startsWith("pin-order/")) {
                max = Math.max(max, prefs.getInt(name, 0));
            }
            editor.putBoolean("pinned/" + id, true).putInt(key, max + 1).apply();
        }
        shelfPages.render();
    }

    private void moveToShelfEnd(JSONObject book) {
        String id = book.optString("id");
        String key = shelfPages.bottomKey(id);
        if (prefs.contains(key)) prefs.edit().remove(key).apply();
        else {
            long last = System.currentTimeMillis();
            for (JSONObject record : shelfPages.books) {
                last = Math.max(last, prefs.getLong(shelfPages.bottomKey(record.optString("id")), 0));
            }
            prefs.edit().remove("pinned/" + id).remove("pin-order/" + id).putLong(key, last + 1).apply();
        }
        shelfPages.render();
    }

    private void movePinned(JSONObject book, int step) {
        String id = book.optString("id");
        ArrayList<String> pinned = new ArrayList<>();
        for (JSONObject item : shelfPages.books) {
            if (!shelfPages.hidden(item) && shelfPages.rank(item) == 0) pinned.add(item.optString("id"));
        }
        pinned.sort(Comparator.comparingInt(item -> prefs.getInt("pin-order/" + item, Integer.MAX_VALUE)));
        int index = pinned.indexOf(id);
        if (index < 0) return;
        int target = Math.max(0, Math.min(pinned.size() - 1, index + step));
        if (index != target) Collections.swap(pinned, index, target);
        SharedPreferences.Editor editor = prefs.edit();
        for (int i = 0; i < pinned.size(); i++) editor.putInt("pin-order/" + pinned.get(i), i + 1);
        editor.apply();
        shelfPages.render();
    }

    private boolean isFavoriteShelf(String name) {
        return "fanqie-shelf".equals(name) || "weread-shelf".equals(name);
    }

    private void removeFromRecent(String id, String url) {
        JSONArray history = recentBooks();
        JSONArray remaining = new JSONArray();
        for (int i = 0; i < history.length(); i++) {
            JSONObject entry = history.optJSONObject(i);
            if (entry == null || id.equals(entry.optString("id"))) continue;
            if (!url.isEmpty() && url.equals(entry.optString("url"))
                    && WeRead.accountId().equals(entry.optString("account"))) continue;
            remaining.put(entry);
        }
        prefs.edit().putString("recentBooks", remaining.toString()).apply();
    }

    private void confirmBookDeletion(JSONObject book, ShelfPages pages) {
        String id = book.optString("id");
        boolean localShelf = "local-shelf".equals(pages.sectionName);
        if (localShelf && (deletingDownloads.contains(id) || downloading && id.equals(downloadingBook))) {
            status("请等待此书的下载或删除操作完成。");
            return;
        }
        Runnable delete = () -> deleteShelfBook(book, pages);
        if (!prefs.getBoolean("confirmBookDeletion", true)) {
            delete.run();
            return;
        }
        String detail = localShelf ? id.startsWith("local:")
                ? "从纸页删除已导入的书籍，设备上的原文件不会删除。"
                : "删除这本书的离线正文和评论，保留书架与阅读进度。"
                : pages.editable ? "从纸页的此书架隐藏，第三方书架和下载不变。"
                : "只移除这条最近阅读记录。";
        new android.app.AlertDialog.Builder(this).setTitle("删除《" + book.optString("title") + "》？")
                .setMessage(detail).setNegativeButton("取消", null)
                .setPositiveButton("删除", (dialog, which) -> delete.run()).show();
    }

    private void deleteShelfBook(JSONObject book, ShelfPages pages) {
        String id = book.optString("id");
        if ("local-shelf".equals(pages.sectionName)) {
            if (downloading && id.equals(downloadingBook) || !deletingDownloads.add(id)) return;
            run(foreground, () -> { library.deleteLocalBook(id); return true; }, ignored -> {
                deletingDownloads.remove(id);
                if (id.startsWith("local:")) removeFromRecent(id, "");
                pages.remove(book, "本地内容已删除");
                if (shelfPages != null && shelfPages != pages) {
                    if ("local-shelf".equals(shelfPages.sectionName)) shelfPages.remove(book, "本地内容已删除");
                    else shelfPages.render();
                }
            }, error -> {
                deletingDownloads.remove(id);
                if (shelfPages == pages) status(error);
            });
        } else if (isFavoriteShelf(pages.sectionName)) {
            prefs.edit().putBoolean(pages.hiddenKey(book), true).apply();
            pages.remove(book, "已从纸页书架移除");
        } else {
            removeFromRecent(id, book.optString("url"));
            pages.remove(book, "已移除最近阅读记录");
        }
    }

    private void clearCloudOverrides() {
        SharedPreferences.Editor editor = prefs.edit();
        for (String key : prefs.getAll().keySet()) {
            if (key.startsWith("cloud/")) editor.remove(key);
        }
        editor.apply();
    }

    private void loginFor(Runnable after) {
        pendingAfterLogin = after;
        login();
    }

    private void expireAndLogin(Runnable after) {
        boolean returnToReader = "reader".equals(screen);
        account.edit().remove("session").apply();
        pendingAfterLogin = () -> {
            if (returnToReader) reading();
            if (after != null) after.run();
        };
        run(foreground, () -> {
            library.clearShelf();
            return true;
        }, ignored -> login(), error -> login());
    }

    private ShelfPages mountShelf() {
        shelfPages = new ShelfPages();
        return shelfPages;
    }

    private final class ShelfPages {
        final LinearLayout contents = column();
        final LinearLayout footer = row();
        final TextView pageLabel = text("", 13);
        final ArrayList<JSONObject> books = new ArrayList<>();
        final String sectionName = screen;
        final boolean editable = !"home".equals(screen);
        final String collapseKey = "pinsCollapsed/" + screen;
        final TextView togglePins = action("折叠置顶", false, this::togglePins);
        int page;

        ShelfPages() {
            root.addView(contents, new LinearLayout.LayoutParams(-1, 0, 1));
            root.addView(togglePins, new LinearLayout.LayoutParams(-1, dp(25)));
            togglePins.setMinHeight(0);
            togglePins.setPadding(0, 0, 0, 0);
            togglePins.setTextSize(12);
            togglePins.setVisibility(View.GONE);
            rowAction(footer, "上一页", false, () -> turn(-1));
            pageLabel.setGravity(Gravity.CENTER);
            footer.addView(pageLabel, new LinearLayout.LayoutParams(dp(42), -2));
            rowAction(footer, "下一页", false, () -> turn(1));
            root.addView(footer);
            contents.addOnLayoutChangeListener((view, l, t, r, b, ol, ot, or, ob) -> {
                if (b - t != ob - ot || r - l != or - ol) contents.post(this::render);
            });
        }

        String bottomKey(String id) {
            return "shelf-end/" + sectionName + "/" + id;
        }

        String hiddenKey(JSONObject book) {
            return "hidden-book/" + sectionName + "/" + book.optString("id");
        }

        boolean hidden(JSONObject book) {
            return isFavoriteShelf(sectionName) && prefs.getBoolean(hiddenKey(book), false);
        }

        void remove(JSONObject book, String message) {
            books.removeIf(entry -> entry.optString("id").equals(book.optString("id")));
            if (shelfPages != this) return;
            render();
            status(message);
        }

        int rank(JSONObject book) {
            if (!editable) return 1;
            String id = book.optString("id");
            if (prefs.contains(bottomKey(id))) return 2;
            return prefs.getBoolean("pinned/" + id, false) ? 0 : 1;
        }

        long order(JSONObject book) {
            String id = book.optString("id");
            if (rank(book) == 0) return prefs.getInt("pin-order/" + id, Integer.MAX_VALUE);
            return editable ? prefs.getLong(bottomKey(id), 0) : 0;
        }

        void setBooks(ArrayList<JSONObject> value) {
            books.clear();
            books.addAll(value);
            render();
        }

        void turn(int delta) {
            int old = page;
            page = Math.max(0, page + delta);
            if (old != page) render();
        }

        void togglePins() {
            prefs.edit().putBoolean(collapseKey, !prefs.getBoolean(collapseKey, false)).apply();
            page = 0;
            render();
        }

        void render() {
            if (shelfPages != this || contents.getHeight() <= 0) return;
            int width = contents.getWidth();
            boolean horizontal = width >= dp(460);
            int columns = width < dp(144) ? 2 : 3;
            int rowHeight = dp((int) Math.ceil((horizontal ? 108 : columns == 2 ? 280 : 232)
                    * Math.max(1, getResources().getConfiguration().fontScale)));
            int pageSize = Math.max(1, contents.getHeight() / rowHeight);
            boolean collapsed = prefs.getBoolean(collapseKey, false);
            ArrayList<JSONObject> ordered = new ArrayList<>();
            int pinned = 0;
            for (JSONObject book : books) {
                if (hidden(book)) continue;
                if (rank(book) == 0) {
                    pinned++;
                    if (collapsed) continue;
                }
                ordered.add(book);
            }
            ordered.sort(Comparator.comparingInt(this::rank).thenComparingLong(this::order));
            togglePins.setText(collapsed ? "展开置顶（" + pinned + "）" : "折叠置顶（" + pinned + "）");
            togglePins.setVisibility(pinned > 0 ? View.VISIBLE : View.GONE);
            int total = Math.max(1, (ordered.size() + pageSize - 1) / pageSize);
            page = Math.min(page, total - 1);
            pageLabel.setText((page + 1) + "/" + total);
            footer.getChildAt(0).setEnabled(page > 0);
            footer.getChildAt(2).setEnabled(page + 1 < total);
            contents.removeAllViews();
            for (int i = page * pageSize; i < Math.min(ordered.size(), (page + 1) * pageSize); i++) {
                contents.addView(bookRow(ordered.get(i), this, horizontal, columns),
                        new LinearLayout.LayoutParams(-1, rowHeight));
            }
        }
    }

    private TextView bookAction(String symbol, String label, Runnable click) {
        TextView button = action(symbol, false, click);
        button.setContentDescription(label);
        button.setTooltipText(label);
        button.setTextSize(19);
        button.setPadding(0, 0, 0, 0);
        return button;
    }

    private TextView bookLine(String content, int size) {
        TextView view = text(content, size);
        view.setSingleLine(true);
        view.setEllipsize(android.text.TextUtils.TruncateAt.END);
        return view;
    }

    private View bookRow(JSONObject book, ShelfPages pages, boolean horizontal, int columns) {
        LinearLayout item = column();
        item.setPadding(0, dp(3), 0, 0);
        LinearLayout details = horizontal ? row() : column();
        details.setGravity(horizontal ? Gravity.CENTER_VERTICAL : Gravity.START);
        LinearLayout left = column();
        if (horizontal) left.setPadding(0, 0, dp(8), 0);
        TextView title = text(book.optString("title"), 17);
        title.setMaxLines(2);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        left.addView(title);
        String author = Data.value(book, "author");
        if (!author.isEmpty()) left.addView(bookLine(author, 12));
        String updateStatus = book.optString("updateStatus");
        if (!updateStatus.isEmpty()) left.addView(bookLine(updateStatus, 12));
        details.addView(left, horizontal ? new LinearLayout.LayoutParams(0, -2, 1)
                : new LinearLayout.LayoutParams(-1, -2));
        LinearLayout right = column();
        right.setGravity(horizontal ? Gravity.END : Gravity.START);
        right.setPadding(horizontal ? dp(8) : 0, horizontal ? 0 : dp(3), 0, 0);
        TextView download = bookLine("下载状态 …", 13);
        TextView cloud = bookLine("云端进度 …", 13);
        TextView local = bookLine("本地进度 …", 13);
        right.addView(download);
        right.addView(cloud);
        right.addView(local);
        String url = book.optString("url");
        String id = book.optString("id");
        ArrayList<TextView> controls = new ArrayList<>();
        boolean pinned = pages.rank(book) == 0;
        if (pages.editable) {
            controls.add(bookAction(pinned ? "↶" : "⇈", pinned ? "取消置顶" : "固定顶部", () -> pinBook(book)));
            boolean atEnd = pages.rank(book) == 2;
            controls.add(bookAction(atEnd ? "↶" : "⇊", atEnd ? "恢复排序" : "移到末尾", () -> moveToShelfEnd(book)));
            if (pinned) {
                controls.add(bookAction("↑", "上移置顶书籍", () -> movePinned(book, -1)));
                controls.add(bookAction("↓", "下移置顶书籍", () -> movePinned(book, 1)));
            }
        }
        if (!url.isEmpty()) controls.add(bookAction("⇩", "获取章节（Beta）", () -> weReadBrowser(url, false)));
        else if (!id.startsWith("local:") && !book.optBoolean("local")) {
            controls.add(bookAction("⇩", "下载", () -> open(book, true, true)));
        }
        if (!book.optBoolean("suggested")) controls.add(bookAction("×", "删除", () -> confirmBookDeletion(book, pages)));
        LinearLayout operations = column();
        for (int index = 0; index < controls.size(); index += columns) {
            LinearLayout line = row();
            for (int col = 0; col < columns; col++) {
                LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, dp(44), 1);
                size.setMargins(0, dp(2), col + 1 < columns ? dp(4) : 0, dp(2));
                int next = index + col;
                line.addView(next < controls.size() ? controls.get(next) : new View(this), size);
            }
            operations.addView(line);
        }
        details.addView(operations, new LinearLayout.LayoutParams(horizontal ? dp(152) : -1, -2));
        details.addView(right, new LinearLayout.LayoutParams(horizontal ? dp(142) : -1, -2));
        item.addView(details, new LinearLayout.LayoutParams(-1, 0, 1));
        rule(item);
        run(foreground, () -> bookStatus(book), status -> {
            if (shelfPages != pages || item.getParent() == null) return;
            download.setText(status.optString("download"));
            cloud.setText(status.optString("cloud"));
            local.setText(status.optString("local"));
        }, error -> { if (shelfPages == pages && item.getParent() != null) download.setText("状态读取失败"); });
        item.setFocusable(true);
        item.setOnClickListener(v -> {
            if (url.isEmpty()) open(book, "local-shelf".equals(screen) || book.optBoolean("offline"));
            else openWeReadBook(book, url);
        });
        return item;
    }

    private JSONObject bookStatus(JSONObject book) throws Exception {
        String id = book.optString("id");
        boolean weRead = WeRead.isNativeBook(id);
        JSONArray directory = weRead ? WeRead.cachedDirectory(library, id) : library.array("directory", id, "");
        int saved = weRead ? directory.length() : library.savedChapters(id).size();
        String download = saved == 0 ? "未下载"
                : !weRead && directory.length() != 0 && saved >= directory.length() ? "已下载全书"
                : "已下载 " + saved + " 章";
        boolean localBook = book.optBoolean("local") || id.startsWith("local:");
        String cloud = localBook ? "本地书籍" : "番茄 · 未记录";
        String chapter = Data.value(book, "cloudChapter");
        String title = Data.value(book, "cloudTitle");
        String override = prefs.getString("cloud/" + id, "");
        if (!override.isEmpty()) {
            try {
                JSONObject latest = new JSONObject(override);
                if (!latest.optString("chapter").isEmpty()) {
                    chapter = latest.optString("chapter");
                    title = latest.optString("title");
                }
            } catch (org.json.JSONException malformed) {
                // Fall back to the last shelf sync.
            }
        }
        if (!chapter.isEmpty()) {
            cloud = "番茄 · " + (title.isEmpty() ? chapterLabel(directory, chapter) : title);
        }
        if (localBook) cloud = "本地书籍";
        if (weRead) cloud = "微信读书 Beta · " + (book.optBoolean("finished") ? "已读完"
                : book.has("progress") ? book.optInt("progress") + "%" : "未记录");
        String position = prefs.getString("position/" + id, "");
        String[] parts = position.split(":", -1);
        String local = "本地 · 未读";
        if (parts.length == 3 && !parts[0].isEmpty()) {
            String localTitle = chapterLabel(directory, parts[0]);
            local = "本地 · " + (localTitle.isEmpty() ? parts[0] : localTitle);
        }
        return Data.object("download", download, "cloud", cloud, "local", local);
    }

    private String chapterLabel(JSONArray directory, String itemId) {
        for (int i = 0; i < directory.length(); i++) {
            JSONObject chapter = directory.optJSONObject(i);
            if (chapter != null && itemId.equals(chapter.optString("id"))) return chapter.optString("title");
        }
        return "";
    }

    private void sync() {
        if (syncing) return;
        String session = account.getString("session", "");
        if (session.isEmpty()) { login(); return; }
        syncing = true;
        status("正在读取番茄书架和进度…");
        runWithFailure(foreground, () -> {
            JSONArray result = fanqie.shelf(session);
            library.put("shelf", "", "", result.toString());
            return result.length();
        }, count -> {
            syncing = false;
            clearCloudOverrides();
            if ("fanqie-shelf".equals(screen)) {
                shelf(false);
                status("已同步 " + count + " 本书及可用章节进度");
            }
        }, error -> {
            syncing = false;
            if (error instanceof Fanqie.LoginRequired) {
                expireAndLogin(this::sync);
            } else if ("fanqie-shelf".equals(screen)) {
                status(errorMessage(error));
            }
        });
    }

    private void login() {
        show("login", true);
        heading("番茄小说 / 账号", account.contains("session") ? "刷新登录" : "扫码连接",
                "打开手机番茄小说，扫描二维码并确认登录。");
        statusLine();
        status("正在申请二维码…");
        ImageView image = new ImageView(this);
        image.setContentDescription("番茄登录二维码");
        LinearLayout.LayoutParams qrSize = new LinearLayout.LayoutParams(dp(210), dp(210));
        qrSize.gravity = Gravity.CENTER_HORIZONTAL;
        root.addView(image, qrSize);
        LinearLayout actions = row();
        rowAction(actions, "返回", false, this::returnToSection);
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
                    Runnable resume = pendingAfterLogin;
                    pendingAfterLogin = null;
                    run(foreground, () -> {
                        library.clearShelf();
                        account.edit().putString("session", result[1]).apply();
                        return true;
                    }, ignored -> {
                        if (generation != screenVersion) return;
                        shelf(false);
                        sync();
                        flushPendingProgress();
                        if (resume != null) ui.post(resume);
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
        EditText field = input();
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_NUMBER);
        field.setHint("作品书号");
        root.addView(field);
        statusLine();
        LinearLayout actions = row();
        rowAction(actions, "返回", false, this::returnToSection);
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
        final JSONObject cloud;
        final String title;

        OpenedBook(JSONArray directory, Set<String> saved, JSONObject cloud, String title) {
            this.directory = directory;
            this.saved = saved;
            this.cloud = cloud;
            this.title = title;
        }
    }

    private void open(JSONObject book, boolean preferOffline) {
        open(book, preferOffline, false);
    }

    private void open(JSONObject book, boolean preferOffline, boolean forDownload) {
        status("正在打开目录…");
        int generation = ++screenVersion;
        String id = book.optString("id");
        String session = account.getString("session", "");
        run(foreground, () -> {
            JSONArray directory = books.directory(id, false);
            if (WeRead.isNativeBook(id) && directory.length() == 0) {
                throw new IOException("还没有可阅读的章节缓存。请使用书目下方的「取章节」。");
            }
            Set<String> saved = library.savedChapters(id);
            JSONObject cloud = Data.object("chapter", Data.value(book, "cloudChapter"),
                    "offset", book.optInt("cloudOffset"));
            String title = book.optString("title");
            if (Books.SAMPLE.equals(id)) return new OpenedBook(directory, saved, cloud, title);
            String placeholder = "番茄作品 " + id;
            if (title.equals(placeholder)) title = prefs.getString("bookTitle/" + id, title);
            try {
                JSONArray shelf = library.array("shelf", "", "");
                for (int i = 0; i < shelf.length(); i++) {
                    JSONObject entry = shelf.getJSONObject(i);
                    if (id.equals(entry.optString("id"))) {
                        cloud = Data.object("chapter", Data.value(entry, "cloudChapter"),
                                "offset", entry.optInt("cloudOffset"));
                        if (title.equals(placeholder)) title = entry.optString("title", title);
                        break;
                    }
                }
                String override = prefs.getString("cloud/" + id, "");
                if (!override.isEmpty()) cloud = new JSONObject(override);
            } catch (org.json.JSONException invalid) {
                // Keep the last readable position.
            }
            if (!session.isEmpty() && !preferOffline && !forDownload) {
                try { cloud = fanqie.readingProgress(session, id); }
                catch (Exception unavailable) { /* A saved position is usable offline. */ }
            }
            return new OpenedBook(directory, saved, cloud, title);
        }, result -> {
            if (screenVersion != generation) return;
            openBook = book;
            preferOfflineReading = preferOffline;
            chapters = result.directory;
            offlineChapters = result.saved;
            chapterIndex = 0;
            paragraph = offset = 0;
            String local = prefs.getString("position/" + id, "");
            String[] saved = local.split(":", -1);
            int localIndex = saved.length == 3 ? locate(saved[0]) : -1;
            String cloudChapter = result.cloud.optString("chapter");
            int cloudIndex = locate(cloudChapter);
            int cloudOffset = Math.max(0, result.cloud.optInt("offset"));
            try {
                openBook.put("cloudChapter", cloudChapter);
                openBook.put("title", result.title);
            }
            catch (org.json.JSONException invalid) { /* Optional shelf metadata. */ }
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
            lastProgressSignature = "";
            chapterIndex = Math.max(Math.max(localIndex, cloudIndex), 0);
            if (localIndex < 0 && cloudIndex < 0) chapterIndex = Math.max(available, 0);
            if (WeRead.isNativeBook(id) && cloudIndex >= 0) chapterIndex = cloudIndex;
            downloadFromShelf = forDownload;
            if (forDownload) {
                downloadScreen();
                return;
            }
            reading();
            load(chapterIndex, localIndex == chapterIndex ? nonnegative(saved[1]) : 0,
                    localIndex == chapterIndex ? nonnegative(saved[2]) : 0, false, false,
                    cloudIndex == chapterIndex ? cloudOffset : 0);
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
        LinearLayout labels = column();
        labels.setPadding(dp(5), 0, dp(5), 0);
        bookLabel = text("", 14);
        bookLabel.setSingleLine(true);
        bookLabel.setEllipsize(android.text.TextUtils.TruncateAt.END);
        labels.addView(bookLabel);
        readingLabel = text("", 15);
        readingLabel.setSingleLine(true);
        readingLabel.setEllipsize(android.text.TextUtils.TruncateAt.END);
        labels.addView(readingLabel);
        pageLabel = text("", 12);
        labels.addView(pageLabel);
        bar.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        bar.addView(action("书架", false, this::returnToSection));
        bar.addView(action("更多", false, this::readerMenu));
        topBar = bar;
        root.addView(bar);
        rule(root);

        readerFrame = new FrameLayout(this);
        readerFrame.addOnLayoutChangeListener((view, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            if (view == readerFrame && commentSlot != null && b - t != oldB - oldT) {
                FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) commentSlot.getLayoutParams();
                params.height = commentHeight();
                commentSlot.setLayoutParams(params);
            }
        });
        root.addView(readerFrame, new LinearLayout.LayoutParams(-1, 0, 1));
        ink = new Ink(ui, readerFrame, prefs.getInt("merge", 45), prefs.getInt("full", 6), inkCounts);
        reader = new ReaderPage(this, prefs.getInt("font", 21), prefs.getBoolean("bold", false),
                prefs.getInt("contrast", 0), nightMode(), readerActions());
        readerFrame.addView(reader, new FrameLayout.LayoutParams(-1, -1));
        rule(root);
        LinearLayout footer = row();
        footer.setPadding(dp(10), dp(7), dp(10), dp(7));
        rowAction(footer, "上一页", false, () -> turn(-1));
        rowAction(footer, "排版", false, this::toggleStylePanel);
        rowAction(footer, "目录", false, () -> {
            if (!loadingChapter) catalog(chapterIndex / 40);
        });
        rowAction(footer, "下一页", true, () -> turn(1));
        bottomBar = footer;
        statusLine();
        notice.setPadding(dp(14), dp(4), dp(14), dp(4));
        chapterActions = row();
        chapterActions.setPadding(dp(10), 0, dp(10), dp(7));
        chapterActions.setVisibility(View.GONE);
        root.addView(chapterActions);
        root.addView(footer);
        if (body != null) renderChapter(paragraph, offset, false, false);
        else updateReadingLabel();
        applyChromeVisibility();
    }

    private void toggleChrome() {
        if (commentSlot != null) {
            closeComments();
            return;
        }
        if (stylePanel != null) {
            closeStylePanel();
            return;
        }
        chromeVisible = !chromeVisible;
        applyChromeVisibility();
    }

    private void applyChromeVisibility() {
        int visibility = chromeVisible ? View.VISIBLE : View.GONE;
        if (topBar != null) topBar.setVisibility(visibility);
        if (bottomBar != null) bottomBar.setVisibility(visibility);
        if (notice != null) notice.setVisibility(chromeVisible && !notice.getText().toString().isEmpty()
                ? View.VISIBLE : View.GONE);
    }

    private void toggleStylePanel() {
        if (stylePanel != null) {
            closeStylePanel();
            return;
        }
        stylePanel = new FrameLayout(this);
        stylePanel.setBackgroundColor(paperColor());
        stylePanel.setClickable(true);
        styleBody = column();
        styleBody.setPadding(dp(13), dp(8), dp(13), dp(8));
        stylePanel.addView(styleBody, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        fillStyleBody();
        readerFrame.addView(stylePanel, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        ink.change(new Rect(0, readerFrame.getHeight() - dp(220), readerFrame.getWidth(), readerFrame.getHeight()), false);
    }

    private void fillStyleBody() {
        styleBody.removeAllViews();
        styleBody.addView(text("排版 / 即时生效", 16));
        LinearLayout size = row();
        rowAction(size, "字号 −", false, () -> changeStyle("font", -1));
        rowAction(size, "字号 +", false, () -> changeStyle("font", 1));
        styleBody.addView(size);
        LinearLayout style = row();
        rowAction(style, prefs.getBoolean("bold", false) ? "字形：加粗" : "字形：常规", false,
                () -> { prefs.edit().putBoolean("bold", !prefs.getBoolean("bold", false)).apply(); restyle(); });
        rowAction(style, prefs.getInt("contrast", 0) == 1 ? "对比度：高" : "对比度：标准", false,
                () -> { prefs.edit().putInt("contrast", prefs.getInt("contrast", 0) == 1 ? 0 : 1).apply(); restyle(); });
        styleBody.addView(style);
        styleBody.addView(action("关闭排版面板", true, this::closeStylePanel));
    }

    private void changeStyle(String key, int step) {
        int[] sizes = {16, 18, 21, 24, 28, 32};
        int current = prefs.getInt("font", 21), next = current;
        for (int i = 0; i < sizes.length; i++) {
            if (sizes[i] == current) next = sizes[Math.max(0, Math.min(sizes.length - 1, i + step))];
        }
        prefs.edit().putInt("font", next).apply();
        restyle();
    }

    private void closeStylePanel() {
        if (stylePanel == null) return;
        readerFrame.removeView(stylePanel);
        stylePanel = null;
        styleBody = null;
        ink.change(new Rect(0, readerFrame.getHeight() - dp(220), readerFrame.getWidth(), readerFrame.getHeight()), false);
    }

    private void restyle() {
        if (reader == null) return;
        paragraph = Math.max(0, paragraph);
        readerFrame.removeView(reader);
        reader = new ReaderPage(this, prefs.getInt("font", 21), prefs.getBoolean("bold", false),
                prefs.getInt("contrast", 0), nightMode(), readerActions());
        readerFrame.addView(reader, new FrameLayout.LayoutParams(-1, -1));
        if (stylePanel != null) {
            readerFrame.bringChildToFront(stylePanel);
            fillStyleBody();
        }
        renderChapter(paragraph, offset, false, false);
        if (commentData != null) reader.comments(commentData.optJSONArray("groups"));
    }

    private ReaderPage.Actions readerActions() {
        return new ReaderPage.Actions() {
            @Override public void step(int direction) { turn(direction); }
            @Override public void showComments(int index) { openComments(index); }
            @Override public void toggleChrome() { MainActivity.this.toggleChrome(); }
            @Override public void changes(Rect area, boolean turnedPage) {
                updateReadingLabel();
                if (ink != null) ink.change(area, turnedPage);
            }
            @Override public void position(int currentParagraph, int currentOffset) {
                paragraph = currentParagraph;
                offset = currentOffset;
                prefs.edit().putString("position/" + bookId(), chapterId(chapterIndex) + ":" + paragraph + ":" + offset).apply();
                updateReadingLabel();
                scheduleProgressUpload();
            }
        };
    }

    private void scheduleProgressUpload() {
        if (body == null || chapters == null || Books.SAMPLE.equals(bookId()) || bookId().startsWith("local:")) return;
        String signature = bookId() + ":" + chapterId(chapterIndex) + ":" + paragraph + ":" + offset;
        if (signature.equals(lastProgressSignature)) return;
        if (progressTask != null) ui.removeCallbacks(progressTask);
        progressTask = () -> {
            progressTask = null;
            lastProgressSignature = signature;
            uploadProgress();
        };
        ui.postDelayed(progressTask, 1800);
    }

    private void flushProgressNow() {
        if (progressTask != null) {
            ui.removeCallbacks(progressTask);
            Runnable pending = progressTask;
            progressTask = null;
            pending.run();
        }
    }

    private JSONObject progressRow() throws org.json.JSONException {
        JSONArray paragraphs = body.getJSONArray("paragraphs");
        int total = 0;
        for (int i = 0; i < paragraphs.length(); i++) total += paragraphs.getString(i).length();
        int read = 0;
        for (int i = 0; i < Math.min(paragraph, paragraphs.length()); i++) {
            read += paragraphs.getString(i).length();
        }
        if (paragraph < paragraphs.length()) {
            read += Math.max(0, Math.min(offset - 2, paragraphs.getString(paragraph).length()));
        } else {
            read = total;
        }
        if (read < 1) read = 1;
        JSONObject chapter = chapters.optJSONObject(chapterIndex);
        return Data.object("book_id", bookId(), "item_id", chapterId(chapterIndex), "read_progress", read,
                "index", chapter == null ? chapterIndex + 1 : chapter.optInt("order", chapterIndex + 1));
    }

    private void uploadProgress() {
        String session = account.getString("session", "");
        if (session.isEmpty() || body == null) return;
        final JSONObject row;
        try { row = progressRow(); }
        catch (org.json.JSONException invalid) { return; }
        String title = body.optString("title");
        String id = row.optString("book_id"), chapter = row.optString("item_id");
        runWithFailure(foreground, () -> {
            library.savePendingProgress(row);
            fanqie.updateProgress(session, row);
            library.clearPendingProgress(id, chapter);
            return true;
        }, sent -> {
            if (!session.equals(account.getString("session", ""))) return;
            try {
                if (openBook != null && id.equals(bookId())) openBook.put("cloudChapter", chapter);
                prefs.edit().putString("cloud/" + id, Data.object("chapter", chapter, "title", title,
                        "offset", row.optInt("read_progress")).toString()).apply();
            } catch (org.json.JSONException ignored) { }
        }, error -> {
            if (!session.equals(account.getString("session", ""))) return;
            if (error instanceof Fanqie.LoginRequired && "reader".equals(screen) && id.equals(bookId())) {
                expireAndLogin(this::flushPendingProgress);
            } else if ("reader".equals(screen) && id.equals(bookId()) && chromeVisible) {
                status("进度待同步 · 联网后自动重试");
            }
        });
    }

    private void flushPendingProgress() {
        String session = account.getString("session", "");
        if (session.isEmpty()) return;
        run(foreground, () -> {
            JSONArray pending = library.pendingProgress();
            int sent = 0;
            for (int i = 0; i < pending.length(); i++) {
                JSONObject row = pending.getJSONObject(i);
                try {
                    fanqie.updateProgress(session, row);
                    library.clearPendingProgress(row.getString("book_id"), row.getString("item_id"));
                    sent++;
                } catch (Fanqie.LoginRequired expired) {
                    break;
                } catch (Exception offline) {
                    // Keep the row for the next connection.
                }
            }
            return sent;
        }, sent -> {
            if (sent > 0 && "home".equals(screen)) status("已补传 " + sent + " 条阅读进度");
        }, ignored -> { });
    }

    private void updateReadingLabel() {
        JSONObject chapter = chapters.optJSONObject(chapterIndex);
        String title = body == null ? Data.value(chapter, "title") : body.optString("title");
        int order = chapter == null ? chapterIndex + 1 : chapter.optInt("order", chapterIndex + 1);
        bookLabel.setText(openBook.optString("title"));
        String page = reader == null || body == null ? "" : reader.label();
        String shortTitle = title.replaceFirst("^第\\s*[0-9零〇一二三四五六七八九十百千万两]+\\s*章[\\s　：:、·-]*", "");
        readingLabel.setText("第 " + order + " 章" + (shortTitle.isEmpty() ? "" : " · " + shortTitle));
        pageLabel.setText(page);
    }

    private void load(int index, int start, int at, boolean end, boolean turnedPage) {
        load(index, start, at, end, turnedPage, 0);
    }

    private void load(int index, int start, int at, boolean end, boolean turnedPage, int cloudOffset) {
        if (loadingChapter || index < 0 || index >= chapters.length()) return;
        if (body != null) flushProgressNow();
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
            String title = openBook.optString("title");
            if (!Books.SAMPLE.equals(book) && !title.isEmpty() && !title.equals("番茄作品 " + book)) {
                prefs.edit().putString("bookTitle/" + book, title).apply();
            }
            commentData = null;
            commentError = "";
            nextCommentCountsAttempt = 0;
            JSONArray paragraphs = body.optJSONArray("paragraphs");
            int cloudParagraph = 0, remaining = cloudOffset;
            while (cloudParagraph + 1 < paragraphs.length() && remaining >= paragraphs.optString(cloudParagraph).length()) {
                remaining -= paragraphs.optString(cloudParagraph++).length();
            }
            int cloudAt = Math.min(remaining, paragraphs.optString(cloudParagraph).length()) + 2;
            boolean useCloud = cloudOffset > 0 && (cloudParagraph > start || cloudParagraph == start && cloudAt > at);
            renderChapter(useCloud ? cloudParagraph : start, useCloud ? cloudAt : at, end, turnedPage);
            if (!book.startsWith("local:")) loadComments();
        }, error -> {
            if (generation != screenVersion) return;
            loadingChapter = false;
            if (error instanceof Fanqie.LoginRequired) {
                expireAndLogin(() -> load(index, start, at, end, turnedPage, cloudOffset));
            } else if (error instanceof Fanqie.ChapterUnavailable) {
                showChapterUnavailable(index, error.getMessage());
            } else {
                status(errorMessage(error) + " · 点击重试");
                notice.setOnClickListener(v -> load(index, start, at, end, turnedPage, cloudOffset));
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
        rememberBook();
        reader.content(body.optJSONArray("paragraphs"), body.optString("title"), start, at, end, turnedPage);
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
        if (body == null || loadingChapter || commentLoad != null
                || commentSlot != null || SystemClock.elapsedRealtime() < nextCommentCountsAttempt) return;
        int generation = screenVersion;
        int version = ++countsVersion;
        String book = bookId(), chapter = chapterId(chapterIndex), source = commentSource();
        JSONObject current = body;
        commentLoad = run(discussion, () -> books.comments(book, chapter, current, source), value -> {
            if (generation != screenVersion || version != countsVersion) return;
            commentLoad = null;
            commentData = value;
            commentError = "";
            if (value != null) {
                reader.comments(value.optJSONArray("groups"));
                warmVisibleComments(value);
            }
        }, error -> {
            if (generation == screenVersion && version == countsVersion) {
                commentLoad = null;
                commentError = error;
                nextCommentCountsAttempt = SystemClock.elapsedRealtime() + 8_000L;
            }
        });
    }

    private void warmVisibleComments(JSONObject metadata) {
        cancelPrefetch();
        if (reader == null || body == null || metadata == null || commentSlot != null || downloading) return;
        int[] visible = reader.visibleParagraphs();
        int[] next = reader.nextPageParagraphs();
        int[] positions = new int[visible.length + next.length];
        System.arraycopy(visible, 0, positions, 0, visible.length);
        System.arraycopy(next, 0, positions, visible.length, next.length);
        String book = bookId(), chapter = chapterId(chapterIndex);
        JSONObject current = body;
        if (positions.length == 0) return;
        warmLoad = prefetch.submit(() -> {
            try {
                Thread.sleep(350);
                books.warmComments(book, chapter, current, metadata, positions);
            } catch (InterruptedException cancelled) {
                Thread.currentThread().interrupt();
            }
        });
    }

    private void cancelPrefetch() {
        if (warmLoad != null) warmLoad.cancel(true);
        warmLoad = null;
    }

    private void turn(int direction) {
        if (commentSlot != null) {
            turnComment(direction);
            return;
        }
        if (reader == null || body == null || loadingChapter) return;
        if (reader.turn(direction)) {
            chapterActions.setVisibility(View.GONE);
            status("");
            if (commentData == null) loadComments();
            else warmVisibleComments(commentData);
            return;
        }
        int index = chapterIndex + direction;
        if (index >= 0 && index < chapters.length()) load(index, 0, 0, direction < 0, true);
    }

    private void openComments(int index) {
        if (commentData == null || loadingChapter) return;
        JSONArray groups = commentData.optJSONArray("groups");
        for (int i = 0; i < groups.length(); i++) {
            JSONObject group = groups.optJSONObject(i);
            if (group.optInt("paragraph") == index) {
                openCommentPanel("第 " + (index + 1) + " 段段评", group);
                return;
            }
        }
    }

    private void openChapterComments() {
        if (body != null && !loadingChapter) openCommentPanel("本章评论", null);
    }

    private int commentHeight() {
        return Math.max(dp(1), readerFrame.getHeight() * 3 / 5);
    }

    private void openCommentPanel(String heading, JSONObject group) {
        closeStylePanel();
        closeComments();
        cancelPrefetch();
        cancelCommentCounts();
        panelHeading = heading;
        panelGroup = group;
        panelReplyMode = false;
        panelReplyRoot = "";
        panelCursor = panelError = "";
        panelInitial = group == null || group.has("upstreamIndex");
        panelLoading = false;
        commentTotal = group == null ? 0 : group.optInt("count");
        commentItemPage = 0;
        commentMessages.clear();
        commentPages.clear();
        commentCursors.clear();
        commentBatchStarts.clear();
        commentSlot = new FrameLayout(this);
        commentSlot.setBackgroundColor(paperColor());
        commentSlot.setClickable(true);
        LinearLayout panel = column();
        rule(panel);
        panelTitle = text("", 16);
        panelTitle.setPadding(dp(14), dp(7), dp(14), dp(4));
        panelTitle.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        panel.addView(panelTitle);
        panelMessage = text("", 18);
        panelMessage.setIncludeFontPadding(false);
        panelMessage.setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE);
        panelMessage.setMovementMethod(LinkMovementMethod.getInstance());
        panelMessage.setPadding(dp(14), dp(4), dp(14), dp(4));
        panel.addView(panelMessage, new LinearLayout.LayoutParams(-1, 0, 1));
        panelMessage.addOnLayoutChangeListener((view, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            if (view == panelMessage && commentSlot != null && (r - l != oldR - oldL || b - t != oldB - oldT)) {
                paginateComments();
                displayComments();
            }
        });
        panelStatus = text("", 12);
        panelStatus.setSingleLine(true);
        panelStatus.setEllipsize(android.text.TextUtils.TruncateAt.END);
        panelStatus.setPadding(dp(14), 0, dp(14), 0);
        panel.addView(panelStatus);
        LinearLayout paging = row();
        paging.setPadding(dp(13), 0, dp(13), dp(5));
        panelPrevious = action("上一页", false, () -> {
            if (panelReplyMode) returnToParagraphComments();
            else turnComment(-1);
        });
        panelNext = action("下一页", false, () -> turnComment(1));
        paging.addView(panelPrevious, new LinearLayout.LayoutParams(0, -2, 1));
        paging.addView(panelNext, new LinearLayout.LayoutParams(0, -2, 1));
        panel.addView(paging);
        commentSlot.addView(panel, new FrameLayout.LayoutParams(-1, -1));
        readerFrame.addView(commentSlot, new FrameLayout.LayoutParams(-1, commentHeight(), Gravity.BOTTOM));
        if (panelInitial) loadPanelPage();
        else {
            appendComments(group.optJSONArray("items"));
            displayComments();
        }
    }

    private void loadPanelPage() {
        int generation = ++panelVersion;
        String book = bookId(), chapter = chapterId(chapterIndex), cursor = panelCursor;
        JSONObject current = body, metadata = commentData, group = panelGroup;
        panelLoading = true;
        panelError = "";
        displayComments();
        panelLoad = run(discussion, () -> panelReplyMode
                ? books.commentReplies(book, chapter, metadata, group, panelReplyRoot, cursor)
                : group == null ? books.chapterComments(book, chapter, cursor)
                : books.commentPage(book, chapter, current, metadata, group, cursor, false), value -> {
            if (generation != panelVersion) return;
            panelLoading = panelInitial = false;
            panelLoad = null;
            commentCursors.add(cursor);
            String next = Data.value(value, "nextCursor");
            panelCursor = commentCursors.contains(next) ? "" : next;
            int before = commentPages.size();
            boolean advance = commentItemPage == before - 1;
            appendComments(value.optJSONArray("items"));
            commentTotal = Math.max(Math.max(commentTotal, value.optInt("total")), commentMessages.size());
            paginateComments();
            if (advance && commentPages.size() > before) commentItemPage = before;
            displayComments();
        }, error -> {
            if (generation != panelVersion) return;
            panelLoading = false;
            panelLoad = null;
            panelError = error;
            displayComments();
        });
    }

    private void appendComments(JSONArray items) {
        int first = commentMessages.size();
        int authorSize = Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12,
                getResources().getDisplayMetrics()));
        for (int i = 0; items != null && i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null) continue;
            int likes = item.optInt("likes");
            String kind = panelGroup == null ? item.optString("kind", "章评") + " · " : "";
            String author = kind + item.optString("author", "读者")
                    + (likes > 0 ? " · " + likes + " 赞" : "");
            SpannableStringBuilder message = new SpannableStringBuilder(author).append('\n')
                    .append(item.optString("text").trim());
            int bodyStart = author.length() + 1;
            message.setSpan(new AbsoluteSizeSpan(authorSize), 0, bodyStart, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            message.setSpan(new ForegroundColorSpan(nightMode() ? Color.LTGRAY : Color.DKGRAY),
                    0, bodyStart, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            if (message.length() > bodyStart) {
                message.setSpan(new StyleSpan(Typeface.BOLD), bodyStart, message.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            String commentId = item.optString("commentId");
            int replies = item.optInt("replies");
            if (!panelReplyMode && replies > 0 && !commentId.isEmpty()) {
                String link = "\n查看 " + replies + " 条回复 ›";
                int linkStart = message.length();
                message.append(link);
                message.setSpan(new ForegroundColorSpan(nightMode() ? Color.LTGRAY : Color.DKGRAY),
                        linkStart, message.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                message.setSpan(new ClickableSpan() {
                    @Override public void onClick(View widget) { openReplyPanel(commentId, replies); }
                    @Override public void updateDrawState(android.text.TextPaint paint) {
                        paint.setUnderlineText(false);
                        paint.setColor(nightMode() ? Color.LTGRAY : Color.DKGRAY);
                    }
                }, linkStart, message.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            commentMessages.add(message);
        }
        if (commentMessages.size() > first) commentBatchStarts.add(first);
    }

    private StaticLayout commentLayout(CharSequence text, int width) {
        return StaticLayout.Builder.obtain(text, 0, text.length(), panelMessage.getPaint(), width)
                .setIncludePad(false).setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE).build();
    }

    private void paginateComments() {
        int width = panelMessage.getWidth() - panelMessage.getPaddingLeft() - panelMessage.getPaddingRight();
        int height = panelMessage.getHeight() - panelMessage.getPaddingTop() - panelMessage.getPaddingBottom();
        if (width <= 0 || height <= 0) return;
        commentPages.clear();
        CharSequence page = "";
        for (int i = 0; i < commentMessages.size(); i++) {
            CharSequence message = commentMessages.get(i);
            if (page.length() > 0) {
                if (!commentBatchStarts.contains(i)) {
                    CharSequence combined = new SpannableStringBuilder(page).append("\n\n").append(message);
                    if (commentLayout(combined, width).getHeight() <= height) {
                        page = combined;
                        continue;
                    }
                }
                commentPages.add(page);
                page = "";
            }
            StaticLayout layout = commentLayout(message, width);
            int line = 0;
            while (line < layout.getLineCount()) {
                int next = line + 1;
                while (next < layout.getLineCount()
                        && layout.getLineTop(next + 1) - layout.getLineTop(line) <= height) next++;
                int end = layout.getLineEnd(next - 1);
                if (end > 0 && message.charAt(end - 1) == '\n') end--;
                page = message.subSequence(layout.getLineStart(line), end);
                if (next < layout.getLineCount()) commentPages.add(page);
                line = next;
            }
        }
        if (page.length() > 0) commentPages.add(page);
        commentItemPage = Math.min(commentItemPage, Math.max(0, commentPages.size() - 1));
    }

    private void turnComment(int direction) {
        int next = commentItemPage + direction;
        if (next >= 0 && next < commentPages.size()) {
            commentItemPage = next;
            displayComments();
        } else if (direction > 0 && !panelLoading && (panelInitial || !panelCursor.isEmpty())) {
            loadPanelPage();
        }
    }

    private void displayComments() {
        boolean more = panelInitial || !panelCursor.isEmpty();
        panelTitle.setText(panelHeading + " · " + commentTotal + " 条");
        if (!commentPages.isEmpty()) panelMessage.setText(commentPages.get(commentItemPage));
        else if (panelLoading) panelMessage.setText("正在加载评论…");
        else if (!panelError.isEmpty()) panelMessage.setText(panelError + "\n点击下一页重试。");
        else if (commentMessages.isEmpty()) panelMessage.setText(more ? "本批无可显示评论，可继续翻页。" : "暂无可显示的评论。");
        String position = commentPages.isEmpty() ? "" : "第 " + (commentItemPage + 1) + " 页";
        panelStatus.setText(panelLoading ? "正在加载…" : !panelError.isEmpty() ? "加载失败 · 下一页重试" : position);
        panelPrevious.setEnabled(panelReplyMode || commentItemPage > 0);
        panelNext.setEnabled(commentItemPage + 1 < commentPages.size() || more && !panelLoading);
        refreshPanel();
    }

    private void openReplyPanel(String commentId, int total) {
        if (commentSlot == null || panelGroup == null) return;
        cancelPanelLoad();
        panelReplyMode = true;
        panelReplyRoot = commentId;
        panelHeading = "楼中楼";
        panelCursor = panelError = "";
        panelInitial = true;
        panelLoading = false;
        commentTotal = total;
        commentItemPage = 0;
        commentMessages.clear();
        commentPages.clear();
        commentCursors.clear();
        commentBatchStarts.clear();
        panelPrevious.setText("返回段评");
        loadPanelPage();
    }

    private void returnToParagraphComments() {
        if (!panelReplyMode || panelGroup == null) return;
        cancelPanelLoad();
        panelReplyMode = false;
        panelReplyRoot = "";
        panelHeading = "第 " + (panelGroup.optInt("paragraph") + 1) + " 段段评";
        panelCursor = panelError = "";
        panelInitial = true;
        panelLoading = false;
        commentTotal = panelGroup.optInt("count");
        commentItemPage = 0;
        commentMessages.clear();
        commentPages.clear();
        commentCursors.clear();
        commentBatchStarts.clear();
        panelPrevious.setText("上一页");
        loadPanelPage();
    }

    private void refreshPanel() {
        int height = readerFrame.getHeight();
        ink.change(new Rect(0, height - commentHeight(), readerFrame.getWidth(), height), false);
    }

    private void closeComments() {
        cancelPanelLoad();
        if (commentSlot == null) return;
        readerFrame.removeView(commentSlot);
        commentSlot = null;
        refreshPanel();
        if (commentData == null) loadComments();
    }

    private void cancelPanelLoad() {
        panelVersion++;
        if (panelLoad != null) panelLoad.cancel(true);
        panelLoad = null;
    }

    private void cancelCommentWork() {
        cancelPanelLoad();
        cancelPrefetch();
        cancelCommentCounts();
    }

    private void cancelCommentCounts() {
        countsVersion++;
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
        else if (commentData == null && !bookId().startsWith("local:")) loadComments();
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
            root.addView(action("重试段评", false, () -> {
                nextCommentCountsAttempt = 0;
                returnToReader();
            }));
        }
        if (!bookId().startsWith("local:"))
            root.addView(action("本章评论（章评）", false, () -> { returnToReader(); openChapterComments(); }));
        int cloudIndex = locate(Data.value(openBook, "cloudChapter"));
        if (cloudIndex >= 0) root.addView(action("跳至番茄云端章节", false, () -> selectChapter(cloudIndex)));
        if (!bookId().startsWith("local:")) root.addView(action("本地下载", false, this::downloadScreen));
        if (!Books.SAMPLE.equals(bookId())) root.addView(action("章节目录", false, () -> catalog(chapterIndex / 40)));
    }

    private void downloadScreen() {
        show("download", true);
        heading("纸页 / 离线", "下载到本地", openBook.optString("title"));
        if (!downloading) {
            root.addView(action(includeComments ? "正文 + 段评和章评（点击切换）" : "仅正文（点击切换）", includeComments,
                    () -> { includeComments = !includeComments; downloadScreen(); }));
        }
        LinearLayout choices = row();
        if (!downloading) {
            rowAction(choices, "当前章", false, () -> startDownload(false));
            rowAction(choices, "整本书", true, () -> startDownload(true));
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
        root.addView(action(downloadFromShelf ? "返回书架" : "返回正文", false,
                downloadFromShelf ? this::returnToSection : this::returnToReader));
    }

    private void startDownload(boolean entireBook) {
        if (downloading) return;
        if (deletingDownloads.contains(bookId())) {
            downloadLabel.setText("正在删除这本书的本地内容，请稍后重试。");
            return;
        }
        downloading = true;
        cancelDownload = false;
        downloadingBook = bookId();
        downloadStatus = "正在准备下载…";
        downloadScreen();
        JSONObject book = openBook;
        JSONArray directory = chapters;
        int current = chapterIndex;
        String id = bookId(), source = commentSource();
        FullTextSource fullText = fullTextSource();
        boolean include = includeComments;
        runWithFailure(downloads, () -> {
            JSONArray target = entireBook ? books.directory(id, true) : directory;
            int skipped = 0;
            if (entireBook) {
                int total = target.length();
                target = books.downloadable(id, target, fullText);
                skipped = total - target.length();
                if (target.length() == 0) throw new IOException("这本书没有可下载的已开放章节");
            }
            int first = entireBook ? 0 : current, end = entireBook ? target.length() : first + 1;
            int missing = books.download(book, target, first, end, source, include, fullText, () -> cancelDownload, (phase, saved, count) ->
                    ui.post(() -> {
                        if (!destroyed && !cancelDownload) reportDownload(phase + " · 已保存 " + saved + " / " + count + " 章");
                    }));
            return (missing == 0 ? "下载完成 · " : "正文已保存 · ") + (end - first) + " 章"
                    + (missing == 0 ? "" : "；" + missing + " 章评论未完整保存，可重试补下")
                    + (skipped == 0 ? "" : "；跳过需解锁的 " + skipped + " 章");
        }, result -> finishDownload(cancelDownload ? "下载已停止，已保存内容可离线阅读。" : result),
                error -> {
                    if (error instanceof Fanqie.LoginRequired) {
                        downloading = false;
                        expireAndLogin(() -> startDownload(entireBook));
                        return;
                    }
                    finishDownload(cancelDownload ? "下载已停止，已保存内容可离线阅读。" : error + "。已保存内容可离线阅读，重试将跳过已保存章节。");
                });
    }

    private void reportDownload(String message) {
        downloadStatus = message;
        if (downloadLabel != null && bookId().equals(downloadingBook)) downloadLabel.setText(message);
    }

    private void finishDownload(String message) {
        downloading = false;
        reportDownload(message);
        if (!isSection(screen) && bookId().equals(downloadingBook)) {
            String id = bookId();
            run(foreground, () -> library.savedChapters(id), saved -> {
                if (openBook != null && id.equals(bookId())) offlineChapters = saved;
            }, ignored -> { });
        }
        if ("download".equals(screen)) downloadScreen();
        if ("local-shelf".equals(screen)) shelf(true);
        else if (shelfPages != null) shelfPages.render();
    }

    private void settings() {
        show("settings", true);
        root.addView(text("设置", 23));
        statusLine();
        settingsPages = new SettingsPages();
        LinearLayout content = settingsPages.options;
        content.addView(text("字体调整", 20));
        setting(content, "正文字号", "font", 21, new int[]{17, 19, 21, 23, 25, 27, 29}, " sp");
        toggleSetting(content, "bold", false, "字形：常规", "字形：加粗");
        content.addView(action("下载管理 · 查看本地书籍", false, () -> shelf(true)));
        toggleSetting(content, "confirmBookDeletion", true, "删除书籍确认：关闭", "删除书籍确认：开启");
        content.addView(action("登录管理", false, this::loginManagement));
        content.addView(action(nightMode() ? "夜间模式：开启" : "夜间模式：关闭", false, () -> {
            prefs.edit().putBoolean("nightMode", !nightMode()).apply();
            settings();
        }));
        content.addView(text("缓存管理", 20));
        setting(content, "最近章节缓存", "cache", 4, new int[]{2, 4, 8}, " 章");
        content.addView(text("墨水屏刷新", 20));
        setting(content, "合并刷新窗口", "merge", 45, new int[]{16, 30, 45, 70, 100}, " ms");
        setting(content, "自动全刷间隔", "full", 6, new int[]{0, 4, 6, 8, 12, 20}, " 页");
        LinearLayout comments = column();
        content.addView(comments);
        TextView linkLabel = text("段评源（留空使用番茄段评）", 16);
        comments.addView(linkLabel);
        EditText source = input();
        source.setText(commentSource());
        source.setSingleLine(true);
        source.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        source.setHint("https://…/comments");
        comments.addView(source);
        comments.addView(action("保存段评源", false, () -> {
            try {
                String address = Books.endpoint(source.getText().toString().trim());
                prefs.edit().putString("comments", address).apply();
                status(address.isEmpty() ? "已使用内置番茄段评" : "段评源已保存");
            } catch (IllegalArgumentException error) {
                status("请输入不含账号、参数或片段的 HTTPS 段评接口地址");
            }
        }));
        LinearLayout fullText = column();
        content.addView(fullText);
        fullText.addView(text("自定义正文源（留空使用内置番茄正文）", 16));
        EditText endpoint = input();
        endpoint.setSingleLine(true);
        endpoint.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        endpoint.setText(fullTextSource().endpoint);
        endpoint.setHint("https://…/chapter");
        fullText.addView(endpoint);
        EditText token = input();
        token.setSingleLine(true);
        token.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        token.setText(prefs.getString("textToken", ""));
        token.setHint("正文源 Bearer 令牌（可选）");
        fullText.addView(token);
        fullText.addView(action("保存正文源", false, () -> {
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
        settingsPages.collect();
    }

    private final class SettingsPages {
        final LinearLayout options = column();
        final LinearLayout visible = column();
        final ArrayList<View> items = new ArrayList<>();
        final ArrayList<Integer> starts = new ArrayList<>();
        final TextView label = text("", 13);
        final TextView back = action("上一页", false, () -> turn(-1));
        final TextView next = action("下一页", false, () -> turn(1));
        int page;

        SettingsPages() {
            root.addView(visible, new LinearLayout.LayoutParams(-1, 0, 1));
            LinearLayout footer = row();
            footer.addView(back, new LinearLayout.LayoutParams(0, -2, 1));
            label.setGravity(Gravity.CENTER);
            footer.addView(label, new LinearLayout.LayoutParams(dp(42), -2));
            footer.addView(next, new LinearLayout.LayoutParams(0, -2, 1));
            root.addView(footer);
            visible.addOnLayoutChangeListener((view, l, t, r, b, ol, ot, or, ob) -> {
                if (b - t != ob - ot || r - l != or - ol) visible.post(this::measurePages);
            });
        }

        void collect() {
            while (options.getChildCount() > 0) {
                View option = options.getChildAt(0);
                options.removeViewAt(0);
                items.add(option);
            }
            visible.post(this::measurePages);
        }

        void measurePages() {
            if (settingsPages != this || visible.getWidth() <= 0 || visible.getHeight() <= 0 || items.isEmpty()) return;
            int width = View.MeasureSpec.makeMeasureSpec(visible.getWidth(), View.MeasureSpec.EXACTLY);
            int remaining = visible.getHeight();
            starts.clear();
            starts.add(0);
            page = 0;
            for (int i = 0; i < items.size(); i++) {
                View item = items.get(i);
                item.measure(width, View.MeasureSpec.UNSPECIFIED);
                if (item.getMeasuredHeight() > remaining && i > starts.get(starts.size() - 1)) {
                    starts.add(i);
                    remaining = visible.getHeight();
                    if (i <= settingsAnchor) page = starts.size() - 1;
                }
                remaining -= item.getMeasuredHeight();
            }
            render();
        }

        void turn(int delta) {
            int target = page + delta;
            if (target < 0 || target >= starts.size()) return;
            View focus = getCurrentFocus();
            if (focus instanceof EditText) {
                android.view.inputmethod.InputMethodManager keyboard =
                        (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
                keyboard.hideSoftInputFromWindow(focus.getWindowToken(), 0);
                focus.clearFocus();
            }
            page = target;
            settingsAnchor = starts.get(page);
            render();
        }

        void render() {
            int first = starts.get(page);
            int end = page + 1 < starts.size() ? starts.get(page + 1) : items.size();
            if (visible.getChildCount() != end - first || visible.getChildAt(0) != items.get(first)) {
                visible.removeAllViews();
                for (int i = first; i < end; i++) {
                    visible.addView(items.get(i), new LinearLayout.LayoutParams(-1, -2));
                }
            }
            label.setText((page + 1) + "/" + starts.size());
            back.setEnabled(page > 0);
            next.setEnabled(page + 1 < starts.size());
        }
    }

    private void loginManagement() {
        show("accounts", true);
        heading("纸页 / 设置", "登录管理", "管理各书架的账号连接");
        statusLine();
        root.addView(action("番茄小说 · 扫码登录", false, () -> loginFor(null)));
        if (account.contains("session")) root.addView(action("退出番茄账号", false, () -> {
            int generation = screenVersion;
            account.edit().remove("session").apply();
            run(foreground, () -> { library.clearShelf(); return true; },
                    ignored -> { if (generation == screenVersion) loginManagement(); },
                    error -> { if (generation == screenVersion) status(error); });
        }));
        root.addView(action("微信读书 · Beta · 扫码登录", false, () -> weReadBrowser(WeRead.SHELF, true)));
        root.addView(action("返回", false, this::returnToSection));
    }

    private void setting(LinearLayout content, String label, String key, int initial, int[] choices, String unit) {
        TextView option = action(settingLabel(label, prefs.getInt(key, initial), unit), false, () -> { });
        option.setOnClickListener(view -> {
            int current = prefs.getInt(key, initial);
            int value = choices[0];
            for (int i = 0; i < choices.length; i++) {
                if (choices[i] == current) value = choices[(i + 1) % choices.length];
            }
            prefs.edit().putInt(key, value).apply();
            if ("cache".equals(key)) books.cacheSize(value);
            option.setText(settingLabel(label, value, unit));
        });
        content.addView(option);
    }

    private String settingLabel(String label, int value, String unit) {
        return label + "  ·  " + (value == 0 ? "停用" : value + unit);
    }

    private void toggleSetting(LinearLayout content, String key, boolean initial, String off, String on) {
        TextView option = action(prefs.getBoolean(key, initial) ? on : off, false, () -> { });
        option.setOnClickListener(view -> {
            boolean value = !prefs.getBoolean(key, initial);
            prefs.edit().putBoolean(key, value).apply();
            option.setText(value ? on : off);
        });
        content.addView(option);
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            outsideCommentGesture = false;
            if (commentSlot != null) {
                int[] location = new int[2];
                commentSlot.getLocationOnScreen(location);
                Rect bounds = new Rect(location[0], location[1], location[0] + commentSlot.getWidth(),
                        location[1] + commentSlot.getHeight());
                if (!bounds.contains((int) event.getRawX(), (int) event.getRawY())) {
                    outsideCommentGesture = true;
                    closeComments();
                }
            }
        }
        if (outsideCommentGesture) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) outsideCommentGesture = false;
            return true;
        }
        return super.dispatchTouchEvent(event);
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        boolean pressed = event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0;
        if ("reader".equals(screen)) {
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
        if (shelfPages != null || (settingsPages != null && !(getCurrentFocus() instanceof EditText))) {
            boolean next = code == KeyEvent.KEYCODE_PAGE_DOWN || code == KeyEvent.KEYCODE_VOLUME_DOWN;
            boolean previous = code == KeyEvent.KEYCODE_PAGE_UP || code == KeyEvent.KEYCODE_VOLUME_UP;
            if (next || previous) {
                if (pressed) {
                    int direction = next ? 1 : -1;
                    if (shelfPages != null) shelfPages.turn(direction);
                    else settingsPages.turn(direction);
                }
                return true;
            }
        }
        if (pageScroll != null && !(getCurrentFocus() instanceof EditText)) {
            boolean next = code == KeyEvent.KEYCODE_PAGE_DOWN || code == KeyEvent.KEYCODE_VOLUME_DOWN;
            boolean previous = code == KeyEvent.KEYCODE_PAGE_UP || code == KeyEvent.KEYCODE_VOLUME_UP;
            if (next || previous) {
                int height = pageScroll.getHeight();
                if (pressed) pageScroll.scrollBy(0, next ? height : -height);
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @Override public void onBackPressed() {
        switch (screen) {
            case "reader":
                if (commentSlot != null) closeComments();
                else if (stylePanel != null) closeStylePanel();
                else returnToSection();
                break;
            case "catalog":
            case "menu":
                returnToReader();
                break;
            case "download":
                if (downloadFromShelf) returnToSection();
                else returnToReader();
                break;
            case "weread-web":
                returnToSection();
                break;
            case "home":
                super.onBackPressed();
                break;
            case "fanqie-shelf":
            case "local-shelf":
            case "weread-shelf":
            case "settings":
                home();
                break;
            default:
                returnToSection();
        }
    }

    @Override protected void onDestroy() {
        destroyed = true;
        closeWeReadPage();
        cancelDownload = true;
        if (ink != null) ink.close();
        ui.removeCallbacksAndMessages(null);
        foreground.shutdownNow();
        discussion.shutdownNow();
        prefetch.shutdownNow();
        downloads.shutdownNow();
        super.onDestroy();
    }
}
