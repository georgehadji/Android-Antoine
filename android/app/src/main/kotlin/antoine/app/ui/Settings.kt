package antoine.app.ui

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import antoine.app.AppGraph
import antoine.app.MobileData
import antoine.app.Quality
import antoine.app.R
import antoine.app.Theme
import antoine.app.UpdateCheck

/** [SettingsScreen] over the app's own settings. */
@Composable
internal fun SettingsHost(
    graph: AppGraph,
    model: MainViewModel,
    onSignIn: () -> Unit,
    onReport: () -> Unit,
    onAbout: () -> Unit,
    onClose: () -> Unit,
) {
    val quality by graph.settings.quality.collectAsStateWithLifecycle()
    val mobileData by graph.settings.mobileData.collectAsStateWithLifecycle()
    val signedIn by graph.cookies.signedIn.collectAsStateWithLifecycle()
    val flow by model.flow.collectAsStateWithLifecycle()
    val activity = LocalActivity.current
    var theme by remember { mutableStateOf(graph.settings.theme) }
    var betas by remember { mutableStateOf(graph.settings.betas) }
    val check by graph.updater.asked.collectAsStateWithLifecycle()
    SettingsScreen(
        mobileData, signedIn, graph.settings::setMobileData, onSignIn, graph.cookies::signOut, onReport, onAbout,
        betas = betas,
        onBetas = { graph.settings.betas = it; betas = it; graph.updater.forget() },
        check = check,
        onCheck = graph.updater::ask,
        quality = quality,
        onQuality = graph.settings::setQuality,
        theme = theme,
        onTheme = { theme = it; graph.settings.theme = it; activity?.show(it) },
        hasRecent = flow.history.isNotEmpty(),
        onClearRecent = model::clearHistory,
        onClose = onClose,
    )
}

/** Everything a user may want to change. Stateless, for UI tests. */
@Composable
fun SettingsScreen(
    mobileData: MobileData,
    signedIn: Boolean,
    onMobileData: (MobileData) -> Unit,
    onSignIn: () -> Unit,
    onSignOut: () -> Unit,
    onReport: () -> Unit,
    onAbout: () -> Unit,
    betas: Boolean = false,
    onBetas: (Boolean) -> Unit = {},
    check: UpdateCheck = UpdateCheck.Idle,
    onCheck: () -> Unit = {},
    quality: Quality = Quality.Best,
    onQuality: (Quality) -> Unit = {},
    theme: Theme = Theme.System,
    onTheme: (Theme) -> Unit = {},
    hasRecent: Boolean = false,
    onClearRecent: () -> Unit = {},
    onClose: () -> Unit,
) {
    var signingOut by rememberSaveable { mutableStateOf(false) }
    var clearing by rememberSaveable { mutableStateOf(false) }
    // signing in again takes a password and often a code, so one stray tap must not undo it
    if (signingOut) {
        ConfirmDialog(R.string.sign_out_title, R.string.sign_out_text, R.string.sign_out, { signingOut = false }, onSignOut)
    }
    if (clearing) {
        ConfirmDialog(R.string.recent_clear_title, R.string.recent_clear_text, R.string.clear, { clearing = false }, onClearRecent)
    }
    Page(stringResource(R.string.settings), onClose) {
        GroupLabel(stringResource(R.string.settings_general))
        Group {
            val qualities = Quality.entries.map {
                it to when {
                    it == Quality.Audio -> stringResource(R.string.quality_audio)
                    it.height != null -> stringResource(R.string.quality_up_to, it.height)
                    else -> stringResource(R.string.best_available)
                }
            }
            val mobile = listOf(
                MobileData.Ask to stringResource(R.string.mobile_data_ask),
                MobileData.Always to stringResource(R.string.mobile_data_always),
                MobileData.WifiOnly to stringResource(R.string.mobile_data_wifi),
            )
            val themes = listOf(
                Theme.System to stringResource(R.string.theme_system),
                Theme.Light to stringResource(R.string.theme_light),
                Theme.Dark to stringResource(R.string.theme_dark),
            )
            PickCell(R.string.quality_title, first = true, qualities, quality, onQuality, R.string.quality_note)
            PickCell(R.string.mobile_data_title, first = false, mobile, mobileData, onMobileData, R.string.mobile_data_note)
            PickCell(R.string.theme_title, first = false, themes, theme, onTheme)
        }

        GroupLabel(stringResource(R.string.settings_account))
        Group {
            Cell(first = true, Modifier.clickable(role = Role.Button, onClick = { if (signedIn) signingOut = true else onSignIn() })) {
                TwoLines(
                    stringResource(if (signedIn) R.string.sign_out else R.string.sign_in),
                    stringResource(if (signedIn) R.string.signed_in else R.string.signed_out),
                    if (signedIn) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                )
            }
            if (hasRecent) {
                Cell(first = false, Modifier.clickable(role = Role.Button, onClick = { clearing = true })) {
                    Text(stringResource(R.string.recent_clear), color = MaterialTheme.colorScheme.error)
                }
            }
        }

        GroupLabel(stringResource(R.string.updates_title))
        Group {
            CheckCell(check, onCheck)
            Cell(first = false, Modifier.toggleable(value = betas, onValueChange = onBetas, role = Role.Switch)) {
                Text(stringResource(R.string.updates_betas), Modifier.weight(1f))
                Toggle(betas)
            }
        }
        GroupNote(stringResource(R.string.updates_betas_note))

        // the note explains the report, so the report is the row next to it
        GroupLabel(stringResource(R.string.help_title))
        Group {
            LinkCell(stringResource(R.string.about), first = true, onAbout)
            LinkCell(stringResource(R.string.report), first = false, onReport)
        }
        GroupNote(stringResource(R.string.report_hint))
    }
}

