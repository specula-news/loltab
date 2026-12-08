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
			(document.head || document.documentElement).appendChild(s.el);
		}
	}
	var genericSheet = new Sheet();
	var siteSheet = new Sheet();
	var keyedSheet = new Sheet();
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
	post({ type: 'cosmetic', host: host, top: top }, function (m) {
		if (m.off) {
			stop();
			return;
		}
		(m.unhide || []).forEach(function (s) { unhide[s] = true; });
		genericOn = m.generic !== false;
		if (m.unhide && m.unhide.length || !genericOn) applyGeneric();
		var hide = (m.hide || []).filter(function (s) { return !unhide[s]; });
		if (hide.length) siteSheet.set(rules(hide));
		if (genericOn) startScanning();
	});

	function stop() {
		stopped = true;
		genericSheet.set('');
		siteSheet.set('');
		keyedSheet.set('');
		if (observer) observer.disconnect();
	}

	// ── Generic rules for the classes and ids the page uses ────────────────────────────────
	var seen = {};
	var queue = [];
	var keyedRules = [];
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
		var all = rootEl.querySelectorAll('[id],[class]');
		var n = Math.min(all.length, 6000);
		for (var i = 0; i < n; i++) collect(all[i]);
	}
	function flush() {
		timer = 0;
		if (stopped || !queue.length) return;
		var keys = queue.splice(0, 2000);
		post({ type: 'generic', host: host, top: top, keys: keys }, function (m) {
			var fresh = (m.selectors || []).filter(function (s) { return !unhide[s]; });
			if (!fresh.length) return;
			keyedRules = keyedRules.concat(fresh);
			keyedSheet.set(rules(keyedRules));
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
			observer = new MutationObserver(function (records) {
				for (var i = 0; i < records.length; i++) {
					var r = records[i];
					if (r.type === 'attributes') collect(r.target);
					else for (var j = 0; j < r.addedNodes.length; j++) {
						var node = r.addedNodes[j];
						if (node.nodeType === 1) scan(node);
					}
				}
				if (queue.length) schedule();
				// Some pages throw away style sheets they didn't add; put Loltab's back.
				if (genericSheet.text) attach(genericSheet);
				if (siteSheet.text) attach(siteSheet);
				if (keyedSheet.text) attach(keyedSheet);
			});
			observer.observe(document.documentElement, { childList: true, subtree: true, attributes: true, attributeFilter: ['class', 'id'] });
		};
		if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', begin, { once: true });
		else begin();
	}
})();
