# Effects and color

Checked against ClearCut v3.82.0 on December 24, 2026.

Effects, transitions and color tools all run on the GPU as OpenGL ES 3.0 shaders. Select a clip and open **Effects** in the bottom bar to add them.

## Video effects

There are 38 video effects in five groups. Most have sliders, and each one can be switched off without removing it.

| Group | Effects |
| --- | --- |
| Color | Brightness, Contrast, Exposure, Gamma, Highlights, Saturation, Shadows, Temperature, Tint, Vibrance |
| Filters | Cool Tone, Cyberpunk, Film Grain, Grayscale, Invert, Light Leak, Noir, Posterize, Sepia, Sharpen, VHS/Retro, Vignette, Vintage, Warm Tone |
| Blur | Gaussian Blur, Mosaic, Motion Blur, Radial Blur, Tilt Shift, Tracked Mosaic |
| Distortion | Chromatic Aberration, Fisheye, Glitch, Mirror, Pixelate, Wave |
| Keying | Chroma Key, BG Removal |

Speed and Reverse live in the same list under Speed. Speed runs from 0.1x to 100x, with ramp curves and 14 presets.

A few notes on specific effects:

- **Chroma Key** keys in YCbCr with a soft edge and removes green or blue spill.
- **BG Removal** uses the MediaPipe selfie segmentation model, which you download once from Settings.
- **Film Grain** is heavier in shadows than in highlights and moves from frame to frame.
- **Tracked Mosaic** pixelates a tracked object as it moves, for hiding a face or a license plate.

Effects on an adjustment track apply to every clip under them, for as long as the adjustment clip lasts. One that covers only part of a clip changes just that stretch, in the preview and the export.

## Transitions

There are 37 transitions, set on the start or end of a clip with their own length and easing.

Dissolve, Fade to Black, Fade to White, Wipe Left, Wipe Right, Wipe Up, Wipe Down, Slide Left, Slide Right, Zoom In, Zoom Out, Spin, Flip, Cube, Ripple, Pixelate, Directional Warp, Wind, Morph, Glitch, Circle Open, Cross Zoom, Dreamy, Heart, Swirl, Door Open, Burn, Radial Wipe, Mosaic Reveal, Bounce, Lens Flare, Page Curl, Cross Warp, Angular, Kaleidoscope, Squares Wire and Color Phase.

## Blend modes and opacity

Clips and tracks each have an opacity and one of 18 blend modes: Normal, Multiply, Screen, Overlay, Darken, Lighten, Color Dodge, Color Burn, Hard Light, Soft Light, Difference, Exclusion, Hue, Saturation, Color, Luminosity, Add and Subtract.

Opacity carries through to the export. Blend modes are approximated in the export, since Media3's compositor only exposes alpha and transforms, so each mode renders as its own distinct look without matching a desktop editor's math pixel for pixel.

## Masks

A clip can have rectangle, ellipse, freehand, linear gradient and radial gradient masks. Each mask has feather, expansion, opacity and an invert switch, and its shape can be keyframed. **Track to Motion** makes a mask follow a tracked point.

## Keyframes

Position, scale, rotation, opacity and volume can be keyframed, with 12 easing curves: linear, ease in, ease out, ease in-out, spring, bounce, elastic, back, circular, expo, sine and cubic.

## Color grading

Open **Color Grade** on a selected clip.

- **Wheels** for lift, gamma, gain and offset, each per channel.
- **Curves** for master, red, green and blue.
- **HSL qualifier** to pick a range of hue, saturation and lightness with a soft edge, then shift that range's hue, saturation and lightness.
- **LUTs** in `.cube` or `.3dl` format, up to 32 MB, with an intensity slider. Imported LUTs are copied into ClearCut's own storage.
- **Color match** brings one clip's look closer to a reference clip with a per-channel gamma correction.
- **Auto Color** sets brightness, contrast, saturation and temperature from the clip's histogram.

### Scopes

The histogram, waveform and vectorscope read the selected clip's frame at the playhead. They show the source as it was shot, before your grade is applied, so use them to judge the footage you started with rather than the finished look.

## Saving and sharing looks

- Copy a clip's effects and paste them onto another clip.
- Mark effects as favorites. ClearCut also keeps a list of the ones you used recently.
- Export a clip's effects as an `.ncfx` file to share them. A LUT the effects use travels inside the file, and importing it installs the LUT into ClearCut's own storage.
- Import `.ncstyle` packs of caption and text styles into the style gallery.

Before ClearCut installs a shared pack, it checks the pack's format version, the app version it needs, the capabilities it asks for and its file hashes. A pack that fails any of those is refused before anything is installed.

To see everything you've installed, open **Settings > Installed packs**. Templates, saved effects, caption style packs, LUTs, fonts and the stabilization profile are listed by type with their version, origin, hash, what they need and whether a rollback copy is kept. **Remove** acts right away and offers **Undo**. A removed pack stays listed with **Restore** while its copy is kept, and a style pack, LUT or font you replaced by importing it again can go back one version with **Restore previous**.

## Stabilization profiles

`Stabilize` in AI Tools measures camera shake from the clip itself and counters it with a small crop. Its settings can be kept as a profile. `Export profile` saves an `.ncstabilization` file and `Import profile` reads one back. You see what a profile holds before it's used, and nothing changes until you tap `Activate profile`. A profile file opened from another app gets the same review on the Projects screen.

`Import profile` also reads Gyroflow project files (`.gyroflow`, format v4 and older). ClearCut turns the project's lens, sync, smoothing and zoom settings into an ordinary profile and lists anything it had to leave out:

- Smoothness and the smoothing time become ClearCut's smoothing strength and window. Gyroflow smooths camera rotation from gyro data, while ClearCut smooths the shift it sees in the picture, so expect a close result rather than an identical one.
- The zoom limit becomes a fixed crop, up to 130%.
- The sync points become one offset, their median.
- The lens name, focal length and first two distortion terms are kept with the stabilization. ClearCut doesn't undistort the picture.
- Gyro data saved in the project is left out, and so are file paths and export settings.

A project is refused, with a reason code in the dialog, when it carries script content, uses a format newer than v4 or holds a value outside Gyroflow's own ranges. It's also refused when it relies on something ClearCut can't reproduce, like horizon lock, a projection other than rectilinear, a digital or stretched lens, an extra rotation or offset, or animated framing. Turn those off in Gyroflow and export the project again. Files over 8 MB are refused too, so export the project without gyro data.

ClearCut reads Gyroflow's file format to bring your settings over and doesn't include any of its code. [Gyroflow](https://github.com/gyroflow/gyroflow) is GPL-3.0 software made by its contributors.
