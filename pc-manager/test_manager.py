import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

from manager import parse_adb_devices


class ParseAdbDevicesTests(unittest.TestCase):
    def test_parses_authorized_network_and_usb_devices(self):
        output = (
            "List of devices attached\n"
            "192.168.1.110:5555 device product:tv model:Android_TV\n"
            "R5CT123456A device usb:1-2 product:phone\n"
        ).encode()
        self.assertEqual(
            {
                "192.168.1.110:5555": "device",
                "R5CT123456A": "device",
            },
            parse_adb_devices(output),
        )

    def test_keeps_unauthorized_and_offline_states_for_actionable_messages(self):
        output = (
            "List of devices attached\n"
            "192.168.1.110:5555 unauthorized usb:1-1\n"
            "192.168.1.111:5555 offline\n"
        ).encode()
        self.assertEqual(
            {
                "192.168.1.110:5555": "unauthorized",
                "192.168.1.111:5555": "offline",
            },
            parse_adb_devices(output),
        )

    def test_ignores_adb_server_messages_and_malformed_rows(self):
        output = (
            "* daemon started successfully\n"
            "List of devices attached\n"
            "adb server version (41) doesn't match this client (42)\n"
            "not-a-device\n"
        ).encode()
        self.assertEqual({}, parse_adb_devices(output))


if __name__ == "__main__":
    unittest.main()
