"""Compares a candidate phonemizer with eSpeak NG as the Piper voices hear it, symbol by symbol.

    python3 -I tools/pronunciation/compare.py --voice <unpacked sherpa Piper voice> \
        --words @places --candidate cmudict-inject --cmudict cmudict.dict --g2p checkpoint20.npz

The reference is eSpeak with the voice's espeak-ng-data and Vela's en_dict (--dict stock for the
voice's own), read through the same calls sherpa-onnx makes (espeak_piper.py). Each word or name
is read on its own. Both sides are split into the code points the voice takes as tokens, so a
moved stress mark, a length mark or a missing word space counts the same way the voice sees it.

Word lists: a file (one word or name a line, # starts a comment), or
  @places    names in places.tsv for American voices (@places-us: those in the US)
  @nav       words of the English guidance templates (core NavStrings.kt)
  @guidance  words of tools/pronunciation/guidance-lines.txt, as spoken once SpokenLinesTest ran
  @cmudict   every plain word in --cmudict

Candidates:
  espeak          eSpeak itself (a check of the harness: 100%)
  nostress        eSpeak with its stress marks dropped (a trivial stand-in)
  stock           eSpeak with the voice's own en_dict (what PlaceDictionary changes)
  roundtrip       eSpeak's own mnemonics for the word, fed back as inline phonemes
  cmudict         CMUdict (then --g2p) mapped straight to IPA in Python
  cmudict-inject  the same mnemonics read by eSpeak as inline phonemes: the path a phone can use
  tsv:<file>      word<TAB>IPA from any other phonemizer
  lib:<path>      another libespeak-ng build on the same data (a packaged espeak-ng, say)

--carrier "Turn left onto {} Street;" reads each word inside a guidance line instead, so a
difference outside the word shows what inline phonemes change around it.

Inline phonemes: eSpeak reads "[\\x02<mnemonics>|]]" as phonemes in espeak_TextToPhonemes, the
call sherpa-onnx makes, so a phone can hand the voice any word's phonemes inside the text.
"""
import argparse
import collections
import multiprocessing
import os
import re
import sys
import unicodedata

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import espeak_piper as ep  # noqa: E402

HERE = os.path.dirname(os.path.abspath(__file__))
STRESS = set("ˈˌ")
LENGTH = "ː"
VOWEL_CHARS = set("aeiouæɐɑɒɔəɚɛɜɝɪɨʊʌᵻyøœɤɯɵ")


def inject(mnemonics):
    """Inline-phoneme text for eSpeak: one bracket per word. eSpeak's clause reader still sees a
    colon followed by a stress mark or the bracket as punctuation and drops out of phoneme mode
    there, so every : gets a | (eSpeak's phoneme separator) after it. ; (its letter-name joiner)
    is dropped."""
    return " ".join("[\x02" + w.replace(";", "").replace(":", ":|") + "]]" for w in mnemonics.split())


# ---------------------------------------------------------------- word lists

def words_from(spec, cmudict_path=None):
    if spec in ("@places", "@places-us"):
        out = []
        with open(os.path.join(HERE, "places.tsv"), encoding="utf-8") as f:
            for line in f:
                if line.startswith("#") or "\t" not in line:
                    continue
                cols = line.rstrip("\n").split("\t")
                if len(cols) > 3 and cols[2] in ("american", "all") and (spec == "@places" or cols[3] == "US"):
                    out.append(cols[0])
        return _unique(out)
    if spec == "@nav":
        src = open(os.path.join(HERE, "..", "..", "core", "src", "main", "java", "app", "vela", "core", "i18n",
                                "NavStrings.kt"), encoding="utf-8").read()
        body = src[src.index("object EnNavStrings"):]
        body = body[:body.index("\nobject ", 10)]
        words = []
        for lit in re.findall(r'"([^"\\$]*(?:\\.[^"\\$]*)*)"', body):
            words += re.findall(r"[A-Za-z][a-z']+", lit)
        return _unique(w.lower() for w in words)
    if spec == "@guidance":
        # The words as the voice gets them (SpokenLinesTest), else as the turn list shows them.
        spoken = os.path.join(HERE, "..", "..", "core", "build", "pronunciation", "spoken-lines.tsv")
        words = []
        if os.path.exists(spoken):
            with open(spoken, encoding="utf-8") as f:
                for line in f:
                    words += re.findall(r"[A-Za-z][A-Za-z']+", " ".join(line.split("\t")[1::2]))
        else:
            with open(os.path.join(HERE, "guidance-lines.txt"), encoding="utf-8") as f:
                for line in f:
                    if not line.startswith("#"):
                        words += re.findall(r"[A-Za-z][A-Za-z']+", line)
        return _unique(words)
    if spec == "@cmudict":
        import arpabet
        return [w for w in arpabet.load_cmudict(cmudict_path) if re.fullmatch(r"[a-z]+", w)]
    with open(spec, encoding="utf-8") as f:
        return _unique(line.split("#", 1)[0].strip() for line in f if line.split("#", 1)[0].strip())


