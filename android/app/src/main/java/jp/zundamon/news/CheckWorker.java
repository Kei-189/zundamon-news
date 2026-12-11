package jp.zundamon.news;

import android.Manifest;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;
import androidx.work.Constraints;
import androidx.work.Data;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * 朝の配信時間帯だけフィードを確認して、今日の回が出ていれば端末に保存して通知する。
 *
 * 電池を使わないよう、裏で動くのは 1 日のうち朝だけ:
 *   6:30 に 1 回確認 → まだなら 10 分おきに再確認（8:30 まで）→ 見つかった／時間切れで翌朝 6:30 まで眠る。
 * ふだんは 1 日 1〜2 回、配信が遅れた日でも最大 13 回の小さな通信（数 KB）＋音声 1 本のダウンロードだけ。
 */
public class CheckWorker extends Worker {
    static final String CHANNEL = "new_episode";
    private static final String TAG = "ZundaCheck";
    private static final String WORK = "daily";
    private static final String KEY_TEST = "test";

    // 配信（GitHub で 6:15 開始、だいたい 6:25 完成）に合わせた確認の時間帯
    private static final int START_H = 6, START_M = 30;
    private static final int END_H = 8, END_M = 30;
    private static final long RETRY_MS = 10 * 60_000L;

    public CheckWorker(@NonNull Context c, @NonNull WorkerParameters p) { super(c, p); }

    /** 次の確認を予約する（すでに予約済みなら何もしない）。アプリを開くたびに呼ぶ。 */
    public static void schedule(Context c) {
        WorkManager wm = WorkManager.getInstance(c);
        wm.cancelUniqueWork("check"); // 旧版の「15分おき」を止める
        long now = System.currentTimeMillis();
        boolean inWindow = now >= at(START_H, START_M, 0) && now < at(END_H, END_M, 0);
        long when = (inWindow && !today().equals(Prefs.doneDay(c))) ? now + 60_000L : nextMorning(now);
        wm.enqueueUniqueWork(WORK, ExistingWorkPolicy.KEEP, request(when - now));
    }

    /** 通知の動作確認用：20秒後に1回確認する（翌日の予約には影響しない）。 */
    public static void testSoon(Context c) {
        OneTimeWorkRequest req = new OneTimeWorkRequest.Builder(CheckWorker.class)
                .setConstraints(network())
                .setInitialDelay(20, TimeUnit.SECONDS)
                .setInputData(new Data.Builder().putBoolean(KEY_TEST, true).build())
                .build();
        WorkManager.getInstance(c).enqueueUniqueWork("check_test", ExistingWorkPolicy.REPLACE, req);
    }

    @NonNull
    @Override
    public Result doWork() {
        Context c = getApplicationContext();
        boolean test = getInputData().getBoolean(KEY_TEST, false);
        long now = System.currentTimeMillis();
        Log.i(TAG, "check start test=" + test);

        Episode latest = null;
        try {
            List<Episode> eps = Feed.refresh(c);
            latest = eps.get(0);
            Feed.cleanup(c, eps);
        } catch (Exception e) {
            Log.w(TAG, "feed refresh failed: " + e);
        }

        // 今日の回 = けさ 4 時以降に出た回（テスト時は最新回をそのまま使う）
        boolean found = latest != null && (test || latest.pubDateMs >= at(4, 0, 0));
        if (found) {
            try {
                Feed.download(c, latest);
            } catch (Exception e) {
                // 保存できなくてもストリーミングで聞けるので通知は出す
                Log.w(TAG, "download failed: " + e);
            }
            boolean isNew = !latest.guid.equals(Prefs.lastNotified(c));
            Log.i(TAG, "latest=" + latest.guid + " new=" + isNew + " visible=" + MainActivity.visible);
            if (isNew) {
                Prefs.setLastNotified(c, latest.guid);
                if (!MainActivity.visible) notifyNew(c, latest);
            }
            if (!test) Prefs.setDoneDay(c, today());
        }
        if (test) return Result.success();

        // 次の予約: 見つかった／時間切れなら翌朝、まだなら10分後
        long next = (!found && now + RETRY_MS < at(END_H, END_M, 0)) ? now + RETRY_MS : nextMorning(now);
        Log.i(TAG, "next check in " + ((next - now) / 60_000) + " min");
        // 実行中の自分の後ろにつなぐ（自分が終わってから遅延のカウントが始まる）
        WorkManager.getInstance(c).enqueueUniqueWork(WORK, ExistingWorkPolicy.APPEND_OR_REPLACE,
                request(next - System.currentTimeMillis()));
        return Result.success();
    }

    private static OneTimeWorkRequest request(long delayMs) {
        return new OneTimeWorkRequest.Builder(CheckWorker.class)
                .setConstraints(network())
                .setInitialDelay(Math.max(0, delayMs), TimeUnit.MILLISECONDS)
                .build();
    }

    private static Constraints network() {
        return new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build();
    }

    /** 今日（+addDays 日）の hour:min の時刻 */
    private static long at(int hour, int min, int addDays) {
        Calendar cal = Calendar.getInstance();
        cal.add(Calendar.DAY_OF_YEAR, addDays);
        cal.set(Calendar.HOUR_OF_DAY, hour);
        cal.set(Calendar.MINUTE, min);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        return cal.getTimeInMillis();
    }

    private static long nextMorning(long now) {
        long t = at(START_H, START_M, 0);
        return now < t ? t : at(START_H, START_M, 1);
    }

    private static String today() {
        return new SimpleDateFormat("yyyyMMdd", Locale.JAPAN).format(new Date());
    }

    static void createChannel(Context c) {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "新しいニュース", NotificationManager.IMPORTANCE_DEFAULT);
            ch.setDescription("新しい回が届いたときのお知らせ");
            c.getSystemService(NotificationManager.class).createNotificationChannel(ch);
        }
    }

    private static void notifyNew(Context c, Episode ep) {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(c,
                Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return;
        createChannel(c);
        Intent open = new Intent(c, MainActivity.class)
                .putExtra(MainActivity.EXTRA_AUTOPLAY, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(c, 1, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        NotificationCompat.Builder b = new NotificationCompat.Builder(c, CHANNEL)
                .setSmallIcon(R.drawable.ic_notify)
                .setContentTitle("今日のニュースが届いたのだ！")
                .setContentText(ep.title + "　タップで再生")
                .setStyle(new NotificationCompat.BigTextStyle().bigText(ep.title + "\nタップするとすぐ再生するのだ"))
                .setContentIntent(pi)
                .setAutoCancel(true);
        NotificationManagerCompat.from(c).notify(1, b.build());
    }
}
