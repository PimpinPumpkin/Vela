package app.vela.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle

/**
 * Opens a web page in the phone's own browser drawn over Vela (a Custom Tab), so closing it leads
 * back to the place. Vela sees nothing of the page, and the page gets what it gets in the browser.
 * The extras are the whole protocol, so no library is needed: a browser without Custom Tabs ignores
 * them and opens the page as before.
 *
 * Only a browser may answer. Google's reservation pages are under google.com/maps, which Vela itself
 * opens on a phone where it is set to: the button would come straight back here and show nothing.
 */
object InAppBrowser {
    fun open(context: Context, url: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        if (url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)) {
            // A null session is what makes it a tab over the app that opens it.
            intent.putExtras(Bundle().apply { putBinder(EXTRA_SESSION, null) })
            intent.putExtra(EXTRA_TITLE, 1) // the page's title beside its address
            // A link with no host matches browsers alone, since every other app names its hosts.
            intent.selector = Intent(Intent.ACTION_VIEW, Uri.fromParts("https", "", null)).addCategory(Intent.CATEGORY_BROWSABLE)
        }
        runCatching { context.startActivity(intent) }.onFailure {
            intent.selector = null // no browser said yes: whatever app takes the link
            runCatching { context.startActivity(intent) }
        }
    }

    private const val EXTRA_SESSION = "android.support.customtabs.extra.SESSION"
    private const val EXTRA_TITLE = "android.support.customtabs.extra.TITLE_VISIBILITY"
}
