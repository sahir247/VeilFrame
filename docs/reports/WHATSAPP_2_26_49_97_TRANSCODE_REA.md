# WhatsApp `2.26.49.97` Local Raw-Upload / Skip-Transcode REA Analysis

**Target artifact:** Pulled directly from connected physical ARM64 device (`CPH2767`, `3C161H0023500000`, Android 17 / API 37):
- `base.apk` (`169,705,131 B`, SHA-256 `72bb726b50597e964130e7004e5c7430e42ce23a40db38a7d6f30c444372b25f`)
- `split_config.arm64_v8a.apk` (`16,675,472 B` — `libs.so` is `libsuperpack.so`-packed; not unpacked)
- `versionName = 2.26.49.97`, `versionCode = 264909700`, `minSdk = 23`, `targetSdk = 36`, `installerPackageName = com.android.vending`
- **Engine:** REA `jadx-headless-mcp` `0.7.1` (static DEX/smali inspection only; WhatsApp was not executed and no WhatsApp private app data was accessed).
- **Primary Evidence IDs:**
  - `ev_feef2da073a3ae4d708fb12928963390cbd504a3dc387e09a66f357986e75c0c` (`inspect_android_package` summary, 125,229 classes)
  - `ev_33bb654a3d63acc6d288202e322b142834f645a58a229276d62572bdcd4a9ad3` (`com.whatsapp.media.transcoder` inventory)
  - `ev_2a6100770542674ed8cdddff8e4f71a10ef63bb4cd5b19f3452f43f08f96fabf` (`RawPassthroughValidator.A00`)
  - `ev_77945eb282255ca7d1e4b2e53776bf9a831072ca2ed3d5588f97b4fdf28a771e` (`PlayableMediaProcessor.A04`)
  - `ev_0913e8028acefa8b07c8c96feb6f37e366015e96b5992e8dc85fab8d6597c82e` (`X.NgS.<init>` xref)
  - `ev_2b63fc9eead5a68c9833f9a9e753f7dda241d8299508ab3f0e8873f7a2e3a29d` (`X.O4I` `ProcessVideoQuality`)
  - `ev_868204cd2564ab7fa295626ec4c25126429064f73bcca4346d917082b3f29165` (`X.Nul.<init>`)
  - `ev_e86ea447955094976de3e6434fb3704eb49fe02fbc58f9a9b333f1f4f1265956` (`X.Nvn.A02`)
  - `ev_f0c052836a34781ae1171a467ebf971d26d8b998e047649b8e8c2999a6223127` (`X.NpP.A00`)
  - `ev_4965b206adc011eac149752390f428d29efd4e1f60ba525f2b8e7b6dec3ea869` (`X.O0p.A00`)
  - `ev_831ff3f5a8ceb717f3d3e07f44a0829b977374b58bce1af2056f18082f89131d` / `ev_3f5372cfd67c2c72b30c14499ffeafba4df273080acad825a84357d95648c120` / `ev_6f9f94fafe86f7ccdd2184b15d436d78cbe87c93c97360fb4e8e65bcd4c8fdd0` (`Mp4Ops.LibMp4EditListInfo.shouldForceTranscode*`)
  - `ev_3c72e56eceac595f0d24d72ed9ae4aeca391be4a385a69a985a3d80efbd0deed` (`X.OLc.toString()` `VideoMetadata`)
  - `ev_a68d6f0d5433a94b6fb4fffedbd953f9afeb05cdb3ad6e4256e441da19eaedcf` (`X.O0K.A04` `MediaExtractor` frame-rate)

## 1. Confirmed: WhatsApp HAS a local skip-transcode path

Inside `PlayableMediaProcessor.A04` / `A03`, when the skip-reason list `NgS.A03` is **empty**, WhatsApp logs:

> `MediaTranscode/Raw upload eligible, skipping transcode`

and passes the file through `RawPassthroughValidator.A00` without running VideoLite re-encoding. (If VideoLite fails on an otherwise eligible file, `RawPassthroughValidator.A00` can even fall back to keeping the raw upload when `NDu.A07` is enabled and `Mpj.A0C` allows it.)

## 2. Exact skip-reason gates (`X.NSa`, inside `PlayableMediaProcessor.A04`)

