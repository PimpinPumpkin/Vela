"""A lexicon-plus-G2P phonemizer that speaks eSpeak's dialect: CMUdict first, g2p_en's small GRU
model for words CMUdict lacks, both turned into eSpeak NG's own phoneme mnemonics (the notation of
places.tsv) so eSpeak can read them back as the IPA the Piper voices were trained on.

Inputs are files the caller downloads and passes in (nothing here fetches):
  cmudict.dict     github.com/cmusphinx/cmudict (BSD-2-Clause style)
  checkpoint20.npz the g2p_en 2.1.0 wheel on PyPI (Apache-2.0), about 150k weights
"""
import re

import unicodedata

# CMUdict vowel -> eSpeak en-us mnemonic, by stress (1 primary, 2 secondary, 0 none).
VOWELS = {
    "AA": "A:", "AE": "a", "AW": "aU", "AY": "aI", "EH": "E", "EY": "eI", "IH": "I",
    "IY": "i:", "OW": "oU", "OY": "OI", "UH": "U", "UW": "u:", "AO": "O:",
}
CONSONANTS = {
    "B": "b", "CH": "tS", "D": "d", "DH": "D", "F": "f", "G": "g", "HH": "h", "JH": "dZ", "K": "k",
    "L": "l", "M": "m", "N": "n", "NG": "N", "P": "p", "R": "r", "S": "s", "SH": "S", "T": "t",
    "TH": "T", "V": "v", "W": "w", "Y": "j", "Z": "z", "ZH": "Z",
}
# Vowel + R, as eSpeak writes them.
R_VOWELS = {"AA": "A@", "AO": "O@", "OW": "O@", "EH": "e@", "AE": "e@", "EY": "e@", "IH": "i@", "IY": "i@",
            "UH": "U@", "UW": "U@", "AY": "aI@", "AW": "aU@"}

# eSpeak mnemonic -> IPA as eSpeak en-us prints it, longest names first.
MNEMONIC_IPA = [
    ("aI@", "aɪɚ"), ("aU@", "aʊɚ"), ("A@", "ɑːɹ"), ("O@", "ɔːɹ"), ("e@", "ɛɹ"), ("i@", "ɪɹ"), ("U@", "ʊɹ"),
    ("@L", "əl"), ("A:", "ɑː"), ("O:", "ɔː"), ("i:", "iː"), ("u:", "uː"), ("3:", "ɜː"),
    ("aI", "aɪ"), ("aU", "aʊ"), ("eI", "eɪ"), ("oU", "oʊ"), ("OI", "ɔɪ"), ("tS", "tʃ"), ("dZ", "dʒ"),
    ("a#", "ɐ"), ("I2", "ɪ"), ("I#", "ᵻ"), ("t#", "ɾ"), ("n-", "n\u0329"), ("?", "ʔ"),
    ("a", "æ"), ("E", "ɛ"), ("I", "ɪ"), ("i", "i"), ("U", "ʊ"), ("V", "ʌ"), ("@", "ə"), ("3", "ɚ"), ("0", "ɑː"),
    ("D", "ð"), ("T", "θ"), ("S", "ʃ"), ("Z", "ʒ"), ("N", "ŋ"), ("r", "ɹ"), ("g", "ɡ"), ("j", "j"),
    ("'", "ˈ"), (",", "ˌ"),
]
for _c in "bdfhklmnpstvwz":
    MNEMONIC_IPA.append((_c, _c))
MNEMONIC_IPA.sort(key=lambda kv: -len(kv[0]))


def load_cmudict(path):
    """word -> [pronunciations], each a list of ARPAbet phones. Variants "word(2)" follow the first."""
    out = {}
    with open(path, encoding="utf-8") as f:
        for line in f:
            line = line.split("#", 1)[0].strip()
            if not line:
                continue
            head, *phones = line.split()
            word = re.sub(r"\(\d+\)$", "", head).lower()
            out.setdefault(word, []).append(phones)
    return out


