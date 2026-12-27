"""
Download modern 2020-2026 smartphone PRNU datasets directly via CLI:
1. Samsung_images_dataset.zip (2.8 GB, ACM IH&MMSec '26, public Google Drive)
2. Zenodo 18136670 (Feb 2026, 8 smartphone zips ~3.35 GB, direct HTTPS)
3. unibuc-cs/PRNU (PRNU-Bench Sept 2025, 30 cameras x 50 1080p PNGs ~3.8 GB, HF CDN)
"""
import concurrent.futures
import http.cookiejar
import json
import os
import re
import time
import urllib.parse
import urllib.request

ROOT = os.path.dirname(os.path.abspath(__file__))
DL_DIR = os.path.join(ROOT, "downloads")
os.makedirs(DL_DIR, exist_ok=True)
UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36"


def download_stream(url: str, dst: str, label: str, opener=None, min_bytes: int = 100_000):
    if os.path.isfile(dst) and os.path.getsize(dst) >= min_bytes:
        print(f"  [SKIP] {label} already exists ({os.path.getsize(dst)/1e6:.1f} MB)", flush=True)
        return os.path.getsize(dst)
    tmp = dst + ".tmp"
    t0 = time.time()
    op = opener or urllib.request.build_opener()
    for attempt in range(4):
        try:
            req = urllib.request.Request(url, headers={"User-Agent": UA})
            with op.open(req, timeout=120) as r:
                total = int(r.headers.get("Content-Length") or 0)
                got = 0
                last_log = t0
                with open(tmp, "wb") as f:
                    while True:
                        chunk = r.read(4 * 1024 * 1024)
                        if not chunk:
                            break
                        f.write(chunk)
                        got += len(chunk)
                        now = time.time()
                        if now - last_log >= 20.0:
                            spd = got / 1e6 / max(0.1, now - t0)
                            pct = f"{100*got/total:.1f}%" if total else f"{got/1e6:.1f} MB"
                            print(f"  [{label}] {got/1e6:.1f}/{total/1e6:.1f} MB ({pct}) avg={spd:.2f} MB/s", flush=True)
                            last_log = now
                if total and got < total:
                    raise IOError(f"Short read {got} < {total}")
                if got < min_bytes:
                    raise IOError(f"Unexpectedly small file {got} B (possible HTML error page)")
            os.replace(tmp, dst)
            dt = max(0.1, time.time() - t0)
            print(f"  [DONE] {label}: {got/1e6:.1f} MB in {dt:.0f}s ({got/1e6/dt:.2f} MB/s)", flush=True)
            return got
        except Exception as e:
            if os.path.exists(tmp):
                try:
                    os.remove(tmp)
                except OSError:
                    pass
            print(f"  [RETRY {attempt+1}/4] {label}: {e}", flush=True)
            time.sleep(3.0 * (attempt + 1))
    raise RuntimeError(f"Failed to download {label}")


def download_gdrive(file_id: str, dst: str, label: str):
    if os.path.isfile(dst) and os.path.getsize(dst) > 100_000_000:
        print(f"  [SKIP] {label} already exists ({os.path.getsize(dst)/1e6:.1f} MB)", flush=True)
        return
    cj = http.cookiejar.CookieJar()
    op = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(cj))
    init_url = f"https://drive.usercontent.google.com/download?id={file_id}&export=download"
    req = urllib.request.Request(init_url, headers={"User-Agent": UA})
    html = op.open(req, timeout=30).read().decode("utf-8", "replace")
    fields = dict(re.findall(r'name="(id|export|confirm|uuid)"\s+value="([^"]+)"', html))
    if "uuid" in fields or "confirm" in fields:
        dl_url = "https://drive.usercontent.google.com/download?" + urllib.parse.urlencode(fields)
    else:
        dl_url = f"https://drive.usercontent.google.com/download?id={file_id}&export=download&confirm=t"
    print(f"  Resolved Drive URL fields: {list(fields.keys())}", flush=True)
    download_stream(dl_url, dst, label, opener=op, min_bytes=500_000_000)


