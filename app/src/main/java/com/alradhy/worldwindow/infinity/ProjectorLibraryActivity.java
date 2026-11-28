package com.alradhy.worldwindow.infinity;

import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputFilter;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.Collections;

public final class ProjectorLibraryActivity extends ProjectorUi {
    private ProjectorLibrary library;
    private String queue;
    private LinearLayout navigation, content;
    private ScrollView sceneScroll;
    private TextView resume;
    private boolean openedPlayer;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        try {
            library = new ProjectorLibrary(this);
        } catch (Exception failure) {
            Toast.makeText(this, tr("Room library could not open", "تعذّر فتح مكتبة الغرفة"), Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        queue = state != null ? state.getString("queue", "ocean") : library.prefs.getString("library_queue", "ocean");
        build();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("queue", queue);
    }

    @Override protected void onResume() {
        super.onResume();
        immersive();
        if (library != null) {
            String last = library.prefs.getString("last_scene", "");
            ProjectorLibrary.Scene scene = library.scenes.get(last);
            resume.setVisibility(scene == null ? View.GONE : View.VISIBLE);
            if (scene != null) resume.setText(tr("Resume room", "استئناف العرض") + "  ›  " + title(scene));
            if (openedPlayer) {
                openedPlayer = false;
                renderScenes(last, true);
            }
        }
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) immersive();
    }

    @SuppressWarnings("deprecation")
    private void immersive() {
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    private void build() {
        boolean wide = getResources().getConfiguration().screenWidthDp >= 640;
        LinearLayout root = column();
        root.setPadding(dp(wide ? 26 : 15), dp(13), dp(wide ? 26 : 15), dp(12));
        root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,
            new int[]{0xff173844, INK, 0xff101e27}));
        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView heading = text(tr("Immersive Room", "الغرفة الغامرة"), wide ? 29 : 22, TEXT, true);
        titleRow.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        titleRow.addView(button(tr("Back", "رجوع"), false, this::finish));
        root.addView(titleRow);
        root.addView(text(tr("ALRADHY INFINITY  ·  Projector Edition",
            "ALRADHY INFINITY  ·  إصدار جهاز العرض"), 13, GOLD, true));
        resume = button("", true, () -> {
            String lastId = library.prefs.getString("last_scene", "");
            play(library.prefs.getString("last_queue", queue), lastId,
                library.prefs.getLong("last_position", 0));
        });
        add(root, resume, 10);

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        LinearLayout.LayoutParams bodyParams = new LinearLayout.LayoutParams(-1, 0, 1);
        bodyParams.topMargin = dp(12);
        root.addView(body, bodyParams);
        if (wide) {
            ScrollView sidebar = new ScrollView(this);
            sidebar.setFillViewport(true);
            navigation = column();
            navigation.setPadding(0, 0, dp(8), 0);
            sidebar.addView(navigation);
            body.addView(sidebar, new LinearLayout.LayoutParams(dp(getResources().getConfiguration().screenWidthDp < 850 ? 228 : 275), -1));
        } else {
            navigation = column();
            body.addView(navigation);
        }
        sceneScroll = new ScrollView(this);
        sceneScroll.setFillViewport(true);
        content = column();
        content.setPadding(dp(10), 0, dp(3), 0);
        sceneScroll.addView(content);
        body.addView(sceneScroll, wide ? new LinearLayout.LayoutParams(0, -1, 1) : new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
        renderNavigation();
        renderScenes(null, true);
    }

    private void renderNavigation() {
        navigation.removeAllViews();
        if (getResources().getConfiguration().screenWidthDp < 640) {
            add(navigation, button(tr("Choose category or playlist", "اختر تصنيفًا أو قائمة تشغيل"), true,
                this::chooseQueue), 0);
            return;
        }
        add(navigation, text(tr("MY ROOM", "غرفتي"), 13, GOLD, true), 0);
        nav(ProjectorLibrary.FAVORITES, tr("Favorites", "المفضلة"));
        add(navigation, button(tr("Custom playlists", "قوائم التشغيل"), false, this::choosePlaylist), 6);
        add(navigation, text(tr("CONTENT LIBRARY", "مكتبة المشاهد"), 13, GOLD, true), 16);
        for (ProjectorLibrary.Category category : library.categories.values()) {
            nav(category.id(), tr(category.english(), category.arabic()));
        }
    }

