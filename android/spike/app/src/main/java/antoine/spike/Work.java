package antoine.spike;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.Log;

import com.chaquo.python.Python;
import com.chaquo.python.android.AndroidPlatform;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Runs antoine_bridge.run_all in a dataSync foreground service, as the app's WorkService will (plan §3.6). Without
 * one, a phone cut the network as soon as the app left the screen. Main starts it while the activity is visible.
 */
public class Work extends Service {
    private static final String TAG = "spike";
    // a second start while a run is going must not start another; two runs would share the same files
    private static final AtomicBoolean busy = new AtomicBoolean();

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("work", "Spike runs", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, "work")
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("Antoine spike")
                .setContentText("running")
                .build();
        startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        if (!busy.compareAndSet(false, true)) {
            Log.w(TAG, "a run is already going; not starting another");
            return START_NOT_STICKY;
        }
        String url = intent.getStringExtra("url");
        String only = intent.getStringExtra("only");
        new Thread(() -> run(url, only == null ? "" : only), "spike").start();
        return START_NOT_STICKY;
    }

    private void run(String url, String only) {
        // a foreground service does not keep the CPU awake with the screen off; the plan holds one per job
        PowerManager.WakeLock wake = getSystemService(PowerManager.class)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "antoine:spike");
        wake.acquire(10 * 60 * 1000L);
        try {
            if (!Python.isStarted()) Python.start(new AndroidPlatform(this));
            File ytdlp = new File(getFilesDir(), "yt-dlp");
            try (InputStream in = getAssets().open("yt-dlp"); OutputStream out = new FileOutputStream(ytdlp)) {
                byte[] buffer = new byte[64 * 1024];
                for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
            }
            File out = new File(getExternalFilesDir(null), "out");
            File cookies = new File(getNoBackupFilesDir(), SignIn.COOKIES);
            Python.getInstance().getModule("antoine_bridge").callAttr(
                    "run_all", url, out.getAbsolutePath(), getApplicationInfo().nativeLibraryDir,
                    ytdlp.getAbsolutePath(), only, cookies.exists() ? cookies.getAbsolutePath() : "");
        } catch (Throwable e) {
            Log.e(TAG, "spike failed", e);
        } finally {
            wake.release();
            busy.set(false);
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
