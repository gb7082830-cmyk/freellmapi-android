package co.freellmapi.local;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

public class MainActivity extends Activity implements NodeServerService.Listener {
    private static final int FILE_CHOOSER_REQ = 2001;
    private static final int NOTIF_PERM_REQ = 2002;

    private FrameLayout rootLayout;
    private LinearLayout loadingView;
    private TextView statusText;
    private ProgressBar progressBar;
    private Button retryButton;
    private WebView webView;

    private ValueCallback<Uri[]> filePathCallback;
    private int loadedPort = 0;

    private class AndroidBridge {
        @JavascriptInterface
        public String getSessionToken() {
            return NodeServerService.getCurrentToken();
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        rootLayout = new FrameLayout(this);
        rootLayout.setBackgroundColor(Color.parseColor("#09090B"));
        setupInsets(rootLayout);

        // WebView
        webView = new WebView(this);
        webView.setBackgroundColor(Color.parseColor("#09090B"));
        webView.setVisibility(View.GONE);
        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setDatabaseEnabled(true);
        ws.setAllowFileAccess(false);
        ws.setMediaPlaybackRequiresUserGesture(false);
        ws.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        webView.addJavascriptInterface(new AndroidBridge(), "_AndroidBridge");

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                super.onPageStarted(view, url, favicon);
                injectDesktopShim(view);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                String host = uri.getHost();
                if ("127.0.0.1".equals(host) || "localhost".equals(host)) {
                    return false;
                }
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, uri));
                } catch (Exception ignored) {
                }
                return true;
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request.isForMainFrame()) {
                    showError("WebView error: " + error.getDescription());
                }
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (filePathCallback != null) {
                    filePathCallback.onReceiveValue(null);
                }
                filePathCallback = callback;
                try {
                    startActivityForResult(params.createIntent(), FILE_CHOOSER_REQ);
                    return true;
                } catch (Exception e) {
                    filePathCallback = null;
                    return false;
                }
            }
        });

        rootLayout.addView(webView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Loading / error overlay
        loadingView = new LinearLayout(this);
        loadingView.setOrientation(LinearLayout.VERTICAL);
        loadingView.setGravity(Gravity.CENTER);
        loadingView.setPadding(48, 48, 48, 48);
        loadingView.setBackgroundColor(Color.parseColor("#09090B"));

        TextView title = new TextView(this);
        title.setText("FreeLLMAPI");
        title.setTextColor(Color.WHITE);
        title.setTextSize(26f);
        title.setGravity(Gravity.CENTER);
        loadingView.addView(title);

        progressBar = new ProgressBar(this);
        LinearLayout.LayoutParams pbParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pbParams.topMargin = 32;
        loadingView.addView(progressBar, pbParams);

        ScrollView scroll = new ScrollView(this);
        LinearLayout.LayoutParams scParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        scParams.topMargin = 24;

        statusText = new TextView(this);
        statusText.setText("Starting local LLM router...");
        statusText.setTextColor(Color.parseColor("#A1A1AA"));
        statusText.setTextSize(14f);
        statusText.setGravity(Gravity.CENTER);
        scroll.addView(statusText);
        loadingView.addView(scroll, scParams);

        retryButton = new Button(this);
        retryButton.setText("Retry");
        retryButton.setVisibility(View.GONE);
        retryButton.setOnClickListener(v -> startNodeService());
        LinearLayout.LayoutParams btnParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        btnParams.topMargin = 24;
        loadingView.addView(retryButton, btnParams);

        rootLayout.addView(loadingView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        setContentView(rootLayout);

        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTIF_PERM_REQ);
        }

        startNodeService();
    }

    private void setupInsets(View view) {
        view.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            } else {
                v.setPadding(
                        insets.getSystemWindowInsetLeft(),
                        insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight(),
                        insets.getSystemWindowInsetBottom());
            }
            return insets;
        });
    }

    private void startNodeService() {
        loadedPort = 0;
        loadingView.setVisibility(View.VISIBLE);
        webView.setVisibility(View.GONE);
        progressBar.setVisibility(View.VISIBLE);
        retryButton.setVisibility(View.GONE);
        statusText.setText("Starting local LLM router...");

        Intent svc = new Intent(this, NodeServerService.class);
        svc.setAction(NodeServerService.ACTION_START);
        startForegroundService(svc);
    }

    private void injectDesktopShim(WebView view) {
        String js = "window.__FREEAPI_DESKTOP__ = true;"
                + "window.__FREEAPI_PLATFORM__ = 'android';"
                + "window.__FREEAPI_VERSION__ = '0.16.91';"
                + "window.__FREEAPI_SESSION__ = async function() { return window._AndroidBridge.getSessionToken(); };";
        view.evaluateJavascript(js, null);
    }

    private void showError(String msg) {
        loadingView.setVisibility(View.VISIBLE);
        webView.setVisibility(View.GONE);
        progressBar.setVisibility(View.GONE);
        retryButton.setVisibility(View.VISIBLE);
        statusText.setText(msg);
    }

    @Override
    protected void onStart() {
        super.onStart();
        NodeServerService.addListener(this);
    }

    @Override
    protected void onStop() {
        NodeServerService.removeListener(this);
        super.onStop();
    }

    @Override
    public void onStatusChanged(String status, int port, String token, String error) {
        runOnUiThread(() -> {
            if ("READY".equals(status) && port > 0) {
                if (loadedPort != port) {
                    loadedPort = port;
                    loadingView.setVisibility(View.GONE);
                    webView.setVisibility(View.VISIBLE);
                    String baseUrl = "http://127.0.0.1:" + port + "/";
                    String escapedToken = token.replace("\\", "\\\\").replace("'", "\\'");
                    String html = "<!doctype html><html><head><meta charset='utf-8'></head><body><script>"
                            + "try{localStorage.setItem('freellmapi_dashboard_token','" + escapedToken + "');}catch(e){}"
                            + "location.replace('" + baseUrl + "');"
                            + "</script></body></html>";
                    webView.loadDataWithBaseURL(baseUrl, html, "text/html", "utf-8", null);
                }
            } else if ("ERROR".equals(status)) {
                showError(error);
            } else if ("STARTING".equals(status)) {
                progressBar.setVisibility(View.VISIBLE);
                retryButton.setVisibility(View.GONE);
                statusText.setText("Booting Node.js & SQLite router...");
            }
        });
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == FILE_CHOOSER_REQ && filePathCallback != null) {
            Uri[] results = WebChromeClient.FileChooserParams.parseResult(resultCode, data);
            filePathCallback.onReceiveValue(results);
            filePathCallback = null;
        }
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.getVisibility() == View.VISIBLE && webView.canGoBack()) {
            webView.goBack();
        } else {
            moveTaskToBack(true);
        }
    }
}
