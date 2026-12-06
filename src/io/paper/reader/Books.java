package io.paper.reader;

import android.net.Uri;
import android.os.SystemClock;
import android.util.LruCache;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;
import java.net.URI;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

final class Books {
    static final String SAMPLE = "sample";
    private final Library library;
    private final Fanqie fanqie;
    private final BuiltInText builtIn;
    private final LruCache<String, JSONObject> recent = new LruCache<>(4);
    private final LruCache<String, CommentEntry> recentComments = new LruCache<>(4);
    private final LruCache<String, CommentEntry> commentPages = new LruCache<>(32);
    private static final long COMMENT_FRESH = 15 * 60_000L;
    private static final long COMMENT_STALE = 7 * 24 * 60 * 60_000L;
    private volatile long commentBackoffUntil;
    private long nextSourceRequest;

    private static final class CommentEntry {
        final JSONObject value;
        final long fetchedAt;

        CommentEntry(JSONObject value, long fetchedAt) {
            this.value = value;
            this.fetchedAt = fetchedAt;
        }
    }

    interface CommentRequest {
        JSONObject fetch() throws Exception;
    }

    private JSONObject cachedComment(LruCache<String, CommentEntry> memory, String kind, String book,
                                     String key, boolean retry, CommentRequest network) throws Exception {
        String memoryKey = kind + "|" + book + "/" + key;
        CommentEntry cached = memory.get(memoryKey);
        if (cached == null) {
            try {
                JSONObject disk = library.object(kind, book, key);
                if (disk != null && disk.optJSONObject("value") != null) {
                    cached = new CommentEntry(disk.getJSONObject("value"), disk.optLong("time"));
                    memory.put(memoryKey, cached);
                }
            } catch (org.json.JSONException malformed) {
                // A damaged cache entry can be fetched again.
            }
        }
        long age = cached == null ? Long.MAX_VALUE : Math.max(0, System.currentTimeMillis() - cached.fetchedAt);
        if (age < COMMENT_FRESH) return cached.value;
        if (SystemClock.elapsedRealtime() < commentBackoffUntil) {
            if (age < COMMENT_STALE) return cached.value;
            throw new BuiltInText.RateLimitFailure("评论接口限流，请稍后再试");
        }
        JSONObject result;
        try {
            try {
                result = network.fetch();
            } catch (BuiltInText.TemporaryFailure | java.net.SocketTimeoutException temporary) {
                if (!retry || age < COMMENT_STALE) throw temporary;
                Thread.sleep(600);
                result = network.fetch();
            }
        } catch (Exception error) {
            if (error instanceof InterruptedException || Thread.currentThread().isInterrupted()) throw error;
            if (error instanceof BuiltInText.RateLimitFailure) {
                commentBackoffUntil = SystemClock.elapsedRealtime() + 30_000L;
            }
            if (age < COMMENT_STALE) return cached.value;
            throw error;
        }
        memory.put(memoryKey, new CommentEntry(result, System.currentTimeMillis()));
        try { library.cacheComment(kind, book, key, result); }
        catch (Exception unavailable) { android.util.Log.w("PaperComments", "Unable to save recent comments"); }
        return result;
    }

    Books(Library library, Fanqie fanqie, BuiltInText builtIn, int cachedChapters) {
        this.library = library;
        this.fanqie = fanqie;
        this.builtIn = builtIn;
        cacheSize(cachedChapters);
    }

    void cacheSize(int cachedChapters) {
        recent.resize(cachedChapters);
        recentComments.resize(cachedChapters);
    }

    interface Progress {
        void update(String phase, int saved, int total);
    }

    static JSONObject sampleBook() throws Exception {
        return Data.object("id", SAMPLE, "title", "潮汐邮局", "author", "纸页 · 内置试读");
    }

    JSONArray directory(String book, boolean refresh) throws Exception {
        if (WeRead.isNativeBook(book)) return WeRead.cachedDirectory(library, book);
        if (SAMPLE.equals(book)) {
            return new JSONArray().put(Data.object("id", "1", "title", "第一章　灯塔"))
                    .put(Data.object("id", "2", "title", "第二章　回信"));
        }
        JSONArray stored = library.array("directory", book, "");
        if (!refresh && stored.length() > 0) return stored;
        JSONArray chapters = fanqie.directory(book);
        library.put("directory", book, "", chapters.toString());
        return chapters;
    }

