# Export

Checked against ClearCut v3.82.0 on December 24, 2026.

Tap **Export** in the editor to open the export sheet. Pick a preset or set the output yourself, then start the export. It keeps running in the background with a progress notification you can cancel from. Finished files go to `Movies/ClearCut` for video, `Music/ClearCut` for audio and `Pictures/ClearCut` for GIFs and still frames.

## Platform presets

A preset sets the resolution, shape, frame rate and codec in one tap. YouTube 1080p and TikTok sit at the top of the sheet, and the rest are under the overflow.

| Preset | Size | Shape | Frame rate | Codec |
| --- | --- | --- | --- | --- |
| YouTube 1080p | 1080p | 16:9 | 30 | H.264 |
| YouTube 4K | 4K | 16:9 | 30 | HEVC |
| TikTok | 1080p | 9:16 | 30 | H.264 |
| Instagram Feed | 1080p | 1:1 | 30 | H.264 |
| Instagram Reels | 1080p | 9:16 | 30 | H.264 |
| Instagram Story | 1080p | 9:16 | 30 | H.264 |
| Twitter/X | 1080p | 16:9 | 30 | H.264 |
| LinkedIn | 1080p | 16:9 | 30 | H.264 |
| Threads | 1080p | 9:16 | 30 | H.264 |

When a preset's shape differs from your project's, the sheet tells you before export how the frame will change.

Every preset export has to be a stream-safe MP4, with the index (the `moov` box) ahead of the media data so a platform can start playing it before the upload finishes. A preset export that comes out any other way is rejected. Custom exports make no stream-safe promise.

ClearCut doesn't upload anything. When an export finishes, you can open it in another app through Android's share sheet, with suggested post text and a reminder about disclosing AI use.

## Custom settings

- **Resolution**: 480p, 720p, 1080p, 1440p or 4K.
- **Shape**: 16:9, 9:16, 1:1, 4:3, 3:4, 4:5 or 21:9.
- **Frame rate**: 24, 30 or 60 fps. The next release adds 25 and 50, and starts each export at the project's own rate.
- **Codec**: H.264 works on every phone. HEVC, AV1 and VP9 show up only when the phone has a hardware encoder for them.
- **Quality**: Small File, Balanced or Best Quality, which set the video bitrate.
- **Audio**: AAC, at 256 kbps unless a file-size target needs less. Audio-only and stem exports can also be WAV or Opus (see below). FLAC isn't offered, because none of the containers ClearCut writes can hold it.
- **Keyframe interval**: `Automatic` uses 1 second and lets Fast Trim keep the source's keyframes. A fixed 0.5, 1, 2 or 4 seconds re-encodes the whole video, so Fast Trim and smart trim are off for it. Shorter spacing seeks faster and leaves less to re-encode when the file is trimmed again. Longer spacing puts more of the bitrate into the picture. Platform presets offer 2 seconds or less.
- **Constant frame rate**: turns variable-frame-rate phone footage into a steady rate before the render.
- **Range**: export part of the timeline instead of all of it.
- **File name**: a template with `{name}`, `{date}`, `{time}`, `{res}`, `{codec}`, `{fps}`, `{preset}` and `{duration}`.

Video bitrate by quality, in megabits per second:

| Resolution | Small File | Balanced | Best Quality |
| --- | --- | --- | --- |
| 480p | 2 | 4 | 6 |
| 720p | 4 | 6 | 10 |
| 1080p | 6 | 12 | 20 |
| 1440p | 12 | 25 | 40 |
| 4K | 25 | 50 | 80 |

### File-size targets

Instead of a quality level, you can aim for a file size. ClearCut works out the bitrate from the timeline's length, keeps 2% for the container, and lowers the audio bitrate before the video when the target is tight. The targets are Discord (8, 25 or 100 MB), Gmail (25 MB), Telegram (50 MB), WhatsApp (16 MB) and Twitter/X (512 MB). Video never drops below 250 kbps, so a very long timeline can still come out over a small target.

### Containers

Video exports are MP4. Turn on **Transparent Background** to get a WebM file with VP9 and an alpha channel instead, for overlays and stingers.

## Other kinds of export

