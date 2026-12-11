"""work/episode.mp3 を site/ に追加し、Podcast フィード (feed.xml) と再生ページ (index.html) を作り直す。

使い方: python scripts/build_feed.py --base-url https://<ユーザー名>.github.io/<リポジトリ名>/
"""
from __future__ import annotations

import argparse
import html
import json
import shutil
import sys
from datetime import datetime, timedelta, timezone
from email.utils import format_datetime
from pathlib import Path
from xml.sax.saxutils import escape

ROOT = Path(__file__).resolve().parent.parent
JST = timezone(timedelta(hours=9))
REPORTED_KEEP_DAYS = 14


def load_json(path: Path, default):
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError):
        return default


def hms(sec: int) -> str:
    return f"{sec // 3600:02d}:{sec % 3600 // 60:02d}:{sec % 60:02d}"


def build_feed(show: dict, episodes: list[dict], base: str) -> str:
    now = format_datetime(datetime.now(JST))
    items = []
    for ep in episodes:
        items.append(
            f"""    <item>
      <title>{escape(ep["title"])}</title>
      <description>{escape(ep["summary"])}</description>
      <itunes:summary>{escape(ep["summary"])}</itunes:summary>
      <pubDate>{ep["pub_date"]}</pubDate>
      <guid isPermaLink="false">{escape(ep["guid"])}</guid>
      <enclosure url="{escape(base + ep["file"])}" length="{ep["bytes"]}" type="audio/mpeg"/>
      <itunes:duration>{hms(ep["duration_sec"])}</itunes:duration>
      <itunes:explicit>false</itunes:explicit>
      <itunes:episodeType>full</itunes:episodeType>
    </item>"""
        )
    image = f'\n    <itunes:image href="{escape(base)}cover.png"/>' if (ROOT / "assets" / "cover.png").exists() else ""
    return f"""<?xml version="1.0" encoding="UTF-8"?>
<rss version="2.0" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd" xmlns:atom="http://www.w3.org/2005/Atom">
  <channel>
    <title>{escape(show["title"])}</title>
    <link>{escape(base)}</link>
    <atom:link href="{escape(base)}feed.xml" rel="self" type="application/rss+xml"/>
    <description>{escape(show["description"])}</description>
    <language>{show["language"]}</language>
    <lastBuildDate>{now}</lastBuildDate>
    <itunes:author>{escape(show["author"])}</itunes:author>
    <itunes:summary>{escape(show["description"])}</itunes:summary>
    <itunes:explicit>false</itunes:explicit>
    <itunes:category text="News"/>
    <itunes:block>Yes</itunes:block>{image}
{chr(10).join(items)}
  </channel>
</rss>
"""