    private void nav(String key, String label) {
        add(navigation, button(label, key.equals(queue), () -> selectQueue(key)), 5);
    }

    private void chooseQueue() {
        ArrayList<String> keys = new ArrayList<>(library.categories.keySet());
        ArrayList<String> labels = new ArrayList<>();
        for (String id : keys) {
            ProjectorLibrary.Category category = library.categories.get(id);
            labels.add(tr(category.english(), category.arabic()));
        }
        keys.add(ProjectorLibrary.FAVORITES);
        labels.add(tr("Favorites", "المفضلة"));
        labels.add(tr("Custom playlists", "قوائم التشغيل"));
        choices(tr("Room library", "مكتبة الغرفة"), labels, index -> {
            if (index == keys.size()) choosePlaylist();
            else selectQueue(keys.get(index));
        });
    }

    private void selectQueue(String key) {
        queue = key;
        library.prefs.edit().putString("library_queue", key).apply();
        renderNavigation();
        renderScenes(null, true);
    }

    private void renderScenes(String preferredId, boolean focus) {
        content.removeAllViews();
        ProjectorLibrary.Category category = library.categories.get(queue);
        String name = category != null ? tr(category.english(), category.arabic())
            : queue.startsWith(ProjectorLibrary.PLAYLIST) ? queue.substring(ProjectorLibrary.PLAYLIST.length())
            : tr("Favorites", "المفضلة");
        ArrayList<String> ids = library.queue(queue);
        add(content, text(name, 23, TEXT, true), 0);
        long videos = ids.stream().filter(id -> library.scenes.get(id).movie()).count();
        add(content, text(tr(videos + " videos  ·  " + (ids.size() - videos) + " still scenes",
            videos + " فيديو  ·  " + (ids.size() - videos) + " مشهد ثابت"), 14, SECONDARY, false), 4);
        View target = null;
        if (category != null) {
            TextView youtube = button(tr("Discover on YouTube ↗", "استكشف في YouTube ↗"), false,
                () -> openWeb("https://www.youtube.com/results?search_query=" + Uri.encode(category.query())));
            add(content, youtube, 9);
            if (ids.isEmpty()) target = youtube;
        }
        if (ids.isEmpty()) {
            add(content, text(tr("Save scenes from the library to start this collection.",
                "احفظ مشاهد من المكتبة لإضافتها إلى هذه المجموعة."), 15, SECONDARY, false), 14);
        }
        for (String id : ids) {
            ProjectorLibrary.Scene scene = library.scenes.get(id);
            LinearLayout row = new LinearLayout(this);
            String label = (scene.movie() ? "▶  " : "▧  ") + title(scene) + (library.favorite(id) ? "  ★" : "");
            TextView play = button(label, false, () -> play(queue, id, 0));
            play.setContentDescription(title(scene) + " · " + (scene.movie() ? tr("Video", "فيديو") : tr("Still scene", "مشهد ثابت")));
            row.addView(play, new LinearLayout.LayoutParams(0, -1, 1));
            TextView menu = button("⋯", false, () -> sceneOptions(scene));
            menu.setContentDescription(tr("Scene options", "خيارات المشهد") + " · " + title(scene));
            LinearLayout.LayoutParams menuSize = new LinearLayout.LayoutParams(dp(48), -1);
            menuSize.setMarginStart(dp(5));
            row.addView(menu, menuSize);
            add(content, row, 5);
            if (target == null || id.equals(preferredId)) target = play;
        }
        if (focus && target != null) target.requestFocus();
        if (preferredId == null) sceneScroll.scrollTo(0, 0);
    }

