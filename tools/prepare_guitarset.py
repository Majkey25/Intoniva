"""Prepare the GuitarSet 1.1.0 microphone recordings for GuitarSetCorpusTest."""

import argparse
import hashlib
import json
import wave
from io import BytesIO
from pathlib import Path
from tempfile import TemporaryDirectory
from typing import TypedDict, cast
from zipfile import ZipFile

ANNOTATION_SHA256 = "8daa02e6417ccca1685feb44b135e95928ad7037e5032ecb326b5791856fda99"
AUDIO_SHA256 = "237cdc58353d25c3c9683f4565a0f1cf2db30a9051abca545a919f8f1296dc28"
PERFORMED_SOURCE = "Semi-automatic chord transcription with manual verification"


class Observation(TypedDict):
    time: float
    duration: float
    value: str


class AnnotationMetadata(TypedDict):
    data_source: str


class Annotation(TypedDict):
    namespace: str
    annotation_metadata: AnnotationMetadata
    data: list[Observation]


class Chord(TypedDict):
    start_seconds: float
    end_seconds: float
    label: str


class Track(TypedDict):
    track_id: str
    wav_path: str
    wav_sha256: str
    annotation_sha256: str
    sample_rate: int
    duration_seconds: float
    performed_chords: list[Chord]


def performed_chords(annotations: list[Annotation]) -> list[Chord]:
    matches = [
        layer["data"]
        for layer in annotations
        if layer["namespace"] == "chord"
        and layer["annotation_metadata"]["data_source"] == PERFORMED_SOURCE
    ]
    if len(matches) != 1 or not matches[0]:
        raise ValueError("Expected one nonempty performed-chord layer")
    return [
        Chord(
            start_seconds=item["time"],
            end_seconds=item["time"] + item["duration"],
            label=item["value"],
        )
        for item in matches[0]
    ]


def prepare(annotations: Path, audio: Path, output: Path) -> None:
    if output.exists():
        raise FileExistsError(f"Output already exists: {output}")
    with annotations.open("rb") as annotation_file, audio.open("rb") as audio_file:
        for path, stream, expected in (
            (annotations, annotation_file, ANNOTATION_SHA256),
            (audio, audio_file, AUDIO_SHA256),
        ):
            if hashlib.file_digest(stream, "sha256").hexdigest() != expected:
                raise ValueError(
                    f"{path}: SHA-256 does not match the GuitarSet 1.1.0 archive"
                )
        output.parent.mkdir(parents=True, exist_ok=True)
        with (
            ZipFile(annotation_file) as annotation_zip,
            ZipFile(audio_file) as audio_zip,
            TemporaryDirectory(dir=output.parent) as temporary,
        ):
            corpus = Path(temporary) / "corpus"
            corpus.mkdir()
            tracks: list[Track] = []
            for player in range(6):
                for piece in ("Rock2-142-D", "Jazz3-150-C"):
                    track = f"{player:02d}_{piece}_comp"
                    wav_name = f"{track}_mic.wav"
                    wav = audio_zip.read(wav_name)
                    jams = annotation_zip.read(f"{track}.jams")
                    # The verified archive pins the JAMS schema as well as the annotations.
                    layers = cast(list[Annotation], json.loads(jams)["annotations"])
                    with wave.open(BytesIO(wav), "rb") as recording:
                        if (
                            recording.getnchannels() != 1
                            or recording.getsampwidth() != 2
                        ):
                            raise ValueError(
                                f"{wav_name}: expected mono 16-bit PCM WAV"
                            )
                        rate = recording.getframerate()
                        duration = recording.getnframes() / rate
                    tracks.append(
                        Track(
                            track_id=track,
                            wav_path=wav_name,
                            wav_sha256=hashlib.sha256(wav).hexdigest(),
                            annotation_sha256=hashlib.sha256(jams).hexdigest(),
                            sample_rate=rate,
                            duration_seconds=duration,
                            performed_chords=performed_chords(layers),
                        )
                    )
                    (corpus / wav_name).write_bytes(wav)
            (corpus / "manifest.json").write_text(
                json.dumps({"tracks": tracks}, indent=2) + "\n", encoding="utf-8"
            )
            corpus.rename(output)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("annotations", type=Path, help="GuitarSet annotation.zip")
    parser.add_argument("audio", type=Path, help="GuitarSet audio_mono-mic.zip")
    parser.add_argument(
        "--output", type=Path, default=Path(".reference/tmp/chord-benchmark")
    )
    args = parser.parse_args()
    try:
        prepare(args.annotations, args.audio, args.output)
    except (OSError, ValueError) as error:
        parser.exit(1, f"{error}\n")
    print(f"Prepared GuitarSet benchmark: {args.output / 'manifest.json'}")


if __name__ == "__main__":
    main()
