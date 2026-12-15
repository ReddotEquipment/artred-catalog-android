"""Run against the isolated ARTRED Fixtures APK on ANDROID_SERIAL."""
import subprocess
import time

package = "com.artred.catalogfixture"
activity = package + "/com.artred.cataloglive.FixtureActivity"


def adb(*args):
    return subprocess.check_output(["adb", *args], encoding="utf-8",errors="replace")


def run(phase, reset=False):
    adb("shell", "am", "start", "-W", "-f", "0x10008000", "-n", activity,
        "--ei", "phase", str(phase), "--ez", "reset", str(reset).lower())
    time.sleep(5)
    return adb("logcat", "-d", "--pid", adb("shell", "pidof", package).strip(), "-s", "ArtredLive")


adb("shell","am","force-stop",package)
adb("shell","pm","grant",package,"android.permission.POST_NOTIFICATIONS")
baseline = run(0,True)
assert "FIXTURES PASS" in baseline and "daily website notification" not in baseline, baseline
assert "Posted daily website notification: 1 entries" in run(1)
assert "Updated daily website notification: 2 entries" in run(2)
assert run(2).count("daily website notification") == 2
assert "Request limit reached" in run(3)
adb("shell","am","force-stop",package)
assert "Request limit reached" in run(4)
adb("shell","am","force-stop",package)
assert "FIXTURES PASS" in run(0,True)
print("PASS: thumbnail, deferred pages, fresh cache, persistent pause, discovery, deduplication, pagination, loop, cache, specs, no cover, baseline, single, digest, repeat")
