package jp.zundamon.news;

import android.content.Context;
import android.content.SharedPreferences;

/** 再生位置・速度・フィードのキャッシュなどの保存先。 */
public final class Prefs {
    private Prefs() {}

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences("zundamon", Context.MODE_PRIVATE);
    }

    public static long position(Context c, String guid) { return sp(c).getLong("pos_" + guid, 0); }

    public static boolean finished(Context c, String guid) { return sp(c).getBoolean("done_" + guid, false); }

    public static void savePosition(Context c, String guid, long posMs, long durationMs) {
        boolean done = durationMs > 0 && posMs >= durationMs - 3000;
        sp(c).edit().putLong("pos_" + guid, done ? 0 : posMs).putBoolean("done_" + guid, done).apply();
    }

    public static void markFinished(Context c, String guid) {
        sp(c).edit().putLong("pos_" + guid, 0).putBoolean("done_" + guid, true).apply();
    }

    public static float speed(Context c) { return sp(c).getFloat("speed", 1.0f); }

    public static void setSpeed(Context c, float s) { sp(c).edit().putFloat("speed", s).apply(); }

    public static String feedCache(Context c) { return sp(c).getString("feed_cache", null); }

    public static void setFeedCache(Context c, String xml) { sp(c).edit().putString("feed_cache", xml).apply(); }

    public static String lastNotified(Context c) { return sp(c).getString("last_notified", ""); }

    public static void setLastNotified(Context c, String guid) { sp(c).edit().putString("last_notified", guid).apply(); }

    /** 今日の回をもう見つけた日（yyyyMMdd）。見つけた日は朝の再確認をやめる。 */
    public static String doneDay(Context c) { return sp(c).getString("done_day", ""); }

    public static void setDoneDay(Context c, String day) { sp(c).edit().putString("done_day", day).apply(); }
}
