# ReelCut

A personal Android video editor for social clips. Everything runs on the phone:
no server, no upload, no subscription.

## What it does

- **Merge** any number of clips in the order you choose, from your gallery, Google Drive / Dropbox / OneDrive (via the file picker), or a link
- **Auto-cut** pauses (talking videos) or "dead moments" (quiet *and* still)
- **Reframe** to 9:16, 1:1, 4:5, 16:9 or keep the original shape (up to 1080p)
- **Captions** written on-device by Whisper, which you can edit before rendering
- **Intro title** over the opening seconds
- **Music** looped under the video, with separate volume for music and your audio
- Saves to `Movies/ReelCut` and shares straight to Instagram

Handles multi-GB phone videos because it uses the phone's hardware encoder
(Media3 Transformer) rather than software processing.

## Install

1. Open this repository's **Releases → ReelCut (latest build)** on your phone.
2. Download **ReelCut.apk** and open it.
3. Android will ask to allow installs from your browser; allow it once.

Every push to `main` rebuilds the APK. Installing a newer one updates the app
in place and keeps your settings.

The first time you turn captions on, the app downloads the Whisper model
(about 57 MB). After that, captions work offline.

## Notes

- The signing key in `signing/` is a fixed, non-secret key so builds can update
  each other. Don't use it for a Play Store release.
- Keep the app open while it renders. Android may pause it in the background.
- Requires Android 10+ on a 64-bit phone.
