# Instagram web API notes (observed 2026-11-22)

Recorded with the CDP Network domain on the app's own WebViews (mobile reels page, desktop saved
pages) while the logged-in site did its normal work, plus reading the site's JS bundles for the
write requests (those were **not** sent). No cookie values, tokens, user ids or usernames are kept
here; values below are names only.

Doc ids and the app id are what the site used on this date. Doc ids change when Instagram deploys;
the app hard-codes them in `IgApi.kt` (`DOC_*`) and falls back to web mode when a query stops
parsing.

## Common request shapes

### REST (`/api/v1/...`)
- Method GET (reads used here), `credentials: include` (cookies are the browser's own).
- Required headers (names):
  - `X-IG-App-ID`: web app id, constant in the page (`"X-IG-App-ID":"<digits>"` in the HTML; observed
    1217981644879628).
  - `X-CSRFToken`: value of the `csrftoken` cookie (readable from `document.cookie`).
  - `X-Requested-With: XMLHttpRequest`.
  - Sent by the site, optional for us: `X-ASBD-ID` (constant, 359341), `X-IG-WWW-Claim` (the site
    keeps it from the `x-ig-set-www-claim` response header; initial value `0`), `X-Web-Session-ID`
    (random per page view), `X-IG-Max-Touch-Points`.

### GraphQL (`POST /api/graphql`, form-encoded)
- Headers (names): `Content-Type: application/x-www-form-urlencoded`, `X-CSRFToken` (cookie
  `csrftoken`), `X-IG-App-ID`, `X-FB-LSD` (= `lsd`), `X-FB-Friendly-Name` (= operation name),
  `X-ASBD-ID`. The site also sends `X-FB-Entry-Nonce`, `X-Root-Field-Name` (some queries, then to
  `/graphql/query`), `X-BLOKS-VERSION-ID`.
- Body parameter names the site sends: `av` (viewer id = `ds_user_id` cookie), `__d=www`, `__user=0`,
  `__a=1`, `__req`, `__hs`, `dpr`, `__ccg`, `__rev`, `__s`, `__hsi`, `__dyn`, `__csr`, `__hsdp`,
  `__hblp`, `__sjsp`, `__comet_req=7`, `fb_dtsg`, `jazoest`, `lsd`, `__spin_r`, `__spin_b`,
  `__spin_t`, `__crn`, `fb_api_caller_class=RelayModern`, `fb_api_req_friendly_name`,
  `server_timestamps=true`, `variables` (JSON), `doc_id`.
  Verified sufficient subset (read query): `av, __d, __user, __a, __comet_req, fb_dtsg, jazoest, lsd,
  fb_api_caller_class, fb_api_req_friendly_name, server_timestamps, variables, doc_id`.
- Token sources: `fb_dtsg` = page global `DTSGInitialData.token` (HTML: `"DTSGInitialData",[],{"token":"..."}`),
  `lsd` = `LSD.token` (HTML: `"LSD",[],{"token":"..."}`), `jazoest` = `"2"` + sum of the char codes
  of `fb_dtsg`. The app reads them by fetching the `/reels/` HTML as text (no scripts run) from a
  light same-origin page (`/robots.txt`) and caches them for 30 min.
- Response: `{"data": {...}, "extensions": {...}}`, errors as `{"errors": [...]}`; a logged-out
  session gets a redirect / HTML instead of JSON.

## Reads

### Reels feed (`PolarisClipsTabRootPaginationQuery`, doc_id 40684727481141196)
- `variables`: `{"after": <cursor|null>, "before": null, "data": {"container_module":
  "clips_viewer_clips_tab", "seen_reels": "<JSON string: [{\"id\": \"<media pk>\"}, ...]>"},
  "first": 10, "last": null, "__relay_internal__pv__PolarisReelsRecoDebugOverlayEnabledrelayprovider": false,
  "__relay_internal__pv__PolarisShortDramaEnabledrelayprovider": true,
  "__relay_internal__pv__PolarisThreadsStyleCommentsEnabledrelayprovider": false}`.
  `after: null` returns the first page (verified). The site lists the pks of the reels of the
  previous page in `seen_reels`; the app does the same for de-duplication.
- Response: `data.xdt_api__v1__clips__home__connection_v2` → `edges[].node.media`, `page_info.{end_cursor, has_next_page}`.
- Media fields used: `pk`, `id` (`<pk>_<owner>`), `code`, `media_type` (2 = video), `product_type`
  (`clips`), `user.{username, pk}`, `caption.text`, `like_count`, `has_liked`, `comment_count`,
  `has_viewer_saved` (null in this feed = not known/false), `saved_collection_ids`,
  `original_width/height`, `image_versions2.candidates[].{url,width,height}` (thumbnail),
  `video_versions[].{type,url,width,height}` (one progressive rendition, the three types share one URL;
  the `efg` URL parameter is base64 JSON with `vencode_tag` and `duration_s`),
  `video_dash_manifest` (MPD XML: video `Representation`s with `width`, `height`, `bandwidth`,
  `FBQualityLabel`, e.g. 720p + 360p, plus one audio representation; `mediaPresentationDuration`),
  `organic_tracking_token` (needed by like), `logging_info_token`, `inventory_source` (save),
  `comments_disabled`, `like_and_view_counts_disabled`.

### Comments of a reel (REST)
- `GET /api/v1/media/<media pk>/comments/?can_support_threading=true&permalink_enabled=false`
  (next page: `&min_id=<next_min_id>`).
- Response: `caption.{text, user.username}`, `comments[]`, `comment_count`, `has_more_comments`,
  `next_min_id`, `comment_likes_enabled`, `status`.
- Comment fields: `pk`, `text`, `user.username`, `comment_like_count`, `has_liked_comment`,
  `child_comment_count`, `giphy_media_info.images.fixed_height.{url (gif), webp, mp4, width, height}`
  (GIF comments have empty `text`).
- The mobile page additionally runs `PolarisPostCommentsContainerQuery` (doc 28967752479583802,
  `variables.media_id`); not used.

### Saved collections list (`PolarisProfileSavedTabContentQuery`, doc_id 27584326974521636)
- `variables`: `{"collection_types": ["ALL_MEDIA_AUTO_COLLECTION", "PLAYLIST_AUTO_COLLECTION", "MEDIA",
  "AUDIO_AUTO_COLLECTION"], "first": 12}` (+ `after` for more).
- Response: `data.viewer.collections_unified_with_auto_collections.edges[].node` with `__typename`
  (`IGAllMediaAutoCollection` / `MediaCollection` / ...), `collection_id` (`ALL_MEDIA_AUTO_COLLECTION`
  for all saved), `collection_name`, `collection_media_count`, `cover_media.image_versions2.candidates[0].url`
  or `cover_media_list[].image_versions2...`; `page_info.{end_cursor, has_next_page}`.

### Items of a collection / of "All saved" (REST)
- All saved: `GET /api/v1/feed/saved/posts/` (site request on `/<user>/saved/all-posts/`), next page `?max_id=<next_max_id>`.
- Named collection: the site's grid uses `PolarisSavedCollectionPageWWWQuery` (doc 39910535158594768,
  `variables {after, collection_id, first: 12}`, response `data.fetch__MediaCollection.media.edges[].node`)
  but its items carry no video URLs. The app uses the REST sibling
  `GET /api/v1/feed/collection/<collection_id>/posts/` (`?max_id=`), same shape as saved posts (read only, verified once).
