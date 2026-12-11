package jp.zundamon.news;

import android.Manifest;
import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextClock;
import android.widget.TextView;

import androidx.core.content.ContextCompat;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.Player;
import androidx.media3.session.MediaController;
import androidx.media3.session.SessionToken;

import com.google.common.util.concurrent.ListenableFuture;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 画面は1枚だけ。上に「いま選んでいる回」の大きな再生ボタン、下に過去の回の一覧。
 */
public class MainActivity extends Activity {
    public static final String EXTRA_AUTOPLAY = "jp.zundamon.news.AUTOPLAY";
    static final String EXTRA_TEST_NOTIFY = "jp.zundamon.news.TEST_NOTIFY";
    /** 画面が出ているあいだは新着通知を出さない */
    static volatile boolean visible = false;

    private static final float[] SPEEDS = {1.0f, 1.2f, 1.4f, 1.6f, 1.8f, 2.0f};
    private static final int GREEN = 0xFF5DAA3A, GREEN_LIGHT = 0xFFE3F1D8, BG = 0xFFF4F8EF,
            TEXT = 0xFF1E2A1A, SUB = 0xFF6B7A63, CARD = 0xFFFFFFFF;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();

    private ListenableFuture<MediaController> controllerFuture;
    private MediaController controller;

    private List<Episode> episodes = new ArrayList<>();
    private Episode selected;
    private boolean autoplay;
    private boolean userSeeking;
    private boolean summaryExpanded;

