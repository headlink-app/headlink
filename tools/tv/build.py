#!/usr/bin/env python3
"""Builds the channel lists of the TV Headapp: one JSON per country, only with free channels that play right now.

    python3 tools/tv/build.py out                 # every country
    python3 tools/tv/build.py out --countries PE,CL
    python3 tools/tv/build.py out --previous old   # reuses the website checks and keeps lists that suddenly shrink
    python3 tools/tv/build.py --self-test

Source: iptv-org (public domain) and extra.json (ours). iptv-org lists links sent by anyone and doesn't say who is behind
them, so a stream is only used if there is evidence that the channel itself puts it on the internet for free:

  public    parliaments, courts and public broadcasters (iptv-org's "legislative" and "public" categories)
  domain    the stream is served from the domain of the channel's own website
  website   the channel's own website plays that stream (its pages contain the stream's address)
  extra     added by hand in extra.json, with the page where the channel publishes it

Left out: whatever iptv-org blocks (owner's request or adult), what is in extra.json's "remove", HTTP, streams that need a
fake browser or referrer, DRM, and recordings on a loop with an end. Every channel is opened and must deliver real video.
The daily run is .github/workflows/tv.yml. Only the standard library is used.

Output: index.json {"updated", "countries": {"PE": 12, …}}, XX.json {"country", "updated", "stations": [{"id", "name", "url",
"logo"?, "genres"?, "proof"}]} and sites.json, the website checks (each site is visited once a week).
"""

import argparse
import datetime
import html
import importlib.util
import json
import random
import re
import sys
import threading
import time
import urllib.error
import urllib.parse
import zlib
from collections import Counter, defaultdict
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

HERE = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("radio_build", HERE.parent / "radio" / "build.py")
common = importlib.util.module_from_spec(spec)
spec.loader.exec_module(common)

API = "https://iptv-org.github.io/api/"
WORKERS = 100
SITE_SECONDS = 20  # for one website
SITE_PAGES = 4  # besides the home page: the ones that look like "watch live"
SHARED_HOST = 3  # a server used by more channels than this needs the full path in the website, not just the host
MAX_SECONDS = 20  # for one channel

# iptv-org category → genre key the app translates (HeadApps → TV).
GENRES = {
    "news": "news", "weather": "news", "business": "news", "general": "general", "public": "public", "legislative": "public",
    "sports": "sports", "outdoor": "sports", "auto": "sports", "music": "music", "movies": "movies", "series": "movies",
    "classic": "movies", "comedy": "entertainment", "entertainment": "entertainment", "lifestyle": "entertainment",
    "cooking": "entertainment", "travel": "entertainment", "relax": "entertainment", "family": "kids", "kids": "kids",
    "animation": "kids", "culture": "culture", "education": "culture", "documentary": "culture", "science": "culture",
    "religious": "religious",
}
ORDER = ["general", "news", "public"]  # there is no popularity data: what most people look for goes first
COUNTRY = {"UK": "GB"}
NOT_OWN = {"youtube.com", "facebook.com", "twitch.tv", "google.com", "blogspot.com", "wordpress.com", "instagram.com", "x.com"}
SECOND_LEVEL = {"com", "co", "org", "net", "gov", "gob", "gouv", "edu", "ac", "or", "go", "gen", "tv"}


def domain(url):
    parts = (urllib.parse.urlsplit(url).hostname or "").lower().split(".")
    return ".".join(parts[-3:] if len(parts) > 2 and len(parts[-1]) == 2 and parts[-2] in SECOND_LEVEL else parts[-2:])


# ---- Source ----

def iptv_org():
    data = {n: common.get(f"{API}{n}.json", timeout=120) for n in ("channels", "streams", "logos", "blocklist")}
    return data["channels"], data["streams"], data["logos"], {b["channel"] for b in data["blocklist"]}


def rows(channels, streams, logos, blocked):
    """Streams that could be used, before looking for evidence; a channel may have several."""
    channels = {c["id"]: c for c in channels}
    logo = {}
    for x in logos:
        if x["url"].startswith("https://") and (x["in_use"] or x["channel"] not in logo):
            logo[x["channel"]] = x["url"]
    out, seen = [], set()
    for s in streams:
        c = channels.get(s["channel"])
        if not c or c["is_nsfw"] or c["closed"] or "xxx" in c["categories"] or c["id"] in blocked:
            continue
        key = common.stream_key(s["url"])
        if not s["url"].startswith("https://") or s["user_agent"] or s["referrer"] or key in seen:
            continue
        seen.add(key)
        out.append({
            "id": c["id"], "name": common.clean_name(c["name"]), "country": COUNTRY.get(c["country"], c["country"]), "url": s["url"],
            "logo": logo.get(c["id"], ""), "categories": c["categories"], "website": c["website"] or "",
            "height": int(re.sub(r"\D", "", s["quality"] or "") or 0),
        })
    return out


