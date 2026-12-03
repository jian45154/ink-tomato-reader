package io.paper.reader;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

final class BuiltInText {
    static final class TemporaryFailure extends IOException {
        TemporaryFailure(String message) { super(message); }
        TemporaryFailure(String message, Throwable cause) { super(message, cause); }
    }
    static final class RateLimitFailure extends IOException {
        RateLimitFailure(String message) { super(message); }
    }
    private static BuiltInText instance;
    private final Context context;
    private final ExecutorService runtime = Executors.newSingleThreadExecutor();
    private final SharedPreferences profile;
    private final SecureRandom random = new SecureRandom();
    private final Bridge bridge = new Bridge();
    private long engine;
    private String reply;

    private BuiltInText(Context context) {
        this.context = context;
        profile = context.getSharedPreferences("fanqie-full-text", Context.MODE_PRIVATE);
    }

    static synchronized BuiltInText shared(Context context) {
        if (instance == null) instance = new BuiltInText(context.getApplicationContext());
        return instance;
    }

    private void start() throws IOException {
        if (engine != 0) return;
        try {
            System.loadLibrary("paper_text");
        } catch (LinkageError unavailable) {
            throw new IOException("设备无法运行内置完整正文源", unavailable);
        }
        try (InputStream input = context.getAssets().open("full-text.js")) {
            byte[] script = Web.read(input).getBytes(StandardCharsets.UTF_8);
            long handle = create();
            if (handle == 0) throw new IOException("内置正文源无法启动");
            if (!evaluate(handle, script, bridge)) {
                destroy(handle);
                throw new IOException("内置正文源无法加载");
            }
            engine = handle;
        }
    }

    JSONObject chapter(String book, String chapter) throws Exception {
        JSONObject result = invoke("paperReadChapter", book, chapter);
        JSONObject body = FullTextSource.decode(result, book, chapter);
        JSONArray anchors = result.getJSONArray("paragraphIds");
        if (anchors.length() == body.getJSONArray("paragraphs").length()) body.put("fanqieParagraphIds", anchors);
        return body;
    }

    JSONObject commentCounts(String chapter) throws Exception {
        return invoke("paperCommentCounts", chapter);
    }

    JSONObject commentPage(String book, String chapter, int anchor, String version, String cursor,
                           String expectedText) throws Exception {
        return invoke("paperCommentPage", book, chapter, Integer.toString(anchor), version, cursor, expectedText);
    }

    JSONObject commentReplies(String book, String chapter, int anchor, String version, String commentId,
                              String cursor) throws Exception {
        return invoke("paperCommentReplies", book, chapter, version, Integer.toString(anchor), commentId, cursor);
    }

    JSONObject chapterComments(String book, String chapter, String cursor) throws Exception {
        return invoke("paperChapterComments", book, chapter, cursor);
    }

    private JSONObject invoke(String function, String... args) throws Exception {
        Future<JSONObject> job = runtime.submit(() -> {
            start();
            reply = null;
            JSONArray parameters = new JSONArray().put("reader");
            for (String arg : args) parameters.put(arg);
            String invocation = function + ".apply(null," + parameters + ");";
            if (!evaluate(engine, invocation.getBytes(StandardCharsets.UTF_8), bridge) || reply == null) {
                throw new IOException("番茄接口请求未完成");
            }
            JSONObject result = Web.json(reply);
            reply = null;
            if (result.optBoolean("rateLimited")) throw new RateLimitFailure(result.getString("error"));
            if (result.optBoolean("retryable")) throw new TemporaryFailure(result.getString("error"));
            if (result.has("error")) throw new IOException(result.getString("error"));
            return result;
        });
        try {
            return job.get(80, TimeUnit.SECONDS);
        } catch (TimeoutException timeout) {
            job.cancel(true);
            throw new TemporaryFailure("番茄接口连接超时，请重试", timeout);
        } catch (InterruptedException cancelled) {
            job.cancel(true);
            throw cancelled;
        } catch (ExecutionException failed) {
            if (failed.getCause() instanceof Exception) throw (Exception) failed.getCause();
            throw new IOException("番茄接口暂不可用", failed);
        }
    }

    private static native long create();
    private static native boolean evaluate(long handle, byte[] script, Bridge bridge);
    private static native void destroy(long handle);

    private static String encode(byte[] bytes) {
        return Base64.getEncoder().encodeToString(bytes);
    }

    private static byte[] decode(String text) {
        return Base64.getDecoder().decode(text);
    }

    final class Bridge {
        byte[] dispatch(String operation, byte[] arguments) throws Exception {
            JSONArray args = new JSONArray(new String(arguments, StandardCharsets.UTF_8));
            Object result;
            switch (operation) {
                case "random": result = random(args.getInt(0)); break;
                case "uuid": result = UUID.randomUUID().toString(); break;
                case "hash": result = hash(args.getString(0), args.getString(1)); break;
                case "aes":
                    result = aes(args.getString(0), args.getString(1), args.getString(2), args.getString(3),
                            args.getBoolean(4), args.getBoolean(5));
                    break;
                case "zip": result = zip(args.getString(0), args.getBoolean(1)); break;
                case "profile": result = profile.getString("guest", ""); break;
                case "saveProfile":
                    String payload = args.getString(0);
                    result = payload.length() <= 16_384 && profile.edit().putString("guest", payload).commit();
                    break;
                case "done":
                    reply = args.getString(1);
                    result = null;
                    break;
                case "request":
                    result = request(args.getString(0), args.getString(1), args.getString(2),
                            args.isNull(3) ? null : args.getString(3));
                    break;
                default: throw new IOException("未知的内置正文操作");
            }
            String json = result instanceof String ? JSONObject.quote((String) result) : String.valueOf(result);
            return json.getBytes(StandardCharsets.UTF_8);
        }