| Gate | Class (`toString()`) | Exact Observed Condition to PASS (skip transcode) |
|---|---|---|
| Pre-gate | `X.Mq1` (`RawUploadDisabled`) | AB flag `24536` (`Nul.A01`) must be enabled server-side. |
| `[0]` | `X.Mq4` (`TranscodeRequired`) | `videoTransformations` empty (no `AddDoodle`, `Crop`, `OverrideResolution`, `Trim`, `ExactLayout`), `audioTransformations` empty (no `AddMusic`), `Mpj.A0D` (`requiresTranscode`) is `false`, and `videoCodecType == AVC` (`X.MqK`). Exception: `i == 8` (HD) sets `allowsHevcRawUpload = true` and passes if `WamediaManager.check(file, true).vsi != null` (otherwise `X.Mpw` `HevcStrictCheckFailed`). |
| `[1]` | `X.Mpp` (`FileSizeOverLimit`) | `file.length() / 1_000_000 <= videoLimitMb` (decimal MB via `MDX.A06`, **not** MiB!). Note: `16 MiB` (`16,777,216 B`) computes to `16` (or `16.77 MB` > `16`). |
| `[2]` | `X.Mpm` (`BitrateOverLimit`) | Skipped entirely if `file.length() <= 262,144 B` (`0x40000`, 256 KiB) or `keepsSourceBitrate == true`. Otherwise `overallBitrateBps / 1000 <= (videoMaxBitrate / 1000) * (rawUploadBitrateHeadroomPercent + 100) / 100` (`C5qu.A02`). `overallBitrateBps` comes from `MediaMetadataRetriever.METADATA_KEY_BITRATE` (key `20`), falling back to `8000 * fileSize / durationMs` (`X.C8kq.A01`). |
| `[3]` | `X.Mpn` (`FrameRateOverLimit`) | `MediaExtractor` integer `"frame-rate" <= maxFrameRate` (default `30` across `NXG` profiles) and `CAPTURE_FRAMERATE <= 60.0f` (`isSlomo = false`). |
| `[4]` | `X.Mpt` / `X.Mpu` (`ForceTranscodeForElst` / `...InfraError`) | `LibMp4EditListInfo.success == true`, `!hasMultiSegmentElst`, `!hasEmptyEdit`, `!hasNonUnitRate`, `maxTrimAmountMs < 100 ms` (or `!hasAnyElst`), and `!forcesTranscodeUnderRefinedPolicy`. |
| `[5]` | `X.Mq2` (`RemoveAudioRequiresTranscode`) | Audio removal must not be requested inside WhatsApp while `hasAudio == true` (pre-mute cleanly with `-an`). |

## 3. How WhatsApp computes target bitrate & resolution (`X.Nvn.A02`, `X.NXG.A00`, `X.NpP.A00`, `X.O0p.A00`)

- **Dynamic ML / heuristic selector (`JarvisIngestionQualitySelector`, `X.NTv` + `X.NS1`):** Uses `AB 14734` logistic regression over duration, file size, source resolution/bitrate, target resolution/bitrate, RAM size, Wi-Fi flag, and download speed.
- **Bitrate curve (`X.O0p.A00`):** Caps target bitrate to `w * h * (3.0 + (i4 - 3) * fMax^2)` (`i4 = 6` for Status, `9` for Chat), then takes `min(NpP.A01(videoMaxEdge), targetBitrateBps)`.
- **Network-dependent edge (`X.NXG.A00` `case 3` Status):** Falls back to `Mx1.A04` (`640 px`, 360p) when bandwidth check (`AB 9705`) fails, otherwise `AB 4685`.
- **Flat MP4 requirement (`Mp4StreamCheck`):** `X.C8kq.A01` marks `isFragmented`; standard `-movflags +faststart` keeps `moov` before `mdat` with zero `moof`/`mvex`.

## 4. Concrete defects found in VeilFrame's current `WhatsappStatus*` output (`ffprobe` + box parser)

Tested on a 5 s `1080×1920` `30 fps` clip (`scratch/wa_mp4_probe/`):

