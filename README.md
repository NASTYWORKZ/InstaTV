# InstaTV

Watch Instagram Reels on your TV with just the remote.

InstaTV is an unofficial Instagram client for **Android TV, Google TV and Amazon Fire TV**. Reels play full screen in a vertical column, and a soft colour glow from the video fills the sides. Comments, likes, saves and your collections are each one button press away.

> **Unofficial.** InstaTV is not affiliated with, endorsed by or connected to Instagram or Meta. It talks to Instagram's website the way a browser does, which Instagram's terms of use do not allow for third-party apps. Use it at your own risk; Instagram could limit or lock an account that uses it.

## Features

- **Reels feed** with instant next/previous: the next reel is buffered ahead, so switching takes milliseconds, even on a Fire TV Stick.
- **Sound on by default**, and reels play on to the next one automatically.
- **Ambient side glow** that picks up colours from the edges of the video, like Ambilight.
- **Comments panel** with like counts, GIFs and stickers. Like or unlike a comment with OK.
- **Like, Save and Save to collection** for the reel on screen.
- **Liked videos and saved collections** in the menu, each playable like a feed.
- **Search** with an on-screen pointer.
- **Two players**: a fast native player, and a web player that shows Instagram's own mobile site. If Instagram refuses the native player's requests, the app falls back to the web player by itself.

## Remote controls

| Button | Watching | In a side panel |
|---|---|---|
| **Up / Down** | Previous / next reel | Move up and down |
| **Right** | Open comments and actions | Move along the buttons; closes the menu |
| **Left** | Open the menu | Closes the comments panel from its first button |
| **OK** | Pause / play | Select |
| **Back** | Back / exit | Close the panel |
| **Hold OK** (or Menu) | Pointer mode: move a cursor with the arrows, OK to click | |
| Media keys | Play/pause, rewind / fast-forward change reel | |

A short hint shows on screen when the app starts and whenever a panel opens.

## Install

Works on Android TV / Google TV 7.1 or newer and Fire TV (Fire OS 6 or newer). There's one APK for all of them.

1. Download `InstaTV-1.0.0.apk` from the [latest release](../../releases/latest).
2. Sideload it:
   - **Fire TV:** install the *Downloader* app, turn on *Settings → My Fire TV → Developer options → Install unknown apps* for Downloader, then open the APK's download link in Downloader.
   - **Android / Google TV:** use *Downloader*, *Send Files to TV*, or a file manager, and allow installs from that app when asked.
   - **From a computer:** turn on network debugging on the TV, then run `adb connect <tv-ip>:5555` and `adb install InstaTV-1.0.0.apk`.
3. Open InstaTV and log in on Instagram's own login page. Hold OK to get the pointer, select the fields and type with the TV keyboard. If your phone works as a remote for the TV (the Google TV or Fire TV app), you can type with your phone instead.

You only log in once; the session is kept on the TV.

## Privacy

- Your password is typed into Instagram's own login page. InstaTV never reads, stores or sends it anywhere.
- Your session stays in the app's built-in browser on the TV. Nothing is sent to anyone except Instagram.
- There are no analytics, ads or servers of our own.

## Known limitations

- InstaTV depends on how Instagram's website works today. When Instagram changes its site, parts may stop working until the app is updated; the native player then falls back to the web player.
- Only the first 24 collections are listed.
- Posting, Stories, DMs and multiple accounts aren't supported.
- Fire TV Sticks with little memory are slower in the web player; the native player is the default and is much smoother.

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
- **Web player**: Instagram's mobile site in a WebView, restyled for TV by `assets/inject.css` and driven by `assets/inject.js`.
- **Glow** (`AmbientController`, `AmbientGlow`): samples the video edges a few times a second, or once a second on low-memory devices.

## Disclaimer

Instagram is a trademark of Instagram, LLC / Meta Platforms, Inc. This project is an independent, non-commercial fan project and is not affiliated with them. It is provided as is, without warranty of any kind, under the [MIT License](LICENSE).
