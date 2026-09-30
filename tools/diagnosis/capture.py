#!/usr/bin/env python3
"""Bounded read-only LibrePods capture. Does not install, clear logcat or change phone settings."""
from pathlib import Path
import argparse, datetime, hashlib, json, os, re, subprocess, threading, time

PACKAGE = "me.kavishdevar.librepods"

def now():
    return datetime.datetime.now(datetime.timezone.utc).isoformat()

def private_write(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(data if isinstance(data, bytes) else data.encode())
    path.chmod(0o600)

class Capture:
    def __init__(self, serial, root, max_mib):
        self.adb = ["adb", "-s", serial]
        self.root = root
        self.maximum = max_mib * 1024 * 1024
        self.errors = []
    def run(self, args, timeout=30):
        try:
            r = subprocess.run(self.adb + args, capture_output=True, timeout=timeout)
            return r.returncode, r.stdout, r.stderr
        except subprocess.TimeoutExpired:
            return 124, b"", b"timeout"
    def save(self, name, args, timeout=30):
        rc, out, err = self.run(args, timeout)
        private_write(self.root / name, out[:4 * 1024 * 1024])
        if rc or err:
            self.errors.append({"target":name,"exit":rc,"stderr":err.decode(errors="replace")[:300]})
        return rc, out
    def verify(self):
        rc, state, _ = self.run(["get-state"])
        if rc or state.strip() != b"device":
            raise RuntimeError("Selected ADB serial is not connected/authorized")
        rc, model, _ = self.run(["shell", "getprop ro.product.model"])
        if rc or model.strip() != b"CPH2747":
            raise RuntimeError("Refusing unexpected model: diagnostic kit is for CPH2747")
    def snapshot(self, label):
        self.save(label+"-clock.txt", ["shell", "date +%s; dd if=/proc/uptime status=none; id"])
        for service in ["bluetooth_manager", "audio", "telecom"]:
            self.save(label+"-"+service+".txt", ["shell", "dumpsys " + service], 45)
        self.save(label+"-package.txt", ["shell", "dumpsys package " + PACKAGE])
        self.save(label+"-capture-settings.txt", ["shell",
            "settings get global bluetooth_btsnoop_log_mode; getprop persist.bluetooth.btsnooplogmode; "
            "getprop persist.bluetooth.btsnoopenable"])
    def manifest(self, metadata):
        metadata["errors"] = self.errors
        private_write(self.root/"capture-metadata.json", json.dumps(metadata, indent=2)+"\n")
        rows = []
        for path in sorted(self.root.rglob("*")):
            if path.is_file() and path.name != "sha256-manifest.json":
                path.chmod(0o600)
                rows.append({"file":str(path.relative_to(self.root)),"bytes":path.stat().st_size,
                    "sha256":hashlib.file_digest(path.open("rb"), "sha256").hexdigest()})
        private_write(self.root/"sha256-manifest.json", json.dumps(rows, indent=2)+"\n")
    def capture(self, seconds, interval):
        self.root.mkdir(mode=0o700, parents=True, exist_ok=False)
        self.verify()
        metadata={"serial":self.adb[-1],"started_at":now(),"seconds_requested":seconds,
            "max_log_bytes":self.maximum,"read_only":True,"logcat_clear":False,
            "note":"Private raw logs may contain device identifiers, call details and AACP keys."}
        self.snapshot("start")
        stop = threading.Event()
        result = {"bytes":0,"ended":"duration"}
        stderr = (self.root/"logcat-stderr.txt").open("wb")
        proc = subprocess.Popen(self.adb+["logcat","-b","all","-v","epoch","-T","1"],
            stdout=subprocess.PIPE, stderr=stderr)
        def drain():
            with (self.root/"logcat.txt").open("wb") as target:
                while not stop.is_set():
                    chunk = os.read(proc.stdout.fileno(), 65536)
                    if not chunk:
                        if not stop.is_set():
                            result["ended"] = "logcat-eof"
                            stop.set()
                        break
                    available = self.maximum-result["bytes"]
                    target.write(chunk[:available])
                    result["bytes"] += min(len(chunk), available)
                    if len(chunk) >= available:
                        result["ended"] = "log-byte-limit"
                        stop.set()
                        break
        thread=threading.Thread(target=drain, daemon=True)
        thread.start()
        began=time.monotonic()
        next_snapshot=began+interval
        try:
            while time.monotonic()-began < seconds and not stop.is_set():
                if time.monotonic() >= next_snapshot:
                    elapsed=int(time.monotonic()-began)
                    self.save("timeline/audio-%04d.txt" % elapsed,["shell","dumpsys audio"],15)
                    next_snapshot=time.monotonic()+interval
                stop.wait(0.25)
        except KeyboardInterrupt:
            result["ended"]="user-interrupt"
        finally:
            stop.set()
            if proc.poll() is None:
                proc.terminate()
                try: proc.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    proc.kill(); proc.wait(timeout=5)
            thread.join(timeout=5)
            stderr.close()
            self.snapshot("end")
            metadata.update(result, finished_at=now(), logcat_exit=proc.returncode,
                active_seconds=round(time.monotonic()-began,3))
            self.manifest(metadata)
        print(json.dumps({"capture":str(self.root),"bytes":result["bytes"],"ended":result["ended"],
            "snapshot_errors":len(self.errors)}, indent=2))
        return 0 if result["bytes"] and result["ended"] != "logcat-eof" else 1

def main():
    os.umask(0o077)
    p=argparse.ArgumentParser(description=__doc__)
    sub=p.add_subparsers(dest="command", required=True)
    c=sub.add_parser("capture")
    c.add_argument("--serial", required=True)
    c.add_argument("--out", required=True, type=Path)
    c.add_argument("--seconds", type=int, default=300)
    c.add_argument("--interval", type=int, default=15)
    c.add_argument("--max-mib", type=int, default=64)
    m=sub.add_parser("mark")
    m.add_argument("--out", required=True, type=Path)
    m.add_argument("label")
    args=p.parse_args()
    if args.command == "mark":
        if not args.out.is_dir(): p.error("Capture directory does not exist")
        if not re.fullmatch(r"[A-Za-z0-9 _.:+-]{1,100}",args.label): p.error("Use a short non-private label")
        path=args.out/"markers.jsonl"
        with path.open("a") as f: f.write(json.dumps({"at":now(),"label":args.label})+"\n")
        path.chmod(0o600)
        print("Marker recorded on workstation only")
        return 0
    if not (1 <= args.seconds <= 900 and 1 <= args.interval <= 120 and 1 <= args.max_mib <= 128):
        p.error("seconds 1..900; interval 1..120; max-mib 1..128")
    if not re.fullmatch(r"[A-Za-z0-9.:_-]+", args.serial): p.error("Invalid serial")
    return Capture(args.serial,args.out,args.max_mib).capture(args.seconds,args.interval)

if __name__ == "__main__":
    raise SystemExit(main())
