package com.tikio.livearena;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.ConsoleMessage;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

public class MainActivity extends Activity {
    private static final int FILE_PICKER_REQUEST = 4107;
    private static final String PREFS = "tikio-settings";
    private static final String KEY_SERVER = "server-url";
    private static final String KEY_FIRST_RUN_DONE = "first-run-done";
    private static final String OFFLINE_URL = "file:///android_asset/index.html";

    private WebView webView;
    private SharedPreferences preferences;
    private ValueCallback<Uri[]> pendingFileCallback;
    private boolean showingOffline = false;
    private TextView serverLabel;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        preferences = getSharedPreferences(PREFS, MODE_PRIVATE);
        buildScreen();
        String saved = preferences.getString(KEY_SERVER, "").trim();
        if (saved.isEmpty()) {
            loadOfflineDemo();
            if (!preferences.getBoolean(KEY_FIRST_RUN_DONE, false)) showFirstRunDialog();
        } else {
            loadServer(saved);
        }
    }

    private int dp(float value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void buildScreen() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.rgb(245, 248, 250));

        LinearLayout toolbar = new LinearLayout(this);
        toolbar.setOrientation(LinearLayout.HORIZONTAL);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setPadding(dp(10), 0, dp(8), 0);
        toolbar.setBackgroundColor(Color.rgb(14, 23, 35));
        toolbar.setElevation(dp(3));

        TextView brand = new TextView(this);
        brand.setText("T!  Tik.io");
        brand.setTextColor(Color.WHITE);
        brand.setTextSize(17);
        brand.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        toolbar.addView(brand, new LinearLayout.LayoutParams(0, dp(48), 1));

        Button serverButton = toolbarButton("Servidor");
        serverButton.setOnClickListener(v -> showServerDialog());
        toolbar.addView(serverButton);

        Button reloadButton = toolbarButton("↻");
        reloadButton.setContentDescription("Recarregar arena");
        reloadButton.setOnClickListener(v -> reloadCurrent());
        toolbar.addView(reloadButton);

        root.addView(toolbar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));

        webView = new WebView(this);
        webView.setBackgroundColor(Color.rgb(248, 250, 252));
        webView.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        settings.setMediaPlaybackRequiresUserGesture(true);
        settings.setLoadsImagesAutomatically(true);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                String scheme = uri.getScheme() == null ? "" : uri.getScheme();
                return !("http".equals(scheme) || "https".equals(scheme)
                        || "file".equals(scheme) || "about".equals(scheme));
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                super.onReceivedError(view, request, error);
                if (request.isForMainFrame() && !showingOffline) {
                    showingOffline = true;
                    Toast.makeText(MainActivity.this,
                            "Servidor indisponível. Abrindo demonstração offline.", Toast.LENGTH_LONG).show();
                    view.post(() -> view.loadUrl(OFFLINE_URL));
                }
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> filePathCallback,
                                             FileChooserParams fileChooserParams) {
                if (pendingFileCallback != null) pendingFileCallback.onReceiveValue(null);
                pendingFileCallback = filePathCallback;
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");
                intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                        "audio/*", "video/mp4", "video/quicktime", "video/3gpp", "video/x-m4v"
                });
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                try {
                    startActivityForResult(intent, FILE_PICKER_REQUEST);
                } catch (Exception e) {
                    pendingFileCallback = null;
                    Toast.makeText(MainActivity.this, "Não foi possível abrir os arquivos.", Toast.LENGTH_LONG).show();
                    return false;
                }
                return true;
            }

            @Override
            public boolean onConsoleMessage(ConsoleMessage consoleMessage) {
                return super.onConsoleMessage(consoleMessage);
            }
        });

        root.addView(webView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
    }

    private Button toolbarButton(String text) {
        Button button = new Button(this);
        button.setText(text);
        button.setTextSize(11);
        button.setAllCaps(false);
        button.setTextColor(Color.WHITE);
        button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        button.setPadding(dp(8), 0, dp(8), 0);
        button.setBackgroundTintList(android.content.res.ColorStateList.valueOf(Color.rgb(35, 57, 78)));
        return button;
    }

    private void loadOfflineDemo() {
        showingOffline = true;
        if (webView != null) webView.loadUrl(OFFLINE_URL);
        updateServerLabel("Demonstração offline");
    }

    private void loadServer(String rawUrl) {
        String url = normalizeServerUrl(rawUrl);
        if (url == null) {
            Toast.makeText(this, "Endereço do servidor inválido.", Toast.LENGTH_LONG).show();
            loadOfflineDemo();
            return;
        }
        showingOffline = false;
        updateServerLabel(url);
        webView.loadUrl(url);
    }

    private String normalizeServerUrl(String raw) {
        if (raw == null) return null;
        String value = raw.trim();
        while (value.endsWith("/")) value = value.substring(0, value.length() - 1);
        Uri uri = Uri.parse(value);
        String scheme = uri.getScheme();
        if (uri.getHost() == null || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) {
            return null;
        }
        return value;
    }

    private void updateServerLabel(String value) {
        if (serverLabel != null) serverLabel.setText(value);
    }

    private void showFirstRunDialog() {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setText("http://127.0.0.1:3000");
        input.setHint("https://seu-servidor.com");
        input.setTextSize(14);
        input.setPadding(dp(12), dp(10), dp(12), dp(10));
        new AlertDialog.Builder(this)
                .setTitle("Conectar servidor Tik.io")
                .setMessage("Para conectar uma LIVE, inicie o servidor Node.js no Termux ou use uma hospedagem HTTPS. Para testar sem servidor, escolha Demonstração offline.")
                .setView(input)
                .setPositiveButton("Conectar", (dialog, which) -> {
                    preferences.edit().putBoolean(KEY_FIRST_RUN_DONE, true).apply();
                    saveAndLoadServer(input.getText().toString());
                })
                .setNegativeButton("Demonstração offline", (dialog, which) -> {
                    preferences.edit().putBoolean(KEY_FIRST_RUN_DONE, true).apply();
                    loadOfflineDemo();
                })
                .setNeutralButton("Depois", (dialog, which) -> {
                    preferences.edit().putBoolean(KEY_FIRST_RUN_DONE, true).apply();
                    loadOfflineDemo();
                })
                .show();
    }

    private void showServerDialog() {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setText(preferences.getString(KEY_SERVER, "http://127.0.0.1:3000"));
        input.setHint("https://seu-servidor.com");
        input.setTextSize(14);
        input.setPadding(dp(12), dp(10), dp(12), dp(10));
        new AlertDialog.Builder(this)
                .setTitle("Endereço do servidor")
                .setMessage("Use http://127.0.0.1:3000 se o Node.js estiver rodando neste celular pelo Termux. Para acesso externo, prefira HTTPS.")
                .setView(input)
                .setPositiveButton("Conectar", (dialog, which) -> saveAndLoadServer(input.getText().toString()))
                .setNeutralButton("Modo offline", (dialog, which) -> {
                    preferences.edit().remove(KEY_SERVER).apply();
                    loadOfflineDemo();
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
        preferences.edit().putString(KEY_SERVER, url).putBoolean(KEY_FIRST_RUN_DONE, true).apply();
        loadServer(url);
    }

    private void reloadCurrent() {
        if (webView == null) return;
        if (showingOffline) webView.loadUrl(OFFLINE_URL);
        else webView.reload();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == FILE_PICKER_REQUEST && pendingFileCallback != null) {
            Uri[] results = null;
            if (resultCode == RESULT_OK && data != null) {
                Uri uri = data.getData();
                if (uri != null) results = new Uri[]{uri};
            }
            pendingFileCallback.onReceiveValue(results);
            pendingFileCallback = null;
        }
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) webView.goBack();
        else super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        if (pendingFileCallback != null) pendingFileCallback.onReceiveValue(null);
        if (webView != null) {
            webView.stopLoading();
            webView.destroy();
        }
        super.onDestroy();
    }
}
