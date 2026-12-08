package app.loltab.browser.filters

/**
 * Loltab's ad blocker: reads Adblock Plus / uBlock style filter lists (EasyList, EasyPrivacy…)
 * and hosts files, then answers two questions fast:
 *
 *  - [match]: should this request be blocked?
 *  - [cosmetic] / [genericFor]: which page elements should be hidden?
 *
 * Plain Kotlin (no Android classes), so it can be tested on any JVM.
 *
 * Supported: `||host^` and other URL patterns (`*`, `^`, `|`), `@@` exceptions, `$third-party`,
 * `$first-party`, `$domain=`, resource types, `$important`, `$document`, `$popup`, `$all`,
 * `$elemhide` / `$generichide` exceptions, `/regex/` rules, hosts files and plain domain lists,
 * `##` element hiding and `#@#` exceptions. Rules that need anything else (scriptlets, redirects,
 * `$removeparam`, procedural selectors…) are left out rather than guessed at.
 */
class FilterEngine {
	// ── Network rules ──────────────────────────────────────────────────────────────────────────
	private val hostBlock = HashMap<String, MutableList<NetRule>>()
	private val hostAllow = HashMap<String, MutableList<NetRule>>()
	private val tokenBlock = HashMap<String, MutableList<NetRule>>()
	private val tokenAllow = HashMap<String, MutableList<NetRule>>()
	private val fallbackBlock = ArrayList<NetRule>()
	private val fallbackAllow = ArrayList<NetRule>()

	/** Exceptions for whole pages ($document, $elemhide, $generichide), by host and the rest. */
	private val pageExceptions = HashMap<String, MutableList<NetRule>>()
	private val pageExceptionsOther = ArrayList<NetRule>()

	/** Hosts from hosts files and plain domain lists: blocked everywhere, pages included. */
	private val plainHosts = HashSet<String>()

	// ── Element hiding ─────────────────────────────────────────────────────────────────────────
	/** Selectors for every site whose first part is a class or id, keyed ".class" / "#id". */
	private val genericKeyed = HashMap<String, MutableList<String>>()

	/** Other selectors for every site (attribute selectors and the like); applied up front. */
	private val genericOther = LinkedHashSet<String>()

	/** Generic selectors with sites they don't apply to (`~site.com##.ad`). */
	private val genericExcept = HashMap<String, MutableList<String>>()
	private val genericUnhideAll = HashSet<String>()
	private val specificHide = HashMap<String, MutableList<String>>()
	private val specificUnhide = HashMap<String, MutableList<String>>()
	private val entityHide = HashMap<String, MutableList<String>>() // "example" for example.*
	private val entityUnhide = HashMap<String, MutableList<String>>()

	var networkRules = 0
		private set
	var cosmeticRules = 0
		private set
	var skippedRules = 0
		private set
	private var finished = false

	// ── Loading ────────────────────────────────────────────────────────────────────────────────
	/**
	 * Adds a whole list. [domainList] = a hosts file or a plain list of domains (then a line like
	 * "ads.example.com" is a domain; in Adblock Plus lists it would be a URL pattern).
	 */
	fun addList(text: String, domainList: Boolean = false) {
		plainDomains = domainList
		var start = 0
		val n = text.length
		while (start < n) {
			var end = text.indexOf('\n', start)
			if (end < 0) end = n
			addLine(text, start, end)
			start = end + 1
		}
		plainDomains = false
	}

	private var plainDomains = false

	fun addLine(line: String) = addLine(line, 0, line.length)

	private fun addLine(text: String, from: Int, to: Int) {
		var a = from
		var b = to
		while (a < b && text[a].isWhitespace()) a++
		while (b > a && text[b - 1].isWhitespace()) b--
		if (a >= b) return
		val c = text[a]
		// "! comment", "[Adblock Plus 2.0]"
		if (c == '!' || c == '[') return
		// "# comment" in hosts files; "##.ad" and "#@#.ad" are element hiding rules.
		if (c == '#' && !text.startsWith("##", a) && !text.startsWith("#@#", a)) return
		val line = text.substring(a, b)
		try {
			parse(line)
		} catch (e: Exception) {
			skippedRules++
		}
	}

	private fun parse(line: String) {
		// Element hiding: "##", "#@#"; everything else with "#?#", "#$#", "#%#", "##+js", "##^" is skipped.
		val hash = cosmeticSeparator(line)
		if (hash != null) {
			parseCosmetic(line, hash.first, hash.second)
			return
		}
		if (line.contains("#?#") || line.contains("#$#") || line.contains("#%#") || line.contains("#@?#") ||
			line.contains("#@$#") || line.contains("#@%#") || line.contains("$$") || line.contains("$@$")
		) {
			skippedRules++
			return
		}
		// Hosts file: "0.0.0.0 ads.example.com", "127.0.0.1 tracker.example".
		val hostsHost = hostsLine(line)
		if (hostsHost != null) {
			if (hostsHost.isNotEmpty()) {
				plainHosts.add(hostsHost)
				networkRules++
			}
			return
		}
		parseNetwork(line)
	}

