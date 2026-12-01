package io.paper.reader;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;
import java.net.URI;

final class FullTextSource {
    final String endpoint;
    private final String token;

    FullTextSource(String endpoint, String token) {
        this.endpoint = endpoint;
        this.token = token;
    }

    boolean configured() {
        return !endpoint.isEmpty();
    }

    String cacheKey() throws Exception {
        return endpoint + "|" + Data.revision(new JSONArray().put(token));
    }

    JSONObject chapter(String book, String chapter) throws Exception {
        if (!book.matches("[0-9]{1,24}") || !chapter.matches("[0-9]{1,24}")) {
            throw new IOException("正文源：作品或章节标识无效");
        }
        URI url = URI.create(endpoint + "?bookId=" + book + "&chapterId=" + chapter);
        Web.Response response = Web.request(url, null, null, null, token);
        if (response.status == 401 || response.status == 403) throw new IOException("正文源拒绝访问，请检查正文源令牌或阅读权限");
        if (response.status == 404) throw new Fanqie.ChapterUnavailable("所选正文源未提供本章");
        return decode(Web.json(Web.success(response)), book, chapter);
    }

    static JSONObject decode(JSONObject data, String book, String chapter) throws Exception {
        if (!book.equals(Data.value(data, "bookId")) || !chapter.equals(Data.value(data, "chapterId"))) {
            throw new IOException("正文源返回了其他作品或章节");
        }
        if (!Boolean.TRUE.equals(data.opt("complete"))) throw new IOException("正文源未确认返回完整章节");
        JSONArray supplied = data.getJSONArray("paragraphs");
        JSONArray paragraphs = new JSONArray();
        for (int i = 0; i < supplied.length(); i++) {
            Object value = supplied.get(i);
            if (!(value instanceof String)) throw new IOException("正文源返回了无效段落");
            String text = ((String) value).trim();
            if (!text.isEmpty()) paragraphs.put(text);
        }
        if (paragraphs.length() == 0) throw new IOException("正文源未提供可读文本");
        return Data.object("title", data.getString("title"), "bookTitle", Data.value(data, "bookTitle"),
                "author", Data.value(data, "author"), "paragraphs", paragraphs, "revision", Data.revision(paragraphs));
    }
}
