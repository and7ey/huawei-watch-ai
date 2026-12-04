#!/usr/bin/env python3
"""WristAI bridge: receive watch PCM from patched Health, send an answer back.

Run on the Mac; the bridge sets up `adb reverse` for both ports itself:

- 8766: patched Health plugin streams microphone PCM here;
- 8767: the speaker app fetches synthesized answer audio from here.

STT is local (whisper.cpp), the answer comes from DeepSeek. The text answer is
injected into the AI Voice UI via `am broadcast -a dev.wristai.INJECT`; the
spoken answer is synthesized with macOS `say` and played on the watch by the
`dev.wristai.speaker` helper over the HFP/SCO link.
"""
import http.server
import json
import math
import os
import shlex
import socket
import struct
import subprocess
import threading
import time
import urllib.error
import urllib.request
import uuid
import wave
from datetime import datetime

PCM_PORT = 8766
TTS_PORT = 8770
TTS_DIR = "/tmp/wristai_tts"
TTS_VOICE = os.environ.get("TTS_VOICE", "Milena")
SPEAKER_PKG = "dev.wristai.speaker"
# Epoch seconds until which captured audio is discarded (we are the ones
# talking: the SCO link loops our TTS back through the watch microphone).
MUTE_UNTIL = 0.0
# Shell-run helper: connects the watch's HFP profile, which an app cannot do.
HFP_HELPER = "/data/local/tmp/wristai/shellspeak.dex"
ADB = os.environ.get("ADB", "adb")
PHONE_SERIAL = os.environ.get("PHONE_SERIAL", "")

DEEPSEEK_MODEL = os.environ.get("DEEPSEEK_MODEL", "deepseek-chat")
DEEPSEEK_URL = "https://api.deepseek.com/chat/completions"
DEEPSEEK_PROMPT = (
    "Ты голосовой ассистент на умных часах. Ответь по-русски коротко: "
    "1–3 предложения, без списков и разметки."
)

WHISPER_BIN = os.environ.get("WHISPER_BIN", "whisper-cli")
WHISPER_MODEL = os.environ.get(
    "WHISPER_MODEL",
    os.path.join(os.path.dirname(os.path.abspath(__file__)), "models", "ggml-small.bin"),
)
WHISPER_LANG = os.environ.get("WHISPER_LANG", "ru")


def load_key(env_name: str, filename: str) -> str:
    key = os.environ.get(env_name, "").strip()
    if key:
        return key
    root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    for path in (os.path.join(root, filename), filename):
        try:
            with open(path, encoding="utf-8") as fh:
                return fh.read().strip()
        except OSError:
            continue
    return ""


DEEPSEEK_KEY = load_key("DEEPSEEK_API_KEY", "deepseek_key.txt")
RATE = 16000
CHANNELS = 1
SAMPLE_WIDTH = 2
CHUNK = 3200  # 100 ms
SPEECH_RMS = 220
SILENCE_RMS = 140
SILENCE_CHUNKS = 8  # 800 ms
PREROLL_CHUNKS = 3
MAX_SECONDS = 20


def rms(data: bytes) -> float:
    if len(data) < 2:
        return 0.0
    n = len(data) // 2
    total = 0
    for (s,) in struct.iter_unpack("<h", data[: n * 2]):
        total += s * s
    return math.sqrt(total / n)


def save_wav(pcm: bytes, path: str) -> None:
    with wave.open(path, "wb") as w:
        w.setnchannels(CHANNELS)
        w.setsampwidth(SAMPLE_WIDTH)
        w.setframerate(RATE)
        w.writeframes(pcm)


def adb(*args: str, timeout: int = 15) -> subprocess.CompletedProcess:
    cmd = [ADB]
    if PHONE_SERIAL:
        cmd += ["-s", PHONE_SERIAL]
    return subprocess.run(cmd + list(args), capture_output=True, text=True, timeout=timeout)


def ensure_reverse() -> None:
    """Phone -> Mac tunnels used by the plugin (PCM) and the speaker (TTS)."""
    for port in (PCM_PORT, TTS_PORT):
        result = adb("reverse", f"tcp:{port}", f"tcp:{port}")
        text = (result.stdout or result.stderr or "").strip()
        print(f"[adb] reverse {port}: {text}", flush=True)


