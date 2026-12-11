"""work/script.txt を VOICEVOX（ずんだもん）で読み上げて work/episode.mp3 を作る。

前提: VOICEVOX ENGINE が http://localhost:50021 で動いていること、ffmpeg が入っていること。
使い方: python scripts/synthesize.py [--engine http://localhost:50021]
"""
from __future__ import annotations

import argparse
import io
import json
import re
import subprocess
import sys
import time
import urllib.parse
import urllib.request
import wave
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent


def wait_for_engine(base: str, timeout: int = 300) -> None:
    deadline = time.time() + timeout
    while time.time() < deadline:
        try:
            with urllib.request.urlopen(f"{base}/version", timeout=5) as res:
                print(f"VOICEVOX ENGINE {res.read().decode().strip()} 起動確認")
                return
        except Exception:
            time.sleep(3)
    raise RuntimeError("VOICEVOX ENGINE が起動しませんでした")


def post(url: str, body: bytes | None = None, timeout: int = 120) -> bytes:
    req = urllib.request.Request(url, data=body if body is not None else b"", method="POST")
    if body is not None:
        req.add_header("Content-Type", "application/json")
    for attempt in range(3):
        try:
            with urllib.request.urlopen(req, timeout=timeout) as res:
                return res.read()
        except Exception:
            if attempt == 2:
                raise
            time.sleep(5)
    raise AssertionError


def synth(base: str, text: str, speaker: int, speed: float) -> bytes:
    q = urllib.parse.urlencode({"text": text, "speaker": speaker})
    query = json.loads(post(f"{base}/audio_query?{q}"))
    query["speedScale"] = speed
    query["prePhonemeLength"] = 0.05
    query["postPhonemeLength"] = 0.05
    return post(f"{base}/synthesis?speaker={speaker}", json.dumps(query).encode("utf-8"))


def split_sentences(paragraph: str) -> list[str]:
    paragraph = re.sub(r"\s+", "", paragraph)
    parts = re.findall(r"[^。！？!?]+[。！？!?]*", paragraph)
    return [p for p in parts if p.strip()]


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--engine", default="http://localhost:50021")
    ap.add_argument("--config", default=str(ROOT / "config.json"))
    ap.add_argument("--work", default=str(ROOT / "work"))
    args = ap.parse_args()

    voice = json.loads(Path(args.config).read_text(encoding="utf-8"))["voice"]
    work = Path(args.work)
    text = (work / "script.txt").read_text(encoding="utf-8").strip()
    paragraphs = [p for p in re.split(r"\n\s*\n", text) if p.strip()]
    if not paragraphs:
        print("script.txt が空です", file=sys.stderr)
        return 1

    wait_for_engine(args.engine)

    params = None
    frames: list[bytes] = []

    def silence(sec: float) -> bytes:
        assert params is not None
        n = int(params.framerate * sec)
        return b"\x00" * (n * params.sampwidth * params.nchannels)

    count = 0
    started = time.time()
    for pi, para in enumerate(paragraphs):
        for si, sentence in enumerate(split_sentences(para)):
            wav_bytes = synth(args.engine, sentence, voice["speaker_id"], voice["speed_scale"])
            with wave.open(io.BytesIO(wav_bytes)) as w:
                if params is None:
                    params = w.getparams()
                    frames.append(silence(0.5))
                elif si > 0:
                    frames.append(silence(voice["pause_sentence_sec"]))
                frames.append(w.readframes(w.getnframes()))
            count += 1
        if pi < len(paragraphs) - 1:
            frames.append(silence(voice["pause_paragraph_sec"]))
    frames.append(silence(1.0))
    assert params is not None

    wav_path = work / "episode.wav"
    with wave.open(str(wav_path), "wb") as out:
        out.setnchannels(params.nchannels)
        out.setsampwidth(params.sampwidth)
        out.setframerate(params.framerate)
        out.writeframes(b"".join(frames))
    with wave.open(str(wav_path)) as w:
        duration = w.getnframes() / w.getframerate()

    mp3_path = work / "episode.mp3"
    subprocess.run(
        ["ffmpeg", "-y", "-loglevel", "error", "-i", str(wav_path),
         "-ac", "1", "-b:a", voice["mp3_bitrate"], "-id3v2_version", "3", str(mp3_path)],
        check=True,
    )
    (work / "audio.json").write_text(
        json.dumps({"duration_sec": round(duration), "bytes": mp3_path.stat().st_size}), encoding="utf-8"
    )
    print(f"{count} 文を合成（{time.time() - started:.0f} 秒）→ {mp3_path.name} {duration / 60:.1f} 分")
    return 0


if __name__ == "__main__":
    sys.exit(main())
