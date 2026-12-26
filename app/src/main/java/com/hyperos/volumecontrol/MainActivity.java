package com.hyperos.volumecontrol;

import android.app.Activity;
import android.content.Intent;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Switch;
import android.widget.TextView;

import com.hyperos.volumecontrol.data.ConfigStore;
import com.hyperos.volumecontrol.shared.VolumeState;

public final class MainActivity extends Activity {
    private AudioManager audioManager;
    private ConfigStore store;
    private Switch switchEnhance;
    private Switch switchLock;
    private TextView tvModuleStatus;
    private TextView tvSystemUiStatus;
    private TextView tvSystemStatus;
    private View dotSystemUi;
    private View dotSystem;
    private TextView tvLockState;
    private boolean updating = false;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable periodicRefresh = new Runnable() {
        @Override
        public void run() {
            refreshUi();
            handler.postDelayed(this, 1200L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        store = ConfigStore.get(this);
        audioManager = (AudioManager) getSystemService(AUDIO_SERVICE);

        switchEnhance = findViewById(R.id.switch_enhance);
        switchLock = findViewById(R.id.switch_lock);
        tvModuleStatus = findViewById(R.id.tv_module_status);
        tvSystemUiStatus = findViewById(R.id.tv_systemui_status);
        tvSystemStatus = findViewById(R.id.tv_system_status);
        dotSystemUi = findViewById(R.id.dot_systemui);
        dotSystem = findViewById(R.id.dot_system);
        tvLockState = findViewById(R.id.tv_lock_state);

        findViewById(R.id.btn_about).setOnClickListener(v ->
                startActivity(new Intent(this, AboutActivity.class)));

        switchEnhance.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (updating) return;
            store.setEnabled(isChecked);
            refreshUi();
        });

        switchLock.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (updating) return;
            VolumeState state = store.snapshot();
            if (!state.enabled) {
                refreshUi();
                return;
            }
            try {
                if (isChecked) {
                    int index = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
                    int max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                    store.setLocked(true, index, max);
                } else {
                    store.setLocked(false, state.lockedIndex, state.lockedMax);
                }
            } catch (Throwable ignored) {
            }
            refreshUi();
        });
        refreshUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.removeCallbacks(periodicRefresh);
        handler.post(periodicRefresh);
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(periodicRefresh);
    }

    private void refreshUi() {
        if (store == null) return;
        VolumeState state = store.snapshot();
        updating = true;
        switchEnhance.setChecked(state.enabled);
        switchLock.setEnabled(state.enabled);
        switchLock.setAlpha(state.enabled ? 1f : 0.42f);
        switchLock.setChecked(state.enabled && state.locked);
        updating = false;

        boolean uiHooked = state.hookedSystemUi > 0L;
        boolean sysHooked = state.hookedSystem > 0L;
        bindStatus(tvSystemUiStatus, dotSystemUi, uiHooked);
        bindStatus(tvSystemStatus, dotSystem, sysHooked);

        if (!state.enabled) {
            tvModuleStatus.setText(R.string.status_standby);
            tvModuleStatus.setTextColor(getColor(R.color.text_secondary));
            tvModuleStatus.setBackgroundResource(R.drawable.bg_pill_secondary);
        } else if (uiHooked && sysHooked) {
            tvModuleStatus.setText(R.string.status_connected);
            tvModuleStatus.setTextColor(getColor(R.color.green));
            tvModuleStatus.setBackgroundResource(R.drawable.bg_pill_green);
        } else if (uiHooked || sysHooked) {
            tvModuleStatus.setText(R.string.status_standby);
            tvModuleStatus.setTextColor(getColor(R.color.accent));
            tvModuleStatus.setBackgroundResource(R.drawable.bg_chip);
        } else {
            tvModuleStatus.setText(R.string.status_disconnected);
            tvModuleStatus.setTextColor(getColor(R.color.text_secondary));
            tvModuleStatus.setBackgroundResource(R.drawable.bg_pill_secondary);
        }

        if (!state.enabled) {
            tvLockState.setText(R.string.lock_state_disabled);
        } else if (state.locked) {
            int percent = state.lockedMax > 0
                    ? Math.round(state.lockedIndex * 100f / state.lockedMax) : 0;
            tvLockState.setText(getString(R.string.lock_state_locked, percent));
        } else {
            int percent = 0;
            try {
                int idx = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
                int max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                percent = max > 0 ? Math.round(idx * 100f / max) : 0;
            } catch (Throwable ignored) {
            }
            tvLockState.setText(getString(R.string.lock_state_unlocked, percent));
        }
    }

    private void bindStatus(TextView text, View dot, boolean connected) {
        text.setText(connected ? R.string.status_connected : R.string.status_disconnected);
        text.setTextColor(getColor(connected ? R.color.green : R.color.text_secondary));
        dot.setBackgroundResource(connected ? R.drawable.bg_dot_on : R.drawable.bg_dot_off);
    }
}