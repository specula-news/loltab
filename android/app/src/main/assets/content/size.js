/*
 * Loltab: page size (Settings › Sites & size, Menu › Page size).
 * The WebView fits every page to the screen's width ("overview mode"), so shrinking the content (CSS zoom) is undone
 * right away. Instead, the page gets a wider area to lay itself out in (50 %: twice as wide) or a narrower one
 * (200 %: half as wide), the way browsers zoom; the WebView then fits that area to the screen.
 * This runs before the page's own scripts. CFG is filled in by the app: {all: 100, sites: {"svt.se": 125}}.
 */
(function (cfg) {
	'use strict';
	try {
		if (window.top !== window) return; // the page itself, not its frames
		var host = (location.hostname || '').toLowerCase().replace(/^www\./, '');
		if (host === 'appassets.androidplatform.net' || !/^https?:$/.test(location.protocol)) return; // Loltab's own pages
		var z = (cfg.sites && cfg.sites[host]) || cfg.all || 100;
		z = Math.max(50, Math.min(200, z));
		var MARK = 'data-loltab-size';

		// The width the page asks for: a number, the screen's width, or (no viewport at all: a desktop page) 980.
		function baseWidth(content) {
			if (content === null) return 980;
			var m = /(?:^|[,;\s])width\s*=\s*([^,;\s]+)/i.exec(content);
			if (!m || m[1].toLowerCase() === 'device-width') return screen.width;
			var n = parseFloat(m[1]);
			return n > 0 ? n : screen.width;
		}
		function rewrite(content) {
			var w = Math.max(120, Math.round((baseWidth(content) * 100) / z));
			var keep = String(content || '')
				.split(/[,;]/)
				.map(function (p) { return p.trim(); })
				.filter(function (p) { return p && !/^(width|initial-scale|minimum-scale|maximum-scale)\s*=/i.test(p); });
			// The start scale too: a desktop page with a fixed width would otherwise be fitted back to the screen.
			var scale = Math.round((screen.width / w) * 1000) / 1000;
			return ['width=' + w, 'initial-scale=' + scale].concat(keep).join(', ');
		}
		function pageContent() {
			var ms = document.querySelectorAll('meta[name="viewport" i]');
			var c = null;
			for (var i = 0; i < ms.length; i++) if (!ms[i].hasAttribute(MARK)) c = ms[i].getAttribute('content') || '';
			return c; // null: the page has none
		}
		var busy = false;
		function apply() {
			var head = document.head;
			if (!head || busy) return;
			busy = true;
			try {
				var own = document.querySelector('meta[' + MARK + ']');
				// The page's own size: only its own viewport tag. Back to 100 % on an open page: ours stays, with the page's
				// own width (taking it away changes nothing, Chrome doesn't look at the page's tag again).
				if (z === 100 && !own) return;
				var want = rewrite(pageContent());
				var last = null;
				var ms = document.querySelectorAll('meta[name="viewport" i]');
				if (ms.length) last = ms[ms.length - 1];
				if (own && own.getAttribute('content') === want && own === last) return;
				// The newest viewport tag is the one that counts: ours goes in again, after the page's.
				if (own) own.parentNode.removeChild(own);
				own = document.createElement('meta');
				own.setAttribute('name', 'viewport');
				own.setAttribute(MARK, String(z));
				own.setAttribute('content', want);
				head.appendChild(own);
			} finally {
				busy = false;
			}
		}
		// A page at 100 % isn't watched: there is nothing to look after.
		var watching = false;
		function watch() {
			if (watching || z === 100) return;
			watching = true;
			mo.observe(document, { childList: true, subtree: true, attributes: true, attributeFilter: ['content', 'name'] });
		}
		var mo = new MutationObserver(function (records) {
			for (var i = 0; i < records.length; i++) {
				var r = records[i];
				if (r.type === 'attributes') {
					if (r.target.nodeName === 'META' && !r.target.hasAttribute(MARK)) return apply();
					continue;
				}
				for (var j = 0; j < r.addedNodes.length; j++) {
					var n = r.addedNodes[j];
					if (n.nodeName === 'HEAD' || (n.nodeName === 'META' && !(n.hasAttribute && n.hasAttribute(MARK)))) return apply();
				}
			}
		});
		watch();
		apply();
		document.addEventListener('DOMContentLoaded', apply);
		window.__loltabSize = z;
		// Menu › Page size changes the size of the page on screen at once (no reload): the app calls this.
		window.__loltabResize = function (to) {
			z = Math.max(50, Math.min(200, Number(to) || 100));
			window.__loltabSize = z;
			watch();
			apply();
			return z;
		};
	} catch (e) {
		/* never break the page */
	}
})(/*CFG*/{});
