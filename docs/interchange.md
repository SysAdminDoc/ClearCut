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

ClearCut checks the timeline first. When something would make the handoff unreliable, it blocks the export and names the problem. Otherwise it writes the file and shows a report, with any caveats listed, because the receiving editor may need some cleanup.

Tap **Share** on that report to send the file to Drive, email, Quick Share or any app that takes files. That's the easy way to get it to your computer. The file also stays in `Android/data/com.novacut.editor/files/exports/`, named after the project, and exporting the same project in the same format again replaces it.

## What each export keeps

### OpenTimelineIO

OTIO carries the most for another editor.

- Every video, overlay and audio track, including the gaps between clips. Picture tracks are written bottom layer first, the way OTIO stacks them, so another editor layers them the way ClearCut's timeline shows. Audio tracks keep their timeline order.
- Each clip's source file, trim and position, counted in frames at the project's own frame rate.
- Constant clip speed, as an OTIO `LinearTimeWarp`.
- Transitions at clip heads and tails, as OTIO transitions.
- Text overlays, on a track of their own.
- ClearCut metadata that other editors ignore but ClearCut reads back: track lock, mute, solo, visibility, volume, pan, opacity and blend mode, plus each clip's opacity, volume, blend mode, reverse flag, effects and compound clips.
- OTIO's own `enabled` flag on each track, so a track that's both hidden and muted stays switched off in editors that ignore ClearCut's metadata.

Left out: speed ramps, keyframes, masks, color grades, audio effects, captions, timeline markers, and adjustment and text tracks.

### Final Cut Pro XML

FCPXML is the narrowest export.

- The clips on the first video track, with their source files, trims and timeline positions. Empty time between clips is written as a gap.
- Constant speed and reverse, as a `timeMap` over the clip's whole source.
- The project frame rate, as a fractional frame duration (`1001/30000s` for 29.97 fps), so NTSC timelines don't drift.

ClearCut writes FCPXML 1.11, which Final Cut Pro 12 and 13 both open.

The sequence takes the project's own frame size, so a 9:16 project opens as a vertical 1080 x 1920 sequence.

Left out: every other track (audio tracks included), transitions, speed ramps, effects and everything else.

### EDL (CMX 3600)

An EDL is a list of cuts, so it carries cut decisions and little else.

- The first visible video track and the first unmuted audio track, as V and A events.
- Drop-frame timecode for 29.97 and 59.94 fps projects, and non-drop for everything else.
- The transition at the start of a clip, as a CMX 3600 dissolve: a pair of lines naming the clip it leaves and the clip it goes into. A dissolve on the first clip fades in from black. Other transition types become dissolves too.
- Speed, as an M2 line. A reversed clip gets a negative M2 rate, the way Resolve and Premiere read reverse. A speed ramp is written as its average speed.
- Clip names as `FROM CLIP NAME` comments, and the names of a clip's effects as `EFFECT NAME` comments.
- A reel name of eight characters or fewer for each source file. Files with no usable name share the `AX` reel.

Left out: other tracks, overlays, text, effect settings and color.

### ClearCut edit-decision JSON

This is ClearCut's own format, meant for scripts and tools that want the whole edit. It records every track and clip with millisecond source ranges, plus transitions, speed and speed ramps, keyframes, masks, effects, audio effects, color grades, captions with word timing, text overlays, timeline markers and the project timebase. Source files are stored as URI strings (`content://`, `file://`, `asset://`, `http://` or `https://`).

## Opening a timeline file

Open an `.otio`, `.fcpxml`, `.edl` or `.clearcut-edl.json` file with ClearCut from a file manager or a share, or pick one with **Import** on the Projects screen. A Final Cut `.fcpxmld` bundle works too, either the folder itself (**Open a Final Cut bundle folder**) or a zip of it. That covers the `.fcpxmld.zip` a Mac makes when it sends one, the zip a cloud drive makes when you download the folder, and a plain `.zip` someone renamed.

ClearCut shows a preview first. It lists the fidelity ClearCut expects, how many tracks, clips, markers, captions and text overlays it parsed, every issue it found, and any media it couldn't find. Nothing changes until you tap **Import**, which makes a new project from the timeline and opens it. Your other projects aren't touched.

A timeline from a computer usually points at files the phone doesn't have. Those clips come in offline, in their place on the timeline, and you relink each one to a file on the phone from Media Manager in the editor. A clip whose source is a web address or anything else that isn't a file on the phone comes in with no source at all, so opening a file someone sent you never makes ClearCut fetch what it names. When the preview finds a problem other than missing media, Import stays off and the preview says what's wrong.

What the preview reads from each format:

- **OTIO**: tracks, clips, gaps, transitions, constant speed, the text overlay track and ClearCut's own metadata, each at the frame rate the file records. A disabled track comes in hidden and muted, and a disabled clip is left out with a warning, leaving its time empty. A file from a schema newer than ClearCut understands is turned away with a message.
- **FCPXML**: `asset-clip`, `gap` and single-shot `clip` elements on the primary storyline, placed on one video track at the rate from the sequence format, with `timeMap` speed and reverse. Titles become text overlays with their words and timing. Anything ClearCut can't carry over yet (synced, compound and multicam clips, transitions, connected clips) is listed in the preview with how many were left out.
- **EDL**: video and audio events, dissolves (CMX 3600 pairs included), M2 speed and reverse, and clip names. An EDL doesn't record its frame rate, so the preview reads it at your default frame rate and lets you pick another, from 23.976 to 60 fps, before you import. A file that says `FCM: DROP FRAME` is read at 29.97 or 59.94, picked from its timecodes. Effect comments are reported and dropped.
- **Edit-decision JSON**: everything ClearCut wrote. A file from a newer schema version is turned away before anything is parsed.

### Final Cut bundles

A bundle is a folder holding `Info.fcpxml` and sometimes data files Final Cut keeps beside it, like object tracking. You can pick the bundle itself or the folder it sits in. ClearCut checks the whole listing before it reads a single file: at most 1,000 files and folders, 512 MB once expanded, 8 folders deep, no absolute paths, no `..`, no links and no two entries with the same name. A bundle that breaks a limit is turned away with the reason.

Only `Info.fcpxml` is read, and it goes through the same FCPXML reader and preview as a loose `.fcpxml`. A clip whose media is a file inside a picked bundle folder plays from there. Media anywhere else, such as the Mac paths Final Cut writes, comes in offline for relinking and is never opened. Nothing in a zip is extracted past `Info.fcpxml`, so media kept inside a zipped bundle comes in offline too, and the preview tells you to unzip it and pick the folder instead. Files in the bundle that the timeline doesn't use are named in the preview, so you know they didn't come along.

## Checking an OTIO export on a computer

The repository has a script that reads ClearCut's OTIO files with the official OpenTimelineIO adapter:

```bash
python -m pip install -r scripts/requirements.txt
python scripts/verify_otio_exports.py path/to/exports
```
