package dev.strix.feature.channels.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import dev.strix.core.designsystem.focus.focusRing
import dev.strix.core.designsystem.glass.glass
import dev.strix.core.designsystem.theme.StrixPalette
import dev.strix.core.designsystem.theme.StrixTextSize
import dev.strix.feature.channels.R

/**
 * The frozen top bar: title + channel count, search field and change-source button. It
 * reads only the search query and count, so list scrolling and focus changes never
 * recompose it.
 */
@Composable
fun ChannelsHeader(
    query: String,
    channelCount: Int,
    searchFocus: FocusRequester,
    onQueryChange: (String) -> Unit,
    onSearchFocusChanged: (Boolean) -> Unit,
    onChangeSource: () -> Unit,
    onOpenGuide: () -> Unit,
    onRefresh: () -> Unit,
    isRefreshing: Boolean,
    menuFocus: FocusRequester,
    onMenu: () -> Unit,
    onSearchDone: () -> Unit,
    editing: Boolean,
    onStartSearch: () -> Unit,
    onBrowseDown: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Column {
            Text(
                text = stringResource(R.string.channels_brand),
                color = StrixPalette.OnBackground,
                fontSize = StrixTextSize.Title,
                fontWeight = FontWeight.Bold,
            )
            if (channelCount > 0) {
                Text(
                    text = pluralStringResource(R.plurals.channels_count, channelCount, channelCount),
                    color = StrixPalette.Muted,
                    fontSize = StrixTextSize.Caption,
                )
            }
        }
        if (editing) {
        val inputFocus = remember { FocusRequester() }
        val keyboard = LocalSoftwareKeyboardController.current
        LaunchedEffect(Unit) { inputFocus.requestFocus(); keyboard?.show() }
        SearchField(
            query = query,
            onQueryChange = onQueryChange,
            onDone = onSearchDone,
            modifier =
                Modifier
                    .weight(1f)
                    .focusRequester(inputFocus)
                    .onFocusChanged { onSearchFocusChanged(it.isFocused) },
        )
        } else {
            GlassButton("← ${query.ifBlank { stringResource(R.string.channels_search_hint) }}", onStartSearch, Modifier.weight(1f).focusRequester(searchFocus).focusProperties { right = menuFocus }.onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown) { onBrowseDown(); true } else false
            })
        }
        GlassButton(label = "Menu →", onClick = onMenu, modifier = Modifier.focusRequester(menuFocus).focusProperties { if (!editing) left = searchFocus })
    }
}

@Composable
private fun SearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    onDone: () -> Unit,
) {
    BasicTextField(
        value = query,
        onValueChange = onQueryChange,
        singleLine = true,
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
        keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { onDone() }),
        textStyle = TextStyle(color = StrixPalette.OnBackground, fontSize = StrixTextSize.Secondary),
        cursorBrush = SolidColor(StrixPalette.OnBackground),
        modifier =
            modifier
                .focusRing(cornerRadius = 12.dp)
                .glass(RoundedCornerShape(12.dp))
                .padding(horizontal = 16.dp, vertical = 12.dp),
        decorationBox = { inner ->
            if (query.isEmpty()) {
                Text(
                    text = stringResource(R.string.channels_search_hint),
                    color = StrixPalette.Muted,
                    fontSize = StrixTextSize.Secondary,
                )
            }
            inner()
        },
    )
}
