package io.paper.reader;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.text.Html;
import android.util.Base64;
import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;
import java.io.IOException;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.HttpCookie;
import java.net.URI;
import java.net.URLEncoder;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class Fanqie {
    static final String APP_ONLY = "番茄网页版未开放本章正文";
    static final String PAY_REQUIRED = "番茄提示本章需解锁";
    private static final URI ORIGIN = URI.create("https://fanqienovel.com");
    private static final String LOGIN = ORIGIN + "/main/writer/login";
    private static final String PROGRESS = "/api/reader/book/progress";
    private static final String PASSPORT = "passport_jssdk_version=3.0.16&passport_jssdk_type=normal"
            + "&aid=2503&language=zh&account_sdk_source=web";
    private static final Pattern PARAGRAPH = Pattern.compile("<p\\b[^>]*>(.*?)</p\\s*>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern IMAGE = Pattern.compile("<img\\b[^>]*>(?:\\s*</img\\s*>)?", Pattern.CASE_INSENSITIVE);
    private static final Pattern PRIVATE_USE = Pattern.compile("[\\uE000-\\uF8FF]");
    private static final Pattern FONT = Pattern.compile("font-family:\\s*['\"]?DNMrHsV173Pd4pgy(?:['\";}]|\\s)");
    // Website font character facts; attribution in assets/THIRD_PARTY_NOTICES.txt.
    private static final String GLYPHS =
            "D在主特家军然表场4要只v和□6别还g现儿岁□□此象月3出战工相o男直失世F都平文什VO将真T那当□会立些u是十张学气大爱两命全"
            + "后东性通被1它乐接而感车山公了常以何可话先pi叫轻M士w着变尔快l个说少色里安花远7难师放t报认面道S□克地度I好机U民写把万同"
            + "水新没书电吃像斯5为y白几日教看但第加候作上拉住有法r事应位利你声身国问马女他Y比父xAHNsX边美对所金活回意到z从j知又内因"
            + "点Q三定8Rb正或夫向德听更□得告并本q过记L让打f人就者去原满体做经K走如孩cG给使物□最笑部□员等受k行一条果动光门头见往自"
            + "解成处天能于名其发总母的死手入路进心来h时力多开已许d至由很界n小与Z想代么分生口再妈望次西风种带J□实情才这□E我神格长觉间年"
            + "眼无不亲关结0友信下却重己老2音字m呢明之前高PB目太e9起稜她也W用方子英每理便四数期中C外样a海们任";

    static final class ChapterUnavailable extends IOException {
        ChapterUnavailable(String message) {
            super(message);
        }
    }

    static final class LoginRequired extends IOException {
        LoginRequired(String message) {
            super(message);
        }
    }

    static final class Login {
        final CookieManager cookies;
        final String token;
        final long expiresAt;
        final Bitmap qr;

        Login(CookieManager cookies, String token, long expiresAt, Bitmap qr) {
            this.cookies = cookies;
            this.token = token;
            this.expiresAt = expiresAt;
            this.qr = qr;
        }
    }

    private long nextRequest;

    private synchronized void pace() throws InterruptedException {
        long now = android.os.SystemClock.elapsedRealtime();
        if (nextRequest > now) Thread.sleep(nextRequest - now);
        nextRequest = android.os.SystemClock.elapsedRealtime() + 500;
    }

    private Web.Response request(String path, CookieManager cookies, JSONObject payload) throws Exception {
        URI uri = ORIGIN.resolve(path);
        if (!"https".equals(uri.getScheme()) || !ORIGIN.getHost().equals(uri.getHost())
                || uri.getUserInfo() != null || (uri.getPort() != -1 && uri.getPort() != 443)) {
            throw new IOException("番茄接口跳转到其他站点");
        }
        pace();
        return Web.request(uri, cookies, LOGIN, payload);
    }

    private Object data(String path, CookieManager cookies, JSONObject payload) throws Exception {
        return responseData(request(path, cookies, payload));
    }

    private Object responseData(Web.Response response) throws Exception {
        JSONObject json = Web.json(Web.success(response));
        int code = json.optInt("code", Integer.MIN_VALUE);
        if (code != 0 && (code == -1 || code == 101108 || json.optString("message").contains("登录"))) {
            throw new LoginRequired("请重新扫码连接番茄");
        }
        if (code != 0) throw new IOException("番茄接口未成功（" + code + "）");
        return json.get("data");
    }

    Login startLogin() throws Exception {
        CookieManager jar = new CookieManager(null, CookiePolicy.ACCEPT_ORIGINAL_SERVER);
        Web.success(request(LOGIN, jar, null));
        String path = "/passport/web/get_qrcode/?" + PASSPORT + "&need_logo=true&next=" + URLEncoder.encode(LOGIN, "UTF-8");
        JSONObject result = Web.json(Web.success(request(path, jar, null)));
        if (!"success".equals(result.optString("message"))) throw new IOException("暂时无法获取番茄登录二维码");
        JSONObject data = result.getJSONObject("data");
        byte[] bytes = Base64.decode(data.getString("qrcode"), Base64.DEFAULT);
        Bitmap qr = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
        if (qr == null) throw new IOException("番茄返回了无效二维码");
        long now = System.currentTimeMillis();
        long expiry = data.optLong("expire_time") * 1000L;
        if (expiry <= now) expiry = now + 300_000;
        return new Login(jar, data.getString("token"), Math.min(expiry, now + 300_000), qr);
    }

    String poll(Login login) throws Exception {
        if (System.currentTimeMillis() >= login.expiresAt) return "expired";
        if (!hasSession(login.cookies)) {
            String path = "/passport/web/check_qrconnect/?" + PASSPORT + "&next=%2F&token="
                    + URLEncoder.encode(login.token, "UTF-8");
            Web.Response response = request(path, login.cookies, null);
            JSONObject json = response.body.isEmpty() ? null : Web.json(response.body);
            JSONObject data = json == null ? null : json.optJSONObject("data");
            String status = data == null ? "" : data.optString("status");
            String redirect = response.location != null ? response.location : data == null ? "" : data.optString("redirect_url");
            for (int i = 0; i < 5 && redirect != null && !redirect.isEmpty() && !hasSession(login.cookies); i++) {
                redirect = request(redirect, login.cookies, null).location;
            }
            if (!hasSession(login.cookies)) {
                if (response.status >= 400) Web.success(response);
                return status;
            }
        }
        if (!(data(PROGRESS, login.cookies, null) instanceof JSONArray)) {
            throw new IOException("番茄阅读进度格式有变化");
        }
        return "connected";
    }

    private static boolean hasSession(CookieManager jar) {
        return jar.getCookieStore().getCookies().stream().anyMatch(c -> c.getName().equals("sessionid") && !c.hasExpired() && !c.getValue().isEmpty());
    }

    String serialize(Login login) throws Exception {
        JSONArray data = new JSONArray();
        for (HttpCookie c : login.cookies.getCookieStore().getCookies()) {
            if (!c.hasExpired()) {
                long expires = c.getMaxAge() < 0 ? -1 : System.currentTimeMillis() / 1000 + c.getMaxAge();
                data.put(Data.object("name", c.getName(), "value", c.getValue(),
                        "path", c.getPath(), "expires", expires));
            }
        }
        return data.toString();
    }

    private CookieManager restore(String serialized) throws Exception {
        CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ORIGINAL_SERVER);
        JSONArray rows = new JSONArray(serialized);
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            long expiry = row.getLong("expires");
            long remaining = expiry - System.currentTimeMillis() / 1000;
            if (expiry >= 0 && remaining <= 0) continue;
            HttpCookie c = new HttpCookie(row.getString("name"), row.getString("value"));
            c.setVersion(0);
            c.setDomain(ORIGIN.getHost());
            c.setPath(row.optString("path", "/"));
            c.setSecure(true);
            c.setMaxAge(expiry < 0 ? -1 : remaining);
            cookies.getCookieStore().add(ORIGIN, c);
        }
        if (!hasSession(cookies)) throw new LoginRequired("番茄登录已失效，请重新扫码");
        return cookies;
    }

    JSONArray shelf(String session) throws Exception {
        CookieManager cookies = restore(session);
        if (!hasSession(cookies)) throw new IOException("请扫码连接番茄");
        JSONArray progress = (JSONArray) data(PROGRESS, cookies, null);
        Map<String, JSONObject> positions = byId(progress);
        Object shelf = data("/reading/bookapi/bookshelf/info/v:version/?aid=1967&iid=0&version_code=57700&update_version_code=57700", cookies, null);
        if (shelf instanceof JSONObject) {
            JSONObject object = (JSONObject) shelf;
            shelf = object.has("book_shelf_info") ? object.get("book_shelf_info") : object.get("bookShelfInfo");
        }
        JSONArray books = new JSONArray();
        Map<String, JSONObject> records = byId((JSONArray) shelf);
        // Keep progress-only records accessible even if the book was removed from the cloud shelf.
        Map<String, JSONObject> all = new LinkedHashMap<>(records);
        for (Map.Entry<String, JSONObject> entry : positions.entrySet()) all.putIfAbsent(entry.getKey(), entry.getValue());
        String[] ids = all.keySet().toArray(new String[0]);
        for (int start = 0; start < ids.length; start += 20) {
            int end = Math.min(ids.length, start + 20);
            JSONArray batch = new JSONArray();
            for (int i = start; i < end; i++) {
                JSONObject position = positions.get(ids[i]);
                String chapter = position == null || position.isNull("item_id") ? "0" : Data.numericId(position, "item_id");
                batch.put(Data.object("book_id", ids[i], "item_id", chapter));
            }
            JSONObject details = (JSONObject) data("/api/bookshelf/multidetail", cookies, Data.object("books", batch));
            Map<String, JSONObject> names = byId(details.getJSONArray("detail_list"));
            for (int i = start; i < end; i++) {
                String id = ids[i];
                JSONObject detail = names.getOrDefault(id, new JSONObject());
                JSONObject position = positions.getOrDefault(id, new JSONObject());
                String item = Data.value(position, "item_id");
                if ("0".equals(item)) item = "";
                int creationStatus = detail.optInt("creation_status", Integer.MIN_VALUE);
                String updateStatus = creationStatus == 0 ? "已完结"
                        : creationStatus == 1 ? "更新中" : creationStatus == 4 ? "已断更" : "";
                books.put(Data.object("id", id, "title", detail.optString("book_name", "番茄作品 " + id),
                        "author", Data.value(detail, "author"), "cloudChapter", item,
                        "cloudTitle", item.isEmpty() ? "" : Data.value(detail, "title"),
                        "cloudOffset", position.optInt("read_progress", 0),
                        "updateStatus", updateStatus,
                        "cloudOnly", !records.containsKey(id)));
            }
        }
        return books;
    }

    JSONObject readingProgress(String session, String book) throws Exception {
        CookieManager cookies = restore(session);
        pace();
        JSONArray progress = (JSONArray) responseData(Web.request(ORIGIN.resolve(PROGRESS), cookies, LOGIN,
                null, "", 2_000, 2_000));
        JSONObject row = byId(progress).get(book);
        return row == null ? new JSONObject() : Data.object("chapter", Data.value(row, "item_id"),
                "offset", Math.max(0, row.optInt("read_progress")));
    }

    boolean valid(String session) throws Exception {
        CookieManager cookies = restore(session);
        return data(PROGRESS, cookies, null) instanceof JSONArray;
    }

    void updateProgress(String session, JSONObject row) throws Exception {
        CookieManager cookies = restore(session);
        data("/api/reader/book/update_progress", cookies, Data.object(
                "book_id", Data.value(row, "book_id"),
                "item_id", Data.value(row, "item_id"),
                "read_progress", row.optInt("read_progress"),
                "index", row.optInt("index"),
                "read_timestamp", String.valueOf(System.currentTimeMillis() / 1000),
                "genre_type", 0));
    }

    private Map<String, JSONObject> byId(JSONArray rows) throws Exception {
        Map<String, JSONObject> indexed = new LinkedHashMap<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            indexed.put(Data.numericId(row, "book_id"), row);
        }
        return indexed;
    }

    JSONArray directory(String book) throws Exception {
        JSONObject data = (JSONObject) data("/api/reader/directory/detail?bookId=" + book, null, null);
        JSONArray volumes = data.getJSONArray("chapterListWithVolume");
        JSONArray result = new JSONArray();
        for (int v = 0; v < volumes.length(); v++) {
            JSONArray volume = volumes.getJSONArray(v);
            for (int c = 0; c < volume.length(); c++) {
                JSONObject chapter = volume.getJSONObject(c);
                result.put(Data.object("id", Data.numericId(chapter, "itemId"),
                        "title", chapter.getString("title"), "order", chapter.optInt("realChapterOrder", result.length() + 1),
                        "webRestriction", restriction(chapter)));
            }
        }
        if (result.length() == 0) throw new IOException("番茄官网未返回可用章节");
        return result;
    }

    JSONObject chapter(String book, String chapter) throws Exception {
        return webChapter(book, chapter, null);
    }

    JSONObject signedInChapter(String book, String chapter, String session, ChapterUnavailable publicError)
            throws Exception {
        CookieManager cookies = restore(session);
        if (!hasSession(cookies)) throw publicError;
        return webChapter(book, chapter, cookies);
    }

    static String chapterLink(String chapter) {
        return ORIGIN + "/reader/" + chapter;
    }

    private JSONObject webChapter(String book, String chapter, CookieManager cookies) throws Exception {
        Web.Response response = request(chapterLink(chapter), cookies, null);
        switch (response.status) {
            case 401: throw new ChapterUnavailable("番茄网页要求登录才能读取本章");
            case 403:
            case 404: throw new ChapterUnavailable("番茄网页未开放本章正文");
            default: break;
        }
        String html = Web.success(response);
        String marker = "window.__INITIAL_STATE__=";
        int start = html.indexOf(marker);
        if (start < 0) throw new IOException("官网未返回章节，可能需要在番茄 App 中打开");
        JSONObject state = (JSONObject) new JSONTokener(html.substring(start + marker.length())).nextValue();
        JSONObject row = state.getJSONObject("reader").getJSONObject("chapterData");
        if (!book.equals(Data.numericId(row, "bookId")) || !chapter.equals(Data.numericId(row, "itemId"))) {
            throw new IOException("番茄返回的章节与请求不一致");
        }
        String restriction = restriction(row);
        if (!restriction.isEmpty()) throw new ChapterUnavailable(restriction);
        JSONObject common = state.optJSONObject("common");
        boolean known = common != null && FONT.matcher(common.optString("css")).find();
        Matcher tags = PARAGRAPH.matcher(row.getString("content"));
        JSONArray paragraphs = new JSONArray();
        while (tags.find()) {
            String source = IMAGE.matcher(tags.group(1)).replaceAll("");
            String text = Html.fromHtml(source, Html.FROM_HTML_MODE_LEGACY).toString().trim();
            if (text.isEmpty()) continue;
            if (PRIVATE_USE.matcher(text).find()) text = convert(text, known);
            paragraphs.put(text);
        }
        if (paragraphs.length() == 0) throw new IOException("番茄官网未返回可显示的文本正文");
        return Data.object("title", row.getString("title"), "bookTitle", Data.value(row, "bookName"),
                "author", Data.value(row, "author"), "paragraphs", paragraphs, "revision", Data.revision(paragraphs));
    }

    static String restriction(JSONObject chapter) {
        if (chapter.optInt("needPay") != 0 || chapter.optBoolean("needPay")) return PAY_REQUIRED;
        if (chapter.optBoolean("isChapterLock") || chapter.optInt("isChapterLock") == 1) return APP_ONLY;
        return "";
    }

    private static String convert(String text, boolean known) throws IOException {
        if (!known) throw new IOException("番茄网页正文字体已变化");
        StringBuilder decoded = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char letter = text.charAt(i);
            if (letter >= '\uE000' && letter <= '\uF8FF') {
                int index = letter - 0xE3E8;
                if (index < 0 || index >= GLYPHS.length() || GLYPHS.charAt(index) == '□') {
                    throw new IOException("番茄网页正文含未识别字符");
                }
                letter = GLYPHS.charAt(index);
            }
            decoded.append(letter);
        }
        return decoded.toString();
    }
}
