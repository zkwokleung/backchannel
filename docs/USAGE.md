# Backchannel — Install & Use

Backchannel is a single Android app. There is no server to run, no account to create, and no
configuration beyond installing it.

## Install

**From a release APK**

1. Download the APK for your device from the project's Releases page. `arm64-v8a` is right for
   essentially every modern phone; `universal` works everywhere but is ~3× larger.
2. Optionally check it against `SHA256SUMS.txt` from the same release
   (`sha256sum backchannel-*.apk`).
3. Allow installing from your browser/file manager when Android prompts, then open the APK.

**From source**

```bash
git clone https://github.com/zkwokleung/backchannel
cd backchannel/android
./gradlew assembleDebug
adb install app/build/outputs/apk/debug/app-arm64-v8a-debug.apk
```

Requires JDK 17 and the Android SDK (compileSdk 35). No other setup.

## Updating the app

Settings → **Backchannel** shows the installed version. Tap **Check** to ask GitHub for a newer
release; the app also checks quietly once a day and marks the row when one appears. Nothing is
downloaded until you tap **Update** and confirm — the dialog shows the version, the download size
and the release notes first.

The download is checksummed against the release's `SHA256SUMS.txt` and its signing key is
compared against the installed app's before Android's installer is shown, so a corrupted or
wrongly-signed download is refused with a reason rather than a system error. Android will ask you
to allow Backchannel to install apps the first time.

**Installing restarts the app and stops playback.** Nothing is lost — positions are saved
continuously — but finish what you are listening to first.

Two things worth knowing: a build installed from `assembleDebug` cannot be updated this way (the
keys differ; uninstall it and install a release APK), and manual download from the Releases page
still works exactly as before.

## First launch

On first use the app updates its embedded yt-dlp before the first extraction. This takes a few
seconds and happens automatically — the version shipped inside the app is normally months old
and would silently return nothing. After that it re-checks once a day.

## Using it

Swipe between Channels, Watchlists, Downloads and Settings, or tap a tab in the bottom bar.

**Add a channel** — Channels tab → **+** → paste an `@handle`, a channel URL, or a `UC…` ID.
You can cancel the lookup. Once saved, the channel loads its most recent 100 uploads.
If the fetch fails, tap **Retry** on the saved channel without entering its handle again.

**Listen** — tap any video to start audio-only playback. It keeps playing with the screen off
and appears on your lock screen and in the notification shade with play/pause/skip controls. A
mini-player near the tab bar controls it from anywhere in the app. Tap it or the
notification to open the full player, and drag the player down to put it back.

**Watch** — the **⋮** menu on any video offers *Watch (video)*, or use *Watch video* from
Now Playing. In the video screen, the picture-in-picture button (or pressing Home) shrinks it to
a floating window that keeps playing.

**Watchlists** — **⋮** → *Add to watchlist* to build a queue. Playing an entry plays the whole
watchlist in order. Use **⋮** to move an entry or **Remove from watchlist** to take it out
without deleting its download. Tap **Undo** to restore its position.

**Resume** — playback position is saved continuously, and lists show how far through each video
you are. Reopen one and it picks up where you stopped; an item you played to the end is marked
finished and starts over. When the player is empty, **Continue listening** on Channels
resumes the most recent unfinished episode still in your library as a single audio item.

**Video details** — open a video's ⋮ menu in Uploads or a playlist and choose **Video details**.
Scroll the sheet to read the description. Listen or Watch starts playback. Dismissing the
sheet leaves the current player alone.

**Playlists** — open a channel and switch from **Uploads** to **Playlists**. Tap a public
playlist to see its videos in order. Use **Load more** for longer lists. Private or deleted
videos may appear as unavailable. Selecting a playlist video plays just that video.

**Refresh** — pull down or tap the refresh icon to reload the current list from the beginning.
Previously loaded lists and details are cached on the device for offline browsing.

**Save for offline** — **⋮** → *Download audio* (small) or *Download video* on any video, or
use the *Save* chip in Now Playing. Progress shows on the row and in a notification; the same
menu cancels a download in progress or removes a finished one. Saved items play from the device
with no connection, keeping resume, lock-screen controls and background playback — a saved video
also serves audio-only listening, while a saved audio track needs a connection to *Watch*.
The **Downloads** tab lists saved items and storage usage. You can retry, cancel or delete
individual downloads there. Settings → **Saved for offline** also opens this tab.

## Settings

- **Backchannel version and update** — see "Updating the app" above.
- **yt-dlp version and update** — extraction breaks when YouTube changes things. Tap **Update**
  to fetch the newest yt-dlp without reinstalling the app. Try this first if anything stops
  working.
- **Battery optimization** — Android may kill background playback on some devices. If audio
  stops when the screen is off, open this and allow Backchannel to run unrestricted.
- **Saved for offline** — opens the Downloads list and shows how much space it uses.
- **Delete all downloads** — removes every saved copy after a confirmation. Watchlists and
  playback history are untouched.

## Troubleshooting

| Symptom | Fix |
|---|---|
| "Couldn't find that channel" | Check the handle. `@veritasium`, `youtube.com/@veritasium`, and the `UC…` ID all work. |
| Channel adds but no videos appear | Update yt-dlp in Settings, then pull to refresh. |
| "Can't reach YouTube" | Connectivity. Cached channel lists still browse offline; playback needs a connection. |
| Playback stops when screen turns off | Allow unrestricted battery use (Settings → Battery optimization). |
| A video won't play | Age-restricted, members-only, and DRM-protected videos are not supported. |
| Everything broke at once | YouTube likely changed something: update yt-dlp in Settings. |
| A download failed | Tap the row to retry. "Not enough free storage" means the device is below ~200 MB free; otherwise update yt-dlp and retry. |
| Download progress notification never appears | Allow notifications for Backchannel (asked on the first download on Android 13+). The download still runs without it. |

## Your data

Channels, watchlists, playback history and the list of downloads live in a SQLite database inside
the app's private storage; saved media files sit beside it in `files/downloads`. Nothing is
uploaded anywhere. Uninstalling the app deletes all of it.
