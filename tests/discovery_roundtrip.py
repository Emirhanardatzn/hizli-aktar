import json
import os
import socket
import struct
import subprocess
import sys
import time
from pathlib import Path


def exchange(port, platform):
    hello = {"t": "hello", "id": "test-discovery-peer", "name": "Discovery Test Peer",
             "os": "windows" if platform == "android" else "android", "port": 47101}
    body = json.dumps(hello).encode()
    with socket.create_connection(("127.0.0.1", port), 3) as client:
        client.sendall(struct.pack(">I", len(body)) + body)
        with client.makefile("rb") as response:
            length, = struct.unpack(">I", response.read(4))
            assert 0 < length < 4096
            peer = json.loads(response.read(length))
    assert peer["t"] == "hello" and peer["os"] == platform and peer["port"] == 47101
    assert peer["id"] and peer["id"] != hello["id"]


platform = sys.argv[1]
for attempt in range(30):
    try:
        exchange(47111 if platform == "android" else 47101, platform)
        break
    except (OSError, struct.error):
        if attempt == 29:
            raise
        time.sleep(1)

if platform == "windows":
    settings = Path(os.environ["APPDATA"], "HizliAktar", "settings.json")
    for attempt in range(20):
        if "127.0.0.1" in json.loads(settings.read_text(encoding="utf-8-sig"))["LastIps"]:
            break
        time.sleep(0.25)
    else:
        raise AssertionError("Incoming hello did not register the peer")
else:
    subprocess.run(["adb", "shell", "uiautomator", "dump", "/sdcard/discovery.xml"], check=True)
    xml = subprocess.check_output(["adb", "shell", "cat", "/sdcard/discovery.xml"])
    assert b"Discovery Test Peer" in xml, "Peer missing from the Android device list"
print(platform, "responded to hello and registered the caller")
