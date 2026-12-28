"""Drives the release build of the Android app on an emulator, against the real server.

Needs adb with one device, the server on port 8420, and the APK path as the first argument."""
import json, os, re, subprocess, sys, time, urllib.request
import xml.etree.ElementTree as ET

APP = "io.github.trevorswanson.dotbook"
PASSWORD = os.environ.get("DOTBOOK_PASSWORD", "a-long-password")
USER = "robin"
MINE = "my-own-password"  # the one for the account, that the app sets
SERVER = "http://127.0.0.1:8420"  # from here
HOST = "http://10.0.2.2:8420"  # from the phone, over its Wi-Fi, so it counts as the home network
os.makedirs("shots-phone", exist_ok=True)


def adb(*a, check=True):
    return subprocess.run(["adb", *a], check=check, capture_output=True, timeout=90).stdout


def shell(cmd, check=True):
    return adb("shell", cmd, check=check).decode(errors="replace")


def nodes():
    shell("uiautomator dump /sdcard/ui.xml", check=False)
    raw = adb("exec-out", "cat", "/sdcard/ui.xml", check=False)
    try:
        return list(ET.fromstring(raw).iter("node"))
    except ET.ParseError:
        return []


def find(label, exact=False, field=False):
    for n in nodes():
        for t in (n.get("content-desc", ""),) if field else (n.get("text", ""), n.get("content-desc", "")):
            if t == label or (not exact and label in t):
                return n


def wait(label, seconds=40, exact=False, field=False):
    end = time.time() + seconds
    while time.time() < end:
        n = find(label, exact, field)
        if n is not None:
            return n
        time.sleep(0.7)
    shot("failed")
    print([(n.get("class"), n.get("text"), n.get("content-desc")) for n in nodes() if n.get("text") or n.get("content-desc")])
    print(shell("logcat -d -t 60 AndroidRuntime:E InputDispatcher:W *:S", check=False)[-6000:])
    sys.exit(f"never appeared: {label}")


def tap(label, exact=False, field=False):
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", wait(label, exact=exact, field=field).get("bounds")))
    shell(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}")
    time.sleep(0.6)


def answer(allow):
    """Presses a button in Android's own permission question."""
    end = time.time() + 40
    want = "permission_allow_button" if allow else "permission_deny"
    while time.time() < end:
        for n in nodes():
            if want in n.get("resource-id", ""):
                shot("permission")
                x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds")))
                shell(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}")
                time.sleep(1)
                return
        time.sleep(0.7)
    shot("failed")
    sys.exit("Android never asked about the home network")


def write(field, text):
    tap(field, exact=True, field=True)
    # In pieces, because a slow emulator drops keys that wait too long.
    for i in range(0, len(text), 6):
        shell("input text '" + text[i : i + 6].replace(" ", "%s") + "'")
        time.sleep(0.4)
    if "assword" not in field:
        wait(text, exact=True)


def bounds(n):
    return list(map(int, re.findall(r"\d+", n.get("bounds"))))


def scroll_to(label, field=False):
    """Scrolls down the page until all of it shows. Stays in the upper half, where no keyboard is."""
    for i in range(12):
        n = find(label, exact=True, field=field)
        if n is not None and bounds(n)[3] - bounds(n)[1] > 45:
            return
        # From different heights, because a drag that starts in a text field may be for the field.
        y = 1000 - 70 * (i % 4)
        shell(f"input swipe 540 {y} 540 {y - 500} 400")
        time.sleep(0.8)
    shot("failed")
    print([(t, bounds(n)) for n in nodes() for t in [n.get("text") or n.get("content-desc")] if t])
    sys.exit(f"could not scroll to: {label}")


def shot(name):
    with open(f"shots-phone/{name}.png", "wb") as f:
        f.write(adb("exec-out", "screencap", "-p"))


def call(path, body, token=""):
    r = urllib.request.Request(SERVER + path, json.dumps(body).encode(), {"Content-Type": "application/json", "Authorization": "Bearer " + token})
    return json.load(urllib.request.urlopen(r, timeout=10))


# A device from before the account has a name. It stays signed in when the app sets the account up.
checker = call("/api/login", {"password": PASSWORD, "device": "Checker"})["token"]


def server_has():
    recs = call("/api/sync", {"protocol": 1, "epoch": "", "cursor": 0, "changes": []}, checker)["records"]
    return {r["f"]["text"][0]: r["f"] for r in recs if r["type"] == "item"}


adb("install", "-r", sys.argv[1])
shell("settings put system screen_off_timeout 1800000", check=False)
shell("settings put secure show_ime_with_hard_keyboard 0", check=False)
shell(f"am start -W -n {APP}/dotbook.app.MainActivity")

# Without a server. Android's own backup has to bring the journal back after the app was removed.
tap("Use only this phone", exact=True)
if find("Use only this phone", exact=True) is not None:
    print("the first press did nothing, right after the start")
    tap("Use only this phone", exact=True)
