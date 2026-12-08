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
      if (m.type === 'cosmetic') reply({id: m.id, off: false, hide: ['.site-ad', '#sponsored-box'], unhide: ['a[href*="doubleclick.net/"]'], generic: true});
      if (m.type === 'generic') reply({id: m.id, selectors: m.keys.filter(function(k){ return k === '.ad-banner' || k === '#ad-160'; })});
      if (m.type === 'ytConfig') reply({id: m.id, ytAds: true, hideShorts: false, sponsorBlock: true, sbToast: true, sbMarkers: true,
        sbCategories: {sponsor:'skip', selfpromo:'skip', interaction:'skip', intro:'skip', outro:'show', preview:'show', music_offtopic:'skip', filler:'off'}});
      if (m.type === 'sponsor') reply({id: m.id, segments: [
        {category:'intro', actionType:'skip', start: 2, end: 9, uuid:'i1'},
        {category:'sponsor', actionType:'skip', start: 30, end: 75, uuid:'s1'},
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
		check('sponsorblock: markers drawn on the timeline', sb.markers === 3, sb);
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
		await ctx.close();
	}
} finally {
	await browser.close();
}
console.log(failures ? `\n${failures} FAILED` : '\nAll content script tests passed');
process.exit(failures ? 1 : 0);
