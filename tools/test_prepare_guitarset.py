import tempfile
import unittest
from pathlib import Path

from prepare_guitarset import PERFORMED_SOURCE, Annotation, performed_chords, prepare


class PrepareGuitarSetTest(unittest.TestCase):
    def test_selects_performed_layer_and_preserves_altered_inverted_label(self) -> None:
        chart = Annotation(
            namespace="chord",
            annotation_metadata={"data_source": ""},
            data=[{"time": 0.0, "duration": 2.0, "value": "D:maj"}],
        )
        performed = Annotation(
            namespace="chord",
            annotation_metadata={"data_source": PERFORMED_SOURCE},
            data=[{"time": 1.0, "duration": 2.5, "value": "D:sus2(7)/5"}],
        )
        self.assertEqual(
            performed_chords([chart, performed]),
            [{"start_seconds": 1.0, "end_seconds": 3.5, "label": "D:sus2(7)/5"}],
        )
        with self.assertRaisesRegex(ValueError, "one nonempty performed-chord layer"):
            performed_chords([chart])

    def test_rejects_unpinned_input_without_publishing_a_corpus(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            fake = Path(directory) / "wrong.zip"
            fake.write_bytes(b"not the pinned archive")
            output = Path(directory) / "benchmark"
            with self.assertRaisesRegex(ValueError, "SHA-256 does not match"):
                prepare(fake, fake, output)
            self.assertFalse(output.exists())
