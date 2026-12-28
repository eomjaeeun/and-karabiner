"""Turns compiler errors and failed tests from a Gradle run into annotations, readable without opening the log."""
import glob
import re
import sys
import xml.etree.ElementTree as ET

messages = []
for path in glob.glob("*/build/test-results/**/*.xml", recursive=True):
    for case in ET.parse(path).getroot().iter("testcase"):
        for failure in case.iter("failure"):
            messages.append(f"{case.get('classname')}.{case.get('name')}: {(failure.get('message') or '')[:1500]}")
log = open(sys.argv[1], encoding="utf-8", errors="replace").read().splitlines()
messages += [line for line in log if re.match(r"e: |ERROR:|error:", line)]
if not messages:
    start = next((i for i, line in enumerate(log) if "went wrong" in line), max(0, len(log) - 30))
    messages = ["\n".join(log[start:start + 25])]
# GitHub shows at most ten annotations per step, so group them.
size = max(1, -(-len(messages) // 9))
for i in range(0, len(messages), size):
    text = "\n".join(messages[i:i + size]).replace("%", "%25").replace("\r", "").replace("\n", "%0A")
    print(f"::error::{text}")
