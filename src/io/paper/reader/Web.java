package io.paper.reader;

import org.json.JSONException;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.CookieManager;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class Web {
    private static final int MAX_BYTES = 4_000_000;
    private static final Pattern JSON_TOKEN = Pattern.compile("\"(?:\\\\.|[^\"\\\\]++)*+\"|(-?\\d+(?:\\.\\d+)?(?:[eE][+-]?\\d+)?)");
    private static final Pattern BIG_INTEGER = Pattern.compile("-?\\d{16,}");

    static JSONObject json(String body) throws JSONException {
        Matcher tokens = JSON_TOKEN.matcher(body);
        StringBuffer result = new StringBuffer();
        while (tokens.find()) {
            String number = tokens.group(1);
            if (number != null && BIG_INTEGER.matcher(number).matches()) {
                tokens.appendReplacement(result, "\"" + number + "\"");
            }
        }
        tokens.appendTail(result);
        return new JSONObject(result.toString());
    }

    static String read(InputStream input) throws IOException {
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        for (int count; (count = input.read(buffer)) != -1; ) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("请求已取消");
            if (result.size() + count > MAX_BYTES) throw new IOException("响应超过大小限制");
            result.write(buffer, 0, count);
        }
        return result.toString(StandardCharsets.UTF_8.name());
    }

    static final class Response {
        final int status;
        final String location, body;

        Response(int status, String location, String body) {
            this.status = status;
            this.location = location;
            this.body = body;
        }
    }

    static Response request(URI uri, CookieManager cookies, String referer, JSONObject payload)
            throws IOException {
        return request(uri, cookies, referer, payload, "");
    }

    static Response request(URI uri, CookieManager cookies, String referer, JSONObject payload, String token)
            throws IOException {
        return request(uri, cookies, referer, payload, token, 10_000, 12_000);
    }

    static Response request(URI uri, CookieManager cookies, String referer, JSONObject payload, String token,
                            int connectTimeout, int readTimeout) throws IOException {
        return request(uri, cookies, referer, payload, token, connectTimeout, readTimeout, "Mozilla/5.0");
    }

    static Response request(URI uri, CookieManager cookies, String referer, JSONObject payload, String token,
                            int connectTimeout, int readTimeout, String userAgent) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) uri.toURL().openConnection();
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setConnectTimeout(connectTimeout);
            connection.setReadTimeout(readTimeout);
            connection.setRequestProperty("User-Agent", userAgent);
            connection.setRequestProperty("Accept", "application/json,text/html");
            if (!token.isEmpty()) connection.setRequestProperty("Authorization", "Bearer " + token);
            if (referer != null) connection.setRequestProperty("Referer", referer);
            if (cookies != null) {
                for (Map.Entry<String, List<String>> header : cookies.get(uri, Collections.emptyMap()).entrySet()) {
                    if (!header.getValue().isEmpty()) connection.setRequestProperty(header.getKey(), String.join("; ", header.getValue()));
                }
                cookies.getCookieStore().get(uri).stream()
                        .filter(c -> c.getName().equals("passport_csrf_token"))
                        .findFirst().ifPresent(c -> connection.setRequestProperty("x-tt-passport-csrf-token", c.getValue()));
            }
            if (payload != null) {
                connection.setRequestMethod("POST");
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                byte[] bytes = payload.toString().getBytes(StandardCharsets.UTF_8);
                connection.setFixedLengthStreamingMode(bytes.length);
                try (java.io.OutputStream output = connection.getOutputStream()) {
                    output.write(bytes);
                }
            }
            int status = connection.getResponseCode();
            if (cookies != null) cookies.put(uri, connection.getHeaderFields());
            if (status == 429) throw new IOException("接口限流，请稍后再试");
            String location = connection.getHeaderField("Location");
            if (status < 200 || status >= 300) return new Response(status, location, "");
            try (InputStream input = connection.getInputStream()) {
                return new Response(status, location, read(input));
            }
        } finally {
            connection.disconnect();
        }
    }

    static String success(Response response) throws IOException {
        if (response.status == 401 || response.status == 403) throw new IOException("登录已失效或内容无权访问");
        if (response.status < 200 || response.status >= 300) throw new IOException("接口返回 HTTP " + response.status);
        return response.body;
    }
}
