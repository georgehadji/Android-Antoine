package antoine.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import antoine.app.MobileData
import antoine.app.R

/** Mobile data and the YouTube sign-in: the two things a user may need to change. */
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
    onClose: () -> Unit,
) {
    var signingOut by rememberSaveable { mutableStateOf(false) }
    if (signingOut) SignOutDialog(onKeep = { signingOut = false }) { signingOut = false; onSignOut() }
    Page(stringResource(R.string.settings), onClose) {
        GroupLabel(stringResource(R.string.mobile_data_title))
        Group(Modifier.selectableGroup()) {
            listOf(
                MobileData.Ask to R.string.mobile_data_ask,
                MobileData.Always to R.string.mobile_data_always,
                MobileData.WifiOnly to R.string.mobile_data_wifi,
            ).forEachIndexed { index, (value, label) ->
                val on = value == mobileData
                Cell(first = index == 0, Modifier.selectable(selected = on, onClick = { onMobileData(value) }, role = Role.RadioButton)) {
                    Text(stringResource(label), Modifier.weight(1f))
                    Chosen(on)
                }
            }
        }

        GroupLabel(stringResource(R.string.youtube_account))
        Group {
            Cell(first = true, Modifier.clickable(role = Role.Button, onClick = { if (signedIn) signingOut = true else onSignIn() })) {
                Text(
                    stringResource(if (signedIn) R.string.sign_out else R.string.sign_in),
                    color = if (signedIn) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                )
            }
        }
        GroupNote(stringResource(if (signedIn) R.string.signed_in else R.string.signed_out))

        GroupLabel(stringResource(R.string.updates_title))
        Group {
            Cell(first = true, Modifier.toggleable(value = betas, onValueChange = onBetas, role = Role.Switch)) {
                Text(stringResource(R.string.updates_betas), Modifier.weight(1f))
                Toggle(betas)
            }
        }

        GroupLabel(stringResource(R.string.help_title))
        Group {
            LinkCell(stringResource(R.string.report), first = true, onReport)
            LinkCell(stringResource(R.string.about), first = false, onAbout)
        }
        GroupNote(stringResource(R.string.report_hint))
    }
}

/** Signing in again takes a password and often a code, so one stray tap must not undo it. */
@Composable
private fun SignOutDialog(onKeep: () -> Unit, onSignOut: () -> Unit) {
    AlertDialog(
        onDismissRequest = onKeep,
        title = { Text(stringResource(R.string.sign_out_title)) },
        text = { Text(stringResource(R.string.sign_out_text)) },
        confirmButton = {
            TextButton(onClick = onSignOut) { Text(stringResource(R.string.sign_out), color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = onKeep) { Text(stringResource(R.string.cancel)) } },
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
            BackBar(stringResource(R.string.back), onBack)
            Column(
                Modifier
                    .verticalScroll(rememberScrollState())
                    .widthIn(max = COLUMN)
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 20.dp, bottom = 32.dp)
                    // the last rows scroll under the gesture bar, not to a hard edge above it
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)),
            ) {
                Text(title, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(start = 4.dp).semantics { heading() })
                content()
            }
        }
    }
}
