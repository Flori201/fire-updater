#!/usr/bin/env python3
"""FernKern gegen ein Test-Tor (~/claude/dial/pi/tor.py) prüfen. Aufruf: test/fern.py"""
import os, subprocess, sys, tempfile, time
from pathlib import Path

hier = Path(__file__).resolve().parent.parent
tor = Path.home() / "claude/dial/pi/tor.py"
tmp = tempfile.mkdtemp()
env = os.environ | {"DIAL_TOR": tmp, "TOR_ADRESSE": "127.0.0.1", "TOR_PORT": "17501", "DIAL_UPDATES": tmp,
                    "DIAL_MELDUNGEN": f"{tmp}/m.log", "STICK_PORT": "17755", "FERN_PORT": "17756",
                    "STICK_GEDULD": "3", "AGENT_DOSE": f"{tmp}/dose"}
subprocess.run(["javac", "-d", tmp, hier / "fern/FernKern.java", hier / "test/FernTest.java"], check=True)
subprocess.run([sys.executable, tor, "kopplung", "127.0.0.1"], check=True, env=env, capture_output=True)
code = subprocess.run([sys.executable, tor, "fern-code"], check=True, env=env, capture_output=True,
                      text=True).stdout.split("Code: ")[1].split()[0].replace("-", "")
Path(tmp, "fern_vpn").write_text("vpn PRIV PUB PSK 10.66.0.3 51822\n")
p = subprocess.Popen([sys.executable, tor], env=env, stdout=subprocess.DEVNULL)
try:
    time.sleep(1.5)
    sys.exit(subprocess.run(["java", "-cp", tmp, "FernTest", "17501", "17756", code], timeout=90).returncode)
finally:
    p.terminate()
