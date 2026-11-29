package dev.strix.feature.channels.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import dev.strix.core.designsystem.theme.StrixPalette
import dev.strix.core.designsystem.theme.StrixTextSize
import dev.strix.feature.channels.R

/** A failed refresh: what happened and a Retry, instead of a line of red text. */
@Composable
fun ErrorBanner(
    message: String,
    onRetry: () -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(top = 12.dp)
                .background(StrixPalette.Surface, shape)
                .border(1.dp, StrixPalette.Error, shape)
                .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(message, color = StrixPalette.OnBackground, fontSize = StrixTextSize.Secondary, modifier = Modifier.weight(1f))
        GlassButton(stringResource(R.string.channels_retry), onRetry)
    }
}
