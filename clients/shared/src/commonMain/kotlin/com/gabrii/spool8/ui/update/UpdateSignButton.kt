package com.gabrii.spool8.ui.update

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.gabrii.spool8.ui.SpoolUiPalette
import com.gabrii.spool8.update.UpdateSign

/** What [UpdateSignPlace] shows, and what a tap on it opens. Set by the app; none in a preview. */
internal class UpdateSignAction(val sign: UpdateSign, val onOpen: () -> Unit)

internal val LocalUpdateSign = staticCompositionLocalOf<UpdateSignAction?> { null }

/** In the dashboard's header, after the link: nothing at all while there is nothing to say. */
@Composable
internal fun UpdateSignPlace(palette: SpoolUiPalette) {
    val action = LocalUpdateSign.current ?: return
    Spacer(Modifier.width(5.dp))
    UpdateSignButton(action.sign, palette, action.onOpen)
}

/** An arrow down to a line, among the header's own buttons and as quiet: there is something for the FM-1. It opens the screen. */
@Composable
internal fun UpdateSignButton(sign: UpdateSign, palette: SpoolUiPalette, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(5.dp)
    val ink = if (sign == UpdateSign.CUT_OFF) palette.warn else palette.text
    Box(
        modifier = modifier
            .size(24.dp)
            .clip(shape)
            .background(palette.panel)
            .border(1.dp, if (sign == UpdateSign.CUT_OFF) palette.warn else palette.line, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = sign.words },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(12.dp)) {
            val stroke = 1.6.dp.toPx()
            val middle = size.width / 2f
            drawLine(ink, Offset(middle, 0f), Offset(middle, size.height * 0.5f), stroke)
            val head = Path().apply {
                moveTo(middle - size.width * 0.32f, size.height * 0.4f)
                lineTo(middle + size.width * 0.32f, size.height * 0.4f)
                lineTo(middle, size.height * 0.78f)
                close()
            }
            drawPath(head, ink)
            drawLine(ink, Offset(0f, size.height - stroke / 2f), Offset(size.width, size.height - stroke / 2f), stroke)
        }
    }
}
