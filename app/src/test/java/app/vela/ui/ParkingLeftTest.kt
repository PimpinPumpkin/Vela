package app.vela.ui

import android.content.SharedPreferences
import app.vela.core.data.ParkingStore
import app.vela.core.model.ParkedSpot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.lang.reflect.Proxy

class ParkingLeftTest {
    private val map = HashMap<String, Any?>()
    private fun <T> proxy(c: Class<T>, f: (String, Array<Any?>) -> Any?): T =
        c.cast(Proxy.newProxyInstance(c.classLoader, arrayOf(c)) { _, m, a -> f(m.name, a ?: emptyArray()) })!!
    private lateinit var editor: SharedPreferences.Editor
    private val store = run {
        editor = proxy(SharedPreferences.Editor::class.java) { n, a -> if (n.startsWith("put")) map[a[0] as String] = a[1] else if (n == "remove") map.remove(a[0]); if (n == "apply") null else editor }
        val prefs = proxy(SharedPreferences::class.java) { n, a -> if (n == "edit") editor else map[a[0]] ?: a[1] }
        ParkingStore(object : android.content.ContextWrapper(null) { override fun getSharedPreferences(n: String?, m: Int) = prefs })
    }
    private val spot = ParkedSpot(38.5449, -121.7405, 1_000L)

    @Test fun aSpotTheCarHasLeftStaysSavedButStartsNoDrive() {
        store.save(spot)
        assertEquals(store.current(), store.carSpot())
        store.markLeft()
        assertNull(store.carSpot())
        assertEquals(spot, store.history().single())
        store.restore(spot)
        assertEquals(store.current(), store.carSpot())
    }
}
