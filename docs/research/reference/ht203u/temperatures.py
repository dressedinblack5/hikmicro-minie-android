#!/usr/bin/env python3
# /// script
# requires-python = ">=3.11"
# dependencies = []
# ///
"""Read HT-203U temperatures from default metadata or saved mode-8 frames.

Uses only Python's standard library and the installed v4l2-ctl. The top image
plane contains sensor counts, not temperature codes. See THERMOMETRY.md.
"""

import argparse
import glob
import json
import os
from pathlib import Path
import re
import selectors
import shutil
import struct
import subprocess
import sys
import tempfile
import time

WIDTH, HEIGHT = 256, 192
FRAME_BYTES = WIDTH * 392 * 2
CALIBRATED_MAGIC = 0x70827773


class ViewerClosed(Exception):
    """The user closed the preview window."""


class Preview:
    def __init__(self):
        if not shutil.which('ffplay'):
            raise RuntimeError('Live preview requires ffplay (install ffmpeg)')
        # Normal window closure can interrupt a raw frame and generate harmless
        # decoder warnings. Show diagnostics only if the player actually fails.
        self.diagnostics = tempfile.TemporaryFile()
        try:
            self.process = subprocess.Popen([
                'ffplay', '-hide_banner', '-loglevel', 'warning', '-nostats', '-autoexit',
                '-f', 'rawvideo', '-pixel_format', 'yuyv422', '-video_size', '256x192',
                '-framerate', '25', '-probesize', '32', '-analyzeduration', '0',
                '-i', 'pipe:0', '-vf', 'scale=768:576:flags=neighbor',
                '-window_title', 'HT-203U — temperatures in terminal',
            ], stdin=subprocess.PIPE, stdout=subprocess.DEVNULL,
                stderr=self.diagnostics, bufsize=0)
        except OSError:
            self.diagnostics.close()
            raise
        os.set_blocking(self.process.stdin.fileno(), False)
        self.poll = selectors.DefaultSelector()
        self.poll.register(self.process.stdin, selectors.EVENT_WRITE)

    def failure(self, status):
        length = self.diagnostics.seek(0, os.SEEK_END)
        self.diagnostics.seek(max(0, length - 8192))
        detail = self.diagnostics.read().decode(errors='replace').strip()
        return RuntimeError(f'Preview exited with status {status}' + (f': {detail}' if detail else ''))

    def show(self, frame, summary):
        if summary and summary['source'] == 'calibrated_pixels':
            offset = summary['header_bytes'] + WIDTH * HEIGHT * 2
        else:
            offset = 196 * WIDTH * 2
        picture = memoryview(frame)[offset:offset + WIDTH * HEIGHT * 2]
        deadline = time.monotonic() + 5
        # Keep each raw frame intact, including when pipe writes are partial.
        while picture:
            status = self.process.poll()
            if status is not None:
                if status == 0:
                    raise ViewerClosed()
                raise self.failure(status)
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                raise TimeoutError('Preview stopped accepting video frames')
            if not self.poll.select(min(remaining, 0.1)):
                continue
            try:
                written = os.write(self.process.stdin.fileno(), picture)
                picture = picture[written:]
            except BlockingIOError:
                continue
            except BrokenPipeError:
                status = self.process.wait(timeout=2)
                if status == 0:
                    raise ViewerClosed() from None
                raise self.failure(status) from None

    def close(self, drain=False):
        self.poll.close()
        self.process.stdin.close()
        if not drain and self.process.poll() is None:
            self.process.terminate()
        try:
            self.process.wait(timeout=3)
        except subprocess.TimeoutExpired:
            self.process.kill()
            self.process.wait()
        finally:
            self.diagnostics.close()


