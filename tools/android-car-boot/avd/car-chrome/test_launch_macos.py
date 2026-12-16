"""横屏启动器的 WindowManager 判据离线测试。"""

import importlib.util
from pathlib import Path
import unittest


spec = importlib.util.spec_from_file_location(
    "launch_macos", Path(__file__).with_name("launch-macos.py")
)
launch_macos = importlib.util.module_from_spec(spec)
spec.loader.exec_module(launch_macos)

TOOLBOX = "com.bandwa.openadb/com.bandwa.openadb.presentation.main.MainActivity"
OTHER = "com.android.launcher/com.android.launcher.MainActivity"
MATCH = "content=[128,80][1920,720] visible=[128,80][1920,720]"


def window(activity, frames, user=0):
    return f"  Window #0 Window{{id u{user} {activity}}}:\n    Frames:\n      {frames}\n"


class ToolboxContentTest(unittest.TestCase):
    def test_matching_toolbox_content(self):
        self.assertTrue(launch_macos.has_toolbox_content(window(TOOLBOX, MATCH)))

    def test_right_bar_and_matching_other_window_do_not_pass(self):
        right_bar = "content=[0,80][1792,720] visible=[0,80][1792,720]"
        data = window(TOOLBOX, right_bar) + window(OTHER, MATCH)
        self.assertFalse(launch_macos.has_toolbox_content(data))

    def test_only_main_activity_of_user_zero_is_accepted(self):
        self.assertFalse(launch_macos.has_toolbox_content(window(TOOLBOX, MATCH, user=10)))
        self.assertFalse(launch_macos.has_toolbox_content(window(TOOLBOX + "Alias", MATCH)))

    def test_matching_outer_frame_is_not_content(self):
        frames = "mFrame=[128,80][1920,720]\n      content=[0,80][1792,720]"
        self.assertFalse(launch_macos.has_toolbox_content(window(TOOLBOX, frames)))

    def test_missing_or_malformed_content_does_not_pass(self):
        self.assertFalse(launch_macos.has_toolbox_content(None))
        self.assertFalse(launch_macos.has_toolbox_content(window(TOOLBOX, MATCH.replace("] visible", "]bad visible"))))
