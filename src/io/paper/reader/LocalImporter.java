package io.paper.reader;

import android.content.Context;
import android.net.Uri;
import android.text.Html;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

final class LocalImporter {
    private static final int MAX_FILE = 48 * 1024 * 1024;
    private LocalImporter() {}

    static JSONObject importDocument(Context context, Uri uri, Library library) throws Exception {
        String name = name(context, uri);
        String type = context.getContentResolver().getType(uri);
        boolean epub = name.toLowerCase().endsWith(".epub") || "application/epub+zip".equals(type);
        if (!epub && !name.toLowerCase().endsWith(".txt") && !"text/plain".equals(type)) {
            throw new java.io.IOException("目前仅支持 TXT 和 EPUB 文件");
        }
        byte[] bytes;
        try (InputStream input = context.getContentResolver().openInputStream(uri)) {
            if (input == null) throw new java.io.IOException("无法读取所选文件");
            bytes = readBounded(input);
        }
        return epub ? importEpub(name, bytes, library) : importText(name, bytes, library);
    }

    private static JSONObject importText(String name, byte[] bytes, Library library) throws Exception {
        String content;
        if (bytes.length >= 2 && bytes[0] == (byte) 0xff && bytes[1] == (byte) 0xfe)
            content = new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16LE);
        else if (bytes.length >= 2 && bytes[0] == (byte) 0xfe && bytes[1] == (byte) 0xff)
            content = new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16BE);
        else {
            try {
                content = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
                        .replace("\uFEFF", "");
            } catch (java.nio.charset.CharacterCodingException invalidUtf8) {
                content = new String(bytes, java.nio.charset.Charset.forName("GB18030"));
            }
        }
        ArrayList<String> paragraphs = new ArrayList<>();
        String normalized = content.replace("\r\n", "\n").replace('\r', '\n');
        String[] blocks = normalized.split("\\n\\s*\\n+");
        if (blocks.length == 1 && normalized.contains("\n")) {
            for (String line : normalized.split("\\n+")) if (!line.trim().isEmpty()) paragraphs.add(line.trim());
        } else for (String paragraph : blocks) {
            String cleaned = paragraph.trim().replaceAll("[\\t \\u3000]+\\n", "\n");
            if (!cleaned.isEmpty()) paragraphs.add(cleaned.replace('\n', ' '));
        }
        if (paragraphs.isEmpty()) throw new java.io.IOException("TXT 文件没有可导入的正文");
        String title = stripExtension(name);
        String id = "local:" + digest(bytes);
        JSONObject book = Data.object("id", id, "title", title, "author", "本地 TXT", "local", true);
        JSONArray directory = new JSONArray(), bodies = new JSONArray();
        ArrayList<String> section = new ArrayList<>();
        int size = 0, sectionIndex = 0;
        for (String paragraph : paragraphs) {
            if (size >= 400_000 && !section.isEmpty()) {
                addTextSection(directory, bodies, title, ++sectionIndex, section);
                section = new ArrayList<>();
                size = 0;
            }
            section.add(paragraph);
            size += paragraph.length();
        }
        if (!section.isEmpty()) addTextSection(directory, bodies, title, ++sectionIndex, section);
        saveBook(library, book, directory, bodies);
        return book;
    }

    private static void addTextSection(JSONArray directory, JSONArray bodies, String title, int index,
                                       ArrayList<String> paragraphs) throws Exception {
        String chapter = index == 1 ? title : "第 " + index + " 部分";
        directory.put(Data.object("id", Integer.toString(index), "title", chapter, "order", index));
        bodies.put(body(chapter, paragraphs));
    }

    private static JSONObject importEpub(String name, byte[] bytes, Library library) throws Exception {
        Map<String, byte[]> archive = new HashMap<>();
        long totalBytes = 0;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
                if (entry.isDirectory()) continue;
                ByteArrayOutputStream output = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                for (int count; (count = zip.read(buffer)) != -1; ) {
                    if (output.size() + count > MAX_FILE) throw new java.io.IOException("EPUB 内的单个文件过大");
                    output.write(buffer, 0, count);
                }
                archive.put(entry.getName(), output.toByteArray());
                totalBytes += output.size();
                if (totalBytes > MAX_FILE) throw new java.io.IOException("EPUB 解压后超过 48 MB，暂不支持导入");
                if (archive.size() > 20_000) throw new java.io.IOException("EPUB 包含过多文件");
            }
        }
        String container = text(archive, "META-INF/container.xml");
        String opfPath = first(container, "(?i)full-path\\s*=\\s*['\"]([^'\"]+\\.opf)['\"]");
        if (opfPath == null) throw new java.io.IOException("EPUB 缺少书籍目录文件");
        String opf = text(archive, opfPath);
        String title = firstTag(opf, "title");
        if (title == null || title.isEmpty()) title = stripExtension(name);
        String author = firstTag(opf, "creator");
        String base = opfPath.contains("/") ? opfPath.substring(0, opfPath.lastIndexOf('/') + 1) : "";
        Map<String, String> manifest = new HashMap<>();
        java.util.regex.Matcher item = java.util.regex.Pattern.compile("(?is)<item\\b([^>]*)>").matcher(opf);
        while (item.find()) {
            String attrs = item.group(1);
            String id = attr(attrs, "id"), href = attr(attrs, "href");
            if (id != null && href != null) manifest.put(id, normalizePath(base + href));
        }
        ArrayList<byte[]> chapterBodies = new ArrayList<>();
        ArrayList<String> titles = new ArrayList<>();
        java.util.regex.Matcher ref = java.util.regex.Pattern.compile("(?is)<itemref\\b[^>]*\\bidref\\s*=\\s*['\"]([^'\"]+)['\"][^>]*>").matcher(opf);
        while (ref.find()) {
            String path = manifest.get(ref.group(1));
            if (path == null || !archive.containsKey(path)) continue;
            String markup = new String(archive.get(path), StandardCharsets.UTF_8);
            ArrayList<String> paragraphs = htmlParagraphs(markup);
            if (paragraphs.isEmpty()) continue;
            String chapterTitle = firstTag(markup, "h1");
            if (chapterTitle == null) chapterTitle = firstTag(markup, "h2");
            if (chapterTitle == null) chapterTitle = path.substring(path.lastIndexOf('/') + 1).replaceFirst("\\.[^.]+$", "");
            chapterBodies.add(serializeParagraphs(paragraphs));
            titles.add(chapterTitle);
        }
        if (chapterBodies.isEmpty()) throw new java.io.IOException("EPUB 没有可导入的章节正文");
        String id = "local:" + digest(bytes);
        JSONObject book = Data.object("id", id, "title", title, "author", author == null ? "本地 EPUB" : author, "local", true);
        JSONArray directory = new JSONArray(), bodies = new JSONArray();
        for (int i = 0; i < chapterBodies.size(); i++) {
            String chapterId = Integer.toString(i + 1), chapterTitle = titles.get(i);
            directory.put(Data.object("id", chapterId, "title", chapterTitle, "order", i + 1));
            bodies.put(Data.object("title", chapterTitle, "paragraphs", new JSONArray(new String(chapterBodies.get(i),
                    StandardCharsets.UTF_8)), "revision", ""));
        }
        // Rebuild validated bodies with the same revision format used by online chapters.
        for (int i = 0; i < bodies.length(); i++) {
            JSONObject chapter = bodies.getJSONObject(i);
            chapter.put("revision", Data.revision(chapter.getJSONArray("paragraphs")));
        }
        saveBook(library, book, directory, bodies);
        return book;
    }

    private static byte[] serializeParagraphs(ArrayList<String> values) throws Exception {
        return new JSONArray(values).toString().getBytes(StandardCharsets.UTF_8);
    }

    private static JSONObject body(String title, ArrayList<String> paragraphs) throws Exception {
        JSONArray values = new JSONArray(paragraphs);
        return Data.object("title", title, "paragraphs", values, "revision", Data.revision(values), "complete", true);
    }

    private static void saveBook(Library library, JSONObject book, JSONArray directory, JSONArray bodies) throws Exception {
        String id = book.getString("id");
        library.put("directory", id, "", directory.toString());
        for (int i = 0; i < directory.length(); i++) {
            JSONObject entry = directory.getJSONObject(i);
            library.saveChapter(book, entry.getString("id"), bodies.getJSONObject(i));
        }
    }

    private static ArrayList<String> htmlParagraphs(String html) {
        String body = html.replaceAll("(?is)<(script|style)\\b[^>]*>.*?</\\1>", "")
                .replaceAll("(?i)<br\\s*/?>", "\n");
        ArrayList<String> result = new ArrayList<>();
        java.util.regex.Matcher p = java.util.regex.Pattern.compile("(?is)<(?:p|div|li|h[1-6])\\b[^>]*>(.*?)</(?:p|div|li|h[1-6])\\s*>").matcher(body);
        while (p.find()) addHtml(result, p.group(1));
        if (result.isEmpty()) addHtml(result, body.replaceAll("(?i)</(p|div|li|h[1-6])\\s*>", "\n"));
        return result;
    }

    private static void addHtml(ArrayList<String> result, String markup) {
        String value = Html.fromHtml(markup, Html.FROM_HTML_MODE_LEGACY).toString()
                .replace('\u00a0', ' ').trim().replaceAll("\\s+", " ");
        if (!value.isEmpty()) result.add(value);
    }

    private static String firstTag(String xml, String tag) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?is)<(?:[\\w.-]+:)?" + tag
                + "\\b[^>]*>(.*?)</(?:[\\w.-]+:)?" + tag + "\\s*>").matcher(xml);
        return m.find() ? Html.fromHtml(m.group(1), Html.FROM_HTML_MODE_LEGACY).toString().trim() : null;
    }

    private static String attr(String attributes, String name) {
        String value = first(attributes, "(?i)\\b" + name + "\\s*=\\s*['\"]([^'\"]+)['\"]");
        return value == null ? null : value.replace("&amp;", "&");
    }

    private static String first(String value, String pattern) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(pattern).matcher(value);
        return m.find() ? m.group(1) : null;
    }

    private static String text(Map<String, byte[]> archive, String path) throws Exception {
        byte[] bytes = archive.get(normalizePath(path));
        if (bytes == null) throw new java.io.IOException("EPUB 缺少文件：" + path);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static String normalizePath(String path) {
        java.util.ArrayDeque<String> parts = new java.util.ArrayDeque<>();
        for (String part : path.replace('\\', '/').split("/")) {
            if (part.isEmpty() || ".".equals(part)) continue;
            if ("..".equals(part)) { if (!parts.isEmpty()) parts.removeLast(); }
            else parts.addLast(part);
        }
        return String.join("/", parts);
    }

    private static String digest(byte[] bytes) throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(bytes);
        StringBuilder result = new StringBuilder();
        for (byte b : hash) result.append(String.format(java.util.Locale.ROOT, "%02x", b & 0xff));
        return result.toString();
    }

    private static String name(Context context, Uri uri) {
        String path = uri.getLastPathSegment();
        try (android.database.Cursor cursor = context.getContentResolver().query(uri,
                new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                if (index >= 0) path = cursor.getString(index);
            }
        } catch (Exception ignored) { }
        return path == null || path.isEmpty() ? "导入书籍.txt" : path;
    }

    private static String stripExtension(String value) {
        return value.replaceFirst("(?i)\\.(txt|epub)$", "");
    }

    private static byte[] readBounded(InputStream input) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        for (int count; (count = input.read(buffer)) != -1; ) {
            if (output.size() + count > MAX_FILE) throw new java.io.IOException("文件超过 48 MB，暂不支持导入");
            output.write(buffer, 0, count);
        }
        return output.toByteArray();
    }
}