# Words eSpeak reads unstressed or by its own sentence rules. A lexicon leaves them to eSpeak.
FUNCTION_WORDS = set("""a an the of to at in on by for from with into onto upon and or but nor as if than
then so is are was were be been being am has have had do does did will would can could shall should may
might must it its he she we they you i me him her us them my your his our their that this these those
there here not no yes""".split())


def _is_vowel(p):
    return p[-1].isdigit()


def _stressed_before(phones, i):
    """A stressed vowel right before [i], or before an R that is right before it."""
    k = i - 1
    if k >= 0 and phones[k] == "R":
        k -= 1
    return k >= 0 and _is_vowel(phones[k]) and phones[k][-1] in "12"


def to_mnemonics(phones, spelling=""):
    """ARPAbet (CMUdict stress digits) -> eSpeak en-us mnemonics, stress mark before the vowel the
    way eSpeak writes it. Vowel + R merge into eSpeak's r-colored vowels; final AH0 L is @L; a final
    unstressed IY is the short i eSpeak ends "city" with; a stressed vowel, T, AH0, N is eSpeak's
    glottal ?n- ("button"). [spelling] picks eSpeak's reduced vowels where the letters decide them:
    a word-initial unstressed "a" is a#, an unstressed "e" in a prefix or in -ed, -es is I#."""
    out = []
    n = len(phones)
    s = spelling.lower()
    i = 0
    vowels = [k for k, p in enumerate(phones) if _is_vowel(p)]
    last_vowel = vowels[-1] if vowels else -1
    first_vowel = vowels[0] if vowels else -1
    primary = next((k for k in vowels if phones[k].endswith("1")), -1)
    while i < n:
        p = phones[i]
        if _is_vowel(p):
            base, stress = p[:-1], p[-1]
            mark = "'" if stress == "1" else "," if stress == "2" else ""
            nxt = phones[i + 1] if i + 1 < n else None
            after = phones[i + 2] if i + 2 < n else None
            r_then_vowel = after is not None and _is_vowel(after)
            if base == "ER":
                out.append(mark + ("3:" if stress in "12" else "3"))
            elif nxt == "R" and base in R_VOWELS and not r_then_vowel:
                out.append(mark + R_VOWELS[base])
                i += 1
            elif base == "AH":
                if stress in "12":
                    out.append(mark + "V")
                elif nxt == "L" and i + 1 == n - 1:
                    out.append("@L")
                    i += 1
                elif i == 0 and s.startswith("a"):
                    out.append("a#")
                else:
                    out.append("@")
            elif base == "IY" and stress == "0" and i == last_vowel and i == n - 1:
                out.append("i")
            elif base == "IH" and stress == "0" and (
                    (i == first_vowel and i < primary and re.match(r"(re|de|be|pre|e)[^aeiou]", s))
                    or (i == last_vowel and i == n - 2 and re.search(r"e[ds]$", s))):
                out.append("I#")
            elif base == "AH" and stress == "0" and i == last_vowel and i == n - 2 and phones[-1] == "D" and s.endswith("ed"):
                out.append("I#")
            else:
                out.append(mark + VOWELS[base])
        elif (p == "T" and i + 2 < n and phones[i + 1] == "AH0" and phones[i + 2] == "N"
              and _stressed_before(phones, i) and re.search(r"(tt|rt)(e|o|ai)n", s)
              and (i + 3 == n or not _is_vowel(phones[i + 3]))):
            out.append("?n-")
            i += 2
        else:
            out.append(CONSONANTS[p])
        i += 1
    return "".join(out)


def mnemonics_to_ipa(m):
    """eSpeak mnemonics -> IPA code points as eSpeak en-us prints them (no allophone rules)."""
    out, i = [], 0
    while i < len(m):
        for k, v in MNEMONIC_IPA:
            if m.startswith(k, i):
                out.append(v)
                i += len(k)
                break
        else:
            i += 1  # separators such as | and unknown names
    return unicodedata.normalize("NFD", "".join(out))