def decode_calibrated_frame(frame):
    """Decode the manufacturer's mode-8 header and calibrated uint16 plane."""
    if len(frame) < 72 or struct.unpack_from('<I', frame)[0] != CALIBRATED_MAGIC:
        raise ValueError('Missing calibrated-frame signature')
    header_bytes = struct.unpack_from('<I', frame, 4)[0] + 4
    width, height = struct.unpack_from('<II', frame, 64)
    if (width, height) != (WIDTH, HEIGHT):
        raise ValueError(f'Unsupported calibrated dimensions {width}x{height}')
    if not 72 <= header_bytes <= 65536 or len(frame) != header_bytes + width * height * 4:
        raise ValueError('Incomplete or unexpected calibrated frame length')
    if struct.unpack_from('<I', frame, header_bytes - 4)[0] != 0xAABBCCDD:
        raise ValueError('Missing calibrated header end marker')
    codes = struct.unpack_from(f'<{width * height}H', frame, header_bytes)

    def point(index):
        code = codes[index]
        celsius = code / 64.0 - 50.0
        return dict(code=code, celsius=celsius, fahrenheit=celsius * 1.8 + 32,
                    x=index % width, y=index // width)

    minimum, maximum = min(codes), max(codes)
    return dict(source='calibrated_pixels', width=width, height=height,
                header_bytes=header_bytes, frame_bytes=len(frame),
                maximum=point(codes.index(maximum)), minimum=point(codes.index(minimum)),
                mean_celsius=sum(codes) / len(codes) / 64.0 - 50.0,
                center_celsius=codes[(height // 2) * width + width // 2] / 64.0 - 50.0)


def decode_frame(frame):
    if len(frame) >= 4 and struct.unpack_from('<I', frame)[0] == CALIBRATED_MAGIC:
        return decode_calibrated_frame(frame)
    if len(frame) != FRAME_BYTES:
        raise ValueError(f"Expected {FRAME_BYTES} bytes, received {len(frame)}")
    if struct.unpack_from('<I', frame, 193 * 512)[0] != 0xAABBCCDD:
        raise ValueError('Not the supported default sensor/preview frame layout')
    tail = struct.unpack_from('<10H', frame, 388 * 512)
    if tail[:2] != (0xFFFF, 0xEEEE):
        raise ValueError('Missing temperature-summary signature')
    if not any(tail[2:]):
        return None  # The first frames can precede the first summary update.
    if any(value > 1000 for value in (tail[3], tail[4], tail[6], tail[7])):
        raise ValueError('Temperature-summary coordinates outside 0..1000')
    if tail[2] < tail[5]:
        raise ValueError('Temperature-summary maximum is below minimum')

    def point(code, x, y):
        celsius = code / 64.0 - 50.0
        return dict(code=code, celsius=celsius, fahrenheit=celsius * 1.8 + 32,
                    x=round(x * (WIDTH - 1) / 1000),
                    y=round(y * (HEIGHT - 1) / 1000))

    raw = struct.unpack_from('<49152H', frame)
    return dict(
        source='camera_summary',
        maximum=point(*tail[2:5]), minimum=point(*tail[5:8]),
        # These field identities are inferred from comparison with the image.
        probable_mean_celsius=tail[8] / 64.0 - 50.0,
        probable_center_celsius=tail[9] / 64.0 - 50.0,
        sensor_counts_min=min(raw), sensor_counts_max=max(raw),
        metadata_words=list(tail),
    )


def capture_frames(device, count):
    result = subprocess.run(['v4l2-ctl', '-d', device, '--get-fmt-video'],
                            capture_output=True, text=True, check=True)
    if (not re.search(r'Width/Height\s*:\s*256/392\s', result.stdout)
            or not re.search(r"Pixel Format\s*:\s*'YUYV'", result.stdout)):
        raise ValueError('Camera must be in its default 256x392 YUYV mode')
    command = ['v4l2-ctl', '-d', device, '--stream-mmap=4', '--stream-poll',
               '--stream-to=-']
    if count:
        command.append(f'--stream-count={count}')
    process = subprocess.Popen(command, stdout=subprocess.PIPE,
                               stderr=subprocess.PIPE)
    errors = bytearray()
    try:
        with selectors.DefaultSelector() as poll:
            poll.register(process.stdout, selectors.EVENT_READ)
            poll.register(process.stderr, selectors.EVENT_READ)
            buffer = bytearray()
            deadline = time.monotonic() + 5
            eof = False
            while not eof:
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    raise TimeoutError('No complete frame for five seconds; reconnect the camera')
                for key, _ in poll.select(remaining):
                    if key.fileobj is process.stderr:
                        data = os.read(process.stderr.fileno(), 4096)
                        if not data:
                            poll.unregister(process.stderr)
                        errors.extend(data)
                        del errors[:-8192]
                        continue
                    data = os.read(process.stdout.fileno(), FRAME_BYTES - len(buffer))
                    if not data:
                        if buffer:
                            raise ValueError(f'Capture ended with a partial frame ({len(buffer)} bytes)')
                        eof = True
                        break
                    buffer.extend(data)
                    if len(buffer) == FRAME_BYTES:
                        yield bytes(buffer)
                        buffer.clear()
                        deadline = time.monotonic() + 5
        if process.wait(timeout=3):
            raise RuntimeError(errors.decode(errors='replace') or 'Camera capture failed')
    finally:
        if process.poll() is None:
            process.terminate()
            try:
                process.wait(timeout=3)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait()
        process.stdout.close()
        process.stderr.close()


def file_frames(path):
    with path.open('rb') as recording:
        while prefix := recording.read(8):
            if len(prefix) != 8:
                raise ValueError('Recording ends with a partial frame')
            if struct.unpack_from('<I', prefix)[0] == CALIBRATED_MAGIC:
                header_bytes = struct.unpack_from('<I', prefix, 4)[0] + 4
                if not 72 <= header_bytes <= 65536:
                    raise ValueError('Invalid calibrated header length')
                size = header_bytes + WIDTH * HEIGHT * 4
            else:
                size = FRAME_BYTES
            frame = prefix + recording.read(size - 8)
            if len(frame) != size:
                raise ValueError('Recording ends with a partial frame')
            yield frame


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--input', type=Path, help='Decode an existing raw recording')
    parser.add_argument('--device', help='Capture device; default: discover HikCamera video-index0')
    parser.add_argument('--frames', type=int, default=25, help='Frames to capture (default: 25)')
    parser.add_argument('--live', action='store_true', help='Capture until Ctrl-C')
    parser.add_argument('--view', action='store_true', help='Show video while printing temperatures')
    parser.add_argument('--json', action='store_true', help='Emit JSON for each changed summary')
    parser.add_argument('--save', type=Path, help='Save the last complete raw frame')
    args = parser.parse_args()
    if args.frames <= 0:
        parser.error('--frames must be positive; use --live for continuous capture')
    if args.input:
        frames = file_frames(args.input)
    else:
        cameras = glob.glob('/dev/v4l/by-id/usb-HIK_HikCamera_*-video-index0')
        if not args.device and len(cameras) != 1:
            parser.error(f'Found {len(cameras)} HikCameras; specify --device')
        frames = capture_frames(args.device or cameras[0], 0 if args.live else args.frames)
    last_frame = None
    previous = None
    reports = 0
    inferred = False
    stopped = False
    preview = None
    try:
        if args.view:
            preview = Preview()
            print('Live image and terminal temperatures. Press q/Escape in the video window '
                  'or Ctrl-C here to stop.', file=sys.stderr)
        for index, frame in enumerate(frames):
            last_frame = frame
            summary = decode_frame(frame)
            # Video uses every frame; summaries update only when metadata changes.
            if preview:
                preview.show(frame, summary)
            if summary is None:
                continue
            if summary['source'] == 'camera_summary':
                if summary['metadata_words'] == previous:
                    continue
                previous = summary['metadata_words']
                if not inferred and not args.json:
                    print('* Mean/center field identities are inferred; details in THERMOMETRY.md.',
                          file=sys.stderr)
                inferred = True
            summary['frame_index'] = index
            reports += 1
            if args.json:
                print(json.dumps(summary), flush=True)
            else:
                hot, cold = summary['maximum'], summary['minimum']
                calibrated = summary['source'] == 'calibrated_pixels'
                mean = summary['mean_celsius'] if calibrated else summary['probable_mean_celsius']
                center = summary['center_celsius'] if calibrated else summary['probable_center_celsius']
                marker = '' if calibrated else '*'
                print(f"max {hot['celsius']:.2f} C / {hot['fahrenheit']:.2f} F "
                      f"at ({hot['x']}, {hot['y']}); min {cold['celsius']:.2f} C; "
                      f"center{marker} {center:.2f} C; mean{marker} {mean:.2f} C", flush=True)
    except (KeyboardInterrupt, ViewerClosed):
        stopped = True
    finally:
        try:
            frames.close()
        finally:
            if preview:
                preview.close(drain=not stopped and sys.exc_info()[0] is None)
            if args.save and last_frame is not None:
                args.save.write_bytes(last_frame)
    if stopped:
        return
    if last_frame is None:
        raise RuntimeError('No frames received; check that another application is not using the camera')
    if not reports:
        raise RuntimeError('No temperature summary received; capture for longer')


if __name__ == '__main__':
    try:
        main()
    except (OSError, ValueError, RuntimeError, subprocess.SubprocessError) as error:
        sys.exit(str(error))
