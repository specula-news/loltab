// Loltab on YouTube (www, m., music. and embedded players), like Loltube does it on the TV:
//  - ad removal: YouTube only plays the ads listed in its own answers (adPlacements, playerAds,
//    adSlots), so they are taken out before YouTube reads them; ad cards are taken out of the
//    feeds; anything that still slips through is muted, fast-forwarded and skipped.
//  - SponsorBlock: sponsors, intros, self-promotion, "like and subscribe" reminders… are skipped
//    (or only marked on the timeline), using the segments other viewers marked.
(function () {
	'use strict';
	if (window.__loltabYouTube) return;
	window.__loltabYouTube = true;

	// Settings come from the app a moment after the page starts; until then: everything on.
	var cfg = {
		ytAds: true,
		hideShorts: false,
		sponsorBlock: true,
		sbToast: true,
		sbMarkers: true,
		sbCategories: { sponsor: 'skip', selfpromo: 'skip', interaction: 'skip', intro: 'skip', outro: 'show', preview: 'show', music_offtopic: 'skip', filler: 'off' },
	};

	// ── Talking to Loltab ──────────────────────────────────────────────────────────────────
	var channel = window.loltabPage;
	var legacy = window.loltabLegacy;
	var seq = 0;
	var pending = {};
	function post(msg, cb) {
		if (cb) {
			msg.id = 'y' + ++seq;
			pending[msg.id] = cb;
		}
		var text = JSON.stringify(msg);
		try {
			if (channel && channel.postMessage) channel.postMessage(text);
			else if (legacy && window === window.top) legacy.post(text);
			else if (cb) delete pending[msg.id];
		} catch (e) {
			if (cb) delete pending[msg.id];
		}
	}
	function onReply(data) {
		var m;
		try {
			m = typeof data === 'string' ? JSON.parse(data) : data;
		} catch (e) {
			return;
		}
		var cb = m && pending[m.id];
		if (!cb) return;
		delete pending[m.id];
		cb(m);
	}
	if (channel && channel.addEventListener) channel.addEventListener('message', function (e) { onReply(e.data); });
	var previousReply = window.__loltabReply;
	window.__loltabReply = function (d) {
		onReply(d);
		if (previousReply) previousReply(d);
	};
	var top = location.hostname;
	try {
		if (location.ancestorOrigins && location.ancestorOrigins.length) top = new URL(location.ancestorOrigins[location.ancestorOrigins.length - 1]).hostname;
	} catch (e) {
		/* keep our own host */
	}
	function loadConfig() {
		post({ type: 'ytConfig', top: top }, function (m) {
			for (var k in m) if (k !== 'id' && Object.prototype.hasOwnProperty.call(m, k)) cfg[k] = m[k];
			applyCss();
		});
	}
	loadConfig();

	// ── Ad removal in YouTube's answers ────────────────────────────────────────────────────
	var PLAYER_AD_KEYS = ['adPlacements', 'playerAds', 'adSlots', 'adBreakHeartbeatParams', 'adParams'];
	var FEED_AD_RENDERERS = {
		adSlotRenderer: 1,
		adSlotAndLayoutRenderer: 1,
		promotedSparklesWebRenderer: 1,
		promotedSparklesTextSearchRenderer: 1,
		promotedVideoRenderer: 1,
		compactPromotedVideoRenderer: 1,
		compactPromotedItemRenderer: 1,
		displayAdRenderer: 1,
		inFeedAdLayoutRenderer: 1,
		searchPyvRenderer: 1,
		bannerPromoRenderer: 1,
		statementBannerRenderer: 1,
		brandVideoShelfRenderer: 1,
		brandVideoSingletonRenderer: 1,
		primetimePromoRenderer: 1,
		textImageNoButtonLayoutRenderer: 1,
	};
	var MARKERS = ['adPlacements', 'playerAds', 'adSlots', 'adSlotRenderer', 'promotedSparkles', 'PromotedVideo', 'promotedVideo', 'displayAdRenderer', 'inFeedAdLayout', 'searchPyv', 'bannerPromo', 'statementBanner', 'brandVideo'];
	var removed = 0;
	var lastCounted = '';

	function hasMarker(text) {
		if (typeof text !== 'string' || text.length < 30) return false;
		for (var i = 0; i < MARKERS.length; i++) if (text.indexOf(MARKERS[i]) >= 0) return true;
		return false;
	}

	function prunePlayer(r, depth) {
		if (!r || typeof r !== 'object' || depth > 4) return 0;
		var n = 0;
		for (var i = 0; i < PLAYER_AD_KEYS.length; i++) {
			var k = PLAYER_AD_KEYS[i];
			if (k in r) {
				var v = r[k];
				if (v && (!Array.isArray(v) || v.length)) n++;
				delete r[k];
			}
		}
		if (r.playerResponse) n += prunePlayer(r.playerResponse, depth + 1);
		if (Array.isArray(r)) for (var j = 0; j < r.length; j++) n += prunePlayer(r[j], depth + 1);
		return n;
	}

	function isAdItem(item) {
		if (!item || typeof item !== 'object') return false;
		for (var k in item) if (FEED_AD_RENDERERS[k]) return true;
		var c = item.richItemRenderer && item.richItemRenderer.content;
		if (c) for (var k2 in c) if (FEED_AD_RENDERERS[k2]) return true;
		var s = item.richSectionRenderer && item.richSectionRenderer.content;
		if (s) for (var k3 in s) if (FEED_AD_RENDERERS[k3]) return true;
		return false;
	}

	// Parts of an answer that never hold a card, and most of its size: not looked into.
	var NO_CARDS = {
		thumbnail: 1, thumbnails: 1, navigationEndpoint: 1, serviceEndpoint: 1, command: 1, commandMetadata: 1, accessibility: 1,
		accessibilityData: 1, menu: 1, trackingParams: 1, clickTrackingParams: 1, loggingDirectives: 1, loggingContext: 1, runs: 1,
		title: 1, longBylineText: 1, shortBylineText: 1, ownerText: 1, badges: 1, ownerBadges: 1, channelThumbnailSupportedRenderers: 1,
		thumbnailOverlays: 1, richThumbnail: 1, topbar: 1, streamingData: 1, playbackTracking: 1, frameworkUpdates: 1, responseContext: 1,
		captions: 1, storyboards: 1, microformat: 1, videoDetails: 1, attestation: 1,
	};
	function pruneFeed(o, depth) {
		if (!o || typeof o !== 'object' || depth > 40) return 0;
		var n = 0;
		if (Array.isArray(o)) {
			for (var i = o.length - 1; i >= 0; i--) {
				if (isAdItem(o[i])) {
					o.splice(i, 1);
					n++;
				} else n += pruneFeed(o[i], depth + 1);
			}
			return n;
		}
		for (var k in o) {
			if (!Object.prototype.hasOwnProperty.call(o, k)) continue;
			if (FEED_AD_RENDERERS[k]) {
				delete o[k];
				n++;
				continue;
			}
			var v = o[k];
			if (v && typeof v === 'object' && !NO_CARDS[k]) n += pruneFeed(v, depth + 1);
		}
		return n;
	}

	var cleaned = typeof WeakSet === 'function' ? new WeakSet() : null;
	function clean(obj) {
		if (!cfg.ytAds || !obj || typeof obj !== 'object') return obj;
		// The same answer comes by here more than once (JSON.parse, then fetch): once is enough.
		if (cleaned) {
			if (cleaned.has(obj)) return obj;
			cleaned.add(obj);
		}
		try {
			var n = prunePlayer(obj, 0) + pruneFeed(obj, 0);
			if (n) count(n);
		} catch (e) {
			/* never break YouTube */
		}
		return obj;
	}

	function count(n) {
		removed += n;
		// One "YouTube ad removed" per video (or page) in the stats.
		var key = location.pathname + location.search;
		if (key !== lastCounted) {
			lastCounted = key;
			post({ type: 'stat', key: 'ytAd' });
		}
	}

	// JSON.parse: YouTube reads most answers through it.
	var nativeParse = JSON.parse;
	var hookedParse = function parse(text, reviver) {
		var v = nativeParse.apply(this, arguments);
		if (cfg.ytAds && hasMarker(text)) clean(v);
		return v;
	};
	try {
		hookedParse.toString = function () { return nativeParse.toString(); };
		JSON.parse = hookedParse;
	} catch (e) {
		/* frozen */
	}

	// fetch(): response.json() for /youtubei/ answers.
	try {
		var nativeJson = Response.prototype.json;
		Response.prototype.json = function () {
			var url = this.url || '';
			if (url.indexOf('/youtubei/') < 0 && url.indexOf('pbj=') < 0) return nativeJson.apply(this, arguments);
			// As text first: an answer without a word about ads needs no going through (they are megabytes long).
			return this.text().then(function (t) {
				var v = nativeParse(t);
				return hasMarker(t) ? clean(v) : v;
			});
		};
	} catch (e) {
		/* no fetch */
	}

	// XMLHttpRequest with responseType "json".
	try {
		var desc = Object.getOwnPropertyDescriptor(XMLHttpRequest.prototype, 'response');
		if (desc && desc.get) {
			Object.defineProperty(XMLHttpRequest.prototype, 'response', {
				configurable: true,
				enumerable: desc.enumerable,
				get: function () {
					var v = desc.get.call(this);
					if (this.responseType === 'json' && v && typeof v === 'object' && !v.__loltab) {
						clean(v);
						try {
							Object.defineProperty(v, '__loltab', { value: true });
						} catch (e) {
							/* frozen */
						}
					}
					return v;
				},
			});
		}
	} catch (e) {
		/* leave it */
	}

	// The first answers are written into the page as `var ytInitialPlayerResponse = {…}`.
	['ytInitialPlayerResponse', 'ytInitialData', 'playerResponse'].forEach(function (name) {
		var value;
		try {
			Object.defineProperty(window, name, {
				configurable: true,
				get: function () { return value; },
				set: function (v) { value = clean(v); },
			});
		} catch (e) {
			/* already defined */
		}
	});

	// ── What slips through: hide it, or mute and skip it ──────────────────────────────────
	var AD_CSS = [
		'#masthead-ad', '#player-ads', '#panels > ytd-engagement-panel-section-list-renderer[target-id="engagement-panel-ads"]',
		'ytd-ad-slot-renderer', 'ytd-in-feed-ad-layout-renderer', 'ytd-banner-promo-renderer', 'ytd-promoted-sparkles-web-renderer',
		'ytd-promoted-video-renderer', 'ytd-compact-promoted-video-renderer', 'ytd-display-ad-renderer', 'ytd-statement-banner-renderer',
		'ytd-brand-video-singleton-renderer', 'ytd-brand-video-shelf-renderer', 'ytd-search-pyv-renderer', 'ytd-player-legacy-desktop-watch-ads-renderer',
		'.ytp-ad-overlay-container', '.ytp-ad-text-overlay', '.ytp-ad-image-overlay', '.ytp-suggested-action', '.ytp-paid-content-overlay',
		'ytm-promoted-sparkles-web-renderer', 'ytm-promoted-video-renderer', 'ytm-companion-ad-renderer', 'ytm-ad-slot-renderer', 'ad-slot-renderer',
		'ytm-paid-content-overlay-renderer', 'ytm-statement-banner-renderer', 'ytm-banner-promo-renderer',
		'ytd-merch-shelf-renderer', 'ytm-merch-shelf-renderer', 'ytd-enforcement-message-view-model',
		'ytmusic-mealbar-promo-renderer', 'ytd-mealbar-promo-renderer',
	];
	var SHORTS_CSS = [
		'ytd-reel-shelf-renderer', 'ytd-rich-shelf-renderer[is-shorts]', 'ytd-rich-section-renderer:has(ytd-rich-shelf-renderer[is-shorts])',
		'ytm-reel-shelf-renderer', 'ytm-shorts-lockup-view-model', 'ytd-guide-entry-renderer:has(a[title="Shorts"])',
		'ytd-mini-guide-entry-renderer[aria-label="Shorts"]', 'ytm-pivot-bar-item-renderer:has(.pivot-shorts)', 'grid-shelf-view-model:has(ytm-shorts-lockup-view-model)',
	];
	var style = null;
	function applyCss() {
		var list = [];
		if (cfg.ytAds) list = list.concat(AD_CSS);
		if (cfg.hideShorts) list = list.concat(SHORTS_CSS);
		var text = list.map(function (s) { return s + '{display:none!important}'; }).join('\n') + LOLTAB_CSS;
		if (!style) {
			style = document.createElement('style');
			style.setAttribute('data-loltab', 'youtube');
		}
		style.textContent = text;
		attachCss();
	}
	function attachCss() {
		var root = document.head || document.documentElement; // null when this runs before the page has any element
		if (root && !style.isConnected) root.appendChild(style);
	}

	var adState = { on: false, muted: false, rate: 1 };
	function player() {
		return document.querySelector('#movie_player, .html5-video-player');
	}
	function isAdShowing() {
		var p = player();
		return !!(p && p.classList && (p.classList.contains('ad-showing') || p.classList.contains('ad-interrupting')));
	}
	function adWatch() {
		if (style) attachCss();
		if (!cfg.ytAds) return;
		var p = player();
		var v = p && p.querySelector('video');
		if (isAdShowing() && v) {
			if (!adState.on) {
				adState = { on: true, muted: v.muted, rate: v.playbackRate || 1 };
				count(1);
			}
			v.muted = true;
			try {
				v.playbackRate = 16;
			} catch (e) {
				/* rate not allowed */
			}
			if (isFinite(v.duration) && v.duration > 0 && v.currentTime < v.duration - 0.2) v.currentTime = v.duration - 0.1;
			var skip = document.querySelector('.ytp-ad-skip-button, .ytp-ad-skip-button-modern, .ytp-skip-ad-button, button.ytp-ad-skip-button-modern, .ytm-skip-ad-button, [id^="skip-button"] button');
			if (skip) skip.click();
		} else if (adState.on) {
			adState.on = false;
			if (v) {
				v.muted = adState.muted;
				v.playbackRate = adState.rate;
			}
		}
		// "Ad blockers are not allowed": close it and keep playing.
		var nag = document.querySelector('ytd-enforcement-message-view-model');
		if (nag) {
			var dialog = nag.closest('tp-yt-paper-dialog') || nag;
			dialog.remove();
			var backdrop = document.querySelector('tp-yt-iron-overlay-backdrop');
			if (backdrop) backdrop.remove();
			if (v && v.paused) v.play().catch(function () {});
		}
	}
	setInterval(adWatch, 400);

	// The empty place around an ad card. (By hand: with ":has(…)" in the style sheet, YouTube's page was gone through
	// again at every change, and it changes all the time.)
	setInterval(function () {
		if (!cfg.ytAds || document.hidden) return;
		var ads = document.querySelectorAll('ytd-ad-slot-renderer,ad-slot-renderer,ytd-statement-banner-renderer');
		for (var i = 0; i < ads.length; i++) {
			var box = ads[i].closest('ytd-rich-item-renderer,ytd-rich-section-renderer,ytm-rich-item-renderer');
			if (box && box.style.display !== 'none') box.style.display = 'none';
		}
	}, 1500);

	// ── SponsorBlock ───────────────────────────────────────────────────────────────────────
	var NAMES = {
		sponsor: 'sponsor',
		selfpromo: 'self-promotion',
		interaction: 'subscribe reminder',
		intro: 'intro',
		outro: 'end cards',
		preview: 'preview',
		music_offtopic: 'non-music part',
		filler: 'filler',
	};
	var COLORS = {
		sponsor: '#00d400',
		selfpromo: '#ffff00',
		interaction: '#cc00ff',
		intro: '#00ffff',
		outro: '#0202ed',
		preview: '#008fd6',
		music_offtopic: '#ff9900',
		filler: '#7300ff',
	};
	var cur = null; // { videoId, segments, video, inside, muted }

	function videoId() {
		try {
			var u = new URL(location.href);
			if (u.pathname === '/watch') return u.searchParams.get('v');
			var m = u.pathname.match(/^\/(?:shorts|live|embed|v)\/([A-Za-z0-9_-]{6,20})/);
			return m ? m[1] : null;
		} catch (e) {
			return null;
		}
	}

	function mode(cat) {
		return (cfg.sbCategories && cfg.sbCategories[cat]) || 'off';
	}

	function load(id) {
		detach();
		cur = { videoId: id, segments: [], video: null, inside: null, muted: null };
		loadConfig();
		var cats = Object.keys(NAMES).filter(function (c) { return mode(c) !== 'off'; });
		if (!cats.length) return;
		post({ type: 'sponsor', videoId: id, categories: cats }, function (m) {
			if (!cur || cur.videoId !== id) return;
			cur.segments = (m.segments || []).filter(function (s) { return s && s.end > s.start; });
			drawMarkers(true);
		});
	}

	function detach() {
		if (cur && cur.video) {
			cur.video.removeEventListener('timeupdate', onTime);
			// Left in the middle of a muted part: the next video has its sound.
			if (cur.muted !== null) cur.video.muted = cur.muted;
		}
		var marks = document.querySelector('.loltab-sb-markers');
		if (marks) marks.remove();
		hidePill();
		cur = null;
	}

	function attach() {
		var v = document.querySelector('#movie_player video, .html5-video-player video') || document.querySelector('video');
		if (v && v !== cur.video) {
			if (cur.video) cur.video.removeEventListener('timeupdate', onTime);
			cur.video = v;
			v.addEventListener('timeupdate', onTime);
		}
	}

	function onTime() {
		var c = cur;
		// (YouTube already moved on to another video: these parts are not of that one.)
		if (!c || !c.video || isAdShowing() || videoId() !== c.videoId) return;
		var v = c.video;
		var t = v.currentTime;
		var inShow = null;
		var inMute = null;
		for (var i = 0; i < c.segments.length; i++) {
			var s = c.segments[i];
			var m = mode(s.category);
			if (m === 'off' || t < s.start || t >= s.end) continue;
			if (m === 'skip' && s.actionType === 'mute') {
				inMute = s;
				continue;
			}
			if (m === 'skip') {
				if (t >= s.end - 0.35 || c.inside === s.uuid) continue;
				// Skip once per entry, so going back into it on purpose works.
				c.inside = s.uuid;
				var to = Math.min(s.end, isFinite(v.duration) ? v.duration : s.end);
				v.currentTime = to;
				if (cfg.sbToast) toast('Skipped ' + (NAMES[s.category] || s.category));
				post({ type: 'stat', key: 'sponsor', seconds: Math.max(0, to - t) });
				return;
			}
			if (m === 'show') inShow = s;
		}
		if (c.inside && !c.segments.some(function (s) { return s.uuid === c.inside && t >= s.start && t < s.end; })) c.inside = null;
		// "Mute" segments: silent while inside.
		if (inMute && c.muted === null) {
			c.muted = v.muted;
			v.muted = true;
		} else if (!inMute && c.muted !== null) {
			v.muted = c.muted;
			c.muted = null;
		}
		if (inShow) showPill(inShow);
		else hidePill();
	}

	function drawMarkers(force) {
		var c = cur;
		if (!c || !cfg.sbMarkers || !c.video || !c.video.duration || !c.segments.length) return;
		var bar = document.querySelector('.ytp-progress-bar, .ytm-progress-bar, .ytProgressBarLineProgressBarLine, .YtProgressBarLineProgressBarLine');
		if (!bar) return;
		var box = bar.querySelector('.loltab-sb-markers');
		if (box && box.getAttribute('data-video') === c.videoId && !force) return;
		if (box) box.remove();
		box = document.createElement('div');
		box.className = 'loltab-sb-markers';
		box.setAttribute('data-video', c.videoId);
		var d = c.video.duration;
		for (var i = 0; i < c.segments.length; i++) {
			var s = c.segments[i];
			if (mode(s.category) === 'off') continue;
			var mk = document.createElement('div');
			mk.style.cssText = 'position:absolute;top:0;bottom:0;opacity:.85;left:' + (s.start / d) * 100 + '%;width:' +
				Math.max(0.3, ((s.end - s.start) / d) * 100) + '%;background:' + (COLORS[s.category] || '#fff');
			box.appendChild(mk);
		}
		if (getComputedStyle(bar).position === 'static') bar.style.position = 'relative';
		bar.appendChild(box);
	}

	function tick() {
		if (!cfg.sponsorBlock) {
			if (cur) detach();
			return;
		}
		var id = videoId();
		if (!id) {
			if (cur) detach();
			return;
		}
		if (!cur || cur.videoId !== id) load(id);
		attach();
		drawMarkers(false);
	}
	setInterval(tick, 700);

	// ── Loltab's own bits on the page: a toast and the "Skip" pill ─────────────────────────
	var LOLTAB_CSS =
		'\n.loltab-sb-markers{position:absolute;left:0;right:0;top:0;bottom:0;pointer-events:none;z-index:40}' +
		'\n.loltab-toast,.loltab-pill{position:fixed;z-index:2147483647;font:600 15px/1.2 "DM Sans",Roboto,system-ui,sans-serif;' +
		'color:#F5EDDD;background:rgba(29,26,22,.94);border:1px solid #3B342A;border-radius:22px;box-shadow:0 10px 30px rgba(0,0,0,.45)}' +
		'\n.loltab-toast{left:50%;bottom:72px;transform:translate(-50%,12px);padding:11px 18px 11px 14px;opacity:0;transition:opacity .2s,transform .2s;pointer-events:none;display:flex;align-items:center;gap:10px}' +
		'\n.loltab-toast.on{opacity:1;transform:translate(-50%,0)}' +
		'\n.loltab-toast i,.loltab-pill i{display:inline-block;width:18px;height:18px;flex:none;background:#F0A63A;-webkit-mask:var(--lt-skip) center/contain no-repeat;mask:var(--lt-skip) center/contain no-repeat}' +
		'\n.loltab-pill{right:24px;bottom:96px;padding:12px 18px;cursor:pointer;display:flex;align-items:center;gap:10px;outline:none}' +
		'\n.loltab-pill:hover,.loltab-pill:focus{background:#F0A63A;color:#131110}.loltab-pill:hover i,.loltab-pill:focus i{background:#131110}' +
		'\n:root{--lt-skip:url("data:image/svg+xml,%3Csvg xmlns=\'http://www.w3.org/2000/svg\' viewBox=\'0 0 24 24\'%3E%3Cpath d=\'M6 18l8.5-6L6 6v12zM16 6v12h2V6h-2z\'/%3E%3C/svg%3E")}';

	function layer() {
		return document.fullscreenElement || document.webkitFullscreenElement || document.body || document.documentElement;
	}

	var toastEl = null;
	var toastTimer = 0;
	function toast(text) {
		if (!toastEl) {
			toastEl = document.createElement('div');
			toastEl.className = 'loltab-toast';
			toastEl.appendChild(document.createElement('i'));
			toastEl.appendChild(document.createElement('span'));
		}
		toastEl.lastChild.textContent = text;
		var l = layer();
		if (toastEl.parentNode !== l) l.appendChild(toastEl);
		void toastEl.offsetWidth;
		toastEl.classList.add('on');
		clearTimeout(toastTimer);
		toastTimer = setTimeout(function () { toastEl.classList.remove('on'); }, 2400);
	}

	var pillEl = null;
	var pillSeg = null;
	function showPill(seg) {
		if (pillSeg && pillSeg.uuid === seg.uuid && pillEl && pillEl.isConnected) return;
		pillSeg = seg;
		if (!pillEl) {
			pillEl = document.createElement('div');
			pillEl.className = 'loltab-pill';
			pillEl.tabIndex = 0;
			pillEl.appendChild(document.createElement('span'));
			pillEl.appendChild(document.createElement('i'));
			var go = function (e) {
				e.preventDefault();
				e.stopPropagation();
				if (cur && cur.video && pillSeg) {
					cur.inside = pillSeg.uuid;
					cur.video.currentTime = pillSeg.end;
				}
				hidePill();
			};
			pillEl.addEventListener('click', go, true);
			pillEl.addEventListener('keydown', function (e) { if (e.key === 'Enter' || e.keyCode === 13) go(e); }, true);
		}
		pillEl.firstChild.textContent = 'Skip ' + (NAMES[seg.category] || seg.category);
		var l = layer();
		if (pillEl.parentNode !== l) l.appendChild(pillEl);
	}
	function hidePill() {
		pillSeg = null;
		if (pillEl && pillEl.parentNode) pillEl.parentNode.removeChild(pillEl);
	}

	if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', applyCss, { once: true });
	applyCss();
})();
