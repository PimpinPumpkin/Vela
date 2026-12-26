"""Speaks the guidance lines with a Piper voice the way a phone does, transcribes them with Whisper,
and lists the lines whose transcript does not match. Whisper forgives a lot, so a flagged line is a
line to listen to, not a verdict.

    ./gradlew :core:testDebugUnitTest --tests '*SpokenLinesTest*'   # writes the spoken lines
    <venv>/bin/python -I tools/pronunciation/listen_check.py --voice <unpacked sherpa Piper voice> \
        --out <folder> [--lexicon cmudict --cmudict cmudict.dict] [--whisper large-v2]

Needs numpy, onnxruntime and faster-whisper in the Python that runs it, and the Whisper model in
the Hugging Face cache (nothing is fetched: local files only).

Synthesis copies PiperSynth: eSpeak with Vela's en_dict through espeak_piper.py, noise scales
0.45 and 0.55, speed 0.8 (the fleet default), one model run per sentence, and the spliced pauses
(0.32 s after a sentence, 0.16 s after a clause, scaled by 0.8 / speed).

--lexicon cmudict reads the names in each line from CMUdict instead, handed to eSpeak as inline
phonemes (compare.inject), the path a phone could use. Words already in Vela's en_dict place list
keep their entry. The voice samples noise, so one render can drop a consonant the next one keeps:
--renders 3 flags a line only when most renders are misheard, and --changed-only limits an A/B run
to the lines whose tokens the lexicon changes.
"""
import argparse
import os
import re
import sys
import time
import wave

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import espeak_piper as ep  # noqa: E402

REPO = ep.REPO
PAUSE_SEC, CLAUSE_PAUSE_SEC, PAUSE_TUNED_SPEED = 0.32, 0.16, 0.8


# ---------------------------------------------------------------- synthesis

class Voice:
    def __init__(self, voice_dir, lib, threads=2, speed=0.8):
        import numpy as np
        import onnxruntime as ort
        self.np = np
        name = [f for f in os.listdir(voice_dir) if f.endswith(".onnx")][0]
        opts = ort.SessionOptions()
        opts.intra_op_num_threads = threads
        opts.inter_op_num_threads = 1
        self.sess = ort.InferenceSession(os.path.join(voice_dir, name), opts, providers=["CPUExecutionProvider"])
        self.tokens = ep.read_tokens(os.path.join(voice_dir, "tokens.txt"))
        self.espeak = ep.Espeak(ep.vela_data_dir(os.path.join(voice_dir, "espeak-ng-data"), "vela"), lib)
        self.speed = speed
        self.rate = 22050

    def sentence_ids(self, text):
        return [ep.to_ids(s, self.tokens) for s in self.espeak.sentences(text)]

    def render(self, text):
        """Audio for one fragment, and the seconds spent phonemizing and running the model."""
        np = self.np
        t0 = time.perf_counter()
        ids = self.sentence_ids(text)
        t1 = time.perf_counter()
        chunks = []
        for seq in ids:
            x = np.array([seq], dtype=np.int64)
            scales = np.array([0.45, 1.0 / self.speed, 0.55], dtype=np.float32)
            out = self.sess.run(None, {"input": x, "input_lengths": np.array([x.shape[1]], dtype=np.int64),
                                       "scales": scales})[0]
            chunks.append(out.reshape(-1))
        t2 = time.perf_counter()
        audio = np.concatenate(chunks) if chunks else np.zeros(0, np.float32)
        return audio, t1 - t0, t2 - t1

    def line(self, fragments):
        np = self.np
        parts, g2p_s, model_s = [], 0.0, 0.0
        for text, pause in fragments:
            a, g, m = self.render(text)
            parts.append(a)
            g2p_s += g
            model_s += m
            gap = {"sentence": PAUSE_SEC, "clause": CLAUSE_PAUSE_SEC}.get(pause, 0.0)
            if gap:
                parts.append(np.zeros(int(self.rate * gap * PAUSE_TUNED_SPEED / self.speed), np.float32))
        return np.concatenate(parts), g2p_s, model_s


