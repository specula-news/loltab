// Opens Loltab's own pages (assets/pages/) in headless Chromium with a pretend app behind them,
// checks they work, and saves screenshots in test/out/.
//   node test/pages-test.mjs
import { existsSync, mkdirSync, readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { dirname, extname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const require = createRequire(import.meta.url);
let chromium;
try {
	({ chromium } = require('playwright'));
} catch (e) {
	({ chromium } = require(process.env.PLAYWRIGHT_PATH || '/opt/npm-tools/node_modules/playwright'));
}
const root = join(dirname(fileURLToPath(import.meta.url)), '..');
const assets = join(root, 'android/app/src/main/assets');
const out = join(root, 'test/out');
mkdirSync(out, { recursive: true });

const types = { '.html': 'text/html', '.js': 'text/javascript', '.css': 'text/css', '.svg': 'image/svg+xml', '.ttf': 'font/ttf', '.png': 'image/png' };

const state = {
	version: '1.0.42',
	prefs: {
		theme: 'amber', uiScale: 100, clock: true, search: 'google', homePage: '', desktop: 'auto', textZoom: 100, restoreTabs: true,
		adblock: true, blockPopups: true, lists: { easylist: true, easyprivacy: true, peterlowe: true, swedish: true, urlhaus: true, cookies: false, annoyances: false, adguarddns: false },
		listsAuto: true, listsUpdated: 0, allow: ['example.org'], ytAds: true, hideShorts: false, sponsorBlock: true, sbToast: true, sbMarkers: true,
		sbCategories: { sponsor: 'skip', selfpromo: 'skip', interaction: 'skip', intro: 'skip', outro: 'show', preview: 'show', music_offtopic: 'skip', filler: 'off' },
		thirdPartyCookies: true, cursor: 'auto', cursorSpeed: 100, orientation: 'auto', autoUpdate: true,
		pageZoom: 100, siteZoom: { 'svtplay.se': 125, 'aftonbladet.se': 90 },
	},
	stats: { blocked: 18342, blockedToday: 1204, popups: 57, ytAds: 312, sponsors: 96, savedSeconds: 5520 },
	lists: [
		{ id: 'easylist', name: 'EasyList', about: 'The main list of ads, used by uBlock Origin and Adblock Plus', on: true },
		{ id: 'easyprivacy', name: 'EasyPrivacy', about: 'Trackers, analytics and other spying', on: true },
		{ id: 'swedish', name: "Frellwit's Swedish filter", about: 'Ads on Swedish sites (Aftonbladet, Expressen, Blocket…)', on: true },
		{ id: 'cookies', name: 'EasyList Cookie', about: 'Hides cookie banners', on: false },
	],
	blocker: { ready: true, networkRules: 115561, cosmeticRules: 26102 },
	favorites: [
		{ title: 'YouTube', url: 'https://www.youtube.com/' }, { title: 'Google', url: 'https://www.google.com/' },
		{ title: 'Wikipedia', url: 'https://www.wikipedia.org/' }, { title: 'Reddit', url: 'https://www.reddit.com/' },
		{ title: 'SVT Play', url: 'https://www.svtplay.se/' }, { title: 'GitHub', url: 'https://github.com/' },
	],
	update: { current: '1.0.42', latest: '1.0.43', newer: true, notes: 'Faster ad blocking on YouTube' },
	tv: true, touch: false,
	engines: [{ id: 'google', name: 'Google' }, { id: 'duckduckgo', name: 'DuckDuckGo' }],
	themes: [{ id: 'amber', name: 'Lolish amber' }, { id: 'glass', name: 'Glass' }, { id: 'purple', name: "Li'Server purple" }, { id: 'youtube', name: 'YouTube night' }],
	tabs: 3,
};

function fakeApp(s) {
	return `window.__calls = [];
	(function(){ var ls = []; var st = ${JSON.stringify(s)};
	window.loltabApp = { addEventListener: function(t,l){ ls.push(l); }, postMessage: function(text){
		var m = JSON.parse(text); window.__calls.push(m); var r = null;
		if (m.method === 'state') r = st;
		else if (m.method === 'history') r = [{url:'https://www.svtplay.se/video/1', title:'Rapport', time: Date.now()-3600e3}, {url:'https://www.youtube.com/watch?v=x', title:'Lolish video', time: Date.now()-90000e3}];
		else if (m.method === 'set') st.prefs[m.args.key] = m.args.value;
		else if (m.method === 'favorites') r = st.favorites;
		else if (m.method === 'updateServer') r = { own: '', host: 'server.example:5000', fromLolflix: true };
		else if (m.method === 'updateServer.set') r = { own: m.args.address, host: m.args.address, fromLolflix: false };
		setTimeout(function(){ ls.forEach(function(l){ l({data: JSON.stringify({id:m.id, ok:true, result:r})}); }); }, 5);
	} }; })();`;
}

let failures = 0;
function check(name, ok, detail) {
	console.log((ok ? 'ok   ' : 'FAIL ') + name + (ok || detail === undefined ? '' : '  → ' + JSON.stringify(detail)));
	if (!ok) failures++;
}

const browser = await chromium.launch();
async function open(page, file, viewport, s) {
	const ctx = await browser.newContext({ viewport, deviceScaleFactor: 1 });
	const p = await ctx.newPage();
	const errors = [];
	p.on('pageerror', (e) => errors.push(e.message));
	await p.addInitScript(fakeApp(s || state));
	await p.route('https://appassets.androidplatform.net/**', (r) => {
		const path = new URL(r.request().url()).pathname;
		const f = join(assets, path.replace(/^\/assets\//, ''));
		if (path.startsWith('/assets/') && existsSync(f)) return r.fulfill({ contentType: types[extname(f)] || 'application/octet-stream', body: readFileSync(f) });
		return r.fulfill({ status: 404, body: '' });
	});
	await p.goto('https://appassets.androidplatform.net/assets/pages/' + file);
	await p.waitForTimeout(500);
	return { p, ctx, errors };
}

try {
	// Home on a TV
	{
		const { p, ctx, errors } = await open('home', 'home.html', { width: 1920, height: 1080 });
		const r = await p.evaluate(() => ({
			tiles: document.querySelectorAll('.tile:not(.add)').length,
			sub: document.getElementById('sub').textContent,
			update: !document.getElementById('update').classList.contains('hidden'),
			focus: document.activeElement && document.activeElement.id,
			chips: document.querySelectorAll('.chip').length,
		}));
		check('home: 6 site tiles', r.tiles === 6, r);
		check('home: shows the blocked count', /18 342/.test(r.sub), r);
		check('home: update banner shown', r.update, r);
		check('home: TV starts on the search box', r.focus === 'q', r);
		check('home: six Shield counters', r.chips === 6, r);
		await p.keyboard.press('ArrowDown');
		await p.keyboard.press('ArrowDown');
		const f2 = await p.evaluate(() => document.activeElement.className);
		check('home: arrow keys move between buttons', /btn|tile/.test(f2), f2);
		await p.fill('#q', 'lolish');
		await p.press('#q', 'Enter');
		const go = await p.evaluate(() => window.__calls.filter((c) => c.method === 'go').pop());
		check('home: search goes to the app', go && go.args.input === 'lolish', go);
		check('home: no script errors', errors.length === 0, errors);
		await p.screenshot({ path: join(out, 'home-tv.png') });
		await ctx.close();
	}
	// Home on a phone, purple theme
	{
		const s = JSON.parse(JSON.stringify(state));
		s.tv = false;
		s.prefs.theme = 'purple';
		const { p, ctx, errors } = await open('home', 'home.html', { width: 412, height: 915 }, s);
		check('home phone: no script errors', errors.length === 0, errors);
		await p.screenshot({ path: join(out, 'home-phone-purple.png'), fullPage: true });
		await ctx.close();
	}
	// Settings on a TV: YouTube section
	{
		const { p, ctx, errors } = await open('settings', 'settings.html#youtube', { width: 1920, height: 1080 });
		const r = await p.evaluate(() => ({ title: document.querySelector('.panel h2').textContent, rows: document.querySelectorAll('.panel .srow').length }));
		check('settings: opens the YouTube section from the link', r.title === 'YouTube', r);
		check('settings: YouTube rows (5 switches + 8 categories)', r.rows === 13, r);
		// Change "Intro" from Skip to Only mark with → on the remote.
		const introRow = p.locator('.srow', { hasText: 'Intro animations' });
		await introRow.focus();
		await p.keyboard.press('ArrowRight');
		const set = await p.evaluate(() => window.__calls.filter((c) => c.method === 'set').pop());
		check('settings: → changes a SponsorBlock category', set && set.args.key === 'sbCategories' && set.args.value.intro === 'show', set);
		check('settings: no script errors', errors.length === 0, errors);
		await p.keyboard.press('ArrowLeft');
		await p.screenshot({ path: join(out, 'settings-youtube-tv.png') });
		await p.click('.navitem[data-id="adblock"]');
		await p.waitForTimeout(100);
		await p.screenshot({ path: join(out, 'settings-adblock-tv.png') });
		await ctx.close();
	}
	// Settings: Sites & size (page size for every site, each saved site's own size)
	{
		const { p, ctx, errors } = await open('settings', 'settings.html#sites', { width: 1920, height: 1080 });
		await p.waitForTimeout(150);
		const r = await p.evaluate(() => ({
			title: document.querySelector('.panel h2').textContent,
			rows: Array.from(document.querySelectorAll('.panel .srow')).map((x) => x.textContent.replace(/\s+/g, ' ').trim()),
		}));
		check('settings: Sites & size section', r.title === 'Sites & size', r.title);
		check('settings: every saved site has a size row (SVT Play at its own 125%)', r.rows.filter((x) => /‹/.test(x)).length >= 8 && r.rows.some((x) => /SVT Play.*125%/.test(x)), r.rows);
		check('settings: sites with a size but not saved are listed too', r.rows.some((x) => /aftonbladet\.se.*90%/.test(x)), r.rows);
		await p.locator('.srow', { hasText: 'Page size on every site' }).focus();
		await p.keyboard.press('ArrowRight');
		let set = await p.evaluate(() => window.__calls.filter((c) => c.method === 'set').pop());
		check('settings: → makes every site bigger (110%)', set && set.args.key === 'pageZoom' && set.args.value === 110, set);
		await p.locator('.srow', { hasText: 'SVT Play' }).focus();
		await p.keyboard.press('ArrowRight');
		set = await p.evaluate(() => window.__calls.filter((c) => c.method === 'set').pop());
		check('settings: → gives one site its own bigger size (SVT Play 150%)', set && set.args.key === 'siteZoom' && set.args.value['svtplay.se'] === 150 && set.args.value['aftonbladet.se'] === 90, set);
		check('settings: no script errors', errors.length === 0, errors);
		await p.screenshot({ path: join(out, 'settings-sites-tv.png') });
		await ctx.close();
	}
	// Settings: Updates & about › Update server (the Li'Server that Lolflix shares, or your own)
	{
		const { p, ctx, errors } = await open('settings', 'settings.html#about', { width: 1920, height: 1080 });
		await p.waitForTimeout(150);
		const row = p.locator('.srow', { hasText: 'Update server' });
		const t1 = await row.textContent();
		check('settings: Update server shows the Li’Server from Lolflix', /server\.example:5000, from Lolflix/.test(t1), t1);
		p.once('dialog', (d) => d.accept('mine.example'));
		await row.click();
		await p.waitForTimeout(150);
		const set = await p.evaluate(() => window.__calls.filter((c) => c.method === 'updateServer.set').pop());
		const t2 = await row.textContent();
		check('settings: typing your own Li’Server saves it', set && set.args.address === 'mine.example' && /Li.Server at mine\.example · GitHub as backup/.test(t2), { set, t2 });
		check('settings: no script errors', errors.length === 0, errors);
		await p.screenshot({ path: join(out, 'settings-about-tv.png') });
		await ctx.close();
	}
	// History, blocked page, error page
	for (const [file, name] of [['history.html', 'history'], ['blocked.html?u=https%3A%2F%2Fad.doubleclick.net%2Fclk&r=%7C%7Cad.doubleclick.net%5E', 'blocked'], ['error.html?u=https%3A%2F%2Fnope.invalid%2F&e=net%3A%3AERR_NAME_NOT_RESOLVED', 'error']]) {
		const { p, ctx, errors } = await open(name, file, { width: 1280, height: 720 });
		check(name + ': no script errors', errors.length === 0, errors);
		if (name === 'history') check('history: two entries', (await p.locator('.hitem').count()) === 2);
		await p.screenshot({ path: join(out, name + '.png') });
		await ctx.close();
	}
} finally {
	await browser.close();
}
console.log(failures ? `\n${failures} FAILED` : '\nAll page tests passed (screenshots in test/out)');
process.exit(failures ? 1 : 0);
