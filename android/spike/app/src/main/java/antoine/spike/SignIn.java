package antoine.spike;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;

/**
 * Plan §3.5's sign-in: a WebView on Google's sign-in page for YouTube. When it leaves the screen, the YouTube and
 * Google cookies are written as a Netscape cookies.txt for yt-dlp's cookiefile. Cookie values are never logged.
 * Start it with: adb shell am start -n antoine.spike/.SignIn
 */
public class SignIn extends Activity {
    static final String COOKIES = "cookies.txt";
    private static final String TAG = "spike";
    private static final String START =
            "https://accounts.google.com/ServiceLogin?service=youtube&continue=https%3A%2F%2Fwww.youtube.com%2F";

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        // the sign-in screen must not show in screenshots or the recent-apps list
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE);
        WebView web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setSafeBrowsingEnabled(true);
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (allowed(uri)) return false;
                // the host only: a query can carry tokens
                Log.w(TAG, "sign-in left the allowed hosts, opened in the browser: " + uri.getHost());
                startActivity(new Intent(Intent.ACTION_VIEW, uri));
                return true;
            }
        });
        setContentView(web);
        web.loadUrl(START);
    }

    static boolean allowed(Uri uri) {
        String host = uri.getHost();
        if (!"https".equals(uri.getScheme()) || host == null) return false;
        for (String domain : new String[]{"google.com", "youtube.com"}) {
            if (host.equals(domain) || host.endsWith("." + domain)) return true;
        }
        return false;
    }

    @Override
    protected void onStop() {
        super.onStop();
        CookieManager.getInstance().flush();
        try {
            save();
        } catch (Exception e) {
            Log.e(TAG, "could not write the cookies file", e);
        }
    }

    private void save() throws Exception {
        StringBuilder text = new StringBuilder("# Netscape HTTP Cookie File\n");
        int count = 0;
        boolean signedIn = false;
        // getCookie gives only name=value pairs (HttpOnly ones too); domain, path and expiry are not exposed
        long expires = System.currentTimeMillis() / 1000 + 30L * 24 * 3600;
        for (String domain : new String[]{"youtube.com", "google.com"}) {
            String header = CookieManager.getInstance().getCookie("https://www." + domain);
            if (header == null) continue;
            for (String pair : header.split(";\\s*")) {
                int eq = pair.indexOf('=');
                if (eq <= 0) continue;
                String name = pair.substring(0, eq);
                text.append('.').append(domain).append("\tTRUE\t/\tTRUE\t").append(expires).append('\t')
                        .append(name).append('\t').append(pair.substring(eq + 1)).append('\n');
                count++;
                if (domain.equals("youtube.com") && name.equals("SAPISID")) signedIn = true;
            }
        }
        File file = new File(getNoBackupFilesDir(), COOKIES);
        File temp = new File(getNoBackupFilesDir(), COOKIES + ".tmp");
        try (Writer w = new OutputStreamWriter(new FileOutputStream(temp), StandardCharsets.UTF_8)) {
            w.write(text.toString());
        }
        if (!temp.renameTo(file)) throw new IllegalStateException("rename failed");
        Log.i(TAG, "cookies file written: " + count + " cookies, YouTube SAPISID " + (signedIn ? "present" : "absent"));
    }
}
