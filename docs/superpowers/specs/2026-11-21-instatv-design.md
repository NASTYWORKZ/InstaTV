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
- **Remote mapping (user's decision, except Up which is assumed)**:
  - Left / Right: previous / next reel
  - Down: open the right panel (actions + comments)
  - Up: open the left panel (Reels, Search, collections). Assumed: the user wrote "down" for both panels.
  - OK: play/pause
  - Back: close open panel, else go back a page, else exit
  - Play/Pause, Rewind/Fast-forward keys: play/pause, previous/next
  - Inside a panel: Up/Down move through it, OK selects, Left/Right move along the action row, Back closes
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
