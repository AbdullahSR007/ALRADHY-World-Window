package com.alradhy.worldwindow.infinity;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

abstract class ProjectorUi extends Activity {
    static final int INK = 0xff08151c, PANEL = 0xff102731, CARD = 0xff173641, GOLD = 0xfff4ca8f;
    static final int TEXT = 0xfff3f8f6, SECONDARY = 0xffb8cdd0;
    private TvPresentation presentation;

    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(TvPresentation.localized(base));
        presentation = new TvPresentation(this);
    }
    final String tr(String en, String ar) { return presentation.choose(en, ar); }
    final int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    final int sp(int value) { return Math.round(value * presentation.scale() / 100f); }
    final LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }
    final TextView text(String label, int size, int color, boolean strong) {
        TextView view = new TextView(this);
        view.setText(label);
        view.setTextSize(sp(size));
        view.setTextColor(color);
        if (strong) view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return view;
    }
    final TextView button(String label, boolean primary, Runnable click) {
        TextView view = text(label, 15, TEXT, true);
        view.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host,
                android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName("android.widget.Button");
            }
        });
        view.setPadding(dp(14), dp(9), dp(14), dp(9));
        view.setMinHeight(dp(44));
        view.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        view.setFocusable(true);
        view.setClickable(true);
        view.setOnClickListener(v -> click.run());
        int[][] states = {{android.R.attr.state_focused}, {android.R.attr.state_pressed},
            {android.R.attr.state_hovered}, {}};
        StateListDrawable background = new StateListDrawable();
        background.addState(states[0], box(GOLD, GOLD));
        background.addState(states[1], box(GOLD, GOLD));
        background.addState(states[2], box(0xff254e59, GOLD));
        background.addState(states[3], box(primary ? 0xff324b45 : CARD, primary ? 0xffb69a71 : 0xff274753));
        view.setTextColor(new ColorStateList(states, new int[]{INK, INK, TEXT, TEXT}));
        view.setBackground(background);
        return view;
    }
    final GradientDrawable box(int color, int border) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(color);
        background.setCornerRadius(dp(12));
        background.setStroke(dp(1), border);
        return background;
    }
    final void openWeb(String url) {
        Uri uri = Uri.parse(url);
        if (!"https".equals(uri.getScheme())) return;
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, uri));
        } catch (ActivityNotFoundException failure) {
            new android.app.AlertDialog.Builder(this)
                .setTitle(tr("Open on another device", "افتح الرابط على جهاز آخر"))
                .setMessage(url).setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(tr("Copy link", "نسخ الرابط"), (dialog, which) -> {
                    getSystemService(android.content.ClipboardManager.class)
                        .setPrimaryClip(android.content.ClipData.newPlainText("INFINITY", url));
                    Toast.makeText(this, tr("Link copied", "تم نسخ الرابط"), Toast.LENGTH_SHORT).show();
                }).show();
        }
    }
    final void credits(ProjectorLibrary.Scene scene) {
        android.app.AlertDialog.Builder dialog = new android.app.AlertDialog.Builder(this)
            .setTitle(scene.title())
            .setMessage(scene.credit() + "\n" + scene.license())
            .setPositiveButton(tr("Source", "المصدر"), (d, w) -> openWeb(scene.source()))
            .setNegativeButton(android.R.string.cancel, null);
        if (!scene.licenseUrl().isEmpty()) dialog.setNeutralButton(tr("License", "الترخيص"),
            (d, w) -> openWeb(scene.licenseUrl().replaceFirst("^http:", "https:")));
        dialog.show();
    }
}
