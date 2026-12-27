package com.hyperos.volumecontrol.xposed.ui;

import android.app.Dialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.SparseArray;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.hyperos.volumecontrol.shared.VolumeState;
import com.hyperos.volumecontrol.xposed.StateClient;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Native-View recreation of the right-side HyperOS volume panel, with Miuix colors and
 * typography. Page one contains the four system streams with the foreground playing app right
 * after media; every further page contains more playing apps.
 */
public final class VolumeBarPanelView extends FrameLayout implements StateClient.Listener {
    private static final int[] STREAMS = new int[]{
            AudioManager.STREAM_MUSIC,
            AudioManager.STREAM_VOICE_CALL,
            AudioManager.STREAM_RING,
            AudioManager.STREAM_ALARM
    };
    private static final String[] STREAM_LABELS = new String[]{
            "媒体", "通话", "铃声", "闹钟"
    };
    private static final int[] STREAM_GLYPHS = new int[]{
            GlyphView.MEDIA, GlyphView.CALL, GlyphView.RING, GlyphView.ALARM
    };
    private static final int PAGE_SIZE = 5;

    private static final class BarSpec {
        final int stream;
        final AudioApps.AppEntry app;

        BarSpec(int stream, AudioApps.AppEntry app) {
            this.stream = stream;
            this.app = app;
        }
    }

    private static final class BarRow {
        BarSpec spec;
        MiuixVerticalSlider slider;
        TextView label;
    }

    private final Context context;
    private final Dialog dialog;
    private final Ui.Palette palette;
    private final AudioManager audioManager;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<List<BarSpec>> pages = new ArrayList<>();
    private final SparseArray<BarRow> systemRows = new SparseArray<>();

    private final LinearLayout panel;
    private final FrameLayout pageHost;
    private final LinearLayout dotsBar;
    private final GestureDetector gestureDetector;
    private final int columnWidthPx;
    private final int gapPx;

    private List<AudioPlaybackConfiguration> playbackConfigs = Collections.emptyList();
    private VolumeState lastState;
    private int currentPage = 0;
    private boolean registered = false;
    private boolean stateListenerRegistered = false;
    private volatile long internalUntil = 0L;

    private final AudioManager.AudioPlaybackCallback playbackCallback =
            new AudioManager.AudioPlaybackCallback() {
                @Override
                public void onPlaybackConfigChanged(List<AudioPlaybackConfiguration> configs) {
                    if (System.currentTimeMillis() < internalUntil) return;
                    playbackConfigs = configs == null
                            ? Collections.<AudioPlaybackConfiguration>emptyList() : configs;
                    handler.removeCallbacks(refreshRunnable);
                    handler.postDelayed(refreshRunnable, 100L);
                }
            };

    private final Runnable refreshRunnable = () -> rebuildPages(true);

