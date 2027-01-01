package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf

/** Where the name of the road you are driving is shown during navigation (issue #288 asked for
 *  it under the arrow; that pill cannot be centered for long names because it is pinned to the
 *  arrow, so the default is Google's fixed spot above the bottom bar). Values: "off", "bar", "puck". */
object RoadLabel {
    const val OFF = "off"
    const val BAR = "bar"
    const val PUCK = "puck"
    /** Inside the nav bar, where the lift chevron sits (issue #553). */
    const val IN_BAR = "inbar"
    val mode = mutableStateOf(PUCK)

    fun init(context: Context) {
        mode.value = prefs(context).getString(KEY, PUCK) ?: PUCK
    }

    fun set(context: Context, value: String) {
        mode.value = value
        prefs(context).edit().putString(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "road_label"
}

/** The navigation arrow's size and colors (issue #344): three sizes for eyes that want a bigger
 *  target, and a white-disc variant so the puck does not blend into the blue route line. Both the
 *  follow-mode Compose overlay and the map symbol draw from the same bitmap, so one holder feeds
 *  both. A change of [key] replaces the symbol's image on the loaded style (VelaMapView), and a
 *  tap on the arrow while navigating opens the icon choice (PuckPicker). */
object PuckStyle {
    const val SIZE_NORMAL = "normal"
    const val SIZE_LARGE = "large"
    const val SIZE_XL = "xl"
    const val STYLE_BLUE = "blue"
    const val STYLE_WHITE = "white"
    val size = mutableStateOf(SIZE_NORMAL)
    val style = mutableStateOf(STYLE_BLUE)

    fun scale(): Float = when (size.value) {
        SIZE_LARGE -> 1.25f
        SIZE_XL -> 1.5f
        else -> 1f
    }
    fun whiteDisc(): Boolean = style.value == STYLE_WHITE
    fun key(): String = "${size.value}/${style.value}/${shape.value}/${carColor.value}"

    /** The nav icon (discussion #611): the arrow, or a top-down car in [carColor]. */
    const val SHAPE_ARROW = "arrow"
    const val SHAPE_CAR = "car"
    const val SHAPE_UFO = "ufo"
    const val SHAPE_SHIP = "ship"
    const val SHAPE_DUCK = "duck"
    /** The two detailed 3D cars (`ui/map/car`), in [carColor] too. */
    const val SHAPE_HATCHBACK = "hatchback"
    const val SHAPE_COUPE = "coupe"
    val CAR_COLORS = listOf("red", "blue", "white", "green", "yellow")
    /** Metallic paints the detailed cars have besides [CAR_COLORS]; the simple car draws them flat. */
    val PEARL_COLORS = listOf("pearl", "brightpearl", "gunmetal")
    val shape = mutableStateOf(SHAPE_ARROW)
    val carColor = mutableStateOf("red")
    fun isCar(): Boolean = shape.value == SHAPE_CAR || detailedCar(shape.value) != null

    /** The model file of a detailed car, or null for the other icons. */
    fun detailedCar(shape: String): String? = when (shape) {
        SHAPE_HATCHBACK -> app.vela.ui.map.car.CarModel.HATCHBACK
        SHAPE_COUPE -> app.vela.ui.map.car.CarModel.COUPE
        else -> null
    }

    fun setShape(context: Context, value: String) {
        shape.value = value
        prefs(context).edit().putString(KEY_SHAPE, value).apply()
    }

    fun setCarColor(context: Context, value: String) {
        carColor.value = value
        prefs(context).edit().putString(KEY_CAR_COLOR, value).apply()
    }

    fun init(context: Context) {
        val p = prefs(context)
        size.value = p.getString(KEY_SIZE, SIZE_NORMAL) ?: SIZE_NORMAL
        style.value = p.getString(KEY_STYLE, STYLE_BLUE) ?: STYLE_BLUE
        shape.value = p.getString(KEY_SHAPE, SHAPE_ARROW) ?: SHAPE_ARROW
        carColor.value = p.getString(KEY_CAR_COLOR, "red")?.takeIf { it in CAR_COLORS || it in PEARL_COLORS } ?: "red"
        val dm = context.resources.displayMetrics
        screenFit = (minOf(dm.widthPixels, dm.heightPixels) / FIT_FULL_PX).coerceIn(FIT_MIN, 1f)
    }

    /** The phone arrow's share of a screen narrower than [FIT_FULL_PX]: its size is in pixels, so
     *  on an 800 by 480 screen it covered 42% of the width (#911). 1 on a 1080 px wide screen or
     *  larger, which keeps those as they were. */
    var screenFit = 1f
        private set
    private const val FIT_FULL_PX = 1080f
    private const val FIT_MIN = 0.4f

    /** [scale] fitted to this phone's screen ([screenFit]); the car screen sizes its own. */
    fun phoneScale(): Float = scale() * screenFit

    fun setSize(context: Context, value: String) {
        size.value = value
        prefs(context).edit().putString(KEY_SIZE, value).apply()
    }

    fun setStyle(context: Context, value: String) {
        style.value = value
        prefs(context).edit().putString(KEY_STYLE, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY_SIZE = "puck_size"
    private const val KEY_STYLE = "puck_style"
    private const val KEY_SHAPE = "puck_shape"
    private const val KEY_CAR_COLOR = "puck_car_color"
}

/** "Prefer buttons over swipes": keeps a discrete button wherever a gesture has one (today: the
 *  step-list button on the nav bar beside the swipe-up handle). Off by default; keypad-first
 *  devices behave as if it were on. */
/**
 * The picture-in-picture layout (user 2026-10-02). On (the default): the turn card across the top
 * with the time left along the bottom, which says more. Off: one bar along the bottom, Google's
 * mini map. The user tried Google's as the default the same day and went back.
 */
object PipTurnCard {
    val on = mutableStateOf(true)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, true)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "pip_turn_card"
}

object PreferButtons {
    val on = mutableStateOf(false)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, false)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "prefer_buttons"
}

/**
 * Where the PAUSE control sits during a drive (user 2026-09-18).
 *
 * On (the default) it takes the nav bar's right slot, which on a touch phone is an empty 54 dp
 * spacer holding the figures centered against End, and the right-edge stack keeps a plain mute
 * button. That puts the drive's two "hold something" controls where each is actually reached for:
 * pause beside End and the trip figures, mute up with the other map controls, neither of them
 * behind a pop-out.
 *
 * Off restores the combined button in the stack (tap opens, second tap pauses, long press mutes).
 *
 * The bar's right slot is also where the step-list button goes when it is asked for, and that
 * button wins: `PreferButtons` and a keypad-first device asked for a discrete target, so taking it
 * away to make room for this one is the wrong trade. The chevron handle opens the step list on its
 * own in both layouts, so nothing becomes unreachable either way.
 */
object PauseInBar {
    val on = mutableStateOf(true)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, true)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "nav_pause_in_bar"
}

/**
 * What happens to a faster-route offer nobody answers (issue #594).
 *
 * The offer used to sit there until it was answered, which is a prompt covering part of the map
 * asking a driver to make a decision with their hands on the wheel. It always resolves itself now.
 * On (the default, and what Google does) an unanswered offer is TAKEN: the route it names is
 * faster, that is the whole reason it appeared, and the drive continues either way. Off, it is
 * dismissed instead, for anyone who would rather keep the route they chose unless they say so.
 *
 * "Leave it on screen" is deliberately not one of the choices.
 *
 * With the switch on, [minSave] is the least saving an unanswered offer is taken for (issue #1029).
 * A smaller one is not offered, unless [offerSmaller] is on: then it is shown, a tap takes it, and at
 * zero it is dismissed. The engine reads both through `RoutingPrefs`.
 */
object FasterRouteAuto {
    /** True = take it, false = let it go. */
    val accept = mutableStateOf(true)

