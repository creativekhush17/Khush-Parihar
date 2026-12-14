package com.example.domain

import com.example.data.local.PlatformRuleEntity

/**
 * Generates FocusLite's isolated, high-performance Instagram page engine:
 *  - One-time idempotent bootstrap (config-only updates on rule toggles; no full re-parsing).
 *  - Zero 350ms full-DOM polling (replaced by incremental MutationObserver + rAF batching).
 *  - Pre-render fetch + XMLHttpRequest JSON stripping for Ads and Reels before React mounts them.
 *  - Context-tagged CSS rules preventing visual flashes.
 *  - Scoped single-item DM & Story Reel guard with vertical swipe/scroll/auto-advance lock
 *    while preserving ordinary uploaded photo/video Stories and non-Reel Explore videos.
 */
object InstagramScriptBuilder {

    fun buildConfigUpdateScript(rule: PlatformRuleEntity): String {
        val cfg = configJson(rule)
        val css = escapeTemplateLiteral(buildCss(rule))
        return """
            (function() {
              try {
                if (typeof window.__flIgUpdateConfig === 'function') {
                  window.__flIgUpdateConfig($cfg, `$css`);
                }
              } catch (e) {}
            })();
        """.trimIndent()
    }

    fun buildSyncPermitScript(permit: InstagramReelPermit?): String {
        if (permit == null) {
            return """
                (function() {
                  try {
                    window.__flIgScope = { origin: 'none', shortcode: null, returnUrl: null };
                    if (document.documentElement) {
                      document.documentElement.classList.remove('fl-ctx-single-reel');
                    }
                  } catch (e) {}
                })();
            """.trimIndent()
        }
        val originStr = when (permit.origin) {
            InstagramReelOrigin.DIRECT_MESSAGE -> "direct"
            InstagramReelOrigin.STORY -> "story"
            InstagramReelOrigin.NONE -> "none"
        }
        val escapedCode = permit.shortcode.replace("\\", "\\\\").replace("'", "\\'")
        val escapedReturn = permit.returnUrl.replace("\\", "\\\\").replace("'", "\\'")
        return """
            (function() {
              try {
                window.__flIgScope = {
                  origin: '$originStr',
                  shortcode: '$escapedCode',
                  returnUrl: '$escapedReturn'
                };
                if (document.documentElement) {
                  document.documentElement.classList.add('fl-ctx-single-reel');
                }
              } catch (e) {}
            })();
        """.trimIndent()
    }

