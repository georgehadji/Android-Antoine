package antoine.app.ui

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import antoine.app.R

/** Asks to send notifications once, when the first download starts: they show its progress and say when it is saved. */
@Composable
internal fun AskForNotifications(downloading: Boolean, settings: antoine.app.Settings) {
    if (Build.VERSION.SDK_INT < 33) return
    val context = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(downloading) {
        if (!downloading || settings.notificationsAsked) return@LaunchedEffect
        settings.notificationsAsked = true
        if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            ask.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

/** Says that notifications are off, and leads to Android's switch for them. Asked again on the way back from there. */
@Composable
internal fun NotificationsOff() {
    val context = LocalContext.current
    var off by remember { mutableStateOf(false) }
    LifecycleResumeEffect(context) {
        off = !context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
        onPauseOrDispose {}
    }
    if (!off) return
    Quiet(stringResource(R.string.notifications_off), MaterialTheme.typography.bodySmall)
    Pill(stringResource(R.string.notifications_turn_on), {
        start(context, Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
    }, kind = Kind.Plain)
}
