package com.shahriar.vpn;

import android.app.Activity;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Build;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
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
 * Controls are built BEFORE setVideoURI so prepared/error callbacks can
 * never touch a null control; audio focus is requested/ducked/lost
 * properly (playback never starts without granted focus, permanent
 * loss abandons it, ducking restores volume); the screen is kept on
 * only while actually playing; the ticker runs only while playing;
 * fullscreen uses the
 * modern WindowInsetsController (legacy flags only below API 30).
 */
public final class VideoActivity extends Activity {
    public static final String EXTRA_RES = "res";
    public static final String EXTRA_TITLE = "title";

    private VideoView video;
    private TextView playBtn, timeLabel, titleLabel, fullBtn;
    private SeekBar seek;
    private LinearLayout controls;
    private LinearLayout topBar;
    private MediaPlayer player;
    private AudioManager audioManager;
    private AudioFocusRequest focusRequest;
    private boolean resumeAfterFocusGain = false;
    private boolean audioFocusHeld = false;
    private boolean ducked = false;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean seeking = false;
    private boolean fullscreen = false;
    private boolean wasPlaying = false;
    private int resumePos = 0;

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (video == null || seek == null || timeLabel == null) return;
            if (!seeking && video.getDuration() > 0) {
                seek.setMax(video.getDuration());
                seek.setProgress(video.getCurrentPosition());
                timeLabel.setText(Logic.formatClock(video.getCurrentPosition())
                        + " / " + Logic.formatClock(video.getDuration()));
            }
            // Ticker stops when paused/completed: no wakeups for a
            // still frame. Play/seek restarts it.
            if (video.isPlaying()) ui.postDelayed(this, 400);
        }
    };
    private void startTicker() {
        ui.removeCallbacks(ticker);
        ui.post(ticker);
    }
    private final AudioManager.OnAudioFocusChangeListener focusListener =
            change -> {
                if (video == null) return;
                if (change == AudioManager.AUDIOFOCUS_LOSS) {
                    // Permanent loss (call/other app): stop, forget
                    // resume, give focus back.
                    resumeAfterFocusGain = false;
                    wasPlaying = false;
                    if (video.isPlaying()) video.pause();
                    ui.removeCallbacks(ticker);
                    restoreVolume();
                    abandonAudioFocus();
                    updateKeepScreenOn();
                    updatePlayBtn();
                } else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                    resumeAfterFocusGain = video.isPlaying();
                    if (video.isPlaying()) video.pause();
                    ui.removeCallbacks(ticker);
                    updateKeepScreenOn();
                    updatePlayBtn();
                } else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
                    if (player != null) {
                        try { player.setVolume(0.3f, 0.3f); ducked = true; }
                        catch (Exception ignored) { }
                    }
                } else if (change == AudioManager.AUDIOFOCUS_GAIN) {
                    restoreVolume();
                    if (resumeAfterFocusGain) {
                        resumeAfterFocusGain = false;
                        video.start();
                        startTicker();
                        updateKeepScreenOn();
                        updatePlayBtn();
                    }
                }
            };
    private void restoreVolume() {
        if (ducked && player != null) {
            try { player.setVolume(1f, 1f); } catch (Exception ignored) { }
        }
        ducked = false;
    }
    /** Screen stays on only while the video is actually playing —
     *  a paused/finished guide must not drain the battery. */
    private void updateKeepScreenOn() {
        if (video != null && video.isPlaying())
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }
    private boolean requestAudioFocus() {
        try {
            if (audioManager == null)
                audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (audioManager == null) return true;
            if (focusRequest == null) {
                focusRequest = new AudioFocusRequest.Builder(
                        AudioManager.AUDIOFOCUS_GAIN)
                        .setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                                .build())
                        .setOnAudioFocusChangeListener(focusListener)
                        .build();
            }
            audioFocusHeld = audioManager.requestAudioFocus(focusRequest)
                    == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
            return audioFocusHeld;
        } catch (Exception e) {
            // Focus plumbing itself failed (not a denial): do not
            // block the guide video on it.
            audioFocusHeld = false;
            return true;
        }
    }
    private void abandonAudioFocus() {
        try {
            if (audioFocusHeld && audioManager != null && focusRequest != null)
                audioManager.abandonAudioFocusRequest(focusRequest);
        } catch (Exception ignored) { }
        audioFocusHeld = false;
        restoreVolume();
    }
    /** Start playback only with granted audio focus; on denial stay
     *  paused (never play over a call) and say so. */
    private boolean startWithFocus() {
        if (video == null) return false;
        if (!requestAudioFocus()) {
            wasPlaying = false;
            if (timeLabel != null)
                timeLabel.setText("Audio busy \u2014 tap Play again");
            updateKeepScreenOn();
            updatePlayBtn();
            return false;
        }
        video.start();
        startTicker();
        updateKeepScreenOn();
        updatePlayBtn();
        return true;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    @Override protected void onCreate(Bundle saved) {
        Ui.init(this);
        super.onCreate(saved);
        // FLAG_KEEP_SCREEN_ON is added by updateKeepScreenOn() only
        // while playing, never for a paused/finished video.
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
        FrameLayout.LayoutParams vlp = new FrameLayout.LayoutParams(-1, -1);
        vlp.gravity = Gravity.CENTER;
        root.addView(video, vlp);
        video.setOnClickListener(v -> toggleControls());

        // Top bar: back + title
        LinearLayout top = new LinearLayout(this);
        topBar = top;
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(14), dp(14), dp(14), dp(10));
        top.setBackgroundColor(0x9906070D);
        TextView back = label("‹  Back", 16, true, true);
        back.setPadding(dp(12), dp(10), dp(16), dp(10));
        back.setBackground(Ui.rounded(this, 0xFF171A29, 14));
        Ui.addRipple(back, 14);
        back.setContentDescription("Back");
        back.setOnClickListener(v -> finish());
        top.addView(back);
        titleLabel = label(title == null ? "Guide video" : title, 17, true, false);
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
                if (fromUser && timeLabel != null && video != null)
                    timeLabel.setText(Logic.formatClock(p)
                            + " / " + Logic.formatClock(video.getDuration()));
            }
            public void onStartTrackingTouch(SeekBar s) { seeking = true; }
            public void onStopTrackingTouch(SeekBar s) {
                seeking = false;
                if (video != null) {
                    video.seekTo(s.getProgress());
                    if (video.isPlaying()) startTicker();
                }
            }
        });
        controls.addView(seek, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        playBtn = label("❚❚  Pause", 16, true, true);
        playBtn.setGravity(Gravity.CENTER);
        playBtn.setPadding(dp(18), dp(13), dp(18), dp(13));
        playBtn.setBackground(Ui.gradientPill(this, Ui.ACCENT, Ui.ACCENT2, 16));
        playBtn.setTextColor(Ui.ON_ACCENT);
        Ui.addRipple(playBtn, 16);
        playBtn.setMinimumHeight(dp(52));
        playBtn.setContentDescription("Play or pause");
        playBtn.setOnClickListener(v -> {
            Ui.pressFeedback(v);
            if (video == null) return;
            if (video.isPlaying()) {
                video.pause();
                ui.removeCallbacks(ticker);
                resumeAfterFocusGain = false;
                updateKeepScreenOn();
                updatePlayBtn();
            } else {
                if (video.getDuration() > 0
                        && video.getCurrentPosition() >= video.getDuration() - 300)
                    video.seekTo(0);
                startWithFocus();
            }
        });
        row.addView(playBtn, new LinearLayout.LayoutParams(0, -2, 1.2f));
        timeLabel = label("0:00 / 0:00", 14, false, false);
        timeLabel.setGravity(Gravity.CENTER);
        row.addView(timeLabel, new LinearLayout.LayoutParams(0, -2, 1f));
        fullBtn = label("⛶  Full", 15, true, true);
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
        applyWindowInsets(root);
        // Listeners and the URI go last: every control they touch
        // already exists, so no callback can hit a null view.
        video.setOnPreparedListener(mp -> {
            player = mp;
            mp.setLooping(false);
            if (seek != null) seek.setMax(video.getDuration());
            if (resumePos > 0) video.seekTo(resumePos);
            if (wasPlaying) startWithFocus();
            else updatePlayBtn();
        });
        video.setOnCompletionListener(mp -> {
            ui.removeCallbacks(ticker);
            wasPlaying = false;
            resumeAfterFocusGain = false;
            abandonAudioFocus();
            updateKeepScreenOn();
            if (playBtn != null) playBtn.setText("\u21bb  Replay");
            if (controls != null) controls.setVisibility(View.VISIBLE);
            if (topBar != null) topBar.setVisibility(View.VISIBLE);
        });
        video.setOnErrorListener((mp, what, extra) -> {
            ui.removeCallbacks(ticker);
            wasPlaying = false;
            resumeAfterFocusGain = false;
            abandonAudioFocus();
            updateKeepScreenOn();
            if (timeLabel != null)
                timeLabel.setText("Video could not play on this phone");
            if (controls != null) controls.setVisibility(View.VISIBLE);
            if (topBar != null) topBar.setVisibility(View.VISIBLE);
            return true;
        });
        video.setVideoURI(Uri.parse(
                "android.resource://" + getPackageName() + "/" + res));
        if (fullscreen) applyFullscreen();
    }

    /** Keep top/bottom controls clear of system bars (modern insets). */
    private void applyWindowInsets(FrameLayout root) {
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int topInset = 0, bottomInset = 0;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(
                        WindowInsets.Type.systemBars());
                topInset = bars.top;
                bottomInset = bars.bottom;
            } else {
                topInset = insets.getSystemWindowInsetTop();
                bottomInset = insets.getSystemWindowInsetBottom();
            }
            if (topBar != null)
                topBar.setPadding(dp(14), dp(14) + topInset, dp(14), dp(10));
            if (controls != null)
                controls.setPadding(dp(16), dp(10), dp(16),
                        dp(18) + bottomInset);
            return insets;
        });
    }

    private TextView label(String s, float sp, boolean medium,
                           boolean clickable) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(0xFFF2F3F8);
        t.setTypeface(medium ? Ui.medium() : Ui.regular());
        // Dead labels (title, time) are not clickable/focusable: no
        // ripple, no accessibility action that does nothing.
        t.setClickable(clickable);
        t.setFocusable(clickable);
        return t;
    }

    private void updatePlayBtn() {
        if (playBtn == null || video == null) return;
        playBtn.setText(video.isPlaying() ? "\u275a\u275a  Pause" : "\u25b6  Play");
    }

    private void toggleControls() {
        if (controls == null) return;
        boolean show = controls.getVisibility() != View.VISIBLE;
        controls.setVisibility(show ? View.VISIBLE : View.GONE);
        if (topBar != null)
            topBar.setVisibility(show ? View.VISIBLE : View.GONE);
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
            if (Build.VERSION.SDK_INT >= 30) {
                WindowInsetsController ctl = getWindow().getInsetsController();
                if (ctl != null) {
                    ctl.setSystemBarsBehavior(WindowInsetsController
                            .BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                    ctl.hide(WindowInsets.Type.systemBars());
                }
            } else {
                getWindow().getDecorView().setSystemUiVisibility(
                        View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
            }
            if (fullBtn != null) fullBtn.setText("\u26f6  Exit");
        } else {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
            if (Build.VERSION.SDK_INT >= 30) {
                WindowInsetsController ctl = getWindow().getInsetsController();
                if (ctl != null) ctl.show(WindowInsets.Type.systemBars());
            } else {
                getWindow().getDecorView().setSystemUiVisibility(
                        View.SYSTEM_UI_FLAG_VISIBLE);
            }
            if (fullBtn != null) fullBtn.setText("\u26f6  Full");
        }
    }

    @Override protected void onPause() {
        // A transient-focus pause still counts as "was playing" so
        // returning to the guide resumes instead of staying frozen.
        wasPlaying = (video != null && video.isPlaying())
                || resumeAfterFocusGain;
        resumeAfterFocusGain = false;
        if (video != null) {
            resumePos = video.getCurrentPosition();
            video.pause();
        }
        ui.removeCallbacks(ticker);
        abandonAudioFocus();
        updateKeepScreenOn();
        super.onPause();
    }

    @Override protected void onResume() {
        super.onResume();
        ui.removeCallbacks(ticker);
        if (video != null && wasPlaying && video.getDuration() > 0)
            startWithFocus();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("pos", video == null ? resumePos : video.getCurrentPosition());
        out.putBoolean("playing", wasPlaying);
        out.putBoolean("full", fullscreen);
    }

    @Override public void onConfigurationChanged(
            android.content.res.Configuration newConfig) {
        // uiMode/fontScale are handled in the manifest so rotation,
        // dark-mode and font-size changes never recreate (and reset)
        // the player; refresh the theme cache for new views.
        super.onConfigurationChanged(newConfig);
        Ui.init(this);
    }

    @Override protected void onDestroy() {
        ui.removeCallbacks(ticker);
        abandonAudioFocus();
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (video != null) video.stopPlayback();
        player = null;
        super.onDestroy();
    }
}
