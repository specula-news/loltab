package app.loltab.browser

import android.app.Application
import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File

/**
 * Starts what every window shares (settings, the ad blocker, history) and remembers why Loltab
 * stopped, if it ever does, so the next start can say so instead of closing without a word.
 */
class LoltabApp : Application() {
	override fun onCreate() {
		super.onCreate()
		prefs = Prefs(this)
		Stats.init(this)
		Store.init(this)
		ForHome.init(this)
		Reports.init(this)
		registerActivityLifecycleCallbacks(InUse(Reports::hello))
		LiSync.init(this, prefs)
		val previous = Thread.getDefaultUncaughtExceptionHandler()
		Thread.setDefaultUncaughtExceptionHandler { thread, error ->
			try {
				File(filesDir, CRASH_FILE).writeText("Thread: ${thread.name}\n" + describe(error))
			} catch (e: Throwable) {
				// Nothing more we can do.
			}
			previous?.uncaughtException(thread, error)
		}
	}

	companion object {
		private const val CRASH_FILE = "last-crash.txt"

		lateinit var prefs: Prefs
			private set

		private var browsing = false

		/** The ad blocker, when the first window opens (not when another app only asked for a sync of the settings). */
		fun startBrowsing(context: Context) {
			if (browsing) return
			browsing = true
			Blocker.start(context, prefs)
			// Service workers fetch on their own; their requests go through the blocker too.
			ServiceWorkers.install()
		}

		private val cookieSaver = java.util.concurrent.Executors.newSingleThreadExecutor()
		private val cookiesWaiting = java.util.concurrent.atomic.AtomicBoolean()

		/** Cookies to the disk after a page has loaded, off the main thread (it waits for the disk). */
		fun saveCookies() {
			if (!cookiesWaiting.compareAndSet(false, true)) return
			cookieSaver.execute {
				cookiesWaiting.set(false)
				try {
					android.webkit.CookieManager.getInstance().flush()
				} catch (e: Exception) {
					// the WebView is being updated: the next page saves them
				}
			}
		}

		/** Version, device and stack trace, short enough to read on a TV. */
		fun describe(error: Throwable): String {
			val device = "Loltab ${BuildConfig.VERSION_NAME} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · " +
				"${Build.MANUFACTURER} ${Build.MODEL}"
			val trace = Log.getStackTraceString(error).lines().take(60).joinToString("\n")
			return "$device\n\n$trace"
		}

		/** The last crash report, once (it is deleted when read). */
		fun takeLastCrash(context: Context): String? {
			val f = File(context.filesDir, CRASH_FILE)
			if (!f.exists()) return null
			val text = try {
				f.readText()
			} catch (e: Exception) {
				null
			}
			f.delete()
			return text
		}
	}
}

/** Requests made by websites' service workers get the same ad blocking as the pages. */
object ServiceWorkers {
	fun install() {
		if (!androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.SERVICE_WORKER_BASIC_USAGE) ||
			!androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.SERVICE_WORKER_SHOULD_INTERCEPT_REQUEST)
		) return
		try {
			androidx.webkit.ServiceWorkerControllerCompat.getInstance().setServiceWorkerClient(object : androidx.webkit.ServiceWorkerClientCompat() {
				override fun shouldInterceptRequest(request: android.webkit.WebResourceRequest): android.webkit.WebResourceResponse? {
					val uri = request.url
					val host = uri.host ?: return null
					if (uri.scheme != "https" && uri.scheme != "http") return null
					val url = uri.toString()
					val type = app.loltab.browser.filters.FilterEngine.guessType(url, request.requestHeaders?.get("Accept"), false)
					// The worker's own site isn't known here: rules that depend on it are skipped.
					val v = Blocker.decide(url, host, null, type)
					if (!v.block) return null
					Stats.blocked()
					return android.webkit.WebResourceResponse("text/plain", "utf-8", 204, "No Content", emptyMap(), java.io.ByteArrayInputStream(ByteArray(0)))
				}
			})
		} catch (e: Exception) {
			// Not available on this WebView.
		}
	}
}