	/** Position and kind of "##" / "#@#" in an element hiding rule, or null. */
	private fun cosmeticSeparator(line: String): Pair<Int, Boolean>? {
		val i = line.indexOf('#')
		if (i < 0) return null
		var j = i
		while (j >= 0 && j < line.length - 1) {
			if (line.startsWith("##", j)) {
				// "##+js(", "##^" (HTML filtering): unsupported
				if (line.startsWith("##+", j) || line.startsWith("##^", j)) return Pair(-1, false)
				return Pair(j, false)
			}
			if (line.startsWith("#@#", j)) {
				if (line.startsWith("#@#+", j) || line.startsWith("#@#^", j)) return Pair(-1, true)
				return Pair(j, true)
			}
			if (line.startsWith("#?#", j) || line.startsWith("#$#", j) || line.startsWith("#%#", j) ||
				line.startsWith("#@?#", j) || line.startsWith("#@$#", j) || line.startsWith("#@%#", j)
			) return Pair(-1, false)
			j = line.indexOf('#', j + 1)
		}
		return null
	}

	private fun hostsLine(line: String): String? {
		val first = line.indexOfFirst { it == ' ' || it == '\t' }
		if (first > 0) {
			val ip = line.substring(0, first)
			if (ip == "0.0.0.0" || ip == "127.0.0.1" || ip == "::" || ip == "::1" || ip == "0") {
				val rest = line.substring(first).trim().substringBefore('#').trim().split(' ', '\t')[0].lowercase()
				if (rest.isEmpty() || rest == "localhost" || rest == "localhost.localdomain" || rest == "local" ||
					rest == "broadcasthost" || rest == "0.0.0.0" || rest.startsWith("ip6-") || !DOMAIN.matches(rest)
				) return ""
				return rest
			}
			return null
		}
		// A plain domain on its own line (domain lists only).
		if (plainDomains && PLAIN_DOMAIN.matches(line)) return line.lowercase()
		return null
	}

	private fun parseCosmetic(line: String, at: Int, unhide: Boolean) {
		if (at < 0) {
			skippedRules++
			return
		}
		val domainsPart = line.substring(0, at).trim()
		val selector = line.substring(at + if (unhide) 3 else 2).trim()
		if (selector.isEmpty() || !selectorSupported(selector)) {
			skippedRules++
			return
		}
		cosmeticRules++
		if (domainsPart.isEmpty()) {
			if (unhide) genericUnhideAll.add(selector) else addGeneric(selector, null)
			return
		}
		val include = ArrayList<String>()
		val exclude = ArrayList<String>()
		for (raw in domainsPart.split(',')) {
			val d = raw.trim().lowercase()
			if (d.isEmpty()) continue
			if (d.startsWith('~')) exclude.add(d.substring(1)) else include.add(d)
		}
		if (include.isEmpty()) {
			// "~a.com,~b.com##.ad": generic, except on those sites.
			if (unhide) return
			addGeneric(selector, exclude)
			return
		}
		for (d in include) {
			if (d.endsWith(".*")) {
				val e = d.removeSuffix(".*")
				(if (unhide) entityUnhide else entityHide).getOrPut(e) { ArrayList(2) }.add(selector)
			} else if (!d.contains('*')) {
				(if (unhide) specificUnhide else specificHide).getOrPut(d) { ArrayList(2) }.add(selector)
			}
		}
		// "a.com,~sub.a.com##.ad": the exception becomes an unhide rule for sub.a.com.
		if (!unhide) for (d in exclude) specificUnhide.getOrPut(d) { ArrayList(2) }.add(selector)
	}

	private fun addGeneric(selector: String, except: List<String>?) {
		if (except != null && except.isNotEmpty()) {
			for (d in except) genericExcept.getOrPut(d) { ArrayList(2) }.add(selector)
		}
		val key = selectorKey(selector)
		if (key != null) genericKeyed.getOrPut(key) { ArrayList(1) }.add(selector) else genericOther.add(selector)
	}

