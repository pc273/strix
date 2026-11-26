package dev.strix.feature.channels.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import dev.strix.core.designsystem.focus.focusRing
import dev.strix.core.designsystem.glass.glass
import dev.strix.core.designsystem.theme.StrixPalette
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
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Column {
            Text(
                text = stringResource(R.string.channels_brand),
                color = StrixPalette.OnBackground,
                fontSize = 30.sp,
                fontWeight = FontWeight.Bold,
            )
            if (channelCount > 0) {
                Text(
                    text = pluralStringResource(R.plurals.channels_count, channelCount, channelCount),
                    color = StrixPalette.Muted,
                    fontSize = 13.sp,
                )
            }
        }
        SearchField(
            query = query,
            onQueryChange = onQueryChange,
            onDone = onSearchDone,
            modifier =
                Modifier
                    .weight(1f)
                    .focusRequester(searchFocus)
                    .onFocusChanged { onSearchFocusChanged(it.isFocused) },
        )
        GlassButton(label = "Done", onClick = onSearchDone)
        GlassButton(label = "Menu", onClick = onMenu, modifier = Modifier.focusRequester(menuFocus))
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
        textStyle = TextStyle(color = StrixPalette.OnBackground, fontSize = 16.sp),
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
                    fontSize = 16.sp,
                )
            }
            inner()
        },
    )
}
