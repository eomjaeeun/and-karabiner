#!/usr/bin/env python3
"""End-to-end test: types on a virtual USB keyboard and checks what another app's text field receives.

Needs a running emulator (or device) with the debug APK installed, adb on PATH and Python 3. The keyboard is created
with Android's own `uinput` shell command, so to the system it is an external USB keyboard like any other.
"""
import base64
import json
import os
import re
import subprocess
import sys
import tempfile
import time
import traceback

PKG = "dev.andkarabiner.app"
SERVICE = f"{PKG}/{PKG}.RemapService"
SCAN = dict(esc=1, tab=15, caps=58, shift=42, a=30, b=48, c=46, h=35, i=23, j=36, k=37, l=38, cmd=125, m=50, n=49, v=47, z=44, x=45, q=16)


def annotate(level, title, text):
    text = text.replace("%", "%25").replace("\r", "").replace("\n", "%0A")
    print(f"::{level} title={title}::{text}", flush=True)


def report_crash(kind, value, tb):
    traceback.print_exception(kind, value, tb)
    annotate("error", "e2e crashed", "".join(traceback.format_exception(kind, value, tb))[-3000:])


sys.excepthook = report_crash


def adb(*args, check=True):
    r = subprocess.run(["adb", "shell", *args], capture_output=True, text=True)
    if check and r.returncode:
        raise RuntimeError(f"adb shell {' '.join(args)}: {r.stdout}{r.stderr}")
    return r.stdout.strip()


class Keyboard:
    def __init__(self, name, bus, product):
        self.errors = tempfile.TemporaryFile("w+")
        self.proc = subprocess.Popen(["adb", "shell", "uinput", "-"], stdin=subprocess.PIPE,
                                     stdout=self.errors, stderr=self.errors, text=True)
        # UI_SET_EVBIT = 100 (EV_KEY = 1), UI_SET_KEYBIT = 101
        self.send(command="register", name=name, vid=0x1234, pid=product, bus=bus,
                  configuration=[{"type": 100, "data": [1]}, {"type": 101, "data": list(range(1, 128))}])
        for _ in range(20):
            time.sleep(0.5)
            if name in adb("dumpsys", "input"):
                break
        else:
            self.errors.seek(0)
            raise RuntimeError(f"keyboard {name} did not appear; uinput exit={self.proc.poll()} output={self.errors.read()[-1500:]}")
        time.sleep(1.5)

    def send(self, **command):
        self.proc.stdin.write(json.dumps({"id": 1, **command}) + "\n")
        self.proc.stdin.flush()

    def play(self, script):
        """`+x` presses, `-x` releases, `x` taps, a number waits that many milliseconds."""
        self.send(command="updateTimeBase") if API >= 35 else None
        for word in script.split():
            if word.isdigit():
                time.sleep(int(word) / 1000)
                continue
            steps = [(word[1:], 1)] if word[0] == "+" else [(word[1:], 0)] if word[0] == "-" else [(word, 1), (word, 0)]
            for key, value in steps:
                self.send(command="inject", events=[1, SCAN[key], value, 0, 0, 0])
                time.sleep(0.04)

    def close(self):
        self.proc.stdin.close()
        self.proc.wait(10)


def start_echo(*extras):
    subprocess.run(["adb", "logcat", "-c"])
    adb("am", "start", "-W", "-f", "0x10008000", "-n", f"{PKG}/.EchoActivity", *extras)
    for _ in range(40):
        time.sleep(0.5)
        if "ready" in echo():
            time.sleep(1.5)
            subprocess.run(["adb", "logcat", "-c"])
            return
    raise RuntimeError("EchoActivity did not get focus: " + adb("dumpsys window | grep mCurrentFocus", check=False)
                       + subprocess.run(["adb", "logcat", "-d", "-t", "30", "*:E"], capture_output=True, text=True).stdout[-2000:])


def echo():
    out = subprocess.run(["adb", "logcat", "-d", "-v", "raw", "-s", "Echo:I"], capture_output=True, text=True).stdout
    return [line for line in out.splitlines() if line and not line.startswith("---------")]


failures = []
total = 0


def case(name, keyboard, script, check):
    global total
    total += 1
    start_echo()
    keyboard.play(script)
    problem = "first look"
    started = time.time()
    while True:
        # Look again after a success too: an unwanted event may arrive late.
        time.sleep(1)
        lines = echo()
        keys = [l[4:] for l in lines if l.startswith("key ")]
        texts = [l[6:-1] for l in lines if l.startswith("text ")]
        previous, problem = problem, check(keys, texts[-1] if texts else "")
        waited = time.time() - started
        if waited > 10 or (not problem and not previous):
            break
    if not problem and waited > 4:
        annotate("warning", f"e2e API {API} - {name}", f"passed, but events took up to {waited - 1:.0f} s to arrive")
    print(("FAIL " if problem else "ok   ") + name)
    if problem:
        failures.append(name)
        system = subprocess.run("adb logcat -d | grep -iE 'clipboard|AndroidRuntime' | tail -12", shell=True, capture_output=True, text=True).stdout
        annotate("error", f"e2e API {API} - {name}", f"{problem} | keys={keys} text={texts}\n{system}")


