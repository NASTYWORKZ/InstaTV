// InstaTV page layer. Injected on every page load and in-page navigation (idempotent).
// Contract: window.InstaTV = { act(name) -> boolean, comments(), collections(), playlist() }.
// The three reply functions answer through InstaTVNative.post(kind, json). Every exported
// function returns false instead of throwing.
(function () {
  'use strict';

  // ---- Every Instagram-specific selector / text pattern lives here. ----
  var SEL = {
    like: 'svg[aria-label="Like"], svg[aria-label="Unlike"]',
    liked: 'svg[aria-label="Unlike"]',
    commentMedia: 'img, video',
    avatarAlt: /profile picture/i,
    mediaUrl: /^https:\/\/([a-z0-9-]+\.)*(cdninstagram\.com|fbcdn\.net|fbsbx\.com|giphy\.com)\//i,
    likeCount: /([\d.,]+\s*[KkMm]?)\s+likes?\b/,
    save: 'svg[aria-label="Save"], svg[aria-label="Remove"]',
    saved: 'svg[aria-label="Remove"]',
    comment: 'svg[aria-label="Comment"]',
    close: 'svg[aria-label="Close"], [aria-label="Close"]',
    mute: '[aria-label*="udio"]',
    searchLink: 'a[href="/explore/search/"]',
    exploreLink: 'a[href="/explore/"]',
    reelsLink: 'a[href="/reels/"]',
    directLink: 'a[href^="/direct/"]',       // with explore + reels links: identifies the bottom nav bar
    dialog: '[role="dialog"]',
    sheet: '[role="dialog"], [role="presentation"]',   // the mobile comment sheet is a fixed role=presentation layer
    composer: 'textarea, input, [contenteditable="true"], [role="textbox"]',
    clickable: 'button, [role="button"], a',
    savedLink: 'a[href*="/saved/"]',
    postLink: 'a[href*="/p/"], a[href*="/reel/"]',
    userLink: 'a[href^="/"]',
    textSpan: 'span, div[dir="auto"]',
    appBanner: 'a, button, [role="button"]',
    // text patterns
    // desktop collection page: "Edit Options" -> "Add from saved" picker (background page only)
    editOptions: 'svg[aria-label="Edit Options"]',
    addFromSavedText: /^add from saved$/i,
    savedTile: 'div[role="button"]',
    savedTileImage: 'span[aria-label="Saved image"]',
    tileTick: 'svg[aria-label="Tick"]',
    doneButton: 'button',
    doneText: /^done$/i,
    collectionPath: /^\/[A-Za-z0-9._]{1,30}\/saved\/[^/]+\/\d+\/?$/,
    allPostsPath: /^\/[A-Za-z0-9._]{1,30}\/saved\/all-posts\/?$/,
    appBannerText: /^(open( in)? (the )?app|use the app|get the app|open instagram)$/i,
    addCommentText: /add a comment/i,
    commentNoise: /^(reply|replies|see translation|view all.*|view replies.*|hide replies|\d+\s*[smhdwy]|[\d.,]+\s*[kKmM]?\s*(likes?|replies?)|like|liked by.*|edited|author|pinned|verified|·|•)$/i,
    usernameHref: /^\/([A-Za-z0-9._]{1,30})\/$/,
    username: /^[A-Za-z0-9._]{1,30}$/,
    commentsPath: /\/comments\/?$/,
    savedPath: /^\/[A-Za-z0-9._]{1,30}\/saved\/?$/,
    canonical: 'link[rel="canonical"]',
    postPath: /^(?:\/[A-Za-z0-9._]{1,30})?\/(p|reel)\/([A-Za-z0-9_-]+)\/?$/,
    allPostsHref: /\/saved\/all-posts\/?$/,
    cssUrl: /url\(["']?([^"')]+)["']?\)/,
    collectionHref: /^\/[A-Za-z0-9._]{1,30}\/saved\/(all-posts|[^/]+\/\d+)\/?$/,
    reservedPaths: /^\/(explore|reels|reel|p|accounts|direct|stories|about|legal|developer|web|challenge)\//
  };

  function pageType() {
    var p = location.pathname;
    if (/^\/(accounts\/(login|signup|emailsignup|onetap)|challenge)/.test(p)) return 'login';
    if (SEL.commentsPath.test(p)) return 'comments';
    if (/^\/reels\//.test(p)) return 'reel';          // the vertical reels feed
    if (/^\/(reel|p)\//.test(p)) return 'post';       // a single reel / post page
    if (SEL.savedPath.test(p)) return 'saved';
    return 'other';
  }
  function markPage() {
    try {
      var h = document.documentElement, t = pageType();
      if (h.getAttribute('data-instatv-page') !== t) h.setAttribute('data-instatv-page', t);
    } catch (e) {}
  }
  markPage();   // runs on every injection, also after in-page navigation

  if (window.InstaTV) return;

  // ---- helpers ----
  function post(kind, data) {
    try { InstaTVNative.post(kind, JSON.stringify(data)); } catch (e) {}
  }
  function all(sel, root) {
    try { return Array.prototype.slice.call((root || document).querySelectorAll(sel)); } catch (e) { return []; }
  }
  function inDialog(el) { return !!(el && el.closest && el.closest(SEL.dialog)); }
  function visibleArea(r) {
    var w = Math.min(r.right, innerWidth) - Math.max(r.left, 0);
    var h = Math.min(r.bottom, innerHeight) - Math.max(r.top, 0);
    return w > 0 && h > 0 ? w * h : 0;
  }
  function text(el) { return ((el && (el.innerText || el.textContent)) || '').replace(/\s+/g, ' ').trim(); }

  /** The <video> with the largest visible area, or null. */
  function currentVideo() {
    var best = null, bestArea = 0;
    all('video').forEach(function (v) {
      var a = visibleArea(v.getBoundingClientRect());
      if (a > bestArea) { bestArea = a; best = v; }
    });
    return best;
  }

  function rectDistance(a, b) {
    var dx = Math.max(0, a.left - b.right, b.left - a.right);
    var dy = Math.max(0, a.top - b.bottom, b.top - a.bottom);
    return Math.sqrt(dx * dx + dy * dy);
  }

  /** The match (outside dialogs) whose box is closest to the current video; first visible one without a video. */
  function inCurrentReel(sel) {
    // Never the comment sheet's own per-comment controls (it is open while the native panel is).
    var sheet = findCommentSheet();
    var nodes = all(sel).filter(function (n) {
      if (inDialog(n) || n.closest('[data-instatv-sheet]') || (sheet && sheet.contains(n))) return false;
      var r = n.getBoundingClientRect();
      return r.width > 0 && r.height > 0;
    });
    if (!nodes.length) return null;
    var v = currentVideo();
    if (!v) {
      return nodes.filter(function (n) { return visibleArea(n.getBoundingClientRect()) > 0; })[0] || null;
    }
    var vr = v.getBoundingClientRect(), best = null, bestD = Infinity;
    nodes.forEach(function (n) {
      var r = n.getBoundingClientRect();
      var d = rectDistance(r, vr) * 1000 +
        Math.abs((r.top + r.bottom) / 2 - (vr.top + vr.bottom) / 2);
      if (d < bestD) { bestD = d; best = n; }
    });
    return best;
  }

  /** Clicks the nearest ancestor button / [role=button] / a. */
  function click(el) {
    if (!el) return false;
    var t = (el.closest && el.closest(SEL.clickable)) || el;
    tap(t);
    return true;
  }

  /** A full pointer + mouse + click sequence at the element's centre: after a reel swipe Instagram's
      controls ignore a bare click() but react to this. */
  function tap(t) {
    var r = t.getBoundingClientRect();
    var o = { bubbles: true, cancelable: true, view: window, clientX: r.left + r.width / 2, clientY: r.top + r.height / 2,
      pointerId: 1, pointerType: 'touch', isPrimary: true, button: 0 };
    t.dispatchEvent(new PointerEvent('pointerdown', o));
    t.dispatchEvent(new MouseEvent('mousedown', o));
    t.dispatchEvent(new PointerEvent('pointerup', o));
    t.dispatchEvent(new MouseEvent('mouseup', o));
    t.dispatchEvent(new MouseEvent('click', o));
  }

  function scrollableAncestor(el) {
    for (var e = el && el.parentElement; e && e !== document.body && e !== document.documentElement; e = e.parentElement) {
      var o = getComputedStyle(e).overflowY;
      if ((o === 'auto' || o === 'scroll') && e.scrollHeight > e.clientHeight + 1) return e;
    }
    return document.scrollingElement || document.documentElement;
  }

  /** next / prev / togglePlay act only on reel and post pages. */
  function onReelOrPost() {
    var t = pageType();
    return t === 'reel' || t === 'post';
  }

  /** The reels feed scroller: scrollable ancestor of the current video inside <main>; tagged for inject.css. */
  function tagScroller() {
    var v = currentVideo();
    if (!v || !v.closest('main')) return null;
    var sc = scrollableAncestor(v);
    if (sc === document.scrollingElement || sc === document.documentElement || !sc.closest('main')) return null;
    if (!sc.hasAttribute('data-instatv-scroller')) {
      all('[data-instatv-scroller]').forEach(function (o) { o.removeAttribute('data-instatv-scroller'); });
      sc.setAttribute('data-instatv-scroller', '1');
    }
    return sc;
  }

  /** Scrolls exactly one item (= one scroller height), snapped to item boundaries. */
  function step(dir) {
    var v = currentVideo();
    if (!v) return false;
    var sc = tagScroller() || scrollableAncestor(v);
    var page = sc === document.scrollingElement || sc === document.documentElement;
    var h = page ? innerHeight : sc.clientHeight;
    if (h <= 0) return false;
    var target = Math.max(0, (Math.round(sc.scrollTop / h) + dir) * h);
    sc.scrollTo({ top: target, left: 0, behavior: 'instant' });
    return true;
  }

  /** Single reel / post page: the first video is shown full screen (inject.css). */
  function tagMainVideo() {
    var v = document.querySelector('main video') || document.querySelector('video');
    if (v && !v.hasAttribute('data-instatv-main')) {
      all('video[data-instatv-main]').forEach(function (o) { o.removeAttribute('data-instatv-main'); });
      v.setAttribute('data-instatv-main', '1');
    }
  }

  // ---- sound: the current video plays unmuted, every other one stays muted (pause is never touched) ----
  function keepAudio() {
    var t = pageType();
    if (t !== 'reel' && t !== 'post') return;
    var cur = currentVideo();
    all('video').forEach(function (v) {
      if (v === cur) {
        if (v.muted) v.muted = false;
        if (v.volume < 1) v.volume = 1;
      } else if (!v.muted) {
        v.muted = true;
      }
    });
  }
  function onMediaEvent() { try { if (!audioSettled()) keepAudio(); } catch (e) {} }

  function findByText(re, root) {
    return all(SEL.clickable, root).filter(function (b) {
      return re.test(text(b)) || re.test(b.getAttribute('aria-label') || '');
    })[0] || null;
  }

  function topDialog() {
    var ds = all(SEL.dialog).filter(function (d) {
      var r = d.getBoundingClientRect();
      return r.width > 0 && r.height > 0;
    });
    return ds.length ? ds[ds.length - 1] : null;
  }

  /** The bottom nav bar: smallest ancestor of the Explore link that also holds the Reels and Direct links. */
  function navBar() {
    var e = document.querySelector(SEL.exploreLink);
    while (e && e !== document.body) {
      if (e.querySelector(SEL.reelsLink) && e.querySelector(SEL.directLink)) return e;
      e = e.parentElement;
    }
    return null;
  }

  /** The logged-in user's name, from the profile link in the nav bar. */
  function myUsername() {
    var nav = navBar();
    if (!nav) return null;
    var links = all('a[href]', nav);
    for (var i = 0; i < links.length; i++) {
      var m = SEL.usernameHref.exec(links[i].getAttribute('href') || '');
      if (m && !SEL.reservedPaths.test(m[0])) return m[1];
    }
    return null;
  }

  // ---- comments ----
  var commentsWatch = null;   // { observer, timer, stopTimer, last }

  function commentsRoot() {
    var sheet = document.querySelector('[data-instatv-sheet]');
    if (sheet) return sheet;
    if (SEL.commentsPath.test(location.pathname)) return document.querySelector('main') || document.body;
    return findCommentSheet() || topDialog();
  }

  /** Comment content: the "Add a comment" composer plus at least one profile link. */
  function isCommentSheet(d) {
    var composer = SEL.addCommentText.test(text(d)) || all(SEL.composer, d).some(function (el) {
      return SEL.addCommentText.test((el.getAttribute('placeholder') || '') + ' ' + (el.getAttribute('aria-label') || ''));
    });
    var profile = all(SEL.userLink, d).some(function (a) {
      var m = SEL.usernameHref.exec(a.getAttribute('href') || '');
      return !!m && !SEL.reservedPaths.test(m[0]);
    });
    return composer && profile;
  }

  /** Outermost visible dialog / presentation layer that is the comment sheet, or null. */
  function findCommentSheet() {
    var found = null;
    all(SEL.sheet).forEach(function (d) {
      if (found && found.contains(d)) return;
      var r = d.getBoundingClientRect();
      if (r.width > 0 && r.height > 0 && isCommentSheet(d)) found = d;
    });
    return found;
  }

  /** Marks the comment sheet that appears within 4s after opening comments (never any other dialog). */
  function markNewSheet() {
    var started = Date.now();
    var timer = setInterval(function () {
      try {
        var d = findCommentSheet();
        if (d) {
          d.setAttribute('data-instatv-sheet', '1');
          clearInterval(timer);
        } else if (Date.now() - started > 4000) {
          clearInterval(timer);
        }
      } catch (e) { clearInterval(timer); }
    }, 150);
  }

  /** A tap on the sheet's backdrop (above its content) closes Instagram's mobile sheet. */
  function tapBackdrop(d) {
    var x = innerWidth / 2, y = 4;
    var el = document.elementFromPoint(x, y);
    if (!el || !d.contains(el) || el.closest('form, textarea, a, button')) return false;
    var o = { bubbles: true, cancelable: true, clientX: x, clientY: y, pointerId: 1, pointerType: 'touch', isPrimary: true, view: window };
    el.dispatchEvent(new PointerEvent('pointerdown', o));
    el.dispatchEvent(new MouseEvent('mousedown', o));
    el.dispatchEvent(new PointerEvent('pointerup', o));
    el.dispatchEvent(new MouseEvent('mouseup', o));
    el.dispatchEvent(new MouseEvent('click', o));
    return true;
  }

  /** Smallest ancestor of a comment's author link that holds exactly one per-comment like control. */
  function commentContainer(a, root) {
    var e = a;
    for (var up = 0; up < 12 && e && e !== root; up++) {
      e = e.parentElement;
      if (!e || e === root) break;
      var n = all(SEL.like, e).length;
      if (n === 1) return e;
      if (n > 1) return null;
    }
    return null;
  }

  /** First comment image (GIF / sticker / photo) in a container: https on Instagram / Facebook / Giphy CDNs. */
  function commentMedia(box) {
    var m = all(SEL.commentMedia, box).filter(function (el) {
      if (SEL.avatarAlt.test(el.getAttribute('alt') || '')) return false;
      var r = el.getBoundingClientRect();
      return r.width >= 48 && SEL.mediaUrl.test(el.currentSrc || el.src || '');
    })[0];
    return m ? (m.currentSrc || m.src) : '';
  }

  var commentEls = [];   // containers of the last scraped comments, same order as the posted list

  function scrapeComments() {
    var root = commentsRoot();
    if (!root) return [];
    var out = [], seen = {}, els = [];
    all(SEL.userLink, root).forEach(function (a) {
      if (out.length >= 50) return;
      var m = SEL.usernameHref.exec(a.getAttribute('href') || '');
      if (!m || SEL.reservedPaths.test(m[0])) return;
      var user = text(a);
      if (!SEL.username.test(user)) return;
      var container = commentContainer(a, root);
      // The comment text: the longest non-noise text span near the username link.
      var box = a, body = '';
      for (var up = 0; up < 5 && box && box !== root && !body; up++) {
        box = box.parentElement;
        if (!box) break;
        all(SEL.textSpan, box).forEach(function (s) {
          if (s.contains(a) || a.contains(s)) return;
          var t = text(s);
          if (!t || t === user || SEL.commentNoise.test(t) || t.length <= body.length) return;
          body = t;
        });
      }
      var media = container ? commentMedia(container) : '';
      if (!body && !media) return;
      var key = user + '\n' + body + '\n' + media;
      if (seen[key]) return;
      seen[key] = true;
      var likeEl = container ? all(SEL.like, container)[0] : null;
      var count = container ? SEL.likeCount.exec(text(container)) : null;
      els.push(container);
      out.push({
        user: user,
        text: body.slice(0, 2000),
        media: media,
        liked: !!(likeEl && likeEl.matches(SEL.liked)),
        likeable: !!likeEl,
        likes: count ? count[1] : ''
      });
    });
    commentEls = els;
    return out;
  }

  /** Clicks the like control of comment [i] of the last scrape; dryRun only returns its container text. */
  function likeComment(i, dryRun) {
    var c = commentEls[i];
    if (!c || !c.isConnected) return false;
    var el = all(SEL.like, c)[0];
    if (!el) return false;
    if (dryRun) return text(c).slice(0, 200);
    click(el);
    setTimeout(function () { postComments(true); }, 700);
    return true;
  }

  function stopComments() {
    if (!commentsWatch) return;
    try { commentsWatch.observer.disconnect(); } catch (e) {}
    clearTimeout(commentsWatch.timer);
    clearTimeout(commentsWatch.stopTimer);
    commentsWatch = null;
  }

  function postComments(force) {
    try {
      if (!commentsWatch) return;
      var items = scrapeComments();
      var s = JSON.stringify(items);
      if (force || s !== commentsWatch.last) {
        commentsWatch.last = s;
        post('comments', items);
      }
    } catch (e) {}
  }

  function comments() {
    stopComments();
    var w = { last: null, timer: 0, stopTimer: 0, observer: null };
    commentsWatch = w;
    w.observer = new MutationObserver(function () {
      clearTimeout(w.timer);
      w.timer = setTimeout(function () { postComments(false); }, 500);
    });
    w.observer.observe(document.body, { childList: true, subtree: true });
    w.timer = setTimeout(function () { postComments(true); }, 800);
    w.stopTimer = setTimeout(stopComments, 60000);
  }

  // ---- collections ----
  /** Cover image of a tile: an <img> or a CSS background-image (desktop collection tiles). */
  function coverOf(a) {
    if (!a) return '';
    var img = a.querySelector('img');
    var src = img ? (img.currentSrc || img.src || '') : '';
    if (!SEL.mediaUrl.test(src)) {
      src = '';
      all('*', a).some(function (e) {
        var m = SEL.cssUrl.exec(e.style && e.style.backgroundImage || '');
        if (m && SEL.mediaUrl.test(m[1])) { src = m[1]; return true; }
        return false;
      });
    }
    return src;
  }

  /**
   * The saved page lists collection tiles when served to a desktop browser (background WebView):
   * "All Posts" (/<user>/saved/all-posts/) and named ones (/<user>/saved/<name>/<id>/). The phone
   * layout shows only the grid of all saved posts; then that grid is offered as "All saved posts".
   */
  function scrapeCollections(doc, user) {
    var out = [], seen = {};
    var base = '/' + user + '/saved/';
    all(SEL.savedLink, doc).forEach(function (a) {
      if (out.length >= 100) return;
      var href = a.getAttribute('href') || '';
      if (href.indexOf(base) !== 0 || !SEL.collectionHref.test(href)) return;
      var all_ = SEL.allPostsHref.test(href);
      var raw = (a.getAttribute('aria-label') || a.innerText || a.textContent || '').trim().split(/\n/)[0];
      var name = all_ ? 'All saved posts' : raw.replace(/\s+/g, ' ').trim();
      if (!name) {
        var img = a.querySelector('img[alt]');
        name = img ? (img.getAttribute('alt') || '').trim() : '';
      }
      var url = new URL(href, location.origin).href;
      if (!name || seen[url]) return;
      seen[url] = true;
      var item = { name: name.slice(0, 100), url: url, cover: coverOf(a) };
      if (all_) out.unshift(item); else out.push(item);
    });
    if (!out.length) {
      var firstPost = all(SEL.postLink, doc)[0];
      if (firstPost) out.push({ name: 'All saved posts', url: location.origin + base, cover: coverOf(firstPost) });
    }
    return out;
  }

  /** Only on the user's own saved page (wide layout, see MainActivity); waits until the list is stable. */
  function collections() {
    if (!SEL.savedPath.test(location.pathname)) return false;
    var user = location.pathname.split('/')[1];
    var started = Date.now(), last = '', stable = 0;
    var timer = setInterval(function () {
      try {
        var items = scrapeCollections(document, user);
        var key = JSON.stringify(items);
        stable = items.length > 0 && key === last ? stable + 1 : 0;
        last = key;
        if (stable >= 3 || Date.now() - started > 12000) { clearInterval(timer); post('collections', items); }
      } catch (e) { clearInterval(timer); post('collections', []); }
    }, 500);
    return true;
  }

  // ---- playlist ----
  function collectPostLinks(out, seen) {
    all(SEL.postLink).forEach(function (a) {
      if (out.length >= 500) return;
      if (a.closest('nav, [role="navigation"]')) return;
      var u;
      try { u = new URL(a.getAttribute('href') || '', location.origin); } catch (e) { return; }
      // Grid links are /p/<code>/ or /<owner>/reel/<code>/; normalised to /p|reel/<code>/.
      var pm = u.origin === location.origin ? SEL.postPath.exec(u.pathname) : null;
      if (!pm) return;
      var url = u.origin + '/' + pm[1] + '/' + pm[2] + '/';
      if (seen[url]) return;
      seen[url] = true;
      out.push(url);
    });
  }

  function playlist() {
    var out = [], seen = {}, started = Date.now(), lastCount = -1, still = 0;
    var timer = setInterval(function () {
      try {
        collectPostLinks(out, seen);
        if (out.length === lastCount) still++; else still = 0;
        lastCount = out.length;
        var done = out.length >= 500 || Date.now() - started > 15000 || (out.length > 0 && still >= 3);
        if (done) { clearInterval(timer); post('playlist', out); return; }
        if (still === 0 && out.length > 0) {   // grew: scroll to load more of the grid
          var se = document.scrollingElement || document.documentElement;
          se.scrollTop = se.scrollHeight;
          var last = all(SEL.postLink).pop();
          var sc = last && scrollableAncestor(last);
          if (sc && sc !== se) sc.scrollTop = sc.scrollHeight;
        }
      } catch (e) {
        clearInterval(timer);
        post('playlist', out);
      }
    }, 700);
  }

  // ---- actions ----
  function setCommentsMode(on) {
    if (on) document.documentElement.setAttribute('data-instatv-comments', '1');
    else document.documentElement.removeAttribute('data-instatv-comments');
  }

  var ACTIONS = {
    next: function () { return onReelOrPost() && step(1); },
    prev: function () { return onReelOrPost() && step(-1); },
    togglePlay: function () {
      if (!onReelOrPost()) return false;
      var v = currentVideo();
      if (!v) return false;
      if (v.paused) { var p = v.play(); if (p && p.catch) p.catch(function () {}); } else v.pause();
      return true;
    },
    like: function () { return click(inCurrentReel(SEL.like)); },
    save: function () {
      var el = inCurrentReel(SEL.save);
      // Already saved: clicking would remove it, so leave it to pointer mode.
      if (el && el.matches && el.matches(SEL.saved)) return false;
      return click(el);
    },
    openComments: function () {
      var el = inCurrentReel(SEL.comment);
      if (!el) return false;
      all('[data-instatv-sheet]').forEach(function (d) { d.removeAttribute('data-instatv-sheet'); });
      setCommentsMode(true);
      if (!findCommentSheet()) click(el);
      markNewSheet();
      return true;
    },
    closeOverlay: function () {
      stopComments();
      var wasOpen = document.documentElement.hasAttribute('data-instatv-comments');
      setCommentsMode(false);
      if (!wasOpen && !document.querySelector('[data-instatv-sheet]')) return true;   // nothing of ours is open
      if (SEL.commentsPath.test(location.pathname)) { history.back(); return true; }
      // Only ever close the sheet we opened, never login / consent / collection-picker dialogs.
      var d = document.querySelector('[data-instatv-sheet]');
      if (!d) return true;
      d.removeAttribute('data-instatv-sheet');
      if (!isCommentSheet(d)) return true;   // re-check: never act on anything but the comment sheet
      // Stay invisible while closing, but let the backdrop take the tap.
      var html = document.documentElement;
      html.setAttribute('data-instatv-closing', '1');
      setTimeout(function () { html.removeAttribute('data-instatv-closing'); }, 1200);
      if (tapBackdrop(d)) return true;
      var c = all(SEL.close, d)[0];
      if (c) return click(c);
      document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', code: 'Escape', keyCode: 27, bubbles: true }));
      return true;
    },
    goReels: function () {
      var a = document.querySelector(SEL.reelsLink);
      if (a) return click(a);
      location.assign('/reels/');
      return true;
    },
    goSearch: function () {
      var a = document.querySelector(SEL.searchLink) || document.querySelector(SEL.exploreLink);
      if (a) return click(a);
      location.assign('/explore/');
      return true;
    },
    mute: function () {
      var el = inCurrentReel(SEL.mute);
      if (el) return click(el);
      var v = currentVideo();
      if (!v) return false;
      v.muted = !v.muted;
      return true;
    }
  };

  // Hide "Open in app"-style buttons (CSS cannot match text).
  function tagBanners() {
    all(SEL.appBanner).forEach(function (b) {
      if (b.hasAttribute('data-instatv-hide')) return;
      var t = (b.textContent || '').replace(/\s+/g, ' ').trim();   // textContent: no layout
      if (!t || t.length > 40 || !SEL.appBannerText.test(t)) return;
      b.setAttribute('data-instatv-hide', '1');
      // Also hide the fixed bar around it (e.g. "Use the app" with a Close button), if small.
      for (var e = b.parentElement, up = 0; e && e !== document.body && up < 5; e = e.parentElement, up++) {
        if (getComputedStyle(e).position !== 'fixed') continue;
        if (e.getBoundingClientRect().height < 120 && !e.querySelector(SEL.composer)) e.setAttribute('data-instatv-hide', '1');
        break;
      }
    });
  }
  /**
   * One video playing, it alone unmuted and at full volume: nothing for keepAudio to fix (it reads
   * layout, which is slow while a reel change is in flight).
   */
  function audioSettled() {
    var vs = document.getElementsByTagName('video'), loud = null, n = 0, playing = 0;
    for (var i = 0; i < vs.length; i++) {
      if (!vs[i].muted) { n++; loud = vs[i]; }
      if (!vs[i].paused) playing++;
    }
    return n === 1 && playing === 1 && !loud.paused && loud.volume >= 1;
  }

  /**
   * Instagram scrolls the music title in each reel's (hidden) overlay with an endless animation,
   * which alone makes the page re-render every frame. Hidden ones are paused.
   */
  function quietHiddenAnimations() {
    if (!document.getAnimations) return;
    document.getAnimations().forEach(function (a) {
      var t = a.effect && a.effect.target;
      if (a.playState !== 'running' || !t || a.effect.getTiming().iterations !== Infinity) return;
      if (getComputedStyle(t).visibility === 'hidden') a.pause();
    });
  }

  // Cheap periodic upkeep; the layout-reading parts (currentVideo) run only when something is off.
  var tick = 0, scrollerTagged = null;
  setInterval(function () {
    try {
      markPage();
      tick++;
      if (tick % 5 === 0) tagBanners();   // banners appear rarely; every 2 s is enough
      var t = pageType();
      if (t === 'reel' && (!scrollerTagged || !scrollerTagged.isConnected || tick % 10 === 0)) scrollerTagged = tagScroller();
      if (t === 'post') tagMainVideo();
      if (!audioSettled()) keepAudio();
      if (tick % 5 === 0 && (t === 'reel' || t === 'post')) quietHiddenAnimations();
    } catch (e) {}
  }, 400);
  document.addEventListener('playing', function () { setTimeout(function () { try { quietHiddenAnimations(); } catch (e) {} }, 300); }, true);
  document.addEventListener('play', onMediaEvent, true);
  document.addEventListener('playing', onMediaEvent, true);
  document.addEventListener('loadeddata', onMediaEvent, true);
  document.addEventListener('volumechange', function () { setTimeout(onMediaEvent, 0); }, true);

  // ---- end of the current video (Instagram loops it): reported each time it wraps; the app decides ----
  document.addEventListener('timeupdate', function (e) {
    try {
      var v = e.target;
      if (!(v instanceof HTMLVideoElement)) return;
      var t = v.currentTime, d = v.duration, src = v.currentSrc;
      // Instagram recycles <video> elements: a new source or duration starts a fresh track.
      var last = v.__instatvSrc === src && v.__instatvDur === d ? (v.__instatvLast || 0) : 0;
      v.__instatvLast = t;
      v.__instatvSrc = src;
      v.__instatvDur = d;
      if (!(d > 1) || v.paused || last < d - 1.2 || t > 0.8) return;
      if (v !== currentVideo()) return;
      post('ended', { at: Math.round(d) });
    } catch (err) {}
  }, true);
  document.addEventListener('ended', function (e) {
    try { if (e.target === currentVideo()) post('ended', { at: 0 }); } catch (err) {}
  }, true);

  // ---- "Save to <collection>": desktop pages in the background view; replies via post('saveTo') ----
  // Driven step by step from BackgroundPage; every step has its own timeout and reports ok:false on failure.
  function saveToReply(step, data) {
    data = data || {};
    data.step = step;
    if (data.ok === undefined) data.ok = true;
    post('saveTo', data);
  }
  function shown(el) {
    var r = el.getBoundingClientRect();
    return r.width > 0 && r.height > 0;
  }
  /** Plain DOM click on the nearest clickable ancestor (enough for these desktop controls). */
  function plainClick(el) {
    var t = (el.closest && el.closest(SEL.clickable)) || el;
    t.click();
  }
  function codeOfLink(a) {
    var u;
    try { u = new URL(a.getAttribute('href') || '', location.origin); } catch (e) { return ''; }
    var m = u.origin === location.origin ? SEL.postPath.exec(u.pathname) : null;
    return m ? m[2] : '';
  }
  function hasPost(code) {
    return all(SEL.postLink).some(function (a) { return !inDialog(a) && codeOfLink(a) === code; });
  }
  function bgImage(tile) {
    var els = [tile].concat(all('*', tile));
    for (var i = 0; i < els.length; i++) {
      var m = SEL.cssUrl.exec((els[i].style && els[i].style.backgroundImage) || '');
      if (m && SEL.mediaUrl.test(m[1])) return m[1];
    }
    return '';
  }
  /** Calls fn(elapsed) every ms until it returns true; after limit ms calls onTimeout once. */
  function poll(ms, limit, fn, onTimeout) {
    var started = Date.now();
    var timer = setInterval(function () {
      try {
        if (fn(Date.now() - started)) { clearInterval(timer); return; }
        if (Date.now() - started > limit) { clearInterval(timer); onTimeout(); }
      } catch (e) { clearInterval(timer); onTimeout(); }
    }, ms);
  }

  /** On /<user>/saved/all-posts/: the grid thumbnail URL of [code] ('' if it is not in the loaded grid). */
  function saveToThumb(code) {
    if (!SEL.allPostsPath.test(location.pathname)) return false;
    poll(400, 8000, function () {
      var a = all(SEL.postLink).filter(function (l) { return !inDialog(l) && codeOfLink(l) === code; })[0];
      var src = a ? coverOf(a) : '';
      if (!src) return false;
      saveToReply('thumb', { src: src });
      return true;
    }, function () { saveToReply('thumb', { src: '' }); });
    return true;
  }

  var pickTiles = [];   // tiles of the open "Add from saved" dialog, same order as the posted list

  function tilesIn(d) {
    var cands = all(SEL.savedTile, d).filter(function (b) { return !!b.querySelector(SEL.savedTileImage) && shown(b); });
    // Innermost only, in case role=button elements are nested.
    return cands.filter(function (b) { return !cands.some(function (o) { return o !== b && b.contains(o); }); });
  }
  function pickerDialog() {
    return all(SEL.dialog).filter(function (d) { return shown(d) && tilesIn(d).length > 0; }).pop() || null;
  }

  /**
   * On the collection page: reports 'present' if [code] is already in it (nothing clicked); otherwise
   * opens Edit Options -> "Add from saved" (only that button) and reports the tiles' image URLs.
   */
  function saveToOpen(code) {
    if (!SEL.collectionPath.test(location.pathname)) return false;
    var seenOptions = -1;
    poll(300, 12000, function (t) {
      if (hasPost(code)) { saveToReply('present'); return true; }
      var opt = all(SEL.editOptions).filter(function (e) { return !inDialog(e) && shown(e); })[0];
      if (!opt) return false;
      if (seenOptions < 0) seenOptions = t;
      if (t - seenOptions < 2000) return false;   // let the grid render before deciding the reel is absent
      plainClick(opt);
      openAddFromSaved();
      return true;
    }, function () { saveToReply('tiles', { ok: false, why: 'options' }); });
    return true;
  }
  function openAddFromSaved() {
    poll(250, 4000, function () {
      var b = null;
      all(SEL.dialog).some(function (d) {
        if (!shown(d)) return false;
        b = all(SEL.clickable, d).filter(function (c) { return SEL.addFromSavedText.test(text(c)); })[0] || null;
        return !!b;
      });
      if (!b) return false;
      plainClick(b);
      waitTiles();
      return true;
    }, function () { saveToReply('tiles', { ok: false, why: 'menu' }); });
  }
  function postTiles(d) {
    pickTiles = tilesIn(d).slice(0, 60);
    saveToReply('tiles', { srcs: pickTiles.map(bgImage) });
  }
  function waitTiles() {
    var last = -1, still = 0;
    poll(400, 9000, function () {
      var d = pickerDialog();
      var n = d ? tilesIn(d).length : 0;
      still = n > 0 && n === last ? still + 1 : 0;
      last = n;
      if (still < 3) return false;
      postTiles(d);
      return true;
    }, function () {
      var d = pickerDialog();
      if (d) postTiles(d); else saveToReply('tiles', { ok: false, why: 'picker' });
    });
  }

  /** Ticks tile [i] of the last 'tiles' reply (exactly one new tick), then presses Done. */
  function saveToPick(i) {
    var tile = pickTiles[i];
    if (!tile || !tile.isConnected || tile.querySelector(SEL.tileTick)) return false;
    // The outermost dialog around the tile: it holds the "Done" button too.
    var d = all(SEL.dialog).filter(function (x) { return shown(x) && x.contains(tile); })[0];
    if (!d) return false;
    var before = all(SEL.tileTick, d).length;
    plainClick(tile);
    poll(200, 3000, function () {
      if (!tile.querySelector(SEL.tileTick)) return false;
      if (all(SEL.tileTick, d).length !== before + 1) { saveToReply('added', { ok: false, why: 'ticks' }); return true; }
      var done = all(SEL.doneButton, d).filter(function (b) { return SEL.doneText.test(text(b)); })[0];
      if (!done) { saveToReply('added', { ok: false, why: 'done' }); return true; }
      done.click();
      // Wait for the picker to close (the request is on its way), then the app reloads to verify.
      poll(250, 6000, function () {
        if (d.isConnected && shown(d)) return false;
        setTimeout(function () { saveToReply('added'); }, 1000);
        return true;
      }, function () { saveToReply('added'); });
      return true;
    }, function () { saveToReply('added', { ok: false, why: 'tick' }); });
    return true;
  }

  /** After a reload of the collection page: is [code] in it now? */
  function saveToVerify(code) {
    if (!SEL.collectionPath.test(location.pathname)) return false;
    poll(400, 10000, function () {
      if (!hasPost(code)) return false;
      saveToReply('verify');
      return true;
    }, function () { saveToReply('verify', { ok: false }); });
    return true;
  }

  function guard(fn) {
    return function () {
      try { return fn.apply(null, arguments); } catch (e) { return false; }
    };
  }

  window.InstaTV = {
    /** Re-injection on an already set-up page (every reel change): only re-tag the page type. */
    mark: guard(function () { markPage(); return true; }),
    act: guard(function (name) {
      markPage();
      var f = Object.prototype.hasOwnProperty.call(ACTIONS, name) ? ACTIONS[name] : null;
      return f ? f() === true : false;
    }),
    comments: guard(comments),
    likeComment: guard(likeComment),
    collections: guard(collections),
    playlist: guard(playlist),
    username: guard(function () { return myUsername() || ''; }),
    saveToThumb: guard(saveToThumb),
    saveToOpen: guard(saveToOpen),
    saveToPick: guard(saveToPick),
    saveToVerify: guard(saveToVerify),
    /** 'liked' | 'unliked' | '' for the current reel. */
    likeState: guard(function () {
      var el = inCurrentReel(SEL.like);
      return el ? (el.matches(SEL.liked) ? 'liked' : 'unliked') : '';
    }),
    /**
     * Background page only, on a single reel / post page: reports {code, ok, saved} through
     * post('saveState'). With toggle, first taps the page's own Save control, but only if the
     * page is verifiably the reel [code] (canonical URL), so a save can never land elsewhere.
     * With ensure (and no toggle), taps Save only if the reel is not saved yet. [was] = saved before.
     */
    saveState: guard(function (code, toggle, ensure) {
      var started = Date.now();
      function find() {
        return all(SEL.save).filter(function (s) {
          var r = s.getBoundingClientRect();
          return r.width > 0 && !inDialog(s);
        })[0] || null;
      }
      function pageCode() {
        var c = document.querySelector(SEL.canonical);
        var m = c && SEL.postPath.exec(new URL(c.href, location.origin).pathname);
        return m ? m[2] : '';
      }
      var was = null;
      function report(ok, el) {
        post('saveState', { code: code, ok: ok, saved: !!(el && el.matches(SEL.saved)), was: was === true });
      }
      var timer = setInterval(function () {
        try {
          var el = find();
          if (!el || pageCode() !== code) {
            if (Date.now() - started > 8000) { clearInterval(timer); report(false, null); }
            return;
          }
          clearInterval(timer);
          was = el.matches(SEL.saved);
          if (!toggle && !(ensure && !was)) { report(true, el); return; }
          click(el);
          var t2 = setInterval(function () {
            var now = find();
            if (now && now.matches(SEL.saved) !== was) { clearInterval(t2); report(true, now); }
            else if (Date.now() - started > 10000) { clearInterval(t2); report(false, now); }
          }, 250);
        } catch (e) { clearInterval(timer); report(false, null); }
      }, 300);
      return true;
    })
  };
})();
