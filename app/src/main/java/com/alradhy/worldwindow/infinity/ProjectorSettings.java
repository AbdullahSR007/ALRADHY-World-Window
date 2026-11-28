package com.alradhy.worldwindow.infinity;

import android.content.SharedPreferences;

final class ProjectorSettings {
    static final int LOOP = 0, SEQUENTIAL = 1, SHUFFLE = 2;
    private final SharedPreferences prefs;

    ProjectorSettings(SharedPreferences prefs) { this.prefs = prefs; }
    boolean ceiling() { return global("profile", 0) == 1; }
    int global(String key, int fallback) { return prefs.getInt(key, fallback); }
    void set(String key, int value) { prefs.edit().putInt(key, value).apply(); }
    int get(String key, int fallback) { return global(profileKey() + key, fallback); }
    void tune(String key, int value) { set(profileKey() + key, value); }
    private String profileKey() { return ceiling() ? "ceiling_" : "wall_"; }

    void resetProjection() {
        String prefix = profileKey();
        SharedPreferences.Editor editor = prefs.edit();
        for (String key : new String[]{"fit", "rotation", "mirror_x", "mirror_y", "zoom", "x", "y", "fisheye",
            "brightness", "saturation", "contrast"}) editor.remove(prefix + key);
        editor.apply();
    }

    ProjectorScreen.Setup setup() {
        return new ProjectorScreen.Setup(get("fit", 0), get("rotation", ceiling() ? 180 : 0),
            get("mirror_x", 0) != 0, get("mirror_y", 0) != 0, get("zoom", 100), get("x", 0), get("y", 0),
            get("fisheye", 0) != 0, get("brightness", 100), get("saturation", 100), get("contrast", 100));
    }
}
