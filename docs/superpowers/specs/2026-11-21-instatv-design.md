# InstaTV design (first version)

## Intent
A personal, sideloaded app for Android TV and Fire TV that makes Instagram usable from the couch with a remote: watch reels, read comments, save reels to collections, and watch saved reels.

## Goals
- Left/right on the remote: previous/next reel.
- Big, remote-focusable controls in two slide-in panels: Like, Save, Save to collection and comments on the right; Reels, Search and collections on the left.
- Open collections and play through saved reels with the same controls.
- One APK that runs on both Android TV and Fire TV.

## Non-goals
- Posting, DMs, stories, multiple accounts.
- Play Store / Amazon Appstore release.

## Anti-goals
- Anything that sends the user's Instagram password through our own code. Login happens only on Instagram's own page.
- Tiny phone-sized controls that need a pointer for everyday use.

## Approaches
1. **Wrap instagram.com in a WebView and inject CSS/JS (picked by the user).** Low account risk, quick to build, needs touch-ups when Instagram changes its site.
2. **Call Instagram's private API directly.** Fully custom TV UI, but breaks Instagram's terms and needs handling of login/session ourselves. Kept as a fallback if approach 1 proves too brittle (user's decision).
3. **Official Graph API.** Dropped: it does not expose the feed, reels, comments on others' posts, or saved collections for personal accounts.

## Design (builder's calls unless marked)
- **App**: Kotlin, one Activity, full-screen `WebView`. Manifest declares the leanback launcher, no touchscreen requirement, landscape. minSdk 25.
- **Page**: loads `https://www.instagram.com/reels/` with a mobile Chrome user agent (vertical full-screen reel layout). Cookies persist so login is one-time. Starts on Reels (my call; the user did not say feed vs saved).
- **Injected layer**: one `assets/inject.css` and one `assets/inject.js`, injected on every page load and on in-page navigation. Selectors use aria-labels, roles and structure, never the scrambled class names. All Instagram-specific selectors live in one table at the top of `inject.js` so fixes are one-line.
  - CSS hides nav bars, app-install banners and login nags; centres the reel at full height; widens and enlarges the comments panel.
  - JS exposes actions: `next`, `prev`, `togglePlay`, `like`, `openComments`, `save`, `saveToCollection`, `openCollections`, `goReels`, `mute`, `back`. Each finds the real Instagram control and clicks it, and reports success/failure to the app.
- **Layout (user's decision)**: reel centred, nothing else on screen while watching except a small button legend. Two slide-in panels, native Android views drawn over the WebView so they survive site changes:
  - **Right panel**: Like, Save, Save to collection at the top; comments scrolling underneath.
  - **Left panel**: Reels, Search, and the user's collections listed by name; picking one plays its saved reels.
- **Button legend (user's decision)**: a small always-visible hint strip, in the style of YouTube Shorts on Android TV, e.g. `◀ ▶ Reels   ▼ Comments   ▲ Menu   OK Pause`. It changes to match the open panel.
- **Remote mapping (user's decision, revised 2026-11-21 after the first device run)**:
  - Up / Down: previous / next reel
  - Right: open the right panel (actions + comments)
  - Left: open the left panel (Reels, Search, collections)
  - OK: play/pause
  - Back: close open panel, else go back a page, else exit
  - Play/Pause, Rewind/Fast-forward and Previous/Next media keys: play/pause, previous/next reel
  - Inside a panel: Up/Down move through it, OK selects, Back closes. Pressing toward the video closes it: Right in the left panel, Left at the left edge of the right panel.
  - Pointer mode (hold OK or Menu): D-pad moves the cursor, OK taps, Back leaves pointer mode.
- **Layout (revised)**: the WebView is a centred phone-shaped column (full height, 9:16) with a 412-CSS-px phone viewport, so Instagram serves its mobile layout. The sides show a blurred, darkened copy of the current frame (ambient). Panels open in the side space and never cover the reel. Instagram's bottom bar is hidden. The button legend is a hint that shows for about 4 s at start, when a panel opens and when pointer mode toggles, then fades.
- **Search**: opens Instagram's search with the TV on-screen keyboard; results are navigated in pointer mode in the first version.
- **Pointer mode**: long-press OK (or Menu) toggles an on-screen cursor moved by the D-pad that sends real taps to the page. This covers login, pop-ups, and anything the injected actions miss.
- **Failure feedback**: if an action cannot find its control, show a short toast ("Couldn't find Save, try pointer mode") instead of failing silently.

## Left to the builder
- Exact reel-advance mechanism (scroll by one viewport vs synthetic key/swipe).
- Collection picker presentation (restyled Instagram sheet vs native list fed by scraped names).
- Visual styling of the button bar.

## Verification
- Builds to a debug APK.
- Runs in an Android TV emulator: login via pointer mode, left/right changes reel, each button performs its action, collections open and play.
- Sideload to the real device with `adb install`.

## Addendum 2026-11-22: native player (user's decision)

The web-page wrapper is too slow on the Fire TV Stick (Instagram's own page keeps the CPU busy and each reel change takes over a second). The user chose the fallback approach from "Approaches": fetch reels as data and play them in the app's own video player, accepting that this goes against Instagram's terms and carries some account risk.

Design (builder's calls):
- Login stays on Instagram's own page in the WebView. The app never reads, stores or forwards the password. Session cookies stay inside the WebView's cookie store; they are never logged or copied elsewhere.
- Data comes from the same web endpoints the logged-in site itself calls, requested with `fetch` from inside a hidden WebView on the instagram.com origin, so cookies, user agent and headers are the browser's own. No forged mobile-app signatures.
- Requests are paced like a person browsing (one feed page at a time, no parallel bursts). On 401/403/429 or a login/checkpoint redirect the app stops calling, shows a message and falls back to web mode.
- Video plays in Media3 ExoPlayer, full height, centred, with the next reel pre-buffered so Up/Down switch immediately. Sound always on. Auto-advance as before.
- Same remote mapping, side panels, legend and glow as the web mode. Comments, like, save, collections and save-to-collection use the web endpoints instead of clicking page elements.
- Web mode stays in the app: used for login and search, selectable from the menu, and the automatic fallback when the data route fails.