def extra():
    data = json.loads((HERE / "extra.json").read_text(encoding="utf-8"))
    for r in data["add"]:
        assert r["source"].startswith("https://"), f"{r['name']}: which page of the channel publishes it?"
    return [{"id": "x-" + common.stream_key(r["url"]), "logo": "", "categories": [], "website": "", "height": 0, "proof": "extra", **r}
            for r in data["add"]], set(data["remove"])


# ---- Does the channel publish it? ----

def proof(r):
    if set(r["categories"]) & {"public", "legislative"}:
        return "public"
    own = domain(r["website"])
    return "domain" if own and own not in NOT_OWN and domain(r["url"]) == own else None


LIVE = re.compile(r"live|vivo|directo|direct|senal|stream|player|embed|watch|online|canli|aovivo|efir|tv", re.I)
ASSET = re.compile(r"\.(css|js|png|jpe?g|gif|svg|webp|ico|woff2?|pdf|xml|json|mp4)(\?|$)", re.I)


def page(url, deadline):
    data, final, _ = common.read(url, 1_500_000, deadline)
    return data.decode("utf-8", "replace").replace("\\/", "/"), final


def needles(url, shared):
    """What must appear in the channel's pages: its server, and the path too if many channels share the server."""
    p = urllib.parse.urlsplit(url)
    return f"{p.netloc}{p.path.rsplit('/', 1)[0]}/" if shared else p.netloc


def visit(site, wanted):
    """Which of `wanted` appear in the home page of `site` or in its "live" pages. Raises if the site can't be read."""
    deadline = time.monotonic() + SITE_SECONDS
    text, final = page(site, deadline)
    found = {w for w in wanted if w in text}
    links = {urllib.parse.urljoin(final, html.unescape(a)) for a in re.findall(r"""(?:href|src)=["']([^"'#]+)""", text) if LIVE.search(a)}
    links = [u for u in links if u.startswith("https://") and not ASSET.search(u) and domain(u) not in NOT_OWN]
    links.sort(key=lambda u: (not re.search(r"live|vivo|directo|player|embed", u, re.I), len(u), u))
    for u in links[:SITE_PAGES]:
        if len(found) == len(wanted) or time.monotonic() > deadline:
            break
        try:
            found |= {w for w in wanted if w in page(u, deadline)[0]}
        except Exception:
            pass
    return found


def websites(pending, known, today):
    """Marks the rows whose website plays them. `known`: {site: [found]} of the last runs, updated in place."""
    users = defaultdict(set)
    for r in pending:
        users[urllib.parse.urlsplit(r["url"]).netloc].add(r["id"])
    sites = defaultdict(set)
    for r in pending:
        r["needle"] = needles(r["url"], len(users[urllib.parse.urlsplit(r["url"]).netloc]) > SHARED_HOST)
        if r["website"].startswith("http") and domain(r["website"]) not in NOT_OWN:
            sites[re.sub(r"^http:", "https:", r["website"])].add(r["needle"])
    day = datetime.date.fromisoformat(today).toordinal() % 7
    todo = [s for s in sites if s not in known or zlib.crc32(s.encode()) % 7 == day]
    random.shuffle(todo)
    print(f"  {len(sites)} websites, {len(todo)} to visit", flush=True)
    result = Counter()

    def one(site):
        try:
            known[site] = sorted(visit(site, sites[site]))
            result["plays it" if known[site] else "doesn't show it"] += 1
        except Exception:
            known.setdefault(site, [])  # down today: what was known stays
            result["not readable"] += 1

    with ThreadPoolExecutor(WORKERS) as pool:
        list(pool.map(one, todo))
    print(f"  {dict(result)}", flush=True)
    for site in known.keys() - sites.keys():
        del known[site]
    for r in pending:
        if r["needle"] in known.get(re.sub(r"^http:", "https:", r["website"]), []):
            r["proof"] = "website"


