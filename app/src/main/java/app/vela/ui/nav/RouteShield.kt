package app.vela.ui.nav

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.vela.core.nav.ShieldType
import app.vela.core.nav.parseRouteRef
import app.vela.ui.map.RoadBadges

/** How far a badge grows with the text around it: with the font scale, up to this. */
private const val SHIELD_MAX_SCALE = 1.6f

/** The badge's scale at the current font scale. Never below 1, so small text keeps today's badge. */
@Composable
private fun shieldScale(): Float = LocalDensity.current.fontScale.coerceIn(1f, SHIELD_MAX_SCALE)

/** The road's own sign for a label ("I-80 E", "US 50", "CA-99"): the map's drawing ([RoadBadges]) for an interstate, a US route, a
 *  state's circle and a province's shield, in the sign's day colors in both themes, and the plain bordered chip as the fallback.
 *  A US system is read off the label ([parseRouteRef]); elsewhere a drive's map says which road it is ([RoadSigns]), and its sign is the
 *  one the map has. [ink]/[dim] color the generic chip + the trailing cardinal
 *  so those blend with the banner. */
@Composable
internal fun RouteShield(label: String, ink: Color, dim: Color) {
    val ref = parseRouteRef(label)
    RoadSigns.badge(label)?.let { return SignBadge(it.form, it.text, ref.direction, dim) }
    when (ref.type) {
        ShieldType.INTERSTATE -> SignBadge("int.b", ref.number, ref.direction, dim)
        ShieldType.US_ROUTE -> SignBadge("us.w", ref.number, ref.direction, dim)
        ShieldType.STATE -> SignBadge(if (ref.raw.trim().take(2).uppercase() in PROVINCES) "chev.w" else "round.w", ref.number, ref.direction, dim)
        ShieldType.GENERIC -> GenericChip(ref.raw, ink)
    }
}

/** Two letters before a number that stand for a Canadian province, not a US state. */
private val PROVINCES = setOf("AB", "BC", "MB", "NB", "NL", "NS", "NT", "NU", "ON", "PE", "QC", "SK", "YT")

/** The direction beside a shield in the card's language ("NORTH" in English, as Google's card
 *  writes it); the letter where the language has no words for it. */
private fun shieldDirection(letter: String): String =
    app.vela.core.i18n.NavStringsRegistry.current().shieldDirection(letter)

/** The map's badge at the card's size: an interstate is 32 dp high here, 22 on the map. It grows with large text ([shieldScale]). */
@Composable
private fun SignBadge(form: String, number: String, direction: String?, dim: Color) {
    val density = LocalDensity.current.density
    val card = cardBadge(form, number)
    val scale = card.scale * shieldScale()
    val image = remember(form, number, density, scale) {
        RoadBadges.bitmap(RoadBadges.Badge(form, number), RoadBadges.Look.DAY, density * scale, textSp = card.textSp, minWidth = card.minWidth)
            .asImageBitmap()
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Image(image, contentDescription = number, modifier = Modifier.size(width = (image.width / density).dp, height = (image.height / density).dp))
        direction?.let {
            Spacer(Modifier.width(4.dp))
            Text(shieldDirection(it), color = dim, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
        }
    }
}

private const val CARD_SCALE = 1.45f

/** How the card draws a badge: its [scale] over the map's, the number's size and the least width of the shape. */
internal data class CardBadgeSize(val scale: Float, val textSp: Float, val minWidth: Float)

/** Google's card draws an Interstate and a US route 32 dp high, the number larger than on the map and the shield wider:
 *  measured on stills of a 720 px phone (1.75 px a dp), US 101 is 76 x 56 px and an Interstate of two digits 60 x 56 px.
 *  Every other sign stays the map's badge at [CARD_SCALE]. */
internal fun cardBadge(form: String, number: String): CardBadgeSize = when (form) {
    "int.b" -> CardBadgeSize(1.475f, 11.5f, if (number.length >= 2) 19.25f else 0f)
    "us.w" -> CardBadgeSize(1.675f, 11.5f, 0f)
    else -> CardBadgeSize(CARD_SCALE, RoadBadges.SP, 0f)
}

/** The original plain bordered chip — kept as the fallback for refs we don't have a shape for. */
@Composable
private fun GenericChip(label: String, ink: Color) {
    Surface(color = Color.Transparent, shape = RoundedCornerShape(5.dp), border = BorderStroke(1.5.dp, ink)) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}