def to_16k(audio, rate):
    """Band-limited resampling to Whisper's 16 kHz (FFT truncation), so no audio library decodes
    the files."""
    import numpy as np
    n = int(round(len(audio) * 16000 / rate))
    spec = np.fft.rfft(audio)[: n // 2 + 1]
    return (np.fft.irfft(spec, n) * (n / len(audio))).astype(np.float32)


def write_wav(path, audio, rate):
    import numpy as np
    pcm = (np.clip(audio, -1, 1) * 32767).astype("<i2")
    with wave.open(path, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(rate)
        w.writeframes(pcm.tobytes())


# ---------------------------------------------------------------- the lexicon path

class LexiconRewrite:
    """Puts CMUdict phonemes inline for the names in a line: capitalized words after the first,
    other than the road types, compass words and route words expandForSpeech writes, that CMUdict
    knows and Vela's place list does not. Everything else stays with eSpeak."""

    ROAD_WORDS = set("""street avenue boulevard road drive lane court parkway highway place terrace circle square
        trail expressway freeway airport international intercontinental north south east west northeast northwest
        southeast southwest interstate state route exit ramp pm am""".split())

    def __init__(self, cmudict):
        import arpabet
        import compare
        self.lex = arpabet.LexiconG2p(cmudict, None)
        self.inject = compare.inject
        self.places = set()
        with open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "places.tsv"), encoding="utf-8") as f:
            for line in f:
                if not line.startswith("#") and "\t" in line:
                    self.places.add(line.split("\t", 1)[0].lower())

    def __call__(self, text):
        def swap(m):
            w = m.group(0)
            if (m.start() == 0 or not w[0].isupper() or w.isupper() or w.lower() in self.places
                    or w.lower() in self.ROAD_WORDS):
                return w
            mn, src = self.lex.mnemonics(w)
            return self.inject(mn) if mn and src == "cmudict" else w
        return re.sub(r"(?<![0-9A-Za-z'])[A-Za-z][A-Za-z']+(?![0-9A-Za-z])", swap, text)


# ---------------------------------------------------------------- transcript comparison

ONES = "zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen".split()
TENS = "_ _ twenty thirty forty fifty sixty seventy eighty ninety".split()
ORD = {"one": "first", "two": "second", "three": "third", "five": "fifth", "eight": "eighth", "nine": "ninth",
       "twelve": "twelfth"}