- **Audio only**: one file mixing every audible track, with no video track in it. `AAC` writes an `.m4a`. `WAV` writes an uncompressed `.wav` holding exactly the mix the AAC encoder would get, with every mixer setting already applied. `Opus` writes a small `.ogg` and shows up on Android 10 and later, where phones have an Opus encoder. WAV and Ogg files don't carry the source's metadata, and all three land in the Music folder.
- **Stems**: one file per audible track, in the format picked under `Audio Codec`.
- **GIF**: 10, 15 or 20 fps, at a width of 320, 480 or 640 pixels.
- **Frame capture**: the frame at the playhead as PNG, or JPEG for a smaller file.
- **Contact sheet**: a grid of frames from the timeline, 2 to 6 columns wide.
- **Subtitles**: SRT, WebVTT or ASS beside the video.
- **Captions in the picture**: captions you write or import in the Captions panel are drawn into the video during the export, in the style, size and place the preview shows. Turn off `Captions in the Picture` to leave the picture clean. They're part of the main encode, so they keep the codec you picked and stay HDR with Keep HDR on.
- **Chapters**: your timeline markers written into the file as chapters, named after each marker's label.
- **Watermark**: an image in one of the four corners or the center, with its own opacity and a size from 5% to 50% of the frame.
- **Scrub source metadata**: removes the source's timestamps, orientation, location and stream tags from the file.
- **Batch export**: queue several presets or source-file trims and run them in order. You can reorder, pause or cancel the queue, and it can resume after an interruption without redoing finished files.
- **Timeline files**: OTIO, FCPXML, EDL and ClearCut's edit-decision JSON. See [Timeline interchange](interchange.md).

## Fast Trim and smart trim

When the timeline is untouched footage from one file, cut into one or more pieces with no effects or overlays, **Fast Trim** copies the original frames without re-encoding anything. A copy can only start on a keyframe. Each piece starts at the keyframe at or before your trim point, which on phone footage can be a second or more early.

The **Cut edges** card under the Fast Trim switch shows the first and last frame the export will write and where each cut really lands. If a copied cut would start early, the card says by how much, and **Cut exactly** turns Fast Trim off for that export. Your trim doesn't change.

With Fast Trim off, a single trimmed piece of an MP4 file gets a smart trim instead. ClearCut re-encodes only the frames around each cut and copies the rest, so the cuts land exactly and the copied part keeps its original quality. The sheet says whether it used a smart trim or a full render, and why.

Under the trim fields on the timeline, **Previous sync frame** and **Next sync frame** move the playhead to the clip's keyframes, so you can trim where a copy starts exactly.

## HDR

Each project has its own color setting. An SDR project tone-maps HDR clips. **Keep HDR** delivers HLG or PQ to match the footage, with HEVC, AV1 or VP9 on an encoder that reports HDR editing support. Anything that can't stay HDR stops the export before it starts, instead of falling back quietly. That covers SDR clips or gaps on the video track, stacked HDR tracks, H.264, overlays that only render in SDR and a graphics driver that can't sample HDR.

## Before the export starts

ClearCut lists anything that won't come out the way the timeline shows it, and waits for you to accept it. Examples are a reversed clip that will export playing forward and audio that will be resampled. Accepting is recorded in export history.

## The check after every export

When the file is written, ClearCut reads it back and compares it with what you asked for:

- The file exists and isn't empty, and it has tracks.
- Video is present when it should be, and absent from audio-only and stem exports. Audio is present when it should be.
- The length is no more than 2 seconds short of the timeline.
- The video and audio codecs.
- The picture size, the way a player shows it.
- The frame rate, within half a frame per second.
- The container (MP4, WebM, WAV or Ogg), read from the file's first bytes.
- For presets, the stream-safe layout.
- With a fixed keyframe interval, the longest gap between keyframes in the file, within half the setting. Encoders are free to ignore the request, so the history row shows the spacing the file really has.

Export history shows one verdict per file.

| Verdict | Meaning |
| --- | --- |
| Checked: matches what you asked for | Everything above matched |
| Checked: made with a fallback encoder or path | It matches, but a fallback made it |
| Checked: differs from what you asked for | Something came out different, and the line under it says what |
| Checked: has the differences you accepted before exporting | It differs only in the ways you accepted up front |
| Checked: the file didn't pass | The file is unusable, with the reason |
| Not checked against what you asked for | An older history entry from before the check existed |

When an export fails, the error card names the stage that failed and what to try, and **Copy report** puts the details on the clipboard for a bug report.
