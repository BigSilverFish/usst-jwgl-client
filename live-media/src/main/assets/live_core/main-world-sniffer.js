(function () {
  if (window.__usst_live_sniffer_installed) return;
  window.__usst_live_sniffer_installed = true;

  var SOURCE_OUT = 'USST_LIVE_SNIFFER';
  var SOURCE_IN = 'USST_LIVE_COMMAND';

  var CAMERA_NAMES = {
    1: '教师全景',
    2: '教师特写',
    3: '学生全景',
    4: '学生特写',
    5: 'PPT大屏',
    6: '电子白板/黑板',
    7: '合成画面',
  };

  var CAMERA_LABEL_ALIASES = {
    '教师1': '教师全景',
    '教师2': '教师特写',
    '学生1': '学生全景',
    '学生2': '学生特写',
    'PPT': 'PPT大屏',
    'PPT大屏采集卡': 'PPT大屏',
    '大屏采集卡': 'PPT大屏',
    '课件': 'PPT大屏',
    '电脑屏幕': 'PPT大屏',
    '电子白板': '电子白板/黑板',
    '合成通道': '合成画面',
  };

  function resolveCameraLabel(viewNum, explicitName) {
    var n = Number(viewNum || 0);
    if (n > 0 && CAMERA_NAMES[n]) return CAMERA_NAMES[n];
    var clean = String(explicitName || '').replace(/\s*\((?:MP4|FLV|HLS|M3U8|AUDIO|VTT|SRT|MEDIA|UNKNOWN)\)\s*$/i, '').trim();
    if (!clean) return '';
    if (Object.prototype.hasOwnProperty.call(CAMERA_LABEL_ALIASES, clean)) {
      return CAMERA_LABEL_ALIASES[clean];
    }
    return clean;
  }

  var state = {
    clockWatchEnabled: false,
    clockWatchTimer: null,
    clockDomListenersBound: false,
    seenUrls: new Set(),
    perfEntryCursor: 0,
    lastEpisodesJson: '',
    lastHref: window.location.href || '',
    jwtTokenPreview: null,
    detectedVod: false,
    detectedLive: false,
  };

  function emit(type, payload) {
    try {
      window.postMessage({ source: SOURCE_OUT, type: type, payload: payload }, '*');
    } catch (_) {}
    try {
      if (window.AndroidLiveSniffer && typeof window.AndroidLiveSniffer.onEvent === 'function') {
        window.AndroidLiveSniffer.onEvent(JSON.stringify({ type: type, payload: payload }));
      }
    } catch (_) {}
  }

  function redactUrlForDiagnostic(rawUrl) {
    try {
      var u = new URL(rawUrl, window.location.href);
      ['account_token', 'token', 'jwt_token', 'Jwt-Token', 'access_token', 'auth_key'].forEach(function (k) {
        if (u.searchParams.has(k)) {
          u.searchParams.set(k, '***');
        }
      });
      return u.toString();
    } catch (_) {
      return String(rawUrl || '').split('?')[0];
    }
  }

  function classifyUrl(url, contentType) {
    var u = String(url || '').toLowerCase();
    var ct = String(contentType || '').toLowerCase();
    var pathPart = u.split('#')[0].split('?')[0];
    if (pathPart.endsWith('.vtt') || ct.indexOf('text/vtt') !== -1) return 'vtt';
    if (pathPart.endsWith('.srt') || ct.indexOf('application/x-subrip') !== -1) return 'srt';
    if (
      pathPart.endsWith('.m3u8') ||
      ct.indexOf('mpegurl') !== -1
    ) {
      return 'hls';
    }
    if (pathPart.endsWith('.flv') || ct.indexOf('video/x-flv') !== -1 || u.indexOf('.flv?') !== -1) return 'flv';
    if (pathPart.endsWith('.mp4') || pathPart.endsWith('.m4v') || ct.indexOf('video/mp4') !== -1) return 'mp4';
    if (pathPart.endsWith('.m4a') || pathPart.endsWith('.aac') || ct.indexOf('audio/') !== -1) return 'audio';
    return 'unknown';
  }

  function buildFullUrl(baseUrl, token) {
    var clean = String(baseUrl || '').trim();
    if (!clean) return '';
    var tok = String(token || '').trim();
    if (!tok || clean.indexOf('account_token=') !== -1) return clean;
    return clean + (clean.indexOf('?') !== -1 ? '&' : '?') + 'account_token=' + encodeURIComponent(tok);
  }

  function parseClockMs(raw) {
    var m = String(raw || '').trim().match(/^(\d{1,3}):([0-5]\d)(?::([0-5]\d))?$/);
    if (!m) return null;
    if (m[3] !== undefined) {
      return (Number(m[1]) * 3600 + Number(m[2]) * 60 + Number(m[3])) * 1000;
    }
    return (Number(m[1]) * 60 + Number(m[2])) * 1000;
  }

  function parseClockPair(text) {
    var m = String(text || '').match(/(\d{1,3}:[0-5]\d(?::[0-5]\d)?)\s*\/\s*(\d{1,3}:[0-5]\d(?::[0-5]\d)?)/);
    if (!m) return null;
    var cur = parseClockMs(m[1]);
    var dur = parseClockMs(m[2]);
    if (cur === null || dur === null || dur < 60000 || cur > dur + 2000) return null;
    return { currentTimeMs: cur, durationMs: dur };
  }

  function readPlayerPlaybackClock() {
    var videos = getAllVideos();
    if (videos.length > 0) {
      var chosen = videos[0];
      for (var i = 0; i < videos.length; i++) {
        var cand = videos[i];
        if (!cand.paused) {
          chosen = cand;
          break;
        }
        if ((cand.currentTime > 0 || (Number.isFinite(cand.duration) && cand.duration > 0)) && chosen.currentTime === 0) {
          chosen = cand;
        }
      }
      return {
        currentTimeMs: Math.max(0, Math.round(Number(chosen.currentTime || 0) * 1000)),
        durationMs: Number.isFinite(chosen.duration) ? Math.round(chosen.duration * 1000) : null,
        paused: Boolean(chosen.paused),
        playbackRate: Number(chosen.playbackRate) || 1,
        source: 'video',
      };
    }

    // Fallback: inspect player DOM clock when video runs in WASM/Canvas (videoCount === 0)
    try {
      var selectors = '[class*="time" i], [class*="duration" i], [class*="clock" i], [class*="progress" i]';
      var nodes = Array.from(document.querySelectorAll(selectors));
      for (var j = 0; j < nodes.length; j++) {
        var el = nodes[j];
        if (!el || el.id === 'usst-live-subtitle-host') continue;
        if (el.offsetParent === null && window.getComputedStyle(el).position !== 'fixed') continue;
        var txt = (el.innerText || el.textContent || '').trim();
        if (txt && txt.length <= 40) {
          var pair = parseClockPair(txt);
          if (pair) {
            return {
              currentTimeMs: pair.currentTimeMs,
              durationMs: pair.durationMs,
              paused: false,
              playbackRate: 1,
              source: 'dom-clock',
            };
          }
        }
      }

      var curNode = document.querySelector('[class*="current-time" i], [class*="currentTime" i], .vjs-current-time-display');
      var durNode = document.querySelector('[class*="duration" i], .vjs-duration-display');
      if (curNode && durNode) {
        var curMs = parseClockMs(curNode.innerText || curNode.textContent);
        var durMs = parseClockMs(durNode.innerText || durNode.textContent);
        if (curMs !== null && durMs !== null && durMs >= 60000 && curMs <= durMs + 2000) {
          return {
            currentTimeMs: curMs,
            durationMs: durMs,
            paused: false,
            playbackRate: 1,
            source: 'dom-clock',
          };
        }
      }

      var leafNodes = document.querySelectorAll('span, div');
      for (var k = 0; k < leafNodes.length; k++) {
        var leaf = leafNodes[k];
        if (!leaf || leaf.children.length > 2) continue;
        if (leaf.offsetParent === null && window.getComputedStyle(leaf).position !== 'fixed') continue;
        var leafText = (leaf.textContent || '').trim();
        if (!leafText || leafText.length > 24 || leafText.indexOf('/') === -1) continue;
        var leafPair = parseClockPair(leafText);
        if (leafPair) {
          return {
            currentTimeMs: leafPair.currentTimeMs,
            durationMs: leafPair.durationMs,
            paused: false,
            playbackRate: 1,
            source: 'dom-clock',
          };
        }
      }
    } catch (_) {}

    return null;
  }

  window.__usst_read_player_clock = function () {
    var clk = readPlayerPlaybackClock();
    return clk ? JSON.stringify(clk) : '';
  };

  function emitPlaybackClockTick() {
    if (!state.clockWatchEnabled) return;
    var clk = readPlayerPlaybackClock();
    if (clk) {
      emit('PLAYBACK_TIME_TICK', clk);
    }
  }

  function onWatchedVideoEvent(e) {
    if (!state.clockWatchEnabled) return;
    if (e && e.target && e.target.tagName === 'VIDEO') {
      emitPlaybackClockTick();
    }
  }

  function setTimedClockWatch(enabled) {
    var flag = Boolean(enabled);
    if (flag === state.clockWatchEnabled) {
      if (flag) emitPlaybackClockTick();
      return;
    }
    state.clockWatchEnabled = flag;
    if (state.clockWatchTimer) {
      clearInterval(state.clockWatchTimer);
      state.clockWatchTimer = null;
    }
    if (flag) {
      if (!state.clockDomListenersBound) {
        state.clockDomListenersBound = true;
        document.addEventListener('timeupdate', onWatchedVideoEvent, true);
        document.addEventListener('seeked', onWatchedVideoEvent, true);
        document.addEventListener('play', onWatchedVideoEvent, true);
        document.addEventListener('pause', onWatchedVideoEvent, true);
      }
      emitPlaybackClockTick();
      state.clockWatchTimer = setInterval(emitPlaybackClockTick, 250);
    } else if (state.clockDomListenersBound) {
      state.clockDomListenersBound = false;
      document.removeEventListener('timeupdate', onWatchedVideoEvent, true);
      document.removeEventListener('seeked', onWatchedVideoEvent, true);
      document.removeEventListener('play', onWatchedVideoEvent, true);
      document.removeEventListener('pause', onWatchedVideoEvent, true);
    }
  }

  function formatWeekToken(raw) {
    if (raw === null || raw === undefined) return '';
    var s = String(raw).trim();
    if (!s) return '';
    if (/第\s*\d+(?:\s*[-~～至到]\s*\d+)?\s*周/.test(s)) return s;
    if (/^\d+(?:\s*[-~～至到]\s*\d+)?$/.test(s)) return '第' + s.replace(/[\s~～至到]+/g, '-') + '周';
    return '';
  }

  function formatSectionToken(raw) {
    if (raw === null || raw === undefined) return '';
    var s = String(raw).trim();
    if (!s) return '';
    if (/第\s*\d+(?:\s*[-~～至到]\s*\d+)?\s*节/.test(s)) return s;
    if (/^\d+(?:\s*[-~～至到]\s*\d+)?$/.test(s)) return '第' + s.replace(/[\s~～至到]+/g, '-') + '节';
    if (/^\d+\s*[-~～至到]\s*\d+\s*节$/.test(s)) return '第' + s.replace(/[\s~～至到]+/g, '-');
    return '';
  }

  function extractWeekSectionLabelFromNode(node) {
    if (!node || typeof node !== 'object') return '';
    var combinedFields = [
      node.teclTitle,
      node.episodeTitle,
      node.courseTime,
      node.classTimeStr,
      node.sectionTime,
      node.scheduleTitle,
    ];
    for (var i = 0; i < combinedFields.length; i++) {
      var val = combinedFields[i];
      if (typeof val === 'string' && /第\s*\d+.*(?:周|节)/.test(val)) {
        return val.trim();
      }
    }
    var weekRaw = node.weekNum ?? node.teclWeek ?? node.teachWeek ?? node.weekName ?? node.week;
    var secRaw = node.section ?? node.teclSection ?? node.sectionName ?? node.lessonOrder ?? node.teclLessonOrder ?? node.classOrder ?? node.nodeOrder ?? node.jieci ?? node.jc ?? node.period;
    var weekTok = formatWeekToken(weekRaw);
    var secTok = formatSectionToken(secRaw);
    if (weekTok && secTok) return weekTok + ' ' + secTok;
    if (weekTok) return weekTok;
    if (secTok) return secTok;
    return '';
  }

  function readDomEpisodeLabel() {
    try {
      var activeCard = document.querySelector('.selection-card.active, .selection-card.selected, .selection-card.current, .selection-card.playing');
      if (activeCard) {
        var cardTxt = (activeCard.innerText || activeCard.textContent || '').replace(/\s+/g, ' ').trim();
        if (cardTxt && /第\s*\d+.*(?:周|节)/.test(cardTxt)) return cardTxt;
      }
      var selectors = ['.title-box', '.vod-item-info', '.live-item-info', '.course-info', '.video-info'];
      var bothRe = /第\s*\d+(?:\s*[-~～]\s*\d+)?\s*周[^\n]{0,28}第\s*\d+(?:\s*[-~～]\s*\d+)?\s*节/;
      var weekRe = /第\s*\d+(?:\s*[-~～]\s*\d+)?\s*周/;
      var secRe = /第\s*\d+(?:\s*[-~～]\s*\d+)?\s*节/;
      for (var i = 0; i < selectors.length; i++) {
        var els = document.querySelectorAll(selectors[i]);
        for (var j = 0; j < els.length; j++) {
          var el = els[j];
          if (!el || (el.offsetParent === null && window.getComputedStyle(el).position !== 'fixed')) continue;
          var txt = (el.innerText || el.textContent || '').replace(/\s+/g, ' ').trim();
          if (!txt || txt.length > 200) continue;
          var mBoth = txt.match(bothRe);
          if (mBoth) return mBoth[0];
          var mW = txt.match(weekRe);
          var mS = txt.match(secRe);
          if (mW && mS) return mW[0] + ' ' + mS[0];
          if (mW) return mW[0];
          if (mS) return mS[0];
        }
      }
    } catch (_) {}
    return '';
  }

  function readPageMeta() {
    var titleEl =
      document.querySelector('.vod-item-title') ||
      document.querySelector('.live-item-title') ||
      document.querySelector('.title-box-left') ||
      document.querySelector('.video-title') ||
      document.querySelector('.course-name') ||
      document.querySelector('.course-title') ||
      document.querySelector('.van-nav-bar__title') ||
      document.querySelector('h1');
    var placeholderRe = /^(智慧教学|资源管理|课程直播列表.*|课程点播列表.*|课程点播|直播|点播)$/i;
    var domTitle = titleEl && titleEl.innerText ? titleEl.innerText.trim() : '';
    if (placeholderRe.test(domTitle)) {
      domTitle = '';
    }
    var docTitle = (document.title || '').trim();
    if (placeholderRe.test(docTitle)) {
      docTitle = '';
    }
    var hash = window.location.hash || '';
    var href = window.location.href || '';
    var pathname = window.location.pathname || '';
    var mode = 'unknown';
    if (hash.indexOf('play-video') !== -1 || hash.indexOf('videoList') !== -1 || hash.indexOf('vod') !== -1 || pathname.indexOf('vod') !== -1) {
      mode = 'vod';
    } else if (hash.indexOf('live') !== -1 || pathname.indexOf('live') !== -1 || (document.title && document.title.indexOf('直播') !== -1)) {
      mode = 'live';
    }
    var videos = getAllVideos();
    var primary = videos[0] || null;
    if (mode === 'unknown') {
      if (state.detectedVod && !state.detectedLive) {
        mode = 'vod';
      } else if (state.detectedLive && !state.detectedVod) {
        mode = 'live';
      }
    }
    if (mode === 'unknown' && primary) {
      if (!Number.isFinite(primary.duration)) {
        mode = 'live';
      } else if (primary.duration > 0) {
        mode = 'vod';
      }
    }
    return {
      isTopFrame: window === window.top,
      url: href,
      hash: hash,
      documentTitle: docTitle,
      courseTitle: domTitle || docTitle,
      episodeLabel: readDomEpisodeLabel(),
      mode: mode,
      videoCount: videos.length,
      currentTime: primary ? Number(primary.currentTime || 0) : 0,
      duration: primary && Number.isFinite(primary.duration) ? Number(primary.duration) : null,
      paused: primary ? Boolean(primary.paused) : true,
      jwtTokenPreview: state.jwtTokenPreview,
    };
  }

  function inferStreamLabel(url, explicitLabel, kind, viewNum) {
    var kindLabel = String(kind || 'media').toUpperCase();
    var num = Number(viewNum || 0);
    if (num > 0 && CAMERA_NAMES[num]) {
      return CAMERA_NAMES[num] + ' (' + kindLabel + ')';
    }
    var cleanLabel = resolveCameraLabel(0, explicitLabel);
    if (cleanLabel) {
      return /\([^)]+\)\s*$/.test(cleanLabel) ? cleanLabel : (cleanLabel + ' (' + kindLabel + ')');
    }
    var u = String(url || '');
    var ipcMatch = u.match(/CloudIPC-\d+-\d+-(\d+)/i);
    if (ipcMatch && ipcMatch[1]) {
      var subNum = Number(ipcMatch[1]);
      if (subNum > 0 && CAMERA_NAMES[subNum]) {
        return CAMERA_NAMES[subNum] + ' (' + kindLabel + ')';
      }
      return '机位 ' + ipcMatch[1] + ' (' + kindLabel + ')';
    }
    var ivsMatch = u.match(/\/ivs\/\d+\/(\d+)/i);
    if (ivsMatch && ivsMatch[1]) {
      return '机位 ' + ivsMatch[1] + ' (' + kindLabel + ')';
    }
    return '媒体流 (' + kindLabel + ')';
  }

  function emitStream(streamObj) {
    if (!streamObj || !streamObj.fullUrl) return;
    if (streamObj.fullUrl.indexOf('blob:') === 0) return;
    var fullLower = String(streamObj.fullUrl || '').toLowerCase();
    if (streamObj.kind === 'mp4' && fullLower.indexOf('/vod/') !== -1) {
      state.detectedVod = true;
    } else if (streamObj.kind === 'flv') {
      state.detectedLive = true;
    }
    var key = streamObj.fullUrl + '|' + (streamObj.viewNum || 0);
    if (state.seenUrls.has(key)) return;
    state.seenUrls.add(key);
    emit('STREAM_FOUND', streamObj);
  }

  function emitVodViewList(vodList, teclId) {
    if (!Array.isArray(vodList) || vodList.length === 0) return;
    var views = [];
    for (var i = 0; i < vodList.length; i++) {
      var item = vodList[i];
      if (!item || typeof item !== 'object') continue;
      var fullUrl = buildFullUrl(
        item.url || item.playUrl || item.videoUrl || item.chanNameMainPlayUrl,
        item.token || item.mainTokenStr
      );
      if (!fullUrl) continue;
      var viewNum = Number(item.viewNum || item.deviViewNum || 0);
      var kind = classifyUrl(fullUrl, '');
      if (kind === 'mp4') state.detectedVod = true;
      var label = resolveCameraLabel(
        viewNum,
        item.viewName || item.deviViewName || item.chanName || item.name
      );
      var streamItem = {
        id: 'api-vod-' + viewNum + '-' + fullUrl.slice(0, 48),
        viewNum: viewNum,
        viewName: inferStreamLabel(fullUrl, label, kind, viewNum),
        fullUrl: fullUrl,
        kind: kind === 'unknown' ? 'mp4' : kind,
        source: 'api',
      };
      views.push(streamItem);
      emitStream(streamItem);
    }
    if (views.length > 0) {
      emit('API_CAMERA_VIEWS', { teclId: teclId || null, views: views });
    }
  }

  function inspectJsonObject(url, json) {
    if (!json || typeof json !== 'object') return;
    var lowerUrl = String(url || '').toLowerCase();
    if (json.data && Number(json.data.lvcrLiveStatus) === 1) {
      state.detectedLive = true;
    }
    if (lowerUrl.indexOf('course_vod_videoinfos') !== -1 || (json.data && Array.isArray(json.data.courseDeviceViewDtoList))) {
      var dtoList = (json.data && json.data.courseDeviceViewDtoList) || [];
      var views = [];
      for (var i = 0; i < dtoList.length; i++) {
        var item = dtoList[i];
        if (!item) continue;
        var fullUrl = buildFullUrl(item.chanNameMainPlayUrl || item.playUrl, item.mainTokenStr);
        if (!fullUrl) continue;
        var viewNum = Number(item.deviViewNum || item.viewNum || 0);
        var kind = classifyUrl(fullUrl, '');
        var liveLabel = resolveCameraLabel(viewNum, item.viewName || item.deviViewName);
        var streamItem = {
          id: 'api-' + viewNum + '-' + fullUrl.slice(0, 48),
          viewNum: viewNum,
          viewName: inferStreamLabel(fullUrl, liveLabel, kind, viewNum),
          fullUrl: fullUrl,
          kind: kind,
          deviceStatus: item.deviceStatus,
          source: 'api',
        };
        views.push(streamItem);
        emitStream(streamItem);
      }
      if (views.length > 0) {
        emit('API_CAMERA_VIEWS', { teclId: json.data.teclId || null, views: views });
      }
    }

    if (json.data && Array.isArray(json.data.courseVodViewList)) {
      emitVodViewList(json.data.courseVodViewList, json.data.teclId);
    } else if (Array.isArray(json.courseVodViewList)) {
      emitVodViewList(json.courseVodViewList, json.teclId);
    }

    // Deep scan VOD / subtitle hints
    scanJsonObject(json, url, 0, new Set(), { viewNum: 0, label: '' });
  }

  function inspectTextForMediaAndApi(url, contentType, text) {
    if (!text || typeof text !== 'string') return;
    var ct = String(contentType || '').toLowerCase();
    var lowerUrl = String(url || '').toLowerCase();

    if (lowerUrl.indexOf('.vtt') !== -1 || lowerUrl.indexOf('.srt') !== -1 || ct.indexOf('text/vtt') !== -1) {
      emit('CAPTION_TEXT_FOUND', {
        url: url,
        kind: lowerUrl.indexOf('.srt') !== -1 ? 'srt' : 'vtt',
        rawText: text,
      });
      return;
    }

    if (ct.indexOf('json') !== -1 || text.trim().startsWith('{') || text.trim().startsWith('[')) {
      try {
        var json = JSON.parse(text);
        inspectJsonObject(url, json);
      } catch (_) {}
    }
  }

  function extractCandidateUrlsFromString(rawStr) {
    var s = String(rawStr || '').trim();
    if (!s) return [];
    if (/^\/\/[a-z0-9.-]+/i.test(s)) {
      s = window.location.protocol + s;
    }
    var matches = s.match(/https?:\/\/[^\s"'<>\\,]+/gi);
    if (matches && matches.length > 0) return matches;
    if (/^https?:\/\//i.test(s)) return [s];
    return [];
  }

  function scanJsonObject(node, apiUrl, depth, visited, inheritedCtx) {
    if (!node || typeof node !== 'object' || depth > 14 || visited.has(node)) return;
    visited.add(node);
    var ctx = inheritedCtx || { viewNum: 0, label: '' };

    if (Array.isArray(node)) {
      if (
        node.length > 0 &&
        node[0] &&
        typeof node[0] === 'object' &&
        ('text' in node[0] || 'content' in node[0] || 'asrText' in node[0] || 'sentence' in node[0]) &&
        ('startTime' in node[0] || 'beginTime' in node[0] || 'startMs' in node[0] || 'bg' in node[0])
      ) {
        emit('CAPTION_TEXT_FOUND', {
          url: apiUrl,
          kind: 'json',
          rawText: JSON.stringify(node),
        });
      }
      for (var i = 0; i < node.length; i++) {
        scanJsonObject(node[i], apiUrl, depth + 1, visited, ctx);
      }
      return;
    }

    if (Array.isArray(node.courseVodViewList)) {
      emitVodViewList(node.courseVodViewList, node.teclId);
    }

    var metaPatch = {};
    if (typeof node.subjName === 'string' && node.subjName.trim()) metaPatch.courseTitle = node.subjName.trim();
    else if (typeof node.courseName === 'string' && node.courseName.trim()) metaPatch.courseTitle = node.courseName.trim();
    if (Array.isArray(node.teclTeacNames) && node.teclTeacNames.length) metaPatch.teacher = node.teclTeacNames.join('、');
    else if (typeof node.teacherName === 'string' && node.teacherName.trim()) metaPatch.teacher = node.teacherName.trim();
    if (typeof node.clroName === 'string' && node.clroName.trim()) metaPatch.classroom = node.clroName.trim();
    var epLabel = extractWeekSectionLabelFromNode(node);
    if (epLabel) metaPatch.episodeLabel = epLabel;
    if (Object.keys(metaPatch).length > 0) {
      emit('META_UPDATE', metaPatch);
    }

    var nodeViewNum =
      Number(node.deviViewNum || node.viewNum || node.cdViewNum || node.cmraType || node.videoViewNum || 0) ||
      ctx.viewNum ||
      0;

    var rawLabel =
      node.viewName ||
      node.deviViewName ||
      node.cmraTypeName ||
      node.chanName ||
      node.cdName ||
      node.cameraName ||
      node.screenName ||
      node.videoTypeName ||
      node.ivsName ||
      node.channelName ||
      node.viewLabel ||
      '';

    var label = resolveCameraLabel(nodeViewNum, rawLabel) || ctx.label || '';
    var nextCtx = { viewNum: nodeViewNum, label: label };

    var keys = Object.keys(node);
    for (var j = 0; j < keys.length; j++) {
      var val = node[keys[j]];
      if (typeof val === 'string') {
        var trimmed = val.trim();
        if (
          (trimmed.charAt(0) === '{' || trimmed.charAt(0) === '[') &&
          /https?:\/\/|\.mp4|\.m3u8|\.flv|livevod/i.test(trimmed)
        ) {
          try {
            var nested = JSON.parse(trimmed);
            scanJsonObject(nested, apiUrl, depth + 1, visited, nextCtx);
          } catch (_) {}
        }
        var foundUrls = extractCandidateUrlsFromString(trimmed);
        for (var uIdx = 0; uIdx < foundUrls.length; uIdx++) {
          var foundUrl = foundUrls[uIdx];
          var kind = classifyUrl(foundUrl, '');
          if (kind === 'mp4' || kind === 'hls' || kind === 'flv' || kind === 'vtt' || kind === 'srt' || kind === 'audio') {
            emitStream({
              id: 'json-' + kind + '-' + foundUrl.slice(0, 48),
              viewNum: nodeViewNum,
              viewName: inferStreamLabel(foundUrl, label, kind, nodeViewNum),
              fullUrl: foundUrl,
              kind: kind,
              source: 'api-scan',
            });
          }
        }
      } else if (val && typeof val === 'object') {
        scanJsonObject(val, apiUrl, depth + 1, visited, nextCtx);
      }
    }
  }

  function recordDiagnostic(entry) {
    var entryUrl = String(entry.url || '').toLowerCase();
    if (entryUrl.indexOf('/v1/vod/') !== -1 || entryUrl.indexOf('lastplayinfobyteclid') !== -1) {
      state.detectedVod = true;
    }
    emit('DIAGNOSTIC_ENTRY', {
      ts: Date.now(),
      method: entry.method || 'GET',
      url: redactUrlForDiagnostic(entry.url || ''),
      status: entry.status ?? null,
      contentType: entry.contentType || '',
      kind: entry.kind || 'unknown',
      acao: entry.acao || '',
    });
  }

  // Hook window.fetch
  if (typeof window.fetch === 'function') {
    var origFetch = window.fetch;
    window.fetch = function (input, init) {
      var url = typeof input === 'string' ? input : (input && input.url ? input.url : '');
      var method = (init && init.method) || (input && input.method) || 'GET';
      try {
        var headers = (init && init.headers) || (input && input.headers);
        if (headers) {
          var tok = typeof headers.get === 'function'
            ? (headers.get('Jwt-Token') || headers.get('jwt-token'))
            : (headers['Jwt-Token'] || headers['jwt-token']);
          if (tok && typeof tok === 'string') {
            state.jwtTokenPreview = tok.slice(0, 8) + '...';
          }
        }
      } catch (_) {}

      return origFetch.apply(this, arguments).then(function (resp) {
        try {
          var finalUrl = resp.url || url;
          var ct = resp.headers ? (resp.headers.get('content-type') || '') : '';
          var acao = resp.headers ? (resp.headers.get('access-control-allow-origin') || '') : '';
          var kind = classifyUrl(finalUrl, ct);

          if (kind === 'mp4' || kind === 'hls' || kind === 'flv' || kind === 'vtt' || kind === 'srt' || kind === 'audio') {
            emitStream({
              id: 'fetch-' + kind + '-' + finalUrl.slice(0, 48),
              viewNum: 0,
              viewName: '网络嗅探 (' + kind.toUpperCase() + ')',
              fullUrl: finalUrl,
              kind: kind,
              source: 'fetch',
            });
          }

          if (
            finalUrl.indexOf('.usst.edu.cn') !== -1 ||
            kind !== 'unknown'
          ) {
            recordDiagnostic({
              method: method,
              url: finalUrl,
              status: resp.status,
              contentType: ct,
              kind: kind,
              acao: acao,
            });
          }

          if (
            ct.indexOf('json') !== -1 ||
            ct.indexOf('text/vtt') !== -1 ||
            finalUrl.indexOf('jy-application-resourcemanage') !== -1 ||
            kind === 'vtt' ||
            kind === 'srt'
          ) {
            resp.clone().text().then(function (txt) {
              inspectTextForMediaAndApi(finalUrl, ct, txt);
            }).catch(function () {});
          }
        } catch (_) {}
        return resp;
      });
    };
  }

  // Hook XMLHttpRequest
  if (typeof XMLHttpRequest !== 'undefined') {
    var origOpen = XMLHttpRequest.prototype.open;
    var origSetHeader = XMLHttpRequest.prototype.setRequestHeader;
    var origSend = XMLHttpRequest.prototype.send;

    XMLHttpRequest.prototype.open = function (method, url) {
      this.__usst_method = method || 'GET';
      this.__usst_url = url ? String(url) : '';
      return origOpen.apply(this, arguments);
    };

    XMLHttpRequest.prototype.setRequestHeader = function (name, value) {
      if (String(name || '').toLowerCase() === 'jwt-token' && value) {
        state.jwtTokenPreview = String(value).slice(0, 8) + '...';
      }
      return origSetHeader.apply(this, arguments);
    };

    XMLHttpRequest.prototype.send = function () {
      var xhr = this;
      xhr.addEventListener('load', function () {
        try {
          var finalUrl = xhr.responseURL || xhr.__usst_url || '';
          var ct = xhr.getResponseHeader('content-type') || '';
          var acao = xhr.getResponseHeader('access-control-allow-origin') || '';
          var kind = classifyUrl(finalUrl, ct);

          if (kind === 'mp4' || kind === 'hls' || kind === 'flv' || kind === 'vtt' || kind === 'srt' || kind === 'audio') {
            emitStream({
              id: 'xhr-' + kind + '-' + finalUrl.slice(0, 48),
              viewNum: 0,
              viewName: '网络嗅探 (' + kind.toUpperCase() + ')',
              fullUrl: finalUrl,
              kind: kind,
              source: 'xhr',
            });
          }

          if (finalUrl.indexOf('.usst.edu.cn') !== -1 || kind !== 'unknown') {
            recordDiagnostic({
              method: xhr.__usst_method,
              url: finalUrl,
              status: xhr.status,
              contentType: ct,
              kind: kind,
              acao: acao,
            });
          }

          if (xhr.responseType === 'json' && xhr.response && typeof xhr.response === 'object') {
            inspectJsonObject(finalUrl, xhr.response);
          } else if (
            (xhr.responseType === '' || xhr.responseType === 'text') &&
            typeof xhr.responseText === 'string' &&
            (ct.indexOf('json') !== -1 || ct.indexOf('vtt') !== -1 || finalUrl.indexOf('jy-application-resourcemanage') !== -1 || kind === 'vtt' || kind === 'srt')
          ) {
            inspectTextForMediaAndApi(finalUrl, ct, xhr.responseText);
          }
        } catch (_) {}
      });
      return origSend.apply(this, arguments);
    };
  }

  function collectVideosFromRoot(root, out, depth) {
    if (!root || depth > 5) return;
    try {
      var vids = root.querySelectorAll('video');
      for (var i = 0; i < vids.length; i++) out.push(vids[i]);
      var all = root.querySelectorAll('*');
      for (var j = 0; j < all.length; j++) {
        if (all[j].shadowRoot) {
          collectVideosFromRoot(all[j].shadowRoot, out, depth + 1);
        }
      }
    } catch (_) {}
  }

  function getAllVideos() {
    var list = [];
    collectVideosFromRoot(document, list, 0);
    var iframes = document.querySelectorAll('iframe');
    for (var f = 0; f < iframes.length; f++) {
      try {
        collectVideosFromRoot(iframes[f].contentDocument, list, 0);
      } catch (_) {}
    }
    return list;
  }

  function scanDomAndPerformance() {
    var videos = getAllVideos();
    for (var i = 0; i < videos.length; i++) {
      var v = videos[i];
      var candidates = [v.currentSrc, v.src];
      var sources = v.querySelectorAll('source');
      for (var s = 0; s < sources.length; s++) candidates.push(sources[s].src);

      for (var c = 0; c < candidates.length; c++) {
        var u = candidates[c];
        if (!u || u.indexOf('blob:') === 0) continue;
        var kind = classifyUrl(u, '');
        var domFallback = '页面播放器 #' + (i + 1) + ' (' + kind.toUpperCase() + ')';
        var inferredDom = inferStreamLabel(u, '', kind);
        emitStream({
          id: 'dom-' + i + '-' + u.slice(0, 48),
          viewNum: 0,
          viewName: inferredDom.indexOf('机位 ') === 0 ? inferredDom : domFallback,
          fullUrl: u,
          kind: kind === 'unknown' ? 'mp4' : kind,
          source: 'dom-video',
        });
      }

      var tracks = v.querySelectorAll('track');
      for (var t = 0; t < tracks.length; t++) {
        if (tracks[t].src) {
          emitStream({
            id: 'track-' + t + '-' + tracks[t].src.slice(0, 48),
            viewNum: 0,
            viewName: '页面字幕轨 (' + (tracks[t].label || tracks[t].srclang || 'VTT') + ')',
            fullUrl: tracks[t].src,
            kind: classifyUrl(tracks[t].src, '') || 'vtt',
            source: 'dom-track',
          });
        }
      }
    }

    try {
      var entries = performance.getEntriesByType('resource') || [];
      for (var r = state.perfEntryCursor; r < entries.length; r++) {
        var name = entries[r].name || '';
        var rKind = classifyUrl(name, '');
        if (rKind === 'mp4' || rKind === 'hls' || rKind === 'flv' || rKind === 'vtt' || rKind === 'srt' || rKind === 'audio') {
          var perfLabel = inferStreamLabel(name, '', rKind);
          if (perfLabel.indexOf('媒体流 ') === 0) {
            perfLabel = '资源记录 (' + rKind.toUpperCase() + ')';
          }
          emitStream({
            id: 'perf-' + rKind + '-' + name.slice(0, 48),
            viewNum: 0,
            viewName: perfLabel,
            fullUrl: name,
            kind: rKind,
            source: 'performance',
          });
        }
      }
    } catch (_) {}
    scanEpisodes();
    notifyRouteChangeIfNeeded();
  }

  function collectEpisodeCards() {
    var popup = document.querySelector('.selection-more');
    var cards = popup ? Array.from(popup.querySelectorAll('.selection-card')) : [];
    if (cards.length === 0) {
      cards = Array.from(document.querySelectorAll('.selection-card'));
    }
    return cards;
  }

  function scanEpisodes() {
    try {
      var cards = collectEpisodeCards();
      var list = [];
      for (var i = 0; i < cards.length; i++) {
        var c = cards[i];
        var rawText = (c.innerText || c.textContent || '').replace(/\s+/g, ' ').trim();
        if (!rawText) continue;
        var cls = typeof c.className === 'string' ? c.className : '';
        var isActive = /active|selected|current|\bcur\b|playing/i.test(cls) ||
          c.getAttribute('aria-selected') === 'true' ||
          Boolean(c.querySelector && c.querySelector('.active, .selected, .current, .playing, [aria-selected="true"]'));
        list.push({ index: i, title: rawText, isActive: isActive });
      }
      if (list.length === 1 && !list[0].isActive) {
        list[0].isActive = true;
      }
      var serialized = JSON.stringify(list);
      if (serialized !== state.lastEpisodesJson) {
        state.lastEpisodesJson = serialized;
        emit('EPISODES_UPDATED', { episodes: list });
        var activeEp = list.find(function (ep) { return ep.isActive; });
        if (activeEp && activeEp.title) {
          emit('META_UPDATE', { episodeLabel: activeEp.title });
        }
      }
    } catch (_) {}
  }

  function resetStreamsForSwitch() {
    state.seenUrls.clear();
    try {
      state.perfEntryCursor = (performance.getEntriesByType('resource') || []).length;
    } catch (_) {}
  }

  // Continuous resource & media element monitoring for multi-camera switch & delayed players
  if (typeof PerformanceObserver === 'function') {
    try {
      var perfObserver = new PerformanceObserver(function (list) {
        var entries = (list && typeof list.getEntries === 'function') ? list.getEntries() : [];
        for (var i = 0; i < entries.length; i++) {
          var name = (entries[i] && entries[i].name) || '';
          if (!name || name.indexOf('blob:') === 0) continue;
          var rKind = classifyUrl(name, '');
          if (rKind === 'mp4' || rKind === 'hls' || rKind === 'flv' || rKind === 'vtt' || rKind === 'srt' || rKind === 'audio') {
            var perfLabel = inferStreamLabel(name, '', rKind);
            if (perfLabel.indexOf('媒体流 ') === 0) {
              perfLabel = '资源记录 (' + rKind.toUpperCase() + ')';
            }
            emitStream({
              id: 'perfobs-' + rKind + '-' + name.slice(0, 48),
              viewNum: 0,
              viewName: perfLabel,
              fullUrl: name,
              kind: rKind,
              source: 'performance',
            });
          }
        }
      });
      perfObserver.observe({ type: 'resource', buffered: true });
    } catch (_) {}
    scanEpisodes();
  }

  function inspectMediaTarget(e) {
    var target = e && e.target;
    if (!target || target.tagName !== 'VIDEO') return;
    var candidates = [target.currentSrc, target.src];
    try {
      var sources = target.querySelectorAll('source');
      for (var s = 0; s < sources.length; s++) candidates.push(sources[s].src);
    } catch (_) {}
    for (var c = 0; c < candidates.length; c++) {
      var u = candidates[c];
      if (!u || u.indexOf('blob:') === 0) continue;
      var kind = classifyUrl(u, '');
      var vidLabel = inferStreamLabel(u, '', kind);
      if (vidLabel.indexOf('媒体流 ') === 0) {
        vidLabel = '页面播放器 (' + (kind === 'unknown' ? 'MP4' : kind.toUpperCase()) + ')';
      }
      emitStream({
        id: 'vid-' + c + '-' + u.slice(0, 48),
        viewNum: 0,
        viewName: vidLabel,
        fullUrl: u,
        kind: kind === 'unknown' ? 'mp4' : kind,
        source: 'dom-video',
      });
    }
  }

  document.addEventListener('loadstart', inspectMediaTarget, true);
  document.addEventListener('loadedmetadata', inspectMediaTarget, true);
  document.addEventListener('play', inspectMediaTarget, true);
  setInterval(scanDomAndPerformance, 2500);

  // Command listener from content-bridge or Android WebView
  window.addEventListener('message', function (event) {
    var msg = event && event.data;
    if (!msg || msg.source !== SOURCE_IN) return;
    var payload = msg.payload || {};

    if (msg.type === 'QUERY_STATE') {
      scanDomAndPerformance();
      emit('STATE_SNAPSHOT', readPageMeta());
    } else if (msg.type === 'SEEK_VIDEO') {
      var videos = getAllVideos();
      var primary = videos[0];
      if (primary && Number.isFinite(Number(payload.seconds))) {
        primary.currentTime = Math.max(0, Number(payload.seconds));
        if (payload.play !== false) {
          primary.play().catch(function () {});
        }
      }
    } else if (msg.type === 'SET_TIMED_CLOCK_WATCH') {
      setTimedClockWatch(Boolean(payload.enabled));
    } else if (msg.type === 'SELECT_EPISODE') {
      var targetIdx = Number(payload.index);
      resetStreamsForSwitch();
      getAllVideos().forEach(function (v) { try { v.pause(); } catch (_) {} });
      var cards = collectEpisodeCards();
      var card = Number.isFinite(targetIdx) ? cards[targetIdx] : null;
      if (card && typeof card.click === 'function') {
        card.click();
      } else {
        var moreBtn = document.querySelector('.title-box-right');
        if (moreBtn && typeof moreBtn.click === 'function') {
          moreBtn.click();
          setTimeout(function () {
            var expanded = collectEpisodeCards();
            if (expanded[targetIdx] && typeof expanded[targetIdx].click === 'function') {
              expanded[targetIdx].click();
            }
          }, 250);
        }
      }
      setTimeout(function () {
        scanDomAndPerformance();
        emit('STATE_SNAPSHOT', readPageMeta());
      }, 650);
    }
  });

  function notifyRouteChangeIfNeeded() {
    var curHref = window.location.href || '';
    if (!curHref || curHref === state.lastHref) return false;
    state.lastHref = curHref;
    resetStreamsForSwitch();
    state.lastEpisodesJson = '';
    emit('ROUTE_CHANGED', { url: curHref, hash: window.location.hash || '' });
    [150, 650, 1500].forEach(function (ms) {
      setTimeout(function () {
        scanDomAndPerformance();
        emit('STATE_SNAPSHOT', readPageMeta());
      }, ms);
    });
    return true;
  }

  if (window.history && typeof window.history.pushState === 'function') {
    var origPushState = window.history.pushState;
    window.history.pushState = function () {
      var res = origPushState.apply(this, arguments);
      setTimeout(notifyRouteChangeIfNeeded, 0);
      return res;
    };
  }
  if (window.history && typeof window.history.replaceState === 'function') {
    var origReplaceState = window.history.replaceState;
    window.history.replaceState = function () {
      var res = origReplaceState.apply(this, arguments);
      setTimeout(notifyRouteChangeIfNeeded, 0);
      return res;
    };
  }
  window.addEventListener('popstate', notifyRouteChangeIfNeeded);
  window.addEventListener('hashchange', notifyRouteChangeIfNeeded);

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', function () {
      scanDomAndPerformance();
      emit('STATE_SNAPSHOT', readPageMeta());
    });
  } else {
    scanDomAndPerformance();
    emit('STATE_SNAPSHOT', readPageMeta());
  }
})();
