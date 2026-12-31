from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase

from clap_asset_diff import retain_vectors, write_asset


class ExportTests(TestCase):
    def test_roundoff_does_not_accumulate(self):
        with TemporaryDirectory() as folder:
            path = Path(folder) / "moods.json"
            original = '[{"prompt": "song", "vector": [0.2]}]'
            path.write_text(original)
            for delta in (1.49e-7, 4e-7):
                write_asset(path, [{"prompt": "song", "vector": [0.2 + delta]}])
                self.assertEqual(original, path.read_text())
            write_asset(path, [{"prompt": "song", "vector": [0.201]}])
            self.assertIn("0.201", path.read_text())

    def test_energy_change_keeps_compatible_vocal_axis(self):
        old = {"vocals": {"low": [.12]}, "energy": {"low": [.1]}}
        new = {"vocals": {"low": [.1200001]}, "energy": {"low": [.2]}}
        result = retain_vectors(old, new)
        self.assertEqual(old["vocals"], result["vocals"])
        self.assertEqual(new["energy"], result["energy"])

    def test_metadata_and_shape_are_exact(self):
        old = {"prompt": "song", "vector": [0.1]}
        new = {"prompt": "music", "vector": [0.1, 0.2]}
        self.assertEqual(new, retain_vectors(old, new))
