"""Installs the app on a running emulator, clicks through it and records what happened.

The network is switched off before an update is started, so nothing reaches Wuxiaworld.
"""
import os
import re
import subprocess
import sys
import time
import traceback
import xml.etree.ElementTree as ET
from pathlib import Path

ADB = os.path.join(os.environ["ANDROID_HOME"], "platform-tools", "adb")
APP = "com.chapterchain.app"
APK = "app/build/outputs/apk/release/app-release.apk"
OUT = Path("smoke-out")
CHAPTER = "https://www.wuxiaworld.com/novel/sample-novel/sample-novel-chapter-5"

results = []
pictures = 0
unnamed = []  # (step, class, bounds) of tappable things with no text or description


def adb(*args, check=True):
    done = subprocess.run([ADB, *args], capture_output=True, timeout=240)
    if check and done.returncode != 0:
        raise RuntimeError(f"adb {' '.join(args)}: {done.stderr.decode(errors='replace')[:400]}")
    return done.stdout


def shell(command, check=False):
    return adb("shell", command, check=check).decode(errors="replace")


def walk(element, enabled, nodes):
    if element.tag == "node":
        # A disabled button is marked on the parent, not on its label.
        enabled = enabled and element.get("enabled") == "true"
        x1, y1, x2, y2 = map(int, re.findall(r"-?\d+", element.get("bounds")))
        nodes.append((element.get("text", ""), element.get("content-desc", ""), enabled, (x1 + x2) // 2, (y1 + y2) // 2))
    for child in element:
        walk(child, enabled, nodes)


def show(title, text):
    """The job log is read without downloading anything, so diagnostics go there too."""
    print(f"::group::{title}\n{text}\n::endgroup::", flush=True)


def audit(name):
    """Notes controls a screen reader could not name."""
    shell("rm -f /sdcard/ui.xml")
    shell("uiautomator dump /sdcard/ui.xml")
    raw = adb("shell", "cat /sdcard/ui.xml", check=False)
    if not raw.startswith(b"<?xml"):
        return
    for node in ET.fromstring(raw).iter("node"):
        if node.get("package") != APP or node.get("clickable") != "true":
            continue
        if not any(child.get("text") or child.get("content-desc") for child in node.iter("node")):
            found = (node.get("class"), node.get("bounds"))
            if not any(entry[1:] == found for entry in unnamed):
                unnamed.append((name, *found))


def screen():
    """The visible nodes as (text, description, enabled, x, y)."""
    for _ in range(5):
        shell("rm -f /sdcard/ui.xml")
        shell("uiautomator dump /sdcard/ui.xml")
        raw = adb("shell", "cat /sdcard/ui.xml", check=False)
        if raw.startswith(b"<?xml"):
            nodes = []
            walk(ET.fromstring(raw), True, nodes)
            return nodes
        time.sleep(1)
    return []


def match(nodes, label, exact=True):
    for node in nodes:
        if any(value == label or (not exact and label in value) for value in node[:2]):
            return node
    return None


def texts():
    return [value for node in screen() for value in node[:2] if value]


def wait_for(label, timeout=45, exact=True):
    end = time.time() + timeout
    while True:
        nodes = screen()
        # A slow emulator can show "System UI isn't responding" over the app.
        busy = match(nodes, "Wait")
        if busy and match(nodes, "Close app") and not match(nodes, "Chapter Chain isn't responding"):
            shell(f"input tap {busy[3]} {busy[4]}")
        found = match(nodes, label, exact)
        if found:
            return found
        if time.time() > end:
            raise RuntimeError(f"{label!r} did not appear")
        time.sleep(1)


def tap(label, **options):
    node = wait_for(label, **options)
    shell(f"input tap {node[3]} {node[4]}")
    time.sleep(2)


def enter(label, value, check=True):
    tap(label)
    for start in range(0, len(value), 8):  # a long string sent in one go can lose characters
        shell(f"input text '{value[start:start + 8]}'")
        time.sleep(0.6)
    time.sleep(2)
    if check:
        shown = [n[0] for n in screen() if n[0]]
        if value not in shown:
            nearest = [t for t in shown if value.startswith(t[:12]) or t[:12] in value]
            raise RuntimeError(f"typing into {label!r} left {nearest}, not {value!r}")


def picture(name):
    global pictures
    pictures += 1
    (OUT / f"{pictures:02d}-{name}.png").write_bytes(adb("exec-out", "screencap", "-p", check=False))


def step(action):
    name = action.__name__.replace("_", "-")
    try:
        note = action() or ""
        results.append((True, name, note))
        picture(name)
        audit(name)
    except Exception as error:  # record it and carry on with the next step
        picture(f"FAILED-{name}")
        details = traceback.format_exc() + "\n" + "\n".join(f"{n[0]!r} {n[1]!r} at {n[3]},{n[4]}" for n in screen() if n[0] or n[1])
        (OUT / f"FAILED-{name}.txt").write_text(details)
        show(f"screen when {name} failed", details)
        results.append((False, name, str(error)))
        # Start the next step from a fresh app rather than wherever this one stopped.
        shell(f"am force-stop {APP}")
        shell(f"am start -W -n {APP}/.MainActivity")
        time.sleep(5)
    print(("PASS " if results[-1][0] else "FAIL ") + " ".join(results[-1][1:]), flush=True)


def diagnose():
    """What is on top, and what the app said, when a tap seemed to do nothing."""
    parts = ["-- keyboard"]
    parts += [l.strip() for l in shell("dumpsys input_method").splitlines() if re.search(r"mInputShown|mIsInputViewShown", l)]
    parts.append("-- visible windows")
    window = ""
    for line in shell("dumpsys window windows").splitlines():
        if re.match(r"\s*Window #\d", line):
            window = line.strip()
        elif window and re.search(r"\bframe=|mFrame=", line):
            parts.append(f"{window[:110]} | {line.strip()[:90]}")
            window = ""
    parts.append("-- nodes (enabled, x, y)")
    parts += [f"{n[0]!r} {n[1]!r} {n[2]} {n[3]},{n[4]}" for n in screen() if n[0] or n[1]]
    parts.append("-- app log")
    pid = shell(f"pidof {APP}").strip()
    if pid:
        parts += shell(f"logcat -d --pid={pid}").splitlines()[-60:]
    return "\n".join(parts)


def save_and_expect(label):
    time.sleep(2)  # let the keyboard finish arriving
    nodes = screen()
    save = next((n[3:5] for n in nodes if n[0] == "Save"), None)
    title = next((n[3:5] for n in nodes if n[0] in ("Add account", "Add novel")), None)
    keyboard = "open" if "mInputShown=true" in shell("dumpsys input_method") else "closed"
    state = f"keyboard {keyboard}, dialog title at {title}, Save at {save}"
    tap("Save")
    try:
        wait_for(label, timeout=20, exact=False)
        return state
    except RuntimeError:
        picture("save-did-nothing")
        show("after the first tap on Save", diagnose())
    tap("Save")
    try:
        wait_for(label, timeout=20, exact=False)
    except RuntimeError:
        shell("input swipe 540 1200 540 500 300")  # an error message may be below the fold
        time.sleep(2)
        show("after the second tap on Save", diagnose())
        raise
    return state + " (needed a second tap on Save)"


def launch():
    shell(f"am start -W -n {APP}/.MainActivity", check=True)
    wait_for("Start Update", timeout=120)


def add_account():
    tap("Add an account")
    tap("Add account")
    wait_for("Display name")
    enter("Display name", "Tester")
    enter("Wuxiaworld email", "tester@example.com")
    enter("Password", "not-a-real-password", check=False)
    picture("account-form")
    return save_and_expect("Open Interactive Browser")


def add_novel():
    tap("Dashboard")
    tap("Add a novel to Tester")
    enter("Last visited chapter link", CHAPTER)
    picture("novel-form")
    note = save_and_expect("Sample Novel")
    wait_for("Chapter 5", exact=False)
    return note


def logs_screen():
    tap("Logs")
    wait_for("Nothing logged yet.")


def settings_screen():
    tap("Settings")
    wait_for("Full Auto-Run")
    picture("settings-top")
    for _ in range(5):
        shell("input swipe 500 1700 500 400 300")
        time.sleep(1)
    wait_for("Export")


def restart_after_process_death():
    tap("Logs")
    shell("input keyevent KEYCODE_HOME")
    time.sleep(3)
    shell(f"am kill {APP}")
    time.sleep(3)
    pid = shell(f"pidof {APP}").strip()
    if pid:  # older Android keeps the process; end it the way the system would, keeping saved state
        adb("root", check=False)
        adb("wait-for-device")
        time.sleep(3)
        shell(f"kill -9 {pid}")
        time.sleep(3)
    if shell(f"pidof {APP}").strip():
        raise RuntimeError("the process did not stop")
    shell(f"am start -W -n {APP}/.MainActivity", check=True)
    wait_for("Copy All")


def unsupported_webview_is_blocked():
    tap("Dashboard")
    wait_for("Android System WebView needs updating")
    if wait_for("Start Update")[2]:
        raise RuntimeError("Start Update is enabled without profile support")


def offline_update_stops_with_an_error():
    shell("svc wifi disable")
    shell("svc data disable")
    time.sleep(8)
    tap("Dashboard")
    tap("Start Update")
    wait_for("Resume Update", timeout=240)
    dump = shell("dumpsys notification --noredact")
    (OUT / "notifications.txt").write_text(dump)
    ours, mine = [], False
    for line in dump.splitlines():
        if "NotificationRecord" in line:
            mine = f"pkg={APP} " in line
        if mine and re.search(r"android\.(title|text|bigText)=|^\s*\[\d\] \"", line):
            ours.append(line.strip())
    show("notifications after the stopped run", "\n".join(dict.fromkeys(ours)))
    return " | ".join(t for t in texts() if "Paused on" in t or "Interrupted" in t)


def error_details():
    tap("Details")
    wait_for("Error details")
    seen = "\n".join(texts())
    (OUT / "error-details.txt").write_text(seen)
    show("error details screen", seen)
    if "at com.chapterchain.app." not in seen:
        raise RuntimeError("the stack trace does not name the app's own code")
    picture("error-top")
    tap("Back")
    wait_for("Resume Update")


def account_browser():
    tap("Open Account Browser")
    wait_for("Close browser", timeout=90)
    time.sleep(5)
    picture("browser")
    tap("Close browser")
    wait_for("Resume Update")


def discard_the_stopped_run():
    tap("Discard…")
    tap("Discard only")
    wait_for("Start Update")
    time.sleep(3)
    if match(screen(), "Resume Update"):
        raise RuntimeError("the stopped run is still shown")


def main():
    OUT.mkdir(exist_ok=True)
    api = int(shell("getprop ro.build.version.sdk").strip())
    for setting in ("window_animation_scale", "transition_animation_scale", "animator_duration_scale"):
        shell(f"settings put global {setting} 0")
    shell("settings put secure show_ime_with_hard_keyboard 0")
    shell("input keyevent 82")
    adb("install", "-r", APK)
    if api >= 33:
        shell(f"pm grant {APP} android.permission.POST_NOTIFICATIONS", check=True)
    adb("logcat", "-G", "16M", check=False)
    adb("logcat", "-c", check=False)

    step(launch)
    supported = not match(screen(), "Android System WebView needs updating")
    for action in (add_account, add_novel, logs_screen, settings_screen, restart_after_process_death):
        step(action)
    if supported:
        for action in (offline_update_stops_with_an_error, error_details, account_browser, discard_the_stopped_run):
            step(action)
    else:
        step(unsupported_webview_is_blocked)

    log = adb("logcat", "-d", check=False).decode(errors="replace")
    (OUT / "logcat.txt").write_text(log)
    lines = log.splitlines()
    crashes = []
    for number, line in enumerate(lines):
        java = "FATAL EXCEPTION" in line and any(APP in later for later in lines[number:number + 4])
        if java or f"ANR in {APP}" in line or f">>> {APP}" in line:
            crashes.append("\n".join(lines[number:number + 60]))

    webview = shell("dumpsys webviewupdate | grep -i 'current webview package'").strip()
    summary = [f"API {api}. {webview}", f"multi-profile supported: {supported}"]
    summary += [("PASS " if ok else "FAIL ") + f"{name} {note}" for ok, name, note in results]
    summary += [f"controls without a name: {len(unnamed)}", *(f"  {entry}" for entry in unnamed)]
    summary += [f"crashes: {len(crashes)}", *crashes[:3]]
    (OUT / "summary.txt").write_text("\n".join(summary) + "\n")
    print("\n".join(summary))
    sys.exit(0 if all(ok for ok, _, _ in results) and not crashes else 1)


if __name__ == "__main__":
    main()
