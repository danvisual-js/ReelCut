# ReelCut

A personal Android video editor for social clips. Editing and rendering run on
the phone: no server, no subscription.

## What it does

- **Projects** saved on the phone; reopen and keep editing any time.
- **Add media from anywhere, together:** phone gallery, Google Drive (built-in
  browser with several accounts, search, date/size/shared/folder filters), links
  (public Drive links or direct file URLs) and other storage apps (Dropbox,
  OneDrive…). Picks from every source collect in one tray. Add more any time
  with **+** at the end of the timeline. Cloud videos download in the background.
- **Live preview of the exact output:** captions, title, music and cuts play
  before anything is rendered. The preview and the export use the same
  Media3 composition.
- **Timeline:** drag to scrub, pinch to zoom, playhead in the middle. Tap a clip
  to split, trim (drag the white edges or use sliders), change speed, mute,
  duplicate, reorder or delete. Tap the music to set volumes, song start, fades,
  ducking under speech and beat sync. Undo/redo.
- **Auto-cut:** remove all pauses or only "dead moments" (quiet *and* still).
- **Captions:** written on the phone by Whisper, in 11 languages; four styles,
  adjustable position, editable line by line; burn in or export as .srt.
- **AI suggestions:** pick the platform (Reels, TikTok, Shorts, YouTube, Feed,
  Square), then trim to its ideal length using the liveliest moments, open with
  the strongest line, generate an intro title and snap cuts to the beat. With an
  Anthropic API key in Settings, Claude improves these from the transcript.
- **Templates:** Fast bursts, Slow & mellow, Punch-in talk, Top 3 countdown,
  Beat-drop reveal, Day-in-the-life.
- **Music:** free Creative Commons / public-domain library (Openverse) or your
  own files; beat detection on the phone.
- **Export settings:** platform, 720p/1080p/4K, 24/30/60 fps, quality, H.264 or
  HEVC, captions burned in / .srt / none. Renders in the background with a
  notification and saves to `Movies/ReelCut`.

## Install

1. On your phone, open this repository's **Releases → ReelCut (latest build)**.
2. Download **ReelCut.apk** and open it. Allow installs from your browser once.

Every push to `main` rebuilds the APK; installing a newer one updates the app in
place.

## Google Drive setup (one time)

The in-app Drive browser needs an OAuth client in Google Cloud:

1. Create a project, enable **Google Drive API**.
2. Google Auth Platform: External audience, add your Google accounts as test
   users, add the `drive.readonly` scope.
3. Create an **Android** client: package `com.reelcut.app`, SHA-1
   `BB:68:26:FE:BD:AC:55:20:31:BC:FC:22:BF:7B:07:AE:D3:51:5B:70`.

No client ID goes in the app; Google matches the package and signing key.

## Notes

- The signing key in `signing/` is a fixed, non-secret key so builds can update
  each other. Don't use it for a Play Store release.
- Requires Android 10+ on a 64-bit phone.