	// ── Network rule parsing ──────────────────────────────────────────────────────────────────
	private fun parseNetwork(input: String) {
		var line = input
		val exception = line.startsWith("@@")
		if (exception) line = line.substring(2)
		var pattern = line
		var optionText: String? = null
		val dollar = optionsStart(line)
		if (dollar >= 0) {
			pattern = line.substring(0, dollar)
			optionText = line.substring(dollar + 1)
		}
		val opts = Options()
		if (optionText != null && !opts.parse(optionText, exception)) {
			skippedRules++
			return
		}
		if (opts.badfilter) {
			skippedRules++
			return
		}
		val rule = buildRule(pattern, opts, exception, input) ?: run {
			skippedRules++
			return
		}
		networkRules++
		// "@@||site^$document", "$elemhide", "$generichide": about whole pages, kept apart.
		if (exception && opts.flags != 0) {
			val h = rule.host
			if (h != null) pageExceptions.getOrPut(h) { ArrayList(1) }.add(rule) else pageExceptionsOther.add(rule)
			if (opts.typeMask == 0) return
		}
		val host = rule.host
		when {
			host != null && rule.pattern == null -> (if (exception) hostAllow else hostBlock).getOrPut(host) { ArrayList(1) }.add(rule)
			host != null -> (if (exception) hostAllow else hostBlock).getOrPut(host) { ArrayList(1) }.add(rule)
			else -> {
				val token = if (rule.isRegex) null else bestToken(rule.pattern ?: "", rule.startAnchor)
				if (token == null) (if (exception) fallbackAllow else fallbackBlock).add(rule)
				else (if (exception) tokenAllow else tokenBlock).getOrPut(token) { ArrayList(1) }.add(rule)
			}
		}
	}

	/** Index of the "$" that starts the options, or -1 (a "$" inside a regex or path isn't one). */
	private fun optionsStart(line: String): Int {
		val i = line.lastIndexOf('$')
		if (i <= 0 || i == line.length - 1) return if (i == 0) 0 else -1
		val rest = line.substring(i + 1)
		// Options are words, "=", "~", "|", ",", ".", "-" and "*" (in domain lists).
		if (rest.any { !(it.isLetterOrDigit() || it in "=~|,._-*:/") }) return -1
		if (line.startsWith("/") && line.length > 1) {
			// "/regex/$script": the "$" after the closing slash.
			if (i > 0 && line[i - 1] != '/') return -1
		}
		return i
	}

	private fun buildRule(rawPattern: String, opts: Options, exception: Boolean, text: String): NetRule? {
		var p = rawPattern
		if (p.length > 2 && p.startsWith("/") && p.endsWith("/")) {
			val body = p.substring(1, p.length - 1)
			// Regexes made for uBlock's JavaScript engine; Java's is close enough for the simple ones.
			return NetRule(text, null, body, true, false, exception, opts)
		}
		if (p == "" || p == "*" || p == "|" || p == "||") {
			// "$domain=…" alone, "*$popup": applies to everything (narrowed by its options).
			if (opts.includeDomains == null && opts.flags == 0 && !exception) return null
			return NetRule(text, null, "", false, false, exception, opts)
		}
		p = p.lowercase()
		if (p.startsWith("||")) {
			val rest = p.substring(2)
			var end = 0
			while (end < rest.length && rest[end] !in "/^*|?:") end++
			val host = rest.substring(0, end).trimEnd('.')
			val tail = rest.substring(end)
			if (host.isEmpty() || !HOST_CHARS.matches(host) || tail.startsWith("*") || !host.contains('.') && tail.isNotEmpty() && tail[0] != '^' && tail[0] != '/') {
				// "||*.example" and the like: keep as a plain pattern.
				return NetRule(text, null, p, false, false, exception, opts)
			}
			val pureHost = tail.isEmpty() || tail == "^" || tail == "^|"
			return if (pureHost) NetRule(text, host, null, false, true, exception, opts)
			else NetRule(text, host, p, false, true, exception, opts)
		}
		while (p.startsWith("*")) p = p.substring(1)
		while (p.endsWith("*") && !p.endsWith("\\*")) p = p.substring(0, p.length - 1)
		if (p.isEmpty()) {
			if (opts.includeDomains == null && opts.flags == 0 && !exception) return null
			return NetRule(text, null, "", false, false, exception, opts)
		}
		// Very short generic patterns ("ad", "-ad-") without any restriction would block half the web.
		if (p.length < 3 && opts.includeDomains == null && !exception) return null
		return NetRule(text, null, p, false, p.startsWith("|"), exception, opts)
	}

