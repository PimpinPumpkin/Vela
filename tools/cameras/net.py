"""Polite HTTP: at most 3 requests a second in all and 1 a second per host, under Vela's own name."""
import time, threading, urllib.request, urllib.error, urllib.parse, os, json, ssl
HERE = os.path.dirname(os.path.abspath(__file__))
UA = "VelaMaps-cameras (+https://github.com/PimpinPumpkin/Vela)"
_lock = threading.Lock(); _last = {}; _glast = [0.0]
CTX = ssl.create_default_context()
if hasattr(ssl, "VERIFY_X509_STRICT"):
    CTX.verify_flags &= ~ssl.VERIFY_X509_STRICT  # Python 3.13 refuses chains without a key identifier (Taiwan's government servers); trust and host name are still checked
def _tick(host):
    with _lock:
        now = time.time()
        wait = max(_last.get(host, 0) + 1.0 - now, _glast[0] + 0.34 - now, 0)
        _last[host] = _glast[0] = now + wait
    if wait: time.sleep(wait)

def get(url, headers=None, data=None, timeout=30, method=None, maxbytes=40_000_000, seconds=120):
    """returns (status, content_type, bytes, finalurl) ; never raises on HTTP errors; reads for at most `seconds`, so an endless stream gives what came until then"""
    host = urllib.parse.urlsplit(url).netloc
    _tick(host)
    h = {"User-Agent": UA, "Accept": "*/*"}
    if headers: h.update(headers)
    req = urllib.request.Request(url, headers=h, data=data, method=method)
    try:
        with urllib.request.urlopen(req, timeout=timeout, context=CTX) as r:
            body = b""; stop = time.time() + seconds
            while len(body) < maxbytes and time.time() < stop:
                part = r.read1(min(65536, maxbytes - len(body)))
                if not part: break
                body += part
            if body[:2] == bytes([31, 139]):  # some servers gzip without being asked
                import gzip
                try: body = gzip.decompress(body)
                except Exception: pass
            return r.status, r.headers.get("Content-Type", ""), body, r.geturl()
    except urllib.error.HTTPError as e:
        try: b = e.read(2000)
        except Exception: b = b""
        return e.code, e.headers.get("Content-Type", "") if e.headers else "", b, url
    except Exception as e:
        return 0, "", repr(e).encode()[:300], url
def getjson(url, cache=None, **kw):
    if cache:
        p = os.path.join(HERE, "cache", cache)
        if os.path.exists(p): return json.load(open(p, encoding="utf-8"))
    st, ct, b, _ = get(url, **kw)
    if st != 200: raise RuntimeError(f"{url} -> {st} {b[:120]!r}")
    j = json.loads(b.decode("utf-8", "replace"))
    if cache: json.dump(j, open(os.path.join(HERE, "cache", cache), "w", encoding="utf-8"))
    return j