def number_words(n):
    if n < 20:
        return ONES[n]
    if n < 100:
        return TENS[n // 10] + ("" if n % 10 == 0 else " " + ONES[n % 10])
    if n < 1000:
        return ONES[n // 100] + " hundred" + ("" if n % 100 == 0 else " " + number_words(n % 100))
    if n < 1000000:
        return number_words(n // 1000) + " thousand" + ("" if n % 1000 == 0 else " " + number_words(n % 1000))
    return str(n)


def ordinal_words(n):
    words = number_words(n).split()
    last = words[-1]
    if last in ORD:
        words[-1] = ORD[last]
    elif last.endswith("y"):
        words[-1] = last[:-1] + "ieth"
    else:
        words[-1] = last + "th"
    return " ".join(words)


EQUIVALENT = {
    "st": "street", "ave": "avenue", "blvd": "boulevard", "rd": "road", "dr": "drive", "hwy": "highway",
    "pkwy": "parkway", "ln": "lane", "jr": "junior", "nw": "northwest", "ne": "northeast", "sw": "southwest",
    "se": "southeast", "i": "interstate", "ok": "okay", "u": "u", "pm": "p m", "am": "a m", "mi": "miles",
    "ft": "feet",
}


def normalize(text):
    t = text.lower().replace("’", "'")
    t = re.sub(r"\b(\d{1,2})[:.](\d{2})\s*([ap])\.?\s*m\b\.?", lambda m: "%s %s %s m" % (
        number_words(int(m.group(1))), "" if m.group(2) == "00" else (
            "oh " + ONES[int(m.group(2))] if int(m.group(2)) < 10 else number_words(int(m.group(2)))), m.group(3)), t)
    t = re.sub(r"\b([ap])\.m\.", r"\1 m", t)
    t = re.sub(r"(\d+)\.(\d+)", lambda m: number_words(int(m.group(1))) + " point " + " ".join(ONES[int(d)] for d in m.group(2)), t)
    t = re.sub(r"(\d+)(st|nd|rd|th)\b", lambda m: ordinal_words(int(m.group(1))), t)
    t = re.sub(r"(\d+)([a-z])\b", r"\1 \2", t)
    t = re.sub(r"\d+", lambda m: number_words(int(m.group(0))), t)
    t = re.sub(r"[^a-z' ]+", " ", t)
    words = []
    for w in t.split():
        w = w.strip("'")
        words.extend(EQUIVALENT.get(w, w).split())
    # Spoken forms that come out as one word or two.
    joined = " ".join(words)
    for a, b in (("north west", "northwest"), ("north east", "northeast"), ("south west", "southwest"),
                 ("south east", "southeast"), ("u turn", "uturn"), ("u s", "us"), ("free way", "freeway"),
                 ("on to", "onto")):
        joined = re.sub(r"\b%s\b" % a, b, joined)
    # "128th" is said "one twenty eighth" and written back as "128th": compare without "hundred".
    return [w for w in joined.split() if w != "hundred"]


def word_diff(expected, heard):
    import compare
    ops = compare.align(expected, heard)
    return [(x, y) for op, x, y in ops if op != "="]


# ---------------------------------------------------------------- main

def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--voice", required=True)
    ap.add_argument("--lines", default=os.path.join(REPO, "core", "build", "pronunciation", "spoken-lines.tsv"))
    ap.add_argument("--out", required=True)
    ap.add_argument("--lib", default=ep.DEFAULT_LIB)
    ap.add_argument("--lexicon", choices=["espeak", "cmudict"], default="espeak")
    ap.add_argument("--cmudict")
    ap.add_argument("--whisper", default="large-v2")
    ap.add_argument("--threads", type=int, default=2)
    ap.add_argument("--renders", type=int, default=1, help="render and transcribe each line this many times")
    ap.add_argument("--changed-only", action="store_true", help="with --lexicon, only the lines whose tokens it changes")
    ap.add_argument("--rescore", action="store_true", help="compare the transcripts in <out>/report.tsv again, no audio")
    a = ap.parse_args()
    if a.rescore:
        return rescore(os.path.join(a.out, "report.tsv"))
    os.makedirs(a.out, exist_ok=True)
    rows = []
    with open(a.lines, encoding="utf-8") as f:
        for raw in f:
            cols = raw.rstrip("\n").split("\t")
            if len(cols) >= 3:
                rows.append((cols[0], list(zip(cols[1::2], cols[2::2]))))
    rewrite = LexiconRewrite(a.cmudict) if a.lexicon == "cmudict" else (lambda s: s)
    if a.changed_only:
        plain = LexiconRewrite(a.cmudict)
        voice0 = Voice(a.voice, a.lib, a.threads)
        rows = [r for r in rows if any(voice0.sentence_ids(t) != voice0.sentence_ids(plain(t)) for t, _ in r[1])]
        print("%d lines change tokens" % len(rows))
    voice = Voice(a.voice, a.lib, a.threads)
    rendered = []
    g2p_total = model_total = audio_total = 0.0
    n_rendered = 0
    for i, (display, frags) in enumerate(rows):
        frags2 = [(rewrite(t), p) for t, p in frags]
        takes = []
        for k in range(a.renders):
            audio, g, m = voice.line(frags2)
            write_wav(os.path.join(a.out, "%03d-%d.wav" % (i, k)), audio, voice.rate)
            g2p_total, model_total, audio_total = g2p_total + g, model_total + m, audio_total + len(audio) / voice.rate
            n_rendered += 1
            takes.append(to_16k(audio, voice.rate))
        rendered.append((i, display, " ".join(t for t, _ in frags), takes))
    print("synthesized %d renders, %.1f s of audio: phonemes %.1f ms a render, model %.0f ms a render, "
          "real-time factor %.3f (%d threads, this machine)" % (
              n_rendered, audio_total, 1000 * g2p_total / max(1, n_rendered), 1000 * model_total / max(1, n_rendered),
              (g2p_total + model_total) / max(1e-9, audio_total), a.threads))

    from faster_whisper import WhisperModel
    model = WhisperModel(a.whisper, device="cpu", compute_type="int8", local_files_only=True)
    flagged = misheard = 0
    report = os.path.join(a.out, "report.tsv")
    with open(report, "w", encoding="utf-8") as rep:
        rep.write("line\tdisplay\tspoken\theard\tdifferences\n")
        for i, display, spoken, takes in rendered:
            bad = 0
            for audio16 in takes:
                segs, _ = model.transcribe(audio16, language="en", beam_size=5, temperature=0.0,
                                           condition_on_previous_text=False, without_timestamps=True)
                heard = " ".join(s.text.strip() for s in segs)
                diff = word_diff(normalize(spoken), normalize(heard))
                bad += bool(diff)
                rep.write("%d\t%s\t%s\t%s\t%s\n" % (i, display, spoken, heard,
                                                     "; ".join("%s -> %s" % (x or "-", y or "-") for x, y in diff)))
                print("%3d %s %-48s | %s" % (i, "FLAG" if diff else "ok  ", display[:48], heard))
            misheard += bad
            flagged += bad * 2 > len(takes)
    print("flagged %d of %d lines (misheard in most renders); %d of %d renders misheard; report %s" % (
        flagged, len(rendered), misheard, n_rendered, report))


def rescore(report):
    flagged = total = 0
    with open(report, encoding="utf-8") as f:
        next(f)
        for line in f:
            i, display, spoken, heard = line.rstrip("\n").split("\t")[:4]
            diff = word_diff(normalize(spoken), normalize(heard))
            total += 1
            if diff:
                flagged += 1
                print("%3s FLAG %-48s | %s | %s" % (i, display[:48], heard, "; ".join(
                    "%s -> %s" % (x or "-", y or "-") for x, y in diff)))
    print("flagged %d of %d lines" % (flagged, total))


if __name__ == "__main__":
    main()