	/** The most specific word in a pattern that a matching URL must contain, or null. */
	private fun bestToken(pattern: String, anchored: Boolean): String? {
		var best: String? = null
		var i = 0
		val n = pattern.length
		while (i < n) {
			if (!isTokenChar(pattern[i])) {
				i++
				continue
			}
			val s = i
			while (i < n && isTokenChar(pattern[i])) i++
			val e = i
			val before = if (s > 0) pattern[s - 1] else null
			val after = if (e < n) pattern[e] else null
			if (before == '*' || after == '*') continue
			if (s == 0 && !anchored) continue // could be the end of a longer word in the URL
			if (s == 1 && before == '|' && !anchored) continue
			if (e == n) continue // could be the start of a longer word in the URL
			val tok = pattern.substring(s, e)
			if (tok.length < 2 || tok in BAD_TOKENS) continue
			if (best == null || tok.length > best.length) best = tok
		}
		return best
	}

	/** Call once after loading all lists. */
	fun finish() {
		for (s in genericUnhideAll) {
			genericOther.remove(s)
			val key = selectorKey(s) ?: continue
			genericKeyed[key]?.remove(s)
		}
		finished = true
	}

	// ── Matching ───────────────────────────────────────────────────────────────────────────────
	/**
	 * Decides about one request. [pageHost] is the host of the page that made it (null when not
	 * known); [type] is one of the T_* bits.
	 */
	fun match(url: String, host: String, pageHost: String?, type: Int): Verdict {
		val u = url.lowercase()
		val h = host.lowercase().trimEnd('.')
		val thirdParty = if (pageHost == null) null else !sameSite(h, pageHost)
		val ctx = Ctx(u, h, pageHost?.lowercase(), type, thirdParty)

		// A page allowed with "@@||site^$document" loads everything.
		if (pageHost != null && pageAllowed(pageHost)) return Verdict.ALLOW

		var block: NetRule? = null
		if (type == T_DOCUMENT || type == T_POPUP) {
			if (isPlainHost(h)) return Verdict(true, "$h (hosts list)", important = false)
		} else if (isPlainHost(h)) {
			block = PLAIN_HOST_RULE
		}
		if (block == null) block = findBlock(ctx)
		if (block == null) return Verdict.NONE
		if (block.opts.important) return Verdict(true, block.text, true)
		val allow = findAllow(ctx)
		if (allow != null) return Verdict(false, allow.text, false)
		return Verdict(true, if (block === PLAIN_HOST_RULE) "$h (hosts list)" else block.text, false)
	}

	/** True when the page itself is allowed by a `$document` exception. */
	fun pageAllowed(pageHost: String): Boolean = pageFlags(pageHost) and F_DOCUMENT != 0

	/** F_DOCUMENT / F_ELEMHIDE / F_GENERICHIDE exceptions that apply to the page on [pageHost]. */
	fun pageFlags(pageHost: String): Int {
		if (pageExceptions.isEmpty() && pageExceptionsOther.isEmpty()) return 0
		val ph = pageHost.lowercase()
		val ctx = Ctx("https://$ph/", ph, ph, T_DOCUMENT, false)
		var flags = 0
		forEachHostSuffix(ph) { s -> pageExceptions[s]?.forEach { r -> if (r.matches(ctx, docCheck = true)) flags = flags or r.opts.flags } }
		for (r in pageExceptionsOther) if (r.matches(ctx, docCheck = true)) flags = flags or r.opts.flags
		return flags
	}

	private fun isPlainHost(h: String): Boolean {
		if (plainHosts.isEmpty()) return false
		forEachHostSuffix(h) { s -> if (plainHosts.contains(s)) return true }
		return false
	}

	private fun findBlock(ctx: Ctx): NetRule? {
		forEachHostSuffix(ctx.host) { s ->
			hostBlock[s]?.forEach { r -> if (r.matches(ctx)) return r }
		}
		var found: NetRule? = null
		forEachToken(ctx.url) { tok ->
			tokenBlock[tok]?.forEach { r -> if (r.matches(ctx)) { found = r; return@forEachToken false } }
			true
		}
		if (found != null) return found
		for (r in fallbackBlock) if (r.matches(ctx)) return r
		return null
	}

	private fun findAllow(ctx: Ctx): NetRule? {
		forEachHostSuffix(ctx.host) { s ->
			hostAllow[s]?.forEach { r -> if (r.matches(ctx)) return r }
		}
		var found: NetRule? = null
		forEachToken(ctx.url) { tok ->
			tokenAllow[tok]?.forEach { r -> if (r.matches(ctx)) { found = r; return@forEachToken false } }
			true
		}
		if (found != null) return found
		for (r in fallbackAllow) if (r.matches(ctx)) return r
		return null
	}

