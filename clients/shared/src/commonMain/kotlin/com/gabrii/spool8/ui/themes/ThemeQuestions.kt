package com.gabrii.spool8.ui.themes

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gabrii.spool8.theme.FmTheme
import com.gabrii.spool8.theme.ThemeCode
import com.gabrii.spool8.ui.SpoolUiPalette
import com.gabrii.spool8.ui.library.BUTTON_SHAPE
import com.gabrii.spool8.ui.library.Explained
import com.gabrii.spool8.ui.library.PageButton
import com.gabrii.spool8.ui.library.Question
import com.gabrii.spool8.ui.library.RowTitle
import com.gabrii.spool8.ui.library.Saying
import com.gabrii.spool8.ui.putText
import com.gabrii.spool8.ui.takeText
import kotlinx.coroutines.launch

/** A theme's line of text, to copy, or its file. */
@Composable
internal fun ShareTheme(theme: FmTheme, palette: SpoolUiPalette, onFile: () -> Unit, onDone: () -> Unit) {
    val code = remember(theme) { ThemeCode.write(theme) }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var said by remember { mutableStateOf<String?>(null) }
    Question(
        "Share \"${theme.name}\"", yes = "Copy the text", palette, no = "Close", onNo = onDone,
        onYes = {
            scope.launch {
                said = if (runCatching { clipboard.putText(code) }.isSuccess) "Copied. Paste it wherever you like." else "It couldn't be copied. Mark the text, and copy it."
            }
        },
    ) {
        ThemeStrip(theme, palette)
        Explained("Whoever has SPOOL-8's app can add the theme from this text:", palette)
        SelectionContainer {
            Text(
                code,
                Modifier.fillMaxWidth().clip(BUTTON_SHAPE).background(palette.bg).border(1.dp, palette.line, BUTTON_SHAPE).padding(10.dp),
                color = palette.text, fontSize = 13.sp, lineHeight = 18.sp,
            )
        }
        said?.let { Saying(it, palette) }
        PageButton("Save as a file instead", palette, onFile, Modifier.fillMaxWidth())
    }
}

/** A theme from its line of text, which is shown before it's added, or from a file. */
@Composable
internal fun AddTheme(palette: SpoolUiPalette, onAdd: (FmTheme) -> Unit, onFile: () -> Unit, onNo: () -> Unit) {
    val field = rememberTextFieldState()
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var couldNotPaste by remember { mutableStateOf(false) }
    val text = field.text.toString()
    val read = remember(text) { if (text.isBlank()) null else ThemeCode.read(text) }
    val theme = (read as? ThemeCode.Read.Theme)?.theme
    // (not the field: a phone's keyboard would come up at once, and there is no room for the buttons above it)
    val first = remember { FocusRequester() }
    Question("Add a theme", yes = "Add", palette, onYes = { theme?.let(onAdd) }, onNo = onNo, isYesEnabled = theme != null, first = first) {
        Explained("Paste a theme's text that someone shared with you, or open its file.", palette)
        ThemeField(field, "The theme's text", palette, Modifier.fillMaxWidth(), lines = TextFieldLineLimits.MultiLine(2, 4), size = 14)
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
            PageButton(
                "Paste", palette,
                onClick = {
                    scope.launch {
                        val pasted = clipboard.takeText()?.trim().orEmpty()
                        couldNotPaste = pasted.isEmpty()
                        if (pasted.isNotEmpty()) field.setTextAndPlaceCursorAtEnd(pasted.take(LONGEST))
                    }
                },
                Modifier.weight(1f).focusRequester(first),
            )
            PageButton("Open a file", palette, onFile, Modifier.weight(1f))
        }
        when {
            theme != null -> {
                RowTitle(theme.name, palette)
                ThemeStrip(theme, palette)
            }
            read != null -> Saying(read.whyNot()!!, palette)
            couldNotPaste -> Saying("There is no text to paste. Copy the theme's text first, or paste it into the field yourself.", palette)
        }
    }
}

@Composable
internal fun ThemeField(
    state: TextFieldState,
    name: String,
    palette: SpoolUiPalette,
    modifier: Modifier = Modifier,
    input: InputTransformation? = null,
    lines: TextFieldLineLimits = TextFieldLineLimits.SingleLine,
    size: Int = 17,
) {
    BasicTextField(
        state,
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(BUTTON_SHAPE)
            .background(palette.bg)
            .border(1.dp, palette.faint, BUTTON_SHAPE)
            .padding(horizontal = 12.dp, vertical = 12.dp)
            .semantics { contentDescription = name },
        textStyle = LocalTextStyle.current.copy(color = palette.text, fontSize = size.sp, fontWeight = FontWeight.Medium),
        cursorBrush = SolidColor(palette.text),
        inputTransformation = input,
        lineLimits = lines,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
    )
}

/** (more than any theme's text has, and little enough to lay out) */
private const val LONGEST = 1000
