// Tests Loltab's page scripts (assets/content/) in headless Chromium, with a pretend Loltab app
// answering their messages the way PageChannel.kt does.
//   node test/content-test.mjs
import { readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const require = createRequire(import.meta.url);
let chromium;
try {
	({ chromium } = require('playwright'));
} catch (e) {
	({ chromium } = require(process.env.PLAYWRIGHT_PATH || '/opt/npm-tools/node_modules/playwright'));
}

const root = join(dirname(fileURLToPath(import.meta.url)), '..');
const content = join(root, 'android/app/src/main/assets/content');
const pageScript = readFileSync(join(content, 'loltab.js'), 'utf8').replace('/*GENERIC*/[]', JSON.stringify(['div[id^="div-gpt-ad"]', 'a[href*="doubleclick.net/"]']));
const ytScript = readFileSync(join(content, 'youtube.js'), 'utf8');

// The pretend app: a `loltabPage` object like WebView's message listener gives pages.
const fakeApp = `
window.__sent = [];
(function(){
  var listeners = [];
  function reply(o){ setTimeout(function(){ listeners.forEach(function(l){ l({data: JSON.stringify(o)}); }); }, 5); }
  window.loltabPage = {
    postMessage: function(text){
      var m = JSON.parse(text); window.__sent.push(m);
      if (m.type === 'cosmetic') reply({id: m.id, off: false, hide: ['.site-ad', '#sponsored-box'], unhide: ['a[href*="doubleclick.net/"]'], generic: true, all: m.all ? ['div[data-ad]'] : undefined});
      if (m.type === 'generic') reply({id: m.id, selectors: m.keys.filter(function(k){ return k === '.ad-banner' || k === '#ad-160'; })});
      if (m.type === 'ytConfig') reply({id: m.id, ytAds: true, hideShorts: false, sponsorBlock: true, sbToast: true, sbMarkers: true,
        sbCategories: {sponsor:'skip', selfpromo:'skip', interaction:'skip', intro:'skip', outro:'show', preview:'show', music_offtopic:'skip', filler:'off'}});
      if (m.type === 'sponsor' && m.videoId === 'bbbbbbbbbbb') reply({id: m.id, segments: []});
      else if (m.type === 'sponsor') reply({id: m.id, segments: [
        {category:'intro', actionType:'skip', start: 2, end: 9, uuid:'i1'},
        {category:'sponsor', actionType:'skip', start: 30, end: 75, uuid:'s1'},
        {category:'sponsor', actionType:'mute', start: 80, end: 100, uuid:'q1'},
        {category:'outro', actionType:'skip', start: 110, end: 120, uuid:'o1'}]});
    },
    addEventListener: function(t, l){ if (t === 'message') listeners.push(l); }
  };
})();`;

let failures = 0;
function check(name, ok, detail) {
	console.log((ok ? 'ok   ' : 'FAIL ') + name + (ok || detail === undefined ? '' : '  → ' + JSON.stringify(detail)));
	if (!ok) failures++;
}

const browser = await chromium.launch({ executablePath: process.env.CHROME || undefined });
try {
	// ── loltab.js on an ordinary news page ─────────────────────────────────────────────────
	{
		const ctx = await browser.newContext();
		const page = await ctx.newPage();
		await page.addInitScript(fakeApp);
		await page.addInitScript(pageScript);
		await page.route('https://news.example/**', (r) =>
			r.fulfill({
				contentType: 'text/html',
				body: `<!doctype html><html><head></head><body>
				<article id="story">Real story</article>
				<div id="div-gpt-ad-123">generic ad</div>
				<div class="site-ad">site ad</div>
				<div id="sponsored-box">site ad 2</div>
				<div class="ad-banner">keyed ad</div>
				<a href="https://ad.doubleclick.net/x">unhidden on this site</a>
				<div class="article ok">keep me</div>
				<script>setTimeout(function(){ var d=document.createElement('div'); d.id='ad-160'; d.textContent='late ad'; document.body.appendChild(d); }, 300);</script>
				</body></html>`,
			})
		);
		await page.goto('https://news.example/');
		await page.waitForTimeout(900);
		const vis = await page.evaluate(() => {
			const v = (sel) => {
				const el = document.querySelector(sel);
				return el ? getComputedStyle(el).display !== 'none' : null;
			};
			return {
				story: v('#story'), gpt: v('#div-gpt-ad-123'), site: v('.site-ad'), site2: v('#sponsored-box'),
				keyed: v('.ad-banner'), late: v('#ad-160'), unhidden: v('a[href*="doubleclick"]'), keep: v('.article'),
			};
		});
		check('page: the story stays', vis.story === true, vis);
		check('page: generic rule hides div-gpt-ad', vis.gpt === false, vis);
		check('page: site rules hide .site-ad and #sponsored-box', vis.site === false && vis.site2 === false, vis);
		check('page: class rule (.ad-banner) hides', vis.keyed === false, vis);
		check('page: element added later (#ad-160) hides', vis.late === false, vis);
		check('page: #@# exception keeps the link', vis.unhidden === true, vis);
		check('page: normal content stays', vis.keep === true, vis);
		await ctx.close();
	}

	// ── loltab.js: a script made before the lists were ready, an old WebView, a long page ──
	{
		const plainScript = readFileSync(join(content, 'loltab.js'), 'utf8');
		const open = async (scripts, body, options) => {
			const ctx = await browser.newContext(options);
			const page = await ctx.newPage();
			const errors = [];
			page.on('pageerror', (e) => errors.push(e.message));
			for (const s of [fakeApp, ...scripts]) await page.addInitScript(s);
			await page.route('https://news.example/**', (r) => r.fulfill({ contentType: 'text/html', body: `<!doctype html><html><head></head><body>${body}</body></html>` }));
			await page.goto('https://news.example/list?page=2');
			return { ctx, page, errors };
		};
		const shown = (page, sel) => page.evaluate((s) => getComputedStyle(document.querySelector(s)).display !== 'none', sel);

		let t = await open([plainScript], '<div data-ad>ad</div>');
		await t.page.waitForTimeout(500);
		check('page: script without the lists gets the rules for every site with its answer', !(await shown(t.page, '[data-ad]')));
		const asked = await t.page.evaluate(() => window.__sent.find((m) => m.type === 'cosmetic'));
		check('page: the path is sent along (for exceptions like bing.com/search?)', asked.path === '/list?page=2' && asked.all === true, asked);
		await t.ctx.close();

		t = await open(['delete Document.prototype.adoptedStyleSheets;', pageScript], '<div id="div-gpt-ad-1">ad</div>');
		await t.page.waitForTimeout(500);
		check('page: old WebView, script before the page has any element', !(await shown(t.page, '#div-gpt-ad-1')) && !t.errors.length, t.errors);
		await t.ctx.close();

		t = await open([pageScript], '<i class="x"></i>'.repeat(9000) + '<div class="ad-banner">ad</div>');
		await t.page.waitForTimeout(1200);
		check('page: an ad after 9000 other elements hides', !(await shown(t.page, '.ad-banner')));
		await t.ctx.close();

		t = await open([pageScript], `<div><p>It is better in the app</p><button onclick="window.__browser = 1"><span>Continue</span> <b>in browser</b></button></div>
			<button onclick="window.__pay = 1">Continue to payment</button>`);
		await t.page.waitForTimeout(400);
		const app = await t.page.evaluate(() => ({ browser: window.__browser, pay: window.__pay }));
		check('page: "app or browser?" is answered with the browser, other buttons are left alone', app.browser === 1 && !app.pay, app);
		await t.ctx.close();

		// TV: two OKs on a video = full screen; the remote's media keys.
		t = await open([pageScript.replace('/*TV*/false', 'true')], '<div id="box" style="width:400px;height:300px"><video style="width:400px;height:300px"></video></div>', { hasTouch: true });
		await t.page.evaluate(() => {
			const v = document.querySelector('video');
			let at = 50, paused = true;
			Object.defineProperty(v, 'duration', { get: () => 120 });
			Object.defineProperty(v, 'currentTime', { get: () => at, set: (x) => { at = x; } });
			Object.defineProperty(v, 'paused', { get: () => paused });
			v.play = () => { paused = false; return Promise.resolve(); };
			v.pause = () => { paused = true; };
		});
		const keys = await t.page.evaluate(() => ['toggle', '10', '-10', 'toggle', 'other'].map((k) => window.__loltabMedia(k)));
		check('tv: media keys play, jump and pause', keys.join() === 'r|50|120,r|60|120,r|50|120,p|50|120,', keys);
		await t.page.touchscreen.tap(200, 150);
		await t.page.waitForTimeout(600);
		const once = await t.page.evaluate(() => !!document.fullscreenElement);
		await t.page.touchscreen.tap(200, 150);
		await t.page.touchscreen.tap(200, 150);
		await t.page.waitForTimeout(500);
		const twice = await t.page.evaluate(() => document.fullscreenElement && document.fullscreenElement.id);
		check('tv: one OK does nothing special, two OKs put the video in full screen', !once && twice === 'box', { once, twice });
		await t.ctx.close();
	}

	// ── youtube.js on a pretend YouTube watch page ─────────────────────────────────────────
	{
		const ctx = await browser.newContext();
		const page = await ctx.newPage();
		await page.addInitScript(fakeApp);
		await page.addInitScript(ytScript);
		await page.route('https://www.youtube.com/**', (r) =>
			r.fulfill({
				contentType: 'text/html',
				body: `<!doctype html><html><head></head><body>
				<script>var ytInitialPlayerResponse = {videoDetails:{videoId:'abcdefghijk'}, adPlacements:[{a:1}], playerAds:[{b:2}], adSlots:[{c:3}]};</script>
				<script>var ytInitialData = {contents:{items:[{richItemRenderer:{content:{adSlotRenderer:{}}}},{richItemRenderer:{content:{videoRenderer:{videoId:'x'}}}},{promotedSparklesWebRenderer:{}}]}};</script>
				<div id="movie_player" class="html5-video-player"><div class="ytp-progress-bar" style="position:relative;height:4px;width:600px"></div><video></video></div>
				<ytd-ad-slot-renderer id="feedad">ad card</ytd-ad-slot-renderer>
				</body></html>`,
			})
		);
		await page.goto('https://www.youtube.com/watch?v=abcdefghijk');
		await page.waitForTimeout(300);
		const r = await page.evaluate(() => {
			const parsed = JSON.parse('{"playerResponse":{"adPlacements":[1],"streamingData":{}},"adSlots":[2]}');
			return {
				initial: Object.keys(window.ytInitialPlayerResponse).sort(),
				feed: window.ytInitialData.contents.items.length,
				parsedHasAds: 'adPlacements' in parsed.playerResponse || 'adSlots' in parsed,
				parsedKeeps: 'streamingData' in parsed.playerResponse,
				parseLooksNative: JSON.parse.toString().includes('[native code]'),
				adCardHidden: getComputedStyle(document.getElementById('feedad')).display === 'none',
			};
		});
		check('youtube: ad lists removed from ytInitialPlayerResponse', r.initial.join() === 'videoDetails', r);
		check('youtube: ad cards removed from ytInitialData (1 video left)', r.feed === 1, r);
		check('youtube: JSON.parse answers lose their ads, keep the rest', !r.parsedHasAds && r.parsedKeeps, r);
		check('youtube: JSON.parse still looks native', r.parseLooksNative, r);
		check('youtube: leftover ad elements hidden', r.adCardHidden, r);

		// SponsorBlock: a pretend video whose time we move by hand.
		await page.evaluate(() => {
			const v = document.querySelector('video');
			let t = 0;
			Object.defineProperty(v, 'duration', { get: () => 120 });
			Object.defineProperty(v, 'currentTime', { get: () => t, set: (x) => { t = x; } });
			window.__setTime = (x) => { t = x; v.dispatchEvent(new Event('timeupdate')); return t; };
		});
		await page.waitForTimeout(1600); // the 700 ms tick loads the segments
		const sb = await page.evaluate(() => {
			const afterIntro = window.__setTime(3);
			const afterSponsor = window.__setTime(31);
			const toast = document.querySelector('.loltab-toast');
			const inOutro = window.__setTime(112);
			const pill = document.querySelector('.loltab-pill');
			const markers = document.querySelectorAll('.loltab-sb-markers > div').length;
			const sent = window.__sent.filter((m) => m.type === 'stat' && m.key === 'sponsor').length;
			const asked = window.__sent.find((m) => m.type === 'sponsor');
			return {
				afterIntro, afterSponsor, inOutro, toast: toast && toast.textContent, pill: pill && pill.textContent,
				markers, sent, askedFor: asked && asked.videoId, cats: asked && asked.categories,
			};
		});
		check('sponsorblock: asked for this video', sb.askedFor === 'abcdefghijk', sb);
		check('sponsorblock: "filler" (off) not asked for', sb.cats && !sb.cats.includes('filler'), sb);
		check('sponsorblock: intro skipped (3 s → 9 s)', sb.afterIntro === 9, sb);
		check('sponsorblock: sponsor skipped (31 s → 75 s)', sb.afterSponsor === 75, sb);
		check('sponsorblock: toast says what was skipped', /Skipped sponsor/.test(sb.toast || ''), sb);
		check('sponsorblock: end cards only marked, with a Skip button', sb.inOutro === 112 && /Skip end cards/.test(sb.pill || ''), sb);
		check('sponsorblock: markers drawn on the timeline', sb.markers === 4, sb);
		check('sponsorblock: skips counted for the stats', sb.sent === 2, sb);
		const clicked = await page.evaluate(() => {
			document.querySelector('.loltab-pill').click();
			return document.querySelector('video').currentTime;
		});
		check('sponsorblock: the Skip button jumps to the end of the part', clicked === 120, clicked);

		// An ad that slipped through: muted and fast-forwarded.
		const ad = await page.evaluate(async () => {
			const p = document.getElementById('movie_player');
			const v = p.querySelector('video');
			v.muted = false;
			window.__setTime(5);
			p.classList.add('ad-showing');
			await new Promise((r) => setTimeout(r, 600));
			const during = { muted: v.muted, rate: v.playbackRate, time: v.currentTime };
			p.classList.remove('ad-showing');
			await new Promise((r) => setTimeout(r, 600));
			return { during, after: { muted: v.muted, rate: v.playbackRate } };
		});
		check('youtube: a showing ad is muted and run to its end', ad.during.muted && ad.during.rate === 16 && ad.during.time > 119, ad);
		check('youtube: sound and speed come back after the ad', ad.after.muted === false && ad.after.rate === 1, ad);

		// On to the next video from the middle of a muted part: the old video's parts must not touch it.
		const next = await page.evaluate(async () => {
			const v = document.querySelector('video');
			window.__setTime(85);
			const inside = v.muted;
			history.pushState({}, '', '/watch?v=bbbbbbbbbbb');
			const start = window.__setTime(3);
			await new Promise((r) => setTimeout(r, 1200));
			return { inside, start, muted: v.muted, marks: document.querySelectorAll('.loltab-sb-markers > div').length };
		});
		check('sponsorblock: the next video starts at its start, with sound and without old marks', next.inside && next.start === 3 && !next.muted && !next.marks, next);
		await ctx.close();
	}
} finally {
	await browser.close();
}
console.log(failures ? `\n${failures} FAILED` : '\nAll content script tests passed');
process.exit(failures ? 1 : 0);
