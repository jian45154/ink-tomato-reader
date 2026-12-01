package io.paper.reader;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.HashMap;
import java.util.Map;

final class ParagraphAnchors {
    static Map<Integer, Integer> match(JSONObject displayed, JSONObject source) throws JSONException {
        JSONArray anchors = source.optJSONArray("fanqieParagraphIds");
        JSONArray upstreamText = source.getJSONArray("paragraphs");
        Map<Integer, Integer> positions = new HashMap<>();
        if (anchors == null || anchors.length() != upstreamText.length()) return positions;

        boolean same = displayed.getString("revision").equals(source.getString("revision"));
        Map<String, Integer> displayText = same ? null : unique(displayed.getJSONArray("paragraphs"));
        Map<String, Integer> sourceText = same ? null : unique(upstreamText);
        Map<Integer, Integer> counts = new HashMap<>();
        for (int i = 0; i < anchors.length(); i++) {
            int anchor = anchors.optInt(i, -1);
            if (anchor >= 0) counts.merge(anchor, 1, Integer::sum);
        }
        for (int i = 0; i < anchors.length(); i++) {
            int anchor = anchors.optInt(i, -1);
            if (counts.getOrDefault(anchor, 0) != 1) continue;
            String text = upstreamText.getString(i);
            int position = same ? i : displayText.getOrDefault(text, -1);
            if (position >= 0 && (same || sourceText.getOrDefault(text, -1) == i)) {
                positions.put(anchor, position);
            }
        }
        return positions;
    }

    private static Map<String, Integer> unique(JSONArray paragraphs) throws JSONException {
        Map<String, Integer> positions = new HashMap<>();
        for (int i = 0; i < paragraphs.length(); i++) {
            positions.merge(paragraphs.getString(i), i, (earlier, later) -> -1);
        }
        return positions;
    }
}
