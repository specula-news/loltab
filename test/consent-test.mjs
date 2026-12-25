// Tests consent.js (cookie pop-ups) on made-up pages: a click on "no", on "yes" where there is no "no", and what has no button.
//   node test/consent-test.mjs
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
const source = readFileSync(join(root, 'android/app/src/main/assets/content/consent.js'), 'utf8');
const make = (mode = 'reject', off = []) => source.replace('/*MODE*/reject', mode).replace('/*OFF*/', off.join(' '));
if (!source.includes('/*MODE*/reject') || !source.includes('/*OFF*/')) throw new Error('no place for the choice in consent.js');

let failures = 0;
function check(name, ok, detail) {
	console.log((ok ? 'ok   ' : 'FAIL ') + name + (ok || detail === undefined ? '' : '  → ' + JSON.stringify(detail)));
	if (!ok) failures++;
}
const TEXT = '<article><h1>Nyheter</h1>' + '<p>En vanlig text om vädret och tåget till Göteborg.</p>'.repeat(80) + '</article><footer><a href="/kakor">Om cookies</a></footer>';
const page = (extra, style = '') => `<!doctype html><html><head><meta charset="utf-8"><title>Tidningen</title><style>body{margin:20px;font:16px sans-serif}.fix{position:fixed;left:0;right:0;bottom:0;background:#fff;border-top:2px solid #000;padding:20px;z-index:9999}.mid{position:fixed;left:20%;top:20%;width:60%;background:#fff;padding:30px;z-index:9999}.dark{position:fixed;inset:0;background:rgba(0,0,0,.6);z-index:9998}${style}</style></head><body>${extra}${TEXT}</body></html>`;
const button = (id, t, gone = 'box') => `<button id="${id}" onclick="window.hit='${id}';document.getElementById('${gone}').remove();document.querySelector('.dark')?.remove();document.body.style.overflow=''">${t}</button>`;
const PAGES = {
	'own-sv': page(`<div id="box" class="fix"><p>Vi använder cookies för att förbättra din upplevelse och för att visa anpassade annonser. Läs mer i vår cookiepolicy.</p>${button('yes', 'Godkänn alla cookies')} ${button('no', 'Endast nödvändiga')}</div>`),
	'own-sv-late': page(`<script>setTimeout(function(){var d=document.createElement('div');d.id='box';d.className='mid cookie-dialog';d.setAttribute('role','dialog');d.innerHTML='<h2>Vi värnar om din integritet</h2><p>Vi och våra partners lagrar cookies på din enhet och behandlar personuppgifter för anpassade annonser.</p>'+${JSON.stringify(button('yes', 'Acceptera alla') + button('no', 'Avvisa alla'))};document.body.appendChild(d);},1800)</script>`),
	'only-yes': page(`<div id="box" class="fix"><p>Den här webbplatsen använder cookies. Genom att fortsätta godkänner du vår användning av cookies.</p>${button('yes', 'Jag förstår')}</div>`),
	'onetrust': page(`<div id="onetrust-consent-sdk"><div class="onetrust-pc-dark-filter dark"></div><div id="onetrust-banner-sdk" class="fix" role="dialog" style="display:block"><div id="onetrust-policy-text">We use cookies to personalise content and ads. By clicking Accept All Cookies you agree to the storing of cookies on your device.</div><button id="onetrust-accept-btn-handler" onclick="window.hit='yes';document.getElementById('onetrust-consent-sdk').remove()">Accept All Cookies</button><button id="onetrust-reject-all-handler" onclick="window.hit='no';document.getElementById('onetrust-consent-sdk').remove()">Reject All</button></div></div>`),
	'cookiebot': page(`<div id="CybotCookiebotDialog" class="mid" role="dialog"><p>This website uses cookies. We use cookies to personalise content and ads, to provide social media features and to analyse our traffic.</p><button id="CybotCookiebotDialogBodyButtonDecline" onclick="window.hit='no';document.getElementById('CybotCookiebotDialog').remove()">Deny</button><button id="CybotCookiebotDialogBodyLevelButtonLevelOptinAllowAll" onclick="window.hit='yes';document.getElementById('CybotCookiebotDialog').remove()">Allow all</button></div>`),
	'stuck': page(`<div class="dark"></div><div id="box" class="mid"><h2>Cookies</h2><p>Vi använder cookies för statistik och marknadsföring. Välj hur du vill att vi hanterar kakor på vår webbplats.</p><a href="#" onclick="return false">Godkänn i appen</a></div>`, 'body{overflow:hidden}'),
	'frame': page(`<div class="dark"></div><div id="sp_message_container_1" class="mid" style="height:300px"><iframe id="sp_message_iframe_1" src="https://cmp.other.example/sp" style="width:100%;height:100%;border:0"></iframe></div><script>addEventListener('message',function(e){if(e.data&&e.data.hit){window.hit=e.data.hit;document.getElementById('sp_message_container_1').remove();document.querySelector('.dark').remove()}})</script>`),
	'frame-stuck': page(`<div class="dark"></div><div id="sp_message_container_2" class="mid" style="height:300px"><iframe src="https://cmp.other.example/nobuttons" style="width:100%;height:100%;border:0"></iframe></div>`, 'body{overflow:hidden}'),
	'app': '<!doctype html><title>App</title><style>body{overflow:hidden}</style><div id="box" style="position:fixed;inset:0"><header>Karta <button>OK</button></header><p>Sök en plats på kartan.</p><a href="#">Om cookies</a></div>',
	'none': page(''),
	'login': page(`<div class="dark"></div><div id="box" class="mid" role="dialog"><h2>Logga in</h2><p>Logga in för att läsa vidare. Vi använder cookies för inloggningen.</p><input type="email"><input type="password"><button id="yes" onclick="window.hit='login'">OK</button></div>`),
	'shop': page(`<div id="box" class="fix"><p>Lägg till kakor och bullar i varukorgen? Vi har nybakade kakor varje dag.</p>${button('yes', 'Lägg i varukorgen')} ${button('no', 'Nej tack')}</div>`),
};
const browser = await chromium.launch({ executablePath: process.env.CHROME || undefined });
async function open(name, mode, off, wait) {
	const ctx = await browser.newContext({ viewport: { width: 1280, height: 720 } });
	const p = await ctx.newPage();
	const errors = [];
	p.on('pageerror', (e) => errors.push(String(e)));
	await p.addInitScript(make(mode, off));
	await p.route('**/*', (r) => {
		const u = new URL(r.request().url());
		if (u.pathname === '/sp') return r.fulfill({ contentType: 'text/html', body: `<!doctype html><meta charset="utf-8"><title>SP Consent Message</title><div class="message type-modal" role="dialog"><h2>Vi bryr oss om din integritet</h2><p>Vi och våra 800 partners använder cookies för att lagra information på din enhet och visa anpassade annonser.</p><button class="message-button" title="Godkänn alla" onclick="parent.postMessage({hit:'yes'},'*')">Godkänn alla</button><button class="message-button" title="Neka alla" onclick="parent.postMessage({hit:'no'},'*')">Neka alla</button></div>` });
		if (u.pathname === '/nobuttons') return r.fulfill({ contentType: 'text/html', body: '<!doctype html><title>x</title><p>Something without buttons</p>' });
		return r.fulfill({ contentType: 'text/html', body: PAGES[u.pathname.slice(1)] || '' });
	});
	await p.goto('https://tidningen.example/' + name);
	const t0 = Date.now();
	let s;
	while (true) {
		s = await p.evaluate(() => {
			const seen = (sel) => [...document.querySelectorAll(sel)].some((b) => b.getBoundingClientRect().height > 0 && getComputedStyle(b).opacity !== '0' && getComputedStyle(b).visibility !== 'hidden');
			return { hit: window.hit, box: seen('#box,#onetrust-banner-sdk,#CybotCookiebotDialog,[id^=sp_message_container]'), dark: seen('.dark'), scroll: getComputedStyle(document.body).overflowY !== 'hidden' };
		});
		if (process.env.TRACE) console.log(name, Date.now() - t0, JSON.stringify(s));
		if (Date.now() - t0 > wait || s.hit || (!s.box && !s.dark && s.scroll && Date.now() - t0 > 2500 && name !== 'own-sv-late')) break;
		await p.waitForTimeout(100);
	}
	s.ms = Date.now() - t0;
	s.errors = errors;
	await ctx.close();
	return s;
}
try {
	for (const [name, want] of [['own-sv', 'no'], ['own-sv-late', 'no'], ['only-yes', 'yes'], ['onetrust', 'no'], ['cookiebot', 'no'], ['frame', 'no']]) {
		const s = await open(name, 'reject', [], 12000);
		check(`${name}: answered "${want}" after ${s.ms} ms`, s.hit === want && !s.box && !s.errors.length, s);
	}
	const y = await open('onetrust', 'accept', [], 9000);
	check('set to say yes: yes', y.hit === 'yes', y);
	const st = await open('stuck', 'reject', [], 16000);
	check('no button for it: put away, and the page scrolls', !st.box && !st.dark && st.scroll && !st.hit, st);
	const fs = await open('frame-stuck', 'reject', [], 16000);
	check('a frame nobody could answer: put away, and the page scrolls', !fs.box && !fs.dark && fs.scroll, fs);
	const n = await open('none', 'reject', [], 3500);
	check('a page without one: nothing happens', !n.hit && n.scroll && !n.errors.length, n);
	const l = await open('login', 'reject', [], 15000);
	check('a box to sign in stays', l.box && !l.hit, l);
	const sh = await open('shop', 'reject', [], 15000);
	check('buns in a shop are not cookies', sh.box && !sh.hit, sh);
	const ap = await open('app', 'reject', [], 14000);
	check('a site that is one fixed box stays', ap.box && !ap.hit, ap);
	const o = await open('own-sv', 'reject', ['tidningen.example'], 4000);
	check('Shield off for the site: left alone', o.box && !o.hit, o);
} finally {
	await browser.close();
}
console.log(failures ? `\n${failures} FAILED` : '\nAll consent tests passed');
process.exit(failures ? 1 : 0);
