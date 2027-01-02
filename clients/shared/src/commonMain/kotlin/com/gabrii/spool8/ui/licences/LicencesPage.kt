package com.gabrii.spool8.ui.licences

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gabrii.spool8.resources.Res
import com.gabrii.spool8.ui.BackHandler
import com.gabrii.spool8.ui.SpoolUiPalette
import com.gabrii.spool8.ui.library.AtOwnSize
import com.gabrii.spool8.ui.library.PageButton
import com.gabrii.spool8.ui.library.PageHead
import com.gabrii.spool8.ui.library.RowText
import com.gabrii.spool8.ui.library.RowTitle
import com.gabrii.spool8.ui.library.Saying
import com.gabrii.spool8.ui.library.focusRing
import com.gabrii.spool8.ui.library.pageRow
import com.gabrii.spool8.ui.library.scrollBar
import com.gabrii.spool8.ui.library.watchesKeyboard
import kotlinx.coroutines.CancellationException

/** What in the app is somebody else's; a tap on it shows its terms. */
@Composable
internal fun LicencesPage(palette: SpoolUiPalette, onBack: () -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf<Notice?>(null) }
    val back = { if (open != null) open = null else onBack() }
    BackHandler(onBack = back)
    AtOwnSize {
        Column(modifier.fillMaxSize().watchesKeyboard(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val list = rememberLazyListState() // (where it was, when a notice closes)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                PageButton("Back", palette, back)
                PageHead(open?.name ?: "Licenses", palette, Modifier.weight(1f))
            }
            when (val notice = open) {
                null -> Notices(list, palette) { open = it }
                else -> Terms(notice, palette)
            }
        }
    }
}

@Composable
private fun Notices(list: LazyListState, palette: SpoolUiPalette, onOpen: (Notice) -> Unit) {
    LazyColumn(Modifier.fillMaxSize().scrollBar(list, palette, outside = 8.dp), list, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        items(NOTICES) { notice ->
            val source = remember { MutableInteractionSource() }
            Column(
                Modifier
                    .pageRow(isPicked = false, palette)
                    .focusRing(source, palette)
                    .clickable(source, ripple(), role = Role.Button) { onOpen(notice) }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                RowTitle(notice.name, palette)
                RowText(notice.licence, palette, maxLines = 2)
                RowText(notice.what, palette, maxLines = 2)
            }
        }
    }
}

@Composable
private fun Terms(notice: Notice, palette: SpoolUiPalette) {
    // (null while it's read: the browser gets it from the site)
    val terms by produceState<List<String>?>(null, notice) {
        value = try {
            paragraphsOf(Res.readBytes(notice.file).decodeToString())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }
    val texts = terms ?: return
    if (texts.isEmpty()) return Saying("This can't be shown now. Check the internet connection and open it again.", palette)
    val list = rememberLazyListState()
    LazyColumn(Modifier.fillMaxSize().scrollBar(list, palette, outside = 8.dp), list, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(texts) { Text(it, color = palette.text, fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium) }
    }
}