# ---- Does it play? ----

def has_video(data):
    """An MPEG-TS table with H.264/H.265, or an MP4 header with it."""
    if any(x in data for x in (b"avc1", b"avc3", b"hvc1", b"hev1")):
        return True
    for i in range(0, min(len(data) - 187, 188 * 400), 188):
        if data[i] != 0x47:
            return False
        if not data[i + 1] & 0x40:
            continue
        start = i + 4 + (data[i + 4] + 1 if data[i + 3] & 0x20 else 0)
        if start >= i + 184 or data[start + 1 + data[start]:][:1] != b"\x02":  # PMT
            continue
        p = start + 1 + data[start]
        size, info = (data[p + 1] & 15) << 8 | data[p + 2], (data[p + 10] & 15) << 8 | data[p + 11]
        q, end = p + 12 + info, min(p + 3 + size - 4, i + 188)
        while q + 5 <= end:
            if data[q] in (0x1B, 0x24):
                return True
            q += 5 + ((data[q + 3] & 15) << 8 | data[q + 4])
    return False


def probe(url, deadline=None):
    """Raises unless it is a live HLS stream, without DRM, whose last segment has video."""
    deadline = deadline or time.monotonic() + MAX_SECONDS
    text, final = playlist(url, deadline)
    if "#EXT-X-STREAM-INF" in text:
        variants = re.findall(r"#EXT-X-STREAM-INF[^\n]*\n(?:#[^\n]*\n)*([^#\s][^\n]*)", text)
        if not variants:
            raise ValueError("empty playlist")
        text, final = playlist(urllib.parse.urljoin(final, variants[0].strip()), deadline)
    if "#EXT-X-ENDLIST" in text:
        raise ValueError("not live")
    if re.search(r"METHOD=SAMPLE-AES|KEYFORMAT=\"(?!identity)", text):
        raise ValueError("drm")
    segments = [x.strip() for x in text.splitlines() if x.strip() and not x.startswith("#")]
    if not segments:
        raise ValueError("empty playlist")
    data = segment(urllib.parse.urljoin(final, segments[-1]), deadline)
    if "METHOD=AES-128" in text:  # an open key: the player reads it like any other file
        key = re.findall(r'METHOD=AES-128[^\n]*URI="([^"]+)"', text)[-1]
        if len(segment(urllib.parse.urljoin(final, key), deadline, 64)) != 16 or len(data) < 1024:
            raise ValueError("no key")
        return
    if header := re.findall(r'#EXT-X-MAP:[^\n]*URI="([^"]+)"', text):
        data = segment(urllib.parse.urljoin(final, header[-1]), deadline) if len(data) > 1024 else b""
    if not has_video(data):
        raise ValueError("no video")


def playlist(url, deadline):
    data, final, _ = common.read(https(url), 1_000_000, deadline)
    text = data.decode("utf-8", "replace").lstrip("\ufeff \r\n")
    if not text.startswith("#EXTM3U"):
        raise ValueError("no playlist")
    return text, final


def segment(url, deadline, limit=64 * 1024):
    return common.read(https(url), limit, deadline)[0]


def https(url):
    if not url.startswith("https://"):
        raise ValueError("http")
    if urllib.parse.urlsplit(url).hostname is None:
        raise ValueError("bad address")
    return url


hosts = defaultdict(lambda: threading.Semaphore(common.PER_HOST))


def check(r):
    with hosts[urllib.parse.urlsplit(r["url"]).netloc]:
        try:
            probe(r["url"])
            return None
        except urllib.error.HTTPError as e:
            return f"HTTP {e.code}"
        except ValueError as e:
            return str(e)[:30]
        except Exception as e:
            text = f"{type(e).__name__} {e}".lower()
            return "timeout" if "timed out" in text or "timeout" in text else "connection"


# ---- Output ----

def entry(r):
    out = {"id": r["id"], "name": r["name"], "url": r["url"], "proof": r["proof"]}
    if r["logo"].startswith("https://"):
        out["logo"] = r["logo"]
    if tags := list(dict.fromkeys(GENRES[c] for c in r["categories"] if c in GENRES)):
        out["genres"] = tags
    return out


def rank(r):
    """General channels, news and public ones first; for the same channel, the best quality up to 720p."""
    tags = [GENRES.get(c) for c in r["categories"]]
    return (min([ORDER.index(t) for t in tags if t in ORDER], default=len(ORDER)), common.plain(r["name"]), abs(r["height"] - 720))


