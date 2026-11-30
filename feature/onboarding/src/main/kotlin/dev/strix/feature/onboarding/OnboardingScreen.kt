package dev.strix.feature.onboarding

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Button
import androidx.tv.material3.Text
import dev.strix.core.designsystem.theme.StrixPalette
import dev.strix.core.designsystem.focus.TvTextField
import dev.strix.core.designsystem.theme.StrixTextSize

/**
 * The TV can accept source links directly or start one of the phone setup flows.
 */
@Composable
fun OnboardingScreen(
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: OnboardingViewModel = hiltViewModel(),
    onSync: (() -> Unit)? = null,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    var playlists by remember { mutableStateOf("") }
    var addons by remember { mutableStateOf("") }
    var host by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    DisposableEffect(Unit) { onDispose { viewModel.stop() } }
    LaunchedEffect(state.phase) {
        if (state.phase == OnboardingPhase.Done) onDone()
        if (state.phase == OnboardingPhase.Choose) password = ""
    }
    val canReturnToChoices = state.phase in setOf(OnboardingPhase.EnterLinks, OnboardingPhase.EnterXtream, OnboardingPhase.Starting, OnboardingPhase.WaitingForPhone, OnboardingPhase.Error)
    BackHandler(enabled = canReturnToChoices, onBack = viewModel::chooseSetup)

    Column(
        modifier = modifier.fillMaxSize().padding(48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        when (state.phase) {
            OnboardingPhase.Choose -> {
                val first = remember { FocusRequester() }
                LaunchedEffect(Unit) { first.requestFocus() }
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.onboarding_setup_title), color = StrixPalette.OnBackground, fontSize = StrixTextSize.Title)
                    Text(stringResource(R.string.onboarding_setup_subtitle), color = StrixPalette.Muted)
                    Button(onClick = viewModel::enterLinks, modifier = Modifier.focusRequester(first)) {
                        Text(stringResource(R.string.onboarding_enter_links))
                    }
                    if (onSync != null) Button(onClick = onSync) { Text(stringResource(R.string.onboarding_mobile_sync)) }
                    Button(onClick = viewModel::start) { Text(stringResource(R.string.onboarding_browser_setup)) }
                    Button(onClick = viewModel::enterXtream) { Text(stringResource(R.string.onboarding_xtream)) }
                    Text(stringResource(R.string.onboarding_browser_transport), color = StrixPalette.Muted)
                }
            }

            OnboardingPhase.EnterLinks -> {
                val first = remember { FocusRequester() }
                val importFocus = remember { FocusRequester() }
                val backFocus = remember { FocusRequester() }
                val canImport = playlists.isNotBlank() || addons.isNotBlank()
                LaunchedEffect(Unit) { first.requestFocus() }
                Column(
                    modifier = Modifier.widthIn(max = 620.dp).fillMaxWidth().imePadding().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(stringResource(R.string.onboarding_enter_links), color = StrixPalette.OnBackground, fontSize = StrixTextSize.Title)
                    Text(stringResource(R.string.onboarding_links_help), color = StrixPalette.Muted)
                    SourceLinkField(stringResource(R.string.onboarding_playlist_urls), playlists, { playlists = it }, Modifier.focusRequester(first))
                    SourceLinkField(
                        stringResource(R.string.onboarding_addon_urls), addons, { addons = it },
                        Modifier.focusProperties { down = if (canImport) importFocus else backFocus },
                    )
                    state.messageRes?.let { Text(stringResource(it), color = StrixPalette.Error) }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(onClick = { viewModel.submitLinks(playlists, addons) }, enabled = canImport, modifier = Modifier.focusRequester(importFocus)) {
                            Text(stringResource(R.string.onboarding_connect))
                        }
                        Button(onClick = viewModel::chooseSetup, modifier = Modifier.focusRequester(backFocus)) { Text(stringResource(R.string.onboarding_choose_setup)) }
                    }
                }
            }

            OnboardingPhase.EnterXtream -> {
                val first = remember { FocusRequester() }
                val importFocus = remember { FocusRequester() }
                val backFocus = remember { FocusRequester() }
                val canImport = host.isNotBlank() && username.isNotBlank() && password.isNotBlank()
                LaunchedEffect(Unit) { first.requestFocus() }
                Column(
                    modifier = Modifier.widthIn(max = 620.dp).fillMaxWidth().imePadding().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(stringResource(R.string.onboarding_xtream), color = StrixPalette.OnBackground, fontSize = StrixTextSize.Title)
                    SourceLinkField(stringResource(R.string.onboarding_host), host, { host = it }, Modifier.focusRequester(first), maxLines = 1)
                    SourceLinkField(stringResource(R.string.onboarding_username), username, { username = it }, maxLines = 1)
                    SourceLinkField(
                        stringResource(R.string.onboarding_password), password, { password = it },
                        Modifier.focusProperties { down = if (canImport) importFocus else backFocus },
                        maxLines = 1, secret = true,
                    )
                    state.messageRes?.let { Text(stringResource(it), color = StrixPalette.Error) }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(
                            onClick = { viewModel.submitXtream(host, username, password) },
                            enabled = canImport,
                            modifier = Modifier.focusRequester(importFocus),
                        ) { Text(stringResource(R.string.onboarding_connect)) }
                        Button(onClick = viewModel::chooseSetup, modifier = Modifier.focusRequester(backFocus)) { Text(stringResource(R.string.onboarding_choose_setup)) }
                    }
                }
            }

            OnboardingPhase.Starting ->
                Text(
                    text = stringResource(R.string.onboarding_starting),
                    color = StrixPalette.OnBackground,
                    fontSize = StrixTextSize.Body,
                )

            OnboardingPhase.WaitingForPhone -> {
                Text(
                    text = stringResource(R.string.onboarding_scan_title),
                    color = StrixPalette.OnBackground,
                    fontSize = StrixTextSize.Title,
                )
                Text(
                    text = stringResource(R.string.onboarding_scan_subtitle),
                    color = StrixPalette.Muted,
                    fontSize = StrixTextSize.Caption,
                    modifier = Modifier.padding(top = 8.dp, bottom = 24.dp),
                )
                state.qrCode?.let { qr ->
                    Image(
                        bitmap = qr,
                        contentDescription = stringResource(R.string.onboarding_qr_cd),
                        modifier =
                            Modifier
                                .size(220.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color.White)
                                .padding(12.dp),
                    )
                }
                state.pairingUrl?.let { url ->
                    Text(
                        text = url,
                        color = StrixPalette.Muted,
                        fontSize = StrixTextSize.Caption,
                        modifier = Modifier.padding(top = 24.dp),
                    )
                }
                Button(onClick = viewModel::chooseSetup, modifier = Modifier.padding(top = 12.dp)) {
                    Text(stringResource(R.string.onboarding_choose_setup))
                }
            }

            OnboardingPhase.Importing ->
                Text(
                    text = stringResource(R.string.onboarding_importing),
                    color = StrixPalette.OnBackground,
                    fontSize = StrixTextSize.Body,
                )

            OnboardingPhase.Done -> {
                val text =
                    state.importedCount
                        ?.let { pluralStringResource(R.plurals.onboarding_imported, it, it) }
                        ?: stringResource(R.string.onboarding_done)
                Text(text = text, color = StrixPalette.OnBackground, fontSize = StrixTextSize.Body)
            }

            OnboardingPhase.Error -> {
                val text =
                    state.messageRes?.let { stringResource(it) }
                        ?: stringResource(R.string.onboarding_error_generic)
                Text(text = text, color = StrixPalette.Error, fontSize = StrixTextSize.Secondary)
                Button(onClick = viewModel::chooseSetup, modifier = Modifier.padding(top = 12.dp)) {
                    Text(stringResource(R.string.onboarding_choose_setup))
                }
            }
        }
    }
}

@Composable
private fun SourceLinkField(
    label: String, value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier,
    maxLines: Int = 2, secret: Boolean = false,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(8.dp)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, color = StrixPalette.OnBackground)
        TvTextField(
            value = value,
            onValueChange = onChange,
            modifier = modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }
                .background(StrixPalette.BackgroundElevated, shape)
                .border(if (focused) 2.dp else 1.dp, if (focused) StrixPalette.Primary else StrixPalette.Muted, shape)
                .padding(12.dp),
            maxLines = maxLines,
            password = secret,
        )
    }
}
