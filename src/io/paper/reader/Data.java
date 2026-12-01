package io.paper.reader;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

final class Data {
    static JSONObject object(Object... pairs) throws JSONException {
        JSONObject result = new JSONObject();
        for (int i = 0; i < pairs.length; i += 2) {
            result.put((String) pairs[i], pairs[i + 1]);
        }
        return result;
    }

    static String value(JSONObject object, String key) {
        return object.isNull(key) ? "" : object.optString(key);
    }

    static String numericId(JSONObject row, String field) throws JSONException {
        String id = row.getString(field);
        if (!id.matches("[0-9]{1,24}")) throw new JSONException("番茄返回的标识无效：" + field);
        return id;
    }

    static String revision(JSONArray paragraphs) throws JSONException {
        try {
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            for (int i = 0; i < paragraphs.length(); i++) {
                String text = paragraphs.getString(i);
                if (text.indexOf('\0') >= 0) throw new JSONException("正文含无效字符");
                hash.update(text.getBytes(StandardCharsets.UTF_8));
                hash.update((byte) 0);
            }
            StringBuilder hex = new StringBuilder();
            for (byte b : hash.digest()) {
                hex.append(Character.forDigit((b >>> 4) & 15, 16));
                hex.append(Character.forDigit(b & 15, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
