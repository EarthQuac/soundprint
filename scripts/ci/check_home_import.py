"""Exercise the release APK on the clean Android 14 smoke-test emulator."""
import math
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


def adb(*args):
    return subprocess.check_output(["adb", *args], timeout=30, text=True)


def wait_for(label, *, permission=None, forbidden=None):
    deadline = time.monotonic() + 60
    last = []
    while time.monotonic() < deadline:
        result = adb("shell", "uiautomator", "dump", "/sdcard/soundprint-ui.xml")
        if "dumped" not in result:
            continue
        xml = adb("exec-out", "cat", "/sdcard/soundprint-ui.xml")
        (output / "last-window.xml").write_text(xml)
        nodes = list(ET.fromstring(xml).iter("node"))
        last = [n.get("text", "") for n in nodes if n.get("text")]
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
                matches = node.get("text") == label
            if matches:
                return node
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


def add_fixture(title, frequency):
    path = output / f"{title}.wav"
    with wave.open(str(path), "wb") as audio:
        audio.setparams((1, 2, 16000, 0, "NONE", ""))
        audio.writeframes(b"".join(struct.pack("<h", int(1000 * math.sin(i * math.tau * frequency / 16000)))
                                   for i in range(32000)))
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


def scan():
    tap("Add music")
    tap("Find all music on device")


tap("Continue to Soundprint")
wait_for("Make it yours.", forbidden="Artists")
capture("empty-home")
print("Fresh install reached empty Home without a permission prompt.", flush=True)
add_fixture("SoundprintFirst", 440)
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
add_fixture("SoundprintSecond", 660)
# Include exact duplicate audio for a real comparison and enough work to leave the app.
for index in range(6):
    add_fixture(f"ZZTwin{index}", 440)
scan()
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
