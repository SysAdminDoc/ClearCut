# Timeline interchange

Checked against ClearCut v3.82.0 on December 24, 2026.

ClearCut can hand an edit to another editor as a timeline file instead of a rendered video. The other editor relinks the timeline to its own copies of your media, so the file carries cut decisions, not pictures.

## Formats

| Format | File | Version written | Fidelity ClearCut expects |
| --- | --- | --- | --- |
| OpenTimelineIO | `.otio` | Schema 0.15. Files from adapters 0.15 and 0.16 are read | Excellent |
| Final Cut Pro XML | `.fcpxml` | 1.11 | Good |
| Edit decision list | `.edl` | CMX 3600 | Limited |
| ClearCut edit-decision JSON | `.clearcut-edl.json` | `com.clearcut.edit-decision` v1 | Excellent |

ClearCut doesn't read or write AAF.

## Exporting a timeline

Open the export sheet and scroll to **Timeline Exchange**. There's a button for each format: **OTIO**, **FCPXML**, **EDL** and **Edit JSON**.

ClearCut checks the timeline first. When something would make the handoff unreliable, it blocks the export and names the problem. When it writes the file with caveats, it says so and lists them, because the receiving editor may need some cleanup.

The file is named after the project and saved to `Android/data/com.novacut.editor/files/exports/` on the phone's shared storage. Android 11 and later keep most file managers out of that folder, so the easiest way to get the file off the phone is to connect it to a computer over USB and copy it from there.

## What each export keeps

### OpenTimelineIO

OTIO carries the most for another editor.

- Every video, overlay and audio track, including the gaps between clips.
- Each clip's source file, trim and position, counted in frames at the project's own frame rate.
- Constant clip speed, as an OTIO `LinearTimeWarp`.
- Transitions at clip heads and tails, as OTIO transitions.
- Text overlays, on a track of their own.
- ClearCut metadata that other editors ignore but ClearCut reads back: track lock, mute, solo, visibility, volume, pan, opacity and blend mode, plus each clip's opacity, volume, blend mode, reverse flag, effects and compound clips.

Left out: speed ramps, keyframes, masks, color grades, audio effects, captions, timeline markers, and adjustment and text tracks.

### Final Cut Pro XML

FCPXML is the narrowest export.

- The clips on the first video track, with their source files, trims and timeline positions.
- The project frame rate, as a fractional frame duration (`1001/30000s` for 29.97 fps), so NTSC timelines don't drift.

Left out: every other track (audio tracks included), transitions, speed, effects and everything else. The sequence format is always written as 1920 x 1080, whatever the project's size.

### EDL (CMX 3600)

An EDL is a list of cuts, so it carries cut decisions and little else.

- The first visible video track and the first unmuted audio track, as V and A events.
- Drop-frame timecode for 29.97 and 59.94 fps projects, and non-drop for everything else.
- The transition at the start of a clip, as a dissolve of the same length. Other transition types become dissolves too.
- Speed, as an M2 line. A speed ramp is written as its average speed.
- Clip names as `FROM CLIP NAME` comments, and the names of a clip's effects as `EFFECT NAME` comments.
- A reel name of eight characters or fewer for each source file. Files with no usable name share the `AX` reel.

Left out: other tracks, overlays, text, effect settings and color.

### ClearCut edit-decision JSON

This is ClearCut's own format, meant for scripts and tools that want the whole edit. It records every track and clip with millisecond source ranges, plus transitions, speed and speed ramps, keyframes, masks, effects, audio effects, color grades, captions with word timing, text overlays, timeline markers and the project timebase. Source files are stored as URI strings (`content://`, `file://`, `asset://`, `http://` or `https://`).

## Opening a timeline file

When you open an `.otio`, `.fcpxml`, `.edl` or `.clearcut-edl.json` file with ClearCut, from a file manager or a share, the Projects screen shows a guarded import preview. It lists the fidelity ClearCut expects, how many tracks, clips, markers, captions and text overlays it parsed, every issue it found, and any media it couldn't locate.

The preview never changes a project. ClearCut can't apply an imported timeline to a project yet, so for now the preview tells you what an import would bring in.

What the preview reads from each format:

- **OTIO**: tracks, clips, gaps, transitions, constant speed, the text overlay track and ClearCut's own metadata, each at the frame rate the file records. A file from a schema newer than ClearCut understands is turned away with a message.
- **FCPXML**: `asset-clip` and `gap` elements on the primary storyline, placed on one video track at the rate from the sequence format. Transitions are reported and dropped. Other storyline elements, like titles or multicam clips, are skipped.
- **EDL**: video and audio events, dissolves, M2 speed and clip names. Timecode is read at 30 fps unless the file says `FCM: DROP FRAME`, in which case ClearCut picks 29.97 or 59.94 from the timecodes. Effect comments are reported and dropped.
- **Edit-decision JSON**: everything ClearCut wrote. A file from a newer schema version is turned away before anything is parsed.

## Checking an OTIO export on a computer

The repository has a script that reads ClearCut's OTIO files with the official OpenTimelineIO adapter:

```bash
python -m pip install -r scripts/requirements.txt
python scripts/verify_otio_exports.py path/to/exports
```