- Response: `items[].media` (same media fields as above, plus `video_duration` (s),
  `video_versions[].bandwidth`, `has_viewer_saved`, `saved_collection_ids`), `more_available`, `next_max_id`.

### Liked posts ("Your activity" → Interactions → Likes, observed 2026-11-28)
- `/your_activity/interactions/likes/` is a **Bloks** screen, not GraphQL/REST. `GET /api/v1/feed/liked/`
  (the mobile app's list) answers HTTP 400 `{"message": "useragent mismatch"}` for the web client.
- First page: `POST /async/wbloks/fetch/?appid=com.instagram.privacy.activity_center.liked_media_screen&type=app&__bkv=<id>`.
  Next pages: the same URL with `appid=com.instagram.privacy.activity_center.liked_next&type=action`.
  - `__bkv`: Bloks versioning id from the page HTML (`"WebBloksVersioningID",[],{"versioningID":"<hex>"}`).
  - Body (form-encoded): `__d=www, __user=0, __a=1, __comet_req, fb_dtsg, jazoest, lsd` (same token sources as
    GraphQL) + `params` = JSON of the screen / action params (`{}` for the first page). The site also sends
    `__req, __hs, dpr, __ccg, __rev, __s, __hsi, __dyn, __csr, __hsdp, __hblp, __sjsp, __spin_*, __crn`; not needed.
  - Headers (names) sent by the site: `Content-Type`, `Referer`; the app adds `X-FB-LSD`, `X-ASBD-ID`. No
    `X-CSRFToken` / `X-IG-App-ID`.
  - Code path in the site's JS: `WebBloksHasteAppLoader.getAsyncFetchData` → `{params: JSON.stringify(params)}`;
    actions use `type=action` (`fetchAction`).
- Response: `for (;;);` + JSON `{"__ar":1, "rid", "payload": {"layout": {"bloks_payload": {"data", "tree",
  "embedded_payloads", ...}}, "server_data"}}`. The content is Bloks "lispy" text inside string values, with
  minified function names that change between deploys, e.g.
  `(f4i, (dkc, "media_id", "media_code", "media_product_type", "media_type", "media_image_url", "location_name",
  "icon", "margin_right", "accessibility_label"), (dkc, "<pk>_<owner pk>", "<code>", "clips", (ety, 2), "<thumb url>", ...))`
  per item (a key tuple then a value tuple). `media_type` 2 = video, 1 = photo, 8 = carousel.
- Pagination: the reply contains the `liked_next` action with
  `(… "page_size", "activity_center_params", "cursor", "container_id", "element_id"), (… "9", "<JSON>", "<cursor>", "<id>", "<id>")`;
  sending those five values (strings) as `params` returns the next page (18 items on the first page, 9 after,
  no overlap, a new cursor each time). No `liked_next` in a reply = end of the list (assumed; not reached).
- Order: the site's default (newest like first). The items carry no video URLs, captions or like state.
- Per item: `GET /api/v1/media/<pk>/info/` (REST headers as above) → `{"items": [<media>], "num_results": 1,
  "more_available": false, "status": "ok"}`, the same media dict as the saved lists (`video_versions`,
  `video_dash_manifest`, `video_duration`, `image_versions2`, `caption`, `user`, `has_liked: true`,
  `has_viewer_saved`, `organic_tracking_token`, ...).
- App: `IgApi.likedItems` reads one Bloks page, then the media of its videos three at a time (one request at a time);
  photos and carousels are skipped like in collections. Sample: `app/src/test/resources/ig/liked_next.json`.

## Writes (read from the site's JS only; never sent during development)
All are GraphQL mutations through `POST /api/graphql` with the common body/headers above.

| Action | Operation (friendly name) | doc_id | variables |
|---|---|---|---|
| Like reel | `usePolarisLikeMediaXIGLikeMutation` | 27182485238052618 | `{"input": {"container_module", "media_id": <pk>, "tracking_token": <organic_tracking_token>}}` |
| Unlike reel | `usePolarisLikeMediaXIGUnlikeMutation` | 27345296031770102 | `{"input": {"media_id", "tracking_token"}}` |
| Save | `usePolarisSaveMediaSaveMutation` | 27365486596441074 | `{"input": {"container_module", "inventory_source", "logging_info_token", "media_id", "nav_chain"}}` |
| Unsave | `usePolarisSaveMediaUnsaveMutation` | 27371251859134880 | `{"input": {"media_id"}}` |
| Add to collection | `usePolarisMediaSaveToCollectionAddMediaMutation` | 39663440886576281 | `{"input": {"collection_id", "media_id"}}` |
| Remove from collection | `usePolarisMediaSaveToCollectionRemoveMediaMutation` | 28735296319489844 | `{"input": {"collection_id", "media_id"}}` |
| Like comment | `usePolarisCommentLikeMutation` | 25746541371686622 | `{"input": {"comment_id"}}` |
| Unlike comment | `usePolarisCommentUnlikeMutation` | 26466515576331833 | `{"input": {"comment_id"}}` |

Response roots: `xig_media_like`, `xig_media_unlike`, `xig_media_save` (`media.has_viewer_saved`),
`xig_media_unsave`, `xig_media_collection_add_media` (`collection.id`), `xig_comment_like`,
`xig_comment_unlike`. (Older REST forms such as `/api/v1/web/likes/<pk>/like/` are not referenced by
the current bundles.) `media_id` is the media pk. `nav_chain` is optional analytics and is omitted.

## Failure signals
- HTTP 401 / 403 / 429, `response.redirected` to `/accounts/login` or `/challenge`, a JSON body with
  `"require_login": true`, `"message": "checkpoint_required"` / `"login_required"`, or an HTML body
  where JSON was expected. The app stops all calls and switches to web mode on any of these
  (unparseable twice in a row).