class GruG2p:
    """g2p_en's seq2seq GRU (Park and Kim), forward pass only, from its checkpoint20.npz. Letters
    a-z in, ARPAbet out. This is the whole model a phone would need: two GRU cells of 128."""

    GRAPHEMES = ["<pad>", "<unk>", "</s>"] + list("abcdefghijklmnopqrstuvwxyz")
    PHONEMES = ["<pad>", "<unk>", "<s>", "</s>"] + [
        "AA0", "AA1", "AA2", "AE0", "AE1", "AE2", "AH0", "AH1", "AH2", "AO0", "AO1", "AO2", "AW0", "AW1", "AW2",
        "AY0", "AY1", "AY2", "B", "CH", "D", "DH", "EH0", "EH1", "EH2", "ER0", "ER1", "ER2", "EY0", "EY1", "EY2",
        "F", "G", "HH", "IH0", "IH1", "IH2", "IY0", "IY1", "IY2", "JH", "K", "L", "M", "N", "NG", "OW0", "OW1",
        "OW2", "OY0", "OY1", "OY2", "P", "R", "S", "SH", "T", "TH", "UH0", "UH1", "UH2", "UW", "UW0", "UW1", "UW2",
        "V", "W", "Y", "Z", "ZH"]

    def __init__(self, npz_path):
        import numpy as np
        self.np = np
        v = np.load(npz_path)
        self.w = {k: v[k].astype(np.float32) for k in v.files}
        self.g2i = {g: i for i, g in enumerate(self.GRAPHEMES)}

    def _cell(self, x, h, pre):
        np = self.np
        w = self.w
        gi = x @ w[pre + "_w_ih"].T + w[pre + "_b_ih"]
        gh = h @ w[pre + "_w_hh"].T + w[pre + "_b_hh"]
        k = gi.shape[-1] // 3
        r = 1 / (1 + np.exp(-(gi[:k] + gh[:k])))
        z = 1 / (1 + np.exp(-(gi[k:2 * k] + gh[k:2 * k])))
        nn = np.tanh(gi[2 * k:] + r * gh[2 * k:])
        return (1 - z) * nn + z * h

    def predict(self, word):
        np = self.np
        w = self.w
        h = np.zeros(w["enc_w_hh"].shape[1], np.float32)
        for c in list(word) + ["</s>"]:
            h = self._cell(w["enc_emb"][self.g2i.get(c, 1)], h, "enc")
        x = w["dec_emb"][2]
        out = []
        for _ in range(20):
            h = self._cell(x, h, "dec")
            pred = int(np.argmax(w["fc_w"] @ h + w["fc_b"]))
            if pred == 3:
                break
            out.append(self.PHONEMES[pred])
            x = w["dec_emb"][pred]
        return out


class LexiconG2p:
    """CMUdict, then the GRU for a word CMUdict lacks. Returns (mnemonics, source) per word, or
    (None, "oov") when there is no GRU. A name of several words is read word by word."""

    def __init__(self, cmudict_path, gru_npz=None):
        self.cmu = load_cmudict(cmudict_path)
        self.gru = GruG2p(gru_npz) if gru_npz else None

    def phones(self, word):
        w = unicodedata.normalize("NFD", word.lower())
        w = "".join(c for c in w if unicodedata.category(c) != "Mn")
        if w in self.cmu:
            return self.cmu[w][0], "cmudict"
        letters = re.sub(r"[^a-z]", "", w)
        if letters in self.cmu:
            return self.cmu[letters][0], "cmudict"
        if self.gru and letters:
            return self.gru.predict(letters), "g2p"
        return None, "oov"

    def mnemonics(self, text):
        """(mnemonics, source) for a word or name. A lone function word is left to eSpeak:
        (None, "kept")."""
        words = re.findall(r"[A-Za-zÀ-ɏ']+", text)
        if len(words) == 1 and words[0].lower() in FUNCTION_WORDS:
            return None, "kept"
        parts, sources = [], []
        for w in words:
            ph, src = self.phones(w)
            if ph is None:
                return None, "oov"
            parts.append(to_mnemonics(ph, w))
            sources.append(src)
        if not parts:
            return None, "oov"
        return " ".join(parts), "g2p" if "g2p" in sources else "cmudict"
