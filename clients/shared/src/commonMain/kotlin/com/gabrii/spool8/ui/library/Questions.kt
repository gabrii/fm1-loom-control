package com.gabrii.spool8.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.maxLength
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gabrii.spool8.library.LibraryEntry
import com.gabrii.spool8.ui.BackHandler
import com.gabrii.spool8.ui.SpoolUiPalette
import com.gabrii.spool8.ui.scrollBar

/** A question over its page, which waits for it: one of two buttons answers it, and the way back is a no. */
@Composable
internal fun Question(
    title: String,
    yes: String,
    palette: SpoolUiPalette,
    onYes: () -> Unit,
    onNo: () -> Unit,
    no: String = "Cancel",
    look: ButtonLook = ButtonLook.MAIN,
    isYesEnabled: Boolean = true,
    first: FocusRequester? = null,
    content: @Composable ColumnScope.() -> Unit = {},
) {
    OverPage(palette, onNo, first) {
        val scroll = rememberScrollState()
        Column(
            Modifier.weight(1f, fill = false).scrollBar(scroll, palette, outside = 10.dp).verticalScroll(scroll),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // (with the rest of it: in very large text a title alone may be as high as the page)
            Text(
                title,
                Modifier.padding(bottom = 4.dp).semantics {
                    heading()
                    liveRegion = LiveRegionMode.Polite // (the focus goes to a button: this says what it answers)
                },
                color = palette.text, fontSize = 19.sp, lineHeight = 23.sp, fontWeight = FontWeight.Bold,
            )
            content()
        }
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp)) {
            PageButton(no, palette, onNo, Modifier.weight(1f))
            PageButton(yes, palette, onYes, Modifier.weight(1f), look, isYesEnabled)
        }
    }
}

/** What a question says under its title. */
@Composable
internal fun Explained(text: String, palette: SpoolUiPalette, isQuiet: Boolean = false) {
    Text(
        text, color = if (isQuiet) palette.dim else palette.text, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium,
    )
}

/** [first]: what has the focus as it opens, in place of the first thing in it that can have it. */
@Composable
internal fun OverPage(palette: SpoolUiPalette, onBack: () -> Unit, first: FocusRequester? = null, content: @Composable ColumnScope.() -> Unit) {
    BackHandler(onBack = onBack)
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { (first ?: focus).requestFocus() } }
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.7f))
            .pointerInput(Unit) { detectTapGestures {} } // (nothing behind it is tapped)
            .imePadding(),
        contentAlignment = Alignment.Center,
    ) {
        val shape = RoundedCornerShape(12.dp)
        Column(
            Modifier
                .widthIn(max = 480.dp)
                .clip(shape)
                .background(palette.panel)
                .border(1.dp, palette.line, shape)
                .semantics { isTraversalGroup = true }
                .focusRequester(focus)
                .focusProperties { onExit = { cancelFocusChange() } }
                .focusGroup()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content,
        )
    }
}

/** What is asked of an entry by the page itself, before its model is told. */
internal sealed interface EntryQuestion {
    val entry: LibraryEntry

    class Rename(override val entry: LibraryEntry) : EntryQuestion

    /** [warning]: what else the person should know of this one. */
    class Delete(override val entry: LibraryEntry, val warning: String? = null) : EntryQuestion
}

@Composable
internal fun EntryQuestionOver(
    question: EntryQuestion,
    palette: SpoolUiPalette,
    onRename: (id: String, name: String) -> Unit,
    onRemove: (id: String) -> Unit,
    onDone: () -> Unit,
) {
    val entry = question.entry
    when (question) {
        is EntryQuestion.Delete -> Question(
            "Delete \"${entry.what.name}\"?", "Delete", palette, look = ButtonLook.DELETES, no = "Keep it",
            onYes = { onDone(); onRemove(entry.id) }, onNo = onDone,
        ) {
            if (question.warning != null) Explained(question.warning, palette)
            Explained("It's gone for good then. A copy that you downloaded stays where it is.", palette)
        }

        is EntryQuestion.Rename -> NewName(entry.what.name, palette, onName = { onDone(); onRename(entry.id, it) }, onNo = onDone)
    }
}

@Composable
private fun NewName(name: String, palette: SpoolUiPalette, onName: (String) -> Unit, onNo: () -> Unit) {
    val value = rememberTextFieldState(name, TextRange(0, name.length))
    val focus = remember { FocusRequester() }
    val isName = value.text.isNotBlank()
    fun save() {
        if (isName) onName(value.text.toString())
    }
    // (beside the keyboard of a phone on its side there is room for one line. By the page, which the keyboard covers: a layout that
    // changed as it opens would make the field anew, and that closes it)
    BoxWithConstraints {
        val isLow = maxHeight < 400.dp && maxWidth > 380.dp
        val field: @Composable (Modifier) -> Unit = { modifier ->
            BasicTextField(
                value,
                modifier = modifier
                    .heightIn(min = 48.dp)
                    .clip(BUTTON_SHAPE)
                    .background(palette.bg)
                    .border(1.dp, palette.faint, BUTTON_SHAPE)
                    .padding(horizontal = 12.dp, vertical = 12.dp)
                    .focusRequester(focus)
                    .semantics { contentDescription = "New name" },
                textStyle = LocalTextStyle.current.copy(color = palette.text, fontSize = 17.sp, fontWeight = FontWeight.Medium),
                cursorBrush = SolidColor(palette.text),
                inputTransformation = InputTransformation.maxLength(LONGEST),
                lineLimits = TextFieldLineLimits.SingleLine,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                onKeyboardAction = { save() },
            )
        }
        OverPage(palette, onNo) {
            LaunchedEffect(isLow) { focus.requestFocus() }
            if (isLow) {
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                    field(Modifier.weight(1f))
                    PageButton("Cancel", palette, onNo)
                    PageButton("Save", palette, ::save, look = ButtonLook.MAIN, enabled = isName)
                }
            } else {
                Text("New name", color = palette.text, fontSize = 19.sp, lineHeight = 23.sp, fontWeight = FontWeight.Bold)
                field(Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp)) {
                    PageButton("Cancel", palette, onNo, Modifier.weight(1f))
                    PageButton("Save", palette, ::save, Modifier.weight(1f), ButtonLook.MAIN, isName)
                }
            }
        }
    }
}

private const val LONGEST = 60
