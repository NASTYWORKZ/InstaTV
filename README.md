# InstaTV

Watch Instagram Reels on your TV with just the remote.

InstaTV is an unofficial Instagram client for **Android TV, Google TV and Amazon Fire TV**. Reels play full screen in a vertical column, and a soft colour glow from the video fills the sides. Comments, likes, saves and your collections are each one button press away.

> **Unofficial.** InstaTV is not affiliated with, endorsed by or connected to Instagram or Meta. It talks to Instagram's website the way a browser does, which Instagram's terms of use do not allow for third-party apps. Use it at your own risk; Instagram could limit or lock an account that uses it.

## Features

- **Native playback** with adaptive buffering. Select Auto, 720p, 1080p or Data saver. Available resolutions depend on the source and device.
- **Watch history** lists up to 60 recently watched reels. Reopen the app to continue an unfinished reel. Clear history from the History panel or disable it in Settings.
- **Search** for Instagram accounts and play their available videos. The app checks up to 24 links from the account’s visible Reels grid. Availability depends on your Instagram session.
- **Comments**, including GIFs and stickers. Like a comment with OK or use the buttons to like and save the reel.
- **Liked videos and saved collections** play as lists. Back returns to the feed.
- **Viewing options** include adjustable glow brightness, intensity and response, a minimal view, automatic advance or looping, and a sleep timer from 15 to 120 minutes.
- **Automatic updates** download newer GitHub releases and open the TV installer for confirmation.

## Remote controls

| Button | Watching | In a side panel |
|---|---|---|
| **Up / Down** | Previous / next reel | Move up and down |
| **Right** | Show creator, caption, playback progress, comments and actions | Move along the buttons; closes the menu |
| **Left** | Open the menu | Closes the comments panel from its first button |
| **OK** | Pause / play. Double-press to like | Select |
| **Back** | Back / exit | Close the panel |
| **Hold OK** (or Menu) | Seek with Left / Right in five-second steps. OK to finish | |
| Media keys | Play/pause, rewind / fast-forward seek, previous / next change reel | |

Open **Left → Settings** and press OK on a setting to cycle through its choices. Back returns to the menu. The sleep timer ends playback and closes InstaTV.

## Install

Works on Android TV / Google TV 7.1 or newer and Fire TV (Fire OS 6 or newer). There's one APK for all of them.

1. Download `InstaTV-1.2.2.apk` from the [latest release](../../releases/latest).
2. Sideload it:
   - **Fire TV:** install the *Downloader* app, turn on *Settings → My Fire TV → Developer options → Install unknown apps* for Downloader, then open the APK's download link in Downloader.
   - **Android / Google TV:** use *Downloader*, *Send Files to TV*, or a file manager, and allow installs from that app when asked.
   - **From a computer:** turn on network debugging on the TV, then run `adb connect <tv-ip>:5555` and `adb install -r InstaTV-1.2.2.apk`.
3. Open InstaTV and log in on Instagram's own login page. Use the on-screen pointer to select the fields and type with the TV keyboard. If your phone works as a remote for the TV (the Google TV or Fire TV app), you can type with your phone instead.

If you usually sign in through Facebook, press **Menu** on the login screen for a QR code that opens Instagram's password recovery page on your phone. The code does not transfer your login. Instagram may also ask for a verification code.

## Switching profiles

Open **Left > Switch profile**. Choose another account if Instagram lists it. If it only shows your current account, select **Add another profile** on a TV that supports separate browser profiles. Sign in with the second account's Instagram username instead of the shared email address. Press Back to return to the first profile if you cancel.

InstaTV remembers the last TV profile you selected. Watch history is stored separately for each Instagram account. Anyone with access to the TV can use its signed-in profiles.

## Updating

Public builds from 1.2.1 onward can download updates automatically. If you have an older version, install the latest public APK manually once. Before installation, InstaTV checks the download against GitHub’s SHA-256 digest and verifies the app ID, version and signing certificate before opening the system installer. Allow installs from InstaTV if prompted, then confirm **Install**. On Fire TV, the permission may be under **My Fire TV → Developer options → Install unknown apps**.

To retry or update manually, open **Left → Settings → Check for updates** (shown as **Install** when a newer version is known). Development builds only check for releases. Their signing key differs from the public APK, so switching requires uninstalling the development build, which clears local data and signs you out.

## Privacy

- Your password is typed into Instagram's own login page. InstaTV never reads, stores or sends it anywhere.
- Your session stays in the app's built-in browser. Account searches and playback requests go to Instagram. Images and videos load from their media hosts.
- History stays on the TV. It stores reel IDs, creator names, short captions and playback positions. If an account ID isn't available, history lasts only for the current session.
- The public build checks GitHub on launch at most once every 24 hours and downloads newer APKs. It sends no Instagram account data. Disable this in **Settings → Auto-download updates**.
- There are no analytics, ads or servers of our own.

## Known limitations

- InstaTV depends on how Instagram's website works today. When Instagram changes its site, parts may stop working until the app is updated. If Instagram declines access, playback stops and the app offers recovery options.
- Only the first 24 collections are listed.
- Posting, Stories and DMs aren't supported. The TV can save two independent sign-ins on supported WebViews. Instagram may list different linked accounts on your phone.
- Playback is native only. Instagram’s own sign-in page is used for authentication.

## Building from source

Requirements: JDK 17 and the Android SDK (platform 34, build-tools 34).

```sh
./gradlew testDebugUnitTest assembleDebug
```

The debug APK ends up in `app/build/outputs/apk/debug/`. For a signed release build, create `keystore.properties` in the project root (it's git-ignored):

```properties
storeFile=/path/to/your.jks
storePassword=...
keyAlias=...
keyPassword=...
```

then run `./gradlew assembleRelease`.

### How it works

- `MainActivity` hosts the side panels, the legend and the remote handling (`KeyRouter`).
- **Native player** (`NativeMode`, `NativePlayer`): reels, comments, likes and collections are fetched by `IgApi` through a hidden WebView on instagram.com, so requests carry the browser's own session, and play in Media3 ExoPlayer. Request shapes are documented in [`docs/ig-web-api-notes.md`](docs/ig-web-api-notes.md).
- **Sign-in and requests** use separate WebViews. Only the sign-in page is visible. Search, collections, comments and playback controls are native.
- **Glow** (`AmbientController`, `AmbientGlow`): samples the video edges every 50–80 ms during playback and refreshes on the first frame of each reel. Actual timing depends on the TV.

## Disclaimer

Instagram is a trademark of Instagram, LLC / Meta Platforms, Inc. This project is an independent, non-commercial fan project and is not affiliated with them. It is provided as is, without warranty of any kind, under the [MIT License](LICENSE).
