"""Execute Kotlin-generated Motion Lab argv using desktop FFmpeg, then independently probe MP4s."""
import argparse
from fractions import Fraction
import json
from pathlib import Path
import subprocess


def run(command, directory, data=None):
    return subprocess.run(command, cwd=directory, input=data, stdout=subprocess.PIPE,
                          stderr=subprocess.PIPE, check=True, timeout=120).stdout


def probe(directory, filename, *args):
    return json.loads(run(["ffprobe", "-v", "error", *args, "-of", "json", filename], directory))


def ffmpeg(directory, args, data=None):
    return run(["ffmpeg", "-hide_banner", "-loglevel", "error", "-y", *args], directory, data)


def check_video(directory, filename, expected, duration):
    streams = probe(directory, filename, "-show_streams")["streams"]
    video, = [s for s in streams if s["codec_type"] == "video"]
    scale = Fraction(video["time_base"])
    frames = probe(directory, filename, "-select_streams", "v:0", "-show_frames",
                   "-show_entries", "frame=pts")["frames"]
    actual = [int(f["pts"])*scale*1_000_000 for f in frames]
    assert actual == expected, (filename, actual[:20], expected[:20], len(actual), len(expected))
    assert int(video["duration_ts"])*scale*1_000_000 == duration, (filename, video)
    return streams


def audio_packets(directory, filename):
    stream, = [s for s in probe(directory, filename, "-show_streams")["streams"] if s["codec_type"] == "audio"]
    assert stream["codec_name"] == "aac"
    scale = Fraction(stream["time_base"])
    packets = probe(directory, filename, "-select_streams", "a:0", "-show_packets", "-show_data_hash", "sha256")["packets"]
    return [(int(p["pts"])*scale, p["data_hash"]) for p in packets]


def verify(directory):
    irregular = [0, 31111, 81234, 120001]
    cases = {
        "cfr24-2": ([i*1_000_000//24 for i in range(24)], 1_000_000, 2, 0),
        "ntsc-4": ([i*1_001_000//30 for i in range(30)], 1_001_000, 4, 0),
        "cfr30-4": ([i*1_000_000//30 for i in range(30)], 1_000_000, 4, 0),
        "irregular-2": (irregular, 160001, 2, 0),
        "irregular-4": (irregular, 160001, 4, 700000),
        "held-tail-4": ([0, 40000, 80000, 120000], 230003, 4, 0),
        "maximum-4": ([i*33000+i%2*1000 for i in range(1800)], 60_000_000, 4, 0),
    }
    report = {}
    for name, (starts, duration, factor, origin) in cases.items():
        folder = directory / name
        bounds = starts + [duration]
        expected = [a+(b-a)*j//factor for a, b in zip(bounds, bounds[1:]) for j in range(factor)]
        args = (folder / "encode.args").read_text().splitlines()
        # Same BGR raw pipe input and libx264 output options as Android; small
        # synthetic pixels isolate mux timing from neural interpolation quality.
        pixels = b"".join(bytes((i%256, 90, 170))*16*16 for i in range(len(expected)))
        ffmpeg(folder, ["-f", "rawvideo", "-pixel_format", "bgr24", "-video_size", "16x16", *args[:2],
                        "-i", "pipe:0", "-map", "0:v:0", "-an", "-c:v", "libx264", "-preset", "ultrafast",
                        "-pix_fmt", "yuv420p", "-fps_mode", "passthrough", *args[2:], "video.mp4"], pixels)
        streams = check_video(folder, "video.mp4", expected, duration)
        assert len(streams) == 1
        report[name] = {"frames": len(expected), "duration_us": duration, "exact_pts": True}
        if origin:
            # Synthetic source has nonzero video origin and a delayed AAC tone.
            ffmpeg(folder, ["-copyts", "-itsoffset", "0.700000", "-i", "video.mp4",
                            "-itsoffset", "0.750000", "-f", "lavfi", "-i",
                            "sine=frequency=800:sample_rate=48000:duration=0.09", "-map", "0:v:0",
                            "-map", "1:a:0", "-c:v", "copy", "-c:a", "aac", "-avoid_negative_ts", "disabled",
                            "-use_editlist", "1", "-movie_timescale", "1000000", "-video_track_timescale",
                            "1000000", "source.mp4"])
            source_streams = probe(folder, "source.mp4", "-show_streams")["streams"]
            source_video, = [s for s in source_streams if s["codec_type"] == "video"]
            offset = int(source_video["start_pts"])*Fraction(source_video["time_base"])
            assert offset == Fraction(origin, 1_000_000)
            ffmpeg(folder, (folder / "remux.args").read_text().splitlines())
            streams = check_video(folder, "muxed.mp4", expected, duration)
            assert len(streams) == 2
            before = audio_packets(folder, "source.mp4")
            after = audio_packets(folder, "muxed.mp4")
            retained = [(pts-offset, payload) for pts, payload in before if 0 <= pts-offset < Fraction(duration, 1_000_000)]
            assert after == retained, (before, after, retained)
            report[name]["audio_packets_identical_and_aligned"] = len(after)
            # Exercise the actual Kotlin trim command too. Selection is
            # deliberately between source frames, and retains delayed audio.
            trim_args = (folder / "trim.args").read_text().splitlines()
            ffmpeg(folder, trim_args)
            trimmed = probe(folder, "trimmed.mp4", "-show_streams")["streams"]
            trim_video, = [s for s in trimmed if s["codec_type"] == "video"]
            assert len([s for s in trimmed if s["codec_type"] == "audio"]) == 1
            trim_scale = Fraction(trim_video["time_base"])
            trim_frames = probe(folder, "trimmed.mp4", "-select_streams", "v:0", "-show_frames",
                                "-show_entries", "frame=pts")["frames"]
            trim_pts = [int(f["pts"])*trim_scale*1_000_000 for f in trim_frames]
            wanted = [v-20_000 for v in expected if 20_000 <= v < 120_000]
            assert trim_pts == wanted, (trim_pts, wanted)
            assert 0 < int(trim_video["duration_ts"])*trim_scale*1_000_000 <= 110_000
            report[name]["trimmed_exact_pts_frames"] = len(trim_pts)
    return report


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    print(json.dumps(verify(parser.parse_args().directory.resolve()), indent=2))
