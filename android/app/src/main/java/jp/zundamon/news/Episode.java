package jp.zundamon.news;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** フィードの1エピソード。 */
public final class Episode {
    public final String guid;
    public final String title;
    public final String summary;
    public final String url;
    public final long pubDateMs;
    public final int durationSec;

    public Episode(String guid, String title, String summary, String url, long pubDateMs, int durationSec) {
        this.guid = guid;
        this.title = title;
        this.summary = summary;
        this.url = url;
        this.pubDateMs = pubDateMs;
        this.durationSec = durationSec;
    }

    /** 例: 12月11日(金) 6:32 */
    public String dateLabel() {
        if (pubDateMs <= 0) return "";
        return new SimpleDateFormat("M月d日(E) H:mm", Locale.JAPAN).format(new Date(pubDateMs));
    }

    public String durationLabel() {
        if (durationSec <= 0) return "";
        return (durationSec / 60) + "分" + String.format(Locale.JAPAN, "%02d", durationSec % 60) + "秒";
    }

    /** ファイル名に使える形にした guid */
    public String fileKey() {
        return guid.replaceAll("[^A-Za-z0-9_.-]", "_");
    }
}
