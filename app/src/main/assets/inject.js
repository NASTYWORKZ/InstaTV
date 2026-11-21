// InstaTV page layer. Injected on every page load and in-page navigation (idempotent).
// Contract: window.InstaTV = { act(name) -> boolean, comments(), collections(), playlist() }.
// The three reply functions answer through InstaTVNative.post(kind, json). Every exported
// function returns false instead of throwing.
(function () {
  'use strict';

  // ---- Every Instagram-specific selector / text pattern lives here. ----
  var SEL = {
    like: 'svg[aria-label="Like"], svg[aria-label="Unlike"]',
    save: 'svg[aria-label="Save"], svg[aria-label="Remove"]',
    saved: 'svg[aria-label="Remove"]',
    comment: 'svg[aria-label="Comment"]',
    close: 'svg[aria-label="Close"], [aria-label="Close"]',
    mute: '[aria-label*="udio"]',
    searchLink: 'a[href="/explore/search/"]',
    exploreLink: 'a[href="/explore/"]',
    reelsLink: 'a[href="/reels/"]',
    profileLink: 'a[href^="/"] svg[aria-label="Profile"]',   // navigation Profile link only, never avatars
    dialog: '[role="dialog"]',
    composer: 'textarea, input, [contenteditable="true"], [role="textbox"]',
    clickable: 'button, [role="button"], a',
    savedLink: 'a[href*="/saved/"]',
    postLink: 'a[href*="/p/"], a[href*="/reel/"]',
    userLink: 'a[href^="/"]',
    textSpan: 'span, div[dir="auto"]',
    appBanner: 'a, button, [role="button"]',
    // text patterns
    saveToCollectionText: /^(save to collection|add to collection|save to…?|add to…?)$/i,
    appBannerText: /^(open( in)? (the )?app|use the app|get the app|open instagram)$/i,
    addCommentText: /add a comment/i,
    commentNoise: /^(reply|replies|see translation|view all.*|view replies.*|hide replies|\d+\s*[smhdwy]|\d+\s*(likes?|replies?)|like|liked by.*|edited|author|pinned|verified|·|•)$/i,
    usernameHref: /^\/([A-Za-z0-9._]{1,30})\/$/,
    username: /^[A-Za-z0-9._]{1,30}$/,
    commentsPath: /\/comments\/?$/,
    savedPath: /^\/[A-Za-z0-9._]{1,30}\/saved\/?$/,
    reservedPaths: /^\/(explore|reels|reel|p|accounts|direct|stories|about|legal|developer|web|challenge)\//
  };

  function pageType() {
    var p = location.pathname;
    if (/^\/(accounts\/(login|signup|emailsignup|onetap)|challenge)/.test(p)) return 'login';
    if (SEL.commentsPath.test(p)) return 'comments';
    if (/^\/(reels?)\//.test(p)) return 'reel';
    if (/^\/p\//.test(p)) return 'post';
    return 'other';
  }
  function markPage() {
    try { document.documentElement.setAttribute('data-instatv-page', pageType()); } catch (e) {}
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
    var nodes = all(sel).filter(function (n) {
      if (inDialog(n)) return false;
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
    if (typeof t.click === 'function') t.click();
    else t.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true, view: window }));
    return true;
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

  function step(dir) {
    var v = currentVideo();
    if (!v) return false;
    var sc = scrollableAncestor(v);
    var h = sc === document.scrollingElement || sc === document.documentElement ? innerHeight : sc.clientHeight;
    sc.scrollBy({ top: dir * h, left: 0, behavior: 'instant' });
    return true;
  }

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

  function myUsername() {
    var links = all(SEL.profileLink).map(function (n) { return n.closest('a'); });
    for (var i = 0; i < links.length; i++) {
      var m = links[i] && SEL.usernameHref.exec(links[i].getAttribute('href') || '');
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
    return topDialog();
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

  /** Marks the dialog that appears within 3s after opening comments, but only if it is the comment sheet. */
  function markNewSheet(before) {
    var started = Date.now();
    var timer = setInterval(function () {
      try {
        var fresh = all(SEL.dialog).filter(function (d) { return before.indexOf(d) < 0 && isCommentSheet(d); });
        if (fresh.length) {
          fresh[fresh.length - 1].setAttribute('data-instatv-sheet', '1');
          clearInterval(timer);
        } else if (Date.now() - started > 3000) {
          clearInterval(timer);
        }
      } catch (e) { clearInterval(timer); }
    }, 150);
  }

  function scrapeComments() {
    var root = commentsRoot();
    if (!root) return [];
    var out = [], seen = {};
    all(SEL.userLink, root).forEach(function (a) {
      if (out.length >= 50) return;
      var m = SEL.usernameHref.exec(a.getAttribute('href') || '');
      if (!m || SEL.reservedPaths.test(m[0])) return;
      var user = text(a);
      if (!SEL.username.test(user)) return;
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
      if (!body) return;
      var key = user + '\n' + body;
      if (seen[key]) return;
      seen[key] = true;
      out.push({ user: user, text: body.slice(0, 2000) });
    });
    return out;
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
  function scrapeCollections(doc, user) {
    var out = [], seen = {};
    var base = '/' + user + '/saved/';
    all(SEL.savedLink, doc).forEach(function (a) {
      if (out.length >= 100) return;
      var href = a.getAttribute('href') || '';
      if (href.indexOf(base) !== 0 || href === base || href === base.slice(0, -1)) return;
      var raw = (a.innerText || a.textContent || '').trim().split(/\n/)[0];
      var name = (raw || a.getAttribute('aria-label') || '').replace(/\s+/g, ' ').trim();
      if (!name) {
        var img = a.querySelector('img[alt]');
        name = img ? (img.getAttribute('alt') || '').trim() : '';
      }
      var url = new URL(href, location.origin).href;
      if (!name || seen[url]) return;
      seen[url] = true;
      out.push({ name: name.slice(0, 100), url: url });
    });
    return out;
  }

  function collections() {
    var here = SEL.savedPath.exec(location.pathname);
    if (here) {
      var u = location.pathname.split('/')[1];
      post('collections', scrapeCollections(document, u));
      return;
    }
    var user = myUsername();
    if (!user) return false;
    var old = document.getElementById('instatv-saved-frame');
    if (old) old.remove();
    var f = document.createElement('iframe');
    f.id = 'instatv-saved-frame';
    f.setAttribute('aria-hidden', 'true');
    f.style.cssText = 'position:fixed;left:-10000px;top:0;width:420px;height:900px;opacity:0;pointer-events:none;border:0;';
    f.src = '/' + encodeURIComponent(user) + '/saved/';
    var started = Date.now(), lastCount = -1, stable = 0;
    function finish(items) {
      clearInterval(timer);
      post('collections', items);
      try { f.remove(); } catch (e) {}
    }
    var timer = setInterval(function () {
      try {
        var doc = f.contentDocument;
        var items = doc ? scrapeCollections(doc, user) : [];
        stable = items.length > 0 && items.length === lastCount ? stable + 1 : 0;
        lastCount = items.length;
        if (stable >= 2 || Date.now() - started > 12000) finish(items);
      } catch (e) {
        finish([]);   // cross-origin redirect (e.g. login) or blocked frame
      }
    }, 500);
    document.body.appendChild(f);
  }

  // ---- playlist ----
  function collectPostLinks(out, seen) {
    all(SEL.postLink).forEach(function (a) {
      if (out.length >= 500) return;
      if (a.closest('nav, [role="navigation"]')) return;
      var u;
      try { u = new URL(a.getAttribute('href') || '', location.origin); } catch (e) { return; }
      if (u.origin !== location.origin || !/^\/(p|reel)\/[^/]+\/?/.test(u.pathname)) return;
      var url = u.origin + u.pathname;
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
    saveToCollection: function () {
      var el = inCurrentReel(SEL.save);
      if (!el) return false;
      // Already saved: clicking would remove it, so leave it to pointer mode.
      if (el.matches && el.matches(SEL.saved)) return false;
      click(el);
      var started = Date.now();
      var timer = setInterval(function () {
        try {
          var b = findByText(SEL.saveToCollectionText);
          if (b) { clearInterval(timer); click(b); return; }
          if (Date.now() - started > 1500) {
            clearInterval(timer);
            post('actionResult', { name: 'saveToCollection', ok: false });
          }
        } catch (e) {
          clearInterval(timer);
          post('actionResult', { name: 'saveToCollection', ok: false });
        }
      }, 150);
      return true;
    },
    openComments: function () {
      var el = inCurrentReel(SEL.comment);
      if (!el) return false;
      var before = all(SEL.dialog);
      setCommentsMode(true);
      click(el);
      markNewSheet(before);
      return true;
    },
    closeOverlay: function () {
      stopComments();
      var wasOpen = document.documentElement.hasAttribute('data-instatv-comments');
      setCommentsMode(false);
      if (!wasOpen) return true;        // nothing of ours is open
      if (SEL.commentsPath.test(location.pathname)) { history.back(); return true; }
      // Only ever close the sheet we opened, never login / consent / collection-picker dialogs.
      var d = document.querySelector('[data-instatv-sheet]');
      if (!d) return true;
      d.removeAttribute('data-instatv-sheet');
      if (!isCommentSheet(d)) return true;   // re-check: never act on anything but the comment sheet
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
      if (!b.hasAttribute('data-instatv-hide') && SEL.appBannerText.test(text(b))) b.setAttribute('data-instatv-hide', '1');
    });
  }
  setInterval(function () { try { markPage(); tagBanners(); } catch (e) {} }, 1000);

  function guard(fn) {
    return function () {
      try { return fn.apply(null, arguments); } catch (e) { return false; }
    };
  }

  window.InstaTV = {
    act: guard(function (name) {
      markPage();
      var f = Object.prototype.hasOwnProperty.call(ACTIONS, name) ? ACTIONS[name] : null;
      return f ? f() === true : false;
    }),
    comments: guard(comments),
    collections: guard(collections),
    playlist: guard(playlist)
  };
})();
