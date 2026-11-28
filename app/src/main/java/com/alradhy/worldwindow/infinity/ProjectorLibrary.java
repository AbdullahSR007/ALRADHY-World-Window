package com.alradhy.worldwindow.infinity;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.IOException;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

final class ProjectorLibrary {
    static final String PREFS = "infinity_projector_v1";
    static final String FAVORITES = "favorites";
    static final String PLAYLIST = "playlist:";
    static final String EXTRA_QUEUE = "projector_queue";
    static final String EXTRA_SCENE = "projector_scene";
    static final String EXTRA_POSITION = "projector_position";
    static final String USER_AGENT = "ALRADHY-INFINITY/1.4 (https://github.com/AbdullahSR007/ALRADHY-World-Window)";

    record Variant(String url, int width, int height) {}
    record Scene(String id, String title, String english, String arabic, String credit, String license,
                 String licenseUrl, String source, String image, List<Variant> variants) {
        boolean movie() { return !variants.isEmpty(); }

        List<Variant> candidates(int height) {
            ArrayList<Variant> result = new ArrayList<>();
            for (int i = variants.size() - 1; i >= 0; i--) {
                Variant variant = variants.get(i);
                if (variant.height <= height && variant.width <= (height * 16 / 9 + 1)) result.add(variant);
            }
            return result;
        }
    }
    record Category(String id, String english, String arabic, String query, List<String> scenes) {}

    final SharedPreferences prefs;
    final LinkedHashMap<String, Scene> scenes = new LinkedHashMap<>();
    final LinkedHashMap<String, Category> categories = new LinkedHashMap<>();

    ProjectorLibrary(Context context) throws IOException, JSONException {
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        try (InputStream stream = context.getAssets().open("projector-scenes.json")) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            for (int read; (read = stream.read(buffer)) != -1;) bytes.write(buffer, 0, read);
            JSONArray catalog = new JSONArray(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
            for (int i = 0; i < catalog.length(); i++) {
                JSONObject group = catalog.getJSONObject(i);
                JSONArray items = group.getJSONArray("scenes");
                ArrayList<String> ids = new ArrayList<>(items.length());
                for (int j = 0; j < items.length(); j++) {
                    JSONObject item = items.getJSONObject(j);
                    String id = item.getString("id");
                    JSONArray encodes = item.optJSONArray("variants");
                    ArrayList<Variant> variants = new ArrayList<>();
                    for (int k = 0; encodes != null && k < encodes.length(); k++) {
                        JSONObject encode = encodes.getJSONObject(k);
                        variants.add(new Variant(encode.getString("url"), encode.getInt("width"), encode.getInt("height")));
                    }
                    scenes.put(id, new Scene(id, item.getString("title"), item.getString("label"),
                        item.getString("arabic"), item.getString("credit"), item.getString("license"),
                        item.getString("licenseUrl"), item.getString("source"), item.optString("url"), variants));
                    ids.add(id);
                }
                String id = group.getString("id");
                categories.put(id, new Category(id, group.getString("title"), group.getString("arabic"),
                    group.getString("query"), ids));
            }
        }
    }

    boolean favorite(String id) {
        return prefs.getStringSet(FAVORITES, Collections.emptySet()).contains(id);
    }

    void toggleFavorite(String id) {
        Set<String> favorites = new LinkedHashSet<>(prefs.getStringSet(FAVORITES, Collections.emptySet()));
        if (!favorites.remove(id)) favorites.add(id);
        prefs.edit().putStringSet(FAVORITES, favorites).apply();
    }

    ArrayList<String> queue(String key) {
        if (categories.containsKey(key)) return new ArrayList<>(categories.get(key).scenes);
        ArrayList<String> ids = new ArrayList<>();
        if (FAVORITES.equals(key)) {
            for (String id : scenes.keySet()) if (favorite(id)) ids.add(id);
        } else if (key.startsWith(PLAYLIST)) {
            for (String id : strings(prefs.getString(key, "[]"))) if (scenes.containsKey(id)) ids.add(id);
        }
        return ids;
    }

    ArrayList<String> playlists() { return strings(prefs.getString("playlists", "[]")); }

    boolean createPlaylist(String name) {
        ArrayList<String> names = playlists();
        if (name.trim().isEmpty() || names.contains(name) || names.size() >= 30) return false;
        names.add(name);
        prefs.edit().putString("playlists", new JSONArray(names).toString()).apply();
        return true;
    }

    void addToPlaylist(String name, String id) {
        String key = PLAYLIST + name;
        ArrayList<String> ids = queue(key);
        if (!ids.contains(id)) {
            ids.add(id);
            putPlaylist(key, ids);
        }
    }

    void putPlaylist(String key, List<String> ids) {
        prefs.edit().putString(key, new JSONArray(ids).toString()).apply();
    }

    void savePosition(String queue, String id, long millis) {
        prefs.edit().putString("last_queue", queue).putString("last_scene", id)
            .putLong("last_position", millis).apply();
    }

    private static ArrayList<String> strings(String data) {
        ArrayList<String> items = new ArrayList<>();
        try {
            JSONArray list = new JSONArray(data);
            for (int i = 0; i < list.length(); i++) items.add(list.getString(i));
        } catch (JSONException ignored) {
            // An invalid saved list can be recreated in the library.
        }
        return items;
    }
}