def download_zenodo_2026():
    zdir = os.path.join(DL_DIR, "zenodo_2026")
    os.makedirs(zdir, exist_ok=True)
    # Devices 001..007 + 009 are smartphones (008 is Sony NEX-7 mirrorless camera)
    devs = [1, 2, 3, 4, 5, 6, 7, 9]
    def one(di):
        fname = f"device_{di:03d}.zip"
        url = f"https://zenodo.org/api/records/18136670/files/{fname}/content"
        return download_stream(url, os.path.join(zdir, fname), f"zenodo_{fname}", min_bytes=50_000_000)
    with concurrent.futures.ThreadPoolExecutor(max_workers=3) as ex:
        list(ex.map(one, devs))


def download_prnu_bench_subset():
    pdir = os.path.join(DL_DIR, "prnu_bench")
    os.makedirs(pdir, exist_ok=True)
    # Fetch available camera directory names cleanly
    req = urllib.request.Request("https://huggingface.co/api/datasets/unibuc-cs/PRNU/tree/main", headers={"User-Agent": UA})
    items = json.loads(urllib.request.urlopen(req, timeout=20).read().decode("utf-8"))
    cams = sorted([x["path"] for x in items if x["path"].startswith("camera_")], key=lambda s: int(s.split("_")[1]))
    # Pick 30 evenly spaced cameras across the full roster (covers phones + modern sensors!)
    step = len(cams) / 30.0
    chosen = [cams[int(i * step)] for i in range(30)]
    print(f"PRNU-Bench: fetching {len(chosen)} cameras x (30 view_1 + 20 view_2) = {len(chosen)*50} PNGs", flush=True)
    jobs = []
    for c in chosen:
        for view, n_imgs in (("view_1", 30), ("view_2", 20)):
            vdir = os.path.join(pdir, c, view)
            os.makedirs(vdir, exist_ok=True)
            for idx in range(n_imgs):
                fn = f"capture_{idx:06d}.png"
                dst = os.path.join(vdir, fn)
                if not (os.path.isfile(dst) and os.path.getsize(dst) > 200_000):
                    url = f"https://huggingface.co/datasets/unibuc-cs/PRNU/resolve/main/{c}/{view}/{fn}"
                    jobs.append((url, dst))
    print(f"  Total PNGs to download: {len(jobs)}", flush=True)
    done = 0
    t0 = time.time()
    total_b = 0
    def fetch_one(pair):
        u, dst = pair
        tmp = dst + ".tmp"
        for attempt in range(4):
            try:
                rq = urllib.request.Request(u, headers={"User-Agent": UA})
                with urllib.request.urlopen(rq, timeout=45) as r:
                    raw = r.read()
                if len(raw) < 100_000:
                    raise IOError(f"Short PNG {len(raw)}")
                with open(tmp, "wb") as f:
                    f.write(raw)
                os.replace(tmp, dst)
                return len(raw)
            except Exception:
                if os.path.exists(tmp):
                    try:
                        os.remove(tmp)
                    except OSError:
                        pass
                if attempt == 3:
                    return 0
                time.sleep(1.5 * (attempt + 1))
        return 0
    with concurrent.futures.ThreadPoolExecutor(max_workers=8) as ex:
        for sz in ex.map(fetch_one, jobs):
            total_b += sz
            done += 1
            if done % 150 == 0 or done == len(jobs):
                dt = max(0.1, time.time() - t0)
                print(f"  [PRNU-Bench] {done}/{len(jobs)} fetched={total_b/1e9:.2f} GB avg={total_b/1e6/dt:.2f} MB/s", flush=True)


def main():
    print("=== 1. Samsung NUAs 2026 (ACM IH&MMSec '26, Google Drive, 2.8 GB) ===", flush=True)
    try:
        download_gdrive("1RSNFRcLuH4kt2DVFniTvl_HfPZnTbrOl", os.path.join(DL_DIR, "Samsung_images_dataset.zip"), "samsung_2026")
    except Exception as e:
        print(f"  WARNING Samsung Drive failed: {e}", flush=True)

    print("\n=== 2. Zenodo 18136670 (Feb 2026, 8 smartphone zips ~3.35 GB) ===", flush=True)
    try:
        download_zenodo_2026()
    except Exception as e:
        print(f"  WARNING Zenodo failed: {e}", flush=True)

    print("\n=== 3. unibuc-cs/PRNU (PRNU-Bench Sept 2025, 30 cameras ~3.8 GB) ===", flush=True)
    download_prnu_bench_subset()
    print("\nALL MODERN DOWNLOADS COMPLETE!", flush=True)


if __name__ == "__main__":
    main()