	// ── Element hiding ─────────────────────────────────────────────────────────────────────────
	/**
	 * What to hide on [host] before the page shows: site-specific selectors, the generic ones
	 * that aren't keyed by a class or id, and the selectors to leave alone.
	 */
	fun cosmetic(host: String): Cosmetic {
		val h = host.lowercase()
		val flags = pageFlags(h)
		val elemHide = flags and (F_ELEMHIDE or F_DOCUMENT) != 0
		val genericHide = flags and F_GENERICHIDE != 0
		if (elemHide) return Cosmetic(emptyList(), emptyList(), generic = false)
		val unhide = HashSet<String>()
		forEachHostSuffix(h) { s ->
			specificUnhide[s]?.let { unhide.addAll(it) }
			genericExcept[s]?.let { unhide.addAll(it) }
		}
		forEachEntity(h) { e -> entityUnhide[e]?.let { unhide.addAll(it) } }
		val specific = LinkedHashSet<String>()
		forEachHostSuffix(h) { s -> specificHide[s]?.forEach { if (it !in unhide) specific.add(it) } }
		forEachEntity(h) { e -> entityHide[e]?.forEach { if (it !in unhide) specific.add(it) } }
		return Cosmetic(specific.toList(), unhide.toList(), generic = !genericHide)
	}

	/** Generic selectors (shared by every site) not tied to a class or id: applied up front. */
	fun genericSelectors(): List<String> = genericOther.toList()

	/** The generic selectors for classes ".x" and ids "#y" that a page contains. */
	fun genericFor(host: String, keys: Collection<String>): List<String> {
		val out = ArrayList<String>()
		for (k in keys) genericKeyed[k]?.let { out.addAll(it) }
		if (out.isEmpty()) return out
		val unhide = HashSet<String>()
		val h = host.lowercase()
		forEachHostSuffix(h) { s ->
			specificUnhide[s]?.let { unhide.addAll(it) }
			genericExcept[s]?.let { unhide.addAll(it) }
		}
		forEachEntity(h) { e -> entityUnhide[e]?.let { unhide.addAll(it) } }
		return if (unhide.isEmpty()) out else out.filter { it !in unhide }
	}

	fun genericKeyCount(): Int = genericKeyed.size

	// ── Helpers ────────────────────────────────────────────────────────────────────────────────
	private inner class Ctx(val url: String, val host: String, val pageHost: String?, val type: Int, val thirdParty: Boolean?)

	private fun NetRule.matches(ctx: Ctx, docCheck: Boolean = false): Boolean {
		val o = opts
		if (!docCheck) {
			// Rules only for whole pages / popups don't apply to a page's parts, and the reverse.
			val mask = if (o.typeMask == 0) {
				if (o.flags != 0) return false // $elemhide, $generichide… are not about requests
				DEFAULT_TYPES
			} else o.typeMask
			if (mask and ctx.type == 0) {
				// "||ads.example^" alone also keeps you from opening ads.example (as uBlock does);
				// the blocked page lets you go on anyway.
				val strict = ctx.type and (T_DOCUMENT or T_POPUP) != 0 && host != null && pattern == null &&
					o.typeMask == 0 && o.party == 0 && o.includeDomains == null && o.excludeDomains == null && !exception
				if (!strict) return false
			}
		}
		if (o.party != 0) {
			val tp = ctx.thirdParty ?: return false
			if (o.party == PARTY_THIRD && !tp) return false
			if (o.party == PARTY_FIRST && tp) return false
		}
		if (o.includeDomains != null || o.excludeDomains != null) {
			val ph = ctx.pageHost ?: return false
			o.excludeDomains?.forEach { if (hostMatches(ph, it)) return false }
			val inc = o.includeDomains
			if (inc != null && inc.none { hostMatches(ph, it) }) return false
		}
		if (host != null) {
			if (!hostMatches(ctx.host, host)) return false
			if (pattern == null) return true
		}
		val re = regex() ?: return pattern == ""
		return re.containsMatchIn(ctx.url)
	}

	private inline fun forEachHostSuffix(host: String, fn: (String) -> Unit) {
		var h = host
		while (true) {
			fn(h)
			val dot = h.indexOf('.')
			if (dot < 0) break
			h = h.substring(dot + 1)
		}
	}

	/** "www.example.co.uk" → "example", "www", "example.co"…: names for `example.*` rules. */
	private inline fun forEachEntity(host: String, fn: (String) -> Unit) {
		if (entityHide.isEmpty() && entityUnhide.isEmpty()) return
		val site = registrable(host)
		val dot = site.indexOf('.')
		if (dot > 0) fn(site.substring(0, dot))
		val prefix = host.removeSuffix(site).trimEnd('.')
		if (prefix.isNotEmpty() && dot > 0) fn(prefix + "." + site.substring(0, dot))
	}