def self_test():
    assert domain("https://live.rtp.pt/x") == "rtp.pt" and domain("https://a.tvperu.gob.pe/") == "tvperu.gob.pe"
    pmt = b"\x47\x50\x00\x10\x00" + b"\x02\xb0\x17\x00\x01\xc1\x00\x00\xe1\x00\xf0\x00" + b"\x1b\xe1\x00\xf0\x00" + b"\x0f\xe1\x01\xf0\x00" + bytes(4)
    video, audio = pmt.ljust(188, b"\xff"), pmt.replace(b"\x1b", b"\x03").ljust(188, b"\xff")
    null = b"\x47\x1f\xff\x10".ljust(188, b"\xff")
    assert has_video(null + video) and not has_video(null + audio) and not has_video(b"<html>" + bytes(999))
    c = {"id": "A.pe", "name": "A", "country": "PE", "categories": ["news"], "is_nsfw": False, "closed": None, "website": "https://a.pe/"}
    s = {"channel": "A.pe", "url": "https://live.a.pe/x/i.m3u8", "quality": "720p", "user_agent": None, "referrer": None}
    got = rows([c, {**c, "id": "B.pe"}, {**c, "id": "C.uk", "country": "UK"}], [
        s, s, {**s, "channel": "B.pe", "url": "https://b/i"}, {**s, "channel": "C.uk", "url": "https://cdn/c/i.m3u8"}, {**s, "url": "http://a/2"}], [], {"B.pe"})
    assert [(r["id"], r["country"], proof(r)) for r in got] == [("A.pe", "PE", "domain"), ("C.uk", "GB", None)]
    assert proof({**got[1], "categories": ["public"]}) == "public"
    assert needles("https://cdn/c/i.m3u8", True) == "cdn/c/" and needles("https://cdn/c/i.m3u8", False) == "cdn"
    assert entry({**got[0], "proof": "domain"})["genres"] == ["news"]
    extra()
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
    today = time.strftime("%Y-%m-%d", time.gmtime())
    start = time.monotonic()
    ours, removed = extra()
    every = [r for r in ours + rows(*iptv_org()) if r["id"] not in removed and re.fullmatch(r"[A-Z]{2}", r["country"]) and r["name"]
             and (not only or r["country"] in only)]
    for r in every:
        r["proof"] = r.get("proof") or proof(r)
    print(f"{len(every)} streams, {sum(bool(r['proof']) for r in every)} with evidence ({time.monotonic() - start:.0f} s)", flush=True)
    sites = args.previous / "sites.json" if args.previous else None
    known = json.loads(sites.read_text(encoding="utf-8")) if sites and sites.exists() else {}
    websites([r for r in every if not r["proof"]], known, today)
    todo = [r for r in every if r["proof"]]
    print(f"{len(todo)} with evidence: {dict(Counter(r['proof'] for r in todo))} ({time.monotonic() - start:.0f} s)", flush=True)
    random.shuffle(todo)  # spreads the hosts
    failed = {}
    with ThreadPoolExecutor(WORKERS) as pool:
        for attempt in (1, 2):
            pending = todo if attempt == 1 else [r for r in todo if r["url"] in failed]
            for r, error in zip(pending, pool.map(check, pending)):
                if error:
                    failed[r["url"]] = error
                else:
                    failed.pop(r["url"], None)
            print(f"pass {attempt}: {len(todo) - len(failed)} play ({time.monotonic() - start:.0f} s)", flush=True)
    by_country = defaultdict(list)
    for r in sorted(todo, key=rank):
        if r["url"] not in failed:
            by_country[r["country"]].append(r)
    previous = common.load_previous(args.previous)
    for gone in previous.values():  # a channel that asks to be removed doesn't come back with an old list
        gone["stations"] = [s for s in gone["stations"] if s["id"] not in removed]
    counts = common.write(args.out, by_country, today, previous, entry)
    (args.out / "sites.json").write_text(json.dumps(known, separators=(",", ":"), sort_keys=True), encoding="utf-8")
    print(f"{sum(counts.values())} channels in {len(counts)} countries. Failed:", dict(Counter(failed.values()).most_common(12)))
    if not counts:
        sys.exit("no channels: something is wrong, nothing should be published")


if __name__ == "__main__":
    main()
