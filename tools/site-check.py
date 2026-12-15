#!/usr/bin/env python3
"""Which sites work with yt-dlp the way it runs on the phone: newest release, no curl_cffi
(so no browser imitation). Prints one line per site and saves each answer to site-check/.
Note: GitHub's servers are data-centre IPs, which some sites block; a failure here can still
work on a phone, but a success here means the site needs neither imitation nor a login."""
import json
import os
import subprocess

SITES = {
    "reddit": ["https://www.reddit.com/r/Unexpected/comments/1cl9h0u/the_insurance_claim_will_be_interesting/",
               "https://www.reddit.com/r/videos/comments/6rrwyj/that_small_heart_attack/",
               "https://www.reddit.com/comments/124pp33"],
    "tiktok": ["https://www.tiktok.com/@patroxofficial/video/6742501081818877190",
               "https://www.tiktok.com/@moxypatch/video/7206382937372134662",
               "https://www.tiktok.com/@hara_yoimiya/video/7253412088251534594"],
    "facebook": ["https://www.facebook.com/cnn/videos/10155529876156509/",
                 "https://www.facebook.com/WatchESLOne/videos/359649331226507/",
                 "https://www.facebook.com/video.php?v=274175099429670"],
    "vimeo": ["https://vimeo.com/76979871", "https://player.vimeo.com/video/54469442", "https://vimeo.com/393756517"],
    "pinterest": ["https://www.pinterest.com/pin/664281013778109217/", "https://www.pinterest.com/pin/1084663891475263837/"],
    "soundcloud": ["https://soundcloud.com/ethmusic/lostin-powers-she-so-heavy", "https://soundcloud.com/garyvee/sideways-prod-mad-real"],
    "twitch": ["https://clips.twitch.tv/FaintLightGullWholeWheat",
               "https://www.twitch.tv/xqc/clip/CulturedAmazingKuduDatSheffy-TiZ_-ixAGYR3y2Uy"],
    "bluesky": ["https://bsky.app/profile/bsky.app/post/3l3vgf77uco2g", "https://bsky.app/profile/blu3blue.bsky.social/post/3l4omssdl632g"],
    "tumblr": ["https://maskofthedragon.tumblr.com/post/626907179849564160/mona-talking-in-english",
               "https://jujanon.tumblr.com/post/159704441298/my-baby-eating"],
    "snapchat": ["https://www.snapchat.com/spotlight/W7_EDlXWTBiXAEEniNoMPwAAYYWtidGhudGZpAX1TKn0JAX1TKnXJAAAAAA",
                 "https://www.snapchat.com/spotlight/W7_EDlXWTBiXAEEniNoMPwAAYcnVjYWdwcGV1AZEaIYn5AZEaIYnrAAAAAQ"],
    "dailymotion": ["https://www.dailymotion.com/video/x5kesuj", "https://geo.dailymotion.com/player.html?video=x89eyek"],
    "linkedin": ["https://www.linkedin.com/posts/the-mathworks_2_what-is-mathworks-cloud-center-activity-7151241570371948544-4Gu7",
                 "https://www.linkedin.com/posts/mishalkhawaja_sendinblueviews-toronto-digitalmarketing-ugcPost-6850898786781339649-mM20"],
    "streamable": ["https://streamable.com/dnd1", "https://streamable.com/moo"],
    "imgur": ["https://imgur.com/A61SaA1", "https://i.imgur.com/jxBXAMC.gifv"],
}

os.makedirs("site-check", exist_ok=True)
for site, urls in SITES.items():
    last = ""
    for url in urls:
        try:
            r = subprocess.run(["yt-dlp", "-J", "--no-playlist", url], capture_output=True, text=True, timeout=120)
        except subprocess.TimeoutExpired:
            last = "timed out"
            continue
        if r.returncode == 0 and r.stdout.strip().startswith("{"):
            info = json.loads(r.stdout)
            json.dump(info, open(f"site-check/{site}.json", "w"), indent=1)
            first = (info.get("entries") or [info])[0] or {}
            formats = first.get("formats") or []
            print(f"OK    {site:12} {len(formats)} formats, type={info.get('_type')}, entries={len(info.get('entries') or [])}  {url}")
            for f in formats[-4:]:
                print("        ", {k: f.get(k) for k in ("format_id", "ext", "vcodec", "acodec", "width", "height", "fps", "tbr", "protocol")})
            print("         title:", bool(first.get("title")), "| uploader:", first.get("uploader") or first.get("channel"),
                  "| thumbnail:", bool(first.get("thumbnail")), "| duration:", first.get("duration"))
            break
        errors = [l for l in r.stderr.splitlines() if l.startswith("ERROR")]
        last = (errors or r.stderr.splitlines() or ["no output"])[-1][:230]
    else:
        print(f"FAIL  {site:12} {last}")
