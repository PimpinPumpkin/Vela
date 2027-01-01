package app.vela.core.i18n

import app.vela.core.model.LaneSide
import java.util.Locale
import kotlin.math.roundToInt

/** Catalan navigation instructions. Road and destination names remain unchanged. */
object CaNavStrings : NavStrings {
    override val locale: Locale = Locale.forLanguageTag("ca-ES")

    override fun ferry() = "Agafa el ferri"
    override fun toTrackStart() = "Ves a l'inici de la ruta"
    override fun backToTrack() = "Torna a la ruta"
    override fun trackStarted() = "Ruta iniciada."
    override fun trackLeft() = "Has sortit de la ruta."
    override fun trackFollowing() = "Tornes a seguir la ruta."

    private fun modWord(mod: String?): String = when (mod.orEmpty().trim().lowercase(Locale.ROOT)) {
        "left" -> "a l'esquerra"
        "right" -> "a la dreta"
        "slight left" -> "lleugerament a l'esquerra"
        "slight right" -> "lleugerament a la dreta"
        "sharp left" -> "pronunciadament a l'esquerra"
        "sharp right" -> "pronunciadament a la dreta"
        "straight" -> "recte"
        else -> ""
    }

    private fun turn(mod: String?, roadPart: String): String = when (mod.orEmpty().trim().lowercase(Locale.ROOT)) {
        "uturn" -> "Fes un canvi de sentit$roadPart"
        "straight" -> "Continua recte$roadPart"
        else -> "Gira ${modWord(mod)}".trimEnd() + roadPart
    }

    private fun exitOrdinal(n: Int): String = when (n) {
        1 -> "primera"
        2 -> "segona"
        3 -> "tercera"
        4 -> "quarta"
        5 -> "cinquena"
        6 -> "sisena"
        7 -> "setena"
        8 -> "vuitena"
        9 -> "novena"
        10 -> "desena"
        11 -> "onzena"
        12 -> "dotzena"
        13 -> "tretzena"
        14 -> "catorzena"
        15 -> "quinzena"
        16 -> "setzena"
        17 -> "dissetena"
        18 -> "divuitena"
        19 -> "dinovena"
        20 -> "vintena"
        else -> "${n}a"
    }

    override fun phrase(type: String, mod: String?, road: String?, dest: String?, exitNo: String?, rbExit: Int?): String {
        val per = if (road != null) " per $road" else ""
        val towards = if (dest != null) " en direcció a $dest" else per
        val merge = when {
            dest != null -> " en direcció a $dest"
            road != null -> " a $road"
            else -> ""
        }
        val modifier = mod.orEmpty().trim().lowercase(Locale.ROOT)
        val m = modWord(mod)
        return when (type) {
            "depart" -> if (road != null) "Circula per $road" else "Inicia la ruta"
            "arrive" -> "Has arribat a la destinació"
            "turn", "end of road" -> turn(mod, per)
            "continue", "new name" -> when {
                modifier == "uturn" -> "Fes un canvi de sentit$per"
                m.isNotBlank() && m != "recte" -> "Mantén-te $m$per"
                else -> "Continua$per"
            }
            "merge" -> "Incorpora't$merge"
            "on ramp", "ramp" -> when {
                modifier.contains("right") -> "Agafa l'accés de la dreta$towards"
                modifier.contains("left") -> "Agafa l'accés de l'esquerra$towards"
                else -> "Agafa l'accés$towards"
            }
            "off ramp" -> if (exitNo != null) "Agafa la sortida $exitNo$towards" else "Agafa la sortida$towards"
            "fork" -> if (m.isNotBlank() && m != "recte") "Mantén-te $m$towards" else "Continua recte$towards"
            "roundabout", "rotary", "exit roundabout", "exit rotary" -> when {
                rbExit != null && rbExit > 0 -> "A la rotonda, agafa la ${exitOrdinal(rbExit)} sortida$per"
                type.startsWith("exit") -> "Surt de la rotonda$per"
                else -> "Entra a la rotonda$per"
            }
            "roundabout turn" -> "A la rotonda, " + turn(mod, per).replaceFirstChar { it.lowercaseChar() }
            "uturn" -> "Fes un canvi de sentit$per"
            else -> if (m.isNotBlank() || modifier == "uturn") turn(mod, per) else "Continua$per"
        }
    }

    override fun passLights(count: Int): String = when {
        count <= 0 -> ""
        count == 1 -> "Passa aquest semàfor"
        else -> "Passa els pròxims $count semàfors"
    }

    override fun lightThen(lead: String, instruction: String) = "$lead, i després " +
        instruction.replaceFirstChar { it.lowercaseChar() }

