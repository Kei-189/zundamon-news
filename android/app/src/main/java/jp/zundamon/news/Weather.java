package jp.zundamon.news;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * 豊橋市の今日の予報と、昨日との気温差（Open-Meteo、登録不要・無料）。
 * アプリを開いたときだけ取得し、30 分はキャッシュを使う（裏では一切通信しない）。
 */
public final class Weather {
    public static final String PLACE = "豊橋市";
    private static final String URL_STR = "https://api.open-meteo.com/v1/forecast"
            + "?latitude=34.7692&longitude=137.3915"
            + "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max"
            + "&past_days=1&forecast_days=1&timezone=Asia%2FTokyo";
    private static final long CACHE_MS = 30 * 60_000L;

    public final int code;
    public final double max, min, yMax, yMin;
    public final int rainPct; // 不明なら -1

    private Weather(int code, double max, double min, double yMax, double yMin, int rainPct) {
        this.code = code;
        this.max = max;
        this.min = min;
        this.yMax = yMax;
        this.yMin = yMin;
        this.rainPct = rainPct;
    }

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences("weather", Context.MODE_PRIVATE);
    }

    /** キャッシュ（古くても返す）。なければ null。 */
    public static Weather cached(Context c) {
        String json = sp(c).getString("json", null);
        if (json == null) return null;
        try {
            return parse(json);
        } catch (Exception e) {
            return null;
        }
    }

    public static boolean isFresh(Context c) {
        long at = sp(c).getLong("at", 0);
        String day = sp(c).getString("day", "");
        return System.currentTimeMillis() - at < CACHE_MS && day.equals(today());
    }

    /** ネットから取得してキャッシュする。 */
    public static Weather fetch(Context c) throws Exception {
        HttpURLConnection con = (HttpURLConnection) new URL(URL_STR).openConnection();
        con.setConnectTimeout(10000);
        con.setReadTimeout(15000);
        String json;
        try {
            if (con.getResponseCode() != 200) throw new IOException("HTTP " + con.getResponseCode());
            try (InputStream in = con.getInputStream()) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                for (int n; (n = in.read(buf)) > 0; ) bos.write(buf, 0, n);
                json = new String(bos.toByteArray(), StandardCharsets.UTF_8);
            }
        } finally {
            con.disconnect();
        }
        Weather w = parse(json);
        sp(c).edit().putString("json", json).putLong("at", System.currentTimeMillis()).putString("day", today()).apply();
        return w;
    }

    static Weather parse(String json) throws Exception {
        JSONObject d = new JSONObject(json).getJSONObject("daily");
        // past_days=1 なので [0]=昨日, [1]=今日
        JSONArray code = d.getJSONArray("weather_code");
        JSONArray max = d.getJSONArray("temperature_2m_max");
        JSONArray min = d.getJSONArray("temperature_2m_min");
        JSONArray rain = d.optJSONArray("precipitation_probability_max");
        int rp = (rain != null && !rain.isNull(1)) ? rain.getInt(1) : -1;
        return new Weather(code.getInt(1), max.getDouble(1), min.getDouble(1), max.getDouble(0), min.getDouble(0), rp);
    }

    private static String today() {
        return new java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.JAPAN).format(new java.util.Date());
    }

    // ---- 表示用 ----

    public String label() {
        int c = code;
        if (c == 0) return "快晴";
        if (c == 1) return "晴れ";
        if (c == 2) return "晴れ時々くもり";
        if (c == 3) return "くもり";
        if (c == 45 || c == 48) return "霧";
        if (c >= 51 && c <= 57) return "霧雨";
        if (c == 61) return "小雨";
        if (c == 63) return "雨";
        if (c == 65) return "大雨";
        if (c == 66 || c == 67) return "冷たい雨";
        if (c == 71) return "小雪";
        if (c == 73) return "雪";
        if (c == 75) return "大雪";
        if (c == 77) return "雪";
        if (c >= 80 && c <= 82) return "にわか雨";
        if (c == 85 || c == 86) return "にわか雪";
        if (c >= 95) return "雷雨";
        return "—";
    }

    public String icon() {
        int c = code;
        if (c <= 1) return "☀️";
        if (c == 2) return "🌤️";
        if (c == 3) return "☁️";
        if (c == 45 || c == 48) return "🌫️";
        if ((c >= 71 && c <= 77) || c == 85 || c == 86) return "❄️";
        if (c >= 95) return "⛈️";
        return "☔";
    }

    /** 最高気温の昨日との差 */
    public double diffMax() { return max - yMax; }

    /** ずんだもんのひとこと */
    public String comment() {
        double d = diffMax();
        StringBuilder s = new StringBuilder();
        if (d <= -3) s.append("昨日よりかなり寒いのだ。上着を忘れずになのだ");
        else if (d <= -1) s.append("昨日より少し寒いのだ");
        else if (d < 1) s.append("昨日と同じくらいなのだ");
        else if (d < 3) s.append("昨日より少し暖かいのだ");
        else s.append("昨日よりかなり暖かいのだ");
        if (rainPct >= 50 || (code >= 51 && code <= 67) || (code >= 80 && code <= 82) || code >= 95) {
            s.append("。傘を持っていくのだ！");
        }
        return s.toString();
    }
}
