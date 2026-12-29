package co.freellmapi.local;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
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

import org.json.JSONObject;

public class MainActivity extends Activity implements NodeServerService.Listener {
    private static final int FILE_CHOOSER_REQ = 2001;
    private static final int NOTIF_PERM_REQ = 2002;

    private FrameLayout rootLayout;
    private LinearLayout loadingView;
    private TextView titleView;
    private TextView deviceInfoView;
    private TextView statusText;
    private ProgressBar progressBar;
    private Button retryButton;
    private WebView webView;

    private ValueCallback<Uri[]> filePathCallback;
    private int loadedPort = 0;
    private DeviceProfile currentProfile;

    private static final class DeviceProfile {
        final String manufacturer;
        final String model;
        final String displayModel;
        final String deviceCode;
        final String androidVersion;
        final int sdkInt;
        final String abi;
        final int screenWidthDp;
        final int screenHeightDp;
        final int smallestWidthDp;
        final float density;
        final String orientation;
        final String screenClass;
        final boolean isDark;

        DeviceProfile(
                String manufacturer,
                String model,
                String displayModel,
                String deviceCode,
                String androidVersion,
                int sdkInt,
                String abi,
                int screenWidthDp,
                int screenHeightDp,
                int smallestWidthDp,
                float density,
                String orientation,
                String screenClass,
                boolean isDark) {
            this.manufacturer = manufacturer;
            this.model = model;
            this.displayModel = displayModel;
            this.deviceCode = deviceCode;
            this.androidVersion = androidVersion;
            this.sdkInt = sdkInt;
            this.abi = abi;
            this.screenWidthDp = screenWidthDp;
            this.screenHeightDp = screenHeightDp;
            this.smallestWidthDp = smallestWidthDp;
            this.density = density;
            this.orientation = orientation;
            this.screenClass = screenClass;
            this.isDark = isDark;
        }

        String toJsonString() {
            try {
                JSONObject obj = new JSONObject();
                obj.put("manufacturer", manufacturer);
                obj.put("model", model);
                obj.put("displayModel", displayModel);
                obj.put("device", deviceCode);
                obj.put("androidVersion", androidVersion);
                obj.put("sdkInt", sdkInt);
                obj.put("abi", abi);
                obj.put("screenWidthDp", screenWidthDp);
                obj.put("screenHeightDp", screenHeightDp);
                obj.put("smallestScreenWidthDp", smallestWidthDp);
                obj.put("density", density);
                obj.put("orientation", orientation);
                obj.put("screenClass", screenClass);
                obj.put("isDark", isDark);
                return obj.toString();
            } catch (Exception e) {
                return "{}";
            }
        }
    }

    private class AndroidBridge {
        @JavascriptInterface
        public String getSessionToken() {
            return NodeServerService.getCurrentToken();
        }

        @JavascriptInterface
        public String getDeviceInfoJson() {
            DeviceProfile p = currentProfile != null
                    ? currentProfile
                    : detectDeviceProfile(getResources().getConfiguration());
            return p.toJsonString();
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        if (Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(lp);
        }

        rootLayout = new FrameLayout(this);
        setupInsets(rootLayout);

        // WebView
        webView = new WebView(this);
        webView.setVisibility(View.GONE);
        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setDatabaseEnabled(true);
        ws.setAllowFileAccess(false);
        ws.setUseWideViewPort(true);
        ws.setLoadWithOverviewMode(true);
        ws.setSupportZoom(false);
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

        titleView = new TextView(this);
        titleView.setText("FreeLLMAPI");
        titleView.setGravity(Gravity.CENTER);
        loadingView.addView(titleView);

        deviceInfoView = new TextView(this);
        deviceInfoView.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams devParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        devParams.topMargin = 14;
        loadingView.addView(deviceInfoView, devParams);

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
        applyAdaptiveScreen(getResources().getConfiguration());

        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTIF_PERM_REQ);
        }