	private inline fun forEachToken(url: String, fn: (String) -> Boolean) {
		var i = 0
		val n = url.length
		var seen: HashSet<String>? = null
		while (i < n) {
			if (!isTokenChar(url[i])) {
				i++
				continue
			}
			val s = i
			while (i < n && isTokenChar(url[i])) i++
			if (i - s < 2) continue
			val tok = url.substring(s, i)
			if (seen == null) seen = HashSet()
			if (!seen.add(tok)) continue
			if (!fn(tok)) return
		}
	}

	companion object {
		const val T_SCRIPT = 1
		const val T_IMAGE = 2
		const val T_STYLESHEET = 4
		const val T_XHR = 8
		const val T_SUBDOCUMENT = 16
		const val T_MEDIA = 32
		const val T_FONT = 64
		const val T_OBJECT = 128
		const val T_WEBSOCKET = 256
		const val T_PING = 512
		const val T_OTHER = 1024
		const val T_DOCUMENT = 2048
		const val T_POPUP = 4096

		/** A request we can't put a type on (no file extension, Accept: *&#47;*). */
		const val T_UNKNOWN = T_SCRIPT or T_XHR or T_OTHER or T_PING or T_MEDIA or T_WEBSOCKET or T_OBJECT or T_FONT

		/** What a rule without type options applies to: everything but pages and popups. */
		const val DEFAULT_TYPES = T_SCRIPT or T_IMAGE or T_STYLESHEET or T_XHR or T_SUBDOCUMENT or T_MEDIA or
			T_FONT or T_OBJECT or T_WEBSOCKET or T_PING or T_OTHER

		const val F_DOCUMENT = 1
		const val F_ELEMHIDE = 2
		const val F_GENERICHIDE = 4

		const val PARTY_FIRST = 1
		const val PARTY_THIRD = 2

		private val DOMAIN = Regex("^[a-z0-9_]([a-z0-9_-]*[a-z0-9_])?(\\.[a-z0-9_]([a-z0-9_-]*[a-z0-9_])?)+$")
		private val PLAIN_DOMAIN = Regex("^[A-Za-z0-9_]([A-Za-z0-9_-]*[A-Za-z0-9_])?(\\.[A-Za-z0-9_]([A-Za-z0-9_-]*[A-Za-z0-9_])?)+$")
		private val HOST_CHARS = Regex("^[a-z0-9._-]+$")
		private val BAD_TOKENS = hashSetOf(
			"com", "http", "https", "www", "net", "org", "js", "html", "htm", "php", "img", "images", "image",
			"static", "cdn", "api", "min", "css", "json", "jpg", "png", "gif", "io", "co", "uk", "de", "se",
		)

		private val PLAIN_HOST_RULE = NetRule("hosts", null, null, false, false, false, Options())

		/** Selectors that need uBlock's own (procedural) engine: not plain CSS. */
		private val PROCEDURAL = listOf(
			":has-text(", ":-abp-", ":upward(", ":xpath(", ":matches-css", ":matches-path(", ":min-text-length(",
			":remove(", ":style(", ":watch-attr(", ":others(", ":matches-attr(", ":matches-prop(", ":shadow(",
			":if(", ":if-not(", ":nth-ancestor(", ":contains(", ":remove-attr(", ":remove-class(", ":matches-media(",
			":spath(", "+js(",
		)

		fun selectorSupported(s: String): Boolean {
			if (s.length > 1500) return false
			if (s.startsWith("+js") || s.startsWith("^")) return false
			for (p in PROCEDURAL) if (s.contains(p)) return false
			if (s.contains('{') || s.contains('}')) return false
			return true
		}

		/** ".ad-box > a" → ".ad-box"; "#banner" → "#banner"; anything else → null. */
		fun selectorKey(s: String): String? {
			if (s.length < 2 || (s[0] != '.' && s[0] != '#')) return null
			var i = 1
			while (i < s.length) {
				val c = s[i]
				if (c.isLetterOrDigit() || c == '-' || c == '_') i++ else break
			}
			if (i == 1) return null
			// "\" escapes and odd characters: not worth keying.
			if (i < s.length && s[i] == '\\') return null
			return s.substring(0, i)
		}

		fun isTokenChar(c: Char): Boolean = c in 'a'..'z' || c in '0'..'9' || c == '%' || c in 'A'..'Z'

		fun hostMatches(host: String, domain: String): Boolean =
			host == domain || host.length > domain.length && host.endsWith(domain) && host[host.length - domain.length - 1] == '.'

		private val MULTI_SUFFIXES = hashSetOf(
			"co.uk", "org.uk", "ac.uk", "gov.uk", "me.uk", "com.au", "net.au", "org.au", "co.nz", "co.jp", "ne.jp",
			"or.jp", "com.br", "com.cn", "com.tw", "com.hk", "co.in", "co.kr", "co.za", "com.mx", "com.ar",
			"com.tr", "com.sg", "com.my", "co.id", "co.il", "com.ua", "com.vn", "com.ph", "com.pk", "com.eg",
			"com.sa", "com.co", "com.pe", "github.io", "gitlab.io", "blogspot.com", "appspot.com", "herokuapp.com",
			"netlify.app", "vercel.app", "pages.dev", "workers.dev", "cloudfront.net", "azurewebsites.net",
			"firebaseapp.com", "web.app", "googleusercontent.com", "amazonaws.com", "no-ip.com", "ddns.net",
		)

		/** "a.b.example.co.uk" → "example.co.uk" (close to the public suffix list, without its size). */
		fun registrable(host: String): String {
			if (host.isEmpty() || host[0].isDigit() && host.all { it.isDigit() || it == '.' }) return host
			if (host.contains(':')) return host // IPv6
			val parts = host.split('.')
			if (parts.size <= 2) return host
			val last2 = parts[parts.size - 2] + "." + parts[parts.size - 1]
			return if (last2 in MULTI_SUFFIXES) parts.takeLast(3).joinToString(".") else last2
		}

		fun sameSite(a: String, b: String): Boolean = registrable(a) == registrable(b.lowercase())

		/** Guesses a request's type from its URL and Accept header (WebView doesn't say). */
		fun guessType(url: String, accept: String?, mainFrame: Boolean): Int {
			if (mainFrame) return T_DOCUMENT
			val path = url.substringBefore('?').substringBefore('#').lowercase()
			val ext = path.substringAfterLast('/', "").substringAfterLast('.', "")
			when (ext) {
				"js", "mjs" -> return T_SCRIPT
				"css" -> return T_STYLESHEET
				"png", "jpg", "jpeg", "gif", "webp", "svg", "ico", "avif", "bmp" -> return T_IMAGE
				"woff", "woff2", "ttf", "otf", "eot" -> return T_FONT
				"mp4", "webm", "m3u8", "mp3", "m4a", "m4s", "ts", "ogg", "mpd", "aac", "wav" -> return T_MEDIA
				"html", "htm", "php", "aspx", "jsp" -> if (accept != null && accept.startsWith("text/html")) return T_SUBDOCUMENT
			}
			if (url.startsWith("ws://") || url.startsWith("wss://")) return T_WEBSOCKET
			if (accept != null) {
				if (accept.startsWith("text/css")) return T_STYLESHEET
				if (accept.startsWith("image/")) return T_IMAGE
				if (accept.startsWith("text/html")) return T_SUBDOCUMENT
				if (accept.startsWith("application/json")) return T_XHR
			}
			return T_UNKNOWN
		}
	}
}

