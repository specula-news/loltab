// Loltab's page script: runs in every page and frame before the page's own scripts.
// It hides ad boxes with the filter lists' element hiding rules:
//  - generic rules that aren't tied to a class or id: applied at once (built into this script),
//  - rules for this site: asked from the app as soon as the page starts,
//  - generic rules for classes and ids (".ad-banner", "#sidebar-ad"): asked for the ones the page
//    actually uses, as they appear (the way uBlock Origin does it).
(function () {
	'use strict';
	if (window.__loltabPage) return;
	window.__loltabPage = true;
	var host = location.hostname;
	if (!/^https?:$/.test(location.protocol) || host === 'appassets.androidplatform.net') return;

	var GENERIC = /*GENERIC*/[];
	var TV = /*TV*/false; // Loltab on a TV (remote and pointer)
	var top = host;
	try {
		if (location.ancestorOrigins && location.ancestorOrigins.length) {
			top = new URL(location.ancestorOrigins[location.ancestorOrigins.length - 1]).hostname;
		} else if (window.top !== window) {
			top = window.top.location.hostname;
		}
	} catch (e) {
		/* cross-origin top frame */
	}

	// ── Talking to Loltab ──────────────────────────────────────────────────────────────────
	var channel = window.loltabPage; // modern WebView: a message listener object
	var legacy = window.loltabLegacy; // old WebView: a Java object (main frame only)
	var seq = 0;
	var pending = {};
	function post(msg, cb) {
		if (cb) {
			msg.id = 'c' + ++seq;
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

	// ── Style sheets ───────────────────────────────────────────────────────────────────────
	function rules(list) {
		var out = [];
		for (var i = 0; i < list.length; i++) out.push(list[i] + '{display:none!important}');
		return out.join('\n');
	}
	var useAdopted = false;
	try {
		useAdopted = 'adoptedStyleSheets' in document && !!CSSStyleSheet.prototype.replaceSync;
	} catch (e) {
		useAdopted = false;
	}
	function Sheet() {
		this.text = '';
		this.sheet = null;
		this.el = null;
	}
	Sheet.prototype.set = function (text) {
		this.text = text;
		if (useAdopted) {
			try {
				if (!this.sheet) this.sheet = new CSSStyleSheet();
				this.sheet.replaceSync(text); // invalid rules are dropped one by one
				attach(this);
				return;
			} catch (e) {
				useAdopted = false;
			}
		}
		if (!this.el) {
			this.el = document.createElement('style');
			this.el.setAttribute('data-loltab', '');
		}
		this.el.textContent = text;
		attach(this);
	};
	function attach(s) {
		if (s.sheet) {
			var list = document.adoptedStyleSheets;
			if (list.indexOf(s.sheet) < 0) document.adoptedStyleSheets = list.concat([s.sheet]);
		} else if (s.el && !s.el.isConnected) {
			var root = document.head || document.documentElement;
			if (root) root.appendChild(s.el);
			// Old WebViews can run this before the page has any element.
			else document.addEventListener('DOMContentLoaded', function () { attach(s); }, { once: true });
		}
	}
	var genericSheet = new Sheet();
	var siteSheet = new Sheet();
	var keyedSheets = []; // one for each answer: a sheet that grows is read from the start again each time
	var unhide = {};
	var genericOn = true;
	var stopped = false;

	function applyGeneric() {
		if (!genericOn) {
			genericSheet.set('');
			return;
		}
		var list = [];
		for (var i = 0; i < GENERIC.length; i++) if (!unhide[GENERIC[i]]) list.push(GENERIC[i]);
		genericSheet.set(rules(list));
	}
	if (GENERIC.length) applyGeneric();

	// ── Rules for this site ────────────────────────────────────────────────────────────────
	// "all": this script was made before the lists were ready, so it needs the rules for every site too.
	post({ type: 'cosmetic', host: host, top: top, path: (location.pathname + location.search).slice(0, 300), all: !GENERIC.length }, function (m) {
		if (m.off) {
			stop();
			return;
		}
		(m.unhide || []).forEach(function (s) { unhide[s] = true; });
		genericOn = m.generic !== false;
		if (m.all && !GENERIC.length) GENERIC = m.all;
		if (m.all || m.unhide && m.unhide.length || !genericOn) applyGeneric();
		var hide = (m.hide || []).filter(function (s) { return !unhide[s]; });
		if (hide.length) siteSheet.set(rules(hide));
		if (genericOn) startScanning();
	});

	function stop() {
		stopped = true;
		genericSheet.set('');
		siteSheet.set('');
		keyedSheets.forEach(function (s) { s.set(''); });
		if (observer) observer.disconnect();
	}

	// ── Generic rules for the classes and ids the page uses ────────────────────────────────
	var seen = {};
	var queue = [];
	var observer = null;
	var timer = 0;

	function collect(el) {
		if (!el || el.nodeType !== 1) return;
		var id = el.id;
		if (id && typeof id === 'string') add('#' + id);
		var cl = el.classList;
		if (cl) for (var i = 0; i < cl.length; i++) add('.' + cl[i]);
	}
	function add(key) {
		if (seen[key]) return;
		seen[key] = true;
		queue.push(key);
	}
	function scan(rootEl) {
		if (!rootEl || !rootEl.querySelectorAll) return;
		collect(rootEl);
		if (rootEl.firstElementChild) collectAll(rootEl.querySelectorAll('[id],[class]'), 0);
	}
	// A very long page goes in parts, with a pause between them.
	function collectAll(all, from) {
		var to = Math.min(all.length, from + 6000);
		for (var i = from; i < to; i++) collect(all[i]);
		if (to < all.length) setTimeout(function () {
			if (stopped) return;
			collectAll(all, to);
			if (queue.length) schedule();
		}, 150);
	}
	function flush() {
		timer = 0;
		if (stopped || !queue.length) return;
		var keys = queue.splice(0, 2000);
		post({ type: 'generic', host: host, top: top, keys: keys }, function (m) {
			var fresh = (m.selectors || []).filter(function (s) { return !unhide[s]; });
			if (!fresh.length) return;
			var s = new Sheet();
			s.set(rules(fresh));
			keyedSheets.push(s);
		});
		if (queue.length) schedule();
	}
	function schedule() {
		if (!timer) timer = setTimeout(flush, 120);
	}
	var scanning = false;
	function startScanning() {
		if (scanning || stopped) return;
		scanning = true;
		var begin = function () {
			scan(document.documentElement);
			schedule();
			// What changed is only noted, and looked at when the page has a moment: a page that builds itself changes
			// thousands of times, and going through it each time held the page up.
			var changed = new Set(), waiting = false;
			var look = function () {
				waiting = false;
				if (stopped) return;
				var list = changed;
				changed = new Set();
				list.forEach(function (node) {
					if (!node.isConnected) return;
					if (node.__loltabWhole) {
						node.__loltabWhole = false;
						scan(node);
					} else collect(node);
				});
				if (queue.length) schedule();
				// Some pages throw away style sheets they didn't add; put Loltab's back.
				if (genericSheet.text) attach(genericSheet);
				if (siteSheet.text) attach(siteSheet);
				keyedSheets.forEach(attach);
			};
			observer = new MutationObserver(function (records) {
				for (var i = 0; i < records.length; i++) {
					var r = records[i];
					if (r.type === 'attributes') changed.add(r.target);
					else for (var j = 0; j < r.addedNodes.length; j++) {
						var node = r.addedNodes[j];
						if (node.nodeType !== 1) continue;
						node.__loltabWhole = true;
						changed.add(node);
					}
				}
				if (waiting || !changed.size) return;
				waiting = true;
				if (window.requestIdleCallback) requestIdleCallback(look, { timeout: 250 });
				else setTimeout(look, 60);
			});
			observer.observe(document.documentElement, { childList: true, subtree: true, attributes: true, attributeFilter: ['class', 'id'] });
		};
		if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', begin, { once: true });
		else begin();
	}

	// ── "Get the app" banners and "open in the app" prompts ───────────────────────────────
	// Sites push their app at phones and tablets; in Loltab the web site is the point. Their banners are hidden,
	// links that only open an app are hidden, and a dialog that asks "app or browser?" is answered "browser".
	var APP_BANNERS = ['smartbanner', 'smart-banner', 'smart-app-banner', 'app-banner', 'appbanner', 'open-in-app',
		'openinapp', 'open-app-banner', 'app-download-banner', 'download-app-banner', 'get-the-app', 'install-app-banner',
		'app-promo-banner', 'xpromo'];
	var appRules = [];
	APP_BANNERS.forEach(function (k) {
		appRules.push('[class*="' + k + '" i]:not(html):not(body)', '[id*="' + k + '" i]:not(html):not(body)');
	});
	appRules.push('a[href^="intent:"]', 'a[href^="market:"]');
	var appSheet = new Sheet();
	// (YouTube is too heavy a page for more work than it needs, and has none of these on a TV.)
	var YT = TV && /(^|\.)youtube(-nocookie)?\.com$/.test(host);
	if (!YT) appSheet.set(rules(appRules));

	var CONTINUE = /^(continue|stay|keep browsing|keep using|use|go to|view)( (in|on|with|to|the))*( mobile)? (browser|website|web site|web|site)\b|^(forts\u00e4tt|stanna|anv\u00e4nd) (i|p\u00e5) (webbl\u00e4saren|webben|webbplatsen|sajten)|^not now$|^inte nu$|^no,? thanks$|^nej tack$|^maybe later$|^kanske senare$/i;
	// Words that every text above has. Asking for innerText makes the browser lay out the whole page, so only the
	// buttons and links with one of these get that far (textContent costs nearly nothing).
	var MAYBE = /browser|web|site|sajt|not\s*now|inte\s*nu|thanks|tack|later|senare/i;
	var APPISH = /\bapp(en|s|ar)?\b|google play|app store|play butik/i;
	function sweepAppDialogs() {
		var els = document.querySelectorAll('button,a,[role="button"]');
		for (var i = 0; i < els.length && i < 3000; i++) {
			var el = els[i];
			if (el.__loltabTried || !MAYBE.test(el.textContent)) continue;
			var t = (el.innerText || el.textContent || '').replace(/\s+/g, ' ').trim();
			if (!t || t.length > 40 || !CONTINUE.test(t)) continue;
			var r = el.getBoundingClientRect();
			if (!r.width || !r.height) continue;
			var box = el.parentElement, appish = false;
			for (var k = 0; k < 7 && box && box !== document.body; k++, box = box.parentElement) {
				if (APPISH.test((box.innerText || '').slice(0, 800))) {
					appish = true;
					break;
				}
			}
			if (!appish) continue;
			el.__loltabTried = true;
			try {
				el.click();
			} catch (e) {
				/* the page's own business */
			}
		}
	}
	if (!YT) (function watchAppDialogs() {
		var until = Date.now() + 30000, queued = 0;
		function later() {
			if (queued || Date.now() > until) return;
			queued = setTimeout(function () {
				queued = 0;
				sweepAppDialogs();
			}, 700);
		}
		function start() {
			sweepAppDialogs();
			attach(appSheet);
			try {
				var mo = new MutationObserver(function () {
					if (Date.now() > until) mo.disconnect();
					else later();
				});
				mo.observe(document.documentElement, { childList: true, subtree: true });
			} catch (e) {
				/* no observer, no sweeping */
			}
		}
		if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', start, { once: true });
		else start();
	})();

	// ── Video and the remote ───────────────────────────────────────────────────────────────
	// window.__loltabMedia('toggle' | '10' | '-10'): play/pause or jump on the video you watch (the one in full
	// screen, else the playing or biggest one). A player in a frame gets the order passed on. Returns
	// "p|time|length" (paused) or "r|time|length" (playing), "f" when it went to a frame, "" without a video.
	function videosIn(rootEl) {
		if (!rootEl) return [];
		if (rootEl.tagName === 'VIDEO') return [rootEl];
		return rootEl.querySelectorAll ? [].slice.call(rootEl.querySelectorAll('video')) : [];
	}
	function bestVideo() {
		var fs = document.fullscreenElement || document.webkitFullscreenElement;
		var list = fs ? videosIn(fs) : videosIn(document);
		var best = null, score = 0;
		for (var i = 0; i < list.length; i++) {
			var v = list[i], r = v.getBoundingClientRect();
			var a = r.width * r.height;
			if (!a) continue;
			if (!v.paused) a *= 4;
			if (a > score) {
				score = a;
				best = v;
			}
		}
		return best;
	}
	function toFrames(a, only) {
		var sent = false;
		var targets = only ? [only] : [].slice.call(document.querySelectorAll('iframe'));
		for (var i = 0; i < targets.length; i++) {
			try {
				var r = targets[i].getBoundingClientRect();
				if (!only && (!r.width || !r.height)) continue;
				targets[i].contentWindow.postMessage({ __loltabMedia: a }, '*');
				sent = true;
			} catch (e) {
				/* gone */
			}
		}
		return sent;
	}
	function media(a) {
		if (a !== 'toggle' && !/^-?\d+$/.test(String(a))) return '';
		var fs = document.fullscreenElement || document.webkitFullscreenElement;
		if (fs && fs.tagName === 'IFRAME') return toFrames(a, fs) ? 'f' : '';
		var v = bestVideo();
		if (!v) return toFrames(a) ? 'f' : '';
		if (a === 'toggle') {
			if (v.paused) {
				var p = v.play();
				if (p && p.catch) p.catch(function () {});
			} else v.pause();
		} else {
			var end = isFinite(v.duration) ? v.duration - 0.5 : Infinity;
			v.currentTime = Math.max(0, Math.min(end, v.currentTime + Number(a)));
		}
		return (v.paused ? 'p' : 'r') + '|' + Math.floor(v.currentTime) + '|' + Math.floor(isFinite(v.duration) ? v.duration : 0);
	}
	window.__loltabMedia = media;
	window.addEventListener('message', function (e) {
		var d = e.data;
		if (d && typeof d === 'object' && typeof d.__loltabMedia === 'string') media(d.__loltabMedia);
	});

	// TV: two OKs in a row on a video (the pointer taps twice) = that video in full screen. The second tap is
	// the "click" that browsers require before a page may go full screen; it doesn't reach the player, and a
	// pause the first tap caused is undone.
	if (TV) {
		var lastUp = 0, lastX = 0, lastY = 0, swallowUntil = 0, lastPause = null;
		document.addEventListener('pause', function (e) {
			lastPause = { v: e.target, t: Date.now() };
		}, true);
		var videoAt = function (x, y) {
			var els = document.elementsFromPoint ? document.elementsFromPoint(x, y) : [];
			for (var i = 0; i < els.length; i++) if (els[i].tagName === 'VIDEO') return els[i];
			for (var j = 0; j < els.length && j < 12; j++) {
				var list = videosIn(els[j]);
				for (var k = 0; k < list.length; k++) {
					var r = list[k].getBoundingClientRect();
					if (r.width && x >= r.left && x <= r.right && y >= r.top && y <= r.bottom) return list[k];
				}
			}
			return null;
		};
		var fullScreen = function (v) {
			if (/(^|\.)youtube(-nocookie)?\.com$/.test(location.hostname)) {
				var b = document.querySelector('.ytp-fullscreen-button');
				if (b) {
					b.click();
					return true;
				}
			}
			// the player box around the video (with the site's own controls), else the video itself
			var vr = v.getBoundingClientRect(), box = v, up = v.parentElement;
			while (up && up !== document.body && up !== document.documentElement) {
				var r = up.getBoundingClientRect();
				if (r.width <= vr.width * 1.15 + 2 && r.height <= vr.height * 1.4 + 2) {
					box = up;
					up = up.parentElement;
				} else break;
			}
			var go = box.requestFullscreen || box.webkitRequestFullscreen || v.requestFullscreen || v.webkitEnterFullscreen;
			if (!go) return false;
			try {
				var p = go.call(box.requestFullscreen || box.webkitRequestFullscreen ? box : v);
				if (p && p.catch) p.catch(function () {
					try {
						v.requestFullscreen();
					} catch (e2) {
						/* not allowed */
					}
				});
				return true;
			} catch (e) {
				return false;
			}
		};
		var onUp = function (e) {
			if (e.pointerType && e.pointerType !== 'touch') return;
			var now = Date.now();
			var twice = now - lastUp < 450 && Math.abs(e.clientX - lastX) < 48 && Math.abs(e.clientY - lastY) < 48;
			lastUp = twice ? 0 : now;
			lastX = e.clientX;
			lastY = e.clientY;
			if (!twice || document.fullscreenElement || document.webkitFullscreenElement) return;
			var v = videoAt(e.clientX, e.clientY);
			if (!v || !fullScreen(v)) return;
			swallowUntil = now + 700;
			e.preventDefault();
			e.stopImmediatePropagation();
			if (lastPause && lastPause.v === v && now - lastPause.t < 900 && v.paused) {
				var p = v.play();
				if (p && p.catch) p.catch(function () {});
			}
		};
		var swallow = function (e) {
			if (Date.now() < swallowUntil) {
				e.preventDefault();
				e.stopImmediatePropagation();
			}
		};
		document.addEventListener('pointerup', onUp, true);
		document.addEventListener('touchend', swallow, true);
		document.addEventListener('click', swallow, true);
		document.addEventListener('mouseup', swallow, true);
	}
})();