def build_index(show: dict, episodes: list[dict], base: str) -> str:
    rows = "\n".join(
        f"""<section><h2>{html.escape(ep["title"])}</h2>
<audio controls preload="none" src="{html.escape(ep["file"])}"></audio>
<p>{html.escape(ep["summary"])}</p></section>"""
        for ep in episodes
    )
    return f"""<!DOCTYPE html>
<html lang="ja"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="robots" content="noindex">
<title>{html.escape(show["title"])}</title>
<style>
body{{font-family:system-ui,sans-serif;max-width:640px;margin:0 auto;padding:16px;line-height:1.6;color:#1f2d1f;background:#f6fbf3}}
h1{{font-size:1.4rem}} h2{{font-size:1.05rem;margin:0 0 6px}}
section{{background:#fff;border-radius:12px;padding:12px 14px;margin:12px 0;box-shadow:0 1px 3px #0001}}
audio{{width:100%}} p{{margin:6px 0 0;font-size:.9rem;color:#445}} code{{word-break:break-all}}
footer{{font-size:.8rem;color:#667;margin-top:24px}}
</style></head><body>
<h1>{html.escape(show["title"])}</h1>
<p>Podcast アプリで購読するときはこの URL を追加してください:<br><code>{html.escape(base)}feed.xml</code></p>
{rows or "<p>まだエピソードがありません。</p>"}
<footer>音声: VOICEVOX:ずんだもん</footer>
</body></html>
"""


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--base-url", required=True)
    ap.add_argument("--site", default=str(ROOT / "site"))
    ap.add_argument("--work", default=str(ROOT / "work"))
    ap.add_argument("--config", default=str(ROOT / "config.json"))
    args = ap.parse_args()

    base = args.base_url.rstrip("/") + "/"
    show = load_json(Path(args.config), {})["show"]
    site, work = Path(args.site), Path(args.work)
    (site / "episodes").mkdir(parents=True, exist_ok=True)
    (site / "state").mkdir(parents=True, exist_ok=True)

    now = datetime.now(JST)
    today = now.strftime("%Y-%m-%d")
    weekday = "月火水木金土日"[now.weekday()]

    meta = load_json(work / "meta.json", {})
    audio = load_json(work / "audio.json", None)
    if not audio or not (work / "episode.mp3").exists():
        print("work/episode.mp3 がありません", file=sys.stderr)
        return 1
    title = str(meta.get("title") or f"{now.month}月{now.day}日（{weekday}）のニュース")[:60]
    summary = str(meta.get("summary") or title)

    episodes: list[dict] = load_json(site / "state" / "episodes.json", [])
    # 同じ日の再実行は差し替え
    for ep in [e for e in episodes if e["date"] == today]:
        (site / ep["file"]).unlink(missing_ok=True)
    episodes = [e for e in episodes if e["date"] != today]

    stamp = now.strftime("%Y-%m-%d-%H%M")
    file_rel = f"episodes/{stamp}.mp3"
    shutil.copyfile(work / "episode.mp3", site / file_rel)
    episodes.insert(
        0,
        {
            "date": today,
            "guid": f"zundamon-news-{stamp}",
            "title": title,
            "summary": summary,
            "file": file_rel,
            "bytes": audio["bytes"],
            "duration_sec": audio["duration_sec"],
            "pub_date": format_datetime(now),
        },
    )

    # 古いエピソードを削除
    cutoff = (now - timedelta(days=show.get("keep_days", 7))).strftime("%Y-%m-%d")
    for ep in [e for e in episodes if e["date"] < cutoff]:
        (site / ep["file"]).unlink(missing_ok=True)
    episodes = [e for e in episodes if e["date"] >= cutoff]
    known = {e["file"] for e in episodes}
    for f in (site / "episodes").glob("*.mp3"):
        if f"episodes/{f.name}" not in known:
            f.unlink()

    # くり返し防止用に、紹介済みの話題を記録
    reported: list[dict] = load_json(site / "state" / "reported.json", [])
    reported = [r for r in reported if r.get("date") != today]
    reported += [{"date": today, "topic": str(t)} for t in meta.get("reported_topics", []) if t]
    r_cutoff = (now - timedelta(days=REPORTED_KEEP_DAYS)).strftime("%Y-%m-%d")
    reported = [r for r in reported if r["date"] >= r_cutoff]

    (site / "state" / "episodes.json").write_text(json.dumps(episodes, ensure_ascii=False, indent=1), encoding="utf-8")
    (site / "state" / "reported.json").write_text(json.dumps(reported, ensure_ascii=False, indent=1), encoding="utf-8")
    (site / "feed.xml").write_text(build_feed(show, episodes, base), encoding="utf-8")
    (site / "index.html").write_text(build_index(show, episodes, base), encoding="utf-8")
    (site / ".nojekyll").write_text("", encoding="utf-8")
    cover = ROOT / "assets" / "cover.png"
    if cover.exists():
        shutil.copyfile(cover, site / "cover.png")
    print(f"フィード更新: {title}（エピソード {len(episodes)} 件）")
    return 0


if __name__ == "__main__":
    sys.exit(main())
