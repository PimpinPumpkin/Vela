package app.vela.ui.place

import app.vela.core.model.TransitLine

/** Every line that can be taken for this ride, the ridden one alone when it is the only one. */
internal fun TransitLine.lineChoices(): List<TransitLine> = choices.ifEmpty { listOf(this) }

/** Lines boarded at the same sign, which share one mark. A line that is its own sign has none. */
internal fun sameVehicle(a: TransitLine, b: TransitLine) =
    a.mode == b.mode && a.networkIcon == b.networkIcon && (a.lineIcon == null) == (b.lineIcon == null)

/** A shared mark starts a run. A wrapping row can also break after four names or 24 letters. */
internal fun lineRuns(lines: List<TransitLine>, wrap: Boolean = false): List<List<TransitLine>> {
    val runs = mutableListOf<MutableList<TransitLine>>()
    var letters = 0
    for (line in lines) {
        val run = runs.lastOrNull()
        if (run == null || !sameVehicle(run.first(), line) || wrap && (run.size == 4 || letters + line.name.length > 24)) {
            runs += mutableListOf(line)
            letters = 0
        } else run += line
        letters += line.name.length
    }
    return runs
}

/** Start with a mark per ride. Offer each ride one line per round until it no longer fits. */
internal fun fitLines(choices: List<Int>, room: Float, width: (List<Int>) -> Float): List<Int> {
    val shown = MutableList(choices.size) { 0 }
    for (n in 1..(choices.maxOrNull() ?: 0)) {
        var added = false
        for (i in choices.indices) {
            if (choices[i] < n || shown[i] != n - 1) continue
            shown[i] = n
            if (width(shown) > room) shown[i]-- else added = true
        }
        if (!added) break
    }
    return shown
}
