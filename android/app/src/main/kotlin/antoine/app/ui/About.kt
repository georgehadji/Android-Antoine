package antoine.app.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import antoine.app.R

private const val SOURCE = "https://github.com/georgehadji/Android-Antoine"

/** What Antoine is built from, under which licence, and where to get the source (docs/ANDROID-PLAN.md §4). */
private val PARTS = listOf(
    Triple("Antoine", "MIT", SOURCE),
    Triple("yt-dlp", "Unlicense", "https://github.com/yt-dlp/yt-dlp"),
    // LGPL: the source and the configure flags are in the repository, android/tools
    Triple("FFmpeg 9.1", "LGPL 3.0", "$SOURCE/tree/main/android/tools"),
    Triple("LAME 3.101", "LGPL 2.0", "https://lame.sourceforge.io"),
    Triple("Mbed TLS 3.6", "Apache 2.0", "https://github.com/Mbed-TLS/mbedtls"),
    Triple("QuickJS-NG 0.18", "MIT", "https://github.com/quickjs-ng/quickjs"),
    Triple("Python 3.13", "PSF License", "https://docs.python.org/3/license.html"),
    Triple("Chaquopy 17.2", "MIT", "https://github.com/chaquo/chaquopy"),
    Triple("certifi", "MPL 2.0", "https://github.com/certifi/python-certifi"),
    Triple("Kotlin, AndroidX and Jetpack Compose", "Apache 2.0", "https://developer.android.com/jetpack/androidx"),
)

@Composable
fun AboutScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName
    Page(stringResource(R.string.about), onClose) {
        Text(
            stringResource(R.string.about_version, version.orEmpty()),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp),
        )
        for ((title, text) in listOf(R.string.fair_use_title to R.string.fair_use, R.string.privacy_title to R.string.privacy)) {
            GroupLabel(stringResource(title))
            Group { Text(stringResource(text), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(16.dp)) }
        }
        GroupLabel(stringResource(R.string.licences_title))
        Group {
            PARTS.forEachIndexed { index, (name, licence, url) ->
                // start() survives a phone with no browser
                Cell(first = index == 0, Modifier.clickable(role = Role.Button) { start(context, Intent(Intent.ACTION_VIEW, Uri.parse(url))) }) {
                    Column(Modifier.weight(1f)) {
                        Text("$name · $licence", style = MaterialTheme.typography.bodyMedium)
                        Text(shortLink(url), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Icon(Icons.Forward, contentDescription = null, tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}