def exact(*expected):
    return lambda keys, text: None if keys == list(expected) else f"expected keys {list(expected)}"


def text_is(expected):
    return lambda keys, text: None if text == expected else f"expected text {expected!r}"


def both(*checks):
    return lambda keys, text: next((p for p in (c(keys, text) for c in checks) if p), None)


def tapped(key, mods=""):
    return [f"{key} down [{mods}]", f"{key} up [{mods}]"]


def lacks(*names):
    return lambda keys, text: next((f"{n} must not reach the app" for n in names if any(k.startswith(n + " ") for k in keys)), None)


def has(*expected):
    return lambda keys, text: next((f"missing {e!r}" for e in expected if e not in keys), None)


def repeats(key):
    def check(keys, text):
        count = sum(k.startswith(f"{key} repeat") for k in keys)
        ends = keys and keys[0].startswith(f"{key} down") and keys[-1].startswith(f"{key} up")
        return None if 5 <= count <= 25 and ends else f"expected {key} to repeat, got {count}"
    return check


API = int(adb("getprop", "ro.build.version.sdk"))
ime = adb("settings", "get", "secure", "default_input_method")
adb("input", "keyevent", "KEYCODE_WAKEUP", check=False)
adb("wm", "dismiss-keyguard", check=False)


def service_bound():
    state = adb("dumpsys", "accessibility")
    bound = state.partition("Bound services:")[2].partition("Enabled services:")[0]
    return "karabiner" in bound


for attempt in range(30):
    if attempt % 10 == 0:
        # A freshly booted system may still be starting, so ask again if nothing happens.
        adb("settings", "put", "secure", "enabled_accessibility_services", SERVICE)
        adb("settings", "put", "secure", "accessibility_enabled", "1")
    time.sleep(2)
    if service_bound():
        break
else:
    state = adb("dumpsys accessibility | grep -iE 'services|enabled|karabiner' | cut -c1-300 | head -20")
    log = subprocess.run("adb logcat -d | grep -iE 'karabiner|AccessibilityManagerS|AccessibilityUserS' | tail -20",
                         shell=True, capture_output=True, text=True).stdout
    raise RuntimeError("the accessibility service did not start\n"
                       + adb("settings", "get", "secure", "enabled_accessibility_services") + "\n" + state + "\n" + log)
time.sleep(2)

usb = Keyboard("e2e usb keyboard", "usb", 1)
case("nothing is remapped without rules", usb, "+tab j -tab", both(has(*tapped("TAB")), lacks("DPAD_LEFT")))
with open(os.path.join(os.path.dirname(__file__), "..", "examples", "tab-caps.json"), "rb") as example:
    start_echo("--es", "profile", base64.b64encode(example.read()).decode())
case("plain typing", usb, "a b c", text_is("abc"))
case("tab alone", usb, "tab", exact(*tapped("TAB")))
case("tab layer arrows", usb, "a b +tab j l i k -tab",
     both(has(*tapped("DPAD_LEFT"), *tapped("DPAD_RIGHT"), *tapped("DPAD_UP"), *tapped("DPAD_DOWN")), lacks("TAB", "I", "J", "K", "L"), text_is("ab")))
case("tab layer backspace", usb, "a b c 300 +tab n -tab", both(has(*tapped("DEL")), lacks("TAB", "N"), text_is("ab")))
case("tab layer forward delete", usb, "a b c 300 +tab j j m -tab", both(has(*tapped("FORWARD_DEL")), text_is("ac")))
case("arrow repeat", usb, "+tab +j 1000 -j -tab", repeats("DPAD_LEFT"))
case("caps alone", usb, "caps", exact(*tapped("ESCAPE")))
case("no stray capitals after caps", usb, "caps a", text_is("a"))
usb.play("caps")
case("caps + a, c, v copies and pastes", usb, "a b 300 +caps a c -caps 300 +tab l -tab 300 +caps v -caps 500", text_is("abab"))
case("caps + shift + z", usb, "+caps +shift z -shift -caps", has(*tapped("Z", "ctrl+shift")))
case("fast typing", usb, "a b c a b c a b c a b c a b c", text_is("abc" * 5))

usb.close()
time.sleep(2)
usb = Keyboard("e2e usb keyboard", "usb", 1)
case("after reconnecting", usb, "tab +tab j -tab", exact(*tapped("TAB"), *tapped("DPAD_LEFT")))
usb.close()

