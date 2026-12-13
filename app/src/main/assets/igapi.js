// Data calls for the native player. Runs in a hidden WebView sitting on https://www.instagram.com/robots.txt
// (same origin, no scripts or media of its own), so fetch() carries the browser's own cookies and user agent.
// Replies go to InstaTVApi.reply(id, status, url, body). Status 0 is a transport failure;
// -2 means the token page loaded but its bootstrap fields were missing. Tokens stay on this page.
(function () {
  if (location.href !== 'https://www.instagram.com/robots.txt') return false;
  if (window.IgApi) return true;
  var APP = '1217981644879628';
  var ASBD = '359341';
  var REFERRER = 'https://www.instagram.com/reels/';
  var tok = null;
  var tokAt = 0;
  var claim = '0';
  var active = null;
  var REQUEST_MS = 9000;
  var MAX_BODY = 8000000;

  function cookie(n) {
    var m = document.cookie.match(new RegExp('(?:^|; )' + n + '=([^;]*)'));
    return m ? decodeURIComponent(m[1]) : '';
  }
  function loginUrl(u) {
    if (!u) return false;
    var url = new URL(u);
    return url.protocol === 'https:' && /(^|\.)instagram\.com$/.test(url.hostname) &&
      /^\/(accounts\/login|challenge|checkpoint)(\/|$)/.test(url.pathname);
  }

  // fb_dtsg / lsd / app id from the reels page HTML, read as text (nothing of it runs). Cached 30 min.
  function tokens(signal) {
    if (tok && Date.now() - tokAt < 30 * 60000) return Promise.resolve(tok);
    return fetch('/reels/', { credentials: 'include', referrer: REFERRER, cache: 'no-store', signal: signal }).then(function (r) {
      if (r.status !== 200 || loginUrl(r.url)) throw { response: r };
      return r.text();
    }).then(function (h) {
      function g(re) { var m = h.match(re); return m ? m[1] : ''; }
      var t = {
        dtsg: g(/"DTSGInitialData",\[\],\{"token":"([^"]+)"/),
        lsd: g(/"LSD",\[\],\{"token":"([^"]+)"/),
        app: g(/"X-IG-App-ID":"(\d+)"/) || APP,
        bkv: g(/"WebBloksVersioningID",\[\],\{"versioningID":"([0-9a-f]{16,128})"/)   // Bloks version, optional
      };
      if (!t.dtsg || !t.lsd) throw { status: -2 };
      tok = t;
      tokAt = Date.now();
      return t;
    });
  }

  function keepClaim(r) {
    var c = r.headers.get('x-ig-set-www-claim');
    if (c && /^[A-Za-z0-9:._=+\/-]{1,200}$/.test(c)) claim = c;
    return r;
  }

  function rest(spec, signal) {
    return fetch(spec.path, {
      credentials: 'include',
      referrer: REFERRER,
      cache: 'no-store',
      signal: signal,
      headers: {
        'X-CSRFToken': cookie('csrftoken'),
        'X-IG-App-ID': tok ? tok.app : APP,
        'X-Requested-With': 'XMLHttpRequest',
        'X-ASBD-ID': ASBD,
        'X-IG-WWW-Claim': claim,
        'Accept': '*/*'
      }
    }).then(keepClaim);
  }

  function gql(spec, signal) {
    return tokens(signal).then(function (t) {
      var jz = 0;
      for (var i = 0; i < t.dtsg.length; i++) jz += t.dtsg.charCodeAt(i);
      var b = new URLSearchParams({
        av: cookie('ds_user_id'), __d: 'www', __user: '0', __a: '1', __comet_req: '7',
        fb_dtsg: t.dtsg, jazoest: '2' + jz, lsd: t.lsd,
        fb_api_caller_class: 'RelayModern', fb_api_req_friendly_name: spec.name,
        server_timestamps: 'true', variables: JSON.stringify(spec.vars), doc_id: spec.doc
      });
      var headers = {
        'Content-Type': 'application/x-www-form-urlencoded',
        'X-CSRFToken': cookie('csrftoken'),
        'X-IG-App-ID': t.app,
        'X-FB-LSD': t.lsd,
        'X-FB-Friendly-Name': spec.name,
        'X-ASBD-ID': ASBD
      };
      if (spec.route) b.set('__crn', spec.route);
      if (spec.root) headers['X-Root-Field-Name'] = spec.root;
      return fetch('/api/graphql', {
        method: 'POST',
        credentials: 'include',
        referrer: REFERRER,
        headers: headers,
        signal: signal,
        body: b.toString()
      });
    });
  }

  // Bloks screens / actions (POST /async/wbloks/fetch/), as the site's "Your activity" pages send them.
  function bloks(spec, signal) {
    return tokens(signal).then(function (t) {
      var jz = 0;
      for (var i = 0; i < t.dtsg.length; i++) jz += t.dtsg.charCodeAt(i);
      var b = new URLSearchParams({
        __d: 'www', __user: '0', __a: '1', __comet_req: '7',
        fb_dtsg: t.dtsg, jazoest: '2' + jz, lsd: t.lsd, params: JSON.stringify(spec.params || {})
      });
      var q = '?appid=' + encodeURIComponent(spec.appid) + '&type=' + (spec.type === 'action' ? 'action' : 'app') +
        (t.bkv ? '&__bkv=' + t.bkv : '');
      return fetch('/async/wbloks/fetch/' + q, {
        method: 'POST',
        credentials: 'include',
        referrer: 'https://www.instagram.com/your_activity/interactions/likes/',
        signal: signal,
        headers: { 'Content-Type': 'application/x-www-form-urlencoded', 'X-FB-LSD': t.lsd, 'X-ASBD-ID': ASBD },
        body: b.toString()
      });
    });
  }

  window.IgApi = {
    run: function (id, spec, resetSessionData) {
      if (active !== null) return false;
      if (resetSessionData) { tok = null; claim = '0'; }
      var controller = typeof AbortController === 'function' ? new AbortController() : null;
      var signal = controller ? controller.signal : undefined;
      var response = null;
      active = id;

      function complete(status, url, body) {
        if (active !== id) return;
        active = null;
        clearTimeout(timer);
        try { InstaTVApi.reply(id, status, String(url || ''), body && body.length <= MAX_BODY ? body : ''); } catch (e) {}
      }

      function read(r) {
        response = r;
        if (loginUrl(r.url) || r.status === 401 || r.status === 429 || r.status >= 500) {
          return complete(r.status, r.url, '');
        }
        return r.text().then(function (body) { complete(r.status, r.url, body); }, failed);
      }

      function failed() {
        if (response && response.status !== 200) complete(response.status, response.url, '');
        else complete(0, '', '');
      }

      var timer = controller ? setTimeout(function () {
        controller.abort();
        failed();
      }, REQUEST_MS) : null;
      Promise.resolve().then(function () {
        if (spec.kind === 'rest') return rest(spec, signal);
        if (spec.kind === 'bloks') return bloks(spec, signal);
        return gql(spec, signal);
      }).then(read, function (e) {
        if (e && e.response) return read(e.response);
        complete(e && e.status === -2 ? -2 : 0, '', '');
      }).catch(failed);
      return true;
    }
  };
  return true;
})();
