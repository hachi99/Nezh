# Java Apple Lossless Decoder (core only)

Nezh decodes ALAC in Java, on devices without an ALAC decoder of their own, with the decoding core
of the Java Apple Lossless Decoder.

- Project: https://github.com/soiaf/Java-Apple-Lossless-decoder
- Commit: `afd5bf30ba51a80835f1eb4797c0bfe434e112de` (2014-04-19). It includes pull request #1 by
  Denis Tulskiy (merged 2011-04-10), whose changes are part of `AlacDecodeUtils.java` and
  `AlacFile.java`.
- Authors as the project states them: Peter McQuillan (copyright headers, `license.txt`), a port of
  the ALAC decoder by David Hammerton (`license.txt`, `README`); contributions by Denis Tulskiy
  (`README`, Git history).
- License: `license.txt` in this folder, byte-identical to the project's. Every source file keeps
  its original header.

## Files

In `app/src/main/java/com/beatofthedrum/alacdecoder/`:

| File | Origin | Git blob at afd5bf30 | State in Nezh |
|---|---|---|---|
| `AlacDecodeUtils.java` | project | `a60c441aa3c070015fca6461ab6607f0b61e7ae1` | **Modified** (see `NEZH-CHANGES.md`) |
| `AlacFile.java` | project | `28c585ecf07d8a8df7f7577d9901733d851683f3` | Unmodified |
| `LeadingZeros.java` | project | `42885572d097c4c647e6641ef41f419f74568b95` | Unmodified |
| `Defines.java` | project | `d8bce790cf4e490332855e1e1da0971b67490f98` | Unmodified |
| `AlacPacketDecoder.java` | **Nezh** | - | Written for Nezh (adapter, validation) |

In this folder: `license.txt` (blob `9ac2e025a71eebedbb30b5bd72ff81b158107954`) and `README` (blob
`f7372bea5c64d9d727128e34709b18c871404e37`) of the project, unmodified; `LICENSE-Hammerton.txt`
(David Hammerton's notice for the original decoder, see below); `NEZH-CHANGES.md` and
`nezh-changes.diff` (Nezh's changes to `AlacDecodeUtils.java`); this file.

Unmodified files are byte-identical to their blobs (`git hash-object` of the file equals the blob
id; `.gitattributes` keeps their CRLF line endings).

These four classes are the closure of the decoding code (`AlacDecodeUtils` uses only `AlacFile`,
`LeadingZeros` and `Defines`). Not included: the project's MP4/QuickTime parser, file and stream
classes, WAV writer and demo (`AlacUtils`, `AlacContext`, `DemuxUtils`, `DemuxResT`, `QTMovieT`,
`SampleInfo`, `SampleDuration`, `StreamUtils`, `MyStream`, `AlacInputStream`, `ChunkInfo`,
`DecodeResult`, `WavWriter`, `DecoderDemo`). In Nezh, Media3 reads the container, extracts the
packets and seeks.

The license text is also in `app/src/main/assets/licenses/BSD-java-alac-decoder.txt` (same bytes),
shown in the app under Carpetas → "Aviso de licencias".

David Hammerton's notice: the project's files mention his copyright (`license.txt`, line 3) but do
not contain the notice under which he published his original decoder. Nezh keeps that notice, in
full, in `LICENSE-Hammerton.txt` (copyright, permission, condition and disclaimer), separate from
the Java project's BSD license in `license.txt`; the app shows both, each as its own entry, under
Carpetas → "Aviso de licencias" (`app/src/main/assets/licenses/Hammerton-ALAC-decoder.txt` and
`BSD-java-alac-decoder.txt`, same bytes as the files here).