    /** Minutes an unanswered offer must save to be taken, one of [MIN_SAVE_CHOICES]; 0 is any. */
    val minSave = mutableStateOf(0)

    /** "Still offer smaller savings": an offer under [minSave] is still made (pref
     *  `faster_route_offer_smaller`, off). */
    val offerSmaller = mutableStateOf(false)

    val MIN_SAVE_CHOICES = listOf(0, 3, 5, 10)

    fun init(context: Context) {
        accept.value = prefs(context).getBoolean(KEY, true)
        minSave.value = prefs(context).getInt(MIN_KEY, 0)
        offerSmaller.value = prefs(context).getBoolean(SMALLER_KEY, false)
        mirror()
    }

    fun set(context: Context, value: Boolean) {
        accept.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
        mirror()
    }

    fun setMinSave(context: Context, minutes: Int) {
        minSave.value = minutes
        prefs(context).edit().putInt(MIN_KEY, minutes).apply()
        mirror()
    }

    fun setOfferSmaller(context: Context, value: Boolean) {
        offerSmaller.value = value
        prefs(context).edit().putBoolean(SMALLER_KEY, value).apply()
        mirror()
    }

    /** The minimum only applies while the switch is on, where Settings shows it. */
    private fun mirror() {
        app.vela.core.data.RoutingPrefs.fasterMinMinutes = if (accept.value) minSave.value else 0
        app.vela.core.data.RoutingPrefs.fasterOfferSmaller = offerSmaller.value
    }

    /**
     * Whether an offer nobody answered is taken. [savingSeconds] is the saving the card shows, and
     * it is compared in the whole minutes the card prints (`formatDuration` rounds half up), so a
     * card that reads "3 min" meets a 3 minute minimum.
     */
    fun takes(switchOn: Boolean, savingSeconds: Double, minMinutes: Int): Boolean =
        switchOn && (minMinutes <= 0 || Math.round(savingSeconds / 60.0) >= minMinutes)

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "faster_route_auto"
    private const val MIN_KEY = "faster_route_min_save"
    private const val SMALLER_KEY = "faster_route_offer_smaller"
}

/** Drives start north-up and flat instead of heading-up (issue #612, pref `nav_north_up`, off).
 *  The map's compass still toggles it during a drive. */
object NavNorthUp {
    val on = mutableStateOf(false)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, false)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "nav_north_up"
}