def _unique(items):
    seen, out = set(), []
    for x in items:
        if x not in seen:
            seen.add(x)
            out.append(x)
    return out


# ---------------------------------------------------------------- phonemizers

def _read(e, args, text):
    """[text] alone, or inside the --carrier line as the voice gets it (clause marks included)."""
    if not args.get("carrier"):
        return e.word(text)
    return "".join("".join(s) for s in e.sentences(args["carrier"].replace("{}", text)))


def _espeak_words(args, words, dictionary):
    """Runs in its own process: eSpeak keeps one dictionary per process."""
    e = ep.Espeak(ep.vela_data_dir(os.path.join(args["voice"], "espeak-ng-data"), dictionary), args["lib"])
    return [_read(e, args, w) for w in words]


def reference(args, words):
    with multiprocessing.get_context("spawn").Pool(1) as pool:
        return pool.apply(_espeak_words, (args, words, args["dict"]))


def candidate(args, name, words, ref):
    """[(ipa or None, source)] per word."""
    if args.get("carrier") and name not in ("roundtrip", "cmudict-inject"):
        raise SystemExit("--carrier works with the inline-phoneme candidates only")
    if name == "espeak":
        return [(r, "espeak") for r in ref]
    if name == "nostress":
        return [("".join(c for c in r if c not in STRESS), "espeak") for r in ref]
    if name == "stock":
        with multiprocessing.get_context("spawn").Pool(1) as pool:
            return [(r, "stock") for r in pool.apply(_espeak_words, (args, words, "stock"))]
    if name.startswith("lib:"):
        other = dict(args, lib=name[4:])
        with multiprocessing.get_context("spawn").Pool(1) as pool:
            return [(r, "lib") for r in pool.apply(_espeak_words, (other, words, args["dict"]))]
    if name.startswith("tsv:"):
        table = {}
        with open(name[4:], encoding="utf-8") as f:
            for line in f:
                if "\t" in line:
                    w, ipa = line.rstrip("\n").split("\t")[:2]
                    table[w] = unicodedata.normalize("NFD", ipa)
        return [(table.get(w), "tsv") for w in words]
    if name == "roundtrip":
        with multiprocessing.get_context("spawn").Pool(1) as pool:
            return pool.apply(_roundtrip, (args, words))
    if name in ("cmudict", "cmudict-inject"):
        import arpabet
        lex = arpabet.LexiconG2p(args["cmudict"], args.get("g2p"))
        mn = [lex.mnemonics(w) for w in words]
        if name == "cmudict":
            out = [(arpabet.mnemonics_to_ipa(m) if m else None, src) for m, src in mn]
        else:
            with multiprocessing.get_context("spawn").Pool(1) as pool:
                ipa = pool.apply(_inject_words, (args, [m for m, _ in mn]))
            out = [(i, src) for i, (_, src) in zip(ipa, mn)]
        # A function word the lexicon leaves to eSpeak is read by eSpeak.
        return [(r, src) if src == "kept" else (i, src) for r, (i, src) in zip(ref, out)]
    raise SystemExit("unknown candidate " + name)


def _roundtrip(args, words):
    e = ep.Espeak(ep.vela_data_dir(os.path.join(args["voice"], "espeak-ng-data"), args["dict"]), args["lib"])
    out = []
    for w in words:
        m = " ".join(x for x in e.ascii(w).split() if x)
        out.append((_read(e, args, inject(m)) if m else None, "espeak"))
    return out


def _inject_words(args, mnemonics):
    e = ep.Espeak(ep.vela_data_dir(os.path.join(args["voice"], "espeak-ng-data"), args["dict"]), args["lib"])
    return [_read(e, args, inject(m)) if m else None for m in mnemonics]


# ---------------------------------------------------------------- comparison

def tokens(ipa):
    return list(unicodedata.normalize("NFD", ipa))


def align(a, b):
    """Levenshtein alignment of token lists: [(op, x, y)] with op in = sub ins del."""
    n, m = len(a), len(b)
    d = [[0] * (m + 1) for _ in range(n + 1)]
    for i in range(n + 1):
        d[i][0] = i
    for j in range(m + 1):
        d[0][j] = j
    for i in range(1, n + 1):
        for j in range(1, m + 1):
            d[i][j] = min(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + (a[i - 1] != b[j - 1]))
    ops, i, j = [], n, m
    while i or j:
        if i and j and d[i][j] == d[i - 1][j - 1] + (a[i - 1] != b[j - 1]):
            ops.append(("=" if a[i - 1] == b[j - 1] else "sub", a[i - 1], b[j - 1]))
            i, j = i - 1, j - 1
        elif i and d[i][j] == d[i - 1][j] + 1:
            ops.append(("del", a[i - 1], ""))
            i -= 1
        else:
            ops.append(("ins", "", b[j - 1]))
            j -= 1
    return ops[::-1]