        private String random(int size) {
            if (size < 1 || size > 1024) return null;
            byte[] data = new byte[size];
            random.nextBytes(data);
            return encode(data);
        }

        private String hash(String algorithm, String text) {
            try {
                String digest;
                if ("md5".equals(algorithm)) digest = "MD5";
                else if ("sha512".equals(algorithm)) digest = "SHA-512";
                else return null;
                return encode(MessageDigest.getInstance(digest).digest(decode(text)));
            } catch (Exception invalid) { return null; }
        }

        private String aes(String algorithm, String key, String iv, String text,
                                                boolean decrypt, boolean padding) {
            if (!"aes-128-cbc".equals(algorithm) && !"aes-256-cbc".equals(algorithm)) return null;
            try {
                Cipher cipher = Cipher.getInstance(padding ? "AES/CBC/PKCS5Padding" : "AES/CBC/NoPadding");
                cipher.init(decrypt ? Cipher.DECRYPT_MODE : Cipher.ENCRYPT_MODE,
                        new SecretKeySpec(decode(key), "AES"), new IvParameterSpec(decode(iv)));
                return encode(cipher.doFinal(decode(text)));
            } catch (Exception invalid) { return null; }
        }

        private String zip(String text, boolean decompress) {
            try {
                byte[] data = decode(text);
                ByteArrayOutputStream output = new ByteArrayOutputStream();
                if (decompress) {
                    try (InputStream input = new GZIPInputStream(new ByteArrayInputStream(data))) {
                        byte[] buffer = new byte[8192];
                        for (int count; (count = input.read(buffer)) != -1; ) {
                            if (output.size() + count > 4_000_000) return null;
                            output.write(buffer, 0, count);
                        }
                    }
                } else {
                    try (GZIPOutputStream gzip = new GZIPOutputStream(output)) { gzip.write(data); }
                }
                return encode(output.toByteArray());
            } catch (Exception invalid) { return null; }
        }

        private String request(String address, String method, String rawHeaders, String body) {
            try {
                return upstream(URI.create(address), method, new JSONObject(rawHeaders), body).toString();
            } catch (IOException unavailable) {
                Log.w("PaperSource", "Upstream request: " + unavailable.getClass().getSimpleName());
                return "{\"error\":\"番茄网络请求失败\",\"retryable\":true}";
            } catch (Exception invalid) {
                Log.w("PaperSource", "Invalid upstream request: " + invalid.getClass().getSimpleName());
                return "{\"error\":\"番茄请求格式无效\"}";
            }
        }
    }

    private static JSONObject upstream(URI uri, String method, JSONObject headers, String body) throws Exception {
        String host = uri.getHost(), path = uri.getPath();
        boolean allowed = "log5-applog-lq.fqnovel.com".equals(host)
                && "/service/2/device_register/".equals(path) && "POST".equals(method);
        if ("api5-normal-sinfonlinea.fqnovel.com".equals(host)) {
            allowed = ("/reading/reader/full/v".equals(path) && "GET".equals(method))
                    || ("/reading/crypt/registerkey".equals(path) && "POST".equals(method))
                    || ("/reading/ugc/forum/desc/v1/".equals(path) && "GET".equals(method))
                    || (path.matches("/novel/commentapi/idea/list/[0-9]{1,24}/v1/") && "GET".equals(method))
                     || (path.matches("/novel/commentapi/comment/list/[0-9]{1,24}/v1/") && "POST".equals(method))
                     || (path.matches("/novel/commentapi/reply/list/[0-9]{1,32}/v1/") && "POST".equals(method))
                    || ("/novel/articleapi/feed/v1/".equals(path) && "POST".equals(method));
        }
        if (!allowed || !"https".equals(uri.getScheme()) || uri.getUserInfo() != null
                || (uri.getPort() != -1 && uri.getPort() != 443)) {
            throw new IllegalArgumentException("正文源目标无效");
        }
        HttpURLConnection connection = (HttpURLConnection) uri.toURL().openConnection();
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(12000);
            connection.setRequestMethod(method);
            for (Iterator<String> names = headers.keys(); names.hasNext(); ) {
                String name = names.next();
                if (!"Accept-Encoding".equalsIgnoreCase(name)) connection.setRequestProperty(name, headers.getString(name));
            }
            if ("POST".equals(method)) {
                byte[] data = decode(body);
                connection.setDoOutput(true);
                connection.setFixedLengthStreamingMode(data.length);
                try (OutputStream output = connection.getOutputStream()) { output.write(data); }
            }
            int status = connection.getResponseCode();
            JSONArray cookies = new JSONArray();
            for (Map.Entry<String, List<String>> header : connection.getHeaderFields().entrySet()) {
                if ("Set-Cookie".equalsIgnoreCase(header.getKey())) {
                    for (String cookie : header.getValue()) cookies.put(cookie);
                }
            }
            String text = "";
            if (status >= 200 && status < 300) {
                try (InputStream input = connection.getInputStream()) { text = Web.read(input); }
            }
            return Data.object("status", status, "text", text, "cookies", cookies);
        } finally {
            connection.disconnect();
        }
    }
}
