package app.vela.ui.place

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.R
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.SymOutlined

/** The list over the photo: the whole translation at reading size, the printed words under it, the price on the right. A tap on a row shows its place in the photo. */
@Composable
internal fun PhotoMenuListView(rows: List<MenuRow>, state: LazyListState, onBack: () -> Unit, onRow: (MenuRow) -> Unit) {
    BackHandler(onBack = onBack)
    val gray = Color(0xFFBDC1C6)
    // The empty tap handler keeps a tap beside the rows from turning the photo underneath.
    Column(Modifier.fillMaxSize().background(Color(0xFF1F1F1F)).pointerInput(Unit) { detectTapGestures { } }.statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            ViewerColumnButton(SymOutlined.ArrowBack, stringResource(R.string.place_photo_list_back), Color.Transparent, onBack)
            Text(stringResource(R.string.place_photo_list), color = Color.White, fontSize = 20.sp, modifier = Modifier.padding(start = 8.dp))
        }
        LazyColumn(Modifier.fillMaxSize().navigationBarsPadding(), state, contentPadding = PaddingValues(bottom = 24.dp)) {
            items(rows) { row ->
                Row(
                    Modifier.fillMaxWidth().dpadHighlight(RoundedCornerShape(8.dp)).clickable { onRow(row) }.padding(start = 16.dp, end = 16.dp, top = if (row.heading) 24.dp else 9.dp, bottom = 9.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        row.cut?.let { CutOut(it, stringResource(R.string.place_photo_list_unread), 34) }
                        if (row.text.isNotEmpty()) Text(
                            row.text, color = Color.White, fontSize = if (row.heading) 20.sp else 16.sp, lineHeight = if (row.heading) 26.sp else 22.sp, fontWeight = if (row.heading) FontWeight.Bold else FontWeight.Normal,
                        )
                        if (row.original.isNotEmpty()) Text(row.original, color = gray, fontSize = 13.sp, lineHeight = 18.sp)
                    }
                    if (row.prices.isNotEmpty()) Column(Modifier.padding(start = 16.dp), horizontalAlignment = Alignment.End) {
                        for (p in row.prices) {
                            p.cut?.let { CutOut(it, stringResource(R.string.place_photo_list_price), 26) }
                            if (p.printed.isNotEmpty()) Text(p.printed, color = Color.White, fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.End)
                        }
                    }
                }
            }
        }
    }
}

/** A piece of the photo in the place of words or figures that could not be read for sure. */
@Composable
private fun CutOut(cut: MenuCut, label: String, high: Int) {
    val picture = remember(cut) { android.graphics.Bitmap.createBitmap(cut.px, cut.w, cut.h, android.graphics.Bitmap.Config.ARGB_8888).asImageBitmap() }
    Image(picture, label, Modifier.heightIn(max = high.dp).widthIn(max = if (high > 30) 260.dp else 140.dp).clip(RoundedCornerShape(4.dp)), contentScale = ContentScale.Fit)
}