/** The answer for one request. */
class Verdict(val block: Boolean, val rule: String?, val important: Boolean) {
	companion object {
		val NONE = Verdict(false, null, false)
		val ALLOW = Verdict(false, "page allowed", false)
	}
}

/** What to hide on one site (see [FilterEngine.cosmetic]). */
class Cosmetic(val hide: List<String>, val unhide: List<String>, val generic: Boolean)

/** One network filter. */
class NetRule(
	val text: String,
	/** "example.com" for "||example.com…" rules, else null. */
	val host: String?,
	/** The pattern (lower case) for the regex; null for pure host rules, "" for "applies to all". */
	val pattern: String?,
	val isRegex: Boolean,
	val startAnchor: Boolean,
	val exception: Boolean,
	val opts: Options,
) {
	@Volatile
	private var compiled: Regex? = null

	@Volatile
	private var failed = false

	fun regex(): Regex? {
		if (failed) return null
		compiled?.let { return it }
		val p = pattern ?: return null
		if (p.isEmpty()) return null
		return try {
			val r = if (isRegex) Regex(p, RegexOption.IGNORE_CASE) else Regex(toRegex(p, host != null))
			compiled = r
			r
		} catch (e: Exception) {
			failed = true
			null
		}
	}

	companion object {
		private const val SEPARATOR = "(?:[^\\w.%-]|$)"

		/** An Adblock Plus pattern as a Java regex. */
		fun toRegex(pattern: String, hostAnchored: Boolean): String {
			val sb = StringBuilder()
			var p = pattern
			if (hostAnchored && p.startsWith("||")) {
				sb.append("^[a-z][a-z0-9+.-]*:(?://)?(?:[^/?#]*\\.)?")
				p = p.substring(2)
			} else if (p.startsWith("||")) {
				sb.append("^[a-z][a-z0-9+.-]*:(?://)?(?:[^/?#]*\\.)?")
				p = p.substring(2)
			} else if (p.startsWith("|")) {
				sb.append('^')
				p = p.substring(1)
			}
			var end = false
			if (p.endsWith("|") && !p.endsWith("\\|")) {
				end = true
				p = p.substring(0, p.length - 1)
			}
			for (c in p) {
				when (c) {
					'*' -> sb.append(".*")
					'^' -> sb.append(SEPARATOR)
					'.', '+', '?', '$', '{', '}', '(', ')', '[', ']', '\\', '|', '/' -> sb.append('\\').append(c)
					else -> sb.append(c)
				}
			}
			if (end) sb.append('$')
			return sb.toString()
		}
	}
}

