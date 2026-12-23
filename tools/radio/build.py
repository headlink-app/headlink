#!/usr/bin/env python3
"""Builds the station lists of the Radio Headapp: one JSON per country, only with stations that play right now.

    python3 tools/radio/build.py out                 # every country
    python3 tools/radio/build.py out --countries PE,CL
    python3 tools/radio/build.py out --previous old   # keep the old list of a country that suddenly loses most stations
    python3 tools/radio/build.py --self-test

Sources, all free to reuse: Radio Browser (public domain), Wikidata (CC0) and extra.json (ours, for corrections and
stations the others miss: name, country, url and, optionally, logo and tags).

Every candidate is opened and must deliver real audio, not just an HTTP 200; the ones that fail get a second try at the
end. HTTPS only. The daily run is .github/workflows/radio.yml. Only the standard library is used.

tv/build.py reuses the reading and writing parts of this file.

Output: index.json {"updated", "countries": {"PE": 312, …}} and XX.json {"country", "updated", "stations": [{"id", "name",
"url", "logo"?, "genres"?, "bitrate"?}]}, most popular first.
"""

import argparse
import datetime
import json
import os
import random
import re
import sys
import tempfile
import threading
import time
import unicodedata
import urllib.error
import urllib.parse
import urllib.request
from collections import Counter, defaultdict
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

HERE = Path(__file__).resolve().parent
AGENT = os.environ.get("RADIO_USER_AGENT", "radio-list-builder/1.0")
CANDIDATES = 600  # per country, most popular first
KEEP = 400  # per country
WORKERS = 160
PER_HOST = 6  # many stations share a streaming provider: don't hammer it
TIMEOUT = 10
MIN_AUDIO = 8 * 1024
MIN_KEPT = 0.5
MAX_SECONDS = 15  # for one station

# Genre keys the app translates (HeadApps → Radio). A station gets every one whose words appear in its tags or name.
GENRES = {
    "news": r"news|noticias?|informativ\w*|nachrichten|actualit\w+|новости|أخبار|新闻",
    "talk": r"talk|hablada|spoken|culture|cultural?|cultura|public radio|entrevistas",
    "sports": r"sports?|deportes?|deportiva|futbol|football|спорт",
    "hits": r"hits?|top ?40|chart|charts|éxitos|exitos",
    "pop": r"pop|k-?pop|europop",
    "rock": r"rock|metal|punk|grunge|indie|alternative|alternativa",
    "latin": r"latin\w*|reggaeton|urbano|salsa|cumbias?|bachata|merengue|vallenato|tropical|ranchera|regional mexican\w*",
    "electronic": r"electronic\w*|electronica|dance|house|techno|trance|edm|lounge|chillout|ambient",
    "urban": r"hip ?-?hop|rap|r&b|rnb|soul|funk|urban",
    "jazz": r"jazz|blues|swing|bossa nova",
    "classical": r"classical|clasica|klassik|classique|opera|orchestra\w*",
    "oldies": r"oldies|retro|60s|70s|80s|90s|baladas?|boleros?|recuerdo|schlager",
    "folk": r"folk|folclore|folklore|country|andina|huayno|criolla|world music|traditional",
    "religious": r"religious|religion|christian|cristiana?|catolica|catholic|gospel|islam\w*|quran|evangel\w+",
}
GENRES = {k: re.compile(rf"(?<!\w)(?:{v})(?!\w)") for k, v in GENRES.items()}


def plain(text):
    """Lowercase, without accents, for comparing."""
    return "".join(c for c in unicodedata.normalize("NFD", text.lower()) if not unicodedata.combining(c))


def genres(tags, name):
    text = plain(f"{tags} , {name}")
    return [k for k, rx in GENRES.items() if rx.search(text)]


def clean_name(name):
    name = re.sub(r"\s+", " ", re.sub(r"[\x00-\x1f\x7f]", " ", name)).strip(" -_|·*")
    return name[:60].strip()


def stream_key(url):
    p = urllib.parse.urlsplit(url)
    return p.netloc.lower() + p.path.rstrip("/;") + ("?" + p.query if p.query else "")


# ---- Sources ----

def get(url, data=None, accept="application/json", timeout=60, tries=3):
    for i in range(tries):
        try:
            req = urllib.request.Request(url, data=data, headers={"User-Agent": AGENT, "Accept": accept})
            with urllib.request.urlopen(req, timeout=timeout) as r:
                return json.load(r)
        except Exception:
            if i == tries - 1:
                raise
            time.sleep(5 * (i + 1))


