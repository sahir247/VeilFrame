# PureStatus (`com.damtechdesigns.purepixel` 2026.25) vs VeilFrame — REA Comparison

**Target artifact:** Pulled directly from connected physical ARM64 device (`CPH2767`, `3C161H0023500000`, Android 17 / API 37):
- `base.apk` (`40,995,784 B`, SHA-256 `5ac132e98a4d5e2c2394b7c3c640520f3f4f8e9cf04611c66bae9f7f1b38ed40`)
- `split_config.arm64_v8a.apk` (`36,959,546 B` — bundles `libffmpegkit.so`, `libavcodec.so`, `libavfilter.so`, `libavformat.so`, `libavutil.so`, `libswresample.so`, `libswscale.so`, `libpairipcore.so`)
- `versionName = 2026.25`, `versionCode = 155`, `minSdk = 32`, `targetSdk = 37`, `installerPackageName = com.android.vending`
- **Engine:** REA `jadx-headless-mcp` `0.7.1` (`ev_4e26b31e76e93752ade84b868e2b31646edbc41c5f5f0505fb81400207587a31`, `ev_d6ae9f3175add1c3b66d20d8bc8029c65929c36e8c0b35cc1fcbebcddc7ae88c`, `ev_02508faca2c628e33da3e6e87e92d18c985400b4474699544cbd9ada55ab28c6`, `ev_e82c4c935c165318ac185d3074f667afb1af556994424488a0690ee9dcb57f78`, `ev_523d0230aa06acfa44038f07306ccb551f3c1e89576c83524db9a1bcddaa752c`, `ev_768f913c4d77d05ac2332964723d4f25b356138a363e37de6fac0b39c5911aa2`).

## 1. Root cause: Why PureStatus videos avoid WhatsApp compression while local Gallery exports do not

**Observed (shipped artifact, static decompilation):**
1. PureStatus does **not** rely solely on saving an MP4 to the Android Gallery for the user to upload to Status.
2. After local FFmpeg encoding, `BackgroundCompressService.d()` and `BackgroundCompressService.l()` invoke Firebase Cloud Functions named **`deliverVideo` / `deliverVideos`** (passing `{backend, key/keys, number, waNumber, caption, isPremium, deviceKey, appUserId}`) and **`sendVideo` / `sendVideos`** (passing `{filename/filenames, number, waNumber, ...}`).
3. `ActivateWhatsAppView`, `CompressJob` (`whatsapp`, `senderNumber`, `STATUS_DELIVERED`), and `resources.arsc` strings confirm the delivery architecture:
   - `"%d free WhatsApp deliveries left"`
   - `"All videos delivered to WhatsApp"`
   - `"secure WhatsApp API. Also, no one can see chats."`
   - `"WhatsApp delivery: Active "`
   - `"Please activate PureStatus on WhatsApp again to keep sending videos."`
4. **Inference (server behavior is external / not observed):** PureStatus sends the pre-encoded MP4 into the user's WhatsApp chat through a **server-side WhatsApp Business/Cloud API bot**. Forwarding a video that already resides on WhatsApp's media CDN to Status bypasses Android WhatsApp's Gallery-upload recompression pipeline. A 100% offline, zero-cloud app (VeilFrame) cannot replicate WhatsApp Business/Cloud API delivery.
5. **Observed Remote Config tuning (`defpackage.vk0.invokeSuspend`, `BackgroundCompressService.h`):** PureStatus also carries live Firebase Remote Config overrides so DamTech Designs can adjust target geometry and maxrate server-side without an app update:
   - `passMode`: overrides default `1900k`/`3800k` with `passMaxRateHD` (default **`2200k`**, `passWidthHD = 744`, `passHeightHD = 1280`) and `passMaxRateFHD` (default **`3000k`**, `passWidthFHD = 1152`, `passHeightFHD = 1920`).
   - `force720Mode`: caps maxrate to `force720MaxRateKbps` (default **`1800k`**).
   - `ffmpegThreadCap`: caps threads; default in `defpackage.o5d.g()` is `max(2, availableProcessors - 2)`.

## 2. Exact encoder comparison (PureStatus `vk0.invokeSuspend` vs VeilFrame `WhatsappStatus*`)

| Setting | PureStatus `2026.25` (observed) | VeilFrame (`WhatsappStatus*`) | Difference |
|---|---|---|---|
| Codec | `libx264` | `libx264` | Same |
| `-preset` | **omitted (`x264` default `medium`)** | **`veryfast`** | PureStatus gets higher coding efficiency / sharper detail per bit at the cost of slower CPU encode |
| `-crf` (HD / FHD) | **`23` / `23`** | `23` / **`20`** | VeilFrame targets lower CRF on FHD (hits `maxrate`/16 MiB clamp sooner) |
| `-x264-params` | `no-mbtree=1` | `no-mbtree=1` | Same |
| `-maxrate` (default) | HD `1900k`, FHD `3800k` (`passMode`: `2200k` / `3000k`; `force720Mode`: `1800k`) | HD `1900k`, FHD `3800k` | Same non-passMode defaults; VeilFrame lacks Remote Config `passMode`/`force720Mode` (offline-only) |
| `-bufsize` buckets | `<6s: /2`, `<11s: /1.5`, `<16s: ×1`, `>=16s: ×1.5` | Identical | Same |
| Frame rate | `-r 29.97` | `-r 29.97` | Same |
| Audio | `-ar 44100 -b:a 128k` (AAC) | `-c:a aac -ar 44100 -b:a 128k` | Same |
| Color tags | `-color_primaries bt709 -color_trc bt709 -colorspace bt709` | Identical | Same |
| HDR → SDR filter | `[0:v]zscale=t=linear:npl=100,format=gbrpf32le,zscale=p=bt709,tonemap=tonemap=hable:desat=0,zscale=t=bt709:m=bt709:r=tv,setsar=1[base];` | Identical | Same |
| Pixel format | `yuv420p` | `yuv420p` | Same |
| Faststart | `-movflags +faststart` | `-movflags +faststart` | Same |
| Metadata scrub | Not passed | `-map_metadata -1 -map_chapters -1` | Intentional VeilFrame privacy divergence |
| Delivery | **Cloud upload → WhatsApp API bot (`deliverVideo`/`sendVideo`)** | **Local MP4 saved offline** | **Primary cause of WhatsApp compression difference** |

## 3. Unknowns / limitations
- Server-side Firebase Cloud Functions (`deliverVideo`, `deliverVideos`, `sendVideo`, `sendVideos`), storage backend, WhatsApp Cloud API request parameters, and live Firebase Remote Config values (`passMode`, `force720Mode`, `passMaxRate*`, `passWidth*`, `passHeight*`, `ffmpegThreadCap`) are **not** present in the APK and were not observed.
- Live runtime execution of PureStatus was **not** performed (static artifact inspection only).
- `libpairipcore.so` (Google Play Integrity / anti-tamper native stub) was not analyzed; it did not prevent static Java/DEX analysis of the FFmpeg pipeline.
- No server-side WhatsApp transcoding behavior was tested inside this report.

## 4. Recommended next steps (requires product choice)
- **Do not** add cloud uploads or a third-party WhatsApp bot (breaks VeilFrame's 100% offline, zero-cloud privacy contract).
- Optionally add a **quality/speed toggle or `medium` preset option** (matching PureStatus's default `libx264` preset) and keep **FHD CRF / `passMode`-style safe bitrate option** selectable, with an honest in-app note explaining that WhatsApp still re-encodes videos uploaded from the Android Gallery (PureStatus bypasses that via its server-side WhatsApp API bot).
