"""ニュースを RSS から集めて、原稿づくり用の資料 (work/news.md) にまとめる。

使い方: python scripts/fetch_news.py [--state site/state/reported.json] [--out work]
外部ライブラリ不要 (標準ライブラリのみ)。
"""
from __future__ import annotations

import argparse
import json
import re
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET
from datetime import datetime, timedelta, timezone
from email.utils import parsedate_to_datetime
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
JST = timezone(timedelta(hours=9))
UA = "Mozilla/5.0 (compatible; morning-news-podcast/1.0)"
TOPIC_MAX_AGE = timedelta(hours=30)
PER_SECTION_LIMIT = 30
PER_IDOL_LIMIT = 10
REQUEST_INTERVAL = 3.0


def fetch(url: str) -> bytes:
    """URL を取得する。429 や一時的なエラーは待ってから最大3回やり直す。"""
    last_err: Exception | None = None
    for attempt in range(4):
        try:
            req = urllib.request.Request(url, headers={"User-Agent": UA})
            with urllib.request.urlopen(req, timeout=30) as res:
                return res.read()
        except urllib.error.HTTPError as e:
            last_err = e
            if e.code not in (429, 500, 502, 503, 504):
                break
        except (urllib.error.URLError, TimeoutError) as e:
            last_err = e
        time.sleep(15 * (attempt + 1))
    raise RuntimeError(f"取得失敗: {url}: {last_err}")


def parse_rss(data: bytes) -> list[dict]:
    root = ET.fromstring(data)
    items = []
    for it in root.iter("item"):
        title = (it.findtext("title") or "").strip()
        if not title:
            continue
        source = (it.findtext("source") or "").strip()
        # Google ニュースは「見出し - 媒体名」の形なので媒体名を外す
        if source and title.endswith(f" - {source}"):
            title = title[: -len(f" - {source}")].strip()
        published = None
        pub = it.findtext("pubDate")
        if pub:
            try:
                published = parsedate_to_datetime(pub).astimezone(JST)
            except (TypeError, ValueError):
                published = None
        items.append(
            {
                "title": title,
                "source": source,
                "published": published,
                "link": (it.findtext("link") or "").strip(),
            }
        )
    return items


def norm(title: str) -> str:
    return re.sub(r"[\s　「」『』【】\[\]（）()、。・…!！?？\"'“”‘’]", "", title)[:40]


def google_search_url(query: str, lang: str, lookback: str) -> str:
    q = urllib.parse.quote(f"{query} when:{lookback}")
    if lang == "ko":
        return f"https://news.google.com/rss/search?q={q}&hl=ko&gl=KR&ceid=KR:ko"
    return f"https://news.google.com/rss/search?q={q}&hl=ja&gl=JP&ceid=JP:ja"


def collect_sections(config: dict, now: datetime, errors: list[str]) -> dict[str, list[dict]]:
    result: dict[str, list[dict]] = {}
    for sec in config["sections"]:
        seen: set[str] = set()
        bucket: list[dict] = []
        for url in sec["feeds"]:
            try:
                items = parse_rss(fetch(url))
            except Exception as e:  # 1つのフィードが落ちても続ける
                errors.append(f"{sec['label']}: {e}")
                continue
            finally:
                time.sleep(REQUEST_INTERVAL)
            for it in items:
                if it["published"] and now - it["published"] > TOPIC_MAX_AGE:
                    continue
                key = norm(it["title"])
                if key in seen:
                    continue
                seen.add(key)
                bucket.append(it)
        result[sec["key"]] = bucket[:PER_SECTION_LIMIT]
    return result


def collect_idols(config: dict, errors: list[str]) -> dict[str, list[dict]]:
    idols = config.get("idols", {})
    lookback = idols.get("lookback", "3d")
    result: dict[str, list[dict]] = {}
    for m in idols.get("members", []):
        seen: set[str] = set()
        bucket: list[dict] = []
        keywords = [k.lower() for k in m.get("keywords", [])]
        for lang, queries in m.get("queries", {}).items():
            for q in queries:
                try:
                    items = parse_rss(fetch(google_search_url(q, lang, lookback)))
                except Exception as e:
                    errors.append(f"{m['name']} ({lang}): {e}")
                    continue
                finally:
                    time.sleep(REQUEST_INTERVAL)
                for it in items:
                    # 見出しに名前が入っていない記事は、同名の別語・別人であることが多いので捨てる
                    if keywords and not any(k in it["title"].lower() for k in keywords):
                        continue
                    key = norm(it["title"])
                    if key in seen:
                        continue
                    seen.add(key)
                    it["lang"] = lang
                    bucket.append(it)
        bucket.sort(key=lambda x: x["published"] or datetime.min.replace(tzinfo=JST), reverse=True)
        result[m["name"]] = bucket[:PER_IDOL_LIMIT]
    return result


def fmt_item(it: dict) -> str:
    when = it["published"].strftime("%m/%d %H:%M") if it["published"] else "日時不明"
    src = f"（{it['source']}）" if it.get("source") else ""
    lang = " [韓国語]" if it.get("lang") == "ko" else ""
    return f"- {it['title']}{src} {when}{lang}"


def load_reported(path: Path | None) -> list[dict]:
    if not path or not path.exists():
        return []
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except (json.JSONDecodeError, OSError):
        return []


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--config", default=str(ROOT / "config.json"))
    ap.add_argument("--state", default=str(ROOT / "site" / "state" / "reported.json"))
    ap.add_argument("--out", default=str(ROOT / "work"))
    args = ap.parse_args()

    config = json.loads(Path(args.config).read_text(encoding="utf-8"))
    out = Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    now = datetime.now(JST)
    errors: list[str] = []

    sections = collect_sections(config, now, errors)
    idols = collect_idols(config, errors)
    reported = load_reported(Path(args.state))

    weekday = "月火水木金土日"[now.weekday()]
    lines = [f"# ニュース資料 {now:%Y年%m月%d日}（{weekday}）{now:%H:%M} 時点", ""]
    for sec in config["sections"]:
        items = sections.get(sec["key"], [])
        lines.append(f"## {sec['label']}（候補 {len(items)} 件、採用目安 {sec['count']}）")
        lines += [fmt_item(it) for it in items] or ["- （取得できず）"]
        lines.append("")

    lines.append("## アイドル情報の検索結果（無関係な記事も混ざっているので要判定）")
    for m in config.get("idols", {}).get("members", []):
        items = idols.get(m["name"], [])
        lines.append(f"### {m['name']}（読み: {m['reading']}／{m['about']}）")
        lines += [fmt_item(it) for it in items] or ["- （ヒットなし）"]
        lines.append("")

    lines.append("## 最近すでに紹介した話題（くり返さないこと）")
    lines += [f"- {r['date']}: {r['topic']}" for r in reported] or ["- （なし）"]
    lines.append("")

    if errors:
        lines.append("## 取得エラー（参考）")
        lines += [f"- {e}" for e in errors]

    (out / "news.md").write_text("\n".join(lines), encoding="utf-8")
    total = sum(len(v) for v in sections.values())
    print(f"news.md を作成: 一般ニュース {total} 件 / アイドル " + ", ".join(f"{k}:{len(v)}" for k, v in idols.items()))
    for e in errors:
        print(f"WARN {e}", file=sys.stderr)
    if total == 0:
        print("ニュースが1件も取得できませんでした", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
