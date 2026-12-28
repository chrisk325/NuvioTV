package com.nuvio.tv.ui.screens.stream

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nuvio.tv.R
import com.nuvio.tv.ui.components.PillIcon
import com.nuvio.tv.ui.components.PillText
import com.nuvio.tv.ui.components.cinemaFocusShape
import com.nuvio.tv.ui.screens.detail.requestFocusAfterFrames
import com.nuvio.tv.ui.screens.home.cinema.CinemaPill
import com.nuvio.tv.ui.screens.home.cinema.cinemaText
import com.nuvio.tv.ui.theme.CinemaIcons
import com.nuvio.tv.ui.theme.CinemaTokens
import kotlinx.coroutines.launch

private val SearchText = cinemaText(13f, 17f, FontWeight.SemiBold)

/**
 * The search bar above the results, ported from the mobile streams screen: every word typed has to
 * appear somewhere in what a stream says about itself (its formatter, file name, add-on and badges).
 * It looks like the pills beside it; OK opens the TV's keyboard in it, and Done or Back closes it,
 * leaving what was typed in place.
 */
@Composable
internal fun SourceSearchBar(
    query: String,
    onQuery: (String) -> Unit,
    modifier: Modifier = Modifier,
    requester: FocusRequester = remember { FocusRequester() }
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val pressed by interaction.collectIsPressedAsState()
    var editing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val stopEditing = {
        editing = false
        scope.launch { requester.requestFocusAfterFrames(frames = 1) }
        Unit
    }
    CinemaPill(
        highlighted = focused || editing,
        pressed = pressed,
        fill = if (query.isNotEmpty()) androidx.compose.ui.graphics.Color.White.copy(alpha = 0.26f) else CinemaTokens.GlassControl,
        modifier = modifier
            .cinemaFocusShape(RoundedCornerShape(16.5.dp))
            .focusRequester(requester)
            .clickable(interactionSource = interaction, indication = null) { editing = true }
            .padding(horizontal = 14.dp)
    ) { ink ->
        PillIcon(CinemaIcons.Lens, ink, Modifier.padding(end = 8.dp).size(15.dp))
        if (editing) {
            val field = remember { FocusRequester() }
            val keyboard = LocalSoftwareKeyboardController.current
            var value by remember { mutableStateOf(TextFieldValue(query, TextRange(query.length))) }
            var entered by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) {
                withFrameNanos { }
                runCatching { field.requestFocus() }
                keyboard?.show()
            }
            BackHandler { keyboard?.hide(); stopEditing() }
            BasicTextField(
                value = value,
                onValueChange = { next ->
                    val changed = next.text != value.text
                    value = next
                    if (changed) onQuery(next.text)
                },
                singleLine = true,
                textStyle = SearchText.copy(color = ink()),
                cursorBrush = SolidColor(ink()),
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions { keyboard?.hide(); stopEditing() },
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(field)
                    .onFocusChanged {
                        if (it.isFocused) entered = true else if (entered) editing = false
                    }
            )
        } else {
            PillText(
                text = query.ifEmpty { stringResource(R.string.cinema_sources_search) },
                style = SearchText,
                ink = ink,
                alpha = if (query.isEmpty()) 0.6f else 1f,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