    private JSONObject chapter(String book, JSONObject entry, FullTextSource source) throws Exception {
        String chapter = entry.getString("id");
        boolean sample = SAMPLE.equals(book);
        String key = (source.configured() && !sample ? source.cacheKey() + "|" : "") + book + "/" + chapter;
        JSONObject saved = library.object("body", book, chapter);
        if (saved != null) return saved;
        JSONObject value = recent.get(key);
        if (value == null) {
            if (sample) value = sampleChapter(chapter);
            else if (source.configured()) {
                paceSource();
                value = source.chapter(book, chapter);
            } else {
                value = defaultChapter(book, chapter, entry.optString("webRestriction"));
            }
            recent.put(key, value);
        }
        return value;
    }

    private JSONObject defaultChapter(String book, String chapter, String restriction) throws Exception {
        if (Fanqie.PAY_REQUIRED.equals(restriction)) throw new Fanqie.ChapterUnavailable(restriction);
        if (!Fanqie.APP_ONLY.equals(restriction)) {
            try {
                return fanqie.chapter(book, chapter);
            } catch (Fanqie.ChapterUnavailable error) {
                if (!Fanqie.APP_ONLY.equals(error.getMessage())) throw error;
            }
        }
        paceSource();
        return builtIn.chapter(book, chapter);
    }

    private synchronized void paceSource() throws InterruptedException {
        long wait = nextSourceRequest - SystemClock.elapsedRealtime();
        if (wait > 0) Thread.sleep(wait);
        nextSourceRequest = SystemClock.elapsedRealtime() + 500;
    }

    JSONObject readChapter(String book, JSONObject chapter, String session, FullTextSource source) throws Exception {
        if (WeRead.isNativeBook(book)) return WeRead.cachedBody(library, book, chapter);
        try {
            return chapter(book, chapter, source);
        } catch (Fanqie.ChapterUnavailable error) {
            if (source.configured() || session.isEmpty()) throw error;
            // Text only visible in a Fanqie web session is not cached or downloaded.
            return fanqie.signedInChapter(book, chapter.getString("id"), session, error);
        }
    }

    private JSONObject cachedComments(String book, String chapter, JSONObject body, String source) throws Exception {
        JSONObject stored = library.object("comments", book, chapter);
        if (stored != null && body.getString("revision").equals(stored.optString("revision"))
                && (SAMPLE.equals(book) || source.equals(stored.optString("source")))) return stored;
        return null;
    }