/** A filter's "$…" options. */
class Options {
	var typeMask = 0
	private var notTypes = 0
	var party = 0
	var includeDomains: Array<String>? = null
	var excludeDomains: Array<String>? = null
	var important = false
	var badfilter = false
	var flags = 0

	/** False when the rule uses an option Loltab can't honour (the rule is then skipped). */
	fun parse(text: String, exception: Boolean): Boolean {
		for (raw in text.split(',')) {
			val o = raw.trim()
			if (o.isEmpty()) continue
			val neg = o.startsWith('~')
			val name = (if (neg) o.substring(1) else o).substringBefore('=').lowercase()
			val value = if (o.contains('=')) o.substringAfter('=') else null
			val bit = typeBit(name)
			when {
				bit != 0 -> if (neg) notTypes = notTypes or bit else typeMask = typeMask or bit
				name == "third-party" || name == "3p" -> party = if (neg) FilterEngine.PARTY_FIRST else FilterEngine.PARTY_THIRD
				name == "first-party" || name == "1p" -> party = if (neg) FilterEngine.PARTY_THIRD else FilterEngine.PARTY_FIRST
				name == "domain" || name == "from" -> {
					if (value == null) return false
					val inc = ArrayList<String>()
					val exc = ArrayList<String>()
					for (d in value.split('|')) {
						val dd = d.trim().lowercase()
						if (dd.isEmpty()) continue
						if (dd.contains('*') || dd.startsWith('/')) return false
						if (dd.startsWith('~')) exc.add(dd.substring(1)) else inc.add(dd)
					}
					if (inc.isNotEmpty()) includeDomains = inc.toTypedArray()
					if (exc.isNotEmpty()) excludeDomains = exc.toTypedArray()
				}
				name == "important" -> important = true
				name == "match-case" -> Unit
				name == "badfilter" -> badfilter = true
				name == "document" || name == "doc" -> {
					if (exception) flags = flags or FilterEngine.F_DOCUMENT else typeMask = typeMask or FilterEngine.T_DOCUMENT
				}
				name == "elemhide" || name == "ehide" -> if (exception) flags = flags or FilterEngine.F_ELEMHIDE else return false
				name == "generichide" || name == "ghide" -> if (exception) flags = flags or FilterEngine.F_GENERICHIDE else return false
				name == "all" -> typeMask = typeMask or FilterEngine.DEFAULT_TYPES or FilterEngine.T_DOCUMENT or FilterEngine.T_POPUP
				name == "popup" -> typeMask = typeMask or FilterEngine.T_POPUP
				// Exceptions that only matter to other blockers: harmless to ignore.
				else -> return false // csp, redirect, removeparam, header, rewrite, … : not supported
			}
		}
		if (notTypes != 0) {
			val base = if (typeMask == 0) FilterEngine.DEFAULT_TYPES else typeMask
			typeMask = base and notTypes.inv()
			if (typeMask == 0) return false
		}
		return true
	}

	companion object {
		fun typeBit(name: String): Int = when (name) {
			"script" -> FilterEngine.T_SCRIPT
			"image" -> FilterEngine.T_IMAGE
			"stylesheet", "css" -> FilterEngine.T_STYLESHEET
			"xmlhttprequest", "xhr" -> FilterEngine.T_XHR
			"subdocument", "frame" -> FilterEngine.T_SUBDOCUMENT
			"media" -> FilterEngine.T_MEDIA
			"font" -> FilterEngine.T_FONT
			"object", "object-subrequest" -> FilterEngine.T_OBJECT
			"websocket" -> FilterEngine.T_WEBSOCKET
			"ping", "beacon" -> FilterEngine.T_PING
			"other" -> FilterEngine.T_OTHER
			else -> 0
		}
	}
}
