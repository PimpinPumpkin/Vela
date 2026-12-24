package app.vela.media

import android.service.notification.NotificationListenerService

/**
 * The notification access Android asks of an app that reads other apps' media sessions
 * ([NowPlaying]). It reads no notification: it only tells [NowPlaying] when access starts or ends.
 * With the media strip off it asks Android to unbind it, so Vela is not kept running for it.
 */
class MediaListener : NotificationListenerService() {
    override fun onListenerConnected() {
        if (!NowPlaying.on.value) runCatching { requestUnbind() }
        NowPlaying.refresh(this)
    }

    override fun onListenerDisconnected() {
        NowPlaying.refresh(this)
    }
}