def send_answer(text: str, asr: str = "") -> None:
    # The app-side WristAiReceiver runs in the main com.huawei.health process
    # and calls oae.a(asr, text) -> serviceId 0x31.
    inner = (
        "am broadcast -a dev.wristai.INJECT -p com.huawei.health"
        f" --es text {shlex.quote(text)}"
        f" --es asr {shlex.quote(asr)}"
    )
    result = adb("shell", inner)
    out = (result.stdout or result.stderr or "").strip().splitlines()
    print(f"[answer] {text} -> {out[-1] if out else 'no output'}", flush=True)
    if result.returncode != 0:
        print(f"[answer] broadcast failed rc={result.returncode}", flush=True)


def mute_for(seconds: float) -> None:
    global MUTE_UNTIL
    MUTE_UNTIL = max(MUTE_UNTIL, time.time() + seconds)


def is_muted() -> bool:
    return time.time() < MUTE_UNTIL


def speak_answer(text: str) -> None:
    """Synthesize the answer on the Mac and play it on the watch.

    Playback runs in the shell helper, not in an app: the watch is an HFP
    hands-free unit, so its speaker only gets audio over SCO, and bringing up
    the HFP profile + active device + SCO link needs BLUETOOTH_PRIVILEGED.
    The helper does all of that and plays the WAV it downloads from this bridge.
    """
    if os.environ.get("WRISTAI_TTS", "1") == "0":
        return
    try:
        path = synthesize(text)
        if not path:
            return
        # Cover the whole playback plus a tail for the SCO echo, so the watch's
        # own speaker output is never transcribed as a new question.
        mute_for(os.path.getsize(path) / (RATE * SAMPLE_WIDTH) + 3.0)
        print(f"[mute] until +{MUTE_UNTIL - time.time():.1f}s", flush=True)
        if speak_via_helper(path):
            mute_for(2.0)
            return
        speak_via_app(path)
        mute_for(2.0)
    except Exception as exc:  # noqa: BLE001 - voice is optional
        print(f"[speak] failed: {exc}", flush=True)


def speak_via_helper(path: str) -> bool:
    """Play the WAV from /data/local/tmp/wristai/shellspeak.dex (shell user)."""
    name = os.path.basename(path)
    url = f"http://127.0.0.1:{TTS_PORT}/{name}"
    inner = (
        f"CLASSPATH={HFP_HELPER} app_process /system/bin ShellSpeak "
        f"{shlex.quote(url)}"
    )
    result = adb("shell", inner, timeout=120)
    text = ((result.stdout or "") + (result.stderr or "")).strip()
    lines = [line.split("WristAIShellSpeak: ")[-1] for line in text.splitlines()]
    tail = "; ".join(line for line in lines[-6:] if line)
    ok = result.returncode == 0 and "played=" in text and "FATAL" not in text
    print(f"[speak] {name} helper {'ok' if ok else 'failed'}: {tail}", flush=True)
    return ok


def speak_via_app(path: str) -> None:
    """Fallback: let the companion app play the WAV over SCO itself."""
    name = os.path.basename(path)
    url = f"http://127.0.0.1:{TTS_PORT}/{name}"
    inner = (
        "am broadcast -a dev.wristai.SPEAK --include-stopped-packages"
        f" -p {SPEAKER_PKG} --es url {shlex.quote(url)}"
    )
    result = adb("shell", inner)
    out = (result.stdout or result.stderr or "").strip().splitlines()
    print(f"[speak] {name} app -> {out[-1] if out else 'no output'}", flush=True)


