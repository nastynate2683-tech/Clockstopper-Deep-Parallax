# Clockstopper Deep Parallax

A clean-room native Android live-wallpaper project, kept separate from April.

## Design priorities
- Smoothness first, depth second, visual impact third.
- Phone tilt is the input: no automatic drift or idle animation.
- Motion is app-scoped, reversible, and has a clear off switch.
- Preserve image proportions: fill by cropping excess, never squeeze.
- Target Moto G Play (2024) first; keep GPU and memory budgets conservative.

## Current prototype
- Native Kotlin Android live-wallpaper service.
- Choose a wallpaper image through Android's document picker.
- Optionally choose a matching grayscale depth map (white = near, black = far).
- Generate a depth map from one photo in the paint screen using the MiDaS Small model (first use downloads an approximately 33 MB model; inference runs locally).
- A subdivided bitmap mesh uses depth-map luminance to offset vertices as the phone tilts.
- Accelerometer input is smoothed; motion can be disabled and strength adjusted.
- If no depth map is selected, the wallpaper falls back to simple image-pan parallax.
- No global overlays, accessibility service, global setting changes, or automatic drift.

## Depth-map guidance
Use a grayscale image matching the composition of the wallpaper. Keep important foreground objects bright and background regions dark. The current mesh renderer is a lightweight approximation: it warps a single image surface and does not yet create true occlusion, independent cutouts, glass refraction, or particles. Depth maps with abrupt edges may show mesh stretching; use soft transitions.

## Build and install
GitHub Actions builds a debug APK on pushes to `main`. Open the latest successful run, download its `Clockstopper-Deep-Parallax-debug` artifact, extract the ZIP, and install `app-debug.apk` on Android. Android may ask permission to install apps from the browser or file manager used to open the APK.

## Next milestones
- [x] Native live-wallpaper shell
- [x] Image selection and saved URI permission
- [x] Tilt enable/disable and strength setting
- [x] Optional depth-map import
- [x] Depth-driven mesh displacement prototype
- [x] User-guided transparent object cutouts and independently offset object layers (initial implementation)
- [x] Background plate reconstruction using local diffusion-style hole filling (quality requires visual testing)
- [ ] Depth-aware object ordering, robust inpainting and device profiling
- [ ] Glass fragments, refraction and restrained particles
- [ ] Device profiling and low-power tuning

Project code is intended to be MIT-licensed. Third-party models, assets and libraries will be tracked with their own licenses and attribution.


## Automatic depth model attribution

Automatic depth generation uses the MiDaS Small v2.1 model distributed by the LiteRT Community under the MIT license. The model is downloaded once to app-private storage from Hugging Face. Input images are processed locally on-device; the app does not upload photos. Model card and preprocessing details: https://huggingface.co/litert-community/MiDaS-small


## Current renderer scope and validation notes

The current renderer still displaces a single bitmap mesh using sampled depth values. It does not yet create independent object cutouts, reconstruct occluded background pixels, or provide true per-object occlusion. Automatic MiDaS depth inference validates the expected 1x256x256x3 input and 1x256x256 output tensor shapes before running. The model card reports the classic TFLite GPU delegate path on Pixel 8a; XNNPACK declines this fp16 graph, so the app's non-XNNPACK CPU fallback is a compatibility fallback only and is not claimed to be performant on low-end phones. Device-specific inference must be measured on the target Moto before enabling it by default.

Object segmentation research: MediaPipe Image Segmenter supports category/confidence masks for selected semantic classes, while Interactive Segmenter can isolate a user-selected object from positive/negative strokes. These are different from automatic instance segmentation of every object in a photograph; the product UI should make that distinction clear.


## Interactive object layers (development branch)

The development branch adds a user-guided object cutout flow using Google's MediaPipe Interactive Segmenter / MagicTouch. Users tap positive points inside an object and optional negative points in the background; the app creates a transparent PNG layer and rebuilds a background plate from the combined object masks. Additional objects can be added as separate transparent layers. The live wallpaper draws the reconstructed plate and each cutout with different tilt multipliers while preserving the existing three controls.

The MagicTouch task model is downloaded on first use to app-private storage and SHA-256 verified. Segmentation runs locally; the image is not uploaded. The background reconstruction is a lightweight diffusion-style fill, not professional semantic inpainting, so large removed objects or complex textures may show smearing. The feature is a development build and has not yet been validated on the Moto G Play 2026. The older single-image renderer remains as the fallback when no object layers exist.

Model source and documentation:
- MediaPipe Interactive Segmenter: https://developers.google.com/edge/mediapipe/solutions/vision/interactive_segmenter
- MagicTouch model bundle: https://huggingface.co/litert-community/MediaPipe-InteractiveSegmenter-MagicTouch
- Model license: Apache License 2.0.


## Current development branch: independent object parallax

The development branch now includes:
- Brush-style positive and negative point strokes for interactive object segmentation, with undo/redo and a colored cutout review overlay.
- Soft confidence-mask edges and a lightweight local background reconstruction pass. This is not semantic generative inpainting; complex or large removed objects can still leave visible smearing.
- Multiple saved transparent object layers, front-to-back ordering, and a per-object movement-distance control.
- A reconstructed background plate, independent gyro travel for each object plane, and a small tilt-linked perspective scale.
- Named scene snapshots stored locally on the device, including image/depth references, layer order, layer movement, and the existing three global controls.
- The original single-image depth mesh remains the fallback when no object-layer project is active.

This is still a layered 2.5D parallax renderer, not a full polygonal 3D reconstruction. The branch has passed cloud compilation for earlier revisions; the latest combined feature build and on-device performance, model download, mask quality, and Moto G Play 2026 compatibility still require validation.
