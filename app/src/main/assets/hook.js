// Runs at document start inside the hidden WebView.
// Keeps a copy of any response the Instagram page itself loads that contains
// media data, so extract.js can find the post even when it is not embedded in the HTML.
(function () {
  if (window.__rsHooked) return;
  window.__rsHooked = true;
  window.__rsCaptured = [];

  function keep(text) {
    try {
      if (typeof text !== 'string' || text.length > 8000000) return;
      if (text.indexOf('video_versions') === -1 && text.indexOf('carousel_media') === -1) return;
      if (window.__rsCaptured.length >= 40) window.__rsCaptured.shift();
      window.__rsCaptured.push(text);
    } catch (e) { /* ignore */ }
  }

  var originalFetch = window.fetch;
  if (originalFetch) {
    window.fetch = function () {
      return originalFetch.apply(this, arguments).then(function (response) {
        try { response.clone().text().then(keep, function () {}); } catch (e) { /* ignore */ }
        return response;
      });
    };
  }

  var originalSend = XMLHttpRequest.prototype.send;
  XMLHttpRequest.prototype.send = function () {
    this.addEventListener('load', function () {
      try {
        if (this.responseType === '' || this.responseType === 'text') keep(this.responseText);
      } catch (e) { /* ignore */ }
    });
    return originalSend.apply(this, arguments);
  };
})();