def synthesize(text: str) -> str:
    os.makedirs(TTS_DIR, exist_ok=True)
    stem = os.path.join(TTS_DIR, f"answer_{datetime.now():%H%M%S}_{uuid.uuid4().hex[:6]}")
    aiff = stem + ".aiff"
    wav = stem + ".wav"
    started = time.time()
    say = subprocess.run(
        ["say", "-v", TTS_VOICE, "-r", "190", "-o", aiff, text],
        capture_output=True, text=True, timeout=60,
    )
    if say.returncode != 0:
        raise RuntimeError((say.stderr or say.stdout or "say failed").strip()[:200])
    ff = subprocess.run(
        ["ffmpeg", "-y", "-loglevel", "error", "-i", aiff,
         "-ar", str(RATE), "-ac", "1", "-c:a", "pcm_s16le", wav],
        capture_output=True, text=True, timeout=60,
    )
    try:
        os.remove(aiff)
    except OSError:
        pass
    if ff.returncode != 0:
        raise RuntimeError((ff.stderr or ff.stdout or "ffmpeg failed").strip()[:200])
    print(f"[tts] {os.path.basename(wav)} {os.path.getsize(wav)} bytes in {time.time() - started:.1f}s", flush=True)
    # Keep only the last few files so /tmp does not grow forever.
    files = sorted(f for f in os.listdir(TTS_DIR) if f.endswith(".wav"))
    for old in files[:-10]:
        try:
            os.remove(os.path.join(TTS_DIR, old))
        except OSError:
            pass
    return wav


def serve_tts() -> None:
    os.makedirs(TTS_DIR, exist_ok=True)

    class QuietHandler(http.server.SimpleHTTPRequestHandler):
        def __init__(self, *args, **kwargs):
            super().__init__(*args, directory=TTS_DIR, **kwargs)

        def log_message(self, *args):
            pass

    httpd = http.server.ThreadingHTTPServer(("127.0.0.1", TTS_PORT), QuietHandler)
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    print(f"[tts] http on {TTS_PORT} dir={TTS_DIR}", flush=True)


def transcribe(pcm: bytes) -> str:
    """Speech -> text with local whisper.cpp (no cloud, works from Russia)."""
    if not os.path.exists(WHISPER_MODEL):
        raise RuntimeError(f"нет модели whisper: {WHISPER_MODEL}")
    wav_path = f"/tmp/wristai_stt_{os.getpid()}.wav"
    save_wav(pcm, wav_path)
    out_base = wav_path[:-4]
    cmd = [
        WHISPER_BIN, "-m", WHISPER_MODEL, "-f", wav_path,
        "-l", WHISPER_LANG, "-nt", "-otxt", "-of", out_base, "-np",
    ]
    started = time.time()
    result = subprocess.run(cmd, capture_output=True, text=True, timeout=180)
    if result.returncode != 0:
        raise RuntimeError((result.stderr or result.stdout or "whisper failed").strip()[:200])
    txt_path = out_base + ".txt"
    text = ""
    try:
        with open(txt_path, encoding="utf-8") as fh:
            text = fh.read().strip()
    except OSError:
        text = (result.stdout or "").strip()
    for suffix in (".wav", ".txt"):
        try:
            os.remove(out_base + suffix)
        except OSError:
            pass
    print(f"[stt] {time.time() - started:.1f}s: {text}", flush=True)
    return text


def ask_deepseek(question: str) -> str:
    if not DEEPSEEK_KEY:
        raise RuntimeError("нет ключа DeepSeek")
    payload = {
        "model": DEEPSEEK_MODEL,
        "messages": [
            {"role": "system", "content": DEEPSEEK_PROMPT},
            {"role": "user", "content": question},
        ],
        "max_tokens": 300,
        "temperature": 0.6,
        "stream": False,
    }
    body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
    last = ""
    for attempt in range(3):
        req = urllib.request.Request(
            DEEPSEEK_URL,
            data=body,
            headers={
                "Content-Type": "application/json",
                "Authorization": f"Bearer {DEEPSEEK_KEY}",
            },
        )
        try:
            with urllib.request.urlopen(req, timeout=60) as resp:
                data = json.loads(resp.read().decode("utf-8"))
            answer = data["choices"][0]["message"]["content"].strip()
            print(f"[deepseek] {DEEPSEEK_MODEL} ok chars={len(answer)}", flush=True)
            return answer
        except urllib.error.HTTPError as exc:
            detail = exc.read().decode("utf-8", "replace")[:200]
            last = f"HTTP {exc.code}: {detail}"
            print(f"[deepseek] attempt {attempt + 1} failed {last}", flush=True)
            if exc.code not in (429, 500, 502, 503):
                break
        except Exception as exc:  # noqa: BLE001 - keep the watch path alive
            last = str(exc)
            print(f"[deepseek] attempt {attempt + 1} failed {last}", flush=True)
        time.sleep(2)
    raise RuntimeError(last or "deepseek failed")


