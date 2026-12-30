package com.example.ui

import android.webkit.WebView

/**
 * Cosmetic ad, fake-gate (fake CAPTCHA / fake 18+ age gate), and invisible click-hijack filter
 * injected into the WebView when the Bingr ad blocker is enabled.
 *
 * Strictly protects official Google reCAPTCHA, Cloudflare Turnstile / challenge pages,
 * normal site navigation, and video players.
 */
object BingrCosmeticFilter {

    private val ENABLE_AND_INSTALL_JS: String = """
        (function () {
          try {
            window.__bingrCosmeticEnabled = true;

            if (window.__bingrCosmeticObserver) {
              try { window.__bingrCosmeticObserver.disconnect(); } catch (_) {}
              window.__bingrCosmeticObserver = null;
            }
            if (window.__bingrCosmeticImgErrorHandler) {
              try { document.removeEventListener('error', window.__bingrCosmeticImgErrorHandler, true); } catch (_) {}
              window.__bingrCosmeticImgErrorHandler = null;
            }

            // Never interfere with real Cloudflare browser challenge pages.
            var href = (window.location && window.location.href ? window.location.href : '').toLowerCase();
            var title = (document.title || '').toLowerCase();
            if (
              href.indexOf('/cdn-cgi/challenge-platform') !== -1 ||
              href.indexOf('challenges.cloudflare.com') !== -1 ||
              title.indexOf('just a moment') !== -1 ||
              document.getElementById('cf-challenge-running') ||
              document.getElementById('challenge-form') ||
              document.getElementById('challenge-stage')
            ) {
              return;
            }

            var GATE_PHRASES = [
              'please go to captcha to access the site',
              'go to captcha to access',
              'one more step',
              'verify you are human',
              "verify you're human",
              "confirm you're human",
              'confirm you are human',
              "confirm you're not a robot",
              'confirm you are not a robot',
              'quick verification',
              'human verification',
              'confirm you are 18+',
              'confirm you are 18',
              'are you 18',
              'i am over 18',
              "i'm over 18",
              'you must be 18',
              'adults only',
              'age verification',
              'click allow to verify',
              'tap allow to continue',
              'press allow to watch',
              'start new game'
            ];

            var MODAL_ONLY_PHRASES = [
              'continue to site',
              'play now',
              'tap to play',
              'claim reward',
              'not a robot'
            ];

            var ACCOUNT_SENSITIVE_SCAM_PHRASES = [
              'enter the verification code',
              'resend code',
              'verification code'
            ];

            function isRealBingrAccountPage() {
              var pathLower = (window.location && window.location.pathname ? window.location.pathname : '').toLowerCase();
              return /\/(login|signin|sign-in|signup|sign-up|register|account|profile|settings|auth|reset-password|forgot-password|verify-email|my-space|myspace)(\/|$|\?)/.test(pathLower);
            }

            function installVerificationDialogGuard() {
              if (!window.__bingrOrigConfirm && typeof window.confirm === 'function') {
                window.__bingrOrigConfirm = window.confirm.bind(window);
              }
              if (!window.__bingrOrigAlert && typeof window.alert === 'function') {
                window.__bingrOrigAlert = window.alert.bind(window);
              }
              function isScamDialogMessage(msg) {
                if (!window.__bingrCosmeticEnabled || msg === null || msg === undefined) return false;
                var normalized = String(msg)
                  .replace(/[\u2018\u2019]/g, "'")
                  .replace(/\s+/g, ' ')
                  .trim()
                  .toLowerCase();
                if (!normalized) return false;
                var alwaysBlock = [
                  "confirm you're human",
                  'confirm you are human',
                  "confirm you're not a robot",
                  'confirm you are not a robot',
                  "verify you're human",
                  'verify you are human',
                  'quick verification',
                  'human verification',
                  'not a robot',
                  'are you a robot',
                  "prove you're human",
                  'prove you are human',
                  'click ok to verify',
                  'press ok to verify',
                  'tap ok to verify'
                ];
                for (var i = 0; i < alwaysBlock.length; i++) {
                  if (normalized.indexOf(alwaysBlock[i]) !== -1) return true;
                }
                if (!isRealBingrAccountPage()) {
                  for (var j = 0; j < ACCOUNT_SENSITIVE_SCAM_PHRASES.length; j++) {
                    if (normalized.indexOf(ACCOUNT_SENSITIVE_SCAM_PHRASES[j]) !== -1) return true;
                  }
                }
                return false;
              }
              window.confirm = function (message) {
                if (isScamDialogMessage(message)) return false;
                return window.__bingrOrigConfirm ? window.__bingrOrigConfirm(message) : false;
              };
              window.alert = function (message) {
                if (isScamDialogMessage(message)) return undefined;
                if (window.__bingrOrigAlert) return window.__bingrOrigAlert(message);
              };
            }

            installVerificationDialogGuard();

            var MOVIE_UI_MARKERS = [
              'watchlist',
              'bookmark',
              'season ',
              'episode ',
              'episodes',
              'imdb',
              'tmdb',
              'trailer',
              'synopsis',
              'overview',
              'genres',
              'cast',
              'director',
              'continue watching',
              'similar titles',
              'recommended',
              'search movies',
              'tv shows',
              'my list',
              'subtitles',
              'select server',
              'switch server',
              'auto next'
            ];

            var VERIFICATION_HOST_MARKERS = [
              'challenges.cloudflare.com',
              'google.com/recaptcha',
              'gstatic.com/recaptcha',
              'recaptcha.net',
              'hcaptcha.com',
              'turnstile'
            ];

            var PLAYER_HOST_MARKERS = [
              'embed',
              'player',
              'vidsrc',
              'vidplay',
              'vidlink',
              'videasy',
              'vidfast',
              'vidnest',
              'vidjoy',
              'vidbinge',
              '2embed',
              'autoembed',
              'multiembed',
              'superembed',
              'filemoon',
              'streamtape',
              'dood',
              'mixdrop',
              'megacloud',
              'rabbitstream',
              'dokicloud',
              'upcloud',
              'vizcloud',
              'mycloud',
              'youtube.com',
              'youtu.be',
              'youtube-nocookie.com',
              'vimeo.com',
              'cloudflarestream.com',
              'jwpcdn.com'
            ];

            var CANDIDATE_SELECTOR = 'div, section, aside, dialog, iframe, a, span, [role="dialog"], [aria-modal="true"]';

            function isProtectedVerificationUrl(src) {
              if (!src) return false;
              var lower = src.toLowerCase();
              for (var i = 0; i < VERIFICATION_HOST_MARKERS.length; i++) {
                if (lower.indexOf(VERIFICATION_HOST_MARKERS[i]) !== -1) return true;
              }
              return false;
            }

            function isProtectedPlayerUrl(src) {
              if (!src) return false;
              var lower = src.toLowerCase();
              for (var i = 0; i < PLAYER_HOST_MARKERS.length; i++) {
                if (lower.indexOf(PLAYER_HOST_MARKERS[i]) !== -1) return true;
              }
              return false;
            }

            function isProtectedElement(el) {
              if (!el || !el.tagName) return true;
              var tag = el.tagName.toUpperCase();
              if (tag === 'HTML' || tag === 'BODY' || tag === 'HEAD' || tag === 'MAIN' || tag === 'HEADER' || tag === 'NAV' || tag === 'FOOTER' || tag === 'VIDEO' || tag === 'AUDIO') {
                return true;
              }

              // Protect the active fullscreen element and anything containing it.
              try {
                var fsEl = document.fullscreenElement || document.webkitFullscreenElement;
                if (fsEl && (el === fsEl || (el.contains && el.contains(fsEl)) || (fsEl.contains && fsEl.contains(el)))) {
                  return true;
                }
              } catch (_) {}

              // Direct verification iframe or widget
              if (tag === 'IFRAME') {
                var src = el.getAttribute('src') || el.src || '';
                if (isProtectedVerificationUrl(src) || isProtectedPlayerUrl(src)) return true;
              }

              var role = (el.getAttribute && el.getAttribute('role') ? el.getAttribute('role') : '').toLowerCase();
              if (role === 'navigation' || role === 'menubar' || role === 'menu') {
                return true;
              }

              var cls = (typeof el.className === 'string' ? el.className : '').toLowerCase();
              var id = (el.id || '').toLowerCase();
              if (
                cls.indexOf('cf-turnstile') !== -1 ||
                cls.indexOf('g-recaptcha') !== -1 ||
                cls.indexOf('h-captcha') !== -1 ||
                cls.indexOf('cf-challenge') !== -1 ||
                cls.indexOf('video-player') !== -1 ||
                cls.indexOf('player-container') !== -1 ||
                cls.indexOf('player-wrapper') !== -1 ||
                cls.indexOf('jwplayer') !== -1 ||
                cls.indexOf('video-js') !== -1 ||
                cls.indexOf('vjs-') !== -1 ||
                cls.indexOf('plyr') !== -1 ||
                id === 'cf-wrapper' ||
                id === 'challenge-form' ||
                id === 'challenge-stage' ||
                id.indexOf('player') !== -1 ||
                id.indexOf('jwplayer') !== -1 ||
                (el.hasAttribute && el.hasAttribute('data-sitekey'))
              ) {
                return true;
              }

              // Protect any element that wraps a real verification widget, navigation, or video player.
              if (el.querySelector) {
                if (
                  el.querySelector('video, audio, nav, header, .cf-turnstile, .g-recaptcha, .h-captcha, [data-sitekey], #challenge-form, #challenge-stage')
                ) {
                  return true;
                }
                var frames = el.querySelectorAll('iframe');
                for (var i = 0; i < frames.length; i++) {
                  var fSrc = frames[i].getAttribute('src') || frames[i].src || '';
                  if (isProtectedVerificationUrl(fSrc) || isProtectedPlayerUrl(fSrc)) {
                    return true;
                  }
                }
              }

              return false;
            }

            function looksLikeRealBingrUi(el, text) {
              if (!el) return false;
              var lowerText = text || '';
              for (var i = 0; i < MOVIE_UI_MARKERS.length; i++) {
                if (lowerText.indexOf(MOVIE_UI_MARKERS[i]) !== -1) return true;
              }
              if (el.querySelector) {
                if (el.querySelector('[role="navigation"], [role="menubar"], [aria-label*="search" i]')) {
                  return true;
                }
                var internalMediaLinks = el.querySelectorAll('a[href*="/movie/"], a[href*="/tv/"], a[href*="/watch/"]');
                if (internalMediaLinks && internalMediaLinks.length >= 2) {
                  return true;
                }
              }
              return false;
            }

            function hasStandaloneContinueCta(el, text) {
              if (!el || !text || text.indexOf('continue watching') !== -1) return false;
              if (el.querySelectorAll) {
                var ctas = el.querySelectorAll('button, a, [role="button"]');
                for (var i = 0; i < ctas.length; i++) {
                  var ctaText = getNormalizedText(ctas[i]);
                  if (
                    ctaText === 'continue' ||
                    ctaText === 'continue >' ||
                    ctaText === 'continue »' ||
                    ctaText === 'continue →' ||
                    ctaText === 'continue playing' ||
                    ctaText === 'continue to game'
                  ) {
                    return true;
                  }
                }
              }
              return false;
            }

            function hasBlockedAdBrokenImage(el) {
              if (!el || !el.querySelectorAll) return false;
              var imgs = el.querySelectorAll('img');
              if (!imgs || imgs.length === 0) return false;
              var brokenCount = 0;
              var loadedCount = 0;
              for (var i = 0; i < imgs.length; i++) {
                var img = imgs[i];
                if (!img) continue;
                var src = img.getAttribute('src') || img.src || '';
                if (!src.trim()) continue;
                if (img.complete && img.naturalWidth === 0) {
                  brokenCount++;
                } else if (img.complete && img.naturalWidth > 0) {
                  loadedCount++;
                }
              }
              return brokenCount > 0 && loadedCount <= 1;
            }

            function parseZIndex(style) {
              if (!style) return 0;
              var z = parseInt(style.zIndex, 10);
              return isNaN(z) ? 0 : z;
            }

            function isTransparentBackground(bg) {
              if (!bg) return true;
              var lower = bg.toLowerCase().trim();
              if (lower === 'transparent' || lower === 'none') return true;
              var rgbaMatch = lower.match(/rgba\(\s*\d+\s*,\s*\d+\s*,\s*\d+\s*,\s*([0-9.]+)\s*\)/);
              if (rgbaMatch && parseFloat(rgbaMatch[1]) <= 0.05) return true;
              return false;
            }

            function getNormalizedText(el) {
              var raw = el.innerText || el.textContent || '';
              return raw.replace(/[\u2018\u2019]/g, "'").replace(/\s+/g, ' ').trim().toLowerCase();
            }

            function isRealAccountOrAuthModal(el) {
              if (isRealBingrAccountPage()) return true;
              if (el && el.querySelector && el.querySelector('input[type="password"]')) {
                return true;
              }
              return false;
            }

            function hasFakeGateText(el, text, isHighFloatingModal) {
              if (!text || text.length > 1200) return false;
              for (var i = 0; i < GATE_PHRASES.length; i++) {
                if (text.indexOf(GATE_PHRASES[i]) !== -1) return true;
              }
              if (isHighFloatingModal && !isRealAccountOrAuthModal(el)) {
                for (var k = 0; k < ACCOUNT_SENSITIVE_SCAM_PHRASES.length; k++) {
                  if (text.indexOf(ACCOUNT_SENSITIVE_SCAM_PHRASES[k]) !== -1) return true;
                }
              }
              if (isHighFloatingModal && !looksLikeRealBingrUi(el, text)) {
                for (var j = 0; j < MODAL_ONLY_PHRASES.length; j++) {
                  if (text.indexOf(MODAL_ONLY_PHRASES[j]) !== -1) return true;
                }
                if (hasStandaloneContinueCta(el, text)) return true;
              }
              return false;
            }

            function unlockScroll() {
              try {
                if (document.body) {
                  var bodyStyle = window.getComputedStyle(document.body);
                  if (
                    document.body.style.overflow === 'hidden' ||
                    bodyStyle.overflow === 'hidden' ||
                    bodyStyle.overflowY === 'hidden'
                  ) {
                    document.body.style.overflow = 'auto';
                    document.body.style.overflowY = 'auto';
                  }
                  if (bodyStyle.pointerEvents === 'none') {
                    document.body.style.pointerEvents = 'auto';
                  }
                }
                if (document.documentElement) {
                  var docStyle = window.getComputedStyle(document.documentElement);
                  if (
                    document.documentElement.style.overflow === 'hidden' ||
                    docStyle.overflow === 'hidden' ||
                    docStyle.overflowY === 'hidden'
                  ) {
                    document.documentElement.style.overflow = 'auto';
                    document.documentElement.style.overflowY = 'auto';
                  }
                }
              } catch (_) {}
            }

            function findRemovableOverlayRoot(el, vw, vh) {
              var target = el;
              var parent = el.parentElement;
              var steps = 0;
              while (parent && steps < 3) {
                if (isProtectedElement(parent)) break;
                var pStyle = window.getComputedStyle(parent);
                var pZ = parseZIndex(pStyle);
                var pPos = pStyle.position;
                var pRect = parent.getBoundingClientRect();
                var pCovers = pRect.width >= vw * 0.7 && pRect.height >= vh * 0.6;
                var pText = getNormalizedText(parent);
                if (
                  (pPos === 'fixed' || pPos === 'absolute') &&
                  pZ >= 50 &&
                  pCovers &&
                  pText.length <= 1400
                ) {
                  target = parent;
                  parent = parent.parentElement;
                  steps++;
                } else {
                  break;
                }
              }
              return target;
            }

            function removeAdjacentBackdrops(overlayEl, vw, vh) {
              if (!overlayEl) return;
              var siblings = [overlayEl.previousElementSibling, overlayEl.nextElementSibling];
              for (var i = 0; i < siblings.length; i++) {
                var sib = siblings[i];
                if (!sib || !sib.isConnected || isProtectedElement(sib)) continue;
                try {
                  var sStyle = window.getComputedStyle(sib);
                  var sPos = sStyle.position;
                  var sZ = parseZIndex(sStyle);
                  var sRect = sib.getBoundingClientRect();
                  var sCovers = sRect.width >= vw * 0.75 && sRect.height >= vh * 0.65;
                  var sTextLen = getNormalizedText(sib).length;
                  var sEmpty = !sib.querySelector || !sib.querySelector('video, audio, input, button, a, img, iframe, svg');
                  if ((sPos === 'fixed' || sPos === 'absolute') && sZ >= 50 && sCovers && sTextLen < 3 && sEmpty) {
                    sib.remove();
                  }
                } catch (_) {}
              }
            }

            function scanAndClean() {
              if (!window.__bingrCosmeticEnabled || !document.body) return;

              var vw = window.innerWidth || document.documentElement.clientWidth || 0;
              var vh = window.innerHeight || document.documentElement.clientHeight || 0;
              if (vw <= 0 || vh <= 0) return;

              var removedAny = false;
              var nodes = document.querySelectorAll(CANDIDATE_SELECTOR);

              for (var i = 0; i < nodes.length; i++) {
                var el = nodes[i];
                if (!el || !el.isConnected || isProtectedElement(el)) continue;

                var style;
                var rect;
                try {
                  style = window.getComputedStyle(el);
                  rect = el.getBoundingClientRect();
                } catch (_) {
                  continue;
                }

                if (!style || style.display === 'none' || style.visibility === 'hidden') continue;
                if (rect.width < 120 || rect.height < 60) continue;

                var pos = style.position;
                var z = parseZIndex(style);
                var isFloating = pos === 'fixed' || pos === 'absolute';
                var isDialog = el.getAttribute('role') === 'dialog' || el.getAttribute('aria-modal') === 'true' || el.tagName === 'DIALOG';
                var coversLarge = rect.width >= vw * 0.55 && rect.height >= vh * 0.45;
                var coversFull = rect.width >= vw * 0.75 && rect.height >= vh * 0.65;
                var opacity = parseFloat(style.opacity);
                if (isNaN(opacity)) opacity = 1;

                // 1. Invisible full-screen transparent click-hijack overlays (high z-index, zero/near-zero opacity)
                if (
                  isFloating &&
                  z >= 999 &&
                  coversFull &&
                  style.pointerEvents !== 'none'
                ) {
                  var hasNoMedia = !el.querySelector || !el.querySelector('video, audio, input, button, img, svg');
                  var textLen = getNormalizedText(el).length;
                  if (
                    opacity <= 0.05 ||
                    (isTransparentBackground(style.backgroundColor) && textLen < 3 && hasNoMedia)
                  ) {
                    el.remove();
                    removedAny = true;
                    continue;
                  }
                }

                // 2. Fake floating CAPTCHA, 18+ age-gate, human verification, or fake game/play-button interstitial modals
                if ((isFloating && (z >= 100 || (z >= 50 && coversLarge))) || (isDialog && z >= 10)) {
                  var isHighFloatingModal = (isFloating && z >= 100) || isDialog;
                  var text = getNormalizedText(el);
                  if (hasFakeGateText(el, text, isHighFloatingModal)) {
                    var target = findRemovableOverlayRoot(el, vw, vh);
                    if (target && !isProtectedElement(target)) {
                      removeAdjacentBackdrops(target, vw, vh);
                      target.remove();
                      removedAny = true;
                      continue;
                    }
                  }
                }

                // 3. Full-screen / near-full-screen high-z-index overlays containing broken (blocked) ad images
                var coversNearFull = rect.width >= vw * 0.7 && rect.height >= vh * 0.6;
                if (isFloating && ((z >= 100 && coversNearFull) || (z >= 999 && coversLarge))) {
                  var overlayText = getNormalizedText(el);
                  if (!looksLikeRealBingrUi(el, overlayText) && hasBlockedAdBrokenImage(el)) {
                    var brokenTarget = findRemovableOverlayRoot(el, vw, vh);
                    if (brokenTarget && !isProtectedElement(brokenTarget)) {
                      removeAdjacentBackdrops(brokenTarget, vw, vh);
                      brokenTarget.remove();
                      removedAny = true;
                      continue;
                    }
                  }
                }

                // 4. Fullscreen high-z-index non-player / non-verification ad iframes
                if (el.tagName === 'IFRAME' && isFloating && z >= 999 && coversLarge) {
                  var iframeSrc = el.getAttribute('src') || el.src || '';
                  if (!isProtectedVerificationUrl(iframeSrc) && !isProtectedPlayerUrl(iframeSrc)) {
                    el.remove();
                    removedAny = true;
                  }
                }
              }

              if (removedAny) {
                unlockScroll();
              }
            }

            var scheduled = false;
            function scheduleScan() {
              if (!window.__bingrCosmeticEnabled || scheduled) return;
              scheduled = true;
              setTimeout(function () {
                scheduled = false;
                if (window.requestAnimationFrame) {
                  window.requestAnimationFrame(scanAndClean);
                } else {
                  scanAndClean();
                }
              }, 120);
            }

            // Initial immediate pass plus short delayed passes for late-injected overlays
            scanAndClean();
            setTimeout(scanAndClean, 500);
            setTimeout(scanAndClean, 1500);

            var observer = new MutationObserver(function (mutations) {
              if (!window.__bingrCosmeticEnabled) return;
              for (var i = 0; i < mutations.length; i++) {
                if (mutations[i].addedNodes && mutations[i].addedNodes.length > 0) {
                  scheduleScan();
                  return;
                }
              }
            });

            // Re-scan promptly whenever a blocked ad image fails to load.
            var imgErrorHandler = function (event) {
              if (!window.__bingrCosmeticEnabled || !event || !event.target) return;
              if (event.target.tagName && event.target.tagName.toUpperCase() === 'IMG') {
                scheduleScan();
              }
            };
            document.addEventListener('error', imgErrorHandler, true);
            window.__bingrCosmeticImgErrorHandler = imgErrorHandler;

            var root = document.documentElement || document.body;
            if (root) {
              observer.observe(root, { childList: true, subtree: true });
              window.__bingrCosmeticObserver = observer;
            }
          } catch (_) {}
        })();
    """.trimIndent()

