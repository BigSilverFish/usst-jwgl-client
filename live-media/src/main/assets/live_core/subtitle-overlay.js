(function () {
  if (globalThis.UsstSubtitleOverlay) return;

  var HOST_ID = 'usst-live-subtitle-host';

  function clamp(val, min, max) {
    return Math.min(max, Math.max(min, val));
  }

  var options = {
    visible: false,
    fontSize: 18,
    opacity: 0.78,
    maxLines: 2,
  };

  var latestState = {
    finalText: '',
    interimText: '',
    status: '',
  };

  var hostEl = null;
  var boxEl = null;
  var finalEl = null;
  var interimEl = null;
  var statusEl = null;
  var dragState = null;

  function ensureMounted() {
    if (hostEl && document.contains(hostEl)) {
      reattachToFullscreenRoot();
      return;
    }

    hostEl = document.createElement('div');
    hostEl.id = HOST_ID;
    hostEl.style.position = 'fixed';
    hostEl.style.left = '50%';
    hostEl.style.bottom = '72px';
    hostEl.style.transform = 'translateX(-50%)';
    hostEl.style.zIndex = '2147483647';
    hostEl.style.maxWidth = 'min(82vw, 860px)';
    hostEl.style.pointerEvents = 'auto';

    var shadow = hostEl.attachShadow({ mode: 'open' });
    var style = document.createElement('style');
    style.textContent = [
      ':host { all: initial; position: fixed; z-index: 2147483647; }',
      '.wrap {',
      '  font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", "PingFang SC", "Microsoft YaHei", sans-serif;',
      '  color: #ffffff;',
      '  background: rgba(15, 23, 42, var(--bg-alpha, 0.78));',
      '  backdrop-filter: blur(8px);',
      '  border: 1px solid rgba(255, 255, 255, 0.16);',
      '  border-radius: 12px;',
      '  padding: 10px 16px;',
      '  box-shadow: 0 8px 28px rgba(0, 0, 0, 0.36);',
      '  cursor: grab;',
      '  user-select: none;',
      '  text-align: center;',
      '  line-height: 1.45;',
      '}',
      '.wrap:active { cursor: grabbing; }',
      '.status { font-size: 11px; color: #93c5fd; margin-bottom: 2px; display: none; }',
      '.status.show { display: block; }',
      '.final { font-size: var(--sub-size, 18px); font-weight: 500; text-shadow: 0 1px 2px rgba(0,0,0,0.6); }',
      '.interim { font-size: calc(var(--sub-size, 18px) * 0.88); color: #cbd5e1; margin-top: 2px; font-style: italic; }',
      '.hidden { display: none !important; }',
    ].join('\n');

    boxEl = document.createElement('div');
    boxEl.className = 'wrap hidden';

    statusEl = document.createElement('div');
    statusEl.className = 'status';

    finalEl = document.createElement('div');
    finalEl.className = 'final';

    interimEl = document.createElement('div');
    interimEl.className = 'interim';

    boxEl.appendChild(statusEl);
    boxEl.appendChild(finalEl);
    boxEl.appendChild(interimEl);
    shadow.appendChild(style);
    shadow.appendChild(boxEl);

    boxEl.addEventListener('pointerdown', onPointerDown);
    reattachToFullscreenRoot();
    render();
  }

  function reattachToFullscreenRoot() {
    if (!hostEl) return;
    var root = document.fullscreenElement || document.documentElement || document.body;
    if (root && hostEl.parentElement !== root) {
      root.appendChild(hostEl);
    }
  }

  function onPointerDown(e) {
    if (e.button !== 0 || !hostEl) return;
    var rect = hostEl.getBoundingClientRect();
    hostEl.style.transform = 'none';
    hostEl.style.bottom = 'auto';
    hostEl.style.left = rect.left + 'px';
    hostEl.style.top = rect.top + 'px';
    dragState = {
      startX: e.clientX,
      startY: e.clientY,
      origLeft: rect.left,
      origTop: rect.top,
      width: rect.width,
      height: rect.height,
    };
    window.addEventListener('pointermove', onPointerMove);
    window.addEventListener('pointerup', onPointerUp, { once: true });
  }

  function onPointerMove(e) {
    if (!dragState || !hostEl) return;
    var nextLeft = clamp(
      dragState.origLeft + (e.clientX - dragState.startX),
      8,
      Math.max(8, window.innerWidth - dragState.width - 8),
    );
    var nextTop = clamp(
      dragState.origTop + (e.clientY - dragState.startY),
      8,
      Math.max(8, window.innerHeight - dragState.height - 8),
    );
    hostEl.style.left = nextLeft + 'px';
    hostEl.style.top = nextTop + 'px';
  }

  function onPointerUp() {
    dragState = null;
    window.removeEventListener('pointermove', onPointerMove);
  }

  function render() {
    if (!boxEl) return;
    boxEl.style.setProperty('--sub-size', options.fontSize + 'px');
    boxEl.style.setProperty('--bg-alpha', String(options.opacity));

    var hasContent = Boolean(latestState.finalText || latestState.interimText || latestState.status);
    if (!options.visible || !hasContent) {
      boxEl.classList.add('hidden');
      return;
    }
    boxEl.classList.remove('hidden');

    if (latestState.status && !latestState.finalText && !latestState.interimText) {
      statusEl.textContent = latestState.status;
      statusEl.classList.add('show');
    } else {
      statusEl.textContent = '';
      statusEl.classList.remove('show');
    }

    finalEl.textContent = latestState.finalText || '';
    finalEl.style.display = latestState.finalText ? 'block' : 'none';

    interimEl.textContent = latestState.interimText || '';
    interimEl.style.display = latestState.interimText ? 'block' : 'none';
  }

  document.addEventListener('fullscreenchange', reattachToFullscreenRoot);

  globalThis.UsstSubtitleOverlay = {
    mount: function () {
      ensureMounted();
    },
    unmount: function () {
      if (hostEl && hostEl.parentElement) {
        hostEl.parentElement.removeChild(hostEl);
      }
      hostEl = null;
      boxEl = null;
    },
    setOptions: function (nextOpts) {
      if (!nextOpts || typeof nextOpts !== 'object') return;
      if (typeof nextOpts.visible === 'boolean') options.visible = nextOpts.visible;
      if (Number.isFinite(Number(nextOpts.fontSize))) {
        options.fontSize = clamp(Number(nextOpts.fontSize), 12, 36);
      }
      if (Number.isFinite(Number(nextOpts.opacity))) {
        options.opacity = clamp(Number(nextOpts.opacity), 0.25, 0.96);
      }
      if (options.visible) ensureMounted();
      render();
    },
    update: function (state) {
      if (!state || typeof state !== 'object') return;
      if ('finalText' in state) latestState.finalText = String(state.finalText || '');
      if ('interimText' in state) latestState.interimText = String(state.interimText || '');
      if ('status' in state) latestState.status = String(state.status || '');
      if (options.visible) ensureMounted();
      render();
    },
  };
})();