| Metric | Current VeilFrame (`vf_current.mp4`) | Smart Spec-Aligned (`vf_wa_smart_fhd.mp4` / `hd`) |
|---|---|---|
| `edts`/`elst` box | **`True`** (video `media_time=800`, audio `1024`; Stage 1 `-c copy` trim produces `1,066 ms` / `1,021 ms` `elst`!) | **`False`** (`-bf 0 -use_editlist 0`) |
| `ctts` / `has_b_frames` | **`True` / `2`** | **`False` / `0`** |
| H.264 VUI color tags | **`(None, None, bt709)`** (primaries/transfer missing in SPS!) | **`(bt709, bt709, bt709)`** (`colorprim=bt709:transfer=bt709:colormatrix=bt709`) |
| Overall bitrate (`fmt_kbps`) | **`3,697 kbps`** (video `3,561` + audio `124`; `bufsize` up to `1.5×` allows spikes!) | **`3,025 kbps` FHD / `1,865 kbps` HD** (`bufsize = maxrate`, `preset=medium`, `crf=23`, `aq-mode=2`) |
| Size ceiling | `16 MiB` (`16,777,216 B` = `16.77 MB` decimal!) | Recommend `15,500,000 B` (`15.5 MB` decimal, safely `< 16 MB`) |
| `moof` / `faststart` | `False` / `True` | `False` / `True` |

## 5. Honest limitations / unknowns

1. **Server-synced AB prop values are unknown statically.** `AB 24536` (`RawUploadDisabled`), `5178`, `8501`, `5550` (`min_bitrate`/`max_bitrate`/`null_bitrate`), `3755..3758`, `38253` (`rawUploadBitrateHeadroomPercent`), `4685`, `3659`, and `14734` (`JarvisIngestionQualitySelector` live weights) are delivered from Meta servers at runtime and cannot be read without accessing WhatsApp's private runtime state (which we will not do).
2. **Native `libs.so` is `libsuperpack.so`-packed.** Exact C++ internals of `Mp4Ops.mp4DescribeEditList` (`forcesTranscodeUnderRefinedPolicy`) and `Mp4Ops.mp4check` were not unpacked.
3. **No deceptive header/duration spoofing.** Deliberately falsifying duration or `METADATA_KEY_BITRATE` breaks playback/seeking and risks rejection by `Mp4Ops.check` and server-side validation; VeilFrame should only emit strictly valid, playable MP4s.
4. **Why PureStatus still differs:** PureStatus additionally delivers via a server-side WhatsApp Business/Cloud API bot (`deliverVideo`/`sendVideo`), which bypasses Gallery upload transcoding completely. A 100% offline, zero-cloud app cannot do that; the best legitimate offline strategy is matching all 6 local raw-upload gates cleanly (and reminding users not to trim/crop/add music inside WhatsApp — or to send as Document in chats).

## 6. Empirical Multi-Video Verification on `CPH2767` (4 Real HD Clips, 2026-12-25)

Tested directly through WhatsApp `2.26.49.97` on `CPH2767` (`3C161H0023500000`, Android 17 / API 37), inspecting real `WhatsApp Video/Sent/` outputs with exact video elementary-stream MD5 matching and 8-frame aligned `VMAF` / `SSIM` / `PSNR` (watermark-free ROI):

### A. Exact HD Raw-Upload Cutoff & Ablation (`My Jio (You)`, `HD` ON)
- **`10 / 10` clips `<= 2,937 kbps` overall passed bit-for-bit untouched at `1080p` (`MD5 == MD5`)**: `2,032k`, `2,038k`, `2,566k`, `2,599k`, `2,632k`, `2,663k`, `2,735k`, `2,773k`, `2,871k`, `2,937k` (`WA0080`).
- **`4 / 4` clips `>= 3,018 kbps` overall were re-encoded to `720p`**: `3,018k` (`compressed_111067.mp4`), `3,556k` (`v1_hq`), `3,747k` (`v2_hq`), `3,961k` (`v3_hq`).
- **3-clip ablation on `v1` (`cand1.mp4`) proved B-frames and short `elst` do NOT block passthrough**:
  - `v1_ab1_b2_noelst_2550` (`b=2`, `elst=False`, `2,042k`) → `WA0063` exact MD5 match (`1080×1920`, `b=2`)
  - `v1_ab2_b0_noelst_2850` (`b=0`, `elst=False`, `2,667k`) → `WA0065` exact MD5 match (`1080×1920`, `b=0`)
  - `v1_ab3_b2_withelst_2550` (`b=2`, `elst=True`, `2,037k`) → `WA0067` exact MD5 match (`1080×1920`, `b=2`)

