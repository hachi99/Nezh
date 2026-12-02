"""Generates the collection-tag fixtures (androidTest assets/tags): files whose tags carry the
fields Artistas, Álbumes and Géneros use, in every container Nezh can tag-test without an encoder:
  - MP3, ID3v2.3 (UTF-16) and ID3v2.4 (UTF-8): TPE1, TPE2, TALB, TCON, TYER / TDRC, TRCK, TPOS;
  - MP3, ID3v2.3, a numeric ID3v1-style genre "(17)", to see what the platform returns for it;
  - FLAC, Vorbis comments: ARTIST, ALBUMARTIST, ALBUM, GENRE, DATE, TRACKNUMBER, DISCNUMBER, and
    a file with two GENRE comments;
  - M4A (AAC-LC silence), iTunes atoms: ©ART, aART, ©alb, ©gen, ©day, trkn, disk;
  - WAV, RIFF LIST/INFO: INAM, IART, IPRD, IGNR, ICRD, ITRK.
No Ogg Vorbis fixture: neither Android nor this script can encode Vorbis (see tools/README.md).

Pure Python standard library, deterministic output. Reuses the helpers of make_audio_fixtures.py
and make_unicode_fixtures.py.

Usage:  python tools/fixtures/make_tag_fixtures.py
"""
import os
import struct
import sys

sys.path.insert(0, os.path.dirname(__file__))
from make_audio_fixtures import flac_file, frames_for_seconds, mp3_frame, wav_tone  # noqa: E402
from make_unicode_fixtures import encode_text, id3_frame, ilst_item, m4a, synchsafe  # noqa: E402

OUT_DIR = os.path.join(os.path.dirname(__file__), "..", "..", "app", "src", "androidTest", "assets", "tags")
SECONDS = 4

TITLE = "Canción de prueba"
ARTIST = "Intérprete Invitado"
ALBUM_ARTIST = "Artista del Álbum"
ALBUM = "Álbum de prueba"
GENRE = "Rock; Pop/Indie"  # several values in one field: must stay one genre


def id3(version, encoding, frames):
    body = b"".join(id3_frame(version, fid, encode_text(text, encoding)) for fid, text in frames)
    return b"ID3" + bytes([version, 0, 0]) + synchsafe(len(body)) + body


def mp3(version, encoding, frames):
    return id3(version, encoding, frames) + b"".join(mp3_frame(32) for _ in range(frames_for_seconds(SECONDS)))


def mp4_pair(kind, number, total):
    """trkn / disk: binary data (type 0): reserved, number, total, reserved."""
    data = struct.pack(">HHH", 0, number, total) + (b"\x00\x00" if kind == b"trkn" else b"")
    return ilst_item(kind, data, 0)


def wav_with_info(fields):
    """WAV with a RIFF LIST/INFO chunk after the data (as most taggers write it)."""
    wav = wav_tone(SECONDS)
    info = b""
    for key, value in fields:
        text = value.encode("utf-8") + b"\x00"
        if len(text) % 2:
            text += b"\x00"
        info += key + struct.pack("<I", len(text)) + text
    chunk = b"LIST" + struct.pack("<I", 4 + len(info)) + b"INFO" + info
    body = wav[8:] + chunk
    return b"RIFF" + struct.pack("<I", len(body)) + body


def main():
    os.makedirs(OUT_DIR, exist_ok=True)
    id3_v23 = [("TIT2", TITLE), ("TPE1", ARTIST), ("TPE2", ALBUM_ARTIST), ("TALB", ALBUM), ("TCON", GENRE),
               ("TYER", "1999"), ("TRCK", "3/12"), ("TPOS", "1/2")]
    id3_v24 = [f for f in id3_v23 if f[0] != "TYER"] + [("TDRC", "2001-05-04")]
    vorbis = [("TITLE", TITLE), ("ARTIST", ARTIST), ("ALBUMARTIST", ALBUM_ARTIST), ("ALBUM", ALBUM), ("GENRE", GENRE),
              ("DATE", "1999"), ("TRACKNUMBER", "3"), ("TRACKTOTAL", "12"), ("DISCNUMBER", "1"), ("DISCTOTAL", "2")]
    files = {
        "mp3_id3v23_full.mp3": mp3(3, 1, id3_v23),
        "mp3_id3v24_full.mp3": mp3(4, 3, id3_v24),
        "mp3_id3v23_numeric_genre.mp3": mp3(3, 1, [("TIT2", TITLE), ("TPE1", ARTIST), ("TCON", "(17)")]),
        "flac_full.flac": flac_file(round(SECONDS / 0.0929), tags=vorbis),
        "flac_two_genres.flac": flac_file(round(SECONDS / 0.0929), tags=[("TITLE", TITLE), ("GENRE", "Jazz"), ("GENRE", "Blues")]),
        "m4a_full.m4a": m4a(("full", TITLE, ARTIST, ALBUM, False), extra_items=[
            ilst_item(b"aART", ALBUM_ARTIST.encode("utf-8"), 1),
            ilst_item(b"\xa9gen", GENRE.encode("utf-8"), 1),
            ilst_item(b"\xa9day", b"1999", 1),
            mp4_pair(b"trkn", 3, 12),
            mp4_pair(b"disk", 1, 2),
        ]),
        "wav_info.wav": wav_with_info([(b"INAM", TITLE), (b"IART", ARTIST), (b"IPRD", ALBUM), (b"IGNR", GENRE),
                                       (b"ICRD", "1999"), (b"ITRK", "3")]),
    }
    for name, data in files.items():
        with open(os.path.join(OUT_DIR, name), "wb") as f:
            f.write(data)
        print(f"{name:32s} {len(data):>9,d} bytes")


if __name__ == "__main__":
    main()