def radio_browser(countries):
    servers = ["de1.api.radio-browser.info"]
    try:
        servers = [s["name"] for s in get("https://all.api.radio-browser.info/json/servers", tries=1)] or servers
    except Exception:
        pass
    random.shuffle(servers)
    for server in servers:
        try:
            rows = []
            if countries:
                for c in countries:
                    rows += get(f"https://{server}/json/stations/bycountrycodeexact/{c}?hidebroken=true&limit=20000")
            else:
                while True:
                    page = get(f"https://{server}/json/stations?hidebroken=true&order=stationuuid&limit=10000&offset={len(rows)}")
                    rows += page
                    if len(page) < 10000:
                        break
            break
        except Exception as e:
            print(f"  {server}: {e}", file=sys.stderr)
    else:
        sys.exit("Radio Browser is not reachable")
    return [{
        "id": s["stationuuid"], "name": s.get("name") or "", "country": (s.get("countrycode") or "").upper(),
        "url": (s.get("url_resolved") or s.get("url") or "").strip(), "logo": (s.get("favicon") or "").strip(),
        "tags": s.get("tags") or "", "bitrate": int(s.get("bitrate") or 0),
        "score": int(s.get("clickcount") or 0) * 5 + int(s.get("votes") or 0),
    } for s in rows]


def wikidata():
    query = """SELECT ?s ?sLabel ?url ?cc WHERE { ?s wdt:P963 ?url; wdt:P31/wdt:P279* wd:Q14350; wdt:P17 ?c. ?c wdt:P297 ?cc.
      SERVICE wikibase:label { bd:serviceParam wikibase:language "mul,en,es,fr,de,pt,it,ru,ar,zh". } }"""
    try:
        rows = get("https://query.wikidata.org/sparql", urllib.parse.urlencode({"query": query}).encode(),
                   "application/sparql-results+json")["results"]["bindings"]
    except Exception as e:  # nice to have: the list goes out without it
        print(f"  Wikidata: {e}", file=sys.stderr)
        return []
    return [{
        "id": "wd-" + r["s"]["value"].rsplit("/", 1)[1], "name": r["sLabel"]["value"], "country": r["cc"]["value"].upper(),
        "url": r["url"]["value"].strip(), "logo": "", "tags": "", "bitrate": 0, "score": 0,
    } for r in rows if not re.fullmatch(r"Q\d+", r["sLabel"]["value"])]


def extra():
    rows = json.loads((HERE / "extra.json").read_text(encoding="utf-8"))
    return [{"id": "x-" + stream_key(r["url"]), "logo": "", "tags": "", "bitrate": 0, "score": 1000, **r} for r in rows]


def candidates(rows, countries):
    """HTTPS, with a name and a country, one per stream; the most popular of each country."""
    seen, out = set(), defaultdict(list)
    for r in sorted(rows, key=lambda r: -r["score"]):
        r["name"] = clean_name(r["name"])
        if not r["name"] or not re.fullmatch(r"[A-Z]{2}", r["country"]) or not r["url"].startswith("https://"):
            continue
        if countries and r["country"] not in countries:
            continue
        # The same station is often registered with several URLs; write() keeps the first one that plays.
        key = stream_key(r["url"])
        if key in seen or len(out[r["country"]]) >= CANDIDATES:
            continue
        seen.add(key)
        out[r["country"]].append(r)
    return out


# ---- Does it play? ----

hosts = defaultdict(lambda: threading.Semaphore(PER_HOST))