def kind(op, x, y):
    s = x + y
    if all(c in STRESS for c in s):
        return "stress mark"
    if s == LENGTH:
        return "length mark"
    if " " in s or "‿" in s:
        return "word space or join"
    if op == "sub":
        vx, vy = x in VOWEL_CHARS, y in VOWEL_CHARS
        if vx and vy:
            return "vowel swap"
        if not vx and not vy:
            return "consonant swap"
        return "vowel for consonant"
    return ("extra " if op == "ins" else "missing ") + ("vowel" if s in VOWEL_CHARS else "consonant or mark")


def strip(t, drop):
    return [c for c in t if c not in drop]


def report(words, ref, cand, top=15, out=None):
    total = len(words)
    answered = [(w, r, c[0], c[1]) for w, r, c in zip(words, ref, cand) if c[0] is not None and r]
    exact = sum(1 for _, r, c, _ in answered if tokens(r) == tokens(c))
    edits = sum(sum(1 for o in align(tokens(r), tokens(c)) if o[0] != "=") for _, r, c, _ in answered)
    edits_ns = sum(sum(1 for o in align(strip(tokens(r), STRESS), strip(tokens(c), STRESS)) if o[0] != "=")
                   for _, r, c, _ in answered)
    ref_len = max(1, sum(len(tokens(r)) for _, r, _, _ in answered))
    ref_len_ns = max(1, sum(len(strip(tokens(r), STRESS)) for _, r, _, _ in answered))
    nostress = sum(1 for _, r, c, _ in answered if strip(tokens(r), STRESS) == strip(tokens(c), STRESS))
    bare = sum(1 for _, r, c, _ in answered if strip(tokens(r), STRESS | {LENGTH}) == strip(tokens(c), STRESS | {LENGTH}))
    kinds, pairs, examples, by_source = collections.Counter(), collections.Counter(), {}, collections.Counter()
    rows = []
    for w, r, c, src in answered:
        ops = [o for o in align(tokens(r), tokens(c)) if o[0] != "="]
        by_source[(src, not ops)] += 1
        if not ops:
            continue
        ks = sorted({kind(*o) for o in ops})
        for k in ks:
            kinds[k] += 1
            examples.setdefault(k, []).append("%s: %s / %s" % (w, r, c))
        for o in ops:
            pairs["%s -> %s" % (o[1] or "(none)", o[2] or "(none)")] += 1
        rows.append((w, r, c, src, ",".join(ks)))
    n = max(1, len(answered))
    print("words %d, answered %d (%.1f%%)" % (total, len(answered), 100.0 * len(answered) / max(1, total)))
    for src in sorted({s for s, _ in by_source}):
        good, bad = by_source[(src, True)], by_source[(src, False)]
        print("  from %-8s %6d, exact %.1f%%" % (src, good + bad, 100.0 * good / max(1, good + bad)))
    print("exact match            %.1f%%" % (100.0 * exact / n))
    print("same without stress    %.1f%%" % (100.0 * nostress / n))
    print("same without stress and length %.1f%%" % (100.0 * bare / n))
    print("symbol error rate      %.1f%% (%.1f%% without stress marks)" % (100.0 * edits / ref_len, 100.0 * edits_ns / ref_len_ns))
    print("words with each kind of difference:")
    for k, v in kinds.most_common():
        print("  %-24s %6d  %.1f%%   e.g. %s" % (k, v, 100.0 * v / n, "; ".join(examples[k][:2])))
    print("most common symbol changes (eSpeak -> candidate):")
    for p, v in pairs.most_common(top):
        print("  %-14s %6d" % (p, v))
    if out:
        with open(out, "w", encoding="utf-8") as f:
            f.write("word\tespeak\tcandidate\tsource\tkinds\n")
            for row in rows:
                f.write("\t".join(row) + "\n")
    return exact / n


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--voice", required=True, help="unpacked sherpa-onnx Piper voice (holds espeak-ng-data)")
    ap.add_argument("--words", required=True)
    ap.add_argument("--candidate", default="espeak")
    ap.add_argument("--dict", default="vela", choices=["vela", "stock"], help="the reference's en_dict")
    ap.add_argument("--lib", default=ep.DEFAULT_LIB, help="libespeak-ng from scripts/build-espeak-lib.sh")
    ap.add_argument("--cmudict")
    ap.add_argument("--g2p", help="g2p_en checkpoint20.npz, for words CMUdict lacks")
    ap.add_argument("--limit", type=int, default=0)
    ap.add_argument("--out", help="write every differing word to this TSV")
    ap.add_argument("--carrier", help='read each word inside this line, {} marks the word, e.g. "Turn left onto {} Street;"')
    a = ap.parse_args()
    args = {"voice": a.voice, "lib": a.lib, "dict": a.dict, "cmudict": a.cmudict, "g2p": a.g2p, "carrier": a.carrier}
    words = words_from(a.words, a.cmudict)
    if a.limit:
        words = words[:a.limit]
    ref = reference(args, words)
    cand = candidate(args, a.candidate, words, ref)
    print("candidate %s against eSpeak (%s dictionary), list %s" % (a.candidate, a.dict, a.words))
    report(words, ref, cand, out=a.out)


if __name__ == "__main__":
    main()