    fun buildBootstrapScript(rule: PlatformRuleEntity): String {
        val cfg = configJson(rule)
        val css = escapeTemplateLiteral(buildCss(rule))

        return """
            (function() {
              try {
                var initialCfg = $cfg;
                var initialCss = `$css`;

                if (window.__flIgEngineInstalled) {
                  if (typeof window.__flIgUpdateConfig === 'function') {
                    window.__flIgUpdateConfig(initialCfg, initialCss);
                  }
                  return;
                }
                window.__flIgEngineInstalled = true;
                window.__flIgCfg = initialCfg;
                window.__flIgScope = window.__flIgScope || {
                  origin: 'none',
                  shortcode: null,
                  returnUrl: null
                };

                function applyStyle(cssText) {
                  var styleId = 'focuslite-ig-style';
                  var el = document.getElementById(styleId);
                  if (!el) {
                    el = document.createElement('style');
                    el.id = styleId;
                    (document.head || document.documentElement).appendChild(el);
                  }
                  if (el.textContent !== cssText) {
                    el.textContent = cssText;
                  }
                }
                applyStyle(initialCss);

                // Throttled stats reporting (avoids spamming Kotlin bridge during fast scrolling)
                var statsQueue = { ad: 0, suggested: 0, shortform: 0 };
                var statsTimer = null;
                function reportBlocked(type) {
                  if (!statsQueue.hasOwnProperty(type)) return;
                  statsQueue[type]++;
                  if (!statsTimer) {
                    statsTimer = setTimeout(function() {
                      statsTimer = null;
                      try {
                        if (window.FocusLiteBridge && typeof window.FocusLiteBridge.onBlocked === 'function') {
                          if (statsQueue.ad > 0) window.FocusLiteBridge.onBlocked('ad');
                          if (statsQueue.suggested > 0) window.FocusLiteBridge.onBlocked('suggested');
                          if (statsQueue.shortform > 0) window.FocusLiteBridge.onBlocked('shortform');
                        }
                      } catch (e) {}
                      statsQueue.ad = 0;
                      statsQueue.suggested = 0;
                      statsQueue.shortform = 0;
                    }, 900);
                  }
                }

                function notifyRouteBlock(msg) {
                  try {
                    if (window.FocusLiteBridge && typeof window.FocusLiteBridge.onRouteBlocked === 'function') {
                      window.FocusLiteBridge.onRouteBlocked(msg);
                    }
                  } catch (e) {}
                }

                function requestPermit(origin, shortcode, returnUrl) {
                  window.__flIgScope = {
                    origin: origin,
                    shortcode: shortcode,
                    returnUrl: returnUrl
                  };
                  try {
                    if (window.FocusLiteBridge && typeof window.FocusLiteBridge.requestScopedReelPermit === 'function') {
                      window.FocusLiteBridge.requestScopedReelPermit(origin, shortcode, returnUrl);
                    }
                  } catch (e) {}
                }

                function revokePermitAndReturn(toastMsg) {
                  var ret = window.__flIgScope && window.__flIgScope.returnUrl;
                  window.__flIgScope = { origin: 'none', shortcode: null, returnUrl: null };
                  if (toastMsg) notifyRouteBlock(toastMsg);
                  try {
                    if (window.FocusLiteBridge && typeof window.FocusLiteBridge.exitScopedReel === 'function') {
                      window.FocusLiteBridge.exitScopedReel();
                      return;
                    }
                  } catch (e) {}
                  if (ret) {
                    window.location.replace(ret);
                  } else {
                    window.location.replace('/');
                  }
                }

                function extractShortcode(urlOrPath) {
                  if (!urlOrPath) return null;
                  var m = String(urlOrPath).match(/\/(?:reel|reels)\/([A-Za-z0-9_-]{5,})(?:\/|\?|#|$)/i);
                  if (!m || !m[1]) return null;
                  var low = m[1].toLowerCase();
                  if (low === 'videos' || low === 'audio' || low === 'recent' || low === 'trending' || low === 'discover' || low === 'create') {
                    return null;
                  }
                  return m[1];
                }

                function isGeneralReelsPath(path) {
                  var p = (path || '').toLowerCase();
                  if (p === '/reels' || p === '/reels/' ||
                      p.indexOf('/reels/videos') === 0 ||
                      p.indexOf('/reels/audio') === 0 ||
                      p.indexOf('/clips/') === 0 ||
                      p === '/clips' ||
                      p.indexOf('/tv/') === 0) {
                    return true;
                  }
                  return /^\/[a-z0-9._]+\/reels(?:\/|$)/i.test(p);
                }

                function syncContextClasses() {
                  var root = document.documentElement;
                  if (!root) return;
                  var path = (window.location.pathname || '/').toLowerCase();
                  var sc = extractShortcode(path);
                  var isDirect = path === '/direct' || path.indexOf('/direct/') === 0;
                  var isStories = path.indexOf('/stories/') === 0;
                  var isExplore = path === '/explore' || path.indexOf('/explore/') === 0;
                  var isHome = path === '/' || path === '';
                  var isSingleReel = !!(sc && window.__flIgScope && window.__flIgScope.shortcode &&
                    window.__flIgScope.shortcode.toLowerCase() === sc.toLowerCase());

                  var classes = ['fl-ctx-home', 'fl-ctx-explore', 'fl-ctx-direct', 'fl-ctx-stories', 'fl-ctx-single-reel', 'fl-strict-dm'];
                  for (var i = 0; i < classes.length; i++) root.classList.remove(classes[i]);

                  if (isHome) root.classList.add('fl-ctx-home');
                  if (isExplore) root.classList.add('fl-ctx-explore');
                  if (isDirect) root.classList.add('fl-ctx-direct');
                  if (isStories) root.classList.add('fl-ctx-stories');
                  if (isSingleReel) root.classList.add('fl-ctx-single-reel');
                  if (window.__flIgCfg && window.__flIgCfg.blockSecondary) root.classList.add('fl-strict-dm');

                  // Once back on a non-Reel context, clear JS scope state
                  if (!sc && !isGeneralReelsPath(path) && (isDirect || isStories || isHome || isExplore)) {
                    window.__flIgScope = { origin: 'none', shortcode: null, returnUrl: null };
                  }
                }

                function hideNode(el, type) {
                  if (!el || el.nodeType !== 1) return;
                  if (el.getAttribute('data-fl-hidden') === type) return;
                  el.setAttribute('data-fl-hidden', type);
                  el.style.setProperty('display', 'none', 'important');
                  reportBlocked(type);
                }

                function restoreHidden(type) {
                  document.querySelectorAll('[data-fl-hidden="' + type + '"]').forEach(function(el) {
                    el.removeAttribute('data-fl-hidden');
                    el.style.removeProperty('display');
                    el.removeAttribute('data-fl-checked');
                  });
                }

                // ==============================================================
                // LAYER 1: PRE-RENDER FETCH & XHR JSON FILTER (ADS + REELS)
                // Strips ads and Reels items from API JSON before React paints!
                // ==============================================================
                function isAdObject(obj) {
                  if (!obj || typeof obj !== 'object') return false;
                  if (obj.ad || obj.ad_id || obj.ad_action || obj.is_ad === true ||
                      obj.is_sponsored === true || obj.sponsored_data || obj.dr_ad_type ||
                      obj.injected || obj.product_type === 'ad') {
                    return true;
                  }
                  if (typeof obj.label === 'string' && obj.label.trim().toLowerCase() === 'sponsored') {
                    return true;
                  }
                  var m = obj.media || obj.media_or_ad;
                  if (m && (m.ad_id || m.ad_action || m.is_ad === true || m.injected || m.is_paid_partnership === true || m.sponsored_data)) {
                    return true;
                  }
                  return false;
                }

                function isClipsReelObject(obj) {
                  if (!obj || typeof obj !== 'object') return false;
                  if (obj.clips_netego || obj.reels_chaining || obj.clips_metadata) return true;
                  var m = obj.media || obj.media_or_ad || obj;
                  if (m && (m.product_type === 'clips' || m.clips_metadata)) {
                    return true;
                  }
                  return false;
                }

                function isSuggestedObject(obj) {
                  if (!obj || typeof obj !== 'object') return false;
                  if (obj.explore_story || obj.suggested_users || obj.bloks_netego || obj.end_of_feed_demarcator) {
                    return true;
                  }
                  var m = obj.media || obj.media_or_ad;
                  if (m) {
                    var inv = String(m.inventory_source || '').toLowerCase();
                    if (inv.indexOf('recommended') !== -1 || inv.indexOf('suggested') !== -1 || inv.indexOf('explore') !== -1) {
                      return true;
                    }
                    if (m.explore_story || m.follow_hashtag_info) return true;
                    var fs = m.user && m.user.friendship_status;
                    if (fs && fs.following === false) return true;
                  }
                  return false;
                }

                function filterFeedArray(arr, cfg, isExploreEndpoint) {
                  if (!Array.isArray(arr) || arr.length === 0) return false;
                  var changed = false;
                  var out = [];
                  for (var i = 0; i < arr.length; i++) {
                    var item = arr[i];
                    var node = (item && item.node) ? item.node : item;
                    if (cfg.blockAds && isAdObject(node)) {
                      changed = true;
                      reportBlocked('ad');
                      continue;
                    }
                    if (cfg.blockShortForm && isClipsReelObject(node)) {
                      changed = true;
                      reportBlocked('shortform');
                      continue;
                    }
                    if (!isExploreEndpoint && cfg.blockSuggested && isSuggestedObject(node)) {
                      changed = true;
                      reportBlocked('suggested');
                      continue;
                    }
                    out.push(item);
                  }
                  if (changed) {
                    arr.length = 0;
                    for (var k = 0; k < out.length; k++) arr.push(out[k]);
                  }
                  return changed;
                }

                function filterInstagramPayload(json, urlStr, cfg) {
                  if (!json || typeof json !== 'object') return false;
                  var modified = false;
                  var isExploreEp = urlStr.indexOf('explore') !== -1 || urlStr.indexOf('discover') !== -1;

                  // 1. GraphQL Home Timeline
                  var tl = json.data && json.data.xdt_api__v1__feed__timeline__connection;
                  if (tl && Array.isArray(tl.edges)) {
                    if (filterFeedArray(tl.edges, cfg, false)) modified = true;
                  }

                  // 2. REST Home Timeline
                  if (Array.isArray(json.feed_items)) {
                    if (filterFeedArray(json.feed_items, cfg, false)) modified = true;
                  }

                  // 3. Explore sectional grid (keep normal photos, carousels, and ordinary non-Reel videos)
                  if (Array.isArray(json.sectional_items)) {
                    for (var s = 0; s < json.sectional_items.length; s++) {
                      var sec = json.sectional_items[s];
                      var lc = sec && sec.layout_content;
                      if (lc && Array.isArray(lc.medias)) {
                        if (filterFeedArray(lc.medias, cfg, true)) modified = true;
                      }
                      if (lc && lc.fill_items && Array.isArray(lc.fill_items)) {
                        if (filterFeedArray(lc.fill_items, cfg, true)) modified = true;
                      }
                    }
                  }

                  // 4. Kill Reels/Clips infinite pagination (including next-Reel fetches during single-Reel view!)
                  if (cfg.blockShortForm && json.data) {
                    var keys = Object.keys(json.data);
                    for (var k = 0; k < keys.length; k++) {
                      var key = keys[k];
                      if (/clips.*connection|reels.*connection|chaining/i.test(key)) {
                        var conn = json.data[key];
                        if (conn && Array.isArray(conn.edges) && conn.edges.length > 0) {
                          // If viewing a single permitted Reel, allow ONLY that exact shortcode's edge
                          var permitted = window.__flIgScope && window.__flIgScope.shortcode;
                          if (permitted) {
                            var matching = conn.edges.filter(function(edge) {
                              var m = edge && edge.node && (edge.node.media || edge.node);
                              return m && m.code && String(m.code).toLowerCase() === permitted.toLowerCase();
                            });
                            conn.edges = matching.slice(0, 1);
                          } else {
                            conn.edges = [];
                          }
                          if (conn.page_info) conn.page_info.has_next_page = false;
                          modified = true;
                        }
                      }
                    }
                  }

                  // 5. Kill REST /api/v1/clips/ next-Reel pagination while preserving single permitted item
                  if (cfg.blockShortForm && Array.isArray(json.items) && urlStr.indexOf('/clips/') !== -1) {
                    var allowedCode = window.__flIgScope && window.__flIgScope.shortcode;
                    if (allowedCode) {
                      var single = json.items.filter(function(it) {
                        var m = it && (it.media || it);
                        return m && m.code && String(m.code).toLowerCase() === allowedCode.toLowerCase();
                      });
                      if (single.length !== json.items.length || (json.paging_info && json.paging_info.more_available)) {
                        json.items = single.slice(0, 1);
                        if (json.paging_info) json.paging_info.more_available = false;
                        modified = true;
                      }
                    } else if (json.items.length > 0) {
                      json.items = [];
                      if (json.paging_info) json.paging_info.more_available = false;
                      modified = true;
                    }
                  }

                  return modified;
                }

                function isTargetApiUrl(urlStr) {
                  if (!urlStr) return false;
                  // Preserve Stories tray (/feed/reels_tray) so normal Stories always load intact
                  if (urlStr.indexOf('reels_tray') !== -1) return false;
                  return urlStr.indexOf('/graphql/query') !== -1 ||
                         urlStr.indexOf('/api/graphql') !== -1 ||
                         urlStr.indexOf('/api/v1/feed/timeline') !== -1 ||
                         urlStr.indexOf('/api/v1/discover/') !== -1 ||
                         urlStr.indexOf('/api/v1/clips/') !== -1;
                }

                function transformResponseText(bodyText, urlStr, cfg) {
                  if (!bodyText || bodyText.length < 2) return null;
                  var trimmed = bodyText.trim();
                  if (trimmed.indexOf('\n') !== -1 && trimmed.charAt(0) === '{') {
                    var lines = bodyText.split('\n');
                    var anyMod = false;
                    var outLines = lines.map(function(line) {
                      if (!line.trim()) return line;
                      try {
                        var obj = JSON.parse(line);
                        if (filterInstagramPayload(obj, urlStr, cfg)) {
                          anyMod = true;
                          return JSON.stringify(obj);
                        }
                      } catch (e) {}
                      return line;
                    });
                    return anyMod ? outLines.join('\n') : null;
                  }
                  try {
                    var parsed = JSON.parse(bodyText);
                    if (filterInstagramPayload(parsed, urlStr, cfg)) {
                      return JSON.stringify(parsed);
                    }
                  } catch (e) {}
                  return null;
                }

                if (window.fetch) {
                  var origFetch = window.fetch;
                  window.fetch = function(input, init) {
                    var urlStr = '';
                    try {
                      urlStr = (typeof input === 'string') ? input : (input && input.url) || '';
                    } catch (e) {}
                    var promise = origFetch.apply(this, arguments);
                    if (!isTargetApiUrl(urlStr)) return promise;
                    return promise.then(function(response) {
                      try {
                        var ct = (response.headers && response.headers.get('content-type')) || '';
                        if (ct.indexOf('json') === -1) return response;
                        return response.clone().text().then(function(bodyText) {
                          var updated = transformResponseText(bodyText, urlStr, window.__flIgCfg || initialCfg);
                          if (updated !== null) {
                            return new Response(updated, {
                              status: response.status,
                              statusText: response.statusText,
                              headers: response.headers
                            });
                          }
                          return response;
                        });
                      } catch (e) {
                        return response;
                      }
                    });
                  };
                }

                // ==============================================================
                // LAYER 2: EXPLORE & FEED ELEMENT CLASSIFIERS (NO FALSE POSITIVES)
                // ==============================================================
                // Distinguishes explicit Reels/Clips from ordinary uploaded videos!
                function isExplicitReelTile(el) {
                  if (!el || el.nodeType !== 1) return false;
                  var a = el.closest ? el.closest('a') : null;
                  var href = (a && a.getAttribute('href')) || (el.getAttribute && el.getAttribute('href')) || '';
                  if (extractShortcode(href) || isGeneralReelsPath(href)) return true;
                  var box = a || el;
                  if (box.querySelector) {
                    // Deliberately excludes generic Video icons so ordinary non-Reel videos stay visible!
                    if (box.querySelector('svg[aria-label="Clip"], svg[aria-label="Reels"], svg[aria-label="Reel"]')) {
                      return true;
                    }
                    if (box.querySelector('a[href*="/reel/"], a[href*="/reels/"]')) {
                      return true;
                    }
                  }
                  return false;
                }

                function isSponsoredCard(card) {
                  if (!card || !card.querySelector) return false;
                  if (card.querySelector('a[href*="/ads/"], a[href*="ad_id="], [data-ad-preview]')) {
                    return true;
                  }
                  // Inspect only compact header spans/links (avoids reading full body innerText)
                  var spans = card.querySelectorAll('header span, header a, span, a');
                  var limit = Math.min(spans.length, 24);
                  for (var i = 0; i < limit; i++) {
                    var node = spans[i];
                    if (node.children && node.children.length > 0) continue;
                    var t = (node.textContent || '').trim();
                    if (t === 'Sponsored' || t === 'Paid partnership') {
                      return true;
                    }
                  }
                  return false;
                }

                function isSuggestedCard(card) {
                  if (!card || !card.querySelectorAll) return false;
                  var spans = card.querySelectorAll('span, div, button');
                  var limit = Math.min(spans.length, 28);
                  for (var i = 0; i < limit; i++) {
                    var node = spans[i];
                    if (node.children && node.children.length > 0) continue;
                    var t = (node.textContent || '').trim();
                    if (t === 'Suggested for you' || t === 'Suggested Posts' || t === 'Suggested posts' ||
                        t === 'Recommended for you' || t === 'Follow') {
                      return true;
                    }
                  }
                  return false;
                }

                // Enforce no auto-advance on permitted single-Reel videos
                function lockSingleReelVideo(videoEl) {
                  if (!videoEl || videoEl.getAttribute('data-fl-single-locked') === '1') return;
                  videoEl.setAttribute('data-fl-single-locked', '1');
                  videoEl.addEventListener('ended', function(e) {
                    if (document.documentElement.classList.contains('fl-ctx-single-reel')) {
                      e.stopImmediatePropagation();
                      try { videoEl.pause(); } catch (err) {}
                    }
                  }, true);
                }

                // ==============================================================
                // LAYER 3: INCREMENTAL SUBTREE PROCESSOR (NO 350ms POLLING!)
                // ==============================================================
                function processSubtree(rootEl) {
                  if (!rootEl || rootEl.nodeType !== 1) return;
                  var cfg = window.__flIgCfg;
                  if (!cfg) return;
                  var path = (window.location.pathname || '/').toLowerCase();
                  var isDirect = path === '/direct' || path.indexOf('/direct/') === 0;
                  var isStories = path.indexOf('/stories/') === 0;
                  var isExplore = path === '/explore' || path.indexOf('/explore/') === 0;
                  var isSingleReel = document.documentElement.classList.contains('fl-ctx-single-reel');

                  // 1. Single-Reel playback lock: prevent auto-continuation on any mounted video
                  if (isSingleReel) {
                    if (rootEl.tagName === 'VIDEO') lockSingleReelVideo(rootEl);
                    rootEl.querySelectorAll('video').forEach(lockSingleReelVideo);
                    return;
                  }

                  // 2. Ordinary Stories: never interfere with normal photo/video Story rendering!
                  if (isStories) {
                    return;
                  }

                  // 3. Direct Messages: only mask DM Reels when user enabled strict "Block Reels in DMs"
                  if (isDirect) {
                    if (cfg.blockSecondary) {
                      var dmReels = rootEl.querySelectorAll('a[href*="/reel/"], a[href*="/reels/"]');
                      dmReels.forEach(function(link) {
                        var bubble = link.closest('div[role="button"]') || link;
                        if (bubble && bubble.getAttribute('data-fl-dm-hidden') !== '1') {
                          bubble.setAttribute('data-fl-dm-hidden', '1');
                          hideNode(bubble, 'shortform');
                        }
                      });
                    }
                    return;
                  }

                  // 4. Global navigation & Profile Reels tab hiding
                  if (cfg.blockShortForm) {
                    var navReels = rootEl.querySelectorAll('a[href="/reels/"], a[href^="/reels/"], a[href$="/reels/"], [role="tab"][href*="/reels"]');
                    navReels.forEach(function(link) {
                      hideNode(link, 'shortform');
                    });
                  }

                  // 5. Explore tab: Posts, Carousels, and ordinary non-Reel videos ONLY
                  if (isExplore) {
                    var tiles = rootEl.matches('a[href]') ? [rootEl] : Array.prototype.slice.call(rootEl.querySelectorAll('a[href]'));
                    for (var t = 0; t < tiles.length; t++) {
                      var tile = tiles[t];
                      if (tile.getAttribute('data-fl-checked') === '1') continue;
                      tile.setAttribute('data-fl-checked', '1');
                      if (cfg.blockExplore && (tile.getAttribute('href') || '').indexOf('/p/') !== -1) {
                        hideNode(tile.parentElement || tile, 'shortform');
                      } else if (cfg.blockShortForm && isExplicitReelTile(tile)) {
                        hideNode(tile.parentElement || tile, 'shortform');
                      }
                    }
                    return;
                  }

                  // 6. Home / Feed cards: Ad blocking + Reels card blocking + optional Suggested blocking
                  var articles = rootEl.matches('article') ? [rootEl] : Array.prototype.slice.call(rootEl.querySelectorAll('article'));
                  for (var a = 0; a < articles.length; a++) {
                    var card = articles[a];
                    if (card.getAttribute('data-fl-hidden')) continue;

                    if (cfg.blockAds && isSponsoredCard(card)) {
                      hideNode(card, 'ad');
                      continue;
                    }
                    if (cfg.blockShortForm && isExplicitReelTile(card)) {
                      hideNode(card, 'shortform');
                      continue;
                    }
                    if (cfg.blockSuggested && isSuggestedCard(card)) {
                      hideNode(card, 'suggested');
                      continue;
                    }
                  }
                }

                // Coalesced incremental MutationObserver (processes ONLY newly added DOM nodes)
                var pendingNodes = new Set();
                var rafScheduled = false;
                function flushPendingNodes() {
                  rafScheduled = false;
                  var batch = Array.from(pendingNodes);
                  pendingNodes.clear();
                  for (var i = 0; i < batch.length; i++) {
                    if (batch[i] && batch[i].isConnected) {
                      processSubtree(batch[i]);
                    }
                  }
                }

                function scheduleNode(node) {
                  if (!node || node.nodeType !== 1) return;
                  pendingNodes.add(node);
                  if (!rafScheduled) {
                    rafScheduled = true;
                    (window.requestAnimationFrame || setTimeout)(flushPendingNodes, 16);
                  }
                }

                var observer = new MutationObserver(function(mutations) {
                  for (var i = 0; i < mutations.length; i++) {
                    var added = mutations[i].addedNodes;
                    if (!added || added.length === 0) continue;
                    for (var j = 0; j < added.length; j++) {
                      var n = added[j];
                      if (n.nodeType === 1) {
                        scheduleNode(n);
                      }
                    }
                  }
                });
                if (document.documentElement) {
                  observer.observe(document.documentElement, { childList: true, subtree: true });
                }

                // ==============================================================
                // LAYER 4: CAPTURE-PHASE CLICK, STORY/DM PERMIT & SCROLL LOCK
                // ==============================================================
                document.addEventListener('click', function(e) {
                  var cfg = window.__flIgCfg;
                  if (!cfg || !cfg.blockShortForm) return;
                  var target = e.target;
                  if (!target || !target.closest) return;

                  var path = (window.location.pathname || '/').toLowerCase();
                  var isDirect = path === '/direct' || path.indexOf('/direct/') === 0;
                  var isStories = path.indexOf('/stories/') === 0;

                  var anchor = target.closest('a[href]');
                  var href = anchor ? (anchor.getAttribute('href') || '') : '';
                  var shortcode = extractShortcode(href);

                  // A. Direct Message shared Reel tap -> grant single-item scroll-locked permit
                  if (isDirect) {
                    if (shortcode || isExplicitReelTile(target)) {
                      if (cfg.blockSecondary) {
                        e.preventDefault();
                        e.stopImmediatePropagation();
                        notifyRouteBlock('DM Reels blocked by FocusLite');
                        return false;
                      }
                      if (shortcode) {
                        requestPermit('direct', shortcode, window.location.href);
                      }
                    }
                    return;
                  }

                  // B. Story interaction -> distinguish normal video Story vs embedded Reel/Reel link
                  if (isStories) {
                    var btn = target.closest('a, button, [role="button"]');
                    var btnText = btn ? (btn.textContent || '').trim().toLowerCase() : '';
                    var isStoryReelCta = !!shortcode ||
                      btnText === 'watch full reel' ||
                      btnText === 'view reel' ||
                      btnText === 'watch reel' ||
                      btnText === 'see reel';

                    if (isStoryReelCta) {
                      if (cfg.blockSecondary) {
                        e.preventDefault();
                        e.stopImmediatePropagation();
                        notifyRouteBlock('Story Reels blocked by FocusLite');
                        return false;
                      }
                      if (shortcode) {
                        requestPermit('story', shortcode, window.location.href);
                      }
                    }
                    // Normal uploaded photo/video Story taps pass through untouched!
                    return;
                  }

                  // C. All other pages (Home, Explore, Profile, Notifications): block Reels taps cleanly
                  if (shortcode || isGeneralReelsPath(href) || isExplicitReelTile(target)) {
                    e.preventDefault();
                    e.stopPropagation();
                    e.stopImmediatePropagation();
                    notifyRouteBlock('Reels blocked by FocusLite');
                    return false;
                  }
                }, true);

                // Hard-lock upward/downward swiping & wheel scrolling inside single-Reel exception
                var touchStartY = 0;
                var touchStartX = 0;
                document.addEventListener('touchstart', function(e) {
                  if (!e.touches || e.touches.length === 0) return;
                  touchStartY = e.touches[0].clientY;
                  touchStartX = e.touches[0].clientX;
                }, { capture: true, passive: true });

                document.addEventListener('touchmove', function(e) {
                  if (!document.documentElement.classList.contains('fl-ctx-single-reel')) return;
                  if (!e.touches || e.touches.length === 0) return;
                  var dy = Math.abs(e.touches[0].clientY - touchStartY);
                  var dx = Math.abs(e.touches[0].clientX - touchStartX);
                  if (dy > 10 && dy >= dx) {
                    e.preventDefault();
                    e.stopPropagation();
                  }
                }, { capture: true, passive: false });

                document.addEventListener('wheel', function(e) {
                  if (!document.documentElement.classList.contains('fl-ctx-single-reel')) return;
                  if (Math.abs(e.deltaY) > 0) {
                    e.preventDefault();
                    e.stopPropagation();
                  }
                }, { capture: true, passive: false });

                document.addEventListener('keydown', function(e) {
                  if (!document.documentElement.classList.contains('fl-ctx-single-reel')) return;
                  if (e.key === 'ArrowDown' || e.key === 'ArrowUp' || e.key === 'PageDown' || e.key === 'PageUp' || e.key === 'j' || e.key === 'k') {
                    e.preventDefault();
                    e.stopPropagation();
                  }
                }, true);

                // ==============================================================
                // LAYER 5: EVENT-DRIVEN SPA ROUTE GUARD (ZERO POLLING)
                // ==============================================================
                function onRouteChanged() {
                  var cfg = window.__flIgCfg;
                  syncContextClasses();
                  if (!cfg || !cfg.blockShortForm) return;

                  var path = (window.location.pathname || '/').toLowerCase();
                  if (isGeneralReelsPath(path)) {
                    revokePermitAndReturn('Reels blocked by FocusLite');
                    return;
                  }
                  var sc = extractShortcode(path);
                  if (sc) {
                    var scope = window.__flIgScope;
                    var permitted = scope && scope.shortcode && scope.shortcode.toLowerCase() === sc.toLowerCase();
                    if (!permitted || cfg.blockSecondary) {
                      var msg = (scope && scope.shortcode) ? 'Single shared Reel — scrolling locked' : 'Reels blocked by FocusLite';
                      revokePermitAndReturn(msg);
                      return;
                    }
                    syncContextClasses();
                    if (document.body) processSubtree(document.body);
                  }
                }

                var origPush = history.pushState;
                var origReplace = history.replaceState;
                history.pushState = function() {
                  var res = origPush.apply(this, arguments);
                  onRouteChanged();
                  return res;
                };
                history.replaceState = function() {
                  var res = origReplace.apply(this, arguments);
                  onRouteChanged();
                  return res;
                };
                window.addEventListener('popstate', onRouteChanged);

                // Expose lightweight live config updater (avoids re-injecting full script on toggles)
                window.__flIgUpdateConfig = function(newCfg, newCss) {
                  window.__flIgCfg = newCfg;
                  applyStyle(newCss);
                  if (!newCfg.blockAds) restoreHidden('ad');
                  if (!newCfg.blockSuggested) restoreHidden('suggested');
                  if (!newCfg.blockShortForm) restoreHidden('shortform');
                  syncContextClasses();
                  if (document.body) processSubtree(document.body);
                };

                // Initial pass on currently mounted DOM
                syncContextClasses();
                if (document.body) {
                  processSubtree(document.body);
                }
              } catch (err) {}
            })();
        """.trimIndent()
    }

