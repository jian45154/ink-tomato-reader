package io.paper.reader;

import android.net.Uri;
import android.webkit.CookieManager;
import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class WeRead {
    private static final String HOST = "weread.qq.com";
    private static final String ORIGIN = "https://" + HOST;
    static final String SHELF = ORIGIN + "/web/shelf";
    static final String SKILLS = ORIGIN + "/r/weread-skills";
    private static final URI AGENT = URI.create("https://i.weread.qq.com/api/agent/gateway");
    private static final String SKILL_VERSION = "1.0.6";
    private static final URI SYNC = URI.create(SHELF + "/sync");
    private static final String READER = "/web/reader/";
    private static final String NATIVE_PREFIX = "local:weread:";

    static boolean isOfficialPage(Uri uri) {
        return "https".equalsIgnoreCase(uri.getScheme()) && HOST.equalsIgnoreCase(uri.getHost())
                && uri.getUserInfo() == null && (uri.getPort() == -1 || uri.getPort() == 443);
    }

    static String accountId() {
        return accountId(CookieManager.getInstance().getCookie(SYNC.toString()));
    }

    private static String accountId(String cookies) {
        if (cookies == null) return "";
        for (String cookie : cookies.split(";")) {
            String field = cookie.trim();
            if (field.matches("wr_vid=[1-9][0-9]*")) return field.substring("wr_vid=".length());
        }
        return "";
    }

    static boolean hasSession() {
        String cookies = CookieManager.getInstance().getCookie(SYNC.toString());
        if (accountId(cookies).isEmpty()) return false;
        for (String cookie : cookies.split(";")) {
            String field = cookie.trim();
            if (field.startsWith("wr_skey=") && field.length() > "wr_skey=".length()) return true;
        }
        return false;
    }

    static final class LoginRequired extends IOException {
        LoginRequired() { super("请用手机微信扫码登录"); }
    }

    static String browserUserAgent(String userAgent) {
        // The mobile bookshelf hides the web login button.
        return userAgent.replaceFirst("\\(Linux; Android[^)]*\\)", "(X11; Linux x86_64)")
                .replace("Version/4.0 ", "").replace(" Mobile ", " ");
    }

    static JSONArray shelf(String account, String userAgent) throws Exception {
        return books(requestJson(SYNC, account, userAgent, SHELF));
    }

    interface SyncProgress {
        void update(int completed, int total, String title);
    }

    static String extractApiKey(String response) throws IOException {
        if (response == null || response.length() > 32_768) throw new IOException("微信读书未返回有效 API Key");
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("wrk-[A-Za-z0-9_-]{16,256}").matcher(response);
        if (!matcher.find()) throw new IOException("授权已完成，但官方页面尚未返回 API Key；请在官方页面点击获取/复制 Key 后重试");
        return matcher.group();
    }

    static JSONArray officialShelf(String account, String apiKey, SyncProgress progress) throws Exception {
        if (apiKey == null || !apiKey.matches("wrk-[A-Za-z0-9_-]{16,256}")) {
            throw new IOException("请先扫码授权并获取微信读书 API Key");
        }
        JSONObject shelf = gateway(apiKey, "/shelf/sync");
        JSONArray records = shelf.optJSONArray("books");
        if (records == null) throw new IOException("官方 API 返回的书架格式无效");
        JSONArray result = new JSONArray();
        for (int i = 0; i < records.length(); i++) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("同步已取消");
            JSONObject record = records.optJSONObject(i);
            if (record == null) continue;
            String id = record.optString("bookId");
            if (id.isEmpty()) continue;
            String link = record.optString("readerLink");
            if (!isOfficialPage(Uri.parse(link)) || Uri.parse(link).getPath() == null
                    || !Uri.parse(link).getPath().startsWith(READER)) link = readerUrl(id);
            JSONObject book = Data.object("title", record.optString("title", id),
                    "author", Data.value(record, "author"), "url", link,
                    "finished", record.optInt("finishReading") == 1,
                    "progress", -1, "chapter", "", "offset", -1);
            progress.update(i, records.length(), book.optString("title"));
            try {
                JSONObject position = gateway(apiKey, "/book/getprogress", "bookId", id);
                JSONObject details = position.optJSONObject("book");
                if (details != null) {
                    int percent = details.optInt("progress", -1);
                    if (percent >= 0 && percent <= 100) book.put("progress", percent);
                    book.put("chapter", Data.value(details, "chapterUid"));
                    book.put("offset", details.optInt("chapterOffset", -1));
                    if (percent == 100) book.put("finished", true);
                }
            } catch (Exception unavailable) {
                // Keep the shelf entry even if the separate progress call is temporarily unavailable.
            }
            result.put(book);
            progress.update(i + 1, records.length(), book.optString("title"));
        }
        if (account.isEmpty() || !account.equals(accountId())) throw new LoginRequired();
        return result;
    }

    static JSONArray officialDirectory(String apiKey, String bookId) throws Exception {
        if (bookId == null || !bookId.matches("[A-Za-z0-9_\\-]{1,120}")) {
            throw new IOException("微信读书书籍编号无效");
        }
        JSONObject response = gateway(apiKey, "/book/chapterinfo", "bookId", bookId);
        JSONArray rows = response.optJSONArray("chapters");
        if (rows == null || rows.length() == 0) throw new IOException("微信读书官方 API 未返回章节目录");
        String bookUrl = readerUrl(bookId);
        String bookHash = Uri.parse(bookUrl).getLastPathSegment();
        JSONArray directory = new JSONArray();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject chapter = rows.optJSONObject(i);
            if (chapter == null) continue;
            String chapterId = Data.value(chapter, "chapterUid");
            if (!chapterId.matches("[0-9]{1,18}")) continue;
            directory.put(Data.object("id", chapterId, "title",
                    chapter.optString("title", "章节 " + (i + 1)),
                    "order", chapter.optInt("chapterIdx", i + 1),
                    "url", ORIGIN + READER + bookHash + "k" + encodedId(chapterId)));
        }
        if (directory.length() == 0) throw new IOException("微信读书目录中没有有效章节");
        return directory;
    }

    private static JSONObject gateway(String apiKey, String apiName, String... fields) throws Exception {
        JSONObject payload = new JSONObject().put("api_name", apiName).put("skill_version", SKILL_VERSION);
        for (int i = 0; i + 1 < fields.length; i += 2) payload.put(fields[i], fields[i + 1]);
        Web.Response response = Web.request(AGENT, null, ORIGIN, payload, apiKey);
        JSONObject result = Web.json(Web.success(response));
        int error = result.optInt("errcode", 0);
        if (error != 0) throw new IOException("微信读书官方 API 请求失败（" + error + "）"
                + (result.optString("errmsg").isEmpty() ? "" : "：" + result.optString("errmsg")));
        JSONObject data = result.optJSONObject("data");
        return data == null ? result : data;
    }

    private static Web.Response request(URI url, String account, String userAgent, String referer) throws IOException {
        if (account.isEmpty() || !account.equals(accountId())) throw new LoginRequired();
        // Use the same first-party session as the webpage, without copying cookies into preferences.
        CookieManager browserCookies = CookieManager.getInstance();
        java.net.CookieManager session = new java.net.CookieManager() {
            @Override public Map<String, List<String>> get(URI uri, Map<String, List<String>> headers) throws IOException {
                String cookies = browserCookies.getCookie(uri.toString());
                if (!account.equals(accountId(cookies))) throw new LoginRequired();
                return Collections.singletonMap("Cookie", Collections.singletonList(cookies));
            }

            @Override public void put(URI uri, Map<String, List<String>> headers) {
                if (!account.equals(accountId())) return;
                headers.forEach((name, values) -> {
                    if ("Set-Cookie".equalsIgnoreCase(name)) {
                        for (String value : values) browserCookies.setCookie(uri.toString(), value);
                    }
                });
            }
        };
        Web.Response response = Web.request(url, session, referer, null, "", 10_000, 12_000, userAgent);
        if (response.status == 401 || response.status == 403 || !account.equals(accountId())) {
            throw new LoginRequired();
        }
        return response;
    }

    private static JSONObject requestJson(URI url, String account, String userAgent, String referer) throws Exception {
        JSONObject result = Web.json(Web.success(request(url, account, userAgent, referer)));
        int error = result.optInt("errCode", 0);
        if (error == -2010 || error == -2012 || error == -2013) throw new LoginRequired();
        if (error != 0) throw new IOException("微信读书数据暂不可用（" + error + "）");
        return result;
    }

    static boolean isChapterPage(String url) {
        if (url == null) return false;
        Uri page = Uri.parse(url);
        return isOfficialPage(page) && page.getPath() != null
                && page.getPath().matches("/web/reader/[0-9a-fg]+k[0-9a-fg]+");
    }

    static boolean isNativeBook(String id) {
        return id.startsWith(NATIVE_PREFIX);
    }

    static String nativeBookId(String account, String url) {
        Uri uri = Uri.parse(url);
        String path = uri.getPath();
        if (!account.matches("[1-9][0-9]*") || !isOfficialPage(uri) || path == null
                || !path.matches(READER + "[0-9a-fg]+(k[0-9a-fg]+)?")) return "";
        return NATIVE_PREFIX + account + ":" + path.substring(READER.length()).split("k")[0];
    }

    private static String[] nativeBookParts(String id) throws LoginRequired {
        String[] parts = id.substring(NATIVE_PREFIX.length()).split(":", -1);
        if (parts.length != 2 || !parts[0].equals(accountId()) || !parts[1].matches("[0-9a-fg]+")) {
            throw new LoginRequired();
        }
        return parts;
    }

    static JSONArray cachedDirectory(Library library, String id) throws Exception {
        String[] parts = nativeBookParts(id);
        JSONArray rows = library.weReadChapters(parts[0], READER + parts[1]);
        java.util.ArrayList<JSONObject> ordered = new java.util.ArrayList<>();
        for (int i = 0; i < rows.length(); i++) ordered.add(rows.getJSONObject(i));
        ordered.sort(java.util.Comparator.comparingInt(row -> row.optInt("order")));
        return new JSONArray(ordered);
    }

    static JSONObject cachedBody(Library library, String id, JSONObject chapter) throws Exception {
        String[] parts = nativeBookParts(id);
        JSONObject cached = library.object("weread-chapter-text", parts[0],
                READER + parts[1] + "k" + chapter.getString("id"));
        if (cached == null) throw new IOException("这个章节尚无可阅读的正文缓存");
        return cached.put("title", chapter.getString("title"));
    }

    static int cacheChapterText(Library library, String account, String chapterUrl, JSONArray paragraphs,
                                String title, int order) throws Exception {
        if (account.isEmpty() || !account.equals(accountId())) throw new LoginRequired();
        if (!isChapterPage(chapterUrl)) throw new IOException("请先从网页目录打开一个具体章节");
        String key = URI.create(chapterUrl).getPath();
        if (paragraphs.length() > 0) {
            JSONObject snapshot = Data.object("paragraphs", paragraphs, "revision", Data.revision(paragraphs),
                    "savedAt", System.currentTimeMillis(), "title", title, "order", order);
            library.put("weread-chapter-text", account, key, snapshot.toString());
        }
        JSONObject cached = library.object("weread-chapter-text", account, key);
        return cached == null ? 0 : cached.getJSONArray("paragraphs").length();
    }

    static JSONObject cacheChapterReviews(Library library, String account, String chapterUrl, String userAgent)
            throws Exception {
        if (!isChapterPage(chapterUrl)) throw new IOException("请先从网页目录打开一个具体章节");
        URI chapterUri = URI.create(chapterUrl);
        String cacheKey = chapterUri.getPath();
        try {
            String html = Web.success(request(chapterUri, account, userAgent, SHELF));
            java.util.regex.Matcher state = java.util.regex.Pattern
                    .compile("window\\.__INITIAL_STATE__\\s*=\\s*").matcher(html);
            if (!state.find()) throw new IOException("微信读书未返回当前章节信息");
            JSONObject metadata = (JSONObject) new JSONTokener(html.substring(state.end())).nextValue();
            JSONObject reader = metadata.getJSONObject("reader");
            String bookId = Data.value(reader, "bookId");
            String chapterId = Data.value(reader.getJSONObject("currentChapter"), "chapterUid");
            if (!bookId.matches("[A-Za-z0-9_\\-]{1,120}") || !chapterId.matches("[0-9]{1,18}")
                    || !cacheKey.equals("/web/reader/" + encodedId(bookId) + "k" + encodedId(chapterId))) {
                throw new IOException("微信读书返回的章节与当前页面不一致");
            }
            URI url = URI.create(ORIGIN + "/web/review/list?bookId=" + bookId
                    + "&chapterUid=" + chapterId + "&listType=8&count=20");
            JSONObject result = requestJson(url, account, userAgent, chapterUrl);
            JSONArray reviews = chapterReviews(result);
            JSONObject snapshot = Data.object("reviews", reviews, "savedAt", System.currentTimeMillis());
            library.put("weread-chapter-reviews", account, cacheKey, snapshot.toString());
            return library.object("weread-chapter-reviews", account, cacheKey);
        } catch (Exception error) {
            if (!account.isEmpty() && account.equals(accountId())) {
                JSONObject cached = library.object("weread-chapter-reviews", account, cacheKey);
                if (cached != null) return cached.put("cached", true);
            }
            throw error;
        }
    }

    static JSONArray chapterReviews(JSONObject result) throws Exception {
        JSONArray reviews = result.optJSONArray("reviews");
        if (reviews == null) throw new IOException("微信读书未返回章评数据，无法确认是空章节还是访问受限");
        JSONArray records = new JSONArray();
        for (int i = 0; i < reviews.length(); i++) {
            JSONObject review = reviews.getJSONObject(i);
            JSONObject nested = review.optJSONObject("review");
            if (nested != null) review = nested;
            String content = Data.value(review, "content").trim();
            if (content.isEmpty()) continue;
            JSONObject author = review.optJSONObject("author");
            records.put(Data.object("text", content, "author", author == null ? "" : Data.value(author, "name")));
        }
        if (reviews.length() > 0 && records.length() == 0) throw new IOException("未识别到可缓存的文字章评");
        return records;
    }

    static JSONArray books(JSONObject result) throws Exception {
        JSONArray records = result.getJSONArray("books");
        JSONArray positions = result.optJSONArray("bookProgress");
        Map<String, JSONObject> byBook = new HashMap<>();
        if (positions != null) {
            for (int i = 0; i < positions.length(); i++) {
                JSONObject position = positions.getJSONObject(i);
                byBook.put(Data.value(position, "bookId"), position);
            }
        }
        Set<String> seen = new HashSet<>();
        JSONArray books = new JSONArray();
        for (int i = 0; i < records.length(); i++) {
            JSONObject record = records.getJSONObject(i);
            JSONObject info = record.optJSONObject("bookInfo");
            if (info == null) info = record;
            String id = record.optString("bookId", info.optString("bookId"));
            if (id.isEmpty() || !seen.add(id)) continue;
            JSONObject position = byBook.get(id);
            String link = info.optString("readerLink", record.optString("readerLink"));
            Uri uri = Uri.parse(link);
            if (!isOfficialPage(uri) || !uri.getPath().startsWith("/web/reader/")) link = readerUrl(id);
            JSONObject book = Data.object("title", info.optString("title", id),
                    "author", Data.value(info, "author"), "url", link,
                    "finished", record.optInt("finishReading", info.optInt("finishReading")) == 1);
            if (position != null) {
                int percent = position.optInt("progress", -1);
                if (percent >= 0 && percent <= 100) book.put("progress", percent);
                book.put("chapter", Data.value(position, "chapterUid"));
                book.put("offset", position.optInt("chapterOffset", -1));
            }
            books.put(book);
        }
        return books;
    }

    private static String readerUrl(String id) {
        if (!id.matches("[A-Za-z0-9_\\-]{1,120}")) return SHELF;
        return ORIGIN + "/web/reader/" + encodedId(id);
    }

    private static String encodedId(String id) {
        String hash = md5(id);
        boolean numeric = id.matches("[0-9]+");
        StringBuilder encoded = new StringBuilder(hash.substring(0, 3))
                .append(numeric ? "32" : "42").append(hash.substring(30));
        if (numeric) {
            for (int start = 0; start < id.length(); start += 9) {
                String chunk = Integer.toHexString(Integer.parseInt(id.substring(start, Math.min(start + 9, id.length()))));
                if (start > 0) encoded.append('g');
                encoded.append('0').append(Integer.toHexString(chunk.length())).append(chunk);
            }
        } else {
            encoded.append(String.format(java.util.Locale.ROOT, "%02x", id.length() * 2));
            for (int i = 0; i < id.length(); i++) encoded.append(Integer.toHexString(id.charAt(i)));
        }
        if (encoded.length() < 20) encoded.append(hash, 0, 20 - encoded.length());
        return encoded + md5(encoded.toString()).substring(0, 3);
    }

    private static String md5(String text) {
        try {
            byte[] hash = MessageDigest.getInstance("MD5").digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte value : hash) hex.append(Integer.toHexString((value & 255) | 256).substring(1));
            return hex.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
