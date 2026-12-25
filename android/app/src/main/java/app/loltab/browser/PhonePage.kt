package app.loltab.browser

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger

/**
 * A small page that this TV serves on your home network while the QR code is on the screen: on a phone or a computer you
 * choose the bookmarks file there and it comes straight here, by no other server. It answers on a secret address only, and
 * [stop] closes it. (Nothing of Android in it: the tests open it in a real browser.)
 */
class PhonePage(private val folder: File, private val page: String, private val onFile: (File) -> String) {
	private var server: ServerSocket? = null
	private val secret = randomSecret()
	private val wrong = AtomicInteger()
	private val busy = AtomicInteger()

	@Volatile
	private var closed = false

	/** Opens the page; its address, or null without a home network. */
	fun start(address: String? = localAddress()): String? {
		val ip = address ?: return null
		val socket = open() ?: return null
		server = socket
		Thread({
			while (!closed) {
				val client = try {
					socket.accept()
				} catch (e: Exception) {
					break
				}
				if (busy.incrementAndGet() > 8) {
					busy.decrementAndGet()
					quiet { client.close() }
					continue
				}
				Thread({
					quiet { handle(client) }
					quiet { client.close() }
					busy.decrementAndGet()
				}, "PhonePage client").apply { isDaemon = true }.start()
			}
		}, "PhonePage").apply { isDaemon = true }.start()
		return "http://$ip:${socket.localPort}/$secret"
	}

	fun stop() {
		closed = true
		quiet { server?.close() }
		server = null
	}

	/** A short port, easy to type on a computer; any free one when those are taken. */
	private fun open(): ServerSocket? {
		for (port in intArrayOf(8080, 8081, 8088, 8090, 0)) {
			try {
				return ServerSocket(port)
			} catch (e: Exception) {
				// taken
			}
		}
		return null
	}

	private fun handle(client: Socket) {
		client.soTimeout = 20_000
		val input = BufferedInputStream(client.getInputStream(), 64 * 1024)
		val head = readHead(input) ?: return
		val lines = head.split("\r\n")
		val first = lines.first().split(" ")
		val method = first.getOrElse(0) { "" }
		val path = first.getOrElse(1) { "" }.substringBefore('?').trimEnd('/')
		if (path != "/$secret") {
			// somebody guessing: the page closes
			if (path != "/favicon.ico" && wrong.incrementAndGet() > 40) stop()
			answer(client, "404 Not Found", "text/plain", "Not found")
			return
		}
		when (method) {
			"GET", "HEAD" -> answer(client, "200 OK", "text/html; charset=utf-8", if (method == "GET") page else "")
			"POST" -> {
				val length = lines.firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }?.substringAfter(':')?.trim()?.toLongOrNull() ?: 0L
				val said = if (length <= 0) "That file is empty." else if (length > MAX_FILE) "That file is too big." else take(input, length)
				answer(client, if (said.isEmpty()) "200 OK" else "422 Unprocessable Content", "text/plain; charset=utf-8", said)
			}
			else -> answer(client, "405 Method Not Allowed", "text/plain", "")
		}
	}

	/** The file, saved for a moment and handed on; what's wrong with it, or "". */
	private fun take(input: BufferedInputStream, length: Long): String {
		val f = File.createTempFile("bookmarks", ".tmp", folder)
		try {
			f.outputStream().use { out ->
				val buf = ByteArray(64 * 1024)
				var left = length
				while (left > 0) {
					val n = input.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
					if (n < 0) return "The file did not arrive completely. Try again."
					out.write(buf, 0, n)
					left -= n
				}
			}
			return if (closed) "The TV closed this page. Open it again on the TV." else onFile(f)
		} finally {
			f.delete()
		}
	}

	private fun answer(client: Socket, status: String, type: String, text: String) {
		val body = text.toByteArray(Charsets.UTF_8)
		val out = client.getOutputStream()
		out.write(
			("HTTP/1.1 $status\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\n" +
				"X-Content-Type-Options: nosniff\r\nX-Frame-Options: DENY\r\nConnection: close\r\n\r\n").toByteArray()
		)
		out.write(body)
		out.flush()
	}

	private fun readHead(input: BufferedInputStream): String? {
		val out = ByteArrayOutputStream()
		var last4 = 0
		while (out.size() < 16 * 1024) {
			val b = input.read()
			if (b < 0) return null
			out.write(b)
			last4 = (last4 shl 8) or b
			if (last4 == 0x0D0A0D0A) return out.toString("UTF-8")
		}
		return null
	}

	private inline fun quiet(what: () -> Unit) {
		try {
			what()
		} catch (e: Exception) {
			// the phone went away
		}
	}

	companion object {
		private const val MAX_FILE = 120L * 1024 * 1024

		/** The TV's address on the home network (cable or Wi-Fi). */
		fun localAddress(): String? = try {
			NetworkInterface.getNetworkInterfaces().toList()
				.filter { it.isUp && !it.isLoopback && !it.isVirtual }
				.sortedBy { if (it.name.startsWith("eth")) 0 else if (it.name.startsWith("wlan")) 1 else 2 }
				.flatMap { it.inetAddresses.toList() }
				.firstOrNull { it is Inet4Address && it.isSiteLocalAddress }
				?.hostAddress
		} catch (e: Exception) {
			null
		}

		private fun randomSecret(): String {
			val letters = "abcdefghjkmnpqrstuvwxyz23456789"
			val random = SecureRandom()
			return (1..6).map { letters[random.nextInt(letters.length)] }.joinToString("")
		}
	}
}