def make_answer(pcm: bytes) -> tuple[str, str]:
    """Recorded utterance -> (transcript, answer).

    STT runs locally (whisper.cpp), the answer comes from DeepSeek.
    """
    try:
        text = transcribe(pcm)
    except Exception as exc:  # noqa: BLE001
        return "", f"Ошибка распознавания: {exc}"[:200]
    if not text:
        return "", "Не расслышал вопрос, попробуйте ещё раз."
    try:
        return text, ask_deepseek(text)
    except Exception as exc:  # noqa: BLE001
        return text, f"Не удалось получить ответ: {exc}"[:200]


def handle_client(conn: socket.socket) -> None:
    stamp = datetime.now().strftime("%H%M%S")
    raw_path = f"/tmp/live_{stamp}.pcm"
    raw = open(raw_path, "wb")
    print(f"[pcm] client connected -> {raw_path}", flush=True)
    buf = bytearray()
    speaking = False
    silence = 0
    preroll = []
    utterance = bytearray()
    started_at = 0.0
    total = 0

    def process(pcm: bytes) -> None:
        if is_muted():
            print("[vad] utterance dropped (own playback)", flush=True)
            return
        print(f"[vad] speech end bytes={len(pcm)}")
        if len(pcm) < RATE * SAMPLE_WIDTH // 2:
            return
        path = f"/tmp/utterance_{datetime.now():%H%M%S}.wav"
        save_wav(pcm, path)
        print(f"[wav] {path}")
        asr, text = make_answer(pcm)
        try:
            send_answer(text, asr)
        except Exception as exc:
            print(f"[answer] failed: {exc}")
        threading.Thread(
            target=speak_answer, args=(text,), daemon=True
        ).start()

    try:
        while True:
            data = conn.recv(CHUNK)
            if not data:
                break
            if is_muted():
                # Do not feed our own TTS back into ASR.
                total += len(data)
                continue
            raw.write(data)
            raw.flush()
            total += len(data)
            buf.extend(data)
            while len(buf) >= CHUNK:
                chunk = bytes(buf[:CHUNK])
                del buf[:CHUNK]
                level = rms(chunk)
                if not speaking:
                    preroll.append(chunk)
                    if len(preroll) > PREROLL_CHUNKS:
                        preroll.pop(0)
                    if level > SPEECH_RMS:
                        speaking = True
                        silence = 0
                        utterance = bytearray(b"".join(preroll))
                        started_at = time.time()
                        print(f"[vad] speech start rms={level:.0f}")
                else:
                    utterance.extend(chunk)
                    if level < SILENCE_RMS:
                        silence += 1
                    else:
                        silence = 0
                    too_long = time.time() - started_at > MAX_SECONDS
                    if silence >= SILENCE_CHUNKS or too_long:
                        process(bytes(utterance))
                        speaking = False
                        silence = 0
                        preroll = []
                        utterance = bytearray()
    except Exception as exc:
        print(f"[pcm] error: {exc}")
    finally:
        if speaking and utterance:
            # Huawei closes the mic the moment its own assistant replies; do not
            # lose the audio we already have.
            process(bytes(utterance))
        conn.close()
        try:
            raw.close()
        except Exception:
            pass
        print(f"[pcm] client disconnected bytes={total}", flush=True)


def main() -> None:
    ensure_reverse()
    serve_tts()
    srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    srv.bind(("127.0.0.1", PCM_PORT))
    srv.listen(2)
    print(f"[pcm] listening on {PCM_PORT}")
    print(f"[cfg] stt=whisper.cpp model={os.path.basename(WHISPER_MODEL)} lang={WHISPER_LANG}", flush=True)
    print(f"[cfg] llm=deepseek model={DEEPSEEK_MODEL} key={'ok' if DEEPSEEK_KEY else 'missing'}", flush=True)
    while True:
        conn, _ = srv.accept()
        threading.Thread(target=handle_client, args=(conn,), daemon=True).start()


if __name__ == "__main__":
    main()
