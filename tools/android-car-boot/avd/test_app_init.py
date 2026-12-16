"""工具箱 AVD 初始偏好的离线测试。"""

import os
import unittest
from types import SimpleNamespace
from unittest.mock import Mock, patch
from xml.etree import ElementTree as ET

import provision


class StorageOptimizeXmlTests(unittest.TestCase):
    def test_missing_file_contains_only_test_preference(self):
        root = ET.fromstring(provision._storage_optimize_disabled(None))
        self.assertEqual(root.tag, "map")
        self.assertEqual([(node.tag, node.attrib) for node in root], [
            ("boolean", {"name": "storage_optimize", "value": "false"}),
        ])

    def test_existing_preferences_and_first_launch_remain_unchanged(self):
        old = b"""<?xml version='1.0' encoding='utf-8'?>
<map>
    <!-- keep -->
    <boolean name="first_launch" value="true" />
    <boolean name="storage_optimize" value="true" />
    <string name="example">A &amp; B</string>
    <int name="units" value="7" />
    <set name="choices"><string>one</string><string>two</string></set>
</map>"""
        new = provision._storage_optimize_disabled(old)
        self.assertIn(b"<!-- keep -->", new)
        a, b = (ET.fromstring(xml) for xml in (old, new))
        def other_prefs(root):
            return [ET.tostring(node) for node in root if node.get("name") != "storage_optimize"]
        self.assertEqual(other_prefs(a), other_prefs(b))
        self.assertEqual(b.find("./boolean[@name='storage_optimize']").get("value"), "false")

    def test_existing_map_without_key_inserts_only_the_requested_boolean(self):
        new = ET.fromstring(provision._storage_optimize_disabled(
            b'<map><boolean name="first_launch" value="false" /><long name="counter" value="42" /></map>'
        ))
        self.assertEqual([(node.tag, node.attrib) for node in new], [
            ("boolean", {"name": "first_launch", "value": "false"}),
            ("long", {"name": "counter", "value": "42"}),
            ("boolean", {"name": "storage_optimize", "value": "false"}),
        ])

    def test_false_is_byte_identical_and_idempotent(self):
        old = b'<map>  <boolean value="false" name="storage_optimize" />  </map>\n'
        self.assertEqual(provision._storage_optimize_disabled(old), old)

    def test_corrupt_duplicate_and_non_boolean_do_not_write(self):
        for xml in (
            b"<map>",
            b"<wrong/>",
            b'<!DOCTYPE map [<!ENTITY injected "v">]><map/>',
            b'<map><string name="storage_optimize">true</string></map>',
            b'<map><boolean name="storage_optimize" value="unknown" /></map>',
            b'<map><boolean name="storage_optimize" value="false" />'
            b'<boolean name="storage_optimize" value="true" /></map>',
        ):
            with self.subTest(xml=xml), self.assertRaises(provision.ProvisionError):
                provision._storage_optimize_disabled(xml)


class AvdTargetTests(unittest.TestCase):
    def fake_device(self):
        dev = Mock(serial="emulator-5580")
        dev.out.return_value = "psa_api28_release\nOK"
        dev.boot_completed.return_value = True
        props = {
            "ro.kernel.qemu": "1",
            "ro.build.version.sdk": "28",
            "ro.build.type": "userdebug",
            "ro.build.fingerprint": "Android/sdk/generic:9/PSR/123:userdebug/test-keys",
        }
        dev.prop.side_effect = props.__getitem__
        return dev, props

    @patch.dict(os.environ, {}, clear=True)
    def test_only_verified_local_userdebug_avd_is_accepted(self):
        dev, props = self.fake_device()
        self.assertEqual(provision._local_avd_name(dev, "psa_api28_release"), "psa_api28_release")
        props["ro.kernel.qemu"] = "0"
        with self.assertRaises(provision.ProvisionError):
            provision._local_avd_name(dev, "psa_api28_release")

    @patch.dict(os.environ, {}, clear=True)
    def test_wrong_name_is_rejected_before_reading_guest_props(self):
        dev, _ = self.fake_device()
        with self.assertRaises(provision.ProvisionError):
            provision._local_avd_name(dev, "other_avd")
        dev.prop.assert_not_called()

    @patch.dict(os.environ, {}, clear=True)
    def test_physical_serial_is_rejected_before_contact(self):
        dev, _ = self.fake_device()
        dev.serial = "example-physical-device"
        with self.assertRaises(provision.ProvisionError):
            provision._local_avd_name(dev, None)
        dev.out.assert_not_called()

    @patch.dict(os.environ, {"ADB_SERVER_SOCKET": "tcp:example.invalid:5037"}, clear=True)
    def test_remote_adb_is_rejected_before_contact(self):
        dev, _ = self.fake_device()
        with self.assertRaises(provision.ProvisionError):
            provision._local_avd_name(dev, None)
        dev.out.assert_not_called()


class WiringTests(unittest.TestCase):
    @patch.object(provision, "check_local_artifacts")
    @patch.object(provision, "initialize_app_preferences")
    def test_standalone_mode_needs_no_artifacts_and_calls_no_ui(self, initialize, artifacts):
        rc = provision.main([
            "--init-app", "--avd-name", "psa_api28_release", "--serial", "emulator-5580", "--adb", "adb",
        ])
        self.assertEqual(rc, 0)
        self.assertEqual(initialize.call_args.args[0].serial, "emulator-5580")
        self.assertEqual(initialize.call_args.args[1], "psa_api28_release")
        artifacts.assert_not_called()

    @patch.object(provision, "initialize_app_preferences")
    def test_integrated_install_configures_installed_apk(self, initialize):
        dev = Mock()
        dev.install_apk.return_value = "Success"
        apk = SimpleNamespace(app="release.apk")
        provision.install_app(dev, apk, "psa_api28_release")
        dev.install_apk.assert_called_once_with("release.apk")
        initialize.assert_called_once_with(dev, "psa_api28_release")


    @patch.object(provision, "_ui_prepare_app")
    @patch.object(provision, "_check_rc_stock", return_value=(True, "stock"))
    @patch.object(provision, "_slot_bytes", return_value=None)
    @patch.object(provision, "ensure_root")
    def test_normal_provision_check_does_not_start_installed_app(self, root, slots, rc, app_ui):
        dev = Mock()
        dev.boot_completed.return_value = True
        dev.sha256.return_value = "digest"
        dev.shell.return_value = "0"
        dev.pm_path.side_effect = lambda package: (
            "package:/system/app/CarService/CarService.apk" if package == provision.CAR_PKG
            else "package:/data/app/toolbox/base.apk"
        )
        ctx = SimpleNamespace(
            profile=provision.AbiProfile("arm64-v8a", "arm64"),
            jar_sha="digest",
            probe=None,
            app="release.apk",
        )
        self.assertTrue(provision.run_verify(dev, ctx, SimpleNamespace()))
        self.assertFalse(any("monkey" in str(call) or "am start" in str(call) for call in dev.shell.call_args_list))
        app_ui.assert_not_called()


if __name__ == "__main__":
    unittest.main()