### B. Direct `My Status` vs `Self-Chat HD → Forward to Status` vs PureStatus
- **`Direct My Status` (no `HD` toggle):** Re-encoded **every** tested clip down to `1280×720` `~1,960 kbps` video (`WA0085`/`WA0086` `1,949k`, `WA0087`/`WA0088` `2,311k`, `WA0084` `2,777k`, `WA0041` PureStatus `3,846k`).
- **PureStatus `v0` (`WA0018`, `3,846k`, watermarked) → Forward to Status (`WA0042`):** Re-encoded to `720p` (`2,103k`), `1080p` ROI **`VMAF 92.56 / SSIM 0.9325 / PSNR 34.92 dB`**.
- **PureStatus `v1` (`WA0091`, `3,105k`, watermarked):** Center-cropped `1080×1920` (`9:16`) → `1080×1800` → upscaled to **`1152×1920` (`3:5`)**; frame-0 crop-compensated `SSIM 0.8736 / PSNR 28.02 dB` (vs VeilFrame `WA0082` `SSIM 0.9379 / PSNR 32.93 dB`). Forwarding `WA0091` to `My status` (`Status 10 of 10`) wrote `0` new file in `Sent/`.
- **VeilFrame Winning Recipe (`mbtree` + B-frames + `-preset medium -crf 18 -maxrate 2400k -bufsize 3600k` [tested empirically at `2650k`/`5300k` on desktop `threads=18`, then tightened to `2400k`/`3600k` after `-threads 4` / Android `x264 core 164` sweep] + `colorprim=bt709:transfer=bt709:colormatrix=bt709:aq-mode=2` + `-use_editlist 0 -movflags +faststart`):**

| Video | `Sent/` File (Exact MD5 Match) | `fmt_kbps` | `VMAF` (`1080p`) | `SSIM` | `PSNR` | Comparison |
|---|---|---:|---:|---:|---:|---|
| `v0` poster (`1920×1080` ROI) | `WA0083` (forwarded to `Status 6 of 6`, `0` new file) | `2,773k` | **`95.92`** | **`0.9475`** | **`36.69 dB`** | **`+3.36 VMAF / +1.77 dB` vs PureStatus `WA0042`** |
| `v1` outdoor (`1080×1920` `60 fps`) | `WA0082` | `2,566k` | **`94.19`** | **`0.9379`** | **`32.68 dB`** | `+4.37 VMAF` vs old `bf=0`; `+11.68` vs `HQ→720p` |
| `v2` backlit (`1920×1080` `60 fps`) | `WA0081` | `2,632k` | **`98.41`** | **`0.9737`** | **`40.23 dB`** | `+0.31 VMAF / +1.11 dB` vs old `bf=0`; `+2.30` vs `HQ→720p` |
| `v3` low-light (`1080×1920` `25 fps`) | `WA0080` | `2,937k` | **`99.19`** | **`0.9874`** | **`47.77 dB`** | `+0.23 VMAF / +1.50 dB` vs old `bf=0`; `+1.69` vs `HQ→720p` |

*`-threads 4` VBV sweep (`v1` 8 s, `v3` 7.5 s, `v1` 3 s): `2550k/5100k` hit `2,841k` / `2,925k` / **`3,031k`** (exceeds cliff on 3 s clip; Android `ffmpeg-kit` `n8.1.3` `x264 core 164` hit `2,884k` on `v1`). Tightening to **`2400k / 3600k` (`1.5×`)** produced **`2,619k` / `2,687k` / `2,658k`** (`250–320 kbps` below the `~2,937k` observed passthrough max), backed by a pipeline bitrate-cliff retry if overall rate exceeds `2,900k`. Device verification also caught & fixed a pre-existing rotation-matrix bug where `WhatsappStatusMediaAnalyzer` skipped `METADATA_KEY_VIDEO_ROTATION` whenever `FFprobeKit` succeeded, causing portrait videos to squish sideways to `1920×1080`.*

### C. Remaining `NOT VERIFIED` Items
- **Receiver-side CDN playback copy:** Both Android `.Shared/*.tmp` and Windows WhatsApp Desktop `2.2649.103.0` (`EBWebView\Default\Cache` / `Service Worker`, `0` plaintext `ftyp` MP4s > 500 KB) store cached Status streams encrypted/chunked; receiver-side post-upload CDN transcoding was not verified on a second device.
- **PureStatus `v2`:** PureStatus was tested on `v0` and `v1` only (`v2` not run through PureStatus).
