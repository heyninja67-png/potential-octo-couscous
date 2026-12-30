package com.tikio.livearena;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.opengl.GLSurfaceView;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

public final class MainActivity extends Activity {
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private GLSurfaceView glView;
    private ArenaRenderer renderer;
    private BackendClient backend;
    private TextView statusText;
    private TextView playerCountText;
    private TextView viewerCountText;
    private TextView eventText;
    private Button connectButton;
    private Button disconnectButton;
    private boolean connected;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(Color.rgb(8, 9, 12));
        getWindow().setNavigationBarColor(Color.rgb(8, 9, 12));
        buildInterface();
        createBackend();
    }

    private void buildInterface() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.rgb(8, 9, 12));
        root.setPadding(dp(16), dp(12), dp(16), dp(12));

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView logo = new TextView(this);
        logo.setText("T!K.IO");
        logo.setTextColor(Color.WHITE);
        logo.setTextSize(25);
        logo.setTypeface(Typeface.create("monospace", Typeface.BOLD));
        header.addView(logo, new LinearLayout.LayoutParams(0, dp(42), 1f));

        TextView engine = new TextView(this);
        engine.setText("NATIVE  /  OPENGL ES");
        engine.setTextColor(Color.rgb(170, 174, 184));
        engine.setTextSize(10);
        engine.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        engine.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(engine);
        root.addView(header, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(44)));

        LinearLayout statusRow = new LinearLayout(this);
        statusRow.setOrientation(LinearLayout.HORIZONTAL);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        statusRow.setPadding(dp(12), 0, dp(12), 0);
        statusRow.setBackground(roundRect(Color.rgb(24, 26, 32), dp(12)));

        statusText = new TextView(this);
        statusText.setText("●  OFFLINE");
        statusText.setTextColor(Color.rgb(205, 208, 215));
        statusText.setTextSize(12);
        statusText.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        statusRow.addView(statusText, new LinearLayout.LayoutParams(0, dp(38), 1f));
        playerCountText = makeStat("0 PLAYERS");
        statusRow.addView(playerCountText);
        root.addView(statusRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(40)));
        addSpace(root, 10);

        FrameLayout arenaFrame = new FrameLayout(this);
        arenaFrame.setBackground(roundRect(Color.rgb(13, 15, 20), dp(18)));
        arenaFrame.setClipToOutline(true);
        renderer = new ArenaRenderer();
        glView = new GLSurfaceView(this);
        glView.setEGLContextClientVersion(2);
        glView.setPreserveEGLContextOnPause(true);
        glView.setRenderer(renderer);
        glView.setRenderMode(GLSurfaceView.RENDERMODE_CONTINUOUSLY);
        arenaFrame.addView(glView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        TextView arenaLabel = new TextView(this);
        arenaLabel.setText("ARENA 01  /  LIVE WORLD");
        arenaLabel.setTextColor(Color.rgb(180, 184, 194));
        arenaLabel.setTextSize(9);
        arenaLabel.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        FrameLayout.LayoutParams labelParams = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, dp(26), Gravity.TOP | Gravity.LEFT);
        labelParams.setMargins(dp(14), dp(10), 0, 0);
        arenaFrame.addView(arenaLabel, labelParams);

        LinearLayout.LayoutParams arenaParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        arenaParams.topMargin = dp(2);
        arenaParams.bottomMargin = dp(10);
        root.addView(arenaFrame, arenaParams);

        LinearLayout infoRow = new LinearLayout(this);
        infoRow.setOrientation(LinearLayout.HORIZONTAL);
        infoRow.setGravity(Gravity.CENTER_VERTICAL);
        viewerCountText = makeStat("0 VIEWERS");
        infoRow.addView(viewerCountText, new LinearLayout.LayoutParams(0, dp(28), 1f));
        TextView version = new TextView(this);
        version.setText("TIK.IO 5.0 PREVIEW");
        version.setTextColor(Color.rgb(118, 123, 134));
        version.setTextSize(9);
        version.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        infoRow.addView(version);
        root.addView(infoRow);

        eventText = new TextView(this);
        eventText.setText("Conecte uma LIVE para receber comentários e presentes.");
        eventText.setTextColor(Color.rgb(188, 192, 201));
        eventText.setTextSize(12);
        eventText.setMaxLines(2);
        eventText.setGravity(Gravity.CENTER_VERTICAL);
        root.addView(eventText, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(38)));

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setGravity(Gravity.CENTER);
        connectButton = makeButton("CONECTAR LIVE", true);
        disconnectButton = makeButton("DESCONECTAR", false);
        buttons.addView(connectButton, new LinearLayout.LayoutParams(0, dp(50), 1f));
        LinearLayout.LayoutParams disconnectParams = new LinearLayout.LayoutParams(0, dp(50), 1f);
        disconnectParams.leftMargin = dp(8);
        buttons.addView(disconnectButton, disconnectParams);
        root.addView(buttons);

        connectButton.setOnClickListener(view -> showConnectDialog());
        disconnectButton.setEnabled(false);
        disconnectButton.setAlpha(0.42f);
        disconnectButton.setOnClickListener(view -> {
            eventText.setText("Encerrando conexão...");
            backend.disconnectLive();
        });

        setContentView(root);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            view.setPadding(dp(16) + insets.getSystemWindowInsetLeft(),
                    dp(12) + insets.getSystemWindowInsetTop(),
                    dp(16) + insets.getSystemWindowInsetRight(),
                    dp(12) + insets.getSystemWindowInsetBottom());
            return insets;
        });
    }

    private void createBackend() {
        backend = new BackendClient(new BackendClient.Listener() {
            @Override
            public void onConnected(String username) {
                mainHandler.post(() -> {
                    connected = true;
                    updateConnectionButtons();
                    statusText.setText("●  CONECTANDO  @" + username);
                    statusText.setTextColor(Color.rgb(238, 205, 92));
                    eventText.setText("LIVE localizada. Abrindo canal de eventos...");
                });
            }

            @Override
            public void onDisconnected() {
                mainHandler.post(() -> {
                    connected = false;
                    updateConnectionButtons();
                    statusText.setText("●  OFFLINE");
                    statusText.setTextColor(Color.rgb(205, 208, 215));
                    eventText.setText("Desconectado do servidor.");
                });
            }

            @Override
            public void onStatus(String status, String username, int viewers, String message) {
                mainHandler.post(() -> {
                    viewerCountText.setText(viewers + " VIEWERS");
                    if ("connected".equals(status)) {
                        connected = true;
                        statusText.setText("●  LIVE  @" + username);
                        statusText.setTextColor(Color.rgb(105, 220, 157));
                        eventText.setText("Arena sincronizada. Recebendo eventos da transmissão.");
                    } else if ("connecting".equals(status)) {
                        statusText.setText("●  CONECTANDO");
                        statusText.setTextColor(Color.rgb(238, 205, 92));
                        if (!message.isEmpty()) eventText.setText(message);
                    } else if ("error".equals(status)) {
                        statusText.setText("●  ERRO NA LIVE");
                        statusText.setTextColor(Color.rgb(255, 110, 110));
                        if (!message.isEmpty()) eventText.setText(message);
                    } else if ("idle".equals(status) || "disconnected".equals(status)) {
                        connected = false;
                        statusText.setText("●  OFFLINE");
                        statusText.setTextColor(Color.rgb(205, 208, 215));
                        if (!message.isEmpty()) eventText.setText(message);
                    }
                    updateConnectionButtons();
                });
            }

            @Override
            public void onAudience(int viewers) {
                mainHandler.post(() -> viewerCountText.setText(viewers + " VIEWERS"));
            }

            @Override
            public void onEvent(JSONObject event) {
                renderer.acceptEvent(event);
                mainHandler.post(() -> {
                    playerCountText.setText(renderer.getPlayerCount() + " PLAYERS");
                    String username = event.optString("username", "Espectador");
                    String type = event.optString("type", "");
                    if ("gift".equals(type)) {
                        eventText.setText("PRESENTE  •  " + username + " enviou " +
                                event.optString("gift", "um presente"));
                    } else {
                        eventText.setText("CHAT  •  " + username + " entrou na arena");
                    }
                });
            }

            @Override
            public void onError(String message) {
                mainHandler.post(() -> {
                    statusText.setText("●  CONEXÃO");
                    statusText.setTextColor(Color.rgb(255, 130, 110));
                    eventText.setText(message);
                    updateConnectionButtons();
                });
            }
        });
    }

    private void showConnectDialog() {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setTextColor(Color.WHITE);
        input.setHintTextColor(Color.GRAY);
        input.setHint("@usuario do TikTok");
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setPadding(dp(12), dp(12), dp(12), dp(12));
        input.setBackground(roundRect(Color.rgb(35, 38, 46), dp(10)));

        new AlertDialog.Builder(this)
                .setTitle("Conectar TikTok LIVE")
                .setMessage("Digite o @usuário que está transmitindo ao vivo.")
                .setView(input)
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("CONECTAR", (dialog, which) -> {
                    String identifier = input.getText().toString().trim();
                    statusText.setText("●  SOLICITANDO");
                    eventText.setText("Entrando na LIVE...");
                    backend.connectLive(identifier);
                })
                .show();
    }

    private void updateConnectionButtons() {
        connectButton.setEnabled(!connected);
        connectButton.setAlpha(connected ? 0.45f : 1f);
        disconnectButton.setEnabled(connected);
        disconnectButton.setAlpha(connected ? 1f : 0.42f);
    }

    private TextView makeStat(String text) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextColor(Color.rgb(235, 237, 241));
        view.setTextSize(10);
        view.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    private Button makeButton(String text, boolean primary) {
        Button button = new Button(this);
        button.setText(text);
        button.setTextSize(11);
        button.setAllCaps(false);
        button.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        button.setTextColor(primary ? Color.rgb(8, 9, 12) : Color.WHITE);
        button.setBackground(roundRect(
                primary ? Color.rgb(238, 240, 244) : Color.rgb(34, 36, 43), dp(12)));
        return button;
    }

    private GradientDrawable roundRect(int color, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(radius);
        return drawable;
    }

    private void addSpace(LinearLayout parent, int height) {
        View spacer = new View(this);
        parent.addView(spacer, new LinearLayout.LayoutParams(1, dp(height)));
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (glView != null) glView.onResume();
    }

    @Override
    protected void onPause() {
        if (glView != null) glView.onPause();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (isFinishing() && backend != null) backend.release();
        super.onDestroy();
    }
}
