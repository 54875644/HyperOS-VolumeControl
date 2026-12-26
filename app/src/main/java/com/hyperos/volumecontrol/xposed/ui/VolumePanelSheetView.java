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
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.hyperos.volumecontrol.shared.VolumeState;
import com.hyperos.volumecontrol.xposed.StateClient;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Custom bottom sheet shown from the system volume panel's three-dot entry.
 *
 * <p>Page 1 contains the four native streams with the foreground playing app inserted right after
 * media. Other currently playing apps are paginated after page 1. App sliders call the system's
 * native per-app player-volume API; there is no custom audio engine.</p>
 */
public final class VolumePanelSheetView extends FrameLayout implements StateClient.Listener {
    private static final int[] STREAMS = new int[]{
            AudioManager.STREAM_MUSIC,
            AudioManager.STREAM_VOICE_CALL,
            AudioManager.STREAM_RING,
            AudioManager.STREAM_ALARM
    };
    private static final String[] STREAM_LABELS = new String[]{
            "媒体音量", "通话音量", "铃声音量", "闹钟音量"
    };
    private static final int[] STREAM_GLYPHS = new int[]{
            GlyphView.MEDIA, GlyphView.CALL, GlyphView.RING, GlyphView.ALARM
    };
    private static final int PAGE_SIZE = 5;

    private static final class RowSpec {
        final int stream;
        final AudioApps.AppEntry app;

        RowSpec(int stream, AudioApps.AppEntry app) {
            this.stream = stream;
            this.app = app;
        }
    }

    private static final class StreamRow {
        int stream;
        int max;
        MiuixSeekBar slider;
        TextView percent;
    }

    private final Context context;
    private final Dialog dialog;
    private final Ui.Palette p;
    private final AudioManager audioManager;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final int rowHeight;
    private final int sheetRadius;
    private final int baseFooterBottom;

    private final LinearLayout sheet;
    private final FrameLayout pageHost;
    private final LinearLayout footer;
    private final FrameLayout prevButton;
    private final FrameLayout nextButton;
    private final TextView pageLabel;

    private final List<List<RowSpec>> pages = new ArrayList<>();
    private final SparseArray<StreamRow> streamRows = new SparseArray<>();
    private final Set<Long> appliedConfigIds = new HashSet<>();
    private final GestureDetector gestureDetector;