    private val DIALOG_GUARD_JS: String = """
        (function () {
          try {
            window.__bingrCosmeticEnabled = true;
            if (!window.__bingrOrigConfirm && typeof window.confirm === 'function') {
              window.__bingrOrigConfirm = window.confirm.bind(window);
            }
            if (!window.__bingrOrigAlert && typeof window.alert === 'function') {
              window.__bingrOrigAlert = window.alert.bind(window);
            }
            function isRealAccountPage() {
              var pathLower = (window.location && window.location.pathname ? window.location.pathname : '').toLowerCase();
              return /\/(login|signin|sign-in|signup|sign-up|register|account|profile|settings|auth|reset-password|forgot-password|verify-email|my-space|myspace)(\/|$|\?)/.test(pathLower);
            }
            function isScamDialogMessage(msg) {
              if (!window.__bingrCosmeticEnabled || msg === null || msg === undefined) return false;
              var normalized = String(msg)
                .replace(/[\u2018\u2019]/g, "'")
                .replace(/\s+/g, ' ')
                .trim()
                .toLowerCase();
              if (!normalized) return false;
              var alwaysBlock = [
                "confirm you're human",
                'confirm you are human',
                "confirm you're not a robot",
                'confirm you are not a robot',
                "verify you're human",
                'verify you are human',
                'quick verification',
                'human verification',
                'not a robot',
                'are you a robot',
                "prove you're human",
                'prove you are human',
                'click ok to verify',
                'press ok to verify',
                'tap ok to verify'
              ];
              for (var i = 0; i < alwaysBlock.length; i++) {
                if (normalized.indexOf(alwaysBlock[i]) !== -1) return true;
              }
              if (!isRealAccountPage()) {
                var codePhrases = ['enter the verification code', 'resend code', 'verification code'];
                for (var j = 0; j < codePhrases.length; j++) {
                  if (normalized.indexOf(codePhrases[j]) !== -1) return true;
                }
              }
              return false;
            }
            window.confirm = function (message) {
              if (isScamDialogMessage(message)) return false;
              return window.__bingrOrigConfirm ? window.__bingrOrigConfirm(message) : false;
            };
            window.alert = function (message) {
              if (isScamDialogMessage(message)) return undefined;
              if (window.__bingrOrigAlert) return window.__bingrOrigAlert(message);
            };
          } catch (_) {}
        })();
    """.trimIndent()

