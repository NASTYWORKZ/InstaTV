// Data calls for the native player. Runs in a hidden WebView sitting on https://www.instagram.com/robots.txt
// (same origin, no scripts or media of its own), so fetch() carries the browser's own cookies and user agent.
// Request shapes: docs/ig-web-api-notes.md. Replies go to InstaTVApi.reply(id, status, url, redirected, body);
// status 0 = network error, -1 = refused (login / checkpoint / no tokens). Token values never leave this page.
(function () {
  if (window.IgApi) return true;
  var APP = '1217981644879628';
  var ASBD = '359341';
  var REFERRER = 'https://www.instagram.com/reels/';
  var tok = null;
  var tokAt = 0;
  var claim = '0';

  function cookie(n) {
    var m = document.cookie.match(new RegExp('(?:^|; )' + n + '=([^;]*)'));
    return m ? decodeURIComponent(m[1]) : '';
  }
  function loginUrl(u) { return /\/accounts\/login|\/challenge|\/checkpoint/.test(u || ''); }
  function refused(reason) { var e = new Error(reason); e.refused = reason; return e; }

  // fb_dtsg / lsd / app id from the reels page HTML, read as text (nothing of it runs). Cached 30 min.
  function tokens() {
    if (tok && Date.now() - tokAt < 30 * 60000) return Promise.resolve(tok);
    return fetch('/reels/', { credentials: 'include', referrer: REFERRER }).then(function (r) {
      if (loginUrl(r.url)) throw refused('login');
      if (r.status === 401 || r.status === 403 || r.status === 429) throw refused('http ' + r.status);
      if (r.status !== 200) throw new Error('tokens http ' + r.status);
      return r.text();
    }).then(function (h) {
      function g(re) { var m = h.match(re); return m ? m[1] : ''; }
      var t = {
        dtsg: g(/"DTSGInitialData",\[\],\{"token":"([^"]+)"/),
        lsd: g(/"LSD",\[\],\{"token":"([^"]+)"/),
        app: g(/"X-IG-App-ID":"(\d+)"/) || APP,
        bkv: g(/"WebBloksVersioningID",\[\],\{"versioningID":"([0-9a-f]{16,128})"/)   // Bloks version, optional
      };
      if (!t.dtsg || !t.lsd) throw refused('no tokens');   // logged out pages carry none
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

  function rest(spec) {
    return fetch(spec.path, {
      credentials: 'include',
      referrer: REFERRER,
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

  function gql(spec) {
    return tokens().then(function (t) {
      var jz = 0;
      for (var i = 0; i < t.dtsg.length; i++) jz += t.dtsg.charCodeAt(i);
      var b = new URLSearchParams({
        av: cookie('ds_user_id'), __d: 'www', __user: '0', __a: '1', __comet_req: '7',
        fb_dtsg: t.dtsg, jazoest: '2' + jz, lsd: t.lsd,
        fb_api_caller_class: 'RelayModern', fb_api_req_friendly_name: spec.name,
        server_timestamps: 'true', variables: JSON.stringify(spec.vars), doc_id: spec.doc
      });
      return fetch('/api/graphql', {
        method: 'POST',
        credentials: 'include',
        referrer: REFERRER,
        headers: {
          'Content-Type': 'application/x-www-form-urlencoded',
          'X-CSRFToken': cookie('csrftoken'),
          'X-IG-App-ID': t.app,
          'X-FB-LSD': t.lsd,
          'X-FB-Friendly-Name': spec.name,
          'X-ASBD-ID': ASBD
        },
        body: b.toString()
      });
    });
  }

  // Bloks screens / actions (POST /async/wbloks/fetch/), as the site's "Your activity" pages send them.
  function bloks(spec) {
    return tokens().then(function (t) {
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
        headers: { 'Content-Type': 'application/x-www-form-urlencoded', 'X-FB-LSD': t.lsd, 'X-ASBD-ID': ASBD },
        body: b.toString()
      });
    });
  }

  function send(id, status, url, redirected, body) {
    try { InstaTVApi.reply(id, status, String(url || ''), !!redirected, String(body || '')); } catch (e) {}
  }

  window.IgApi = {
    reset: function () { tok = null; return true; },   // tokens are read again on the next GraphQL call
    run: function (id, spec) {
      var p = spec.kind === 'rest' ? rest(spec) : spec.kind === 'bloks' ? bloks(spec) : gql(spec);
      p.then(function (r) {
        if (loginUrl(r.url)) return send(id, -1, r.url, r.redirected, 'login');
        return r.text().then(function (t) { send(id, r.status, r.url, r.redirected, t); });
      }).catch(function (e) {
        if (e && e.refused) send(id, -1, '', false, e.refused);
        else send(id, 0, '', false, String(e && e.message || e).slice(0, 200));
      });
      return true;
    }
  };
  return true;
})();
