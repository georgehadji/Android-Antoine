package antoine.app.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import antoine.app.R

@Composable
fun AboutScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName
    Page(stringResource(R.string.about), onClose) {
        Text(stringResource(R.string.about_version, version.orEmpty()), color = MaterialTheme.colorScheme.onSurfaceVariant)
        for ((title, text) in listOf(R.string.fair_use_title to R.string.fair_use, R.string.privacy_title to R.string.privacy)) {
            GroupLabel(stringResource(title))
            Group { Text(stringResource(text), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(16.dp)) }
        }
    }
}
