package com.tikio.livearena;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.webkit.ConsoleMessage;
import android.webkit.CookieManager;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;

public final class MainActivity extends Activity {
    private static final int FILE_PICKER_REQUEST = 4107;
    private static final String PREFS = "tikio-settings";
    private static final String KEY_SERVER = "server-url";
    private static final String KEY_WEB_STATE = "web-state";
    private static final String DEFAULT_SERVER_URL =
            "https://heyninja67-png.github.io/potential-octo-couscous/";
    private static final String OFFLINE_URL = "file:///android_asset/index.html";

    private FrameLayout root;
    private WebView webView;
    private SharedPreferences preferences;
    private ValueCallback<Uri[]> pendingFileCallback;
    private WebChromeClient.CustomViewCallback customViewCallback;
    private View customView;
    private String currentUrl = DEFAULT_SERVER_URL;
    private boolean showingOffline;
    private boolean recoveringRenderer;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        preferences = getSharedPreferences(PREFS, MODE_PRIVATE);
        configureWindow();
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.rgb(248, 250, 252));
        setContentView(root);

        createWebView();

        boolean restored = false;
        if (savedInstanceState != null && webView != null) {
            Bundle webState = savedInstanceState.getBundle(KEY_WEB_STATE);
            if (webState != null) {
                restored = webView.restoreState(webState) != null;
                if (restored) {
                    currentUrl = webView.getUrl() == null ? DEFAULT_SERVER_URL : webView.getUrl();
                    showingOffline = currentUrl.startsWith("file:");
                }
            }
        }

        if (!restored) {
            String saved = preferences.getString(KEY_SERVER, DEFAULT_SERVER_URL);
            loadServer(saved == null || saved.trim().isEmpty() ? DEFAULT_SERVER_URL : saved);
        }
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void configureWindow() {
        Window window = getWindow();
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);
        window.setBackgroundDrawableResource(android.R.color.transparent);
        window.getDecorView().setBackgroundColor(Color.rgb(248, 250, 252));
        hideSystemUi();
    }

    private void hideSystemUi() {
        Window window = getWindow();
        View decor = window.getDecorView();
        int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;
        decor.setSystemUiVisibility(flags);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowInsetsController controller = decor.getWindowInsetsController();
            if (controller != null) {
                controller.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                controller.setSystemBarsBehavior(
                        WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        }
    }

    private void createWebView() {
        webView = new WebView(this);
        webView.setBackgroundColor(Color.rgb(248, 250, 252));
        webView.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        webView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        webView.setVerticalScrollBarEnabled(false);
        webView.setHorizontalScrollBarEnabled(false);
        webView.setScrollBarStyle(View.SCROLLBARS_INSIDE_OVERLAY);
        webView.setFocusable(true);
        webView.setFocusableInTouchMode(true);

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        settings.setAllowFileAccessFromFileURLs(false);
        settings.setAllowUniversalAccessFromFileURLs(false);
        settings.setLoadsImagesAutomatically(true);
        settings.setBlockNetworkImage(false);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(false);
        settings.setSupportMultipleWindows(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setDefaultTextEncodingName("UTF-8");
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            settings.setSafeBrowsingEnabled(true);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            settings.setOffscreenPreRaster(false);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            settings.setForceDark(WebSettings.FORCE_DARK_OFF);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_BOUND, true);
        }

        CookieManager cookies = CookieManager.getInstance();
        cookies.setAcceptCookie(true);
        cookies.setAcceptThirdPartyCookies(webView, true);
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG);

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return handleNavigation(request.getUrl());
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return handleNavigation(Uri.parse(url));
            }

            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                currentUrl = url;
                showingOffline = url != null && url.startsWith("file:");
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request,
                                        WebResourceError error) {
                super.onReceivedError(view, request, error);
                if (!request.isForMainFrame()) return;
                if (showingOffline) {
                    Toast.makeText(MainActivity.this,
                            "Não foi possível abrir a demonstração local.", Toast.LENGTH_LONG).show();
                    return;
                }
                openOfflineFallback();
            }

            @Override
            public void onReceivedHttpError(WebView view, WebResourceRequest request,
                                            android.webkit.WebResourceResponse response) {
                super.onReceivedHttpError(view, request, response);
                if (request.isForMainFrame() && response.getStatusCode() >= 500 && !showingOffline) {
                    openOfflineFallback();
                }
            }

            @Override
            public boolean onRenderProcessGone(WebView view,
                                               android.webkit.RenderProcessGoneDetail detail) {
                recoverFromRendererCrash(view);
                return true;
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> filePathCallback,
                                             FileChooserParams fileChooserParams) {
                if (pendingFileCallback != null) pendingFileCallback.onReceiveValue(null);
                pendingFileCallback = filePathCallback;
                try {
                    Intent intent = fileChooserParams.createIntent();
                    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivityForResult(intent, FILE_PICKER_REQUEST);
                } catch (Exception error) {
                    pendingFileCallback = null;
                    Toast.makeText(MainActivity.this,
                            "Não foi possível abrir os arquivos.", Toast.LENGTH_LONG).show();
                    return false;
                }
                return true;
            }

            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                if (customView != null) {
                    callback.onCustomViewHidden();
                    return;
                }
                customView = view;
                customViewCallback = callback;
                webView.setVisibility(View.GONE);
                root.addView(customView, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
                hideSystemUi();
            }

            @Override
            public void onHideCustomView() {
                hideCustomView();
            }

            @Override
            public boolean onConsoleMessage(ConsoleMessage consoleMessage) {
                return super.onConsoleMessage(consoleMessage);
            }
        });

        root.addView(webView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private boolean handleNavigation(Uri uri) {
        if (uri == null) return true;
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
        if ("https".equals(scheme) || "http".equals(scheme)
                || "file".equals(scheme) || "about".equals(scheme)) {
            return false;
        }

        try {
            Intent intent;
            if ("intent".equals(scheme)) {
                intent = Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME);
                if (intent.resolveActivity(getPackageManager()) == null) {
                    String fallback = intent.getStringExtra("browser_fallback_url");
                    if (fallback != null) {
                        webView.loadUrl(fallback);
                        return true;
                    }
                }
            } else {
                intent = new Intent(Intent.ACTION_VIEW, uri);
            }
            startActivity(intent);
        } catch (Exception ignored) {
            Toast.makeText(this, "Não há aplicativo para abrir este link.", Toast.LENGTH_SHORT).show();
        }
        return true;
    }

    private void openOfflineFallback() {
        if (showingOffline || webView == null) return;
        showingOffline = true;
        currentUrl = OFFLINE_URL;
        Toast.makeText(this,
                "Sem conexão com o site. Abrindo a versão local.", Toast.LENGTH_LONG).show();
        webView.post(() -> {
            if (webView != null) webView.loadUrl(OFFLINE_URL);
        });
    }

    private void recoverFromRendererCrash(WebView crashedView) {
        if (recoveringRenderer || root == null || isFinishing()) return;
        recoveringRenderer = true;
        String restoreUrl = currentUrl == null ? DEFAULT_SERVER_URL : currentUrl;
        root.removeView(crashedView);
        crashedView.destroy();
        webView = null;
        createWebView();
        recoveringRenderer = false;
        if (restoreUrl.startsWith("file:")) {
            showingOffline = true;
            webView.loadUrl(OFFLINE_URL);
        } else {
            loadServer(restoreUrl);
        }
        Toast.makeText(this, "O motor gráfico foi reiniciado.", Toast.LENGTH_SHORT).show();
    }

    private void hideCustomView() {
        if (customView == null) return;
        root.removeView(customView);
        customView = null;
        webView.setVisibility(View.VISIBLE);
        if (customViewCallback != null) {
            customViewCallback.onCustomViewHidden();
            customViewCallback = null;
        }
        hideSystemUi();
    }

    private void loadOfflineDemo() {
        showingOffline = true;
        currentUrl = OFFLINE_URL;
        if (webView != null) webView.loadUrl(OFFLINE_URL);
    }

    private void loadServer(String rawUrl) {
        String url = normalizeServerUrl(rawUrl);
        if (url == null) {
            Toast.makeText(this, "Endereço do site inválido.", Toast.LENGTH_LONG).show();
            return;
        }
        currentUrl = url;
        showingOffline = false;
        webView.loadUrl(url);
    }

    private String normalizeServerUrl(String raw) {
        if (raw == null) return null;
        String value = raw.trim();
        if (value.isEmpty()) return null;
        Uri uri = Uri.parse(value);
        String scheme = uri.getScheme();
        if (uri.getHost() == null || !("http".equalsIgnoreCase(scheme)
                || "https".equalsIgnoreCase(scheme))) return null;
        return value;
    }

    private void showAppMenu() {
        String[] options = {
                "Recarregar Tik.io",
                "Configurar endereço do site",
                "Abrir demonstração offline",
                "Sair do aplicativo"
        };
        new AlertDialog.Builder(this)
                .setTitle("Tik.io")
                .setItems(options, (dialog, which) -> {
                    if (which == 0) reloadCurrent();
                    else if (which == 1) showServerDialog();
                    else if (which == 2) loadOfflineDemo();
                    else if (which == 3) finish();
                })
                .setNegativeButton("Cancelar", null)
                .show();
    }

    private void showServerDialog() {
        android.widget.EditText input = new android.widget.EditText(this);
        input.setSingleLine(true);
        input.setText(preferences.getString(KEY_SERVER, DEFAULT_SERVER_URL));
        input.setHint("https://seu-site.com");
        input.setTextSize(14);
        input.setPadding(dp(12), dp(10), dp(12), dp(10));
        new AlertDialog.Builder(this)
                .setTitle("Endereço do site Tik.io")
                .setMessage("O site oficial já vem configurado. Altere somente para usar outra interface hospedada.")
                .setView(input)
                .setPositiveButton("Conectar", (dialog, which) -> saveAndLoadServer(input.getText().toString()))
                .setNeutralButton("Site oficial", (dialog, which) -> {
                    preferences.edit().putString(KEY_SERVER, DEFAULT_SERVER_URL).apply();
                    loadServer(DEFAULT_SERVER_URL);
                })
                .setNegativeButton("Cancelar", null)
                .show();
    }

    private void saveAndLoadServer(String raw) {
        String url = normalizeServerUrl(raw);
        if (url == null) {
            Toast.makeText(this, "Informe um endereço HTTP ou HTTPS válido.", Toast.LENGTH_LONG).show();
            return;
        }
        preferences.edit().putString(KEY_SERVER, url).apply();
        loadServer(url);
    }

    private void reloadCurrent() {
        if (webView == null) return;
        if (webView.getProgress() < 100) webView.stopLoading();
        if (showingOffline) webView.loadUrl(OFFLINE_URL);
        else webView.reload();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != FILE_PICKER_REQUEST || pendingFileCallback == null) return;

        Uri[] results = null;
        if (resultCode == RESULT_OK && data != null) {
            if (data.getClipData() != null) {
                int count = data.getClipData().getItemCount();
                results = new Uri[count];
                for (int i = 0; i < count; i++) {
                    results[i] = data.getClipData().getItemAt(i).getUri();
                }
            } else if (data.getData() != null) {
                results = new Uri[]{data.getData()};
            }
        }
        pendingFileCallback.onReceiveValue(results);
        pendingFileCallback = null;
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        if (webView != null) {
            Bundle webState = new Bundle();
            webView.saveState(webState);
            outState.putBundle(KEY_WEB_STATE, webState);
        }
        super.onSaveInstanceState(outState);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (webView != null) {
            webView.onResume();
            webView.resumeTimers();
        }
        hideSystemUi();
    }

    @Override
    protected void onPause() {
        if (webView != null) {
            webView.onPause();
            webView.pauseTimers();
        }
        super.onPause();
    }

    @Override
    public void onBackPressed() {
        if (customView != null) {
            hideCustomView();
        } else if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            showAppMenu();
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemUi();
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        hideSystemUi();
    }

    @Override
    protected void onDestroy() {
        if (pendingFileCallback != null) {
            pendingFileCallback.onReceiveValue(null);
            pendingFileCallback = null;
        }
        hideCustomView();
        if (webView != null) {
            webView.stopLoading();
            webView.setWebViewClient(null);
            webView.setWebChromeClient(null);
            root.removeView(webView);
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }
}
