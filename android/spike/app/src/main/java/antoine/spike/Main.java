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

/**
 * Runs antoine_bridge.run_all on a worker thread and logs each result line under the tag "spike".
 * Start it with: adb shell am start -n antoine.spike/.Main --es url https://www.youtube.com/watch?v=jNQXAC9IVRw
 */
public class Main extends Activity {
    private static final String TAG = "spike";

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        TextView view = new TextView(this);
        view.setText("Antoine spike: see logcat, tag spike");
        setContentView(view);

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
        }
    }
}
