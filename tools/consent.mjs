// Makes android/app/src/main/assets/content/consent.js: the script that answers cookie pop-ups.
//   npm pack @duckduckgo/autoconsent@19.6.0 && tar xzf duckduckgo-autoconsent-*.tgz && npm install esbuild
//   node tools/consent.mjs <the unpacked "package" folder>
// The answering itself is DuckDuckGo's autoconsent (Mozilla Public License 2.0, https://github.com/duckduckgo/autoconsent).
// Of its rules only those for the common consent tools go in: the rest are for single sites, and what has no rule is
// answered by reading its buttons (it knows Swedish and thirty other languages). A TV has little to spare for each page.
import { build } from 'esbuild';
import { readFileSync, writeFileSync, mkdtempSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { tmpdir } from 'node:os';
import { fileURLToPath, pathToFileURL } from 'node:url';

const pkg = process.argv[2];
const root = join(dirname(fileURLToPath(import.meta.url)), '..');
const { encodeRules } = await import(pathToFileURL(join(pkg, 'dist/autoconsent.esm.js')).href);
const version = JSON.parse(readFileSync(join(pkg, 'package.json'), 'utf8')).version;
const COMMON = `AppConsent|abicart|adnuntius|amazon.com|askas|automattic-cmp-optout|avada-cookie-consent|axeptio|bigcommerce-consent-manager|bing.com|
borlabs|ccm19|civic-cookie-control|click.io|cloudflare-zaraz|common-gdpr-box|compricer|consent-studio|consentmanager-ncmp|consentmo|cookie-bar-eu|
cookie-law-info|cookie-law-info-legacy|cookie-notice-container|cookie-script|cookieconsent2|cookieconsent2-legacy|cookieconsent3|cookiefirst.com|
cookiehub|cookieinfo|Cookie Information Banner|cookiereports|cookietractor|cookieyes|cookieyes-legacy|dandomain|danskebank|didomi|dnb|Drupal|
dynamicweb|Ensighten|etsy|eu-cookie-compliance-banner|eu-cookie-compliance-legacy|EU Cookie Law|EZoic|fides|funding-choices|gemini.google.com|
godaddy-website-builder|google-consent-standalone|google-cookiebar|google-cookiechoices|google.com|gov.uk|handelsbanken|hmgroup-turbocookie|hubspot|
inmobi|iubenda|iubenda-ui-v2|jetpack-eu-cookie-law|jobindex|jollyroom|ketch|laravel-cookie-consent|linkedin.com|mediawiki-cookieconsent|microsoft.com|
mittanbud|Moove|nordicosupply|npo-ccm|opencmp|osano|pandectes|paypal-us|piwik-pro|polisen-se|PrimeBox CookieBar|quantcast|react-cookie-consent|
real-cookie-banner|region-kalmar-cookieconsent|schibsted-gdpr-banner|securiti-hybrid|setupad|shopify|shopware|shopware5|silktide|silktide-cookieconsent-v1|
Sirdata|sitevision|sitevision-iw-cookie|snigel|sourcepoint-top|squarespace-cookie-banner|squarespace-cookie-notice|steampowered.com|stockholm-stad|
stripchat.com|swedbank-ui-cookie-consent|tarteaucitron.js|Tealium|Termly|termsfeed|termsfeed3|transcend|truendo|TrustArc-newcm|typo3-cookieconsent|
usercentrics-api|webflow|webtoffee-cookie-consent|wix|WP Cookie Notice for GDPR|wp-gdpr-compliance|WPConsent|xenforo-cookie-consent|xenforo-cookie-notice|
youtube-desktop|youtube-mobile|axeptio-tcf|xvideos|xnxx-com|aylo-cookie-banner|twcc|tumblr-custom-domain-gdpr-banner|overleaf`.replace(/\n/g, '').split('|');
const all = JSON.parse(readFileSync(join(pkg, 'rules/rules.json'), 'utf8')).autoconsent;
const every = all.filter((r) => !(r.runContext && r.runContext.urlPattern));
const rules = every.filter((r) => COMMON.includes(r.name) || r.name.startsWith('Complianz') || (r.runContext && r.runContext.frame));
const missing = COMMON.filter((n) => !every.some((r) => r.name === n));
if (missing.length) console.log('no such rule any more:', missing.join(', '));

const dir = mkdtempSync(join(tmpdir(), 'consent-'));
// The library lies in a function that only runs when a page shows signs of a pop-up: on all others it costs next to nothing.
const make = async (name, code, more) => {
	writeFileSync(join(dir, name), code);
	const out = await build({ entryPoints: [join(dir, name)], bundle: true, minify: true, write: false, format: 'iife', target: 'chrome80', charset: 'ascii', legalComments: 'none', ...more });
	return out.outputFiles[0].text.trim();
};
const lib = await make('lib.js', `export { default as AutoConsent } from ${JSON.stringify(join(pkg, 'dist/autoconsent.esm.js'))};`, { globalName: '__lib' });
const glue = await make('glue.js', readFileSync(join(root, 'tools/consent-glue.js'), 'utf8'), {});
const text = `/* Loltab answers cookie pop-ups. Made by tools/consent.mjs out of tools/consent-glue.js and autoconsent ${version}, (c) DuckDuckGo,\n` +
	`   Mozilla Public License 2.0: https://github.com/duckduckgo/autoconsent (the source is there and at npm). */\n` +
	`(function(){function LIBRARY(){${lib}return __lib.AutoConsent}function RULES(){return JSON.parse(${JSON.stringify(JSON.stringify(encodeRules(rules)))})}${glue}})();\n`;
writeFileSync(join(root, 'android/app/src/main/assets/content/consent.js'), text);
console.log(`consent.js ${Math.round(text.length / 1024)} KB, ${rules.length} rules of ${all.length}`);