    internal fun buildCss(rule: PlatformRuleEntity): String {
        val rules = mutableListOf<String>()
        if (rule.blockShortForm) {
            rules += """
                a[href="/reels/"],
                a[href^="/reels/"],
                a[href$="/reels/"],
                div:has(> a[href="/reels/"]),
                [role="tab"]:has(a[href$="/reels/"]),
                a:has(svg[aria-label="Reels"]),
                html:not(.fl-ctx-direct):not(.fl-ctx-stories):not(.fl-ctx-single-reel) a[href^="/reel/"],
                html:not(.fl-ctx-direct):not(.fl-ctx-stories):not(.fl-ctx-single-reel) a:has(svg[aria-label="Clip"]) {
                    display: none !important;
                }
                html.fl-ctx-single-reel,
                html.fl-ctx-single-reel body,
                html.fl-ctx-single-reel main {
                    overflow: hidden !important;
                    overscroll-behavior: none !important;
                    touch-action: pan-x pinch-zoom !important;
                }
            """.trimIndent()
        }
        if (rule.blockSecondary) {
            rules += """
                html.fl-ctx-direct.fl-strict-dm a[href*="/reel/"],
                html.fl-ctx-direct.fl-strict-dm a[href*="/reels/"] {
                    display: none !important;
                }
            """.trimIndent()
        }
        if (rule.blockAds) {
            rules += """
                [data-ad-preview],
                article:has(a[href*="/ads/"]),
                article:has(a[href*="ad_id="]) {
                    display: none !important;
                }
            """.trimIndent()
        }
        if (rule.blockExploreOrSearch) {
            rules += """
                html.fl-ctx-explore main a[href*="/p/"]:has(img),
                html.fl-ctx-explore main a[href*="/reel/"] {
                    display: none !important;
                }
            """.trimIndent()
        }
        return rules.joinToString("\n")
    }

    private fun configJson(rule: PlatformRuleEntity): String = """
        {
          "platform": "instagram",
          "blockShortForm": ${rule.blockShortForm},
          "blockExplore": ${rule.blockExploreOrSearch},
          "blockAds": ${rule.blockAds},
          "blockSuggested": ${rule.blockSuggested},
          "blockSecondary": ${rule.blockSecondary},
          "extra": ${rule.extraSettingEnabled}
        }
    """.trimIndent()

    private fun escapeTemplateLiteral(text: String): String = text
        .replace("\\", "\\\\")
        .replace("`", "\\`")
        .replace("$", "\\$")
}