    private final BroadcastReceiver volumeReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent intent) {
            if (intent == null
                    || !"android.media.VOLUME_CHANGED_ACTION".equals(intent.getAction())) {
                return;
            }
            if (System.currentTimeMillis() < internalUntil) return;
            int stream = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1);
            int value = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", -1);
            if (stream == -1 || value < 0) return;
            BarRow row = systemRows.get(stream);
            if (row == null || row.slider == null) return;
            int max = Math.max(1, audioManager.getStreamMaxVolume(stream));
            row.slider.setProgress(Math.max(0f, Math.min(1f, value / (float) max)));
        }
    };

    public VolumeBarPanelView(Context context, Dialog dialog) {
        super(context);
        this.context = context;
        this.dialog = dialog;
        this.palette = Ui.palette(context);
        this.audioManager = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        this.lastState = StateClient.get();

        int screenW = context.getResources().getDisplayMetrics().widthPixels;
        int screenH = context.getResources().getDisplayMetrics().heightPixels;
        int rootMargin = Ui.dp(context, 10f);
        int panelPad = Ui.dp(context, 12f);
        gapPx = Ui.dp(context, 6f);
        int available = screenW - 2 * rootMargin - 2 * panelPad - 5 * gapPx;
        columnWidthPx = Math.min(Ui.dp(context, 60f), Math.max(Ui.dp(context, 46f),
                available / 5));
        int panelWidth = 5 * columnWidthPx + 5 * gapPx + 2 * panelPad;
        int panelHeight = Math.min(Ui.dp(context, 340f), (int) (screenH * 0.58f));
        int dotsHeight = Ui.dp(context, 22f);

        setBackgroundColor(0x00000000);
        setClickable(true);
        setOnClickListener(v -> dismiss());

        panel = new LinearLayout(context);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setGravity(Gravity.CENTER_HORIZONTAL);
        GradientDrawable panelBg = Ui.rounded(palette.sheetBg, Ui.dp(context, 28f));
        panel.setBackground(panelBg);
        panel.setClipToOutline(true);
        panel.setClickable(true);
        panel.setOnClickListener(v -> {
        });
        panel.setPadding(panelPad, panelPad, panelPad, Ui.dp(context, 6f));
        panel.setElevation(Ui.dp(context, 8f));
        LayoutParams panelLp = new LayoutParams(panelWidth, panelHeight,
                Gravity.END | Gravity.CENTER_VERTICAL);
        panelLp.setMarginEnd(rootMargin);
        addView(panel, panelLp);

        pageHost = new FrameLayout(context);
        panel.addView(pageHost, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        dotsBar = new LinearLayout(context);
        dotsBar.setOrientation(LinearLayout.HORIZONTAL);
        dotsBar.setGravity(Gravity.CENTER);
        dotsBar.setMinimumHeight(dotsHeight);
        panel.addView(dotsBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dotsHeight));

        gestureDetector = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) {
                return true;
            }

            @Override
            public boolean onFling(MotionEvent e1, MotionEvent e2, float velocityX, float velocityY) {
                if (e1 == null || e2 == null) return false;
                float dx = e2.getX() - e1.getX();
                float dy = e2.getY() - e1.getY();
                if (Math.abs(dx) > Ui.dp(context, 42f) && Math.abs(dx) > Math.abs(dy) * 1.4f) {
                    showPage(currentPage + (dx < 0 ? 1 : -1));
                    return true;
                }
                return false;
            }
        });
        panel.setOnTouchListener((v, event) -> gestureDetector.onTouchEvent(event));

        if (audioManager != null) {
            try {
                playbackConfigs = audioManager.getActivePlaybackConfigurations();
                if (playbackConfigs == null) playbackConfigs = Collections.emptyList();
                audioManager.registerAudioPlaybackCallback(playbackCallback, handler);
                registered = true;
            } catch (Throwable ignored) {
            }
        }
        try {
            IntentFilter filter = new IntentFilter("android.media.VOLUME_CHANGED_ACTION");
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(volumeReceiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                context.registerReceiver(volumeReceiver, filter);
            }
        } catch (Throwable ignored) {
        }
        StateClient.addListener(this);
        stateListenerRegistered = true;

        rebuildPages(false);
    }

    private void dismiss() {
        try {
            if (dialog != null && dialog.isShowing()) dialog.dismiss();
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onStateChanged(VolumeState state) {
        if (state == null) return;
        VolumeState old = lastState;
        lastState = state;
        if (!state.enabled) {
            dismiss();
            return;
        }
        if (old != null && old.enabled == state.enabled && old.locked == state.locked) {
            return;
        }
        rebuildPages(true);
    }

    private void rebuildPages(boolean keepPage) {
        if (audioManager == null) return;
        pages.clear();
        VolumeState state = StateClient.get();
        lastState = state;
        List<AudioApps.AppEntry> entries = AudioApps.load(context, playbackConfigs);
        AudioApps.AppEntry foreground = null;
        for (AudioApps.AppEntry entry : entries) {
            if (entry.foreground) {
                foreground = entry;
                break;
            }
        }

        List<BarSpec> first = new ArrayList<>();
        first.add(new BarSpec(AudioManager.STREAM_MUSIC, null));
        if (foreground != null) {
            first.add(new BarSpec(-1, foreground));
        }
        first.add(new BarSpec(AudioManager.STREAM_VOICE_CALL, null));
        first.add(new BarSpec(AudioManager.STREAM_RING, null));
        first.add(new BarSpec(AudioManager.STREAM_ALARM, null));
        pages.add(first);

        List<AudioApps.AppEntry> others = new ArrayList<>();
        for (AudioApps.AppEntry entry : entries) {
            if (entry != foreground) others.add(entry);
        }
        for (int i = 0; i < others.size(); i += PAGE_SIZE) {
            List<BarSpec> page = new ArrayList<>();
            int end = Math.min(others.size(), i + PAGE_SIZE);
            for (int j = i; j < end; j++) {
                page.add(new BarSpec(-1, others.get(j)));
            }
            pages.add(page);
        }

        if (!keepPage) currentPage = 0;
        currentPage = Math.max(0, Math.min(currentPage, pages.size() - 1));
        renderCurrentPage();
        renderDots();
    }

    private void renderCurrentPage() {
        pageHost.removeAllViews();
        systemRows.clear();
        if (pages.isEmpty()) return;
        List<BarSpec> rows = pages.get(currentPage);

        LinearLayout columns = new LinearLayout(context);
        columns.setOrientation(LinearLayout.HORIZONTAL);
        columns.setGravity(Gravity.CENTER);
        for (BarSpec spec : rows) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    columnWidthPx, ViewGroup.LayoutParams.MATCH_PARENT);
            lp.leftMargin = gapPx / 2;
            lp.rightMargin = gapPx / 2;
            columns.addView(buildColumn(spec), lp);
        }
        pageHost.addView(columns, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }


    private View buildColumn(BarSpec spec) {
        Ui.Palette p = this.palette;
        LinearLayout column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setGravity(Gravity.CENTER_HORIZONTAL);
        column.setClickable(false);

        final MiuixVerticalSlider slider = new MiuixVerticalSlider(context, p);
        slider.setContentDescription(spec.app != null ? spec.app.label : STREAM_LABELS[streamIndex(spec.stream)]);
        LinearLayout.LayoutParams sliderLp = new LinearLayout.LayoutParams(
                Ui.dp(context, 28f), 0, 1f);
        sliderLp.topMargin = Ui.dp(context, 4f);
        column.addView(slider, sliderLp);

        FrameLayout iconWrap = new FrameLayout(context);
        iconWrap.setBackground(Ui.oval(p.iconBg));
        if (spec.app != null && spec.app.icon != null) {
            ImageView image = new ImageView(context);
            image.setImageDrawable(spec.app.icon);
            image.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            iconWrap.setBackground(Ui.rounded(p.iconBg, Ui.dp(context, 10f)));
            iconWrap.setClipToOutline(true);
            iconWrap.addView(image, new LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } else {
            GlyphView glyph = new GlyphView(context,
                    spec.app == null ? STREAM_GLYPHS[streamIndex(spec.stream)] : GlyphView.MEDIA,
                    p.iconTint);
            iconWrap.addView(glyph, new LayoutParams(
                    Ui.dp(context, 20f), Ui.dp(context, 20f), Gravity.CENTER));
        }
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(
                Ui.dp(context, 36f), Ui.dp(context, 36f));
        iconLp.topMargin = Ui.dp(context, 8f);
        column.addView(iconWrap, iconLp);

        TextView label = new TextView(context);
        label.setText(spec.app != null ? spec.app.label : STREAM_LABELS[streamIndex(spec.stream)]);
        label.setTextColor(p.textPrimary);
        label.setTextSize(10.5f);
        label.setTypeface(Ui.typeface(500));
        label.setIncludeFontPadding(false);
        label.setGravity(Gravity.CENTER);
        label.setSingleLine(true);
        label.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        labelLp.topMargin = Ui.dp(context, 5f);
        labelLp.leftMargin = Ui.dp(context, 2f);
        labelLp.rightMargin = Ui.dp(context, 2f);
        column.addView(label, labelLp);

        final BarRow row = new BarRow();
        row.spec = spec;
        row.slider = slider;
        row.label = label;

        if (spec.app != null) {
            final float initial = AudioApps.readVolume(audioManager, spec.app.pkg,
                    StateClient.get().appVolumes.get(spec.app.pkg));
            slider.setProgress(initial);
            slider.setListener(new MiuixVerticalSlider.Listener() {
                @Override
                public void onProgressChanged(float progress, boolean fromUser) {
                    if (!fromUser) return;
                    internalUntil = System.currentTimeMillis() + 200L;
                    AudioApps.writeVolume(audioManager, spec.app.configs, progress);
                }

                @Override
                public void onProgressFinished(float progress) {
                    internalUntil = System.currentTimeMillis() + 200L;
                    StateClient.setAppVolumeAsync(spec.app.pkg, progress);
                }
            });
        } else {
            final int stream = spec.stream;
            final int max = Math.max(1, audioManager.getStreamMaxVolume(stream));
            final int index = Math.max(0, Math.min(max, audioManager.getStreamVolume(stream)));
            slider.setProgress(index / (float) max);
            VolumeState state = StateClient.get();
            boolean mediaLocked = stream == AudioManager.STREAM_MUSIC
                    && state.enabled && state.locked;
            if (mediaLocked) {
                slider.setEnabled(false);
                label.setTextColor(p.textSecondary);
            }
            slider.setListener(new MiuixVerticalSlider.Listener() {
                @Override
                public void onProgressChanged(float progress, boolean fromUser) {
                    if (!fromUser) return;
                    VolumeState st = StateClient.get();
                    if (stream == AudioManager.STREAM_MUSIC && st.enabled && st.locked) {
                        slider.setEnabled(false);
                        return;
                    }
                    internalUntil = System.currentTimeMillis() + 200L;
                    int idx = Math.round(progress * max);
                    try {
                        audioManager.setStreamVolume(stream, idx, 0);
                    } catch (Throwable ignored) {
                    }
                }

                @Override
                public void onProgressFinished(float progress) {
                }
            });
            systemRows.put(stream, row);
        }
        return column;
    }

    private int streamIndex(int stream) {
        for (int i = 0; i < STREAMS.length; i++) {
            if (STREAMS[i] == stream) return i;
        }
        return 0;
    }

    private void renderDots() {
        dotsBar.removeAllViews();
        int count = pages.size();
        if (count <= 1) {
            dotsBar.setVisibility(View.GONE);
            return;
        }
        dotsBar.setVisibility(View.VISIBLE);
        for (int i = 0; i < count; i++) {
            View dot = new View(context);
            int size = Ui.dp(context, 6f);
            GradientDrawable shape = Ui.oval(i == currentPage
                    ? palette.accent : (palette.dark ? 0x4DFFFFFF : 0x4D000000));
            dot.setBackground(shape);
            dot.setClickable(true);
            dot.setContentDescription("第 " + (i + 1) + " 页，共 " + count + " 页");
            final int page = i;
            dot.setOnClickListener(v -> showPage(page));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
            lp.leftMargin = Ui.dp(context, 3f);
            lp.rightMargin = Ui.dp(context, 3f);
            dotsBar.addView(dot, lp);
        }
    }

    private void showPage(int page) {
        int next = Math.max(0, Math.min(pages.size() - 1, page));
        if (next == currentPage) return;
        currentPage = next;
        renderCurrentPage();
        renderDots();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        handler.removeCallbacks(refreshRunnable);
        if (registered && audioManager != null) {
            try {
                audioManager.unregisterAudioPlaybackCallback(playbackCallback);
            } catch (Throwable ignored) {
            }
            registered = false;
        }
        try {
            context.unregisterReceiver(volumeReceiver);
        } catch (Throwable ignored) {
        }
        if (stateListenerRegistered) {
            StateClient.removeListener(this);
            stateListenerRegistered = false;
        }
    }
}
