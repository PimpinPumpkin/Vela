package app.vela.ui.map

import app.vela.core.gtiles.GTileKey
import app.vela.core.nav.LaneCorridor
import kotlinx.coroutines.flow.Flow

/** Google's street tiles before the turns of a drive, for its lane rows: out of the tiles [GoogleAreas] keeps for the ground, and with its requests. */
internal object LaneTiles : LaneCorridor.Held {
    override val arrivals: Flow<Int> get() = GoogleAreas.turnsCame
    override fun tile(key: GTileKey): ByteArray? = GoogleAreas.turnTile(key)
    override fun want(tiles: List<GTileKey>) = GoogleAreas.wantTurns(tiles)
}
