package app.vela.ui

import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import org.junit.Assert.assertEquals
import org.junit.Test

/** Where a touch menu hangs, and the corner it grows from. The popup is 8 px larger than its surface on every side. */
class MenuPositionTest {
    private val window = IntSize(400, 800)
    private val size = IntSize(200 + 16, 300 + 16)
    private fun at(anchor: IntRect, dir: LayoutDirection = LayoutDirection.Ltr): Pair<IntOffset, TransformOrigin> {
        val p = MenuPositionProvider(padPx = 8, gapPx = 6)
        val o = p.calculatePosition(anchor, window, dir, size)
        return IntOffset(o.x + 8, o.y + 8) to p.origin
    }

    @Test fun `below the button, start edges aligned`() = assertEquals(IntOffset(20, 146) to TransformOrigin(0f, 0f), at(IntRect(20, 100, 60, 140)))
    @Test fun `end edges aligned at the right edge`() = assertEquals(IntOffset(190, 146) to TransformOrigin(1f, 0f), at(IntRect(350, 100, 390, 140)))
    @Test fun `above the button at the bottom`() = assertEquals(IntOffset(20, 394) to TransformOrigin(0f, 1f), at(IntRect(20, 700, 60, 740)))
    @Test fun `right to left it hangs from the right`() = assertEquals(IntOffset(190, 146) to TransformOrigin(1f, 0f), at(IntRect(350, 100, 390, 140), LayoutDirection.Rtl))
    @Test fun `right to left at the left edge it hangs from the left`() = assertEquals(IntOffset(20, 146) to TransformOrigin(0f, 0f), at(IntRect(20, 100, 60, 140), LayoutDirection.Rtl))
}
