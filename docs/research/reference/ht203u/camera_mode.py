# /// script
# requires-python = ">=3.11"
# dependencies = ["pyusb>=1.3,<2"]
# ///
"""Read or change only the HT-203U thermal stream mode using its UVC2 protocol.

Usage: uv run camera_mode.py [--mode 8|9] [--save-state FILE]
Mode 8: calibrated temperature data + YUV. Mode 9: sensor grayscale + YUV.
Requires access to this camera's /dev/bus/usb node. Temporarily detaches only
this camera's uvcvideo interface, then reattaches it even on an error.
"""

import argparse
import json
from pathlib import Path
import struct
import sys

import usb.core
import usb.util


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--mode', type=int, choices=[8, 9])
    parser.add_argument('--save-state', type=Path, help='Save configuration before changing it')
    parser.add_argument('--thermometry', action='store_true', help='Also read measurement settings')
    args = parser.parse_args()
    devices = list(usb.core.find(find_all=True, idVendor=0x2BDF, idProduct=0x0102))
    if len(devices) != 1:
        parser.error(f'Expected one 2bdf:0102 camera, found {len(devices)}')
    device = devices[0]
    bus_path = f'/dev/bus/usb/{device.bus:03d}/{device.address:03d}'

    def get(selector, request, length):
        return bytes(device.ctrl_transfer(0xA1, request, selector << 8, 10 << 8,
                                          length, timeout=2000))

    def put(selector, payload):
        written = device.ctrl_transfer(0x21, 1, selector << 8, 10 << 8,
                                       payload, timeout=2000)
        if written != len(payload):
            raise RuntimeError('Incomplete USB control write')

    def length(selector):
        # This firmware uses FOUR bytes, unlike the standard UVC GET_LEN.
        value = int.from_bytes(get(selector, 0x85, 4), 'little')
        if not 1 <= value <= 512:
            raise RuntimeError(f'Unexpected control length {value}')
        return value

    def read_mode():
        put(5, bytes([3, 5]))  # Select stream-configuration command, no mode change.
        data = get(3, 0x81, length(3))
        if len(data) < 2 or data[0] != 1 or not 1 <= data[1] <= 11:
            raise RuntimeError(f'Invalid stream configuration: {data.hex()}')
        return data

    def write_mode(mode):
        put(5, bytes([3, 5]))
        size = length(3)
        if size < 2:
            raise RuntimeError('Control is too short to set a stream mode')
        put(3, bytes([1, mode]) + bytes(size - 2))

    detached = claimed = False
    try:
        if device.is_kernel_driver_active(0):
            device.detach_kernel_driver(0)
            detached = True
        usb.util.claim_interface(device, 0)
        claimed = True
        get(4, 0x85, 4)  # SDK sends this but ignores its returned length.
        version = get(4, 0x81, 4)
        if version.rstrip(b'\0') != b'2.0':
            raise RuntimeError(f'Unsupported control protocol {version!r}')
        original = read_mode()
        state = dict(usb_node=bus_path, control_version='2.0',
                     original_mode=original[1], original_payload_hex=original.hex())
        if args.thermometry:
            put(5, bytes([3, 1]))
            settings = get(3, 0x81, length(3))
            state['thermometry_payload_hex'] = settings.hex()
            if len(settings) >= 47:
                u32 = lambda offset: struct.unpack_from('<I', settings, offset)[0]
                state['thermometry'] = dict(
                    enabled=settings[1], range_code=settings[6],
                    calibration_coefficient_enabled=settings[7],
                    calibration_coefficient=u32(8),
                    emissivity_percent=u32(16), distance_unit_code=settings[20],
                    distance_raw=u32(21), reflection_enabled=settings[25],
                    reflection_celsius=u32(26) / 10.0 - 100,
                    optics_temperature_celsius=u32(12) / 10.0 - 100,
                    optics_transmittance_percent=u32(40))
        if args.save_state:
            # Never overwrite the only record of the original configuration.
            with args.save_state.open('x') as saved:
                json.dump(state, saved, indent=2)
                saved.write('\n')
        print(json.dumps(state), flush=True)
        if args.mode is not None:
            if original[1] not in (8, 9):
                raise RuntimeError('Original mode cannot be restored by this tool; leaving it unchanged')
            try:
                write_mode(args.mode)
                updated = read_mode()
                if updated[1] != args.mode:
                    raise RuntimeError('Camera did not accept the requested stream mode')
            except (usb.core.USBError, RuntimeError) as error:
                try:
                    write_mode(original[1])
                    if read_mode()[1] != original[1]:
                        raise RuntimeError('Original mode was not restored')
                except (usb.core.USBError, RuntimeError) as restore_error:
                    raise RuntimeError(f'{error}; restoring mode {original[1]} also failed: '
                                       f'{restore_error}. Reconnect the camera.') from error
                raise RuntimeError(f'{error}; original mode {original[1]} restored') from error
            print(json.dumps(dict(requested_mode=args.mode, actual_mode=updated[1],
                                  payload_hex=updated.hex())), flush=True)
    except usb.core.USBError as error:
        if error.errno == 13:
            raise RuntimeError(f'USB access denied for {bus_path}; see THERMOMETRY.md') from error
        raise
    finally:
        try:
            if claimed:
                usb.util.release_interface(device, 0)
        finally:
            try:
                if detached:
                    device.attach_kernel_driver(0)
            finally:
                usb.util.dispose_resources(device)


if __name__ == '__main__':
    try:
        main()
    except (OSError, ValueError, RuntimeError, usb.core.USBError) as error:
        sys.exit(str(error))
