"""Piper's phonemizer the way sherpa-onnx 1.13.3 runs it on a phone, on a desktop eSpeak NG.

The phone path (sherpa-onnx csrc/piper-phonemize-lexicon.cc, which calls piper-phonemize
78a788e src/phonemize.cpp):

  1. espeak_Initialize(SYNCHRONOUS, 0, <voice>/espeak-ng-data, 0), voice "en-us" from the model's
     metadata.
  2. espeak_TextToPhonemesWithTerminator(text, espeakCHARS_AUTO, IPA) once per clause.
  3. Each clause's IPA is NFD-decomposed and split into code points. "(en)" style language
     switch flags are dropped.
  4. The clause terminator adds a symbol: "." "?" "!" end a sentence, "," ":" ";" add the
     symbol and a space.
  5. Per sentence the token ids are ^, then each known code point followed by _, then $.
     Unknown code points are skipped. (Piper's own trainer also puts a _ after ^; sherpa does
     not.)

Build the library with scripts/build-espeak-lib.sh. A packaged espeak-ng also loads, without the
terminator call; clause punctuation is then guessed from the text.
"""
import ctypes
import hashlib
import os
import re
import shutil
import sys
import unicodedata

AUDIO_OUTPUT_SYNCHRONOUS = 2
CHARS_AUTO = 0
PHONEMES_IPA = 0x02
PHONEMES_ASCII = 0x00

CLAUSE_TYPE_SENTENCE = 0x00080000
CLAUSE_PERIOD = 40 | 0x00000000 | CLAUSE_TYPE_SENTENCE
CLAUSE_COMMA = 20 | 0x00001000 | 0x00040000
CLAUSE_QUESTION = 40 | 0x00002000 | CLAUSE_TYPE_SENTENCE
CLAUSE_EXCLAMATION = 45 | 0x00003000 | CLAUSE_TYPE_SENTENCE
CLAUSE_COLON = 30 | 0x00000000 | 0x00040000
CLAUSE_SEMICOLON = 30 | 0x00001000 | 0x00040000

STRESS = "ˈˌ"  # primary, secondary
REPO = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
DEFAULT_LIB = os.path.join(REPO, "build", "espeak", "lib",
                           "libespeak-ng.dylib" if sys.platform == "darwin" else "libespeak-ng.so")


def vela_data_dir(voice_data, dictionary="vela"):
    """An espeak-ng-data folder like the phone's: the voice's own, with Vela's en_dict
    (app/src/main/assets/pronunciation/en_dict) in place of the stock one unless [dictionary]
    is "stock". Copied under build/espeak/ so the voice folder is left alone."""
    tag = hashlib.sha1(os.path.abspath(voice_data).encode()).hexdigest()[:8]
    out = os.path.join(REPO, "build", "espeak", "data-%s-%s" % (dictionary, tag), "espeak-ng-data")
    if not os.path.isdir(out):
        shutil.copytree(voice_data, out)
        if dictionary == "vela":
            shutil.copyfile(os.path.join(REPO, "app", "src", "main", "assets", "pronunciation", "en_dict"),
                            os.path.join(out, "en_dict"))
    return out