class HttpsOnly(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        if not newurl.startswith("https://"):
            raise urllib.error.URLError("redirects to http")
        return super().redirect_request(req, fp, code, msg, headers, newurl)


opener = urllib.request.build_opener(HttpsOnly)


def read(url, limit, deadline):
    """Up to `limit` bytes, the final URL and the content type."""
    req = urllib.request.Request(url, headers={"User-Agent": AGENT, "Accept": "*/*"})
    with opener.open(req, timeout=TIMEOUT) as r:
        data = b""
        while len(data) < limit and time.monotonic() < deadline:
            chunk = r.read(min(4096, limit - len(data)))
            if not chunk:
                break
            data += chunk
        return data, r.geturl(), r.headers.get_content_type()


def is_audio(data):
    """MP3 or AAC frames, Ogg, FLAC, MPEG-TS or MP4: what Android plays."""
    if data[:4] in (b"OggS", b"fLaC") or data[4:8] in (b"ftyp", b"styp", b"moof") or data[:3] == b"ID3":
        return True
    if len(data) > 376 and data[0] == data[188] == data[376] == 0x47:
        return True
    # A live stream starts in the middle of a frame: look for two sync words in a row, one frame apart.
    for i in range(min(len(data) - 7, 4096)):
        if data[i] != 0xFF or data[i + 1] & 0xE0 != 0xE0:
            continue
        size = frame_size(data[i:i + 7])
        if size and i + size + 1 < len(data) and data[i + size] == 0xFF and data[i + size + 1] == data[i + 1]:
            return True
    return False


def frame_size(h):
    if h[1] & 0xF6 == 0xF0:  # AAC (ADTS)
        return ((h[3] & 3) << 11) | (h[4] << 3) | (h[5] >> 5)
    version, layer, rate, freq = (h[1] >> 3) & 3, (h[1] >> 1) & 3, h[2] >> 4, (h[2] >> 2) & 3
    if version == 1 or layer != 1 or rate in (0, 15) or freq == 3:  # only layer III
        return 0
    v1 = version == 3
    kbps = ((0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320) if v1
            else (0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160))[rate]
    hz = (44100, 48000, 32000)[freq] // {3: 1, 2: 2, 0: 4}[version]
    return (144 if v1 else 72) * kbps * 1000 // hz + ((h[2] >> 1) & 1)


def probe(url, deadline=None, depth=0):
    """The URL that plays (a .pls or .m3u is resolved to its stream). Raises if there is no audio."""
    deadline = deadline or time.monotonic() + MAX_SECONDS
    if not url.startswith("https://"):
        raise ValueError("http")
    if depth > 3 or time.monotonic() > deadline:
        raise TimeoutError("too slow")
    data, final, kind = read(url, MIN_AUDIO, deadline)
    head = data.lstrip(b"\xef\xbb\xbf \r\n")
    if head.startswith(b"#EXTM3U") and b"#EXT-X-" in data:  # HLS: the player takes the playlist, so a segment must play
        lines = [x.strip() for x in data.decode("utf-8", "replace").splitlines()]
        links = [x for x in lines if x and not x.startswith("#")]
        if not links:
            raise ValueError("empty playlist")
        nested = b"#EXT-X-STREAM-INF" in data
        probe_hls(urllib.parse.urljoin(final, links[0 if nested else -1]), deadline, nested, b"#EXT-X-KEY" in data)
        return url
    if head.startswith((b"#EXTM3U", b"[playlist]")) or "mpegurl" in kind or "scpls" in kind:
        links = re.findall(rb"https?://[^\s\"']+", data)
        if not links:
            raise ValueError("empty playlist")
        return probe(links[0].decode("ascii", "replace"), deadline, depth + 1)
    if len(data) < MIN_AUDIO or not is_audio(data):
        raise ValueError(f"no audio ({kind})")
    return url


def probe_hls(url, deadline, nested, encrypted):
    if not url.startswith("https://"):
        raise ValueError("http")
    data, final, _ = read(url, 64 * 1024 if nested else MIN_AUDIO, deadline)
    if nested:
        links = [x.strip() for x in data.decode("utf-8", "replace").splitlines() if x.strip() and not x.startswith("#")]
        if not links:
            raise ValueError("empty playlist")
        return probe_hls(urllib.parse.urljoin(final, links[-1]), deadline, False, b"#EXT-X-KEY" in data)
    if len(data) < 512 or not (encrypted or is_audio(data)):
        raise ValueError("no audio in the segment")


def check(station):
    with hosts[urllib.parse.urlsplit(station["url"]).netloc]:
        try:
            station["url"] = probe(station["url"])
            return None
        except urllib.error.HTTPError as e:
            return f"HTTP {e.code}"
        except Exception as e:
            text = f"{type(e).__name__} {e}".lower()
            return "timeout" if "timed out" in text or "timeout" in text else "no audio" if "no audio" in text else "connection"


# ---- Output ----

def entry(r):
    out = {"id": r["id"], "name": r["name"], "url": r["url"]}
    if r["logo"].startswith("https://"):
        out["logo"] = r["logo"]
    if tags := genres(r["tags"], r["name"]):
        out["genres"] = tags
    if 0 < r["bitrate"] <= 1500:
        out["bitrate"] = r["bitrate"]
    return out


def load_previous(folder):
    """{country: its last published list}."""
    return {p.stem: json.loads(p.read_text(encoding="utf-8")) for p in folder.glob("[A-Z][A-Z].json")} if folder else {}


def write(out, by_country, today, previous=None, entry=entry):
    """One list per country and the index. `entry` turns a row into what the app reads (tv/build.py has its own)."""
    previous = previous or {}
    out.mkdir(parents=True, exist_ok=True)

    def dump(name, value):
        (out / name).write_text(json.dumps(value, ensure_ascii=False, separators=(",", ":")), encoding="utf-8")

    counts, lists = {}, {}
    for country, rows in sorted(by_country.items()):
        names, stations = set(), []
        for r in rows:  # still by popularity: the first one that plays represents the name
            key = re.sub(r"\W+", "", plain(r["name"])) or r["name"]
            if key not in names:
                names.add(key)
                stations.append(entry(r))
        lists[country] = {"country": country, "updated": today, "stations": stations[:KEEP]}
    for country in sorted(lists.keys() | previous.keys()):
        new, old = lists.get(country), previous.get(country)
        # A provider or a whole network can be down for a while: a big drop waits, but not more than a week.
        if old and len(new["stations"] if new else []) < len(old["stations"]) * MIN_KEPT and days(old["updated"], today) < 7:
            print(f"  {country}: {len(new['stations']) if new else 0} stations instead of {len(old['stations'])}, keeping the list of {old['updated']}")
            new = old
        if new and new["stations"]:
            counts[country] = len(new["stations"])
            dump(f"{country}.json", new)
    dump("index.json", {"updated": today, "countries": counts})
    return counts


def days(a, b):
    return (datetime.date.fromisoformat(b) - datetime.date.fromisoformat(a)).days


def self_test():
    mp3 = bytes([0xFF, 0xFB, 0x90, 0x00]) + bytes(413)  # 128 kbps, 44.1 kHz: 417 bytes
    assert frame_size(mp3[:7]) == 417
    assert is_audio(b"\x12\x34" + mp3 * 3) and not is_audio(b"<html>" + bytes(9000)) and not is_audio(b"\xff" * 9000)
    assert genres("Peru,Noticias", "RPP") == ["news"] and genres("salsa", "") == ["latin"] and genres("popular", "") == []
    assert genres("éxitos", "") == ["hits"]
    assert clean_name("  Radio \n Uno - ") == "Radio Uno"
    row = dict(id="1", name="A", country="PE", url="https://a/x", logo="", tags="", bitrate=0, score=1)
    got = candidates([row, {**row, "score": 5, "id": "2"}, {**row, "url": "http://b"}, {**row, "country": "", "url": "https://c"}], None)
    assert [r["id"] for r in got["PE"]] == ["2"]
    old = {"PE": {"country": "PE", "updated": "2026-01-01", "stations": [{"id": str(i)} for i in range(10)]}}
    with tempfile.TemporaryDirectory() as tmp:
        assert write(Path(tmp), {"PE": [row]}, "2026-01-03", old) == {"PE": 10}
        assert write(Path(tmp), {}, "2026-01-03", old) == {"PE": 10}
        assert write(Path(tmp), {"PE": [row]}, "2026-01-08", old) == {"PE": 1}
    print("ok")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("out", nargs="?", type=Path)
    ap.add_argument("--countries", default="")
    ap.add_argument("--previous", type=Path)
    ap.add_argument("--self-test", action="store_true")
    args = ap.parse_args()
    if args.self_test:
        return self_test()
    if not args.out:
        ap.error("missing output folder")
    only = [c for c in args.countries.upper().split(",") if c]
    start = time.monotonic()
    by_country = candidates(radio_browser(only) + wikidata() + extra(), only)
    todo = [r for rows in by_country.values() for r in rows]
    print(f"{len(todo)} candidates in {len(by_country)} countries ({time.monotonic() - start:.0f} s)", flush=True)
    random.shuffle(todo)  # spreads the hosts
    failed = {}
    with ThreadPoolExecutor(WORKERS) as pool:
        for attempt in (1, 2):
            pending = todo if attempt == 1 else [r for r in todo if r["id"] in failed]
            for r, error in zip(pending, pool.map(check, pending)):
                if error:
                    failed[r["id"]] = error
                else:
                    failed.pop(r["id"], None)
            print(f"pass {attempt}: {len(todo) - len(failed)} play ({time.monotonic() - start:.0f} s)", flush=True)
    working = {c: [r for r in rows if r["id"] not in failed] for c, rows in by_country.items()}
    counts = write(args.out, working, time.strftime("%Y-%m-%d", time.gmtime()), load_previous(args.previous))
    print(f"{sum(counts.values())} stations in {len(counts)} countries. Failed:", dict(Counter(failed.values()).most_common(12)))
    if not counts:
        sys.exit("no stations: something is wrong, nothing should be published")


if __name__ == "__main__":
    main()
