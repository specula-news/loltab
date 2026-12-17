package app.loltab.browser

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Another of your apps (Lolflix, LolTube) pressed "Sync all my apps now": Loltab syncs its settings with the cloud
 * too, in the background, when you are signed in to Li'Server here. It gives nothing back to whoever asks.
 */
class CloudSyncReceiver : BroadcastReceiver() {
	override fun onReceive(context: Context, intent: Intent) {
		if (intent.action != LiSync.ACTION_SYNC) return
		val pending = goAsync()
		Thread({
			try {
				LiSync.syncAsked()
			} catch (e: Exception) {
				// nothing to tell: the next start syncs anyway
			} finally {
				pending.finish()
			}
		}, "cloud-sync").start()
	}
}
