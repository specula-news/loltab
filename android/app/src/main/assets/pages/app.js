// Shared by Loltab's own pages: the link to the app, the theme, icons and remote-control
// navigation (the arrow keys move between buttons, like on Loltube's screens).
(function () {
	'use strict';

	// ── The app ────────────────────────────────────────────────────────────────────────────
	var channel = window.loltabApp;
	var legacy = window.loltabLegacy;
	var seq = 0;
	var pending = {};
	function onReply(data) {
		var m;
		try {
			m = typeof data === 'string' ? JSON.parse(data) : data;
		} catch (e) {
			return;
		}
		var p = m && pending[m.id];
		if (!p) return;
		delete pending[m.id];
		if (m.ok) p.resolve(m.result);
		else p.reject(new Error(m.error || 'failed'));
	}
	if (channel && channel.addEventListener) channel.addEventListener('message', function (e) { onReply(e.data); });
	window.__loltabAppReply = onReply;

	function call(method, args) {
		return new Promise(function (resolve, reject) {
			var id = 'a' + ++seq;
			pending[id] = { resolve: resolve, reject: reject };
			var text = JSON.stringify({ id: id, method: method, args: args || {} });
			try {
				if (channel && channel.postMessage) channel.postMessage(text);
				else if (legacy && legacy.app) legacy.app(text);
				else throw new Error('Open this page in Loltab');
			} catch (e) {
				delete pending[id];
				reject(e);
			}
		});
	}

	var eventListeners = {};
	window.__loltabEvent = function (name, data) {
		(eventListeners[name] || []).forEach(function (fn) {
			try {
				fn(data);
			} catch (e) {
				console.warn('[Loltab]', e);
			}
		});
	};
	function on(name, fn) {
		(eventListeners[name] = eventListeners[name] || []).push(fn);
	}

	// ── Theme (the same colours as the toolbar, Lolish's Project and Loltube) ──────────────
	var THEMES = {
		amber: { bg: '#131110', bar: '#171412', surface: '#1D1A16', surface2: '#27221C', border: '#3B342A', accent: '#F0A63A', 'accent-dim': '#382A18', text: '#F5EDDD', text2: '#B3A895', text3: '#7A7166', 'on-accent': '#131110', green: '#8ED3A2', red: '#E5675A', glow: 'rgba(240,166,58,.22)', display: 1 },
		glass: { bg: '#0C0E0D', bar: '#121413', surface: 'rgba(255,255,255,.08)', surface2: 'rgba(255,255,255,.14)', border: 'rgba(255,255,255,.18)', accent: '#FFFFFF', 'accent-dim': 'rgba(255,255,255,.12)', text: '#F7F7F7', text2: '#BDC2BF', text3: '#8B918E', 'on-accent': '#101211', green: '#46D369', red: '#FF6B6B', glow: 'rgba(255,255,255,.10)', display: 0 },
		purple: { bg: '#120F1A', bar: '#15111E', surface: '#1A1625', surface2: '#221D2F', border: '#322B44', accent: '#B48CFF', 'accent-dim': 'rgba(180,140,255,.14)', text: '#ECE8F6', text2: '#A39CB8', text3: '#7D7592', 'on-accent': '#1A0F33', green: '#3FD6C0', red: '#FF6B84', glow: 'rgba(180,140,255,.22)', display: 0 },
		youtube: { bg: '#0F0F0F', bar: '#121212', surface: '#1C1C1C', surface2: '#272727', border: '#333333', accent: '#FF0033', 'accent-dim': 'rgba(255,0,51,.16)', text: '#F1F1F1', text2: '#AAAAAA', text3: '#717171', 'on-accent': '#FFFFFF', green: '#2BA640', red: '#FF4E45', glow: 'rgba(255,0,51,.14)', display: 0 },
	};
	function applyTheme(id) {
		var t = THEMES[id] || THEMES.amber;
		var s = document.documentElement.style;
		for (var k in t) if (k !== 'display') s.setProperty('--' + k, t[k]);
		// Fraunces italic titles belong to the Lolish amber look (as in Loltube).
		s.setProperty('--display', t.display ? "'Fraunces', Georgia, serif" : 'var(--sans)');
		document.documentElement.setAttribute('data-theme', id || 'amber');
	}

	// ── Icons (Material Icons, Apache-2.0, and Lolish's line icons) ────────────────────────
	var ICONS = {"search":[{"d":"M15.5,14h-0.79l-0.28,-0.27C15.41,12.59 16,11.11 16,9.5 16,5.91 13.09,3 9.5,3S3,5.91 3,9.5 5.91,16 9.5,16c1.61,0 3.09,-0.59 4.23,-1.57l0.27,0.28v0.79l5,4.99L20.49,19l-4.99,-5zM9.5,14C7.01,14 5,11.99 5,9.5S7.01,5 9.5,5 14,7.01 14,9.5 11.99,14 9.5,14z"}],"settings":[{"d":"M19.14,12.94c0.04,-0.3 0.06,-0.61 0.06,-0.94c0,-0.32 -0.02,-0.64 -0.07,-0.94l2.03,-1.58c0.18,-0.14 0.23,-0.41 0.12,-0.61l-1.92,-3.32c-0.12,-0.22 -0.37,-0.29 -0.59,-0.22l-2.39,0.96c-0.5,-0.38 -1.03,-0.7 -1.62,-0.94L14.4,2.81c-0.04,-0.24 -0.24,-0.41 -0.48,-0.41h-3.84c-0.24,0 -0.43,0.17 -0.47,0.41L9.25,5.35C8.66,5.59 8.12,5.92 7.63,6.29L5.24,5.33c-0.22,-0.08 -0.47,0 -0.59,0.22L2.74,8.87C2.62,9.08 2.66,9.34 2.86,9.48l2.03,1.58C4.84,11.36 4.8,11.69 4.8,12s0.02,0.64 0.07,0.94l-2.03,1.58c-0.18,0.14 -0.23,0.41 -0.12,0.61l1.92,3.32c0.12,0.22 0.37,0.29 0.59,0.22l2.39,-0.96c0.5,0.38 1.03,0.7 1.62,0.94l0.36,2.54c0.05,0.24 0.24,0.41 0.48,0.41h3.84c0.24,0 0.44,-0.17 0.47,-0.41l0.36,-2.54c0.59,-0.24 1.13,-0.56 1.62,-0.94l2.39,0.96c0.22,0.08 0.47,0 0.59,-0.22l1.92,-3.32c0.12,-0.22 0.07,-0.47 -0.12,-0.61L19.14,12.94zM12,15.6c-1.98,0 -3.6,-1.62 -3.6,-3.6s1.62,-3.6 3.6,-3.6s3.6,1.62 3.6,3.6S13.98,15.6 12,15.6z"}],"shield":[{"d":"M12 1L3 5v6c0 5.55 3.84 10.74 9 12 5.16-1.26 9-6.45 9-12V5l-9-4zm-2 16l-4-4 1.41-1.41L10 14.17l6.59-6.59L18 9l-8 8z"}],"skip":[{"d":"M6 18l8.5-6L6 6v12zM16 6v12h2V6h-2z"}],"history":[{"d":"M13 3c-4.97 0-9 4.03-9 9H1l3.89 3.89.07.14L9 12H6c0-3.87 3.13-7 7-7s7 3.13 7 7-3.13 7-7 7c-1.93 0-3.68-.79-4.94-2.06l-1.42 1.42C8.27 19.99 10.51 21 13 21c4.97 0 9-4.03 9-9s-4.03-9-9-9zm-1 5v5l4.28 2.54.72-1.21-3.5-2.08V8H12z"}],"info":[{"d":"M11,17h2v-6h-2v6zM12,2C6.48,2 2,6.48 2,12s4.48,10 10,10 10,-4.48 10,-10S17.52,2 12,2zM12,20c-4.41,0 -8,-3.59 -8,-8s3.59,-8 8,-8 8,3.59 8,8 -3.59,8 -8,8zM11,9h2L13,7h-2v2z"}],"globe":[{"d":"M3,12a9,9 0 1 0 18,0a9,9 0 1 0 -18,0z","s":1.9},{"d":"M12,3c-2.4,2.5 -3.6,5.5 -3.6,9s1.2,6.5 3.6,9","s":1.9},{"d":"M12,3c2.4,2.5 3.6,5.5 3.6,9s-1.2,6.5 -3.6,9","s":1.9},{"d":"M3.3,9.5h17.4","s":1.9},{"d":"M3.3,14.5h17.4","s":1.9}],"tv":[{"d":"M21,3H3c-1.1,0 -2,0.9 -2,2v12c0,1.1 0.9,2 2,2h5v2h8v-2h5c1.1,0 1.99,-0.9 1.99,-2L23,5c0,-1.1 -0.9,-2 -2,-2zM21,17H3V5h18v12z"}],"mouse":[{"d":"M13,1.07V9h7c0,-4.08 -3.05,-7.44 -7,-7.93zM4,15c0,4.42 3.58,8 8,8s8,-3.58 8,-8v-4H4v4zM11,1.07C7.05,1.56 4,4.92 4,9h7V1.07z"}],"download":[{"d":"M19,9h-4V3H9v6H5l7,7 7,-7zM5,18v2h14v-2H5z"}],"close":[{"d":"M19 6.41L17.59 5 12 10.59 6.41 5 5 6.41 10.59 12 5 17.59 6.41 19 12 13.41 17.59 19 19 17.59 13.41 12z"}],"add":[{"d":"M19 13h-6v6h-2v-6H5v-2h6V5h2v6h6v2z"}],"home":[{"d":"M10,20v-6h4v6h5v-8h3L12,3 2,12h3v8z"}],"check":[{"d":"M9,16.17L4.83,12l-1.42,1.41L9,19 21,7l-1.41,-1.41z"}],"star":[{"d":"M12,17.27L18.18,21l-1.64,-7.03L22,9.24l-7.19,-0.61L12,2 9.19,8.63 2,9.24l5.46,4.73L5.82,21z"}],"refresh":[{"d":"M17.65,6.35C16.2,4.9 14.21,4 12,4c-4.42,0 -7.99,3.58 -7.99,8s3.57,8 7.99,8c3.73,0 6.84,-2.55 7.73,-6h-2.08c-0.82,2.33 -3.04,4 -5.65,4 -3.31,0 -6,-2.69 -6,-6s2.69,-6 6,-6c1.66,0 3.14,0.69 4.22,1.78L13,11h7V4l-2.35,2.35z"}],"back":[{"d":"M20,11H7.83l5.59,-5.59L12,4l-8,8 8,8 1.41,-1.41L7.83,13H20v-2z"}],"edit":[{"d":"M3 17.25V21h3.75L17.81 9.94l-3.75-3.75L3 17.25zM20.71 7.04c.39-.39.39-1.02 0-1.41l-2.34-2.34c-.39-.39-1.02-.39-1.41 0l-1.83 1.83 3.75 3.75 1.83-1.83z"}],"more":[{"d":"M12,8c1.1,0 2,-0.9 2,-2s-0.9,-2 -2,-2 -2,0.9 -2,2 0.9,2 2,2zM12,10c-1.1,0 -2,0.9 -2,2s0.9,2 2,2 2,-0.9 2,-2 -0.9,-2 -2,-2zM12,16c-1.1,0 -2,0.9 -2,2s0.9,2 2,2 2,-0.9 2,-2 -0.9,-2 -2,-2z"}],"palette":[{"d":"M12,3c-4.97,0 -9,4.03 -9,9s4.03,9 9,9c0.83,0 1.5,-0.67 1.5,-1.5 0,-0.39 -0.15,-0.74 -0.39,-1.01 -0.23,-0.26 -0.38,-0.61 -0.38,-0.99 0,-0.83 0.67,-1.5 1.5,-1.5L16,16c2.76,0 5,-2.24 5,-5 0,-4.42 -4.03,-8 -9,-8zM6.5,12c-0.83,0 -1.5,-0.67 -1.5,-1.5S5.67,9 6.5,9 8,9.67 8,10.5 7.33,12 6.5,12zM9.5,8C8.67,8 8,7.33 8,6.5S8.67,5 9.5,5s1.5,0.67 1.5,1.5S10.33,8 9.5,8zM14.5,8c-0.83,0 -1.5,-0.67 -1.5,-1.5S13.67,5 14.5,5s1.5,0.67 1.5,1.5S15.33,8 14.5,8zM17.5,12c-0.83,0 -1.5,-0.67 -1.5,-1.5S16.67,9 17.5,9s1.5,0.67 1.5,1.5 -0.67,1.5 -1.5,1.5z"}],"lock":[{"d":"M18,8h-1V6c0,-2.76 -2.24,-5 -5,-5S7,3.24 7,6v2H6c-1.1,0 -2,0.9 -2,2v10c0,1.1 0.9,2 2,2h12c1.1,0 2,-0.9 2,-2V10c0,-1.1 -0.9,-2 -2,-2zM12,17c-1.1,0 -2,-0.9 -2,-2s0.9,-2 2,-2 2,0.9 2,2 -0.9,2 -2,2zM15.1,8H8.9V6c0,-1.71 1.39,-3.1 3.1,-3.1 1.71,0 3.1,1.39 3.1,3.1v2z"}],"youtube":[{"d":"M21.58 7.19c-.23-.86-.91-1.54-1.77-1.77C18.25 5 12 5 12 5s-6.25 0-7.81.42c-.86.23-1.54.91-1.77 1.77C2 8.75 2 12 2 12s0 3.25.42 4.81c.23.86.91 1.54 1.77 1.77C5.75 19 12 19 12 19s6.25 0 7.81-.42c.86-.23 1.54-.91 1.77-1.77C22 15.25 22 12 22 12s0-3.25-.42-4.81zM10 15V9l5.2 3-5.2 3z"}]};
	function icon(name, cls) {
		var paths = ICONS[name] || [];
		var svg = '<svg viewBox="0 0 24 24" aria-hidden="true"' + (cls ? ' class="' + cls + '"' : '') + '>';
		paths.forEach(function (p) {
			svg += p.s ? '<path d="' + p.d + '" fill="none" stroke="currentColor" stroke-width="' + p.s + '" stroke-linecap="round" stroke-linejoin="round"/>' : '<path d="' + p.d + '"/>';
		});
		return svg + '</svg>';
	}

	// ── Small helpers ──────────────────────────────────────────────────────────────────────
	function el(tag, attrs, children) {
		var e = document.createElement(tag);
		if (attrs) for (var k in attrs) {
			var v = attrs[k];
			if (v === null || v === undefined || v === false) continue;
			if (k === 'class') e.className = v;
			else if (k === 'text') e.textContent = v;
			else if (k === 'html') e.innerHTML = v;
			else if (k.indexOf('on') === 0 && typeof v === 'function') e.addEventListener(k.slice(2), v);
			else e.setAttribute(k, v === true ? '' : v);
		}
		(children || []).forEach(function (c) {
			if (c === null || c === undefined || c === false) return;
			e.appendChild(typeof c === 'string' ? document.createTextNode(c) : c);
		});
		return e;
	}
	function num(n) {
		n = Math.round(Number(n) || 0);
		return n.toString().replace(/\B(?=(\d{3})+(?!\d))/g, ' ');
	}
	function duration(sec) {
		sec = Math.round(Number(sec) || 0);
		if (sec < 60) return sec + ' s';
		var m = Math.floor(sec / 60);
		if (m < 60) return m + ' min';
		var h = Math.floor(m / 60);
		return h + ' h ' + (m % 60) + ' min';
	}
	function hostOf(url) {
		try {
			return new URL(url).hostname.replace(/^www\./, '');
		} catch (e) {
			return url;
		}
	}
	function letterColor(text) {
		var colors = ['#F0A63A', '#8ED3A2', '#E5675A', '#7FB2E5', '#B48CFF', '#F2D23C', '#5FD39A', '#FF9A3C'];
		var h = 0;
		for (var i = 0; i < text.length; i++) h = (h * 31 + text.charCodeAt(i)) >>> 0;
		return colors[h % colors.length];
	}
	function startClock(node) {
		if (!node) return;
		var tick = function () {
			var d = new Date();
			node.textContent = ('0' + d.getHours()).slice(-2) + ':' + ('0' + d.getMinutes()).slice(-2);
		};
		tick();
		setInterval(tick, 5000);
	}

	// ── Remote control: arrows move to the nearest button in that direction ────────────────
	var FOCUSABLE = 'a[href], button:not([disabled]), input:not([type=hidden]), select, [tabindex="0"], [data-nav]';
	function visible(e) {
		var r = e.getBoundingClientRect();
		return r.width > 0 && r.height > 0 && getComputedStyle(e).visibility !== 'hidden';
	}
	function move(dir) {
		var cur = document.activeElement;
		var all = Array.prototype.filter.call(document.querySelectorAll(FOCUSABLE), visible);
		if (!cur || cur === document.body || all.indexOf(cur) < 0) {
			if (all[0]) all[0].focus();
			return true;
		}
		var a = cur.getBoundingClientRect();
		var ax = a.left + a.width / 2;
		var ay = a.top + a.height / 2;
		var best = null;
		var bestScore = Infinity;
		all.forEach(function (e) {
			if (e === cur) return;
			var b = e.getBoundingClientRect();
			var bx = b.left + b.width / 2;
			var by = b.top + b.height / 2;
			var dx = bx - ax;
			var dy = by - ay;
			var main, cross;
			if (dir === 'up') { if (b.bottom > a.top + 4) return; main = -dy; cross = Math.abs(dx); }
			else if (dir === 'down') { if (b.top < a.bottom - 4) return; main = dy; cross = Math.abs(dx); }
			else if (dir === 'left') { if (b.right > a.left + 4) return; main = -dx; cross = Math.abs(dy); }
			else { if (b.left < a.right - 4) return; main = dx; cross = Math.abs(dy); }
			var score = main + cross * 2.2;
			if (score < bestScore) {
				bestScore = score;
				best = e;
			}
		});
		if (best) {
			best.focus();
			best.scrollIntoView({ block: 'nearest', inline: 'nearest' });
			return true;
		}
		return false;
	}
	document.addEventListener('keydown', function (e) {
		var dir = { ArrowUp: 'up', ArrowDown: 'down', ArrowLeft: 'left', ArrowRight: 'right' }[e.key];
		if (!dir) return;
		var t = e.target;
		// Inside a text box, left/right move the caret.
		if (t && t.tagName === 'INPUT' && (dir === 'left' || dir === 'right') && t.value) return;
		if (t && t.closest && t.closest('[data-cycle]') && (dir === 'left' || dir === 'right')) return; // the row handles it
		if (move(dir)) e.preventDefault();
		else if (dir === 'up') {
			// Nothing above: go to Loltab's toolbar.
			call('toolbar').catch(function () {});
			e.preventDefault();
		}
	});

	window.Loltab = {
		call: call,
		on: on,
		applyTheme: applyTheme,
		icon: icon,
		el: el,
		num: num,
		duration: duration,
		hostOf: hostOf,
		letterColor: letterColor,
		startClock: startClock,
		focusFirst: function (sel) {
			var e = document.querySelector(sel || FOCUSABLE);
			if (e) e.focus();
		},
	};
})();
