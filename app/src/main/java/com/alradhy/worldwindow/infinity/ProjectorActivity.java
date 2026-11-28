package com.alradhy.worldwindow.infinity;

import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Display;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;

/** A foreground-only room session. Existing downloads and Ambient settings live elsewhere. */
@UnstableApi
public final class ProjectorActivity extends ProjectorUi {
    private static final long PANEL_IDLE = 8_000, LOAD_TIMEOUT = 24_000;
    private static final int[] RESOLUTIONS = {0, 720, 1080, 2160};
    private static final int[] STILL_SECONDS = {20, 60, 180, 300};
    private static final int[] SLEEP_MINUTES = {0, 15, 30, 60, 120};
    private static final int MAX_PHOTO_BYTES = 24 * 1024 * 1024;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService imageWorker = Executors.newSingleThreadExecutor();
    private final ArrayDeque<String> shuffleBag = new ArrayDeque<>(), history = new ArrayDeque<>();
    private final Runnable hidePanel = this::dismissControls;
    private final Runnable pulse = this::tick;
    private final Runnable timedOut = this::fallback;
    private ProjectorLibrary library;
    private ProjectorSettings settings;
    private String queueKey, id;
    private List<String> queue;
    private List<ProjectorLibrary.Variant> candidates = Collections.emptyList();
    private ProjectorLibrary.Scene scene;
    private FrameLayout root;
    private ProjectorScreen screen;
    private Surface videoSurface;
    private ScrollView controls;
    private LinearLayout controlsBody;
    private TextView status, clock, playPause, sleepLabel;
    private SeekBar progress;
    private Future<?> pendingPhoto;
    private ExoPlayer video;
    private MediaPlayer ambience;
    private AudioManager audioManager;
    private AudioFocusRequest focusRequest;
    private boolean focusedAudio, active, ready, playing = true, failed, glFailed;
    private int variantIndex, tab, ambientSource, referenceMode, sleepSelection;
    private long generation, position, stillSince, sleepUntil, lastWrite;
    private int decodedHeight;
    private boolean seeking;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        try {
            library = new ProjectorLibrary(this);
        } catch (Exception failure) {
            finish();
            return;
        }
        settings = new ProjectorSettings(library.prefs);
        queueKey = getIntent().getStringExtra(ProjectorLibrary.EXTRA_QUEUE);
        if (queueKey == null) queueKey = "";
        queue = library.queue(queueKey);
        id = saved == null ? getIntent().getStringExtra(ProjectorLibrary.EXTRA_SCENE) : saved.getString("id");
        if (!library.scenes.containsKey(id)) { finish(); return; }
        if (!queue.contains(id)) queue.add(0, id);
        position = saved == null ? getIntent().getLongExtra(ProjectorLibrary.EXTRA_POSITION, 0) : saved.getLong("position");
        if (saved != null) {
            playing = saved.getBoolean("playing");
            sleepUntil = saved.getLong("sleep");
            sleepSelection = saved.getInt("sleep_selection");
        }
        audioManager = getSystemService(AudioManager.class);
        focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
            .setOnAudioFocusChangeListener(change -> {
                if (change < 0 && active) {
                    pausePlayback();
                    abandonAudioFocus();
                }
            }, handler).setWillPauseWhenDucked(true).build();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        Display display = getWindowManager().getDefaultDisplay();
        referenceMode = display.getMode().getModeId();
        root = new FrameLayout(this);
        root.setBackgroundColor(0xff000000);
        screen = new ProjectorScreen(this, surface -> {
            videoSurface = surface;
            if (!active) return;
            if (video != null) video.setVideoSurface(surface);
            else if (scene == null) load(id, position);
        }, () -> {
            if (!active) return;
            glFailed = true;
            showError(tr("This display could not start the projector renderer.", "تعذّر تشغيل عارض الإسقاط على هذه الشاشة."));
        });
        screen.setContentDescription(tr("Projector picture. Press OK or tap for controls.",
            "صورة العرض. اضغط موافق أو المس الشاشة لفتح التحكم."));
        screen.setOnClickListener(v -> showControls());
        screen.setFocusable(true);
        root.addView(screen, new FrameLayout.LayoutParams(-1, -1));
        status = text("", 16, TEXT, true);
        status.setGravity(Gravity.CENTER);
        status.setBackground(box(0xed102731, 0xff426374));
        status.setPadding(dp(16), dp(9), dp(16), dp(9));
        FrameLayout.LayoutParams statusParams = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        statusParams.setMargins(dp(12), 0, dp(12), dp(24));
        root.addView(status, statusParams);
        controls = new ScrollView(this);
        controls.setFillViewport(false);
        controls.setBackground(box(0xf8112630, 0xff365461));
        controlsBody = column();
        controlsBody.setPadding(dp(14), dp(12), dp(14), dp(14));
        controls.addView(controlsBody);
        int panelWidth = Math.min(510, getResources().getConfiguration().screenWidthDp - 36);
        FrameLayout.LayoutParams panel = new FrameLayout.LayoutParams(dp(panelWidth), -1, Gravity.END);
        panel.setMargins(dp(12), dp(12), dp(12), dp(12));
        root.addView(controls, panel);
        controls.setVisibility(View.GONE);
        setContentView(root);
        screen.requestFocus();
        applyProjection();
        showStatus(tr("Opening scene…", "جارٍ فتح المشهد…"));
    }

    @Override protected void onResume() {
        super.onResume();
        if (screen == null) return;
        active = true;
        screen.onResume();
        immersive();
        applyOutput();
        if (sleepUntil > 0 && sleepUntil <= now()) { finish(); return; }
        if (videoSurface != null && videoSurface.isValid()) load(id, position);
        handler.post(pulse);
    }

    @Override protected void onPause() {
        if (screen != null) {
            savePosition();
            position = currentPosition();
            active = false;
            handler.removeCallbacks(pulse);
            handler.removeCallbacks(hidePanel);
            handler.removeCallbacks(timedOut);
            generation++;
            if (pendingPhoto != null) pendingPhoto.cancel(true);
            releaseVideo();
            stopAmbience();
            abandonAudioFocus();
            stillSince = 0;
            ready = false;
            scene = null;
            screen.onPause();
        }
        super.onPause();
    }

    @Override protected void onDestroy() {
        imageWorker.shutdownNow();
        if (screen != null) screen.close();
        super.onDestroy();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("id", id);
        out.putBoolean("playing", playing);
        out.putLong("position", currentPosition());
        out.putLong("sleep", sleepUntil);
        out.putInt("sleep_selection", sleepSelection);
    }

    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus) immersive();
    }

    @SuppressWarnings("deprecation")
    private void immersive() {
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }

    private void load(String next, long resume) {
        if (glFailed) return;
        handler.removeCallbacks(timedOut);
        if (pendingPhoto != null) pendingPhoto.cancel(true);
        releaseVideo();
        id = next;
        scene = library.scenes.get(id);
        position = Math.max(0, resume);
        stillSince = 0;
        ready = failed = false;
        decodedHeight = 0;
        variantIndex = 0;
        showStatus(tr("Opening scene…", "جارٍ فتح المشهد…"));
        if (playing) requestAudioFocus();
        if (scene.movie()) {
            candidates = scene.candidates(targetHeight());
            if (candidates.isEmpty()) {
                showError(tr("No encode fits this output choice. Try Auto or a higher resolution.",
                    "لا توجد نسخة تناسب الدقة المختارة. جرّب الدقة التلقائية أو دقة أعلى."));
            } else {
                playVideo();
            }
        } else {
            long token = ++generation;
            screen.clear(token, true);
            ProjectorLibrary.Scene selected = scene;
            pendingPhoto = imageWorker.submit(() -> loadPhoto(selected, token));
        }
        savePosition();
        if (panelVisible()) renderControls(true);
    }

    private void playVideo() {
        long token = ++generation;
        screen.clear(token, false);
        ProjectorLibrary.Variant variant = candidates.get(variantIndex);
        int initialHeight = Math.max(1, variant.height());
        screen.videoAspect(token, variant.width() / (float) initialHeight);
        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
            .setUserAgent(ProjectorLibrary.USER_AGENT).setConnectTimeoutMs(9_000).setReadTimeoutMs(12_000);
        video = new ExoPlayer.Builder(this)
            .setMediaSourceFactory(new DefaultMediaSourceFactory(this).setDataSourceFactory(new DefaultDataSource.Factory(this, http)))
            .setLoadControl(new DefaultLoadControl.Builder().setBufferDurationsMs(3_000, 15_000, 650, 1_250)
                .setTargetBufferBytes(18 * 1024 * 1024).build()).build();
        video.setVideoSurface(videoSurface);
        video.setAudioAttributes(new androidx.media3.common.AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).build(), false);
        video.setHandleAudioBecomingNoisy(true);
        video.setVolume(muted() ? 0 : 1);
        setRepeatMode();
        video.addListener(new Player.Listener() {
            @Override public void onVideoSizeChanged(VideoSize size) {
                if (token != generation || size.height <= 0) return;
                decodedHeight = size.height;
                screen.videoAspect(token, size.width * size.pixelWidthHeightRatio / size.height);
                refreshLabels();
            }
            @Override public void onRenderedFirstFrame() {
                if (token == generation) markReady();
            }
            @Override public void onPlayerError(PlaybackException error) {
                if (token != generation || !active) return;
                android.util.Log.w("InfinityProjector", "Playback " + scene.id() + ": " + error.getErrorCodeName());
                handler.post(() -> { if (token == generation && active) fallback(); });
            }
            @Override public void onPlaybackStateChanged(int state) {
                if (token == generation && active && state == Player.STATE_ENDED) {
                    if (order() == ProjectorSettings.LOOP) video.seekTo(0);
                    else handler.post(() -> { if (token == generation && active) move(1); });
                }
            }
            @Override public void onPlayWhenReadyChanged(boolean play, int reason) {
                if (!play && token == generation && active
                    && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY) pausePlayback();
            }
        });
        video.setMediaItem(MediaItem.fromUri(variant.url()), position);
        video.prepare();
        video.setPlayWhenReady(playing);
        handler.postDelayed(timedOut, LOAD_TIMEOUT);
    }

    private void fallback() {
        handler.removeCallbacks(timedOut);
        if (!active || video == null) return;
        position = currentPosition();
        releaseVideo();
        ready = false;
        if (++variantIndex < candidates.size()) {
            showStatus(tr("Trying another encode…", "جارٍ تجربة نسخة أخرى…"));
            playVideo();
        } else {
            showError(tr("This video is unavailable. Retry, open the source, or continue.",
                "الفيديو غير متاح. أعد المحاولة أو افتح المصدر أو انتقل للمشهد التالي."));
        }
    }

    private void loadPhoto(ProjectorLibrary.Scene selected, long token) {
        File scratch = null;
        HttpURLConnection response = null;
        Bitmap bitmap = null;
        try {
            scratch = File.createTempFile("projector-photo-", ".tmp", getCacheDir());
            String source = selected.image();
            InputStream photoStream;
            if (source.startsWith("asset:///")) {
                photoStream = getAssets().open(source.substring("asset:///".length()));
            } else {
                response = (HttpURLConnection) new URL(source).openConnection();
                response.setRequestProperty("User-Agent", ProjectorLibrary.USER_AGENT);
                response.setConnectTimeout(9_000);
                response.setReadTimeout(12_000);
                if (response.getContentLengthLong() > MAX_PHOTO_BYTES) throw new IOException("Photo too large");
                photoStream = response.getInputStream();
            }
            long deadline = now() + 18_000;
            try (InputStream input = photoStream; FileOutputStream output = new FileOutputStream(scratch)) {
                byte[] buffer = new byte[16_384];
                int bytes = 0;
                for (int read; (read = input.read(buffer)) != -1;) {
                    if (Thread.currentThread().isInterrupted() || now() > deadline || (bytes += read) > MAX_PHOTO_BYTES)
                        throw new IOException("Photo cancelled or too large");
                    output.write(buffer, 0, read);
                }
            }
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(scratch.getPath(), options);
            int maxSide = Math.min(screen.maxTexture(), 1920);
            options.inSampleSize = 1;
            while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > maxSide)
                options.inSampleSize *= 2;
            options.inJustDecodeBounds = false;
            options.inPreferredConfig = Bitmap.Config.RGB_565;
            bitmap = BitmapFactory.decodeFile(scratch.getPath(), options);
            if (bitmap == null) throw new IOException("Invalid photo");
            Bitmap photo = bitmap;
            handler.post(() -> {
                if (token != generation || !active) photo.recycle();
                else screen.still(token, photo, this::markReady);
            });
        } catch (IOException | RuntimeException error) {
            if (bitmap != null) bitmap.recycle();
            handler.post(() -> {
                if (token == generation && active) showError(tr("This still scene could not load.",
                    "تعذّر تحميل هذا المشهد الثابت."));
            });
        } finally {
            if (response != null) response.disconnect();
            if (scratch != null) scratch.delete();
        }
    }

    private void markReady() {
        if (!active || ready) return;
        handler.removeCallbacks(timedOut);
        ready = true;
        failed = false;
        status.setVisibility(View.GONE);
        if (!scene.movie() && playing) {
            if (position >= stillDuration()) position = 0;
            stillSince = now();
        }
        updateAmbience();
        refreshLabels();
    }

    private void showError(String message) {
        handler.removeCallbacks(timedOut);
        failed = true;
        ready = false;
        stopAmbience();
        abandonAudioFocus();
        tab = 0;
        if (panelVisible()) renderControls(true);
        else showControls();
        showStatus(message);
        handler.removeCallbacks(hidePanel);
    }

    private void showStatus(String label) {
        status.setText(label);
        status.setVisibility(View.VISIBLE);
    }

    private void releaseVideo() {
        if (video != null) { video.release(); video = null; }
    }

    private void tick() {
        if (!active) return;
        long time = now();
        if (sleepUntil > 0 && sleepUntil <= time) { finish(); return; }
        if (ready && playing && !scene.movie() && order() != ProjectorSettings.LOOP
            && currentPosition() >= stillDuration()) move(1);
        if (ready && playing && time - lastWrite >= 12_000) savePosition();
        if (panelVisible()) refreshLabels();
        handler.postDelayed(pulse, panelVisible() ? 500 : 1000);
    }

    private void move(int direction) {
        if (queue.isEmpty() || glFailed) return;
        int index = queue.indexOf(id);
        String next;
        if (order() == ProjectorSettings.SHUFFLE && queue.size() > 1) {
            if (direction < 0) {
                if (history.isEmpty()) return;
                shuffleBag.addFirst(id);
                next = history.removeLast();
            } else {
                if (shuffleBag.isEmpty()) {
                    ArrayList<String> shuffled = new ArrayList<>(queue);
                    shuffled.remove(id);
                    Collections.shuffle(shuffled);
                    shuffleBag.addAll(shuffled);
                }
                if (history.size() >= 120) history.removeFirst();
                history.addLast(id);
                next = shuffleBag.removeFirst();
            }
        } else {
            next = queue.get(Math.floorMod(index + direction, queue.size()));
        }
        load(next, 0);
    }

    private long currentPosition() {
        if (video != null) return Math.max(0, video.getCurrentPosition());
        if (scene != null && !scene.movie() && order() == ProjectorSettings.LOOP) return 0;
        return Math.max(0, position + (stillSince != 0 ? now() - stillSince : 0));
    }
    private void savePosition() {
        if (library == null || id == null) return;
        library.savePosition(queueKey, id, currentPosition());
        lastWrite = now();
    }
    private long stillDuration() { return STILL_SECONDS[settings.global("still_duration", 1)] * 1000L; }
    private int order() { return settings.global("order", ProjectorSettings.LOOP); }
    private boolean muted() { return settings.global("muted", 0) == 1; }
    private static long now() { return SystemClock.elapsedRealtime(); }

    private void setRepeatMode() {
        if (video != null) video.setRepeatMode(queue.size() == 1 || order() == ProjectorSettings.LOOP
            ? Player.REPEAT_MODE_ONE : Player.REPEAT_MODE_OFF);
    }
    private void setOrder(int value) {
        if (scene != null && !scene.movie()) {
            position = currentPosition();
            if (stillSince > 0) stillSince = now();
        }
        settings.set("order", value);
        if (value == ProjectorSettings.LOOP) position = 0;
        shuffleBag.clear();
        history.clear();
        setRepeatMode();
    }
    private void pausePlayback() {
        playing = false;
        position = currentPosition();
        stillSince = 0;
        if (video != null) video.pause();
        if (ambience != null && ambience.isPlaying()) ambience.pause();
        savePosition();
        refreshLabels();
    }
    private void togglePlaying() {
        if (playing) {
            pausePlayback();
            abandonAudioFocus();
        } else {
            playing = true;
            requestAudioFocus();
            if (video != null) video.play();
            if (ready && scene != null && !scene.movie()) stillSince = now();
            updateAmbience();
            refreshLabels();
        }
    }
    private void requestAudioFocus() {
        if (!focusedAudio) focusedAudio = audioManager.requestAudioFocus(focusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
    }
    private void abandonAudioFocus() {
        if (focusedAudio) audioManager.abandonAudioFocusRequest(focusRequest);
        focusedAudio = false;
    }
    private void stopAmbience() {
        if (ambience != null) { ambience.release(); ambience = null; }
        ambientSource = 0;
    }
    private void updateAmbience() {
        int sound = settings.global("sound", 0);
        if (sound != ambientSource) {
            stopAmbience();
            if (sound > 0) {
                int[] tracks = {0, R.raw.projector_rain, R.raw.projector_surf, R.raw.projector_wind};
                ambience = MediaPlayer.create(this, tracks[sound]);
                if (ambience != null) {
                    ambientSource = sound;
                    ambience.setLooping(true);
                }
            }
        }
        if (ambience != null) {
            float volume = settings.global("ambient_volume", 30) / 100f;
            ambience.setVolume(volume, volume);
            if (ready && playing && !ambience.isPlaying()) ambience.start();
        }
    }

    private void applyProjection() { screen.configure(settings.setup()); }

    private int targetHeight() {
        int selected = RESOLUTIONS[settings.global("resolution", 0)];
        if (selected != 0) return selected;
        // Start from the active display mode. A selectable higher mode must be chosen deliberately.
        Display display = getWindowManager().getDefaultDisplay();
        for (Display.Mode mode : display.getSupportedModes()) {
            if (mode.getModeId() == referenceMode) return Math.min(2160, Math.min(mode.getPhysicalHeight(), mode.getPhysicalWidth()));
        }
        return 1080;
    }

    private void applyOutput() {
        Display display = getWindowManager().getDefaultDisplay();
        Display.Mode baseline = display.getMode();
        for (Display.Mode mode : display.getSupportedModes()) if (mode.getModeId() == referenceMode) baseline = mode;
        Display.Mode best = null;
        int target = RESOLUTIONS[settings.global("resolution", 0)];
        if (target > 0) {
            for (Display.Mode mode : display.getSupportedModes()) {
                if (Math.min(mode.getPhysicalHeight(), mode.getPhysicalWidth()) == target
                    && (best == null || Math.abs(mode.getRefreshRate() - baseline.getRefreshRate())
                        < Math.abs(best.getRefreshRate() - baseline.getRefreshRate()))) best = mode;
            }
        }
        WindowManager.LayoutParams attrs = getWindow().getAttributes();
        attrs.preferredDisplayModeId = best != null ? best.getModeId() : baseline.getModeId();
        getWindow().setAttributes(attrs);
    }

    private boolean panelVisible() { return controls != null && controls.getVisibility() == View.VISIBLE; }
    private void showControls() {
        if (!panelVisible()) {
            controls.setVisibility(View.VISIBLE);
            renderControls(true);
        }
        armHide();
    }
    private void dismissControls() {
        handler.removeCallbacks(hidePanel);
        controls.setVisibility(View.GONE);
        root.announceForAccessibility(tr("Controls hidden", "تم إخفاء عناصر التحكم"));
        screen.requestFocus();
        immersive();
    }
    private void armHide() {
        handler.removeCallbacks(hidePanel);
        if (panelVisible() && !failed) handler.postDelayed(hidePanel, PANEL_IDLE);
    }
    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (panelVisible()) {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) handler.removeCallbacks(hidePanel);
            if (event.getActionMasked() == MotionEvent.ACTION_UP || event.getActionMasked() == MotionEvent.ACTION_CANCEL) armHide();
        }
        return super.dispatchTouchEvent(event);
    }
    @Override public boolean dispatchGenericMotionEvent(MotionEvent event) {
        if (panelVisible()) armHide();
        return super.dispatchGenericMotionEvent(event);
    }
    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        int key = event.getKeyCode();
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        switch (key) {
            case KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                if (down && event.getRepeatCount() == 0) move(key == KeyEvent.KEYCODE_MEDIA_NEXT ? 1 : -1);
                return true;
            }
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                if (down && event.getRepeatCount() == 0
                    && (key == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || playing == (key == KeyEvent.KEYCODE_MEDIA_PAUSE))) togglePlaying();
                return true;
            }
            default -> { /* Allow standard Android focus navigation. */ }
        }
        if (!panelVisible() && (key == KeyEvent.KEYCODE_MENU || key == KeyEvent.KEYCODE_DPAD_CENTER
            || key == KeyEvent.KEYCODE_ENTER || key == KeyEvent.KEYCODE_DPAD_UP)) {
            if (!down) showControls();
            return true;
        }
        if (down && panelVisible()) armHide();
        return super.dispatchKeyEvent(event);
    }
    @Override public void onBackPressed() {
        if (panelVisible() && !failed) dismissControls();
        else finish();
    }

    private void renderControls(boolean focusTab) {
        controlsBody.removeAllViews();
        clock = playPause = sleepLabel = null;
        progress = null;
        add(text(tr("PROJECTOR EDITION", "إصدار جهاز العرض"), 13, GOLD, true), 0);
        if (scene != null) add(text(tr(scene.english(), scene.arabic()), 21, TEXT, true), 3);
        String[] tabs = {tr("Play", "تشغيل"), tr("Picture", "الصورة"), tr("Sound", "الصوت")};
        LinearLayout bar = new LinearLayout(this);
        View target = null;
        for (int i = 0; i < tabs.length; i++) {
            final int page = i;
            TextView item = button(tabs[i], i == tab, () -> { tab = page; renderControls(true); });
            item.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, -1, 1);
            if (i > 0) size.setMarginStart(dp(4));
            bar.addView(item, size);
            if (i == tab) target = item;
        }
        add(bar, 9);
        if (failed && tab == 0) {
            if (!glFailed) {
                add(button(tr("Retry scene", "أعد محاولة المشهد"), true, () -> load(id, position)), 6);
                add(button(tr("Next scene", "المشهد التالي"), false, () -> move(1)), 6);
            }
        } else if (glFailed) {
            // Leave navigation to the library available even without a GL context.
        } else if (tab == 1) buildPicture();
        else if (tab == 2) buildSound();
        else buildPlayback();
        if (scene != null) add(button(tr("Source and license", "المصدر والترخيص"), false, () -> credits(scene)), 6);
        if (!failed) add(button(tr("Hide controls", "إخفاء التحكم"), false, this::dismissControls), 6);
        add(button(tr("Back to library", "العودة للمكتبة"), false, this::finish), 6);
        if (focusTab && target != null) target.requestFocus();
        if (focusTab) controls.scrollTo(0, 0);
        refreshLabels();
    }

    private void buildPlayback() {
        clock = text("", 13, SECONDARY, false);
        add(clock, 8);
        progress = new SeekBar(this);
        progress.setMax(1000);
        progress.setContentDescription(tr("Scene position", "موضع التشغيل"));
        progress.setProgressTintList(ColorStateList.valueOf(GOLD));
        progress.setThumbTintList(ColorStateList.valueOf(GOLD));
        progress.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onStartTrackingTouch(SeekBar seek) { seeking = true; }
            @Override public void onStopTrackingTouch(SeekBar seek) { seeking = false; seekTo(seek.getProgress()); }
            @Override public void onProgressChanged(SeekBar seek, int value, boolean user) {
                if (user && !seeking) seekTo(value);
            }
        });
        add(progress, 2);
        playPause = button("", true, this::togglePlaying);
        add(playPause, 4);
        add(button(tr("Previous scene", "المشهد السابق"), false, () -> move(-1)), 5);
        add(button(tr("Next scene", "المشهد التالي"), false, () -> move(1)), 5);
        cycle(tr("Play order", "ترتيب التشغيل"), new String[]{
            tr("Loop this scene", "تكرار هذا المشهد"), tr("Sequential", "بالتسلسل"), tr("Random", "عشوائي")},
            this::order, this::setOrder);
        cycle(tr("Still duration", "مدة الصورة"), new String[]{"20 s", "60 s", "3 min", "5 min"},
            () -> settings.global("still_duration", 1), value -> settings.set("still_duration", value));
        cycle(tr("Sleep timer", "مؤقت النوم"), new String[]{tr("Off", "متوقف"), "15 min", "30 min", "60 min", "120 min"},
            () -> sleepSelection, value -> {
                sleepSelection = value;
                sleepUntil = value == 0 ? 0 : now() + SLEEP_MINUTES[value] * 60_000L;
                refreshLabels();
            });
        sleepLabel = text("", 13, SECONDARY, false);
        add(sleepLabel, 4);
        if (scene != null) {
            TextView favorite = button(favoriteLabel(), false, () -> {});
            favorite.setOnClickListener(view -> {
                library.toggleFavorite(id);
                favorite.setText(favoriteLabel());
            });
            add(favorite, 6);
        }
    }

    private String favoriteLabel() {
        return library.favorite(id) ? tr("★  Remove favorite", "★ إزالة من المفضلة") : tr("☆  Save favorite", "☆ حفظ في المفضلة");
    }

    private void buildPicture() {
        cycle(tr("Projection profile", "ملف العرض"),
            new String[]{tr("Wall", "جدار"), tr("Ceiling", "سقف")},
            () -> settings.global("profile", 0), value -> { settings.set("profile", value); applyProjection(); renderControls(true); });
        projectionCycle(tr("Framing", "ملاءمة الصورة"), "fit", 0,
            tr("Fit", "احتواء"), tr("Fill", "ملء"), tr("Stretch", "تمديد"), tr("Crop", "قص مقرّب"));
        cycle(tr("Rotation", "الدوران"), new String[]{tr("Normal (0°)", "عادي (0°)"), "90°", "180°", "270°"},
            () -> settings.get("rotation", settings.ceiling() ? 180 : 0) / 90,
            value -> { settings.tune("rotation", value * 90); applyProjection(); });
        toggle(tr("Horizontal mirror", "انعكاس أفقي"), "mirror_x");
        toggle(tr("Vertical mirror", "انعكاس عمودي"), "mirror_y");
        toggle(tr("Fisheye", "عين السمكة"), "fisheye");
        // These settings adjust the image sent to the display.
        projectionSlider(tr("Zoom", "التكبير"), "zoom", 100, 50, 250, "%");
        projectionSlider(tr("Horizontal position", "الموضع الأفقي"), "x", 0, -100, 100, "%");
        projectionSlider(tr("Vertical position", "الموضع العمودي"), "y", 0, -100, 100, "%");
        projectionSlider(tr("Image brightness", "سطوع الصورة"), "brightness", 100, 20, 180, "%");
        projectionSlider(tr("Saturation", "تشبّع الألوان"), "saturation", 100, 0, 200, "%");
        projectionSlider(tr("Contrast", "التباين"), "contrast", 100, 20, 180, "%");
        cycle(tr("Output preference", "دقة العرض المفضلة"), new String[]{tr("Auto", "تلقائي"), "720p", "1080p", "4K"},
            () -> settings.global("resolution", 0), value -> {
                long resumeAt = currentPosition();
                settings.set("resolution", value);
                applyOutput();
                if (scene != null && scene.movie()) load(id, resumeAt);
            });
        add(button(tr("Reset this profile", "إعادة ضبط ملف العرض"), false, () -> {
            settings.resetProjection();
            applyProjection();
            renderControls(true);
        }), 6);
    }

    private void buildSound() {
        cycle(tr("Video audio", "صوت الفيديو"), new String[]{tr("On", "مسموع"), tr("Muted", "مكتوم")},
            () -> settings.global("muted", 0), value -> {
                settings.set("muted", value);
                if (video != null) video.setVolume(muted() ? 0 : 1);
            });
        cycle(tr("Nature sound", "صوت الطبيعة"),
            new String[]{tr("Off", "متوقف"), tr("Rain", "مطر"), tr("Ocean surf", "أمواج البحر"), tr("Wind", "رياح")},
            () -> settings.global("sound", 0), value -> { settings.set("sound", value); updateAmbience(); });
        slider(tr("Nature volume", "مستوى صوت الطبيعة"), 0, 100, settings.global("ambient_volume", 30),
            "%", value -> { settings.set("ambient_volume", value); updateAmbience(); });
    }

    private void projectionCycle(String label, String key, int fallback, String... values) {
        cycle(label, values, () -> settings.get(key, fallback), value -> { settings.tune(key, value); applyProjection(); });
    }
    private void toggle(String label, String key) {
        projectionCycle(label, key, 0, tr("Off", "متوقف"), tr("On", "مفعّل"));
    }
    private void projectionSlider(String label, String key, int fallback, int min, int max, String unit) {
        slider(label, min, max, settings.get(key, fallback), unit, value -> {
            settings.tune(key, value);
            applyProjection();
        });
    }
    private void cycle(String label, String[] values, IntSupplier get, IntConsumer set) {
        TextView action = button(settingText(label, values[get.getAsInt()]), false, () -> {});
        action.setOnClickListener(view -> {
            int value = (get.getAsInt() + 1) % values.length;
            set.accept(value);
            action.setText(settingText(label, values[value]));
            armHide();
        });
        add(action, 6);
    }
    private void slider(String name, int min, int max, int value, String unit, IntConsumer change) {
        TextView label = text(settingText(name, value + unit), 14, TEXT, true);
        add(label, 8);
        SeekBar seek = new SeekBar(this);
        seek.setMax(max - min);
        seek.setProgress(value - min);
        seek.setKeyProgressIncrement(5);
        seek.setThumbTintList(ColorStateList.valueOf(GOLD));
        seek.setProgressTintList(ColorStateList.valueOf(GOLD));
        seek.setContentDescription(name);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onStartTrackingTouch(SeekBar bar) {}
            @Override public void onStopTrackingTouch(SeekBar bar) {}
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean user) {
                if (user) {
                    int selected = min + progress;
                    label.setText(settingText(name, selected + unit));
                    change.accept(selected);
                }
            }
        });
        add(seek, 0);
    }
    private static String settingText(String label, String value) {
        // Directional isolates keep degree signs and percentages with the value in the bilingual UI.
        return "\u2068" + label + "\u2069  ·  \u2068" + value + "\u2069";
    }

    private void seekTo(int fraction) {
        long duration = video == null ? 0 : video.getDuration();
        if (duration > 0) video.seekTo(Math.min(duration - 1, duration * fraction / 1000));
    }
    private void refreshLabels() {
        if (!panelVisible()) return;
        long duration = video == null ? 0 : Math.max(0, video.getDuration());
        if (playPause != null) playPause.setText(playing ? tr("Pause", "إيقاف مؤقت") : tr("Play", "تشغيل"));
        if (clock != null) {
            String size = decodedHeight > 0 ? " · " + decodedHeight + "p" : "";
            clock.setText(duration > 0 ? time(currentPosition()) + " / " + time(duration) + size
                : scene != null && scene.movie() ? tr("Preparing video", "جارٍ تهيئة الفيديو") : tr("Still scene", "مشهد ثابت"));
        }
        if (progress != null) {
            progress.setVisibility(duration > 0 ? View.VISIBLE : View.GONE);
            if (!seeking && duration > 0) progress.setProgress((int) Math.min(1000, currentPosition() * 1000 / duration));
        }
        if (sleepLabel != null) {
            sleepLabel.setVisibility(sleepUntil > 0 ? View.VISIBLE : View.GONE);
            if (sleepUntil > 0) sleepLabel.setText(tr("Time remaining", "الوقت المتبقي") + "  " + time(sleepUntil - now()));
        }
    }
    private static String time(long millis) {
        long seconds = Math.max(0, millis / 1000);
        if (seconds >= 3600) return String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60);
        return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60);
    }
    private void add(View view, int margin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(margin);
        controlsBody.addView(view, params);
    }
}
