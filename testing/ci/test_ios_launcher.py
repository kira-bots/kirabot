"""SpringBoard icon selection and hit testing, using the CI artifact's AX shapes."""
import unittest
from unittest.mock import Mock

from ios_launcher import grid_icon, unobstructed_icon


PID = 41
ICON = {"pid": PID, "type": "Button", "AXLabel": "Kira", "AXUniqueId": "Kira", "enabled": True,
        "frame": {"x": 210, "y": 188, "width": 68, "height": 91}}
BANNER = {"pid": PID, "type": "GenericElement", "enabled": True,
          "AXLabel": "KIRA, now, Kira reminder, Open Kira to view details",
          "frame": {"x": 8, "y": 59, "width": 386, "height": 66}}


def home(icons=(), overlays=()):
    grid = {"pid": PID, "type": "Group", "AXUniqueId": "Home screen icons", "children": list(icons)}
    return [{"pid": PID, "type": "Application", "frame": {"x": 0, "y": 0, "width": 402, "height": 874},
             "children": [grid, *overlays]}]


class SpringBoardIconTest(unittest.TestCase):
    def test_uses_center_of_springboard_grid_button_after_hit_test(self):
        read_point = Mock(return_value=[ICON])
        result = unobstructed_icon(home([ICON]), "Kira", PID, Mock(), read_point, Mock())
        self.assertEqual((ICON, 244, 234), result)
        self.assertEqual((244, 234), read_point.call_args.args[:2])

    def test_banner_alone_never_qualifies(self):
        candidate, rejected = grid_icon(home(overlays=[BANNER]), "Kira", PID)
        self.assertIsNone(candidate)
        self.assertIn(BANNER["AXLabel"], rejected[0])

    def test_rejects_other_owner_and_button_outside_grid(self):
        self.assertIsNone(grid_icon(home([{**ICON, "pid": 42}]), "Kira", PID)[0])
        self.assertIsNone(grid_icon(home(overlays=[ICON]), "Kira", PID)[0])

    def test_overlapping_banner_must_leave_before_checking_center(self):
        covered = {**BANNER, "frame": {**BANNER["frame"], "y": 130}}
        refresh = Mock(return_value=home([ICON]))
        point = Mock(return_value=ICON)
        self.assertEqual(ICON, unobstructed_icon(home([ICON], [covered]), "Kira", PID, refresh, point, Mock())[0])
        refresh.assert_called_once()
        point.assert_called_once()

    def test_banner_at_tap_point_is_named_on_failure(self):
        with self.assertRaisesRegex(RuntimeError, "GenericElement.*KIRA, now"):
            unobstructed_icon(home([ICON]), "Kira", PID, Mock(), Mock(return_value=BANNER), Mock(), timeout=0.2)


if __name__ == "__main__":
    unittest.main()