    private List<AudioPlaybackConfiguration> playbackConfigs = Collections.emptyList();
    private int currentPage = 0;
    private int navInsetBottom = 0;
    private boolean registered = false;
    private boolean stateListenerRegistered = false;
    private volatile long internalUntil = 0L;
    private VolumeState lastState;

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
            if (intent == null || !"android.media.VOLUME_CHANGED_ACTION".equals(intent.getAction())) return;
            int stream = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1);
            int value = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", -1);
            if (stream == -1 || value < 0) return;
            StreamRow row = streamRows.get(stream);
            if (row == null || row.max <= 0) return;
            float progress = Math.max(0f, Math.min(100f, value * 100f / row.max));
            row.slider.setProgress(progress);
            if (row.slider.isEnabled()) {
                row.percent.setText(Math.round(progress) + "%");
            }
        }
    };

    public VolumePanelSheetView(Context context, Dialog dialog) {
        super(context);
        this.context = context;
        this.dialog = dialog;
        this.p = Ui.palette(context);
        this.audioManager = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        this.lastState = StateClient.get();
        this.sheetRadius = Ui.dp(context, 28f);
        this.baseFooterBottom = Ui.dp(context, 12f);
        int screenH = context.getResources().getDisplayMetrics().heightPixels;
        int cap = Math.max(Ui.dp(context, 54f), (int) ((screenH * 0.78f - Ui.dp(context, 156f)) / 5f));
        this.rowHeight = Math.min(Ui.dp(context, 72f), cap);

        setBackgroundColor(0x99000000);
        setClickable(true);
        setOnClickListener(v -> dismiss());

        sheet = new LinearLayout(context);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setGravity(Gravity.CENTER_HORIZONTAL);
        GradientDrawable sheetBg = Ui.topRounded(p.sheetBg, sheetRadius);
        sheet.setBackground(sheetBg);
        sheet.setClipToOutline(true);
        sheet.setClickable(true);
        sheet.setOnClickListener(v -> {
        });
        LayoutParams sheetLp = new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        addView(sheet, sheetLp);

        // Drag handle.
        View handle = new View(context);
        handle.setBackground(Ui.rounded(p.handle, Ui.dp(context, 2f)));
        LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(
                Ui.dp(context, 36f), Ui.dp(context, 4f));
        handleLp.topMargin = Ui.dp(context, 10f);
        sheet.addView(handle, handleLp);

        // Header.
        LinearLayout header = new LinearLayout(context);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(Ui.dp(context, 20f), Ui.dp(context, 8f),
                Ui.dp(context, 16f), Ui.dp(context, 8f));
        LinearLayout titleCol = new LinearLayout(context);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(context);
        title.setText("音量控制");
        title.setTextColor(p.textPrimary);
        title.setTextSize(22f);
        title.setTypeface(Ui.typeface(600));
        title.setIncludeFontPadding(false);
        titleCol.addView(title);
        TextView subtitle = new TextView(context);
        subtitle.setText("系统音量 · 分应用媒体音量");
        subtitle.setTextColor(p.textSecondary);
        subtitle.setTextSize(12f);
        subtitle.setIncludeFontPadding(false);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = Ui.dp(context, 4f);
        titleCol.addView(subtitle, subLp);
        header.addView(titleCol, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        FrameLayout close = new FrameLayout(context);
        close.setBackground(Ui.ripple(Ui.alpha(p.textPrimary, 0.12f),
                Ui.oval(p.controlBg)));
        close.setClickable(true);
        GlyphView closeGlyph = new GlyphView(context, GlyphView.CLOSE, p.textSecondary);
        close.addView(closeGlyph, new LayoutParams(Ui.dp(context, 16f), Ui.dp(context, 16f), Gravity.CENTER));
        close.setOnClickListener(v -> dismiss());
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(
                Ui.dp(context, 36f), Ui.dp(context, 36f));
        header.addView(close, closeLp);
        sheet.addView(header);

        // Page host.
        pageHost = new FrameLayout(context);
        int hostPad = Ui.dp(context, 16f);
        pageHost.setPadding(hostPad, 0, hostPad, Ui.dp(context, 4f));
        sheet.addView(pageHost, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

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
                if (Math.abs(dx) > Ui.dp(context, 56f) && Math.abs(dx) > Math.abs(dy) * 1.5f) {
                    if (dx < 0) {
                        showPage(currentPage + 1);
                    } else {
                        showPage(currentPage - 1);
                    }
                    return true;
                }
                return false;
            }
        });
        pageHost.setOnTouchListener((v, event) -> gestureDetector.onTouchEvent(event));

        // Footer with page arrows.
        footer = new LinearLayout(context);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER);
        footer.setPadding(0, Ui.dp(context, 8f), 0, baseFooterBottom);
        prevButton = makeNavButton(GlyphView.CHEVRON_LEFT);
        nextButton = makeNavButton(GlyphView.CHEVRON_RIGHT);
        pageLabel = new TextView(context);
        pageLabel.setTextColor(p.textSecondary);
        pageLabel.setTextSize(13f);
        pageLabel.setTypeface(Ui.typeface(500));
        pageLabel.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams pageLabelLp = new LinearLayout.LayoutParams(
                Ui.dp(context, 68f), ViewGroup.LayoutParams.WRAP_CONTENT);
        footer.addView(prevButton, new LinearLayout.LayoutParams(
                Ui.dp(context, 34f), Ui.dp(context, 34f)));
        footer.addView(pageLabel, pageLabelLp);
        footer.addView(nextButton, new LinearLayout.LayoutParams(
                Ui.dp(context, 34f), Ui.dp(context, 34f)));
        sheet.addView(footer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        prevButton.setOnClickListener(v -> showPage(currentPage - 1));
        nextButton.setOnClickListener(v -> showPage(currentPage + 1));

        setOnApplyWindowInsetsListener((v, insets) -> {
            int bottom;
            if (Build.VERSION.SDK_INT >= 30) {
                bottom = insets.getInsets(WindowInsets.Type.navigationBars()).bottom;
            } else {
                bottom = insets.getSystemWindowInsetBottom();
            }
            if (bottom != navInsetBottom) {
                navInsetBottom = bottom;
                sheet.setPadding(0, 0, 0, navInsetBottom);
            }
            return insets;
        });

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

    private FrameLayout makeNavButton(int glyphType) {
        FrameLayout button = new FrameLayout(context);
        button.setBackground(Ui.ripple(Ui.alpha(p.textPrimary, 0.10f), Ui.oval(p.controlBg)));
        button.setClickable(true);
        GlyphView glyph = new GlyphView(context, glyphType, p.textPrimary);
        button.addView(glyph, new LayoutParams(Ui.dp(context, 16f), Ui.dp(context, 16f), Gravity.CENTER));
        return button;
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
        VolumeState state = StateClient.get();
        lastState = state;
        List<AudioApps.AppEntry> entries = AudioApps.load(context, playbackConfigs);
        applyStoredVolumes(entries, state);

        pages.clear();
        List<RowSpec> first = new ArrayList<>();
        first.add(new RowSpec(AudioManager.STREAM_MUSIC, null));
        if (!entries.isEmpty()) {
            first.add(new RowSpec(-1, entries.get(0)));
        }
        first.add(new RowSpec(AudioManager.STREAM_VOICE_CALL, null));
        first.add(new RowSpec(AudioManager.STREAM_RING, null));
        first.add(new RowSpec(AudioManager.STREAM_ALARM, null));
        pages.add(first);

        List<AudioApps.AppEntry> others = entries.size() > 1
                ? entries.subList(1, entries.size()) : Collections.<AudioApps.AppEntry>emptyList();
        for (int i = 0; i < others.size(); i += PAGE_SIZE) {
            List<RowSpec> page = new ArrayList<>();
            int end = Math.min(others.size(), i + PAGE_SIZE);
            for (int j = i; j < end; j++) {
                page.add(new RowSpec(-1, others.get(j)));
            }
            pages.add(page);
        }

        if (!keepPage) currentPage = 0;
        currentPage = Math.max(0, Math.min(currentPage, pages.size() - 1));
        renderCurrentPage();
    }

    private void applyStoredVolumes(List<AudioApps.AppEntry> entries, VolumeState state) {
        if (audioManager == null || entries.isEmpty()) return;
        for (AudioApps.AppEntry entry : entries) {
            Float stored = state.appVolumes.get(entry.pkg);
            if (stored == null) continue;
            boolean hasNew = false;
            for (AudioPlaybackConfiguration config : entry.configs) {
                long key = ((long) entry.pkg.hashCode() << 32)
                        ^ (AudioApps.playerId(config) & 0xFFFFFFFFL);
                if (appliedConfigIds.add(key)) {
                    hasNew = true;
                }
            }
            if (hasNew) {
                internalUntil = System.currentTimeMillis() + 250L;
                AudioApps.writeVolume(audioManager, entry.configs, stored);
            }
        }
    }

    private void renderCurrentPage() {
        pageHost.removeAllViews();
        streamRows.clear();
        if (pages.isEmpty()) return;
        List<RowSpec> rows = pages.get(currentPage);
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.rounded(p.cardBg, Ui.dp(context, 24f)));
        card.setClipToOutline(true);
        card.setPadding(0, Ui.dp(context, 6f), 0, Ui.dp(context, 6f));

        for (int i = 0; i < rows.size(); i++) {
            if (i > 0) {
                View divider = new View(context);
                divider.setBackgroundColor(p.divider);
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Ui.dp(context, 0.7f)));
                dlp.leftMargin = Ui.dp(context, 66f);
                dlp.rightMargin = Ui.dp(context, 16f);
                card.addView(divider, dlp);
            }
            RowSpec spec = rows.get(i);
            View row = spec.app != null ? buildAppRow(spec.app) : buildStreamRow(spec.stream);
            card.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, rowHeight));
        }
        pageHost.addView(card, new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        updateFooter();
    }

    private void updateFooter() {
        int count = Math.max(1, pages.size());
        if (count <= 1) {
            footer.setVisibility(View.GONE);
            return;
        }
        footer.setVisibility(View.VISIBLE);
        pageLabel.setText((currentPage + 1) + " / " + count);
        boolean canPrev = currentPage > 0;
        boolean canNext = currentPage < count - 1;
        prevButton.setEnabled(canPrev);
        prevButton.setAlpha(canPrev ? 1f : 0.28f);
        nextButton.setEnabled(canNext);
        nextButton.setAlpha(canNext ? 1f : 0.28f);
    }

    private void showPage(int page) {
        int next = Math.max(0, Math.min(pages.size() - 1, page));
        if (next == currentPage) return;
        currentPage = next;
        renderCurrentPage();
    }

    private int streamLabelIndex(int stream) {
        for (int i = 0; i < STREAMS.length; i++) {
            if (STREAMS[i] == stream) return i;
        }
        return -1;
    }

    private View buildStreamRow(int stream) {
        Ui.Palette p = this.p;
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(context, 14f), 0, Ui.dp(context, 14f), 0);

        int labelIdx = Math.max(0, streamLabelIndex(stream));
        FrameLayout iconWrap = new FrameLayout(context);
        iconWrap.setBackground(Ui.oval(p.iconBg));
        GlyphView glyph = new GlyphView(context, STREAM_GLYPHS[labelIdx], p.iconTint);
        iconWrap.addView(glyph, new LayoutParams(Ui.dp(context, 21f), Ui.dp(context, 21f), Gravity.CENTER));
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(
                Ui.dp(context, 40f), Ui.dp(context, 40f));
        row.addView(iconWrap, iconLp);

        LinearLayout textCol = new LinearLayout(context);
        textCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        colLp.leftMargin = Ui.dp(context, 12f);
        row.addView(textCol, colLp);

        LinearLayout top = new LinearLayout(context);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(context);
        title.setText(STREAM_LABELS[labelIdx]);
        title.setTextColor(p.textPrimary);
        title.setTextSize(15.5f);
        title.setTypeface(Ui.typeface(500));
        title.setIncludeFontPadding(false);
        title.setSingleLine(true);
        top.addView(title, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        VolumeState state = StateClient.get();
        boolean mediaLocked = stream == AudioManager.STREAM_MUSIC && state.enabled && state.locked;
        GlyphView lockGlyph = null;
        if (stream == AudioManager.STREAM_MUSIC) {
            lockGlyph = new GlyphView(context, GlyphView.LOCK, p.textSecondary);
            lockGlyph.setVisibility(mediaLocked ? View.VISIBLE : View.GONE);
            LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(
                    Ui.dp(context, 14f), Ui.dp(context, 14f));
            glp.leftMargin = Ui.dp(context, 5f);
            top.addView(lockGlyph, glp);
        }
        TextView percent = new TextView(context);
        percent.setTextColor(p.textSecondary);
        percent.setTextSize(13f);
        percent.setTypeface(Ui.typeface(500));
        percent.setIncludeFontPadding(false);
        percent.setGravity(Gravity.END);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.leftMargin = Ui.dp(context, 6f);
        top.addView(percent, plp);
        textCol.addView(top, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        MiuixSeekBar slider = new MiuixSeekBar(context, p);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(context, 30f));
        slp.topMargin = Ui.dp(context, 1f);
        textCol.addView(slider, slp);

        int max = Math.max(1, audioManager.getStreamMaxVolume(stream));
        int current = Math.max(0, Math.min(max, audioManager.getStreamVolume(stream)));
        float progress = current * 100f / max;
        slider.setProgress(progress);
        percent.setText(mediaLocked ? "已锁定 " + Math.round(progress) + "%" : Math.round(progress) + "%");
        if (mediaLocked) {
            slider.setEnabled(false);
            row.setAlpha(0.68f);
        }

        final int streamType = stream;
        final int maxVol = max;
        slider.setListener(new MiuixSeekBar.Listener() {
            @Override
            public void onProgressChanged(float pr, boolean fromUser) {
                if (!fromUser) return;
                VolumeState st = StateClient.get();
                if (streamType == AudioManager.STREAM_MUSIC && st.enabled && st.locked) {
                    slider.setEnabled(false);
                    return;
                }
                int idx = Math.round(pr * maxVol / 100f);
                try {
                    audioManager.setStreamVolume(streamType, idx, 0);
                } catch (Throwable ignored) {
                }
                percent.setText(Math.round(pr) + "%");
            }

            @Override
            public void onProgressFinished(float pr) {
            }
        });

        StreamRow sr = new StreamRow();
        sr.stream = streamType;
        sr.max = maxVol;
        sr.slider = slider;
        sr.percent = percent;
        streamRows.put(streamType, sr);
        return row;
    }

    private View buildAppRow(AudioApps.AppEntry entry) {
        Ui.Palette p = this.p;
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(context, 14f), 0, Ui.dp(context, 14f), 0);

        FrameLayout iconWrap = new FrameLayout(context);
        iconWrap.setBackground(Ui.rounded(p.iconBg, Ui.dp(context, 12f)));
        iconWrap.setClipToOutline(true);
        if (entry.icon != null) {
            ImageView image = new ImageView(context);
            image.setImageDrawable(entry.icon);
            image.setScaleType(ImageView.ScaleType.FIT_CENTER);
            image.setClipToOutline(true);
            iconWrap.addView(image, new LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } else {
            GlyphView glyph = new GlyphView(context, GlyphView.MEDIA, p.iconTint);
            iconWrap.addView(glyph, new LayoutParams(
                    Ui.dp(context, 21f), Ui.dp(context, 21f), Gravity.CENTER));
        }
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(
                Ui.dp(context, 40f), Ui.dp(context, 40f));
        row.addView(iconWrap, iconLp);

        LinearLayout textCol = new LinearLayout(context);
        textCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        colLp.leftMargin = Ui.dp(context, 12f);
        row.addView(textCol, colLp);

        LinearLayout top = new LinearLayout(context);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(context);
        title.setText(entry.label);
        title.setTextColor(p.textPrimary);
        title.setTextSize(15.5f);
        title.setTypeface(Ui.typeface(500));
        title.setIncludeFontPadding(false);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        top.addView(title, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (entry.foreground) {
            TextView chip = new TextView(context);
            chip.setText("前台");
            chip.setTextColor(p.chipText);
            chip.setTextSize(10.5f);
            chip.setTypeface(Ui.typeface(600));
            chip.setIncludeFontPadding(false);
            chip.setPadding(Ui.dp(context, 6f), Ui.dp(context, 2f),
                    Ui.dp(context, 6f), Ui.dp(context, 2f));
            chip.setBackground(Ui.rounded(p.chipBg, Ui.dp(context, 8f)));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.leftMargin = Ui.dp(context, 6f);
            top.addView(chip, clp);
        }

        TextView percent = new TextView(context);
        percent.setTextColor(p.textSecondary);
        percent.setTextSize(13f);
        percent.setTypeface(Ui.typeface(500));
        percent.setIncludeFontPadding(false);
        percent.setGravity(Gravity.END);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.leftMargin = Ui.dp(context, 6f);
        top.addView(percent, plp);
        textCol.addView(top, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        MiuixSeekBar slider = new MiuixSeekBar(context, p);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(context, 30f));
        slp.topMargin = Ui.dp(context, 1f);
        textCol.addView(slider, slp);

        VolumeState state = StateClient.get();
        float initial = AudioApps.readVolume(audioManager, entry.pkg, state.appVolumes.get(entry.pkg));
        slider.setProgress(initial * 100f);
        percent.setText(Math.round(initial * 100f) + "%");

        slider.setListener(new MiuixSeekBar.Listener() {
            @Override
            public void onProgressChanged(float pr, boolean fromUser) {
                if (!fromUser) return;
                float value = Math.max(0f, Math.min(1f, pr / 100f));
                percent.setText(Math.round(value * 100f) + "%");
                internalUntil = System.currentTimeMillis() + 200L;
                AudioApps.writeVolume(audioManager, entry.configs, value);
            }

            @Override
            public void onProgressFinished(float pr) {
                float value = Math.max(0f, Math.min(1f, pr / 100f));
                StateClient.setAppVolumeAsync(entry.pkg, value);
            }
        });
        return row;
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