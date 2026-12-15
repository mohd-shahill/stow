#!/usr/bin/env python3
"""Uses the installed app on an Android emulator like a person would: shares links to it, taps Download,
checks the saved files with ffprobe and takes screenshots. Run by .github/workflows/device-test.yml.

GitHub's servers are in data centres, which YouTube and Instagram often block, so those two are only
reported; the sites in MUST_WORK have to succeed."""
import json
import os
import re
import subprocess
import sys
import time

PKG = "app.reelsaver"
SHOTS = "device-test/shots"
FILES = "device-test/files"
MUST_WORK = [
    ("x", "https://x.com/oshtru/status/1577855540407197696"),
    ("streamable", "https://streamable.com/dnd1"),
    ("facebook", "https://www.facebook.com/cnn/videos/10155529876156509/"),
    ("bluesky", "https://bsky.app/profile/bsky.app/post/3l3vgf77uco2g"),
]
MAY_WORK = [
    ("tiktok", "https://www.tiktok.com/@patroxofficial/video/6742501081818877190"),
    ("soundcloud", "https://soundcloud.com/ethmusic/lostin-powers-she-so-heavy"),
    ("instagram", "https://www.instagram.com/reel/DgKnMHZzkDm/"),
    ("youtube", "https://www.youtube.com/watch?v=aqz-KE-bpKQ"),
]
os.makedirs(SHOTS, exist_ok=True)
os.makedirs(FILES, exist_ok=True)


def adb(*args, timeout=60):
    return subprocess.run(["adb", *args], capture_output=True, text=True, timeout=timeout).stdout


def shell(cmd, timeout=60):
    return adb("shell", cmd, timeout=timeout)


def shot(name):
    with open(f"{SHOTS}/{name}.png", "wb") as f:
        f.write(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True, timeout=60).stdout)