class Espeak:
    """One eSpeak NG per process: the library keeps its state in globals."""

    def __init__(self, data_dir, lib_path=DEFAULT_LIB, voice="en-us"):
        self.lib = ctypes.CDLL(lib_path)
        rate = self.lib.espeak_Initialize(AUDIO_OUTPUT_SYNCHRONOUS, 0, data_dir.encode(), 0)
        if rate != 22050:
            raise RuntimeError("espeak_Initialize returned %d for %s" % (rate, data_dir))
        if self.lib.espeak_SetVoiceByName(voice.encode()) != 0:
            raise RuntimeError("no eSpeak voice " + voice)
        self.with_terminator = hasattr(self.lib, "espeak_TextToPhonemesWithTerminator")
        if self.with_terminator:
            f = self.lib.espeak_TextToPhonemesWithTerminator
            f.argtypes = [ctypes.POINTER(ctypes.c_void_p), ctypes.c_int, ctypes.c_int, ctypes.POINTER(ctypes.c_int)]
        else:
            f = self.lib.espeak_TextToPhonemes
            f.argtypes = [ctypes.POINTER(ctypes.c_void_p), ctypes.c_int, ctypes.c_int]
        f.restype = ctypes.c_char_p
        self._fn = f

    def clauses(self, text, mode=PHONEMES_IPA):
        """[(phonemes, terminator)] for each clause eSpeak reads in [text]."""
        buf = ctypes.create_string_buffer(text.encode("utf-8"))
        ptr = ctypes.c_void_p(ctypes.addressof(buf))
        out = []
        while ptr.value:
            if self.with_terminator:
                term = ctypes.c_int(0)
                res = self._fn(ctypes.byref(ptr), CHARS_AUTO, mode, ctypes.byref(term))
                t = term.value
            else:
                res = self._fn(ctypes.byref(ptr), CHARS_AUTO, mode)
                t = None
            out.append(((res or b"").decode("utf-8"), t))
        if not self.with_terminator:
            out = _guess_terminators(text, out)
        return out

    def sentences(self, text):
        """Piper's phoneme code points per sentence, as the phone builds them."""
        sentences, cur = [], None
        for ph, term in self.clauses(text):
            if cur is None:
                cur = []
                sentences.append(cur)
            cur.extend(_drop_language_flags(unicodedata.normalize("NFD", ph)))
            p = (term or 0) & 0x000FFFFF
            if p == CLAUSE_PERIOD:
                cur.append(".")
            elif p == CLAUSE_QUESTION:
                cur.append("?")
            elif p == CLAUSE_EXCLAMATION:
                cur.append("!")
            elif p == CLAUSE_COMMA:
                cur.extend([",", " "])
            elif p == CLAUSE_COLON:
                cur.extend([":", " "])
            elif p == CLAUSE_SEMICOLON:
                cur.extend([";", " "])
            if (term or 0) & CLAUSE_TYPE_SENTENCE == CLAUSE_TYPE_SENTENCE:
                cur = None
        return sentences

    def word(self, w):
        """One word or name read on its own, no clause punctuation: what a lexicon would hold."""
        ph = "".join(p for p, _ in self.clauses(w))
        return "".join(_drop_language_flags(unicodedata.normalize("NFD", ph))).strip()

    def ascii(self, w):
        """eSpeak's own phoneme mnemonics for [w] (the notation of places.tsv and en_extra)."""
        return " ".join(p.strip() for p, _ in self.clauses(w, PHONEMES_ASCII)).strip()


def _drop_language_flags(s):
    out, inside = [], False
    for c in s:
        if inside:
            inside = c != ")"
        elif c == "(":
            inside = True
        else:
            out.append(c)
    return out


def _guess_terminators(text, clauses):
    marks = re.findall(r"[.,;:?!](?=\s|$)", text)
    table = {".": CLAUSE_PERIOD, ",": CLAUSE_COMMA, ";": CLAUSE_SEMICOLON, ":": CLAUSE_COLON,
             "?": CLAUSE_QUESTION, "!": CLAUSE_EXCLAMATION}
    out = []
    for i, (ph, _) in enumerate(clauses):
        out.append((ph, table.get(marks[i]) if i < len(marks) else None))
    return out


def read_tokens(path):
    """tokens.txt of a sherpa-onnx Piper voice: symbol -> id (a line of only an id is the space)."""
    ids = {}
    with open(path, encoding="utf-8") as f:
        for line in f:
            line = line.rstrip("\r\n")
            if not line:
                continue
            parts = line.split(" ")
            if len(parts) == 2 and parts[0] == "":
                ids[" "] = int(parts[1])
            else:
                sym, _, num = line.rpartition(" ")
                ids[sym if sym else " "] = int(num)
    return ids


def to_ids(sentence, tokens):
    """sherpa's PiperPhonemesToIdsVits: ^, then id and _ per known symbol, then $."""
    pad, bos, eos = tokens["_"], tokens["^"], tokens["$"]
    ids = [bos]
    for p in sentence:
        if p in tokens:
            ids.extend([tokens[p], pad])
    ids.append(eos)
    return ids