if API >= 36:
    internal = Keyboard("e2e internal keyboard", "host", 2)
    case("built-in keyboard is not remapped", internal, "a b +tab -tab caps caps",
         both(lacks("DPAD_LEFT", "ESCAPE"), has(*tapped("TAB"))))
    internal.close()

# ---- Direct mode: keyboards read by a process with adb's permissions, without the accessibility service ----

OURS = "&karabiner e2e usb keyboard"


def wait_for_echo(prefix, seconds):
    for _ in range(seconds * 2):
        time.sleep(0.5)
        line = next((l for l in echo() if l.startswith(prefix)), None)
        if line:
            return line[len(prefix):].strip()
    return None


def server_log():
    return adb("cat", f"/data/local/tmp/andkarabiner-{PKG}.log", check=False)


def wait_for_takeover():
    for _ in range(20):
        time.sleep(0.5)
        if OURS in adb("dumpsys", "input"):
            time.sleep(3)
            return
    raise RuntimeError("no virtual keyboard: " + server_log())


adb("settings", "delete", "secure", "enabled_accessibility_services")
time.sleep(2)
if service_bound():
    raise RuntimeError("the accessibility service is still running")

usb = Keyboard("e2e usb keyboard", "usb", 1)
subprocess.run(["adb", "logcat", "-c"])
adb("am", "start", "-W", "-f", "0x10008000", "-n", f"{PKG}/.EchoActivity", "--es", "direct", "prepare")
command = wait_for_echo("command", 15)
adb(command)
subprocess.run(["adb", "logcat", "-c"])
adb("am", "start", "-W", "-f", "0x10008000", "-n", f"{PKG}/.EchoActivity", "--es", "direct", "connect")
state = wait_for_echo("direct", 30)
if not state or not state.startswith("ON"):
    raise RuntimeError(f"direct mode did not start: {state}\n{server_log()}")
wait_for_takeover()
case("direct: plain typing", usb, "a b c", text_is("abc"))
case("direct: tab alone", usb, "tab", exact(*tapped("TAB")))
case("direct: tab layer", usb, "a b +tab j l i k -tab",
     both(has(*tapped("DPAD_LEFT"), *tapped("DPAD_RIGHT"), *tapped("DPAD_UP"), *tapped("DPAD_DOWN")), lacks("TAB", "I", "J", "K", "L"), text_is("ab")))
case("direct: order of letters and arrows", usb, "a b +tab j -tab c", text_is("acb"))
case("direct: arrow repeat", usb, "+tab +j 1000 -j -tab", repeats("DPAD_LEFT"))
# Here Escape goes through the keyboard app like on any real keyboard, and Gboard on Android 13 may keep the press to
# itself. So first see what becomes of the real key; the release always arrives.
seen = []
case("direct: real escape key", usb, "esc a", lambda keys, text: seen.append(keys) or text_is("a")(keys, text))
annotate("notice", f"e2e API {API} - real escape key", str(seen[-1]))
case("direct: caps alone", usb, "caps a",
     lambda keys, text: seen.append(keys) or both(has("ESCAPE up []"), lacks("CAPS_LOCK"), text_is("a"))(keys, text))
annotate("notice", f"e2e API {API} - caps alone", str(seen[-1]))
case("direct: caps + a, c, v copies and pastes", usb, "a b 300 +caps a c -caps 300 +tab l -tab 300 +caps v -caps 500", text_is("abab"))
case("direct: fast typing", usb, "a b c a b c a b c a b c a b c", text_is("abc" * 5))
rule = {"rules": [{"description": "cmd", "manipulators": [{
    "type": "basic", "from": {"key_code": "left_command", "modifiers": {"optional": ["any"]}}, "to": [{"key_code": "left_control"}]}]}]}
start_echo("--es", "profile", base64.b64encode(json.dumps(rule).encode()).decode())
time.sleep(1)
case("direct: changed rules, cmd + a, c, v", usb, "a b 300 +cmd a c v v -cmd 500", text_is("abab"))
usb.close()
time.sleep(3)
usb = Keyboard("e2e usb keyboard", "usb", 1)
wait_for_takeover()
case("direct: after reconnecting", usb, "a b 300 +cmd a c v v -cmd 500", text_is("abab"))
adb("pkill", "-9", "-f", "^andkarabiner-", check=False)
time.sleep(3)
case("direct: keyboard works after the server died", usb, "a b tab", both(has(*tapped("TAB")), text_is("ab")))
usb.close()