    static String endpoint(String input) {
        if (input.isEmpty()) return "";
        URI uri = URI.create(input);
        if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                || uri.getQuery() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException("请输入不含账号、参数或片段的 HTTPS 接口地址");
        }
        return uri.toASCIIString();
    }

    JSONObject comments(String book, String chapter, JSONObject body, String source) throws Exception {
        JSONObject stored = cachedComments(book, chapter, body, source);
        if (stored == null && SAMPLE.equals(book)) return sampleComments(body.getString("revision"));
        if (stored != null) return stored;
        String revision = body.getString("revision");
        String key = chapter + "/" + revision + "/" + source;
        return cachedComment(recentComments, "recent-comment-counts", book, key, true,
                () -> source.isEmpty() ? fanqieComments(book, chapter, body) : customComments(book, chapter, body, source));
    }

    private JSONObject fanqieComments(String book, String chapter, JSONObject body) throws Exception {
        paceSource();
        JSONObject counts = builtIn.commentCounts(chapter);
        JSONArray raw = counts.getJSONArray("groups");
        JSONArray groups = new JSONArray();
        if (raw.length() > 0) {
            JSONObject matching = body;
            if (!body.has("fanqieParagraphIds")) {
                paceSource();
                matching = builtIn.chapter(book, chapter);
            }
            Map<Integer, Integer> anchors = ParagraphAnchors.match(body, matching);
            for (int i = 0; i < raw.length(); i++) {
                JSONObject group = raw.getJSONObject(i);
                int index = group.getInt("upstreamIndex");
                Integer position = anchors.get(index);
                if (position != null) groups.put(Data.object("paragraph", position, "upstreamIndex", index,
                        "count", group.getInt("count"), "items", new JSONArray()));
            }
            if (groups.length() == 0) throw new IOException("当前正文版本没有可对齐的番茄段评");
        }
        return Data.object("revision", body.getString("revision"), "itemVersion", counts.getString("itemVersion"),
                "groups", groups);
    }

    private JSONObject customComments(String book, String chapter, JSONObject body, String source) throws Exception {
        String revision = body.getString("revision");
        String url = Uri.parse(source).buildUpon().appendQueryParameter("bookId", book)
                .appendQueryParameter("chapterId", chapter).appendQueryParameter("revision", revision)
                .build().toString();
        JSONObject result = Web.json(Web.success(Web.request(URI.create(url), null, null, null)));
        if (!revision.equals(result.getString("revision")) || !book.equals(result.getString("bookId"))
                || !chapter.equals(result.getString("chapterId"))) {
            throw new IOException("段评与当前章节正文不匹配");
        }
        JSONArray groups = result.getJSONArray("groups");
        int paragraphCount = body.getJSONArray("paragraphs").length();
        boolean[] seen = new boolean[paragraphCount];
        for (int i = 0; i < groups.length(); i++) {
            JSONObject group = groups.getJSONObject(i);
            int paragraph = integer(group, "paragraph");
            if (paragraph < 0 || paragraph >= paragraphCount || seen[paragraph]) throw new IOException("段评位置无效或重复");
            seen[paragraph] = true;
            JSONArray items = group.getJSONArray("items");
            if (integer(group, "count") < items.length()) throw new IOException("段评数量无效");
            for (int c = 0; c < items.length(); c++) items.getJSONObject(c).getString("text");
        }
        result.put("source", source);
        return result;
    }

    JSONObject commentPage(String book, String chapter, JSONObject body, JSONObject metadata, JSONObject group, String cursor,
                            boolean save) throws Exception {
        return commentPage(book, chapter, body, metadata, group, cursor, save, true);
    }

    JSONObject commentReplies(String book, String chapter, JSONObject metadata, JSONObject group,
                              String commentId, String cursor) throws Exception {
        if (commentId == null || !commentId.matches("[0-9]{1,32}")) {
            throw new IOException("番茄评论编号无效");
        }
        String key = chapter + "/" + metadata.getString("revision") + "/reply-v2/" + commentId + "/" + cursor;
        JSONObject stored = library.object("comment-page", book, key);
        if (stored != null) return stored;
        JSONObject result = cachedComment(commentPages, "recent-comment-pages", book, key, true, () -> {
            paceSource();
            return builtIn.commentReplies(book, chapter, group.getInt("upstreamIndex"),
                    metadata.getString("itemVersion"), commentId, cursor);
        });
        library.put("comment-page", book, key, result.toString());
        return result;
    }

    private JSONObject commentPage(String book, String chapter, JSONObject body, JSONObject metadata, JSONObject group,
                                   String cursor, boolean save, boolean retry) throws Exception {
        int anchor = group.getInt("upstreamIndex");
        String version = metadata.getString("itemVersion");
        String key = chapter + "/" + metadata.getString("revision") + "/" + version + "/" + anchor + "/" + cursor;
        JSONObject stored = library.object("comment-page", book, key);
        if (stored != null) return stored;
        JSONObject result = cachedComment(commentPages, "recent-comment-pages", book, key, retry, () -> {
            paceSource();
            String text = body.getJSONArray("paragraphs").getString(group.getInt("paragraph"));
            return builtIn.commentPage(book, chapter, anchor, version, cursor, text);
        });
        if (save) library.put("comment-page", book, key, result.toString());
        return result;
    }

    void warmComments(String book, String chapter, JSONObject body, JSONObject metadata, int[] paragraphs) {
        if (metadata == null || !metadata.has("itemVersion") || paragraphs == null) return;
        JSONArray groups = metadata.optJSONArray("groups");
        if (groups == null) return;
        int warmed = 0;
        for (int paragraph : paragraphs) {
            if (Thread.currentThread().isInterrupted()) return;
            for (int g = 0; g < groups.length(); g++) {
                JSONObject group = groups.optJSONObject(g);
                if (group == null || group.optInt("paragraph") != paragraph) continue;
                try {
                    commentPage(book, chapter, body, metadata, group, "", false, false);
                    if (++warmed >= 2) return;
                } catch (Exception offline) {
                    return;
                }
                break;
            }
        }
    }

    private static int integer(JSONObject object, String field) throws Exception {
        Object value = object.get(field);
        if (!(value instanceof Integer) || (Integer) value < 0) throw new IOException("段评字段无效：" + field);
        return (Integer) value;
    }

    JSONObject chapterComments(String book, String chapter, String cursor) throws Exception {
        return chapterComments(book, chapter, cursor, false);
    }

    private JSONObject chapterComments(String book, String chapter, String cursor, boolean save) throws Exception {
        if (SAMPLE.equals(book)) {
            return Data.object("items", new JSONArray(), "nextCursor", "", "total", 0);
        }
        String key = chapter + "/" + cursor;
        JSONObject stored = library.object("chapter-comment-page", book, key);
        if (stored != null) return stored;
        JSONObject result;
        try {
            result = cachedComment(commentPages, "recent-chapter-comments", book, key, true, () -> {
                paceSource();
                return builtIn.chapterComments(book, chapter, cursor);
            });
        } catch (Exception error) {
            if (save || !cursor.isEmpty() || error instanceof InterruptedException) throw error;
            try {
                JSONObject legacy = library.object("chapter-comments", book, chapter);
                if (legacy != null && legacy.getJSONArray("items").length() > 0) return legacy;
            } catch (org.json.JSONException malformed) {
                // Legacy empty and invalid snapshots must not hide a request error.
            }
            throw error;
        }
        if (save) library.put("chapter-comment-page", book, key, result.toString());
        return result;
    }

    JSONArray downloadable(String book, JSONArray chapters, FullTextSource fullText) throws Exception {
        if (fullText.configured()) return chapters;
        Set<String> saved = library.savedChapters(book);
        JSONArray available = new JSONArray();
        for (int i = 0; i < chapters.length(); i++) {
            JSONObject chapter = chapters.getJSONObject(i);
            String restriction = chapter.optString("webRestriction");
            if ((!Fanqie.PAY_REQUIRED.equals(restriction) && !"番茄网页提示本章需解锁".equals(restriction))
                    || saved.contains(chapter.getString("id"))) {
                available.put(chapter);
            }
        }
        return available;
    }

    int download(JSONObject book, JSONArray chapters, int first, int end, String source, boolean includeComments,
                  FullTextSource fullText, BooleanSupplier cancelled, Progress progress) throws Exception {
        String id = book.getString("id");
        for (int i = first; i < end; i++) {
            checkDownload(cancelled);
            JSONObject entry = chapters.getJSONObject(i);
            String chapter = entry.getString("id");
            if (library.read("body", id, chapter) == null) {
                try {
                    library.saveChapter(book, chapter, chapter(id, entry, fullText));
                } catch (Fanqie.ChapterUnavailable error) {
                    throw new IOException(entry.getString("title") + "：" + error.getMessage(), error);
                }
            }
            progress.update("正文", i - first + 1, end - first);
        }
        if (!includeComments) return 0;
        int complete = 0, consecutiveFailures = 0;
        for (int i = first; i < end; i++) {
            checkDownload(cancelled);
            String chapter = chapters.getJSONObject(i).getString("id");
            JSONObject body = library.object("body", id, chapter);
            String version = body.getString("revision") + "/" + source;
            boolean paragraphsSaved = downloadComments("paragraph-download", id, chapter, version, cancelled, () -> {
                JSONObject comments = comments(id, chapter, body, source);
                library.put("comments", id, chapter, comments.toString());
                if (comments.has("itemVersion")) {
                    JSONArray groups = comments.getJSONArray("groups");
                    for (int g = 0; g < groups.length(); g++) {
                        JSONObject group = groups.getJSONObject(g);
                        saveCommentPages(cancelled, cursor -> commentPage(id, chapter, body, comments, group, cursor, true));
                    }
                }
            });
            boolean chapterSaved = downloadComments("chapter-download", id, chapter, "1", cancelled,
                    () -> saveCommentPages(cancelled, cursor -> chapterComments(id, chapter, cursor, true)));
            if (paragraphsSaved && chapterSaved) {
                complete++;
                consecutiveFailures = 0;
            } else {
                consecutiveFailures++;
            }
            progress.update("段评与章评", complete, end - first);
            if (consecutiveFailures >= 3) break;
        }
        return end - first - complete;
    }

    private interface CommentDownload { void save() throws Exception; }
    private interface CommentPages { JSONObject fetch(String cursor) throws Exception; }

    private boolean downloadComments(String kind, String book, String chapter, String version,
                                     BooleanSupplier cancelled, CommentDownload download) throws Exception {
        checkDownload(cancelled);
        if (version.equals(library.read(kind, book, chapter))) return true;
        try {
            download.save();
        } catch (Exception unavailable) {
            checkDownload(cancelled);
            android.util.Log.w("PaperComments", kind + " incomplete: " + unavailable.getClass().getSimpleName());
            return false;
        }
        library.put(kind, book, chapter, version);
        return true;
    }

    private void saveCommentPages(BooleanSupplier cancelled, CommentPages pages) throws Exception {
        Set<String> seen = new HashSet<>();
        String cursor = "";
        do {
            checkDownload(cancelled);
            if (!seen.add(cursor)) throw new IOException("番茄重复返回评论分页位置");
            cursor = Data.value(pages.fetch(cursor), "nextCursor");
        } while (!cursor.isEmpty());
    }

    private void checkDownload(BooleanSupplier cancelled) throws IOException {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new IOException("下载已停止");
    }

    private static JSONObject sampleChapter(String chapter) throws Exception {
        String[] passages = {
                "潮退之后，灯塔下露出一条窄窄的石路。林舟抱着邮袋往海里走，鞋底踩过一层干净的盐。",
                "邮局只在退潮时营业。来寄信的人不多，信封上的地址却很长：往年冬天、没有说出口的那天、地图上已经消失的岛。",
                "墙上挂着一只没有指针的钟。每当海水碰到最下一级台阶，钟便响一下，提醒等候的人把话说完。",
                "今天的第一封信没有贴邮票。它的收件人写着灯塔，寄信人下面只有一枚模糊的指印。林舟把它放到窗边，等太阳将潮气晒干。",
                "从窗里看出去，海上已经没有雾了。一艘蓝色的小船停在礁石后面，桅杆上系着昨天才晾出去的白衬衫。",
                "柜台后的老人问，要是信到了，回信又该往哪里寄？林舟想了一会儿，写下了自己的名字。",
                "落笔的时候，整个房间安静下来。窗外的海还在动，却像是一张没有声音的纸。",
                "她把信折好，放进柜台下面最后一个格子。夜里涨潮，水会顺着石缝来，把所有尚未寄出的东西带往远处。"};
        JSONArray paragraphs = new JSONArray();
        for (int i = 0; i < 24; i++) {
            int shift = "1".equals(chapter) ? 0 : 3;
            paragraphs.put(passages[(i + shift) % passages.length]);
        }
        return Data.object("title", "1".equals(chapter) ? "第一章　灯塔" : "第二章　回信",
                "paragraphs", paragraphs, "revision", Data.revision(paragraphs));
    }

    private static JSONObject sampleComments(String revision) throws Exception {
        JSONArray groups = new JSONArray();
        for (int index : new int[]{0, 2, 8, 14, 21}) {
            JSONArray items = new JSONArray()
                    .put(Data.object("author", "岛屿来信", "text", "这一段让我想起海边没有灯的夜晚。"))
                    .put(Data.object("author", "旧邮票", "text", "愿意把这一页留给下一次涨潮。"));
            groups.put(Data.object("paragraph", index, "count", items.length(), "items", items));
        }
        return Data.object("revision", revision, "groups", groups);
    }
}
