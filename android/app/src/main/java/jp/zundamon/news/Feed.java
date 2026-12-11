package jp.zundamon.news;

import android.content.Context;
import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.StringReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Podcast フィードの取得・解析と、音声ファイルのダウンロード。 */
public final class Feed {
    public static final String FEED_URL = "https://kei-189.github.io/zundamon-news/feed.xml";

    private Feed() {}

    /** ネットからフィードを取ってきてキャッシュに保存する。失敗したら例外。 */
    public static List<Episode> refresh(Context c) throws IOException {
        // GitHub Pages のキャッシュを避けるため、毎回違うクエリを付ける
        String xml = new String(get(FEED_URL + "?t=" + System.currentTimeMillis()), StandardCharsets.UTF_8);
        List<Episode> eps = parse(xml);
        if (eps.isEmpty()) throw new IOException("エピソードがありません");
        Prefs.setFeedCache(c, xml);
        return eps;
    }

    /** 前回取得したフィード（オフライン時用）。 */
    public static List<Episode> cached(Context c) {
        String xml = Prefs.feedCache(c);
        if (xml == null) return Collections.emptyList();
        try {
            return parse(xml);
        } catch (IOException e) {
            return Collections.emptyList();
        }
    }

    static List<Episode> parse(String xml) throws IOException {
        List<Episode> out = new ArrayList<>();
        try {
            XmlPullParser p = Xml.newPullParser();
            p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false);
            p.setInput(new StringReader(xml));
            String guid = null, title = null, summary = null, url = null, pub = null, dur = null;
            boolean inItem = false;
            for (int ev = p.getEventType(); ev != XmlPullParser.END_DOCUMENT; ev = p.next()) {
                if (ev == XmlPullParser.START_TAG) {
                    String n = p.getName();
                    if ("item".equals(n)) {
                        inItem = true;
                        guid = title = summary = url = pub = dur = null;
                    } else if (inItem) {
                        switch (n) {
                            case "guid": guid = p.nextText().trim(); break;
                            case "title": title = p.nextText().trim(); break;
                            case "description": summary = p.nextText().trim(); break;
                            case "pubDate": pub = p.nextText().trim(); break;
                            case "itunes:duration": dur = p.nextText().trim(); break;
                            case "enclosure": url = p.getAttributeValue(null, "url"); break;
                            default: break;
                        }
                    }
                } else if (ev == XmlPullParser.END_TAG && "item".equals(p.getName())) {
                    inItem = false;
                    if (url != null) {
                        out.add(new Episode(guid != null ? guid : url, title != null ? title : "ニュース",
                                summary != null ? summary : "", url, parseDate(pub), parseDuration(dur)));
                    }
                }
            }
        } catch (Exception e) {
            throw new IOException("フィードを読めませんでした", e);
        }
        return out;
    }

    private static long parseDate(String s) {
        if (s == null) return 0;
        try {
            return new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss Z", Locale.US).parse(s).getTime();
        } catch (Exception e) {
            return 0;
        }
    }

    private static int parseDuration(String s) {
        if (s == null || s.isEmpty()) return 0;
        try {
            int total = 0;
            for (String part : s.split(":")) total = total * 60 + Integer.parseInt(part.trim());
            return total;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    // ---- 音声ファイル ----

    private static File dir(Context c) {
        File d = new File(c.getFilesDir(), "episodes");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    public static File localFile(Context c, Episode ep) {
        return new File(dir(c), ep.fileKey() + ".mp3");
    }

    public static boolean isDownloaded(Context c, Episode ep) {
        File f = localFile(c, ep);
        return f.exists() && f.length() > 0;
    }

    /** 端末に保存する（途中で失敗しても壊れたファイルは残さない）。 */
    public static void download(Context c, Episode ep) throws IOException {
        if (isDownloaded(c, ep)) return;
        // 画面とバックグラウンドで同時にダウンロードしても衝突しないよう一時ファイル名を分ける
        File part = new File(dir(c), ep.fileKey() + "." + Thread.currentThread().getId() + ".part");
        HttpURLConnection con = open(ep.url);
        try (InputStream in = con.getInputStream(); OutputStream out = new FileOutputStream(part)) {
            byte[] buf = new byte[64 * 1024];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
        } finally {
            con.disconnect();
        }
        if (!part.renameTo(localFile(c, ep))) {
            part.delete();
            if (!isDownloaded(c, ep)) throw new IOException("保存に失敗しました");
        }
    }

    /** フィードから消えた回のファイルを削除する。 */
    public static void cleanup(Context c, List<Episode> eps) {
        Set<String> keep = new HashSet<>();
        for (Episode e : eps) keep.add(e.fileKey() + ".mp3");
        File[] files = dir(c).listFiles();
        if (files == null) return;
        long hourAgo = System.currentTimeMillis() - 3600_000L;
        for (File f : files) {
            String n = f.getName();
            if (n.endsWith(".mp3") && !keep.contains(n)) f.delete();
            else if (n.endsWith(".part") && f.lastModified() < hourAgo) f.delete(); // 中断された残骸
        }
    }

    // ---- HTTP ----

    private static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        con.setConnectTimeout(15000);
        con.setReadTimeout(30000);
        con.setRequestProperty("User-Agent", "ZundamonNewsApp/1.0");
        int code = con.getResponseCode();
        if (code != 200) {
            con.disconnect();
            throw new IOException("HTTP " + code);
        }
        return con;
    }

    private static byte[] get(String url) throws IOException {
        HttpURLConnection con = open(url);
        try (InputStream in = con.getInputStream()) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[16 * 1024];
            for (int n; (n = in.read(buf)) > 0; ) bos.write(buf, 0, n);
            return bos.toByteArray();
        } finally {
            con.disconnect();
        }
    }
}
