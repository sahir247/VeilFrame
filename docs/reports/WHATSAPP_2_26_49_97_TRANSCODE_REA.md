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
