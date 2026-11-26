// Runs inside the hidden WebView after an Instagram post page has loaded.
// Finds the post's media object and sends it to the app through RSBridge.result(json).
//
// Order of attempts:
//   1. Data Instagram already put in the page (script tags + responses captured by hook.js).
//      Tested logged out on 2026-11-25: public reels include video_dash_manifest here.
//   2. Logged in:  GET  /api/v1/media/{pk}/info/      (same call yt-dlp makes with cookies)
//      Logged out: POST /api/graphql (PolarisLoggedOutDesktopWWWPostRootContentQuery, yt-dlp 2026.11.23)
//   3. Wait a few seconds for the page's own requests, then check again.
async function __rsExtract(code) {
  var ALPHABET = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_';
  var IG_HEADERS = { 'X-IG-App-ID': '936619743392459', 'X-ASBD-ID': '359341', 'X-IG-WWW-Claim': '0', 'Accept': '*/*' };
  var GRAPHQL_DOC_ID = '27130156389949648';
  var log = [];

  function send(obj) { RSBridge.result(JSON.stringify(obj)); }
  function sleep(ms) { return new Promise(function (r) { setTimeout(r, ms); }); }
  function onLoginPage() { return location.pathname.indexOf('/accounts/login') === 0 || location.pathname.indexOf('/challenge') === 0; }
  function hasVideo(n) { return !!(n && (n.video_versions || n.video_dash_manifest || (n.carousel_media && n.carousel_media.length))); }
  function hasAnyMedia(n) { return !!(n && (hasVideo(n) || n.image_versions2)); }

  try {
    if (!code) {
      var m = location.pathname.match(/\/(?:p|reels?|tv)\/([A-Za-z0-9_-]+)/);
      code = m ? m[1] : null;
    }
    var loggedIn = document.cookie.indexOf('ds_user_id=') !== -1;
    if (!code) {
      return send({ ok: false, loginRequired: !loggedIn && onLoginPage(), error: 'Could not find a post in ' + location.pathname, log: log });
    }

    var short = code.length > 28 ? code.slice(0, -28) : code;
    var pkBig = BigInt(0);
    for (var i = 0; i < short.length; i++) pkBig = pkBig * BigInt(64) + BigInt(ALPHABET.indexOf(short[i]));
    var pk = pkBig.toString();

    function collect(node, out, depth) {
      if (!node || typeof node !== 'object' || depth > 80) return;
      if (Array.isArray(node)) { for (var j = 0; j < node.length; j++) collect(node[j], out, depth + 1); return; }
      if ((node.code === code || (node.pk != null && String(node.pk) === pk)) && hasAnyMedia(node)) out.push(node);
      for (var k in node) { var v = node[k]; if (v && typeof v === 'object') collect(v, out, depth + 1); }
    }
    function score(n) {
      return (n.video_dash_manifest ? 4 : 0) + (n.video_versions ? 2 : 0) + (n.carousel_media ? 2 : 0) + (n.image_versions2 ? 1 : 0);
    }
    function best(list) {
      var b = null, bs = -1;
      for (var j = 0; j < list.length; j++) { var s = score(list[j]); if (s > bs) { bs = s; b = list[j]; } }
      return b;
    }
    function parseTexts(texts) {
      var out = [];
      for (var j = 0; j < texts.length; j++) {
        var t = texts[j];
        if (!t || t.indexOf(code) === -1 && t.indexOf(pk) === -1) continue;
        t = t.replace(/^for \(;;\);/, '');
        try { collect(JSON.parse(t), out, 0); continue; } catch (e) { /* maybe several JSON lines */ }
        var lines = t.split('\n');
        for (var l = 0; l < lines.length; l++) {
          if (!lines[l].trim()) continue;
          try { collect(JSON.parse(lines[l]), out, 0); } catch (e) { /* skip */ }
        }
      }
      return best(out);
    }
    function fromPage() {
      var texts = [];
      var scripts = document.querySelectorAll('script[type="application/json"]');
      for (var j = 0; j < scripts.length; j++) texts.push(scripts[j].textContent);
      return parseTexts(texts.concat(window.__rsCaptured || []));
    }

    var photoOnly = null;
    // media_type 1 = photo post: its image data is complete, so no need to wait for video data.
    function isPhotoPost(n) { return !!(n && n.media_type === 1 && n.image_versions2); }
    function check(item, via) {
      if (hasVideo(item) || isPhotoPost(item)) { send({ ok: true, item: item, via: via, loggedIn: loggedIn, code: code }); return true; }
      if (hasAnyMedia(item)) photoOnly = item;
      return false;
    }

    // 1. Already in the page
    if (check(fromPage(), 'page')) return;

    // 2. Ask Instagram the same way its website does
    if (loggedIn) {
      try {
        var r = await fetch('/api/v1/media/' + pk + '/info/', { headers: IG_HEADERS, credentials: 'include' });
        var j = await r.json();
        if (check(j && j.items && j.items[0], 'api')) return;
        log.push('api: HTTP ' + r.status);
      } catch (e) { log.push('api: ' + e); }
    } else {
      try {
        var html = document.documentElement.innerHTML;
        var lsdMatch = html.match(/"LSD",\[\],\{"token":"([^"]+)"/);
        var lsd = lsdMatch ? lsdMatch[1] : null;
        if (!lsd) {
          try { var eq = document.getElementById('__eqmc'); lsd = eq ? JSON.parse(eq.textContent).l : null; } catch (e) { /* ignore */ }
        }
        var ruling = {};
        try {
          var rr = await fetch('/api/v1/web/get_ruling_for_content/?content_type=MEDIA&target_id=' + pk, { headers: IG_HEADERS, credentials: 'include' });
          ruling = await rr.json();
        } catch (e) { log.push('ruling: ' + e); }
        var csrfMatch = document.cookie.match(/csrftoken=([^;]+)/);
        var headers = Object.assign({}, IG_HEADERS, {
          'Content-Type': 'application/x-www-form-urlencoded',
          'X-FB-Friendly-Name': 'PolarisLoggedOutDesktopWWWPostRootContentQuery',
          'X-Requested-With': 'XMLHttpRequest'
        });
        if (csrfMatch && ruling && ruling.status === 'ok') headers['X-CSRFToken'] = csrfMatch[1];
        if (lsd) headers['X-FB-LSD'] = lsd;
        var body = new URLSearchParams({
          lsd: lsd || '',
          fb_api_caller_class: 'RelayModern',
          fb_api_req_friendly_name: 'PolarisLoggedOutDesktopWWWPostRootContentQuery',
          server_timestamps: 'true',
          variables: JSON.stringify({ media_id: pk }),
          doc_id: GRAPHQL_DOC_ID
        });
        var gr = await fetch('/api/graphql', { method: 'POST', headers: headers, body: body, credentials: 'include' });
        var text = await gr.text();
        var gj = null;
        try { gj = JSON.parse(text.replace(/^for \(;;\);/, '')); } catch (e) { /* not JSON */ }
        var media = gj && gj.data && gj.data.xig_polaris_media;
        if (check(media && media.if_not_gated_logged_out, 'graphql')) return;
        var why = [ruling && ruling.title, ruling && ruling.description].filter(Boolean).join(': ');
        if (why) log.push('ruling: ' + why);
        log.push('graphql: HTTP ' + gr.status);
        if (/Restricted/i.test(why)) {
          return send({ ok: false, loginRequired: true, error: 'Instagram says: ' + why, log: log });
        }
      } catch (e) { log.push('graphql: ' + e); }
    }

    // 3. Give the page a few seconds to load the data itself
    for (var w = 0; w < 16; w++) {
      if (onLoginPage()) break;
      await sleep(500);
      if (check(fromPage(), 'late')) return;
    }

    if (photoOnly) return send({ ok: true, item: photoOnly, via: 'photo', loggedIn: loggedIn, code: code });

    var isPrivate = code.length > 28;
    var loginWall = onLoginPage();
    var message;
    if (loggedIn) message = 'Instagram did not return this post, even with your login. It may be deleted or from a private account you don\'t follow.';
    else if (isPrivate) message = 'This post is from a private account. Log in with an account that follows it.';
    else if (loginWall) message = 'Instagram is asking for a login before it shows this post.';
    else message = 'Instagram did not return the video for this post.';
    send({ ok: false, loginRequired: !loggedIn, error: message, log: log, path: location.pathname });
  } catch (e) {
    send({ ok: false, error: 'Extractor crashed: ' + e, log: log });
  }
}
