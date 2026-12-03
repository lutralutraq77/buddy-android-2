"""Buddy's voice input on this phone (WhisperDictation): keeps a whisper.cpp model loaded between dictations.

Usage: python3 -I whisper-worker.py <ggml model file> <threads>

Prints {"ready": true} once the model is loaded. Then reads one request per line on stdin,
{"wav": "/path/to/16kHz-mono-16bit.wav", "lang": "fr"}, and answers each with one line, {"text": "..."} or
{"error": "..."}. Ends when stdin closes (Buddy stops it once it has been idle for a few minutes).
"""
import json
import os
import re
import sys
import wave

RATE = 16000


def main():
    # whisper.cpp writes to the C library's stdout and stderr: Buddy's answers get a stdout of their own, and anything
    # else that's printed goes to the log (stderr), where it can't be mistaken for an answer
    out = os.fdopen(os.dup(1), "w", encoding="utf-8")
    os.dup2(2, 1)
    sys.stdout = sys.stderr

    def reply(obj):
        out.write(json.dumps(obj, ensure_ascii=False) + "\n")
        out.flush()

    if len(sys.argv) != 3 or not os.path.isfile(sys.argv[1]):
        reply({"error": "the speech model isn't on the phone"})  # (pywhispercpp would download one itself)
        return 1
    try:
        import numpy as np
        from pywhispercpp.model import Model

        model = Model(sys.argv[1], n_threads=int(sys.argv[2]), print_progress=False, print_realtime=False,
                      print_timestamps=False, no_context=True, translate=False)
    except Exception as e:  # noqa: BLE001 (any failure is reported to Buddy, which shows it)
        reply({"error": "couldn't load the speech model: %s" % e})
        return 1
    reply({"ready": True})

    for line in sys.stdin:
        line = line.strip()
        if not line:
            continue
        try:
            req = json.loads(line)
            lang = str(req.get("lang") or "auto").lower()
            if lang != "auto" and not re.fullmatch(r"[a-z]{2,3}", lang):
                lang = "auto"
            audio = read_wav(str(req["wav"]), np)
            segments = model.transcribe(audio, language=lang)
            reply({"text": clean(" ".join(s.text.strip() for s in segments))})
        except Exception as e:  # noqa: BLE001
            reply({"error": str(e) or e.__class__.__name__})
    return 0


def read_wav(path, np):
    """The recording as whisper.cpp takes it: float32 samples in -1..1, at least a second long."""
    with wave.open(path, "rb") as w:
        if w.getframerate() != RATE or w.getsampwidth() != 2 or w.getnchannels() != 1:
            raise ValueError("the recording isn't 16 kHz mono 16-bit")
        raw = w.readframes(w.getnframes())
    audio = np.frombuffer(raw, dtype="<i2").astype(np.float32) / 32768.0
    if audio.size < RATE * 11 // 10:  # whisper.cpp skips anything under a second: pad with silence
        audio = np.concatenate([audio, np.zeros(RATE * 11 // 10 - audio.size, dtype=np.float32)])
    return audio


def clean(text):
    """The words only: whisper marks silence and noises in brackets ([BLANK_AUDIO], [Music], (wind blowing))."""
    text = re.sub(r"\[[^\]]*\]", " ", text)
    text = re.sub(r"\s+", " ", text).strip()
    if re.fullmatch(r"[(*][^)*]*[)*]", text):
        return ""
    return text


if __name__ == "__main__":
    sys.exit(main())
