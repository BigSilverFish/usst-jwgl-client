(function () {
  if (globalThis.UsstWatermarkRemover) return;

  var STYLE_ID = 'usst-watermark-hide-style';
  var ATTR_HIDDEN = 'data-usst-wm-hidden';
  var ATTR_BG_HIDDEN = 'data-usst-wm-bg-hidden';
  var SUBTITLE_HOST_ID = 'usst-live-subtitle-host';

  var NAME_RE = /water[-_]?mark|shuiyin/i;
  var SAFE_TEXT_CLASS_RE = /subtitle|caption|cue|control|progress|time|duration|volume|tooltip|toast|danmu|barrage|loading|spinner/i;
  var PROTECTED_TAGS = { VIDEO: 1, BUTTON: 1, INPUT: 1, SELECT: 1, TEXTAREA: 1, A: 1, BODY: 1, HTML: 1, HEAD: 1, STYLE: 1, SCRIPT: 1 };

  var STYLE_TEXT = [
    '[' + ATTR_HIDDEN + '="1"] { opacity: 0 !important; visibility: hidden !important; background-image: none !important; }',
    '[' + ATTR_BG_HIDDEN + '="1"] { background-image: none !important; }',
    '[class*="watermark" i]:not(#' + SUBTITLE_HOST_ID + '):not(:has(video, button, input, select, textarea, a)),',
    '[id*="watermark" i]:not(#' + SUBTITLE_HOST_ID + '):not(:has(video, button, input, select, textarea, a)),',
    '[class*="water-mark" i]:not(#' + SUBTITLE_HOST_ID + '):not(:has(video, button, input, select, textarea, a)),',
    '[id*="water-mark" i]:not(#' + SUBTITLE_HOST_ID + '):not(:has(video, button, input, select, textarea, a)),',
    '[class*="water_mark" i]:not(#' + SUBTITLE_HOST_ID + '):not(:has(video, button, input, select, textarea, a)),',
    '[id*="water_mark" i]:not(#' + SUBTITLE_HOST_ID + '):not(:has(video, button, input, select, textarea, a)),',
    '[class*="shuiyin" i]:not(#' + SUBTITLE_HOST_ID + '):not(:has(video, button, input, select, textarea, a)),',
    '[id*="shuiyin" i]:not(#' + SUBTITLE_HOST_ID + '):not(:has(video, button, input, select, textarea, a)) {',
    '  opacity: 0 !important;',
    '  visibility: hidden !important;',
    '  background-image: none !important;',
    '}',
  ].join('\n');

  var enabled = true;
  var debounceTimer = null;
  var observers = [];
  var observedRoots = new WeakSet();
  var trackedShadowRoots = [];

  function ensureStyleInRoot(root, docRef) {
    if (!root) return;
    try {
      var existing = root.getElementById
        ? root.getElementById(STYLE_ID)
        : root.querySelector('#' + STYLE_ID);
      if (existing) return;
      var style = (docRef || document).createElement('style');
      style.id = STYLE_ID;
      style.textContent = STYLE_TEXT;
      if (root.head) {
        root.head.appendChild(style);
      } else if (root.documentElement) {
        root.documentElement.appendChild(style);
      } else if (root.nodeType === 11 && typeof root.appendChild === 'function') {
        // Only ShadowRoot / DocumentFragment may accept direct appendChild;
        // NEVER call document.appendChild(style) before <html> is parsed!
        root.appendChild(style);
      }
    } catch (_) {}
  }

  function removeStyleFromRoot(root) {
    if (!root) return;
    try {
      var existing = root.getElementById
        ? root.getElementById(STYLE_ID)
        : root.querySelector('#' + STYLE_ID);
      if (existing && existing.parentNode) {
        existing.parentNode.removeChild(existing);
      }
    } catch (_) {}
  }

  function getAttrString(el) {
    var id = el.id || '';
    var cls = typeof el.className === 'string'
      ? el.className
      : (el.getAttribute ? (el.getAttribute('class') || '') : '');
    return id + ' ' + cls;
  }

  function isInsideSubtitleHost(el) {
    if (!el) return false;
    if (el.id === SUBTITLE_HOST_ID) return true;
    try {
      return Boolean(el.closest && el.closest('#' + SUBTITLE_HOST_ID));
    } catch (_) {
      return false;
    }
  }

  function hasProtectedDescendants(el) {
    try {
      return Boolean(el.querySelector('video, button, input, select, textarea, a'));
    } catch (_) {
      return true;
    }
  }

  function hasAncestorVideoContainer(el) {
    var cur = el.parentElement;
    var steps = 0;
    while (cur && steps < 5) {
      try {
        if (cur.querySelector('video')) return true;
      } catch (_) {}
      cur = cur.parentElement;
      steps++;
    }
    return false;
  }

  function shouldHideOverlay(el, style, insideVideoBox) {
    if (style.pointerEvents !== 'none') return false;
    if (style.position !== 'fixed' && style.position !== 'absolute') return false;

    if (style.backgroundImage && style.backgroundImage.indexOf('data:image/') !== -1) {
      return true;
    }
    if (el.tagName === 'CANVAS' && insideVideoBox) {
      return true;
    }

    var text = (el.innerText || el.textContent || '').replace(/\s+/g, ' ').trim();
    if (text.length < 2 || text.length > 80) return false;
    if (SAFE_TEXT_CLASS_RE.test(getAttrString(el))) return false;
    if (!insideVideoBox && style.position !== 'fixed') return false;

    var opacity = Number.parseFloat(style.opacity || '1');
    var hasLowOpacity = Number.isFinite(opacity) && opacity < 0.88;
    var hasTransform = Boolean(style.transform && style.transform !== 'none');
    var hasAnimation = Boolean(style.animationName && style.animationName !== 'none');
    var looksLikeIdOrBrand =
      /\d{6,}/.test(text) ||
      /\d{1,3}(?:\.\d{1,3}){3}/.test(text) ||
      /上海理工|usst/i.test(text);

    return hasLowOpacity || hasTransform || hasAnimation || looksLikeIdOrBrand;
  }

  function scanRoot(root, docRef, depth) {
    if (!enabled || !root || depth > 4) return;
    if (depth === 0 && docRef) {
      ensureStyleInRoot(docRef, docRef);
    }
    var win = (docRef && docRef.defaultView) || window;
    var elements;
    try {
      elements = root.querySelectorAll('*');
    } catch (_) {
      return;
    }

    for (var i = 0; i < elements.length; i++) {
      var el = elements[i];
      if (!el || isInsideSubtitleHost(el)) continue;

      if (el.shadowRoot) {
        if (trackedShadowRoots.indexOf(el.shadowRoot) === -1) {
          trackedShadowRoots.push(el.shadowRoot);
        }
        ensureStyleInRoot(el.shadowRoot, docRef);
        observeRoot(el.shadowRoot);
        scanRoot(el.shadowRoot, docRef, depth + 1);
      }

      var tag = el.tagName;
      if (PROTECTED_TAGS[tag]) continue;

      var style;
      try {
        style = win.getComputedStyle(el);
      } catch (_) {
        continue;
      }
      if (!style) continue;

      var protectedChildren = hasProtectedDescendants(el);
      if (protectedChildren) {
        if (style.backgroundImage && style.backgroundImage.indexOf('data:image/') !== -1) {
          el.setAttribute(ATTR_BG_HIDDEN, '1');
        }
        continue;
      }

      if (NAME_RE.test(getAttrString(el))) {
        el.setAttribute(ATTR_HIDDEN, '1');
        continue;
      }

      var insideVideoBox = hasAncestorVideoContainer(el);
      if (shouldHideOverlay(el, style, insideVideoBox)) {
        el.setAttribute(ATTR_HIDDEN, '1');
      }
    }
  }

  function observeRoot(targetNode) {
    if (!enabled || !targetNode || observedRoots.has(targetNode)) return;
    if (typeof MutationObserver !== 'function') return;
    try {
      var obs = new MutationObserver(function () {
        scheduleScan();
      });
      obs.observe(targetNode, {
        childList: true,
        subtree: true,
        attributes: true,
        attributeFilter: ['style', 'class'],
      });
      observedRoots.add(targetNode);
      observers.push(obs);
    } catch (_) {}
  }

  function scanAll() {
    if (!enabled) return;
    if (document.body || document.documentElement) {
      scanRoot(document, document, 0);
      observeRoot(document.body || document.documentElement);
    }
    var iframes;
    try {
      iframes = document.querySelectorAll('iframe');
    } catch (_) {
      return;
    }
    for (var i = 0; i < iframes.length; i++) {
      try {
        var fDoc = iframes[i].contentDocument;
        if (fDoc) {
          scanRoot(fDoc, fDoc, 0);
          observeRoot(fDoc.body || fDoc.documentElement);
        }
      } catch (_) {}
    }
  }

  function scheduleScan() {
    if (!enabled || debounceTimer) return;
    debounceTimer = setTimeout(function () {
      debounceTimer = null;
      scanAll();
    }, 250);
  }

  function clearMarksInRoot(root) {
    if (!root) return;
    try {
      var hidden = root.querySelectorAll('[' + ATTR_HIDDEN + '], [' + ATTR_BG_HIDDEN + ']');
      for (var i = 0; i < hidden.length; i++) {
        hidden[i].removeAttribute(ATTR_HIDDEN);
        hidden[i].removeAttribute(ATTR_BG_HIDDEN);
      }
    } catch (_) {}
  }

  function restoreAll() {
    if (debounceTimer) {
      clearTimeout(debounceTimer);
      debounceTimer = null;
    }
    for (var i = 0; i < observers.length; i++) {
      try {
        observers[i].disconnect();
      } catch (_) {}
    }
    observers = [];
    observedRoots = new WeakSet();

    removeStyleFromRoot(document);
    clearMarksInRoot(document);

    for (var s = 0; s < trackedShadowRoots.length; s++) {
      removeStyleFromRoot(trackedShadowRoots[s]);
      clearMarksInRoot(trackedShadowRoots[s]);
    }
    trackedShadowRoots = [];

    try {
      var iframes = document.querySelectorAll('iframe');
      for (var f = 0; f < iframes.length; f++) {
        try {
          var fDoc = iframes[f].contentDocument;
          if (fDoc) {
            removeStyleFromRoot(fDoc);
            clearMarksInRoot(fDoc);
          }
        } catch (_) {}
      }
    } catch (_) {}
  }

  function setEnabled(nextEnabled) {
    var flag = Boolean(nextEnabled);
    if (flag === enabled) {
      if (enabled) scanAll();
      return;
    }
    enabled = flag;
    if (enabled) {
      scanAll();
    } else {
      restoreAll();
    }
  }

  document.addEventListener('fullscreenchange', function () {
    if (enabled) scheduleScan();
  });

  if (document.readyState === 'loading') {
    if (document.head || document.documentElement) {
      ensureStyleInRoot(document, document);
    }
    document.addEventListener('DOMContentLoaded', function () {
      if (enabled) scanAll();
    });
  } else {
    scanAll();
  }

  globalThis.UsstWatermarkRemover = {
    setEnabled: setEnabled,
    isEnabled: function () { return enabled; },
    scanNow: scanAll,
  };
})();
