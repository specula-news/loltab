// Page size (Settings › Sites & size): the page really shrinks at 50 % and grows at 200 %, on a mobile-friendly page,
// a desktop page without a viewport tag, and a page that sets its viewport late. Chrome's phone mode handles the
// viewport like Android's WebView does (a page is fitted to the screen's width).
import { createRequire } from 'node:module';
import { readFileSync } from 'node:fs';
import http from 'node:http';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
const require = createRequire(import.meta.url);
const { chromium } = require('playwright');
const here = dirname(fileURLToPath(import.meta.url));
const script = readFileSync(join(here, '../android/app/src/main/assets/content/size.js'), 'utf8');
const srv = http.createServer((q, r) => { try { r.end(readFileSync(join(here, 'size', q.url.split('?')[0].replace(/^\//, '')))); } catch { r.statusCode = 404; r.end(); } }).listen(8811);
const b = await chromium.launch(process.env.CHROME ? { executablePath: process.env.CHROME } : {});
let fails = 0;
for (const page of ['dev.html', 'desk.html', 'late.html']) {
	const px = {}, row = [];
	for (const z of [50, 100, 200]) {
		const ctx = await b.newContext({ viewport: { width: 960, height: 540 }, deviceScaleFactor: 2, isMobile: true, hasTouch: true });
		const p = await ctx.newPage();
		await p.addInitScript(script.replace('/*CFG*/{}', JSON.stringify({ all: z, sites: {} })));
		await p.goto('http://127.0.0.1:8811/' + page);
		await p.waitForTimeout(900);
		px[z] = await p.evaluate(() => Math.round(document.getElementById('b').getBoundingClientRect().width * visualViewport.scale));
		row.push(`${z}%: ${px[z]}px`);
		await ctx.close();
	}
	const ok = px[50] < px[100] * 0.6 && px[200] > px[100] * 1.6;
	if (!ok) fails++;
	console.log((ok ? '  ✓ ' : '  ✗ ') + page + '  ' + row.join('  '));
}
await b.close();
srv.close();
console.log(fails ? `FAILED: ${fails}` : 'All page size tests passed');
process.exit(fails ? 1 : 0);