    override fun atLight(instruction: String) = "Al semàfor, " + instruction.replaceFirstChar { it.lowercaseChar() }
    override fun atStop(instruction: String) = "Al senyal de STOP, " + instruction.replaceFirstChar { it.lowercaseChar() }
    override fun atNextStop(instruction: String) = "Al pròxim senyal de STOP, " + instruction.replaceFirstChar { it.lowercaseChar() }
    override fun atNextLight(instruction: String) = "Al pròxim semàfor, " + instruction.replaceFirstChar { it.lowercaseChar() }
    override fun pastThenNextLight(instruction: String) = "Passa aquest semàfor. Al següent, " +
        instruction.replaceFirstChar { it.lowercaseChar() }

    override fun spokenDistance(meters: Double, imperial: Boolean): String = if (imperial) {
        val feet = meters * 3.28084
        if (feet < 800) {
            val rounded = if (feet < 100) maxOf(10, (feet / 10).roundToInt() * 10)
                else (feet / 50).roundToInt() * 50
            "$rounded peus"
        } else {
            val miles = (meters / 1609.34 * 10).roundToInt() / 10.0
            if (miles == 1.0) "1 milla" else "${caNum(miles)} milles"
        }
    } else {
        if (meters < 950) "${(meters / 10).roundToInt() * 10} metres"
        else {
            val km = (meters / 100).roundToInt() / 10.0
            if (km == 1.0) "1 quilòmetre" else "${caNum(km)} quilòmetres"
        }
    }

    private fun caNum(x: Double): String = x.toString().removeSuffix(".0").replace('.', ',')

    override fun inThen(distancePhrase: String, instruction: String) =
        "D'aquí a $distancePhrase, " + instruction.replaceFirstChar { it.lowercaseChar() }

    override fun inThenName(distancePhrase: String, line: String) = "D'aquí a $distancePhrase, $line"

    override fun arrived() = "Has arribat"
    override fun destinationSide(left: Boolean) = "La destinació és ${stopSide(left)}"
    override fun destinationAhead() = "La destinació serà més endavant"
    override fun destinationWillBe(left: Boolean?) = "La destinació serà ${stopSide(left)}"

    override fun startNav(firstInstruction: String) = "S'inicia la navegació. $firstInstruction"

    override fun headCardinal(cardinal: String): String? = when (cardinal.lowercase(Locale.ROOT)) {
        "north" -> "Ves cap al nord"
        "northeast" -> "Ves cap al nord-est"
        "east" -> "Ves cap a l'est"
        "southeast" -> "Ves cap al sud-est"
        "south" -> "Ves cap al sud"
        "southwest" -> "Ves cap al sud-oest"
        "west" -> "Ves cap a l'oest"
        "northwest" -> "Ves cap al nord-oest"
        else -> null
    }

    override fun continueFor(road: String, length: String) = "Continua per $road durant $length"
    override fun continueAhead(length: String) = "Continua durant $length"

    private fun stopSide(left: Boolean?): String = when (left) {
        true -> "a l'esquerra"
        false -> "a la dreta"
        null -> "més endavant"
    }

    override fun reachedStop(label: String) = if (label.isNotBlank()) "Has arribat a $label" else "Has arribat a la parada"
    override fun stopAhead(label: String, left: Boolean?) = "${label.ifBlank { "La parada" }} serà ${stopSide(left)}"
    override fun thenStop(instruction: String, label: String, left: Boolean?) =
        "$instruction, i després ${label.ifBlank { "la parada" }} serà ${stopSide(left)}"

    override fun intoLot(turnLeft: Boolean) = "Gira ${stopSide(turnLeft)} per entrar a l'aparcament"
    override fun intoLotShort() = "Aparcament"
    override fun intoLotThen(turnLeft: Boolean, label: String, left: Boolean?) =
        thenStop(intoLot(turnLeft), label, left)

    override fun thenNext(instruction: String, next: String) =
        "$instruction, i després " + next.replaceFirstChar { it.lowercaseChar() }

    override fun fasterRoute(firstInstruction: String) = "Agafem la ruta més ràpida. $firstInstruction"
    override fun rerouting() = "S'està recalculant la ruta"
    override fun fasterRouteAvailable(minutes: Int) = if (minutes == 1)
        "Hi ha una ruta més ràpida. Estalviaràs aproximadament un minut."
    else "Hi ha una ruta més ràpida. Estalviaràs uns $minutes minuts."
    override fun stopsNotIncluded() = "No s'han pogut incloure les parades en aquesta ruta. Ho continuaré intentant."
    override fun leftYourRoute() = "Has sortit de la ruta desada. Agafem el camí més ràpid."

    override fun voiceTest() = "Les indicacions de veu estan activades. D'aquí a 400 metres, gira a la dreta."

    override fun useLanes(side: LaneSide, count: Int): String {
        val sideWord = when (side) {
            LaneSide.LEFT -> "de l'esquerra"
            LaneSide.RIGHT -> "de la dreta"
            LaneSide.CENTER -> "del centre"
        }
        return if (count > 1) "Utilitza els $count carrils $sideWord" else "Utilitza el carril $sideWord"
    }
}
