"""Make the ElevenLabs clips that SpokenReminder.kt plays.

Set ELEVENLABS_API_KEY in the environment. The key stays on this computer and never goes into the app.

    python scripts/generate_speech.py --dry-run   # show the clips and the credits they cost
    python scripts/generate_speech.py U1 13A D    # only these lines, plus the minutes clips
    python scripts/generate_speech.py             # every line in stops_vienna.csv

Existing clips are kept. Delete a clip to make it again.
"""
import argparse
import csv
import json
import os
import re
import sys
import urllib.error
import urllib.request
from pathlib import Path

ASSETS = Path(__file__).resolve().parent.parent / "wienerlinien/app/src/main/assets"
CLIPS = ASSETS / "speech"
VOICE_ID = os.environ.get("ELEVENLABS_VOICE_ID", "JBFqnCBsd6RMkjVDRZzb")
MODEL_ID = "eleven_multilingual_v2"
# Must match DepartureAlarmManager.reminderOptions.
MINUTES = {1: "one minute", 3: "three minutes", 5: "five minutes", 10: "ten minutes"}


def all_lines():
    with open(ASSETS / "stops_vienna.csv", encoding="utf-8-sig", newline="") as file:
        rows = csv.DictReader(file, delimiter=";")
        return sorted({line.strip() for row in rows for line in row["lines"].split(",") if line.strip()})


def line_text(line):
    # "13A" -> "13 A" and "U1" -> "U 1", so that the voice reads letters and numbers apart.
    return "Line " + re.sub(r"(?<=\d)(?=[A-Z])|(?<=[A-Z])(?=\d)", " ", line) + "."


def clips(lines):
    result = {f"minutes_{number}.mp3": f"Departs in {words}." for number, words in MINUTES.items()}
    result.update({f"line_{line}.mp3": line_text(line) for line in lines})
    return result


def synthesize(text, api_key):
    request = urllib.request.Request(
        f"https://api.elevenlabs.io/v1/text-to-speech/{VOICE_ID}?output_format=mp3_44100_64",
        data=json.dumps({"text": text, "model_id": MODEL_ID}).encode(),
        headers={"xi-api-key": api_key, "Content-Type": "application/json"},
    )
    with urllib.request.urlopen(request, timeout=60) as response:
        return response.read()


def main():
    parser = argparse.ArgumentParser(description="Make the ElevenLabs reminder clips.")
    parser.add_argument("lines", nargs="*", help="lines to make, for example U1 13A (default: all)")
    parser.add_argument("--dry-run", action="store_true", help="show the clips without calling the API")
    args = parser.parse_args()

    known = all_lines()
    lines = [line.upper() for line in args.lines] or known
    unknown = sorted(set(lines) - set(known))
    if unknown:
        sys.exit(f"Unknown lines: {', '.join(unknown)}")

    missing = {name: text for name, text in clips(lines).items() if not (CLIPS / name).exists()}
    print(f"{len(missing)} clips to make, about {sum(map(len, missing.values()))} credits")
    if args.dry_run:
        for name, text in missing.items():
            print(f"{name}: {text}")
        return

    api_key = os.environ.get("ELEVENLABS_API_KEY")
    if not api_key:
        sys.exit("Set ELEVENLABS_API_KEY first.")

    CLIPS.mkdir(exist_ok=True)
    for name, text in missing.items():
        try:
            audio = synthesize(text, api_key)
        except urllib.error.HTTPError as error:
            sys.exit(f"{name}: HTTP {error.code} {error.read().decode(errors='replace')}")
        except urllib.error.URLError as error:
            sys.exit(f"{name}: {error.reason}")
        (CLIPS / name).write_bytes(audio)
        print(name)


if __name__ == "__main__":
    main()
