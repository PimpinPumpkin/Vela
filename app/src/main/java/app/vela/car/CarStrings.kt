package app.vela.car

import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.car.app.CarContext

/** A string in Vela's language. The car context's own resources take the head unit's
 *  configuration, its language included, so car text reads the application's, which follow the
 *  language picked in Settings and its changes (SPEC 9.4). */
fun CarContext.appString(@StringRes id: Int, vararg args: Any?): String {
    val app = applicationContext
    return if (args.isEmpty()) app.getString(id) else app.getString(id, *args)
}

fun CarContext.appQuantityString(@PluralsRes id: Int, quantity: Int, vararg args: Any?): String =
    applicationContext.resources.getQuantityString(id, quantity, *args)
