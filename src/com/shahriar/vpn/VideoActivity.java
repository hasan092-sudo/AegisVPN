package com.shahriar.vpn;

import android.app.Activity;
import android.content.pm.ActivityInfo;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.VideoView;

/**
 * In-app guide video player (v1.6.1). Videos are embedded in the APK
 * (res/raw, stored uncompressed for seeking) so they play fully offline.
 * Custom premium controls: play/pause, seek bar, time, fullscreen toggle,
 * tap video to show/hide controls, position survives pause/rotation.
 */
public final class VideoActivity extends Activity {
    public static final String EXTRA_RES = "res";
    public static final String EXTRA_TITLE = "title";

    private VideoView video;
    private TextView playBtn, timeLabel, titleLabel, fullBtn;
    private SeekBar seek;
    private LinearLayout controls;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean seeking = false;
    private boolean fullscreen = false;
    private boolean wasPlaying = false;
    private int resumePos = 0;

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (video != null && !seeking && video.getDuration() > 0) {
                seek.setMax(video.getDuration());
                seek.setProgress(video.getCurrentPosition());
                timeLabel.setText(Logic.formatClock(video.getCurrentPosition())
                        + " / " + Logic.formatClock(video.getDuration()));
            }
            ui.postDelayed(this, 400);
        }
    };

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    @Override protected void onCreate(Bundle saved) {
        Ui.init(this);
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (getSharedPreferences("shahriar_vpn", MODE_PRIVATE)
                .getBoolean("screenshot_protect", false))
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        int res = getIntent().getIntExtra(EXTRA_RES, R.raw.config_guide);
        String title = getIntent().getStringExtra(EXTRA_TITLE);
        if (saved != null) {
            resumePos = saved.getInt("pos", 0);
            wasPlaying = saved.getBoolean("playing", true);
            fullscreen = saved.getBoolean("full", false);
        } else {
            wasPlaying = true;
        }

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);
        video = new VideoView(this);
        video.setVideoURI(Uri.parse("android.resource://" + getPackageName() + "/" + res));
        FrameLayout.LayoutParams vlp = new FrameLayout.LayoutParams(-1, -1);
        vlp.gravity = Gravity.CENTER;
        root.addView(video, vlp);
        video.setOnClickListener(v -> toggleControls());
        video.setOnPreparedListener(mp -> {
            mp.setLooping(false);
            seek.setMax(video.getDuration());
            if (resumePos > 0) video.seekTo(resumePos);
            if (wasPlaying) video.start();
            updatePlayBtn();
        });
        video.setOnCompletionListener(mp -> {
            playBtn.setText("↻  Replay");
            controls.setVisibility(View.VISIBLE);
        });
        video.setOnErrorListener((mp, what, extra) -> {
            timeLabel.setText("Video could not play on this phone");
            controls.setVisibility(View.VISIBLE);
            return true;
        });

        // Top bar: back + title
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(14), dp(14), dp(14), dp(10));
        top.setBackgroundColor(0x9906070D);
        TextView back = label("‹  Back", 16, true);
        back.setPadding(dp(12), dp(10), dp(16), dp(10));
        back.setBackground(Ui.rounded(this, 0xFF171A29, 14));
        Ui.addRipple(back, 14);
        back.setContentDescription("Back");
        back.setOnClickListener(v -> finish());
        top.addView(back);
        titleLabel = label(title == null ? "Guide video" : title, 17, true);
        titleLabel.setPadding(dp(14), 0, 0, 0);
        top.addView(titleLabel, new LinearLayout.LayoutParams(0, -2, 1f));
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(-1, -2);
        tlp.gravity = Gravity.TOP;
        root.addView(top, tlp);

        // Bottom controls: seek + play/time/fullscreen
        controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.VERTICAL);
        controls.setPadding(dp(16), dp(10), dp(16), dp(18));
        controls.setBackgroundColor(0x9906070D);
        seek = new SeekBar(this);
        seek.setContentDescription("Seek");
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (fromUser) timeLabel.setText(Logic.formatClock(p)
                        + " / " + Logic.formatClock(video.getDuration()));
            }
            public void onStartTrackingTouch(SeekBar s) { seeking = true; }
            public void onStopTrackingTouch(SeekBar s) {
                seeking = false;
                video.seekTo(s.getProgress());
            }
        });
        controls.addView(seek, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        playBtn = label("❚❚  Pause", 16, true);
        playBtn.setGravity(Gravity.CENTER);
        playBtn.setPadding(dp(18), dp(13), dp(18), dp(13));
        playBtn.setBackground(Ui.gradientPill(this, Ui.ACCENT, Ui.ACCENT2, 16));
        playBtn.setTextColor(Ui.ON_ACCENT);
        Ui.addRipple(playBtn, 16);
        playBtn.setMinimumHeight(dp(52));
        playBtn.setContentDescription("Play or pause");
        playBtn.setOnClickListener(v -> {
            Ui.pressFeedback(v);
            if (video.isPlaying()) video.pause();
            else {
                if (video.getDuration() > 0
                        && video.getCurrentPosition() >= video.getDuration() - 300)
                    video.seekTo(0);
                video.start();
            }
            updatePlayBtn();
        });
        row.addView(playBtn, new LinearLayout.LayoutParams(0, -2, 1.2f));
        timeLabel = label("0:00 / 0:00", 14, false);
        timeLabel.setGravity(Gravity.CENTER);
        row.addView(timeLabel, new LinearLayout.LayoutParams(0, -2, 1f));
        fullBtn = label("⛶  Full", 15, true);
        fullBtn.setGravity(Gravity.CENTER);
        fullBtn.setPadding(dp(14), dp(13), dp(14), dp(13));
        fullBtn.setBackground(Ui.rounded(this, 0xFF171A29, 16));
        Ui.addRipple(fullBtn, 16);
        fullBtn.setMinimumHeight(dp(52));
        fullBtn.setContentDescription("Fullscreen");
        fullBtn.setOnClickListener(v -> { Ui.pressFeedback(v); toggleFullscreen(); });
        row.addView(fullBtn, new LinearLayout.LayoutParams(0, -2, 0.8f));
        controls.addView(row);
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(-1, -2);
        clp.gravity = Gravity.BOTTOM;
        root.addView(controls, clp);
        setContentView(root);
        if (fullscreen) applyFullscreen();
        ui.post(ticker);
    }

    private TextView label(String s, float sp, boolean medium) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(0xFFF2F3F8);
        t.setTypeface(medium ? Ui.medium() : Ui.regular());
        t.setClickable(true);
        return t;
    }

    private void updatePlayBtn() {
        playBtn.setText(video.isPlaying() ? "❚❚  Pause" : "▶  Play");
    }

    private void toggleControls() {
        boolean show = controls.getVisibility() != View.VISIBLE;
        controls.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show && !Ui.reducedMotion(this)) {
            controls.setAlpha(0f);
            controls.animate().alpha(1f).setDuration(Logic.MOTION_MICRO_MS)
                    .setInterpolator(Ui.effects()).start();
        }
    }

    private void toggleFullscreen() {
        fullscreen = !fullscreen;
        applyFullscreen();
    }

    private void applyFullscreen() {
        if (fullscreen) {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
            fullBtn.setText("⛶  Exit");
        } else {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
            fullBtn.setText("⛶  Full");
        }
    }

    @Override protected void onPause() {
        wasPlaying = video != null && video.isPlaying();
        if (video != null) {
            resumePos = video.getCurrentPosition();
            video.pause();
        }
        ui.removeCallbacks(ticker);
        super.onPause();
    }

    @Override protected void onResume() {
        super.onResume();
        ui.removeCallbacks(ticker);
        ui.post(ticker);
        if (video != null && wasPlaying && video.getDuration() > 0) {
            video.start();
            updatePlayBtn();
        }
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("pos", video == null ? resumePos : video.getCurrentPosition());
        out.putBoolean("playing", wasPlaying);
        out.putBoolean("full", fullscreen);
    }

    @Override protected void onDestroy() {
        ui.removeCallbacks(ticker);
        if (video != null) video.stopPlayback();
        super.onDestroy();
    }
}