/** A setting with one of a few values: the row shows the picked one, and a tap opens the list. A pick closes it. */
@Composable
private fun <T> PickCell(title: Int, first: Boolean, options: List<Pair<T, String>>, picked: T, onPick: (T) -> Unit, note: Int? = null) {
    var open by rememberSaveable { mutableStateOf(false) }
    Cell(first, Modifier.clickable(role = Role.Button, onClick = { open = true })) {
        TwoLines(stringResource(title), options.first { it.first == picked }.second)
        Chevron()
    }
    if (!open) return
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(stringResource(title)) },
        text = {
            // large text makes the list taller than the screen
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Column(Modifier.selectableGroup()) {
                    options.forEachIndexed { index, (value, label) ->
                        val on = value == picked
                        val pick = { open = false; onPick(value) }
                        Cell(first = index == 0, Modifier.selectable(selected = on, onClick = pick, role = Role.RadioButton)) {
                            val ink = MaterialTheme.colorScheme.onSurface
                            Text(label, Modifier.weight(1f), color = ink, style = MaterialTheme.typography.bodyLarge)
                            Chosen(on)
                        }
                    }
                }
                if (note != null) GroupNote(stringResource(note))
            }
        },
        confirmButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.cancel)) } },
    )
}

/** A row's text, with a smaller line under it. */
@Composable
private fun RowScope.TwoLines(text: String, under: String?, color: Color = Color.Unspecified) {
    Column(Modifier.weight(1f)) {
        Text(text, color = color)
        if (under != null) {
            Text(under, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** "Check for updates", with how the last check went under it. A screen reader says the result when it comes. */
@Composable
private fun CheckCell(check: UpdateCheck, onCheck: () -> Unit) {
    val action = Modifier
        .clickable(enabled = check != UpdateCheck.Running, role = Role.Button, onClick = onCheck)
        .semantics { liveRegion = LiveRegionMode.Polite }
    Cell(first = true, action) {
        val result = when (check) {
            UpdateCheck.Running -> R.string.updates_checking
            UpdateCheck.UpToDate -> R.string.updates_none
            UpdateCheck.Failed -> R.string.updates_check_failed
            // an update shows as a dialog, not here
            UpdateCheck.Idle, UpdateCheck.Found -> null
        }
        TwoLines(stringResource(R.string.updates_check), result?.let { stringResource(it) }, MaterialTheme.colorScheme.primary)
    }
}

/** Asks before something that can't be undone. */
@Composable
private fun ConfirmDialog(title: Int, text: Int, action: Int, onClose: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(title)) },
        text = { Text(stringResource(text)) },
        confirmButton = {
            TextButton(onClick = { onClose(); onConfirm() }) { Text(stringResource(action), color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.cancel)) } },
    )
}

/** A switch that only shows its state; the row takes the tap. */
@Composable
private fun Toggle(on: Boolean) {
    val scheme = MaterialTheme.colorScheme
    Switch(
        checked = on,
        onCheckedChange = null,
        // with something in it, the thumb keeps one size, on or off
        thumbContent = {},
        colors = SwitchDefaults.colors(
            checkedThumbColor = Color.White,
            checkedTrackColor = scheme.primaryContainer,
            uncheckedThumbColor = Color.White,
            uncheckedTrackColor = scheme.outline,
            uncheckedBorderColor = Color.Transparent,
        ),
    )
}

/** A screen opened from another: Back, a large title, and groups under it. */
@Composable
internal fun Page(title: String, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val scroll = rememberScrollState()
            BackBar(stringResource(R.string.back), onBack)
            EdgeLine(scroll.canScrollBackward)
            Column(
                Modifier
                    .verticalScroll(scroll)
                    .widthIn(max = COLUMN)
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 20.dp, bottom = 32.dp)
                    // the last rows scroll under the gesture bar, not to a hard edge above it
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)),
            ) {
                Text(title, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.semantics { heading() })
                content()
            }
        }
    }
}