        startNodeService();
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        applyAdaptiveScreen(newConfig);
        if (webView != null && webView.getVisibility() == View.VISIBLE) {
            injectDesktopShim(webView);
            webView.evaluateJavascript(
                    "window.dispatchEvent(new CustomEvent('freellmapi:devicechange',{detail:window.__FREEAPI_DEVICE__}));",
                    null);
        }
    }

    private DeviceProfile detectDeviceProfile(Configuration config) {
        String manufacturer = Build.MANUFACTURER != null ? Build.MANUFACTURER.trim() : "";
        String model = Build.MODEL != null ? Build.MODEL.trim() : "Android";
        String displayModel;
        if (manufacturer.isEmpty() || model.toLowerCase().startsWith(manufacturer.toLowerCase())) {
            displayModel = model;
        } else {
            String cap = manufacturer.substring(0, 1).toUpperCase() + manufacturer.substring(1);
            displayModel = cap + " " + model;
        }
        String abi = (Build.SUPPORTED_ABIS != null && Build.SUPPORTED_ABIS.length > 0)
                ? Build.SUPPORTED_ABIS[0]
                : "arm64-v8a";

        DisplayMetrics dm = getResources().getDisplayMetrics();
        int widthDp = config.screenWidthDp > 0
                ? config.screenWidthDp
                : Math.round(dm.widthPixels / Math.max(dm.density, 1f));
        int heightDp = config.screenHeightDp > 0
                ? config.screenHeightDp
                : Math.round(dm.heightPixels / Math.max(dm.density, 1f));
        int swDp = config.smallestScreenWidthDp > 0
                ? config.smallestScreenWidthDp
                : Math.min(widthDp, heightDp);

        String screenClass;
        if (swDp < 360) {
            screenClass = "compact";
        } else if (swDp < 600) {
            screenClass = "phone";
        } else if (swDp < 840) {
            screenClass = "tablet";
        } else {
            screenClass = "large";
        }

        String orientation = config.orientation == Configuration.ORIENTATION_LANDSCAPE
                ? "landscape"
                : "portrait";
        boolean isDark = (config.uiMode & Configuration.UI_MODE_NIGHT_MASK) != Configuration.UI_MODE_NIGHT_NO;

        return new DeviceProfile(
                manufacturer,
                model,
                displayModel,
                Build.DEVICE != null ? Build.DEVICE : "",
                Build.VERSION.RELEASE != null ? Build.VERSION.RELEASE : "",
                Build.VERSION.SDK_INT,
                abi,
                widthDp,
                heightDp,
                swDp,
                dm.density,
                orientation,
                screenClass,
                isDark
        );
    }

    private void applyAdaptiveScreen(Configuration config) {
        currentProfile = detectDeviceProfile(config);
        DeviceProfile p = currentProfile;

        int bgColor = p.isDark ? Color.parseColor("#09090B") : Color.parseColor("#FAFAFA");
        int fgColor = p.isDark ? Color.parseColor("#FAFAFA") : Color.parseColor("#09090B");
        int mutedColor = p.isDark ? Color.parseColor("#A1A1AA") : Color.parseColor("#52525B");

        rootLayout.setBackgroundColor(bgColor);
        loadingView.setBackgroundColor(bgColor);
        webView.setBackgroundColor(bgColor);
        titleView.setTextColor(fgColor);
        deviceInfoView.setTextColor(mutedColor);
        statusText.setTextColor(mutedColor);

        // Adapt splash spacing & typography to detected screen class
        int padPx = Math.round(("compact".equals(p.screenClass) ? 20 : ("tablet".equals(p.screenClass) || "large".equals(p.screenClass) ? 48 : 28)) * p.density);
        loadingView.setPadding(padPx, padPx, padPx, padPx);
        titleView.setTextSize("compact".equals(p.screenClass) ? 22f : ("tablet".equals(p.screenClass) || "large".equals(p.screenClass) ? 30f : 26f));
        deviceInfoView.setTextSize("compact".equals(p.screenClass) ? 12f : 13f);
        statusText.setTextSize("compact".equals(p.screenClass) ? 13f : 14f);

        deviceInfoView.setText(
                p.displayModel + " • Android " + p.androidVersion + " (" + p.abi + ")\n"
                        + p.screenWidthDp + "×" + p.screenHeightDp + " dp (" + p.screenClass + ", " + p.orientation + ")"
        );

        // Tune WebView text zoom for compact vs standard/tablet screens
        WebSettings ws = webView.getSettings();
        ws.setTextZoom("compact".equals(p.screenClass) ? 92 : 100);

        // Sync Android system bar colors and icon contrast with detected theme
        Window window = getWindow();
        window.setStatusBarColor(bgColor);
        window.setNavigationBarColor(bgColor);
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController ctrl = window.getInsetsController();
            if (ctrl != null) {
                int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                ctrl.setSystemBarsAppearance(p.isDark ? 0 : mask, mask);
            }
        } else {
            int flags = window.getDecorView().getSystemUiVisibility();
            if (p.isDark) {
                flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            } else {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            }
            window.getDecorView().setSystemUiVisibility(flags);
        }
    }

    private void setupInsets(View view) {
        view.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(
                        WindowInsets.Type.systemBars()
                                | WindowInsets.Type.displayCutout()
                                | WindowInsets.Type.ime());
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
        String deviceJson = currentProfile != null
                ? currentProfile.toJsonString()
                : detectDeviceProfile(getResources().getConfiguration()).toJsonString();
        String js = "window.__FREEAPI_DESKTOP__ = true;"
                + "window.__FREEAPI_PLATFORM__ = 'android';"
                + "window.__FREEAPI_VERSION__ = '0.16.91';"
                + "window.__FREEAPI_DEVICE__ = " + deviceJson + ";"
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
