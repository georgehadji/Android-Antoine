package antoine.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(stringResource(R.string.settings), style = MaterialTheme.typography.headlineMedium, modifier = Modifier.semantics { heading() })
            Text(stringResource(R.string.mobile_data_title), style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
            Column(Modifier.selectableGroup()) {
                for ((value, label) in listOf(
                    MobileData.Ask to R.string.mobile_data_ask,
                    MobileData.Always to R.string.mobile_data_always,
                    MobileData.WifiOnly to R.string.mobile_data_wifi,
                )) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .selectable(selected = value == mobileData, onClick = { onMobileData(value) }, role = Role.RadioButton),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RadioButton(selected = value == mobileData, onClick = null)
                        Text(stringResource(label))
                    }
                }
            }
            Text(stringResource(R.string.youtube_account), style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
            if (signedIn) {
                Text(stringResource(R.string.signed_in))
                OutlinedButton(onClick = onSignOut) { Text(stringResource(R.string.sign_out)) }
            } else {
                Text(stringResource(R.string.signed_out))
                Button(onClick = onSignIn) { Text(stringResource(R.string.sign_in)) }
            }
            Text(stringResource(R.string.updates_title), style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .toggleable(value = betas, onValueChange = onBetas, role = Role.Switch),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(stringResource(R.string.updates_betas), Modifier.weight(1f))
                Switch(checked = betas, onCheckedChange = null)
            }
            Text(stringResource(R.string.help_title), style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
            Text(stringResource(R.string.report_hint))
            OutlinedButton(onClick = onReport) { Text(stringResource(R.string.report)) }
            OutlinedButton(onClick = onAbout) { Text(stringResource(R.string.about)) }
            OutlinedButton(onClick = onClose) { Text(stringResource(R.string.back)) }
        }
    }
}