write("New bullet", "Only on this phone")
tap("Note", exact=True)
wait("Only on this phone")
shot("alone")
TEST = "com.android.localtransport/.LocalTransport"  # keeps the backup on the phone


def backup(params):
    shell(f"settings put secure backup_local_transport_parameters {params}")
    time.sleep(2)
    return shell(f"bmgr backupnow {APP}")


shell("input keyevent 3")
shell("setprop log.tag.BackupXmlParserLogging VERBOSE")
shell("bmgr enable true")
assert "Selected transport" in shell(f"bmgr transport {TEST}")
# To a cloud that can't encrypt with the screen lock, nothing may go. This transport can't really do that, so what a cloud
# would get is tested as a move to another phone: backup.xml lists the same files for both.
done = backup("is_device_transfer=false")
assert f"Package {APP} with result: Transport rejected package" in done, done
done = backup("is_device_transfer=true")
if f"Package {APP} with result: Success" not in done:
    log = shell("logcat -d -v brief", check=False).splitlines()
    print("\n".join([x for x in log if re.search("backup|LocalTransport|PFTBT", x, re.I)][-150:]))
    sys.exit(done)
adb("uninstall", APP)
adb("install", sys.argv[1])
shell(f"am start -W -n {APP}/dotbook.app.MainActivity")
wait("Only on this phone")
shot("restored")
shell(f"pm clear {APP}")
shell(f"am start -W -n {APP}/dotbook.app.MainActivity")

write("Server address", HOST)
wait("Without https")
shot("signin")
shell("input keyevent 111")  # closes the keyboard
tap("Continue", exact=True)
if int(shell("getprop ro.build.version.sdk")) >= 37:
    # Say no first: the app has to explain itself, and ask again.
    answer(False)
    wait("Android is keeping Dotbook off your home network", 60)
    shot("blocked")
    tap("Continue", exact=True)
    answer(True)
wait("Set up your account", 60)
for field, text in (("Server password", PASSWORD), ("Username", USER), ("New password", MINE), ("New password again", MINE)):
    scroll_to(field, field=True)
    write(field, text)
    shell("input keyevent 111")
scroll_to("Set up the account")
shot("claim")
tap("Set up the account", exact=True)
wait("Synced", 60)

write("New bullet", "Order the paint")
tap("Task", exact=True)
wait("Order the paint")
write("New bullet", "Dentist in 3 months")
wait("Goes to Future log")
shot("capture")
tap("Task", exact=True)
wait("put on Future log")

# Shared from another app, over whatever is on screen.
shell("input keyevent 3")
shell(f"am start -W -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT SharedLink -n {APP}/dotbook.app.CaptureActivity")
wait("SharedLink")
shot("share")
tap("Note", exact=True)
time.sleep(4)
assert {"Order the paint", "Dentist", "SharedLink"} <= set(server_has()), server_has().keys()

# Out of reach of the server: write, close the app completely, open it again.
shell("cmd connectivity airplane-mode enable")
shell(f"am start -W -n {APP}/dotbook.app.MainActivity")
write("New bullet", "Written offline")
tap("Event", exact=True)
wait("Offline", 60)
shell("input keyevent 111")
shell(f"am force-stop {APP}")
assert "Written offline" not in server_has()
shell(f"am start -W -n {APP}/dotbook.app.MainActivity")
wait("Written offline")
time.sleep(2)
shot("offline")
shell("cmd connectivity airplane-mode disable")
wait("Synced", 120)
assert server_has()["Written offline"]["kind"][0] == "event"

for tab in ("Month", "Future", "Collections", "Review", "Today"):
    tap(tab, exact=True)
    time.sleep(1)
    shot(tab.lower())
# Finish a review while the keyboard is up. The notice has to end up right on the logging box.
shell("settings put secure show_ime_with_hard_keyboard 1")
tap("Review", exact=True)
tap("Week of")
scroll_to("What went well?", field=True)
write("What went well?", "Painted")
if find("New bullet", field=True) is not None:
    shot("failed")
    sys.exit("the logging box takes the room above the keyboard from the review")
scroll_to("Finish review")
lowest = max(bounds(n)[3] for n in nodes() if n.get("text"))
shot("review")
if lowest > 2000:
    sys.exit(f"the keyboard is not up, the page goes down to {lowest}")
tap("Finish review", exact=True)
end = time.time() + 7
where = None
while time.time() < end:
    now = nodes()
    notice = [bounds(n) for n in now if n.get("text") == "Review done"]
    box = [bounds(n) for n in now if n.get("content-desc") == "New bullet"]
    tabs = [bounds(n) for n in now if n.get("text") == "Collections"]
    if notice and box and tabs:
        where = notice[0], box[0], tabs[0]
        if 0 <= box[0][1] - notice[0][3] < 130 and tabs[0][1] - box[0][3] < 260:
            break
else:
    shot("failed")
    sys.exit(f"the notice is not on the logging box: {where}")
shot("reviewed")

crashes = shell("logcat -d -b crash", check=False)
assert APP not in crashes, crashes
print("The phone logged, shared, went offline, restarted and caught up.")
