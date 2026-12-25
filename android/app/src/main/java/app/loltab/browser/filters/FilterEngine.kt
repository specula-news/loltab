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
 * `$removeparam`, `$badfilter`, procedural selectors…) are left out rather than guessed at.
 *
 * Made for a TV with little memory: over 100,000 rules are kept as small objects that share their options, and
 * looking one up makes no strings.
 */
class FilterEngine {
	// ── Network rules ──────────────────────────────────────────────────────────────────────────
	private val hostBlock = RuleTable()
	private val hostAllow = RuleTable()
	private val tokenBlock = RuleTable()
	private val tokenAllow = RuleTable()
	/** Rules without a word to find them by (regexes, "*$script,domain=…"): tried one by one, see [Page]. */
	private val fallbackBlock = ArrayList<NetRule>()
	private val fallbackAllow = ArrayList<NetRule>()

	/** Exceptions for whole pages ($document, $elemhide, $generichide), by host and the rest. */
	private val pageExceptions = RuleTable()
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

	/** While loading: options by their text, and site names, so that equal ones are kept once. */
	private val optionCache = HashMap<String, Options>()
	private val names = HashMap<String, String>()

	// ── Loading ────────────────────────────────────────────────────────────────────────────────
	/**
	 * Adds a whole list. [domainList] = a hosts file or a plain list of domains (then a line like
	 * "ads.example.com" is a domain; in Adblock Plus lists it would be a URL pattern). [hostsOnly]: only the lines
	 * about a whole site, not those about one file on it (a malware list named 265,000 files on GitHub).
	 */
	fun addList(text: String, domainList: Boolean = false, hostsOnly: Boolean = false) {
		plainDomains = domainList
		var start = 0
		val n = text.length
		while (start < n) {
			var end = text.indexOf('\n', start)
			if (end < 0) end = n
			if (!hostsOnly || text.indexOf('/', start).let { it < 0 || it >= end }) addLine(text, start, end)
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
		if (c == '|' && addHostRule(text, a, b)) return
		val line = text.substring(a, b)
		try {
			parse(line)
		} catch (e: Exception) {
			skippedRules++
		}
	}

	/** The short way for "||ads.example^" and "||ads.example^$third-party", most lines of a list; false = take the long way. */
	private fun addHostRule(text: String, a: Int, b: Int): Boolean {
		if (!text.startsWith("||", a)) return false
		var i = a + 2
		while (i < b && isHostChar(text[i])) i++
		if (i == a + 2 || i >= b || text[i] != '^' || text[i - 1] == '.') return false
		var opts = NO_OPTIONS
		if (i + 1 < b) {
			if (text[i + 1] != '$') return false
			opts = optionCache[text.substring(i + 2, b)] ?: return false
		}
		networkRules++
		hostBlock.add(NetRule(null, text.substring(a + 2, i), null, false, false, opts))
		return true
	}

	private fun parse(line: String) {
		// Element hiding: "##", "#@#"; everything else with "#?#", "#$#", "#%#", "##+js", "##^" is skipped.
		val hash = cosmeticSeparator(line)
		if (hash != null) {
			parseCosmetic(line, hash.first, hash.second)
			return
		}
		if (line.contains("$$") || line.contains("$@$")) {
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
		val opts = optionsFor(optionText, exception)
		if (opts == null || opts.badfilter) {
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
			if (h != null) pageExceptions.add(rule) else pageExceptionsOther.add(rule)
			if (opts.typeMask == 0) return
			// The same rule again for its request types: a rule can be in one table only.
			addRule(NetRule(input, h, rule.pattern, rule.isRegex, true, opts))
			return
		}
		addRule(rule)
	}

	private fun addRule(rule: NetRule) {
		val exception = rule.exception
		if (rule.host != null) {
			(if (exception) hostAllow else hostBlock).add(rule)
			return
		}
		rule.token = if (rule.isRegex) null else bestToken(rule.pattern ?: "")
		if (rule.token == null) (if (exception) fallbackAllow else fallbackBlock).add(rule)
		else (if (exception) tokenAllow else tokenBlock).add(rule)
	}

	/** The options after the "$" (shared by the rules with the same ones), or null when Loltab can't honour them. */
	private fun optionsFor(text: String?, exception: Boolean): Options? {
		if (text == null) return NO_OPTIONS
		// "$document" and the like mean something else in an exception.
		val key = if (exception) "@@$text" else text
		optionCache[key]?.let { return it }
		val o = Options(text)
		if (!o.parse(text, exception, names)) return null
		optionCache[key] = o
		return o
	}

	/** Index of the "$" that starts the options, or -1 (a "$" inside a regex or path isn't one). */
	private fun optionsStart(line: String): Int {
		val i = line.lastIndexOf('$')
		if (i <= 0 || i == line.length - 1) return if (i == 0) 0 else -1
		val rest = line.substring(i + 1)
		// Options are words, "=", "~", "|", ",", ".", "-" and "*" (in domain lists).
		if (rest.any { !(it.isLetterOrDigit() || it in "=~|,._-*:/") }) return -1
		// "/ads$|banner/" is one whole regex: its "$" doesn't start options. "/regex/$script" and "/path/ad.$image" have them.
		if (line.startsWith("/") && line.endsWith("/") && line[i - 1] != '/') return -1
		return i
	}

	private fun buildRule(rawPattern: String, opts: Options, exception: Boolean, text: String): NetRule? {
		var p = rawPattern
		if (p.length > 2 && p.startsWith("/") && p.endsWith("/")) {
			val body = p.substring(1, p.length - 1)
			// Regexes made for uBlock's JavaScript engine; Java's is close enough for the simple ones.
			return NetRule(text, null, body, true, exception, opts)
		}
		if (p == "" || p == "*" || p == "|" || p == "||") {
			// "$domain=…" alone, "*$popup": applies to everything (narrowed by its options).
			if (opts.includeDomains == null && opts.flags == 0 && !exception) return null
			return NetRule(text, null, "", false, exception, opts)
		}
		p = p.lowercase()
		if (p.startsWith("||")) {
			val rest = p.substring(2)
			var end = 0
			while (end < rest.length && rest[end] !in "/^*|?:") end++
			val host = rest.substring(0, end)
			val tail = rest.substring(end)
			// "||adservice.google." means every ending (.com, .se…): not a host to look up.
			if (host.isEmpty() || host.endsWith(".") || !host.all { isHostChar(it) } || tail.startsWith("*") || !host.contains('.') && tail.isNotEmpty() && tail[0] != '^' && tail[0] != '/') {
				// "||*.example" and the like: keep as a plain pattern.
				return NetRule(ownText(text, p, opts, exception), null, p, false, exception, opts)
			}
			val pureHost = tail.isEmpty() || tail == "^" || tail == "^|"
			return if (pureHost) NetRule(ownText(text, "||$host^", opts, exception), host, null, false, exception, opts)
			else NetRule(ownText(text, p, opts, exception), host, p, false, exception, opts)
		}
		while (p.startsWith("*")) p = p.substring(1)
		while (p.endsWith("*") && !p.endsWith("\\*")) p = p.substring(0, p.length - 1)
		if (p.isEmpty()) {
			if (opts.includeDomains == null && opts.flags == 0 && !exception) return null
			return NetRule(text, null, "", false, exception, opts)
		}
		// Very short generic patterns ("ad", "-ad-") without any restriction would block half the web.
		if (p.length < 3 && opts.includeDomains == null && !exception) return null
		return NetRule(ownText(text, p, opts, exception), null, p, false, exception, opts)
	}

	/** A rule's text, or null when it can be put together from the rule's parts (then it isn't kept twice). */
	private fun ownText(text: String, pattern: String, opts: Options, exception: Boolean): String? =
		if (NetRule.textOf(pattern, opts, exception) == text) null else text

	/** The most specific word in a pattern that a matching URL must contain, or null. */
	private fun bestToken(pattern: String): String? {
		val anchored = pattern.startsWith("|")
		var best: String? = null
		var common: String? = null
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
			if (tok in COMMON_TOKENS) {
				common = tok
				continue
			}
			if (best == null || tok.length > best.length) best = tok
		}
		// "/d.gif?": better found by "gif" than tried for every address.
		return best ?: common
	}

	/** Call once after loading all lists. */
	fun finish() {
		for (s in genericUnhideAll) {
			genericOther.remove(s)
			val key = selectorKey(s) ?: continue
			genericKeyed[key]?.remove(s)
		}
		optionCache.clear()
		names.clear()
	}

	// ── Ready to use, in a file ────────────────────────────────────────────────────────────────
	/**
	 * Everything in one compact file. Reading 120,000 rules out of the lists' text takes a TV many seconds, at every
	 * start; [load] has them back at once. [key] says which lists it was made of.
	 */
	fun save(file: java.io.OutputStream, key: String) {
		val strings = HashMap<String, Int>()
		val order = ArrayList<String>()
		fun id(s: String?): Int = if (s == null) 0 else strings.getOrPut(s) {
			order.add(s)
			order.size
		}
		val options = LinkedHashMap<Options, Int>()
		val body = Out()
		fun rules(list: List<NetRule>) {
			body.int(list.size)
			for (r in list) {
				body.int(id(r.ownText))
				body.int(id(r.host))
				body.int(id(r.pattern))
				body.int(id(r.token))
				body.int((if (r.isRegex) 1 else 0) or (if (r.exception) 2 else 0))
				body.int(options.getOrPut(r.opts) { options.size })
			}
		}
		fun map(m: Map<String, List<String>>) {
			body.int(m.size)
			for ((k, v) in m) {
				body.int(id(k))
				body.int(v.size)
				for (s in v) body.int(id(s))
			}
		}
		fun set(c: Collection<String>) {
			body.int(c.size)
			for (s in c) body.int(id(s))
		}
		for (t in arrayOf(hostBlock, hostAllow, tokenBlock, tokenAllow, pageExceptions)) rules(t.all())
		for (l in arrayOf(fallbackBlock, fallbackAllow, pageExceptionsOther)) rules(l)
		set(plainHosts)
		set(genericOther)
		for (m in arrayOf(genericKeyed, genericExcept, specificHide, specificUnhide, entityHide, entityUnhide)) map(m)
		val opts = Out()
		opts.int(options.size)
		for (o in options.keys) {
			opts.int(id(o.text))
			opts.int(o.typeMask)
			opts.int(o.party)
			opts.int(o.flags)
			opts.int(if (o.important) 1 else 0)
			for (d in arrayOf(o.includeDomains, o.excludeDomains)) {
				opts.int(if (d == null) 0 else d.size + 1)
				d?.forEach { opts.int(id(it)) }
			}
		}
		val head = Out()
		head.int(FILE_MARK)
		head.text(key)
		head.int(networkRules)
		head.int(cosmeticRules)
		head.int(skippedRules)
		head.int(order.size)
		for (s in order) head.text(s)
		head.writeTo(file)
		opts.writeTo(file)
		body.writeTo(file)
		val end = Out()
		end.int(FILE_MARK)
		end.writeTo(file)
	}

	private fun read(b: In) {
		networkRules = b.int()
		cosmeticRules = b.int()
		skippedRules = b.int()
		val strings = arrayOfNulls<String>(b.int() + 1)
		for (i in 1 until strings.size) strings[i] = b.text()
		fun name(): String = strings[b.int()]!!
		val options = Array(b.int()) {
			val o = Options(name())
			o.typeMask = b.int()
			o.party = b.int()
			o.flags = b.int()
			o.important = b.int() != 0
			val inc = b.int()
			if (inc > 0) o.includeDomains = Array(inc - 1) { name() }
			val exc = b.int()
			if (exc > 0) o.excludeDomains = Array(exc - 1) { name() }
			o
		}
		fun rule(): NetRule {
			val own = strings[b.int()]
			val host = strings[b.int()]
			val pattern = strings[b.int()]
			val token = strings[b.int()]
			val kind = b.int()
			val r = NetRule(own, host, pattern, kind and 1 != 0, kind and 2 != 0, options[b.int()])
			r.token = token
			return r
		}
		for (t in arrayOf(hostBlock, hostAllow, tokenBlock, tokenAllow, pageExceptions)) {
			val n = b.int()
			t.reserve(n)
			repeat(n) { t.add(rule()) }
		}
		for (l in arrayOf(fallbackBlock, fallbackAllow, pageExceptionsOther)) {
			val n = b.int()
			l.ensureCapacity(n)
			repeat(n) { l.add(rule()) }
		}
		repeat(b.int()) { plainHosts.add(name()) }
		repeat(b.int()) { genericOther.add(name()) }
		for (m in arrayOf(genericKeyed, genericExcept, specificHide, specificUnhide, entityHide, entityUnhide)) repeat(b.int()) {
			val k = name()
			val n = b.int()
			val l = ArrayList<String>(n)
			repeat(n) { l.add(name()) }
			m[k] = l
		}
		if (b.int() != FILE_MARK) throw IllegalStateException("the file isn't whole")
	}

	/** Numbers of one to five bytes, and texts. */
	private class Out {
		private var b = ByteArray(1 shl 16)
		private var n = 0

		private fun room(more: Int) {
			if (n + more > b.size) b = b.copyOf(maxOf(b.size * 2, n + more))
		}

		fun int(v: Int) {
			room(5)
			var x = v
			while (x and 0x7f.inv() != 0) {
				b[n++] = (x and 0x7f or 0x80).toByte()
				x = x ushr 7
			}
			b[n++] = x.toByte()
		}

		/** Plain letters (nearly all) take one byte each and are quick to read back. */
		fun text(s: String) {
			val plain = s.all { it.code < 128 }
			val t = s.toByteArray(if (plain) Charsets.ISO_8859_1 else Charsets.UTF_8)
			int(t.size * 2 + if (plain) 0 else 1)
			room(t.size)
			t.copyInto(b, n)
			n += t.size
		}

		fun writeTo(o: java.io.OutputStream) = o.write(b, 0, n)
	}

	private class In(private val b: ByteArray) {
		private var p = 0

		fun int(): Int {
			var c = b[p++].toInt()
			if (c >= 0) return c
			var v = c and 0x7f
			var shift = 7
			while (true) {
				c = b[p++].toInt()
				v = v or (c and 0x7f shl shift)
				if (c >= 0) return v
				shift += 7
			}
		}

		fun text(): String {
			val n = int()
			val s = String(b, p, n ushr 1, if (n and 1 == 0) Charsets.ISO_8859_1 else Charsets.UTF_8)
			p += n ushr 1
			return s
		}
	}

	// ── Matching ───────────────────────────────────────────────────────────────────────────────
	/**
	 * Decides about one request. [pageHost] is the host of the page that made it (null when not
	 * known); [type] is one of the T_* bits.
	 */
	fun match(url: String, host: String, pageHost: String?, type: Int): Verdict {
		val u = url.lowercase()
		val h = host.lowercase().trimEnd('.')
		val page = pageFor(pageHost)
		// A page allowed with "@@||site^$document" loads everything.
		if (page.allowed) return Verdict.ALLOW
		val ctx = Ctx(u, h, page, type)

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
		if (allow != null) {
			// An $important rule wins over exceptions, also when another rule was found before it.
			val important = findBlock(ctx, importantOnly = true) ?: return Verdict(false, allow.text, false)
			return Verdict(true, important.text, true)
		}
		return Verdict(true, if (block === PLAIN_HOST_RULE) "$h (hosts list)" else block.text, false)
	}

	/** True when the page itself is allowed by a `$document` exception. */
	fun pageAllowed(pageHost: String): Boolean = pageFor(pageHost).allowed

	/** What is the same for every request of a page, worked out once: a page makes hundreds of them. */
	private class Page(
		val asked: String?,
		val allowed: Boolean,
		/** [fallbackBlock] and [fallbackAllow] without the rules for other sites. */
		val block: List<NetRule>,
		val allow: List<NetRule>,
	) {
		val host: String? = asked?.lowercase()
		val site: String? = host?.let { registrable(it) }
	}

	@Volatile
	private var lastPage: Page? = null

	private fun pageFor(pageHost: String?): Page {
		lastPage?.let { if (it.asked == pageHost) return it }
		val h = pageHost?.lowercase()
		return Page(
			pageHost,
			pageHost != null && pageFlags(pageHost) and F_DOCUMENT != 0,
			fallbackBlock.filter { it.opts.appliesOn(h) },
			fallbackAllow.filter { it.opts.appliesOn(h) },
		).also { lastPage = it }
	}

	/**
	 * F_DOCUMENT / F_ELEMHIDE / F_GENERICHIDE exceptions that apply to the page on [pageHost]. [path] is the rest of
	 * its address, for exceptions like "@@||bing.com/search?$generichide".
	 */
	fun pageFlags(pageHost: String, path: String = "/"): Int {
		if (pageExceptions.size == 0 && pageExceptionsOther.isEmpty()) return 0
		val ph = pageHost.lowercase()
		val ctx = Ctx("https://$ph${path.lowercase()}", ph, Page(ph, false, emptyList(), emptyList()), T_DOCUMENT)
		var flags = 0
		pageExceptions.forHost(ph) { r -> if (r.matches(ctx, docCheck = true)) flags = flags or r.opts.flags }
		for (r in pageExceptionsOther) if (r.matches(ctx, docCheck = true)) flags = flags or r.opts.flags
		return flags
	}

	private fun isPlainHost(h: String): Boolean {
		if (plainHosts.isEmpty()) return false
		forEachHostSuffix(h) { s -> if (plainHosts.contains(s)) return true }
		return false
	}

	private fun findBlock(ctx: Ctx, importantOnly: Boolean = false): NetRule? {
		hostBlock.forHost(ctx.host) { r -> if ((!importantOnly || r.opts.important) && r.matches(ctx)) return r }
		tokenBlock.forWords(ctx.url) { r -> if ((!importantOnly || r.opts.important) && r.matches(ctx)) return r }
		for (r in ctx.page.block) if ((!importantOnly || r.opts.important) && r.matches(ctx)) return r
		return null
	}

	private fun findAllow(ctx: Ctx): NetRule? {
		hostAllow.forHost(ctx.host) { r -> if (r.matches(ctx)) return r }
		tokenAllow.forWords(ctx.url) { r -> if (r.matches(ctx)) return r }
		for (r in ctx.page.allow) if (r.matches(ctx)) return r
		return null
	}

	// ── Element hiding ─────────────────────────────────────────────────────────────────────────
	/**
	 * What to hide on [host] before the page shows: site-specific selectors, the generic ones
	 * that aren't keyed by a class or id, and the selectors to leave alone.
	 */
	fun cosmetic(host: String, path: String = "/"): Cosmetic {
		val h = host.lowercase()
		val flags = pageFlags(h, path)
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
	private class Ctx(val url: String, val host: String, val page: Page, val type: Int) {
		/** Null when the page isn't known. Worked out only when a rule asks. */
		val thirdParty: Boolean? by lazy(LazyThreadSafetyMode.NONE) { page.site?.let { it != registrable(host) } }
	}

	private fun NetRule.matches(ctx: Ctx, docCheck: Boolean = false): Boolean {
		val o = opts
		if (!docCheck) {
			// Rules only for whole pages / popups don't apply to a page's parts, and the reverse.
			val mask = if (o.typeMask == 0) {
				if (o.flags != 0) return false // $elemhide, $generichide… are not about requests
				DEFAULT_TYPES
			} else o.typeMask
			// A request of unknown type is nearly always a script or data: a rule for pings only ("*$ping,domain=…")
			// must not stop those. Exceptions stay generous.
			// A pop-up is a page too: "||site^$document" stops it as well.
			val type = when {
				ctx.type == T_UNKNOWN && !exception -> T_SCRIPT or T_XHR
				ctx.type == T_POPUP && !exception -> T_POPUP or T_DOCUMENT
				else -> ctx.type
			}
			if (mask and type == 0) {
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
		// Quick to see for a plain pattern, so before the list of sites (some rules name hundreds).
		if (pattern != null && !isRegex && !patternFits(ctx.url, pattern)) return false
		if (!o.appliesOn(ctx.page.host)) return false
		// (Rules with a host were found by that host: it fits.)
		if (!isRegex) return true
		return regex()?.containsMatchIn(ctx.url) ?: false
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

	companion object {
		/** The first and last number in a [save]d file. Raise it when the file or the way rules are read changes. */
		private const val FILE_MARK = 0x4C540001

		/** Which lists a [save]d file was made of, or null when it isn't one (or an older kind). */
		fun keyOf(bytes: ByteArray): String? = try {
			val b = In(bytes)
			if (b.int() == FILE_MARK) b.text() else null
		} catch (e: Exception) {
			null
		}

		/** The blocker that [save] put away, or null when the file can't be used. */
		fun load(bytes: ByteArray): FilterEngine? = try {
			val b = In(bytes)
			if (b.int() != FILE_MARK) null else {
				b.text()
				FilterEngine().also { it.read(b) }
			}
		} catch (e: Exception) {
			null
		}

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
		/** In nearly every address: no use for finding a rule. */
		private val BAD_TOKENS = hashSetOf("com", "http", "https", "www", "net", "org")

		/** In many addresses: only when a pattern has nothing better. */
		private val COMMON_TOKENS = hashSetOf(
			"js", "html", "htm", "php", "img", "images", "image", "static", "cdn", "api", "min", "css", "json",
			"jpg", "png", "gif", "io", "co", "uk", "de", "se",
		)

		private val NO_OPTIONS = Options("")
		private val PLAIN_HOST_RULE = NetRule("hosts", null, null, false, false, NO_OPTIONS)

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
			if (s.contains(':') || s.contains("+js(")) for (p in PROCEDURAL) if (s.contains(p)) return false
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

		private fun isHostChar(c: Char): Boolean = c in 'a'..'z' || c in '0'..'9' || c == '.' || c == '-' || c == '_'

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
			val dot = host.lastIndexOf('.', host.lastIndexOf('.') - 1)
			if (dot < 0) return host
			val last2 = host.substring(dot + 1)
			return if (last2 in MULTI_SUFFIXES) host.substring(host.lastIndexOf('.', dot - 1) + 1) else last2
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
	/** The rule as the list has it, when it can't be put together from the parts below. */
	internal val ownText: String?,
	/** "example.com" for "||example.com…" rules, else null. */
	val host: String?,
	/** The pattern (lower case) or the regex; null for pure host rules, "" for "applies to all". */
	val pattern: String?,
	val isRegex: Boolean,
	val exception: Boolean,
	val opts: Options,
) {
	val text: String get() = ownText ?: textOf(pattern ?: "||$host^", opts, exception)

	/** For rules without a host: a word that a fitting address must contain. */
	var token: String? = null

	/** The next rule with the same host or token (see [RuleTable]). */
	var next: NetRule? = null

	@Volatile
	private var compiled: Regex? = null

	@Volatile
	private var failed = false

	/** For "/regex/" rules. Made when first needed: most never are. */
	fun regex(): Regex? {
		if (failed) return null
		compiled?.let { return it }
		return try {
			// Regexes are written for uBlock's JavaScript engine; Java's is close enough for the simple ones.
			Regex(pattern ?: return null, RegexOption.IGNORE_CASE).also { compiled = it }
		} catch (e: Exception) {
			failed = true
			null
		}
	}

	companion object {
		fun textOf(pattern: String, opts: Options, exception: Boolean): String =
			(if (exception) "@@" else "") + pattern + (if (opts.text.isEmpty()) "" else "$" + opts.text)
	}
}

/**
 * Rules by host or token. A hash table of its own: with 100,000 hosts, a HashMap with a list for each takes several
 * times the memory, and it needs a new string for every part of an address that is looked up.
 */
class RuleTable {
	/** The first rule for each key; rules with the same key follow through [NetRule.next]. */
	private var slots = arrayOfNulls<NetRule>(64)

	/** How many keys there are. */
	var size = 0
		private set

	private fun key(r: NetRule): String = r.host ?: r.token ?: ""

	/** Where to begin looking. Names that are alike have hash codes next to each other: the multiplication spreads them out. */
	private fun slot(hash: Int, mask: Int): Int = (hash * -0x61c88647).let { it xor (it ushr 16) } and mask

	fun add(rule: NetRule) {
		val key = key(rule)
		val first = find(key, 0, key.length, key.hashCode())
		if (first == null) {
			if ((size + 1) * 4 > slots.size * 3) grow()
			put(rule)
			size++
			return
		}
		// The same host with the same options, from another list: once is enough.
		if (rule.pattern == null && rule.host != null) {
			var r: NetRule? = first
			var steps = 0
			while (r != null && steps++ < 32) {
				if (r.pattern == null && r.opts === rule.opts) return
				r = r.next
			}
		}
		// Right after the first one. Going to the end of the row each time took minutes when a list had 190,000 rules
		// for one site (25 Dec 2026: pages were slow and ads came through until it was done).
		rule.next = first.next
		first.next = rule
	}

	/** Every rule, and room for as many: for [FilterEngine.save] and [FilterEngine.load]. */
	fun all(): List<NetRule> {
		val out = ArrayList<NetRule>(size)
		for (s in slots) {
			var r = s
			while (r != null) {
				out.add(r)
				r = r.next
			}
		}
		return out
	}

	fun reserve(rules: Int) {
		if (size > 0) return
		var n = 64
		while (n * 3 < (rules + 1) * 4) n *= 2
		slots = arrayOfNulls(n)
	}

	private fun put(rule: NetRule) {
		val mask = slots.size - 1
		var i = slot(key(rule).hashCode(), mask)
		while (slots[i] != null) i = (i + 1) and mask
		slots[i] = rule
	}

	private fun grow() {
		val old = slots
		slots = arrayOfNulls(old.size * 2)
		for (r in old) if (r != null) put(r)
	}

	/** The first rule whose key is text[from, to); [hash] is what String.hashCode gives for that part. */
	fun find(text: String, from: Int, to: Int, hash: Int): NetRule? {
		val mask = slots.size - 1
		var i = slot(hash, mask)
		while (true) {
			val r = slots[i] ?: return null
			val k = key(r)
			if (k.length == to - from && text.startsWith(k, from)) return r
			i = (i + 1) and mask
		}
	}

	/** Calls [fn] with the rules for "a.b.com", then those for "b.com" and "com". */
	inline fun forHost(host: String, fn: (NetRule) -> Unit) {
		if (size == 0) return
		var from = 0
		while (true) {
			var hash = 0
			for (i in from until host.length) hash = 31 * hash + host[i].code
			var r = find(host, from, host.length, hash)
			while (r != null) {
				fn(r)
				r = r.next
			}
			from = host.indexOf('.', from) + 1
			if (from == 0) return
		}
	}

	/** Calls [fn] with the rules for each word (letters, digits, "%") of an address. */
	inline fun forWords(url: String, fn: (NetRule) -> Unit) {
		if (size == 0) return
		var i = 0
		val n = url.length
		while (i < n) {
			val from = i
			var hash = 0
			while (i < n) {
				val c = url[i]
				if (!FilterEngine.isTokenChar(c)) break
				hash = 31 * hash + c.code
				i++
			}
			if (i - from >= 2) {
				var r = find(url, from, i, hash)
				while (r != null) {
					fn(r)
					r = r.next
				}
			}
			i++
		}
	}
}

/** Anything but a letter, digit, "_", ".", "%" or "-": what "^" stands for in a pattern. */
private fun isSeparator(c: Char): Boolean =
	!(c in 'a'..'z' || c in '0'..'9' || c in 'A'..'Z' || c == '_' || c == '.' || c == '%' || c == '-')

/**
 * Does an Adblock Plus pattern (lower case, like [url]) fit an address? "*" is anything, "^" a separator or the end,
 * "|" the start or the end, "||" the start of the host name or of a part of it. By hand rather than as a regex: a
 * regex for each of 15,000 patterns takes much memory, and trying one is slow on a TV.
 */
fun patternFits(url: String, pattern: String): Boolean {
	var from = 0
	var to = pattern.length
	val hostStart = pattern.startsWith("||")
	val start = !hostStart && pattern.startsWith("|")
	if (hostStart) from = 2 else if (start) from = 1
	val end = to > from && pattern[to - 1] == '|' && !(to - 2 >= from && pattern[to - 2] == '\\')
	if (end) to--
	if (start) return fitsAt(url, 0, pattern, from, to, end, anywhere = false)
	if (!hostStart) return fitsAt(url, 0, pattern, from, to, end, anywhere = true)
	var i = url.indexOf(':') + 1
	if (i < 2) return false
	if (fitsAt(url, i, pattern, from, to, end, anywhere = false)) return true
	if (url.startsWith("//", i)) {
		i += 2
		if (fitsAt(url, i, pattern, from, to, end, anywhere = false)) return true
	}
	while (i < url.length) {
		val c = url[i++]
		if (c == '/' || c == '?' || c == '#') return false
		if (c == '.' && fitsAt(url, i, pattern, from, to, end, anywhere = false)) return true
	}
	return false
}

/** Fits pattern[from, to) to the address at [at] ([anywhere]: there or later); [end]: up to the address's end. */
private fun fitsAt(url: String, at: Int, pattern: String, from: Int, to: Int, end: Boolean, anywhere: Boolean): Boolean {
	val n = url.length
	var i = at
	var j = from
	// Where to go on after the last "*" when the rest doesn't fit: the "*" takes one more character.
	var star = if (anywhere) from else -1
	var starAt = at
	while (true) {
		if (j == to) {
			if (!end || i == n) return true
		} else {
			val c = pattern[j]
			if (c == '*') {
				star = ++j
				starAt = i
				continue
			}
			if (i < n) {
				if (if (c == '^') isSeparator(url[i]) else url[i] == c) {
					i++
					j++
					continue
				}
			} else if (c == '^') {
				j++
				continue
			}
		}
		if (star < 0 || starAt >= n) return false
		starAt++
		// Straight to the next place where the part after the "*" can begin.
		if (star < to && pattern[star] != '^' && pattern[star] != '*') {
			starAt = url.indexOf(pattern[star], starAt)
			if (starAt < 0) return false
		}
		i = starAt
		j = star
	}
}

/** A filter's "$…" options. */
class Options(
	/** As the list has them (for showing the rule), "" for none. */
	val text: String,
) {
	var typeMask = 0
	private var notTypes = 0
	var party = 0
	var includeDomains: Array<String>? = null
	var excludeDomains: Array<String>? = null
	var important = false
	var badfilter = false
	var flags = 0

	/** False when the rule uses an option Loltab can't honour (the rule is then skipped). */
	fun parse(text: String, exception: Boolean, names: HashMap<String, String>): Boolean {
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
						// The same sites come back in many rules: each name is kept once.
						if (dd.startsWith('~')) dd.substring(1).let { exc.add(names.getOrPut(it) { it }) } else inc.add(names.getOrPut(dd) { dd })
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

	/** False when "domain=…" keeps the rule off this page (or the page isn't known). */
	fun appliesOn(pageHost: String?): Boolean {
		if (includeDomains == null && excludeDomains == null) return true
		val ph = pageHost ?: return false
		excludeDomains?.forEach { if (FilterEngine.hostMatches(ph, it)) return false }
		return includeDomains?.any { FilterEngine.hostMatches(ph, it) } ?: true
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
