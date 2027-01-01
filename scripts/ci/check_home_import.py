"""Exercise the release APK on the clean Android 14 smoke-test emulator."""
import math
import os
import re
import struct
import subprocess
import sys
import time
import wave
import xml.etree.ElementTree as ET
from pathlib import Path

package, activity, output = sys.argv[1:]
output = Path(output)
resume_title = "Pick up where you left off?"


def adb(*args):
    return subprocess.check_output(["adb", *args], timeout=30, text=True)


def wait_for(label, *, permission=None, forbidden=None, allow_resume=False, by_description=False, scroll_home=False):
    deadline = time.monotonic() + 60
    last = []
    swipes = 0
    interrupted_reads = 0
    while time.monotonic() < deadline:
        try:
            result = adb("shell", "uiautomator", "dump", "/sdcard/soundprint-ui.xml")
        except subprocess.CalledProcessError as exc:
            # Android can kill the separate UI inspector during a screen change.
            # Retry only the read, never a tap or a failed application assertion.
            if exc.returncode != 137 or interrupted_reads >= 2:
                raise
            interrupted_reads += 1
            print(f"UI dump interrupted while waiting for {label!r}, retry {interrupted_reads}/2", flush=True)
            time.sleep(interrupted_reads)
            continue
        if "dumped" not in result:
            continue
        xml = adb("exec-out", "cat", "/sdcard/soundprint-ui.xml")
        (output / "last-window.xml").write_text(xml)
        nodes = list(ET.fromstring(xml).iter("node"))
        last = [n.get("text", "") for n in nodes if n.get("text")]
        if not allow_resume and resume_title in last:
            capture("unexpected-resume")
            raise AssertionError(f"Unexpected resume prompt while waiting for {label}: {last}")
        if forbidden and forbidden in last:
            raise AssertionError(f"Unexpected Home content: {last}")
        dialog = any(":id/permission_" in n.get("resource-id", "") for n in nodes)
        if dialog:
            if not permission or permission not in " ".join(last).lower():
                raise AssertionError(f"Unexpected permission prompt: {last}")
        for node in nodes:
            if permission:
                matches = dialog and node.get("resource-id", "").endswith(":id/" + label)
            else:
                matches = node.get("content-desc" if by_description else "text") == label
            if matches:
                return node
        # On wider screens Home places Add music below the responsive shortcut
        # grid. Only scroll this list, never a permission prompt or another tab.
        if scroll_home and not dialog and ("YOUR LIBRARY" in last or swipes > 0) and swipes < 4:
            width, height = map(int, re.findall(r"(\d+)x(\d+)", adb("shell", "wm", "size"))[-1])
            adb("shell", "input", "swipe", str(width // 2), str(height * 2 // 3),
                str(width // 2), str(height // 3), "450")
            swipes += 1
    raise AssertionError(f"Waiting for {label!r}, last screen: {last}")


def tap(label, *, background=False, **checks):
    node = wait_for(label, **checks)
    left, top, right, bottom = map(int, re.findall(r"-?\d+", node.get("bounds")))
    command = f"input tap {(left + right) // 2} {(top + bottom) // 2}"
    if background:
        command += "; input keyevent KEYCODE_HOME"
    adb("shell", command)


def capture(name):
    (output / f"{name}.png").write_bytes(subprocess.check_output(["adb", "exec-out", "screencap", "-p"], timeout=30))


def add_fixture(title, frequency, seconds=2):
    path = output / f"{title}.wav"
    with wave.open(str(path), "wb") as audio:
        audio.setparams((1, 2, 16000, 0, "NONE", ""))
        audio.writeframes(b"".join(struct.pack("<h", int(1000 * math.sin(i * math.tau * frequency / 16000)))
                                   for i in range(16000)) * seconds)
    dest = f"/sdcard/Music/{path.name}"
    adb("shell", "mkdir", "-p", "/sdcard/Music")
    adb("push", str(path), dest)
    path.unlink()
    adb("shell", "am", "broadcast", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE", "-d", "file://" + dest)
    deadline = time.monotonic() + 30
    while time.monotonic() < deadline:
        if path.name in adb("shell", "content", "query", "--uri", "content://media/external/audio/media", "--projection", "_display_name"):
            return
        time.sleep(0.25)
    raise AssertionError(f"MediaStore did not index {path.name}")


def scan(*, populated=False):
    tap("Add music", scroll_home=populated)
    tap("Find all music on device")


# Fresh disposable emulator with the adult test profile.
wait_for("What is your age range?")
tap("18+")
tap("Continue to Soundprint")
wait_for("Make it yours.", forbidden="Artists")
capture("empty-home")
print("Fresh install reached empty Home without a permission prompt.", flush=True)
add_fixture("SoundprintFirst", 440, seconds=150)
scan()
tap("permission_allow_button", permission="audio")
tap("permission_deny_button", permission="notification")
wait_for("Artists")
capture("first-import")
print("Denied notifications and reached populated Home.", flush=True)

adb("shell", "am", "force-stop", package)
adb("shell", "am", "start", "-W", "-n", f"{package}/{activity}")
wait_for("Artists", forbidden="Make it yours.")
capture("existing-home")
add_fixture("SoundprintSecond", 660, seconds=150)
# Include exact duplicate audio for a real comparison and enough work to leave the app.
for index in range(6):
    add_fixture(f"ZZTwin{index}", 440)
scan(populated=True)
tap("Songs")
wait_for("SoundprintFirst")
wait_for("SoundprintSecond")
capture("second-import")
print("Existing library reopened and imported again without a second prompt.", flush=True)

# Simulate enabling notifications in Android Settings after the denial test.
adb("shell", "pm", "grant", package, "android.permission.POST_NOTIFICATIONS")
tap("TwinSense")
tap("Basic scan", background=True)
deadline = time.monotonic() + 90
while time.monotonic() < deadline:
    notifications = adb("shell", "dumpsys", "notification", "--noredact")
    if "TwinSense scan finished" in notifications:
        break
    time.sleep(0.5)
else:
    (output / "notifications.txt").write_text(notifications)
    raise AssertionError("No TwinSense completion notification after leaving the app")

# Evict a cached app if possible. Force-stop would also remove the notification.
adb("shell", "am", "kill", package)
adb("shell", "cmd", "statusbar", "expand-notifications")
wait_for("TwinSense scan finished")
capture("twinsense-notification")
tap("TwinSense scan finished")
wait_for("Duplicate detection & library cleanup")
capture("twinsense-result")
print("TwinSense completed in the background and tapping its system notification opened results.", flush=True)


def device_time():
    return int(adb("shell", "date", "+%s").strip())


def set_time(target):
    # Only called on the disposable Android 14 CI emulator below.
    adb("shell", "cmd", "alarm", "set-time", str(target * 1000))
    if abs(device_time() - target) > 5:
        raise AssertionError("The emulator clock did not move to the requested time")


def leave_playing(cold):
    adb("shell", "input", "keyevent", "KEYCODE_HOME")
    time.sleep(7)  # The service saves a nonzero playback position every five seconds.
    if cold:
        adb("shell", "am", "force-stop", package)
    before = device_time()
    set_time(before + 3 * 3600)
    print(f"Advanced emulator clock by {device_time() - before}s, cold={cold}", flush=True)


def playing(title):
    sessions = adb("shell", "dumpsys", "media_session")
    (output / "last-media-session.txt").write_text(sessions)
    # Android 14 builds render either the numeric state or its name and number.
    return (package in sessions and title in sessions and
            re.search(r"PlaybackState\s*\{\s*state=(?:PLAYING\b|3\b)", sessions))


def focused_window():
    line = adb("shell", "dumpsys window | grep mCurrentFocus=").strip()
    if package not in line:
        raise AssertionError(f"Expected SoundPrint in front, got {line}")
    return line


def switch_and_watch(title, name):
    tap("Albums")
    tap("Songs")
    library_window = focused_window()
    tap(title)
    deadline = time.monotonic() + 20
    while not playing(title):
        if time.monotonic() > deadline:
            raise AssertionError(f"{title} never entered PLAYING")
        time.sleep(0.5)
    start = time.monotonic()
    samples = 0
    while True:
        # Now Playing uses the same activity window. SoundprintTab opens a
        # separate focused dialog window, even if playback continues under it.
        if focused_window() != library_window:
            capture("unexpected-modal")
            raise AssertionError(f"Another window interrupted {title}")
        if not playing(title):
            raise AssertionError(f"Lost playback of {title}")
        samples += 1
        if time.monotonic() - start >= 35:  # Outlast the original 30s polling loop.
            break
        time.sleep(0.75)
    capture(name)
    print(f"{name}: {title} playing, no resume prompt in {samples} UI checks "
          f"over {time.monotonic() - start:.1f}s", flush=True)


def check_resume():
    # Never change the clock of a connected phone or a developer's local emulator.
    if os.environ.get("GITHUB_ACTIONS") != "true":
        return
    if not adb("get-serialno").strip().startswith("emulator-"):
        raise AssertionError("Expected a disposable emulator")
    automatic = adb("shell", "settings", "get", "global", "auto_time").strip()
    initial = device_time()
    started = time.monotonic()
    try:
        adb("shell", "settings", "put", "global", "auto_time", "0")
        adb("shell", "input", "keyevent", "BACK")  # Close TwinSense.
        tap("SoundprintFirst")
        time.sleep(4)
        original_window = focused_window()
        if not playing("SoundprintFirst"):
            raise AssertionError("First fixture did not start")
        pid = adb("shell", "pidof", package).strip()
        leave_playing(cold=False)
        adb("shell", "am", "start", "-W", "-n", f"{package}/{activity}")
        if focused_window() != original_window:
            raise AssertionError("Unexpected window on returning to live playback")
        if adb("shell", "pidof", package).strip() != pid or not playing("SoundprintFirst"):
            raise AssertionError("Expected the original live playback session")
        adb("shell", "input", "keyevent", "BACK")  # Minimize Now Playing.
        # On a compact screen the expanded floating controls cover the second row.
        tap("Minimize floating controls", by_description=True)
        switch_and_watch("SoundprintSecond", "resume-live")

        # Positive control: the real restore must still offer the exact old song.
        leave_playing(cold=True)
        adb("shell", "am", "start", "-W", "-n", f"{package}/{activity}")
        wait_for(resume_title, allow_resume=True)
        wait_for("SoundprintSecond", allow_resume=True)
        prompt_window = focused_window()
        capture("resume-control")
        tap("Continue", allow_resume=True)
        time.sleep(4)
        if focused_window() == prompt_window or not playing("SoundprintSecond"):
            raise AssertionError("Continue failed to resume the second fixture")
        print("Cold control: valid prompt appeared and Continue resumed SoundprintSecond", flush=True)

        # Opening results used to hide a pending prompt until the user moved on.
        leave_playing(cold=True)
        adb("shell", "am", "start", "-W", "-n", f"{package}/{activity}",
            "-a", f"{package}.TWIN_SENSE_RESULT")
        wait_for("Duplicate detection & library cleanup")
        adb("shell", "input", "keyevent", "BACK")
        switch_and_watch("SoundprintFirst", "resume-cold-browse")
    finally:
        try:
            set_time(initial + int(time.monotonic() - started))
        finally:
            adb("shell", "settings", "put", "global", "auto_time", automatic)


check_resume()