    private val DISABLE_JS: String = """
        (function () {
          try {
            window.__bingrCosmeticEnabled = false;
            if (window.__bingrOrigConfirm) {
              window.confirm = window.__bingrOrigConfirm;
            }
            if (window.__bingrOrigAlert) {
              window.alert = window.__bingrOrigAlert;
            }
            if (window.__bingrCosmeticObserver) {
              try { window.__bingrCosmeticObserver.disconnect(); } catch (_) {}
              window.__bingrCosmeticObserver = null;
            }
            if (window.__bingrCosmeticImgErrorHandler) {
              try { document.removeEventListener('error', window.__bingrCosmeticImgErrorHandler, true); } catch (_) {}
              window.__bingrCosmeticImgErrorHandler = null;
            }
          } catch (_) {}
        })();
    """.trimIndent()

    fun getEnableScript(): String = ENABLE_AND_INSTALL_JS

    fun getDialogGuardScript(): String = DIALOG_GUARD_JS

    fun getDisableScript(): String = DISABLE_JS

    fun applyDialogGuard(webView: WebView, enabled: Boolean) {
        if (enabled) {
            webView.evaluateJavascript(DIALOG_GUARD_JS, null)
        }
    }

    fun applyTo(webView: WebView, enabled: Boolean) {
        val script = if (enabled) ENABLE_AND_INSTALL_JS else DISABLE_JS
        webView.evaluateJavascript(script, null)
    }
}
