package antoine.app.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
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
    val link = TextLinkStyles(SpanStyle(color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline))
    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(stringResource(R.string.about), style = MaterialTheme.typography.headlineMedium, modifier = Modifier.semantics { heading() })
            Text(stringResource(R.string.about_version, version.orEmpty()))
            Text(stringResource(R.string.fair_use_title), style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
            Text(stringResource(R.string.fair_use))
            Text(stringResource(R.string.privacy_title), style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
            Text(stringResource(R.string.privacy))
            Text(stringResource(R.string.licences_title), style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
            for ((name, licence, url) in PARTS) {
                Text(buildAnnotatedString {
                    append("$name · $licence\n")
                    // start() survives a phone with no browser; Compose's default handler crashes there
                    withLink(LinkAnnotation.Url(url, link) { start(context, Intent(Intent.ACTION_VIEW, Uri.parse(url))) }) { append(url) }
                }, style = MaterialTheme.typography.bodyMedium)
            }
            OutlinedButton(onClick = onClose) { Text(stringResource(R.string.back)) }
        }
    }
}