    private void sceneOptions(ProjectorLibrary.Scene scene) {
        ArrayList<String> labels = new ArrayList<>();
        ArrayList<Runnable> actions = new ArrayList<>();
        labels.add(library.favorite(scene.id()) ? tr("Remove favorite", "إزالة من المفضلة") : tr("Save favorite", "حفظ في المفضلة"));
        actions.add(() -> { library.toggleFavorite(scene.id()); renderScenes(scene.id(), true); });
        labels.add(tr("Add to playlist", "إضافة إلى قائمة تشغيل"));
        actions.add(() -> addToPlaylist(scene.id()));
        labels.add(tr("Source and license", "المصدر والترخيص"));
        actions.add(() -> credits(scene));
        if (queue.startsWith(ProjectorLibrary.PLAYLIST)) {
            ArrayList<String> ids = library.queue(queue);
            int index = ids.indexOf(scene.id());
            if (index > 0) {
                labels.add(tr("Move earlier", "انقل لأعلى"));
                actions.add(() -> { Collections.swap(ids, index, index - 1); saveOrder(ids, scene.id()); });
            }
            if (index >= 0 && index + 1 < ids.size()) {
                labels.add(tr("Move later", "انقل لأسفل"));
                actions.add(() -> { Collections.swap(ids, index, index + 1); saveOrder(ids, scene.id()); });
            }
            labels.add(tr("Remove from playlist", "إزالة من قائمة التشغيل"));
            actions.add(() -> { ids.remove(scene.id()); saveOrder(ids, null); });
        }
        choices(title(scene), labels, index -> actions.get(index).run());
    }

    private void saveOrder(ArrayList<String> ids, String preferred) {
        library.putPlaylist(queue, ids);
        renderScenes(preferred, true);
    }

    private void choosePlaylist() {
        ArrayList<String> names = library.playlists();
        ArrayList<String> options = new ArrayList<>(names);
        options.add(tr("Create playlist", "إنشاء قائمة تشغيل"));
        choices(tr("Custom playlists", "قوائم التشغيل"), options, index -> {
            if (index == names.size()) newPlaylist(name -> selectQueue(ProjectorLibrary.PLAYLIST + name));
            else selectQueue(ProjectorLibrary.PLAYLIST + names.get(index));
        });
    }

    private void addToPlaylist(String id) {
        ArrayList<String> names = library.playlists();
        ArrayList<String> options = new ArrayList<>(names);
        options.add(tr("Create playlist", "إنشاء قائمة تشغيل"));
        choices(tr("Add to playlist", "إضافة إلى قائمة تشغيل"), options, index -> {
            if (index == names.size()) newPlaylist(name -> addScene(name, id));
            else addScene(names.get(index), id);
        });
    }

    private void addScene(String name, String id) {
        library.addToPlaylist(name, id);
        Toast.makeText(this, tr("Saved to ", "تم الحفظ في ") + name, Toast.LENGTH_SHORT).show();
    }

    private void newPlaylist(java.util.function.Consumer<String> next) {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setHint(tr("Playlist name", "اسم قائمة التشغيل"));
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(48)});
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(tr("Create playlist", "إنشاء قائمة تشغيل"))
            .setView(input).setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(tr("Save", "حفظ"), null).create();
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String name = input.getText().toString().trim();
            if (library.createPlaylist(name)) { dialog.dismiss(); next.accept(name); }
            else input.setError(tr("Choose a unique name. Up to 30 playlists.", "اختر اسمًا فريدًا. الحد ٣٠ قائمة."));
        }));
        input.requestFocus();
        dialog.show();
    }

    private void choices(String label, ArrayList<String> options, java.util.function.IntConsumer next) {
        new AlertDialog.Builder(this).setTitle(label).setItems(options.toArray(new String[0]),
            (dialog, which) -> next.accept(which)).setNegativeButton(android.R.string.cancel, null).show();
    }
    private String title(ProjectorLibrary.Scene scene) { return tr(scene.english(), scene.arabic()); }

    private void play(String key, String id, long position) {
        if (!library.scenes.containsKey(id)) return;
        openedPlayer = true;
        startActivity(new Intent(this, ProjectorActivity.class).putExtra(ProjectorLibrary.EXTRA_QUEUE, key)
            .putExtra(ProjectorLibrary.EXTRA_SCENE, id).putExtra(ProjectorLibrary.EXTRA_POSITION, position));
    }
    private void add(LinearLayout parent, View view, int margin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(margin);
        parent.addView(view, params);
    }
}
