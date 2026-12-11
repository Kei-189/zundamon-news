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
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 定期的にフィードを確認して、新しい回があれば端末に保存して通知する。
 */
public class CheckWorker extends Worker {
    static final String CHANNEL = "new_episode";
    private static final String TAG = "ZundaCheck";

    public CheckWorker(@NonNull Context c, @NonNull WorkerParameters p) { super(c, p); }

    /** 15分おきの確認を登録（すでに登録済みなら何もしない）。 */
    public static void schedule(Context c) {
        Constraints net = new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build();
        PeriodicWorkRequest req = new PeriodicWorkRequest.Builder(CheckWorker.class, 15, TimeUnit.MINUTES)
                .setConstraints(net).build();
        WorkManager.getInstance(c).enqueueUniquePeriodicWork("check", ExistingPeriodicWorkPolicy.KEEP, req);
    }

    /** 今すぐ1回確認する（アプリを開いたとき、最新回のダウンロード用）。 */
    public static void runNow(Context c) {
        Constraints net = new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build();
        OneTimeWorkRequest req = new OneTimeWorkRequest.Builder(CheckWorker.class).setConstraints(net).build();
        WorkManager.getInstance(c).enqueueUniqueWork("check_now", ExistingWorkPolicy.REPLACE, req);
    }

    /** 通知の動作確認用：20秒後に1回確認する。 */
    public static void testSoon(Context c) {
        Constraints net = new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build();
        OneTimeWorkRequest req = new OneTimeWorkRequest.Builder(CheckWorker.class)
                .setConstraints(net).setInitialDelay(20, TimeUnit.SECONDS).build();
        WorkManager.getInstance(c).enqueueUniqueWork("check_test", ExistingWorkPolicy.REPLACE, req);
    }

    @NonNull
    @Override
    public Result doWork() {
        Context c = getApplicationContext();
        Log.i(TAG, "check start (attempt " + getRunAttemptCount() + ")");
        List<Episode> eps;
        try {
            eps = Feed.refresh(c);
        } catch (Exception e) {
            Log.w(TAG, "feed refresh failed: " + e);
            return Result.retry();
        }
        Episode latest = eps.get(0);
        try {
            Feed.download(c, latest);
        } catch (Exception e) {
            // 保存できなくてもストリーミングで聞けるので通知は出す
            Log.w(TAG, "download failed: " + e);
        }
        Feed.cleanup(c, eps);

        boolean isNew = !latest.guid.equals(Prefs.lastNotified(c));
        Log.i(TAG, "latest=" + latest.guid + " new=" + isNew + " visible=" + MainActivity.visible);
        if (isNew) {
            Prefs.setLastNotified(c, latest.guid);
            if (!MainActivity.visible) notifyNew(c, latest);
        }
        return Result.success();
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
