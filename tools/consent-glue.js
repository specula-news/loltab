// Loltab's part of consent.js (see consent.mjs): when to look for a cookie pop-up, and what to do with one that has no button for it.
/* global LIBRARY, RULES */
(function () {
	'use strict';
	const MODE = '/*MODE*/reject'; // reject (say no; yes where there is no other way) | accept
	const OFF = '/*OFF*/'.split(' ').filter((h) => /^[^/*]+$/.test(h)); // sites where Loltab's Shield is off
	if (window.__loltabConsent || !/^https?:$/.test(location.protocol)) return;
	window.__loltabConsent = true;
	const host = location.hostname;
	let top = host;
	try {
		const a = location.ancestorOrigins;
		if (a && a.length) top = new URL(a[a.length - 1]).hostname;
	} catch (e) {
		/* its own host then */
	}
	if (OFF.some((h) => top === h || top.endsWith('.' + h))) return;
	const inFrame = window.top !== window;

	// Nothing is done on a page without a sign of a pop-up: a known consent tool, or a box over the page about cookies.
	// (Not a search through the whole page: that took a TV 40 ms each time.)
	const NAME = /cookie|consent|gdpr|onetrust|didomi|usercentrics|sp_message|qc-cmp|cmp-?(box|wrapper|container|banner|root|ui)|kakor|samtyck|truste|iubenda|osano|cc-window|moove|cky-|privacy-|axeptio|klaro/i;
	const named = (el) => NAME.test(el.id + ' ' + (typeof el.className === 'string' ? el.className : ''));
	const WORDS = /cookies?\b|\bkakor|samtyck|consent|gdpr|informationskaps/i;
	const ABOUT = /\b(cookies?|kakor)\b|samtyck|consent|informationskaps/i;
	const ANSWER = /accept|godk\u00e4nn|till\u00e5t|avvisa|neka|n\u00f6dv\u00e4ndig|agree|allow|reject|decline|\bok\b|okej|jag f\u00f6rst\u00e5r|got it|akzept|ablehn|akseptoi|hyv\u00e4ksy|godta|tillad/i;
	function hinted() {
		if (window.__tcfapi || window.__cmp || window.__gpp) return true;
		if (inFrame) return /consent|cmp|privacy|cookie|gdpr/i.test(location.href) || WORDS.test((document.title || '') + ' ' + ((document.body && document.body.textContent) || '').slice(0, 4000));
		let n = 0;
		for (const el of document.body.children) {
			if (named(el)) return true;
			for (const c of el.children) if (named(c)) return true; else if (++n > 300) break;
			if (++n > 300) break;
		}
		return !!document.querySelector('ytd-consent-bump-v2-lightbox') || boxes().some((el) => named(el) || isConsent(el));
	}

	const small = () => inFrame && (innerWidth < 120 || innerHeight < 60); // tracking pixels (asked when it looks: at the start no frame has a size yet)
	let started = false;
	let done = false;
	function start() {
		if (started) return;
		started = true;
		let ac = null;
		const send = (m) => {
			if (m.type === 'optOutResult' || m.type === 'optInResult') {
				if (m.result) done = true;
				else setTimeout(putAway, 600);
			}
			if (m.type === 'autoconsentDone') done = true;
			return Promise.resolve();
		};
		try {
			// In two steps: started from its constructor it would run before it is ready.
			ac = new (LIBRARY())(send);
			ac.receiveMessageCallback({ type: 'initResp', config: {
				enabled: true,
				autoAction: MODE === 'accept' ? 'optIn' : 'optOut',
				isMainWorld: true,
				enablePrehide: true,
				enableCosmeticRules: true,
				enableGeneratedRules: false,
				enableHeuristicDetection: true,
				heuristicMode: 'tier2',
				enablePopupMutationObserver: true,
				detectMultipleCmps: true,
				detectRetries: 10,
				detectionBatchSize: 20,
				prehideTimeout: 2500,
			}, rules: { autoconsent: [], compact: RULES() } }).catch(() => setTimeout(putAway, 1500));
		} catch (e) {
			setTimeout(putAway, 1500);
		}
		return ac;
	}

	// ── What nobody could answer: out of the way ────────────────────────────────────────────
	// A box over the page that is about cookies and has a button. It is hidden, and the page can be scrolled again.
	function boxes() {
		const out = [];
		const w = innerWidth, h = innerHeight;
		const seen = new Set();
		for (const [x, y] of [[.5, .5], [.5, .95], [.5, .05], [.1, .95], [.9, .95], [.5, .75], [.5, .25]]) {
			for (let el = document.elementFromPoint(w * x, h * y); el && el !== document.body && el !== document.documentElement; el = el.parentElement) {
				if (seen.has(el)) break;
				seen.add(el);
				const p = getComputedStyle(el).position;
				if (p === 'fixed' || p === 'sticky' || el.tagName === 'DIALOG' || el.getAttribute('role') === 'dialog') out.push(el);
			}
		}
		return out;
	}
	const FRAME = /consent|sp_message|cmp|privacy-mgmt|trustarc|cookie/i;
	function isConsent(el) {
		// A frame from a consent tool: its text is out of reach from here.
		if (!inFrame && (named(el) || FRAME.test(el.id)) && el.querySelector('iframe')) return true;
		if (!ABOUT.test((el.textContent || '').slice(0, 20000))) return false;
		const t = (el.innerText || '').trim();
		if (t.length < 20 || t.length > 6000 || !ABOUT.test(t) || !ANSWER.test(t)) return false;
		// (Some sites keep their whole page in a fixed box: there is nothing beside it then.)
		if (!inFrame && document.body.innerText.trim().length - t.length < 100) return false;
		// Not the page itself in a fixed box, and not a box to sign in or pay.
		return !el.querySelector('input[type=password],video,main,article') && el.querySelectorAll('a,button,[role=button],input[type=button],input[type=submit]').length > 0;
	}
	// The buttons themselves, where the library has no answer (it reads buttons only on the page, not in frames; and it leaves
	// "accept or subscribe" alone, which would leave the pop-up there).
	const NO = /^(avvisa|neka|avb\u00f6j|endast n\u00f6dv|bara n\u00f6dv|till\u00e5t (bara|endast) n\u00f6dv|forts\u00e4tt utan|nej|reject|decline|deny|refuse|only (necessary|essential)|(strictly )?(necessary|essential)( cookies)? only|use necessary|continue without|disagree|ablehnen|alle(s)? ablehnen|nur (notwendige|erforderliche)|avvis|afvis|kun n\u00f8dvendige|bare n\u00f8dvendige|hylk\u00e4|kiell|vain v\u00e4ltt|tout refuser|refuser|continuer sans|rechazar|rifiuta|weiger)/i;
	const YES = /^(godk\u00e4nn|acceptera|till\u00e5t|samtyck|jag (godk|accept|f\u00f6rst|samtyck)|ok(ej)?$|ok(ej)?[ ,!]|forts\u00e4tt$|accept|agree|i (agree|accept|understand)|allow|got it|yes|continue$|akzept|alle(s)? akzept|zustimmen|einverstanden|godta|godkend|tillad|aksepter|jeg (godtar|forst|accept)|hyv\u00e4ksy|salli|tout accepter|accepter|j'accepte|aceptar|accetta|accepteer|akkoord)/i;
	const label = (b) => (b.value || b.innerText || b.getAttribute('aria-label') || b.title || '').trim().replace(/\s+/g, ' ');
	function press(root) {
		const all = [...root.querySelectorAll('button,a,[role=button],input[type=button],input[type=submit]')].filter((b) => {
			const r = b.getBoundingClientRect();
			const t = label(b);
			return r.width > 8 && r.height > 8 && t.length > 0 && t.length < 60 && !/^https?:/i.test(b.getAttribute('href') || '');
		});
		for (const words of MODE === 'accept' ? [YES, NO] : [NO, YES]) {
			const b = all.find((x) => words.test(label(x)));
			if (b) {
				b.click();
				return true;
			}
		}
		return false;
	}
	function pressInFrame() {
		if (done || !document.body || !ABOUT.test(document.body.innerText || '')) return;
		if (press(document.body)) done = true;
	}

	// (Whatever the library said: "done" can mean that a frame should have answered.)
	let pressed = false;
	let away = false;
	function putAway() {
		if (away || inFrame) return;
		// The library makes some boxes see-through while it works, and forgets them when nobody answers: the page stays locked.
		for (const st of document.querySelectorAll('style#autoconsent-prehide')) st.remove();
		const found = boxes().filter(isConsent);
		if (!found.length) {
			// The library hid it by itself: the dark layer and the lock may still be there.
			if (document.querySelector('style#autoconsent-css-rules')) unlock();
			return;
		}
		if (!pressed) {
			pressed = true;
			if (found.some(press)) {
				setTimeout(putAway, 1500); // still there after that: out of the way
				return;
			}
		}
		for (const el of found) el.style.setProperty('display', 'none', 'important');
		away = true;
		unlock();
	}
	/** The dark layer behind the pop-up, and the lock on scrolling. */
	function unlock() {
		const mid = document.elementFromPoint(innerWidth / 2, innerHeight / 2);
		if (boxes().some((el) => el.contains(mid) && (el.innerText || '').trim().length > 20 && el.querySelector('button,input'))) return; // another box is open
		for (const el of boxes()) {
			const r = el.getBoundingClientRect();
			if (r.width >= innerWidth * .95 && r.height >= innerHeight * .95 && !(el.innerText || '').trim() && !el.querySelector('img,video,iframe,canvas')) el.style.setProperty('display', 'none', 'important');
		}
		for (const el of [document.documentElement, document.body]) {
			const s = getComputedStyle(el);
			if (s.overflowY === 'hidden' || s.overflowY === 'clip') el.style.setProperty('overflow', 'auto', 'important');
			if (s.position === 'fixed') el.style.setProperty('position', 'static', 'important');
		}
	}

	// Pop-ups come with the page or up to a few seconds later.
	const times = [0, 400, 1200, 2500, 5000, 9000];
	const t0 = Date.now();
	function look() {
		if (started) return;
		if (document.body && !small() && hinted()) {
			start();
			// (The library had its chance by then.)
			for (const t of inFrame ? [1800, 4000, 8000] : [6000, 12000]) setTimeout(inFrame ? pressInFrame : putAway, t);
			return;
		}
		const next = times.find((t) => t > Date.now() - t0);
		if (next) setTimeout(look, next - (Date.now() - t0));
	}
	if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', () => { look(); }, { once: true });
	else look();
})();
