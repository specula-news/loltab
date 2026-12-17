package app.loltab.browser

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Downloads an APK from GitHub and hands it to Android's installer, which asks you to confirm.
 * Used for Loltab's own updates.
 */
object Installer {
	private val cancelled = HashSet<String>()

	fun cancel(id: String) {
		synchronized(this) { cancelled.add(id) }
	}

	private fun isCancelled(id: String): Boolean = synchronized(this) { cancelled.contains(id) }

	/** Whether Android lets Loltab install apps ("Install unknown apps"). */
	fun canInstall(context: Context): Boolean =
		Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()

	/**
	 * Downloads [url] into the cache; [onProgress] gets (percent, doneBytes, totalBytes).
	 * Runs on the calling (background) thread.
	 */
	fun download(context: Context, id: String, url: String, expectedSize: Long, onProgress: (Int, Long, Long) -> Unit): File {
		synchronized(this) { cancelled.remove(id) }
		if (!Net.isUpdateAllowed(url)) throw IOException("Address not allowed")
		val dir = File(context.cacheDir, "apk").apply { mkdirs() }
		val file = File(dir, "$id.apk")
		file.delete()
		val c = URL(url).openConnection() as HttpURLConnection
		c.connectTimeout = 15_000
		c.readTimeout = 30_000
		c.instanceFollowRedirects = true
		c.setRequestProperty("User-Agent", "Loltab")
		c.setRequestProperty("Accept", "application/octet-stream")
		try {
			val code = c.responseCode
			if (code !in 200..299) throw IOException("Download failed (HTTP $code)")
			val headerSize = c.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L
			val total = if (headerSize > 0) headerSize else expectedSize
			var done = 0L
			var last = -1
			c.inputStream.use { input ->
				file.outputStream().use { output ->
					val buf = ByteArray(64 * 1024)
					while (true) {
						if (isCancelled(id)) throw IOException("cancelled")
						val n = input.read(buf)
						if (n < 0) break
						output.write(buf, 0, n)
						done += n
						val percent = if (total > 0) (done * 100 / total).toInt().coerceIn(0, 100) else -1
						if (percent != last) {
							last = percent
							onProgress(percent, done, total)
						}
					}
				}
			}
			if (total > 0 && done != total) throw IOException("The download was cut off")
			return file
		} catch (e: Exception) {
			file.delete()
			throw e
		} finally {
			c.disconnect()
		}
	}

	/** Gives the APK to Android's installer; [InstallReceiver] shows the confirmation screen. */
	fun install(context: Context, apk: File, ownPackage: Boolean) {
		val installer = context.packageManager.packageInstaller
		val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
		if (ownPackage) params.setAppPackageName(context.packageName)
		params.setSize(apk.length())
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) params.setInstallReason(PackageManager.INSTALL_REASON_USER)
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && ownPackage) {
			params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
		}
		val sessionId = installer.createSession(params)
		val session = installer.openSession(sessionId)
		try {
			apk.inputStream().use { input ->
				session.openWrite("base.apk", 0, apk.length()).use { output ->
					input.copyTo(output, 64 * 1024)
					session.fsync(output)
				}
			}
			val intent = Intent(context, InstallReceiver::class.java).setPackage(context.packageName)
			var flags = PendingIntent.FLAG_UPDATE_CURRENT
			if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) flags = flags or PendingIntent.FLAG_MUTABLE
			val pending = PendingIntent.getBroadcast(context, sessionId, intent, flags)
			session.commit(pending.intentSender)
		} catch (e: Exception) {
			session.abandon()
			throw e
		} finally {
			session.close()
		}
	}
}

/** The installer's answer: shows its confirmation screen, or reports a failure. */
class InstallReceiver : BroadcastReceiver() {
	override fun onReceive(context: Context, intent: Intent) {
		when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
			PackageInstaller.STATUS_PENDING_USER_ACTION -> {
				val confirm: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
					intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
				} else {
					@Suppress("DEPRECATION")
					intent.getParcelableExtra(Intent.EXTRA_INTENT)
				}
				if (confirm != null) {
					confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
					try {
						context.startActivity(confirm)
					} catch (e: Exception) {
						Toast.makeText(context, "Couldn't open the installer: ${e.message}", Toast.LENGTH_LONG).show()
					}
				}
			}
			PackageInstaller.STATUS_SUCCESS -> Unit
			PackageInstaller.STATUS_FAILURE_ABORTED -> Toast.makeText(context, "Installation cancelled", Toast.LENGTH_SHORT).show()
			else -> {
				val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "error $status"
				Toast.makeText(context, "Installation failed: $message", Toast.LENGTH_LONG).show()
				Reports.problem("install failed", message)
			}
		}
	}
}
