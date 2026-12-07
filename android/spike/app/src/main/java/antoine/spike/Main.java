package antoine.spike;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;
import android.widget.TextView;

import com.chaquo.python.Python;
import com.chaquo.python.android.AndroidPlatform;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Runs antoine_bridge.run_all on a worker thread. Each result is a "SPIKE {json}" line under the logcat tag
 * "python.stdout"; a Java failure is logged under the tag "spike".
 * Start it with: adb shell am start -n antoine.spike/.Main --es url https://www.youtube.com/watch?v=jNQXAC9IVRw
 */
public class Main extends Activity {
    private static final String TAG = "spike";
    // a rotation or a second start recreates the activity; two runs would share the same files
    private static final AtomicBoolean busy = new AtomicBoolean();

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        TextView view = new TextView(this);
        view.setText("Antoine spike: see logcat, tag python.stdout");
        setContentView(view);
        if (!busy.compareAndSet(false, true)) {
            Log.w(TAG, "a run is already going; not starting another");
            return;
        }

        String url = getIntent().getStringExtra("url");
        if (url == null) url = "https://www.youtube.com/watch?v=jNQXAC9IVRw";
        final String link = url;
        new Thread(() -> run(link), "spike").start();
    }

    private void run(String url) {
        try {
            if (!Python.isStarted()) Python.start(new AndroidPlatform(this));
            File ytdlp = new File(getFilesDir(), "yt-dlp");
            try (InputStream in = getAssets().open("yt-dlp"); OutputStream out = new FileOutputStream(ytdlp)) {
                byte[] buffer = new byte[64 * 1024];
                for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
            }
            File out = new File(getExternalFilesDir(null), "out");
            Python.getInstance().getModule("antoine_bridge").callAttr(
                "run_all", url, out.getAbsolutePath(), getApplicationInfo().nativeLibraryDir, ytdlp.getAbsolutePath(),
                getIntent().getStringExtra("only") == null ? "" : getIntent().getStringExtra("only"));
        } catch (Throwable e) {
            Log.e(TAG, "spike failed", e);
        } finally {
            busy.set(false);
        }
    }
}