def screen(package=PKG):
    """Text on screen and where it is. Reading it restarts the accessibility service, so this comes after the key tests."""
    for _ in range(10):
        time.sleep(1)
        adb("uiautomator", "dump", "/sdcard/ui.xml", check=False)
        xml = adb("cat", "/sdcard/ui.xml", check=False)
        if f'package="{package}"' in xml:
            break
    found = re.findall(r'text="([^"]+)".*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
    return {text: ((int(a) + int(c)) // 2, (int(b) + int(d)) // 2) for text, a, b, c, d in found}


def tap(shown, *labels):
    label = next((l for l in labels if l in shown), None)
    if label is None:
        raise RuntimeError(f"none of {labels} on screen: {list(shown)}")
    adb("input", "tap", *map(str, shown[label]))


total += 1
adb("am", "start", "-W", "-f", "0x10008000", "-n", f"{PKG}/.MainActivity")
for number, title in enumerate(["Connect your keyboard", "Turn on &amp;karabiner", "Add your rules", "Set up Caps Lock (optional)", "Try it"], 1):
    shown = screen()
    if f"Step {number} of 5" not in shown or title not in shown:
        failures.append("setup")
        annotate("error", f"e2e API {API} - setup", f"step {number} ({title}) not shown: {list(shown)}")
        break
    tap(shown, "Next", "Skip for now", "Finish")
else:
    shown = screen()
    if "Keyboards" not in shown:
        failures.append("setup")
        annotate("error", f"e2e API {API} - setup", f"main screen not shown after setup: {list(shown)}")


def pair():
    """The whole way a user takes, except that the code goes to a test receiver and not into the notification."""
    subprocess.run(["adb", "logcat", "-c"])
    adb("settings", "put", "global", "development_settings_enabled", "1")
    adb("settings", "put", "global", "adb_wifi_enabled", "1")
    shown = screen("com.android.systemui")
    if "Allow" in shown:
        tap(shown, "Allow")
    time.sleep(2)
    settings = "com.android.settings"
    width, height = map(int, re.findall(r"(\d+)x(\d+)", adb("wm", "size"))[-1])

    def scroll_to(label):
        shown = {}
        for _ in range(25):
            shown = screen(settings)
            if label in shown:
                # It may still be moving.
                time.sleep(1)
                return screen(settings)
            adb("input", "swipe", *map(str, (width // 2, height * 4 // 5, width // 2, height // 4, 400)))
        raise RuntimeError(f"no {label!r} on screen: {list(shown)}, focus: " + adb("dumpsys window | grep mCurrentFocus", check=False))

    if "DISABLED" in adb("am", "start", "-W", "-a", "android.settings.APPLICATION_DEVELOPMENT_SETTINGS", check=False).upper():
        # As on a real phone: tap the build number seven times.
        adb("am", "start", "-W", "-a", "android.settings.DEVICE_INFO_SETTINGS")
        x, y = scroll_to("Build number")["Build number"]
        for _ in range(8):
            adb("input", "tap", str(x), str(y))
        time.sleep(2)
    started = ""
    for _ in range(3):
        started = adb("am", "start", "-W", "-a", "android.settings.APPLICATION_DEVELOPMENT_SETTINGS",
                      "--es", ":settings:fragment_args_key", "toggle_adb_wireless", check=False)
        time.sleep(3)
        if settings in adb("dumpsys window | grep mCurrentFocus", check=False):
            break
    else:
        raise RuntimeError("settings did not open: " + started + adb("dumpsys window | grep mCurrentFocus", check=False))
    tap(scroll_to("Wireless debugging"), "Wireless debugging")
    time.sleep(2)
    tap(scroll_to("Pair device with pairing code"), "Pair device with pairing code")
    time.sleep(3)
    shown = screen(settings)
    code = next((t for t in shown if re.fullmatch(r"\d{6}", t)), None)
    if code is None:
        return f"no code on screen: {list(shown)}, adb_wifi_enabled={adb('settings', 'get', 'global', 'adb_wifi_enabled')}"
    adb("am", "broadcast", "-n", f"{PKG}/.PairTestReceiver", "--es", "code", code)
    state = wait_for_echo("paired", 60)
    if state and state.startswith("ON"):
        return None
    log = subprocess.run("adb logcat -d | grep -iE 'Direct|adbd|AdbDebugging|conscrypt' | tail -25", shell=True, capture_output=True, text=True).stdout
    return f"{state}\nscreen: {list(shown)}\n{log}\n{server_log()}"


total += 1
try:
    problem = pair()
except Exception as e:
    problem = f"{type(e).__name__}: {e}"
print(("FAIL " if problem else "ok   ") + "pairing with wireless debugging")
if problem:
    failures.append("pairing")
    annotate("error", f"e2e API {API} - pairing with wireless debugging", problem)

if adb("settings", "get", "secure", "default_input_method") != ime:
    failures.append("input method changed")
    print("::error::The selected keyboard app was changed")
annotate("notice", f"e2e API {API}", f"{len(failures)} of {total} failed; keyboard app in use: {ime}")
sys.exit(1 if failures else 0)