def screen():
    """Every text on screen with the middle of its box. Empty while something is animating."""
    out = shell("uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 && cat /sdcard/ui.xml")
    found = []
    for node in re.findall(r"<node [^>]*>", out):
        text = re.search(r' text="([^"]*)"', node).group(1) or re.search(r' content-desc="([^"]*)"', node).group(1)
        x1, y1, x2, y2 = map(int, re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node).groups())
        if text:
            found.append((text, (x1 + x2) // 2, (y1 + y2) // 2))
    return found


def wait_for(*wanted, seconds=60):
    """The first of [wanted] that shows up (exact text), or None."""
    end = time.time() + seconds
    while time.time() < end:
        now = screen()
        stuck = next((n for n in now if n[0] == "Wait"), None)
        if stuck and any("isn't responding" in n[0] for n in now):
            shell(f"input tap {stuck[1]} {stuck[2]}")
            continue
        for text, x, y in now:
            if text in wanted:
                return text, x, y
        time.sleep(1)
    return None


def tap(text, seconds=15):
    hit = wait_for(text, seconds=seconds)
    if hit:
        shell(f"input tap {hit[1]} {hit[2]}")
        time.sleep(1)
    return bool(hit)


def open_app():
    shell(f"am start -W -n {PKG}/.MainActivity")
    time.sleep(2)


def library():
    return json.loads(shell(f"run-as {PKG} cat files/library.json 2>/dev/null") or "[]")


def save(name, url, seconds):
    """Shares [url] to the app. Returns (worked, detail)."""
    before = len(library())
    shell(f"am start -W -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT '{url}' -n {PKG}/.ShareActivity")
    time.sleep(1)
    if name in ("x", "streamable"):
        shot(f"sheet-{name}-reading")
    hit = wait_for("Download", "Save sound", "Try again", "Close", "Log in", seconds=seconds)
    time.sleep(2)  # let the thumbnail load
    shot(f"sheet-{name}")
    if not hit or hit[0] in ("Try again", "Close", "Log in"):
        detail = " / ".join(t for t, _, _ in screen())[:300]
        shell("input keyevent BACK")
        return False, detail or "no answer in time"
    shell(f"input tap {hit[1]} {hit[2]}")
    time.sleep(0.7)
    if name == "x":
        shot("sheet-done")
    end = time.time() + 150
    while time.time() < end:
        if len(library()) > before:
            time.sleep(4)  # posts with several items
            new = library()[: len(library()) - before]
            return True, "; ".join(f"{i['mime']} {i['quality']} {i['sizeBytes']} bytes" for i in new)
        time.sleep(2)
    return False, "nothing was saved in time"


shell(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
# The virtual phone is slow: no "isn't responding" boxes from Android itself, and time to settle.
shell("settings put global hide_error_dialogs 1")
shell("settings put secure show_first_crash_dialog 0")
for _ in range(40):
    load = float((shell("cat /proc/loadavg") or "99").split()[0])
    if load < 4:
        break
    time.sleep(6)
print("load before starting:", shell("cat /proc/loadavg").strip(), flush=True)
shell("input keyevent HOME")
open_app()
time.sleep(6)
shot("home-empty")

results = []
for name, url in MUST_WORK + MAY_WORK:
    # the first yt-dlp link also unpacks Python and updates yt-dlp
    ok, detail = save(name, url, seconds=240 if name == "streamable" else 120)
    results.append((name, ok, detail))
    print(("OK   " if ok else "FAIL ") + name + ": " + detail, flush=True)

# the files themselves
print("--- files")
bad = []
for folder in ("Movies", "Pictures", "Music"):
    adb("pull", f"/sdcard/{folder}/Stow", f"{FILES}/{folder}", timeout=300)
for root, _, names in os.walk(FILES):
    for n in names:
        path = os.path.join(root, n)
        probe = subprocess.run(
            ["ffprobe", "-v", "error", "-show_entries", "stream=codec_name,width,height:format=duration", "-of", "compact=nk=1", path],
            capture_output=True, text=True)
        decode = subprocess.run(["ffmpeg", "-v", "error", "-i", path, "-f", "null", "-"], capture_output=True, text=True)
        print(f"{path}  {' '.join(probe.stdout.split())}  decode={'OK' if not decode.stderr else decode.stderr[:200]}")
        if probe.returncode or decode.returncode:
            bad.append(path)

# the screens, light and dark
for mode in ("light", "dark"):
    shell(f"cmd uimode night {'yes' if mode == 'dark' else 'no'}")
    time.sleep(2)
    open_app()
    tap("Home", 5)
    shot(f"home-{mode}")
    tap("Library")
    time.sleep(2)
    shot(f"library-{mode}")
    tap("Settings")
    shot(f"settings-{mode}")
    if mode == "light":
        shell("input swipe 500 1700 500 500 300")
        time.sleep(1)
        shot("settings-light-2")
        tap("Library")
        tap("More actions")
        shot("library-menu")
        shell("input keyevent BACK")
shell("cmd uimode night no")

# several links at once, pasted into the box
open_app()
tap("Home", 5)
before = len(library())
box = wait_for("Link to a post or video. Several links work too.", seconds=10)
if box:
    shell(f"input tap {box[1]} {box[2]}")
    shell("input text 'https://streamable.com/moo%shttps://x.com/JocelynVLaidlaw/status/1600649710662213632'")
    shell("input keyevent 111")  # hide the keyboard
    time.sleep(1)
    shot("home-two-links")
    if tap("Download 2 links"):
        time.sleep(3)
        shot("batch")
        time.sleep(60)
        open_app()
        shot("home-after-batch")
        print(f"batch: {len(library()) - before} files saved from 2 links")

# the launcher icon
shell("input keyevent HOME")
shell("input swipe 500 1800 500 400 200")
time.sleep(2)
shot("launcher")

crashes = [l for l in adb("logcat", "-d", "-b", "crash").splitlines() if l.strip()]
print("--- crashes:", "none" if not crashes else "\n".join(crashes[:60]))
open("device-test/app-log.txt", "w").write(adb("logcat", "-d", "-s", "Stow:*", "ReelSaver:*", "AndroidRuntime:E"))

failed = [n for n, ok, _ in results if not ok and n in dict(MUST_WORK)]
if failed or bad or crashes:
    print("PROBLEMS:", failed, bad, "crashed" if crashes else "")
    sys.exit(1)
print("DEVICE TEST PASSED")
