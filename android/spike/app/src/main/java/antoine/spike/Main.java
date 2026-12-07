package antoine.spike;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.TextView;

/**
 * Starts a run in the Work foreground service. Each result is a "SPIKE {json}" line under the logcat tag
 * "python.stdout"; a Java failure is logged under the tag "spike".
 * Start it with: adb shell am start -n antoine.spike/.Main --es url https://www.youtube.com/watch?v=jNQXAC9IVRw
 */
public class Main extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        TextView view = new TextView(this);
        view.setText("Antoine spike: see logcat, tag python.stdout");
        setContentView(view);
        // a rotation recreates the activity; only a fresh start runs
        if (state != null) return;

        String url = getIntent().getStringExtra("url");
        // since API 31 a foreground service can start only while the app is on screen, as here
        startForegroundService(new Intent(this, Work.class)
                .putExtra("url", url == null ? "https://www.youtube.com/watch?v=jNQXAC9IVRw" : url)
                .putExtra("only", getIntent().getStringExtra("only")));
    }
}
