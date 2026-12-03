package io.paper.reader;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;

final class Library extends SQLiteOpenHelper {
    Library(Context context) {
        super(context, "paper.db", null, 1);
        setWriteAheadLoggingEnabled(true);
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE entries (kind TEXT NOT NULL, book TEXT NOT NULL, chapter TEXT NOT NULL,"
                + " payload TEXT NOT NULL, PRIMARY KEY(kind, book, chapter))");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int from, int to) {
        throw new IllegalStateException("未定义数据库迁移：" + from + " → " + to);
    }

    String read(String kind, String book, String chapter) {
        try (Cursor cursor = getReadableDatabase().query("entries", new String[]{"payload"},
                "kind=? AND book=? AND chapter=?", new String[]{kind, book, chapter}, null, null, null)) {
            return cursor.moveToFirst() ? cursor.getString(0) : null;
        }
    }

    JSONObject object(String kind, String book, String chapter) throws JSONException {
        String value = read(kind, book, chapter);
        return value == null ? null : new JSONObject(value);
    }

    Set<String> savedChapters(String book) {
        Set<String> result = new HashSet<>();
        try (Cursor cursor = getReadableDatabase().query("entries", new String[]{"chapter"},
                "kind='body' AND book=?", new String[]{book}, null, null, null)) {
            while (cursor.moveToNext()) result.add(cursor.getString(0));
        }
        return result;
    }

    JSONArray array(String kind, String book, String chapter) throws JSONException {
        String value = read(kind, book, chapter);
        return value == null ? new JSONArray() : new JSONArray(value);
    }

    void put(String kind, String book, String chapter, String payload) throws IOException {
        if (payload.getBytes(StandardCharsets.UTF_8).length > 1_500_000) throw new IOException("单条数据过大，无法保存到本地");
        ContentValues values = new ContentValues();
        values.put("kind", kind);
        values.put("book", book);
        values.put("chapter", chapter);
        values.put("payload", payload);
        if (getWritableDatabase().insertWithOnConflict("entries", null, values, SQLiteDatabase.CONFLICT_REPLACE) < 0) {
            throw new IllegalStateException("本地写入失败");
        }
    }

    void saveChapter(JSONObject book, String chapter, JSONObject body) throws IOException, JSONException {
        String id = book.getString("id");
        JSONObject localBook = Data.object("id", id, "title", book.getString("title"), "author", Data.value(book, "author"));
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            put("body", id, chapter, body.toString());
            put("download", id, "", localBook.toString());
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    void clearShelf() {
        getWritableDatabase().delete("entries", "kind=?", new String[]{"shelf"});
    }

    void savePendingProgress(JSONObject row) throws JSONException, IOException {
        String book = row.getString("book_id");
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete("entries", "kind='progress' AND book=?", new String[]{book});
            put("progress", book, row.getString("item_id"), row.toString());
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    JSONArray pendingProgress() throws JSONException {
        JSONArray result = new JSONArray();
        try (Cursor cursor = getReadableDatabase().query("entries", new String[]{"payload"},
                "kind='progress'", null, null, null, "rowid ASC")) {
            while (cursor.moveToNext()) result.put(new JSONObject(cursor.getString(0)));
        }
        return result;
    }

    void clearPendingProgress(String book, String chapter) {
        getWritableDatabase().delete("entries", "kind=? AND book=? AND chapter=?",
                new String[]{"progress", book, chapter});
    }

    void cacheComment(String kind, String book, String key, JSONObject value) throws Exception {
        put(kind, book, key, Data.object("time", System.currentTimeMillis(), "value", value).toString());
        getWritableDatabase().execSQL("DELETE FROM entries WHERE kind=? AND rowid NOT IN"
                + " (SELECT rowid FROM entries WHERE kind=? ORDER BY rowid DESC LIMIT 128)", new String[]{kind, kind});
    }

    JSONArray aggregate(String kind, String book, String chapter) throws JSONException {
        return array(kind, book, chapter);
    }

    JSONArray downloadedBooks() throws JSONException {
        JSONArray result = new JSONArray();
        try (Cursor cursor = getReadableDatabase().rawQuery(
                "SELECT payload FROM entries WHERE kind='download' ORDER BY rowid DESC", null)) {
            while (cursor.moveToNext()) result.put(new JSONObject(cursor.getString(0)));
        }
        return result;
    }

    void deleteLocalBook(String id) {
        SQLiteDatabase db = getWritableDatabase();
        db.delete("entries", "book=? AND (kind IN ('body','download','comments','comment-page',"
                        + "'chapter-comment-page','paragraph-download','chapter-download') OR (kind='directory' AND ?='1'))",
                new String[]{id, id.startsWith("local:") ? "1" : "0"});
    }

    JSONArray weReadChapters(String account, String bookPath) throws JSONException {
        JSONArray result = new JSONArray();
        try (Cursor cursor = getReadableDatabase().query("entries", new String[]{"chapter", "payload"},
                "kind='weread-chapter-text' AND book=? AND chapter GLOB ?",
                new String[]{account, bookPath + "k*"}, null, null, "rowid ASC")) {
            while (cursor.moveToNext()) {
                JSONObject snapshot = new JSONObject(cursor.getString(1));
                result.put(Data.object("id", cursor.getString(0).substring(bookPath.length() + 1),
                        "title", snapshot.optString("title", "缓存章节 " + (result.length() + 1)),
                        "order", snapshot.optInt("order", Integer.MAX_VALUE)));
            }
        }
        return result;
    }
}
