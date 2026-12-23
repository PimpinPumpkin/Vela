package app.vela.ui.place

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * One place for the colors, type and measures of the place page and the results list, measured on Google Maps on a phone.
 */

internal object PlaceLook {
    fun card(dark: Boolean) = if (dark) Color(0xFF1A2122) else Color(0xFFEFF5F6)
    /** The wide gray pills: See all reviews, See the menu, More, See all hotels. */
    fun pill(dark: Boolean) = if (dark) Color(0xFF303637) else Color(0xFFE3E9EA)
    /** Review topics and Vela's own feature chips. */
    fun chip(dark: Boolean) = if (dark) Color(0xFF303030) else Color(0xFFF2F2F2)
    /** Cards that stand on the page by themselves: places inside this one, similar places. */
    fun tile(dark: Boolean) = if (dark) Color(0xFF2A2B2E) else Color(0xFFF1F3F4) // light: not measured
    fun rowInk(dark: Boolean) = if (dark) Color(0xFFE8EAED) else Color(0xFF3C4043)
    /** Second lines on cards and under review names. */
    fun fine(dark: Boolean) = if (dark) Color(0xFF9AA0A6) else Color(0xFF70757A)
    /** The quiet half of a row: the site after "Find a table", "Free" under "Customer parking". */
    fun hint(dark: Boolean) = if (dark) Color(0xFF96999A) else Color(0xFF6E7071)
    fun title(dark: Boolean) = if (dark) Color.White else Color(0xFF202124)
    /** The tab in use, its bar, and the page's links. */
    fun accent(dark: Boolean) = if (dark) Color(0xFF58B9CA) else Color(0xFF007B8B)
    /** A thin line between parts of the page. */
    fun line(dark: Boolean) = if (dark) Color(0xFF5F6368) else Color(0xFFDADCE0)
    /** A star that is not given. */
    fun starOff(dark: Boolean) = if (dark) Color(0xFF5F6368) else Color(0xFFDADCE0)
    /** "Permanently closed" and "Temporarily closed": in the header, and on their row in the info card. */
    fun closedHeader(dark: Boolean) = if (dark) Color(0xFFF28B82) else Color(0xFFD93025)
    fun closedRow(dark: Boolean) = if (dark) Color(0xFFF2B8B5) else Color(0xFFD93025)

    val CARD_CORNER = 20.dp
    /** Corners between two rows of one card group, and the gap between them. */
    val ROW_CORNER = 4.dp
    val ROW_GAP = 2.dp
    /** Between two cards or card groups. */
    val CARD_GAP = 16.dp
    /** Cards and wide pills stand 20 dp from the screen's edge: the body's 16 and these 4. */
    val CARD_INSET = 4.dp
    val ROW_MIN = 48.dp
    val ROW_PAD = 11.dp
    val ICON = 18.dp
    /** The icon of a pill and of a round header button, a hair smaller than a row's. */
    val PILL_ICON = 17.7.dp
    val ICON_GAP = 16.dp
    val SHEET_CORNER = 28.dp
    val TAB_ROW = 52.dp
    val TAB_MIN = 72.dp
    val PHOTO_CORNER = 16.dp
    val CHIP_CORNER = 8.dp
}

/** The words of a gray header line stand half a pixel under its middle, so that an odd pixel of the line goes above them. */
private val HEADER_LINE = LineHeightStyle(LineHeightStyle.Alignment(0.58f), LineHeightStyle.Trim.None)

internal object PlaceType {
    /** Rows, cards, review text, wide pills. */
    val body: TextStyle @Composable get() = MaterialTheme.typography.bodyLarge.copy(fontSize = 14.sp, lineHeight = 22.9.sp, letterSpacing = 0.sp)
    /** The gray lines under the name. */
    val header: TextStyle @Composable get() = body.copy(lineHeight = 21.7.sp, lineHeightStyle = HEADER_LINE)
    val fine: TextStyle @Composable get() = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 18.sp, letterSpacing = 0.1.sp)
    /** The title and the large text of a review opened as a page of its own . */
    val pageTitle: TextStyle @Composable get() = MaterialTheme.typography.titleLarge.copy(fontSize = 22.sp, lineHeight = 28.sp, letterSpacing = 0.sp, fontWeight = FontWeight.Normal)
    val pageBody: TextStyle @Composable get() = MaterialTheme.typography.bodyLarge.copy(fontSize = 24.sp, lineHeight = 33.1.sp, letterSpacing = 0.sp)
    /** "Review summary", "Rate and review", "Reviews", "Menu", "When to visit". */
    val title: TextStyle @Composable get() = MaterialTheme.typography.titleMedium.copy(fontSize = 16.sp, letterSpacing = 0.sp, fontWeight = FontWeight.Medium)
    /** "Where to stay", "Fan favorite attractions", "About" on a city, region or country page. */
    val areaTitle: TextStyle @Composable get() = MaterialTheme.typography.titleLarge.copy(fontSize = 18.sp, lineHeight = 24.sp, letterSpacing = 0.sp, fontWeight = FontWeight.Medium)
    /** Teal links and tonal pills. */
    val button: TextStyle @Composable get() = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.sp, fontWeight = FontWeight.Medium)
}
