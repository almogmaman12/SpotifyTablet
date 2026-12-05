import json
import tempfile
import unittest
from pathlib import Path
from argparse import Namespace
from contextlib import redirect_stdout
from io import StringIO
from PIL import Image
from device_performance import compare_pair, compare_suite

class ScreenshotRegressionTest(unittest.TestCase):
    def test_exact_pixels_and_dimensions(self):
        with tempfile.TemporaryDirectory() as d:
            p = Path(d)
            Image.new("RGB", (3, 3), "black").save(p / "a.png")
            Image.new("RGB", (3, 3), "black").save(p / "b.png")
            self.assertEqual(compare_pair(p/"a.png", p/"b.png")["different_pixels"], 0)
            with Image.open(p/"b.png") as image:
                image.putpixel((0, 1), (1, 0, 0))
                image.save(p/"b.png")
            self.assertEqual(compare_pair(p/"a.png", p/"b.png", p/"diff.png")["different_pixels"], 1)
            Image.new("RGB", (4, 3), "black").save(p/"b.png")
            self.assertIn("error", compare_pair(p/"a.png", p/"b.png"))

    def test_suite_missing_and_matching(self):
        with tempfile.TemporaryDirectory() as d:
            p = Path(d)
            for side in ("old", "new"):
                (p/side).mkdir()
                Image.new("RGB", (2, 2), "white").save(p/side/"same.png")
            Image.new("RGB", (2, 2), "white").save(p/"old"/"missing.png")
            args = Namespace(before=p/"old", after=p/"new", diff_dir=None, report=p/"report.json")
            with redirect_stdout(StringIO()), self.assertRaises(SystemExit) as e:
                compare_suite(args)
            self.assertEqual(e.exception.code, 1)
            self.assertEqual(json.loads(args.report.read_text())["failures"], 1)
            (p/"old"/"missing.png").unlink()
            with redirect_stdout(StringIO()), self.assertRaises(SystemExit) as e:
                compare_suite(args)
            self.assertEqual(e.exception.code, 0)

if __name__ == "__main__":
    unittest.main()