    private TextView tvDate, tvTitle, tvSummary, tvStatus, tvPos, tvDur, tvNotice, btnSpeed, batteryBanner;
    private SeekBar seek;
    private ImageButton btnPlay;
    private TextView tvWeatherIcon, tvWeatherMain, tvWeatherTemp, tvWeatherDiff, tvWeatherComment;

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            updateProgress();
            ui.postDelayed(this, 500);
        }
    };

    private final Player.Listener playerListener = new Player.Listener() {
        @Override public void onEvents(Player player, Player.Events events) {
            if (events.containsAny(Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION,
                    Player.EVENT_PLAYBACK_STATE_CHANGED)) {
                render();
            }
        }
    };

    // ---------------------------------------------------------------- lifecycle

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(buildUi());
        autoplay = getIntent().getBooleanExtra(EXTRA_AUTOPLAY, false);

        CheckWorker.createChannel(this);
        CheckWorker.schedule(this);
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this,
                Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }

        episodes = new ArrayList<>(Feed.cached(this));
        if (!episodes.isEmpty()) selected = episodes.get(0);
        render();
        refresh();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent.getBooleanExtra(EXTRA_TEST_NOTIFY, false)) startNotifyTest();
        if (intent.getBooleanExtra(EXTRA_AUTOPLAY, false)) {
            autoplay = true;
            episodes = new ArrayList<>(Feed.cached(this));
            tryAutoplay();
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        SessionToken token = new SessionToken(this, new ComponentName(this, PlaybackService.class));
        controllerFuture = new MediaController.Builder(this, token).buildAsync();
        controllerFuture.addListener(() -> {
            try {
                controller = controllerFuture.get();
            } catch (Exception e) {
                tvNotice.setText("再生の準備に失敗したのだ…");
                return;
            }
            controller.addListener(playerListener);
            MediaItem cur = controller.getCurrentMediaItem();
            if (cur != null) {
                Episode e = find(cur.mediaId);
                if (e != null) selected = e;
            }
            render();
            tryAutoplay();
        }, ContextCompat.getMainExecutor(this));
        ui.post(ticker);
    }

    @Override
    protected void onResume() {
        super.onResume();
        visible = true;
        PowerManager pm = getSystemService(PowerManager.class);
        boolean exempt = pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        batteryBanner.setVisibility(exempt ? View.GONE : View.VISIBLE);
        render();
        loadWeather();
    }

    @Override
    protected void onPause() {
        visible = false;
        super.onPause();
    }

    @Override
    protected void onStop() {
        ui.removeCallbacks(ticker);
        if (controller != null) controller.removeListener(playerListener);
        MediaController.releaseFuture(controllerFuture);
        controller = null;
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        io.shutdown();
        super.onDestroy();
    }

    private void startNotifyTest() {
        Prefs.setLastNotified(this, "");
        CheckWorker.testSoon(this);
        android.widget.Toast.makeText(this, "20秒後に通知テストするのだ。ホームに戻って待つのだ", android.widget.Toast.LENGTH_LONG).show();
    }

    // ---------------------------------------------------------------- data

    private void refresh() {
        tvNotice.setText("新しい回を確認中…");
        io.execute(() -> {
            List<Episode> eps = null;
            try {
                eps = Feed.refresh(this);
            } catch (Exception ignored) {
            }
            final List<Episode> result = eps;
            ui.post(() -> onFeed(result));
            if (eps != null) {
                Episode latest = eps.get(0);
                Prefs.setLastNotified(this, latest.guid); // 画面で見たので通知はいらない
                try {
                    Feed.download(this, latest);
                } catch (Exception ignored) {
                }
                Feed.cleanup(this, eps);
                ui.post(this::render);
            }
        });
    }

    private void onFeed(List<Episode> eps) {
        if (isFinishing()) return;
        if (eps == null) {
            tvNotice.setText(episodes.isEmpty() ? "ニュースを取得できなかったのだ…　電波を確認してほしいのだ"
                    : "オフラインなのだ（前回の一覧を表示中）");
        } else {
            tvNotice.setText("");
            episodes = new ArrayList<>(eps);
            boolean busy = controller != null && controller.getCurrentMediaItem() != null && controller.isPlaying();
            if (!busy || selected == null || find(selected.guid) == null) selected = episodes.get(0);
        }
        render();
        tryAutoplay();
    }

    private Episode find(String guid) {
        for (Episode e : episodes) if (e.guid.equals(guid)) return e;
        return null;
    }

    // ---------------------------------------------------------------- playback

    private void tryAutoplay() {
        if (!autoplay || controller == null || episodes.isEmpty()) return;
        autoplay = false;
        selected = episodes.get(0);
        play(selected);
    }

    private boolean isCurrent(Episode ep) {
        if (controller == null || ep == null) return false;
        MediaItem cur = controller.getCurrentMediaItem();
        return cur != null && cur.mediaId.equals(ep.guid);
    }

    private void play(Episode ep) {
        if (controller == null || ep == null) return;
        if (isCurrent(ep)) {
            if (controller.getPlaybackState() == Player.STATE_ENDED) controller.seekTo(0);
            if (controller.getPlaybackState() == Player.STATE_IDLE) controller.prepare();
            controller.play();
            return;
        }
        Uri uri = Feed.isDownloaded(this, ep) ? Uri.fromFile(Feed.localFile(this, ep)) : Uri.parse(ep.url);
        MediaItem item = new MediaItem.Builder()
                .setMediaId(ep.guid)
                .setUri(uri)
                .setMediaMetadata(new MediaMetadata.Builder()
                        .setTitle(ep.title)
                        .setArtist("ずんだもんニュース")
                        .build())
                .build();
        long pos = Prefs.finished(this, ep.guid) ? 0 : Prefs.position(this, ep.guid);
        controller.setMediaItem(item, pos);
        controller.setPlaybackSpeed(Prefs.speed(this));
        controller.prepare();
        controller.play();
        render();
    }

    private void togglePlay() {
        if (selected == null) return;
        if (isCurrent(selected) && controller.isPlaying()) {
            controller.pause();
        } else {
            play(selected);
        }
    }

    private void skip(long deltaMs) {
        if (selected == null) return;
        if (isCurrent(selected)) {
            long dur = controller.getDuration();
            long to = Math.max(0, controller.getCurrentPosition() + deltaMs);
            if (dur != C.TIME_UNSET) to = Math.min(to, dur);
            controller.seekTo(to);
        } else {
            long dur = selected.durationSec * 1000L;
            long to = Math.max(0, Prefs.position(this, selected.guid) + deltaMs);
            Prefs.savePosition(this, selected.guid, dur > 0 ? Math.min(to, dur) : to, dur);
        }
        updateProgress();
    }

    private void cycleSpeed() {
        float cur = Prefs.speed(this);
        int idx = 0;
        for (int i = 0; i < SPEEDS.length; i++) if (Math.abs(SPEEDS[i] - cur) < 0.01f) idx = i;
        float next = SPEEDS[(idx + 1) % SPEEDS.length];
        Prefs.setSpeed(this, next);
        if (controller != null) controller.setPlaybackSpeed(next);
        btnSpeed.setText(speedLabel(next));
    }

    // ---------------------------------------------------------------- rendering

    private void render() {
        if (tvTitle == null) return;
        btnSpeed.setText(speedLabel(Prefs.speed(this)));
        if (selected == null) {
            tvDate.setText("");
            tvTitle.setText(episodes.isEmpty() ? "まだ回がないのだ" : "");
            tvSummary.setVisibility(View.GONE);
            tvStatus.setText("");
            btnPlay.setEnabled(false);
            btnPlay.setAlpha(0.4f);
        } else {
            btnPlay.setEnabled(true);
            btnPlay.setAlpha(1f);
            Episode latest = episodes.isEmpty() ? null : episodes.get(0);
            String tag = (latest != null && latest.guid.equals(selected.guid)) ? "最新回　" : "";
            tvDate.setText(tag + selected.dateLabel() + (selected.durationSec > 0 ? "　" + selected.durationLabel() : ""));
            tvTitle.setText(selected.title);
            tvSummary.setText(selected.summary);
            tvSummary.setVisibility(selected.summary.isEmpty() ? View.GONE : View.VISIBLE);
            tvSummary.setMaxLines(summaryExpanded ? 100 : 3);
            tvStatus.setText(statusLabel(selected) + "・" + (Feed.isDownloaded(this, selected) ? "端末に保存済み" : "ストリーミング再生"));
        }
        boolean playing = selected != null && isCurrent(selected) && controller.isPlaying();
        btnPlay.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);
        btnPlay.setContentDescription(playing ? "一時停止" : "再生");
        updateProgress();
    }

    private String statusLabel(Episode ep) {
        if (isCurrent(ep)) {
            if (controller.isPlaying()) return "再生中";
            if (controller.getPlaybackState() == Player.STATE_ENDED) return "聞き終わった";
            return "一時停止中";
        }
        if (Prefs.finished(this, ep.guid)) return "聞き終わった";
        long pos = Prefs.position(this, ep.guid);
        if (pos > 0) return "続きから " + fmt(pos);
        return "未再生";
    }

    private void updateProgress() {
        if (seek == null || selected == null) {
            if (seek != null) {
                seek.setProgress(0);
                tvPos.setText("0:00");
                tvDur.setText("0:00");
            }
            return;
        }
        long pos, dur;
        if (isCurrent(selected)) {
            pos = controller.getCurrentPosition();
            dur = controller.getDuration();
            if (dur == C.TIME_UNSET || dur <= 0) dur = selected.durationSec * 1000L;
        } else {
            pos = Prefs.finished(this, selected.guid) ? 0 : Prefs.position(this, selected.guid);
            dur = selected.durationSec * 1000L;
        }
        if (!userSeeking) {
            seek.setMax((int) Math.max(1, dur / 1000));
            seek.setProgress((int) (pos / 1000));
            tvPos.setText(fmt(pos));
        }
        tvDur.setText(fmt(dur));
    }

    // ---------------------------------------------------------------- weather

    /** 画面を開いたときだけ天気を取得（30分以内ならキャッシュ）。裏では通信しない。 */
    private void loadWeather() {
        Weather cached = Weather.cached(this);
        if (cached != null) showWeather(cached, Weather.isFresh(this) ? null : "更新中…");
        else showWeather(null, "天気を取得中…");
        if (Weather.isFresh(this)) return;
        io.execute(() -> {
            Weather w = null;
            try {
                w = Weather.fetch(this);
            } catch (Exception ignored) {
            }
            final Weather result = w;
            ui.post(() -> {
                if (isFinishing()) return;
                if (result != null) showWeather(result, null);
                else showWeather(Weather.cached(this), "天気を取得できなかったのだ（電波を確認してほしいのだ）");
            });
        });
    }

    private void showWeather(Weather w, String note) {
        if (tvWeatherMain == null) return;
        if (w == null) {
            tvWeatherIcon.setText("");
            tvWeatherMain.setText(note != null ? note : "");
            tvWeatherTemp.setText("");
            tvWeatherDiff.setText("");
            tvWeatherComment.setText("");
            return;
        }
        tvWeatherIcon.setText(w.icon());
        String main = w.label();
        if (w.rainPct >= 0) main += "　降水確率 " + w.rainPct + "%";
        tvWeatherMain.setText(main);
        tvWeatherTemp.setText(String.format(Locale.JAPAN, "最高 %.0f℃　/　最低 %.0f℃", w.max, w.min));
        double d = w.diffMax();
        double dMin = w.min - w.yMin;
        tvWeatherDiff.setText(String.format(Locale.JAPAN, "昨日との差　最高 %s　/　最低 %s", signed(d), signed(dMin)));
        tvWeatherDiff.setTextColor(d >= 1 ? 0xFFD9622B : d <= -1 ? 0xFF2F7BC0 : SUB);
        tvWeatherComment.setText(note != null ? note : w.comment());
    }

    private static String signed(double v) {
        long r = Math.round(v * 10);
        if (r == 0) return "±0℃";
        return String.format(Locale.JAPAN, "%+.1f℃", r / 10.0);
    }

    // ---------------------------------------------------------------- UI building

    private View buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(16), dp(16), dp(24));
        scroll.addView(root);

        // ヘッダー
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView appName = text("ずんだもんニュース", 22, GREEN, true);
        header.addView(appName, new LinearLayout.LayoutParams(0, -2, 1));
        // 隠し機能: タイトル長押しで、20秒後に「新着通知」を試す（ホームに戻って待つ）
        appName.setOnLongClickListener(v -> {
            startNotifyTest();
            return true;
        });
        TextView reload = text("更新", 14, GREEN, true);
        reload.setPadding(dp(14), dp(8), dp(14), dp(8));
        reload.setBackground(rounded(CARD, 18, GREEN));
        reload.setOnClickListener(v -> refresh());
        header.addView(reload);
        root.addView(header);

        tvNotice = text("", 12, SUB, false);
        tvNotice.setPadding(0, dp(4), 0, dp(8));
        root.addView(tvNotice);

        // 電池の最適化が有効だと、裏での自動ダウンロード・新着通知が止められてしまう
        batteryBanner = text("毎朝の自動ダウンロードと新着通知のために、電池の最適化をオフにしてほしいのだ。ここをタップ →", 13, TEXT, true);
        batteryBanner.setPadding(dp(16), dp(12), dp(16), dp(12));
        batteryBanner.setBackground(rounded(0xFFFFF4D6, 14, 0xFFE0B040));
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, -2);
        bl.bottomMargin = dp(12);
        batteryBanner.setLayoutParams(bl);
        batteryBanner.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:" + getPackageName())));
            } catch (Exception e) {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            }
        });
        root.addView(batteryBanner);

        // プレイヤーカード
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(20), dp(18), dp(20), dp(18));
        card.setBackground(rounded(CARD, 20, 0));
        card.setElevation(dp(2));
        root.addView(card);

        tvDate = text("", 13, GREEN, true);
        card.addView(tvDate);
        tvTitle = text("読み込み中…", 20, TEXT, true);
        tvTitle.setPadding(0, dp(4), 0, dp(6));
        card.addView(tvTitle);
        tvSummary = text("", 13, SUB, false);
        tvSummary.setEllipsize(TextUtils.TruncateAt.END);
        tvSummary.setOnClickListener(v -> {
            summaryExpanded = !summaryExpanded;
            render();
        });
        card.addView(tvSummary);
        tvStatus = text("", 12, SUB, false);
        tvStatus.setPadding(0, dp(8), 0, 0);
        card.addView(tvStatus);

        seek = new SeekBar(this);
        seek.setPadding(dp(4), dp(14), dp(4), dp(4));
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (fromUser) tvPos.setText(fmt(p * 1000L));
            }

            @Override public void onStartTrackingTouch(SeekBar s) { userSeeking = true; }

            @Override public void onStopTrackingTouch(SeekBar s) {
                userSeeking = false;
                if (selected == null) return;
                long to = s.getProgress() * 1000L;
                if (isCurrent(selected)) controller.seekTo(to);
                else Prefs.savePosition(MainActivity.this, selected.guid, to, selected.durationSec * 1000L);
                render();
            }
        });
        card.addView(seek);

        LinearLayout times = new LinearLayout(this);
        tvPos = text("0:00", 12, SUB, false);
        tvDur = text("0:00", 12, SUB, false);
        tvDur.setGravity(Gravity.END);
        times.addView(tvPos, new LinearLayout.LayoutParams(0, -2, 1));
        times.addView(tvDur, new LinearLayout.LayoutParams(0, -2, 1));
        times.setPadding(dp(8), 0, dp(8), 0);
        card.addView(times);

        // 操作ボタン
        LinearLayout controls = new LinearLayout(this);
        controls.setGravity(Gravity.CENTER);
        controls.setPadding(0, dp(10), 0, dp(4));
        TextView back = pill("−15秒");
        back.setOnClickListener(v -> skip(-15000));
        TextView fwd = pill("+30秒");
        fwd.setOnClickListener(v -> skip(30000));
        btnPlay = new ImageButton(this);
        btnPlay.setImageResource(R.drawable.ic_play);
        btnPlay.setBackground(oval(GREEN));
        btnPlay.setScaleType(android.widget.ImageView.ScaleType.CENTER_INSIDE);
        btnPlay.setPadding(dp(22), dp(22), dp(22), dp(22));
        btnPlay.setElevation(dp(4));
        btnPlay.setOnClickListener(v -> togglePlay());
        LinearLayout.LayoutParams playLp = new LinearLayout.LayoutParams(dp(88), dp(88));
        playLp.leftMargin = dp(24);
        playLp.rightMargin = dp(24);
        controls.addView(back);
        controls.addView(btnPlay, playLp);
        controls.addView(fwd);
        card.addView(controls);

        btnSpeed = pill("1.0倍速");
        btnSpeed.setOnClickListener(v -> cycleSpeed());
        LinearLayout speedRow = new LinearLayout(this);
        speedRow.setGravity(Gravity.CENTER);
        speedRow.setPadding(0, dp(8), 0, 0);
        speedRow.addView(btnSpeed);
        card.addView(speedRow);

        // 一覧
        // 時計と天気
        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(dp(20), dp(16), dp(20), dp(18));
        info.setBackground(rounded(CARD, 20, 0));
        info.setElevation(dp(2));
        LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(-1, -2);
        il.topMargin = dp(16);
        root.addView(info, il);

        LinearLayout clockRow = new LinearLayout(this);
        clockRow.setGravity(Gravity.BOTTOM);
        TextClock clock = new TextClock(this);
        clock.setFormat24Hour("H:mm");
        clock.setFormat12Hour("H:mm");
        clock.setTextSize(TypedValue.COMPLEX_UNIT_SP, 52);
        clock.setTextColor(TEXT);
        clock.setTypeface(Typeface.DEFAULT_BOLD);
        clock.setIncludeFontPadding(false);
        clockRow.addView(clock);
        TextClock date = new TextClock(this);
        date.setFormat24Hour("M月d日(E)");
        date.setFormat12Hour("M月d日(E)");
        date.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        date.setTextColor(SUB);
        date.setPadding(dp(12), 0, 0, dp(8));
        clockRow.addView(date);
        info.addView(clockRow);

        View sep = new View(this);
        sep.setBackgroundColor(0xFFE6ECE0);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, dp(1));
        sl.topMargin = dp(12);
        sl.bottomMargin = dp(12);
        info.addView(sep, sl);

        TextView place = text("今日の" + Weather.PLACE, 13, GREEN, true);
        info.addView(place);
        LinearLayout wRow = new LinearLayout(this);
        wRow.setGravity(Gravity.CENTER_VERTICAL);
        wRow.setPadding(0, dp(4), 0, 0);
        tvWeatherIcon = text("", 40, TEXT, false);
        tvWeatherIcon.setPadding(0, 0, dp(14), 0);
        wRow.addView(tvWeatherIcon);
        LinearLayout wText = new LinearLayout(this);
        wText.setOrientation(LinearLayout.VERTICAL);
        tvWeatherMain = text("", 18, TEXT, true);
        tvWeatherTemp = text("", 15, TEXT, false);
        wText.addView(tvWeatherMain);
        wText.addView(tvWeatherTemp);
        wRow.addView(wText, new LinearLayout.LayoutParams(0, -2, 1));
        info.addView(wRow);
        tvWeatherDiff = text("", 14, SUB, true);
        tvWeatherDiff.setPadding(0, dp(8), 0, 0);
        info.addView(tvWeatherDiff);
        tvWeatherComment = text("", 13, SUB, false);
        tvWeatherComment.setPadding(0, dp(4), 0, 0);
        info.addView(tvWeatherComment);

        TextView credit = text("VOICEVOX:ずんだもん", 11, SUB, false);
        credit.setGravity(Gravity.CENTER);
        credit.setPadding(0, dp(16), 0, 0);
        root.addView(credit);
        return scroll;
    }

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setLineSpacing(0, 1.15f);
        return t;
    }

    private TextView pill(String s) {
        TextView t = text(s, 14, GREEN, true);
        t.setGravity(Gravity.CENTER);
        t.setMinWidth(dp(72));
        t.setPadding(dp(14), dp(10), dp(14), dp(10));
        t.setBackground(rounded(GREEN_LIGHT, 22, 0));
        return t;
    }

    private GradientDrawable rounded(int fill, int radiusDp, int strokeColor) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(radiusDp));
        if (strokeColor != 0) g.setStroke(dp(2), strokeColor);
        return g;
    }

    private GradientDrawable oval(int fill) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(fill);
        return g;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private static String speedLabel(float s) {
        return String.format(Locale.JAPAN, "%.1f倍速", s);
    }

    private static String fmt(long ms) {
        long s = Math.max(0, ms / 1000);
        return (s / 60) + ":" + String.format(Locale.JAPAN, "%02d", s % 60);
    }
}
