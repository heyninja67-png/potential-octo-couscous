package com.tikio.livearena;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaPlayer;
import android.view.Surface;
import android.graphics.SurfaceTexture;
import android.view.TextureView;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;
import android.opengl.GLSurfaceView;

import org.json.JSONObject;

import java.io.InputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final int INK = Color.rgb(23, 37, 52);
    private static final int MUTED = Color.rgb(111, 126, 143);
    private static final int CYAN = Color.rgb(20, 158, 209);
    private static final int BORDER = Color.rgb(220, 229, 236);
    private static final String BACKEND = BuildConfig.TIKIO_BACKEND_URL;
    private static final String DEFAULT_FISH_VOICE = "f3282a1dd177420b852d24169e398d31";

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService imageExecutor = Executors.newFixedThreadPool(3);
    private final Map<String, Bitmap> avatarCache = new HashMap<>();
    private final Set<String> avatarLoading = new HashSet<>();
    private final Map<String, PlayerOverlay> playerOverlays = new HashMap<>();
    private final ArrayList<String> activityFeed = new ArrayList<>();

    private GLSurfaceView glView;
    private TextureView eventVideoView;
    private MediaPlayer eventVideoPlayer;
    private Surface eventVideoSurface;
    private String desiredEventVideo = "";
    private boolean eventVideoPreparing;
    private FrameLayout root;
    private FrameLayout overlayLayer;
    private ArenaRenderer renderer;
    private BackendClient backend;
    private LinearLayout topHud;
    private LinearLayout statsRow;
    private LinearLayout controlRowOne;
    private LinearLayout controlRowTwo;
    private LinearLayout kingCard;
    private LinearLayout drawerPanel;
    private LinearLayout drawerContent;
    private LinearLayout cleanHud;
    private TextView liveBadge;
    private TextView playersStat;
    private TextView leaderStat;
    private TextView killsStat;
    private TextView foodStat;
    private TextView powerStat;
    private TextView kingName;
    private TextView kingMeta;
    private TextView kingScore;
    private TextView worldTitle;
    private TextView worldHint;
    private TextView viewerStat;
    private TextView cleanBoard;
    private TextView feedEmpty;
    private Button pauseButton;
    private Button cameraButton;
    private Button directorButton;
    private Button musicButton;
    private Button drawerButton;
    private TextView statusLine;
    private TextView voiceStatus;
    private MiniMapView miniMap;

    private boolean liveConnected;
    private boolean liveConnecting;
    private boolean uiHidden;
    private boolean drawerOpen;
    private boolean feedTab;
    private boolean musicEnabled;
    private boolean narratorEnabled;
    private float musicVolume = 0.35f;
    private float effectsVolume = 0.70f;
    private String currentMusicAsset = "";
    private String lastWorldEvent = "";
    private String currentUsername = "";
    private MediaPlayer musicPlayer;
    private MediaPlayer narrationPlayer;
    private final ArrayDeque<String> narrationQueue = new ArrayDeque<>();
    private boolean speechGenerating;
    private String fishVoiceId = DEFAULT_FISH_VOICE;

    private final Runnable hudTicker = new Runnable() {
        @Override public void run() {
            updateHud();
            updatePlayerOverlays();
            updateWorldBadge();
            mainHandler.postDelayed(this, 220);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(Color.rgb(248, 250, 252));
        getWindow().setNavigationBarColor(Color.rgb(248, 250, 252));
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        renderer = new ArenaRenderer();
        buildInterface();
        createBackend();
        addFeed("ℹ️", "Arena pronta", "Conecte uma transmissão ou abra a demonstração");
        mainHandler.post(hudTicker);
    }

    private void buildInterface() {
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.rgb(248, 250, 252));

        glView = new GLSurfaceView(this);
        glView.setEGLContextClientVersion(2);
        glView.setPreserveEGLContextOnPause(true);
        glView.setRenderer(renderer);
        glView.setRenderMode(GLSurfaceView.RENDERMODE_CONTINUOUSLY);
        root.addView(glView, new FrameLayout.LayoutParams(-1, -1));

        eventVideoView = new TextureView(this);
        eventVideoView.setOpaque(false);
        eventVideoView.setAlpha(0.24f);
        eventVideoView.setVisibility(View.GONE);
        eventVideoView.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override public void onSurfaceTextureAvailable(SurfaceTexture surfaceTexture, int width, int height) {
                eventVideoSurface = new Surface(surfaceTexture);
                startWantedEventVideo();
            }
            @Override public void onSurfaceTextureSizeChanged(SurfaceTexture surfaceTexture, int width, int height) { }
            @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture surfaceTexture) {
                stopEventVideo();
                if (eventVideoSurface != null) {
                    eventVideoSurface.release();
                    eventVideoSurface = null;
                }
                return true;
            }
            @Override public void onSurfaceTextureUpdated(SurfaceTexture surfaceTexture) { }
        });
        root.addView(eventVideoView, new FrameLayout.LayoutParams(-1, -1));

        overlayLayer = new FrameLayout(this);
        overlayLayer.setClickable(false);
        overlayLayer.setFocusable(false);
        root.addView(overlayLayer, new FrameLayout.LayoutParams(-1, -1));

        buildTopHud();
        buildWorldBadge();
        buildMiniMap();
        buildKingCard();
        buildDrawer();
        buildCleanHud();

        setContentView(root);
    }

    private void buildTopHud() {
        topHud = new LinearLayout(this);
        topHud.setOrientation(LinearLayout.VERTICAL);
        topHud.setPadding(dp(7), dp(6), dp(7), dp(4));
        topHud.setBackground(panelBackground(Color.rgb(255, 255, 255), dp(14)));
        topHud.setElevation(dp(4));

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setOrientation(LinearLayout.HORIZONTAL);

        ImageView mark = new ImageView(this);
        mark.setScaleType(ImageView.ScaleType.FIT_CENTER);
        mark.setPadding(dp(4), dp(4), dp(4), dp(4));
        mark.setBackground(panelBackground(CYAN, dp(50)));
        header.addView(mark, new LinearLayout.LayoutParams(dp(31), dp(31)));
        loadAvatar(BACKEND + "/assets/tiktok-logo.png", mark);

        TextView brand = new TextView(this);
        brand.setText("Tik.io");
        brand.setTextColor(INK);
        brand.setTextSize(19);
        brand.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams brandParams = new LinearLayout.LayoutParams(0, dp(36), 1f);
        brandParams.leftMargin = dp(8);
        header.addView(brand, brandParams);

        liveBadge = new TextView(this);
        liveBadge.setText("●  AGUARDANDO LIVE");
        liveBadge.setTextColor(Color.rgb(163, 39, 78));
        liveBadge.setTextSize(9);
        liveBadge.setTypeface(Typeface.DEFAULT_BOLD);
        liveBadge.setPadding(dp(9), dp(7), dp(9), dp(7));
        liveBadge.setBackground(panelBackground(Color.rgb(255, 241, 245), dp(40)));
        header.addView(liveBadge);
        topHud.addView(header, new LinearLayout.LayoutParams(-1, dp(38)));

        HorizontalScrollView statsScroll = new HorizontalScrollView(this);
        statsScroll.setHorizontalScrollBarEnabled(false);
        statsRow = new LinearLayout(this);
        statsRow.setOrientation(LinearLayout.HORIZONTAL);
        statsRow.setPadding(0, dp(5), 0, dp(3));
        playersStat = addStat("JOGADORES", "0");
        leaderStat = addStat("LÍDER", "—");
        killsStat = addStat("ELIMINAÇÕES", "0");
        foodStat = addStat("COMIDA", "420");
        powerStat = addStat("POWER-UPS", "0");
        statsScroll.addView(statsRow);
        topHud.addView(statsScroll, new LinearLayout.LayoutParams(-1, dp(48)));

        controlRowOne = new LinearLayout(this);
        controlRowOne.setGravity(Gravity.CENTER_VERTICAL);
        controlRowTwo = new LinearLayout(this);
        controlRowTwo.setGravity(Gravity.CENTER_VERTICAL);
        HorizontalScrollView controlsOne = new HorizontalScrollView(this);
        controlsOne.setHorizontalScrollBarEnabled(false);
        controlsOne.addView(controlRowOne);
        HorizontalScrollView controlsTwo = new HorizontalScrollView(this);
        controlsTwo.setHorizontalScrollBarEnabled(false);
        controlsTwo.addView(controlRowTwo);

        addAction(controlRowOne, "CONECTAR LIVE", true, this::showConnectDialog);
        addAction(controlRowOne, "DEMO", false, this::startDemo);
        pauseButton = addAction(controlRowOne, "PAUSAR", false, this::togglePause);
        cameraButton = addAction(controlRowOne, "SEGUIR LÍDER", false, this::toggleCamera);
        directorButton = addAction(controlRowOne, "DIRETOR ON", true, this::toggleDirector);

        addAction(controlRowTwo, "OCULTAR UI", false, () -> setUiHidden(true));
        drawerButton = addAction(controlRowTwo, "PLACAR", false, this::toggleDrawer);
        addAction(controlRowTwo, "TESTE", false, this::showSimulationDialog);
        musicButton = addAction(controlRowTwo, "MÚSICA: OFF", false, this::toggleMusic);
        addAction(controlRowTwo, "ÁUDIO / VOZ", false, this::showAudioDialog);
        addAction(controlRowTwo, "DESCONECTAR", false, this::disconnectLive);

        topHud.addView(controlsOne, new LinearLayout.LayoutParams(-1, dp(35)));
        topHud.addView(controlsTwo, new LinearLayout.LayoutParams(-1, dp(35)));

        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        params.setMargins(dp(7), dp(5), dp(7), 0);
        root.addView(topHud, params);
    }

    private TextView addStat(String title, String value) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(8), dp(4), dp(8), dp(4));
        card.setBackground(panelBackground(Color.rgb(255, 255, 255), dp(10)));
        card.setElevation(dp(1));
        TextView small = new TextView(this);
        small.setText(title);
        small.setTextColor(MUTED);
        small.setTextSize(7);
        small.setTypeface(Typeface.DEFAULT_BOLD);
        TextView large = new TextView(this);
        large.setText(value);
        large.setTextColor(INK);
        large.setTextSize(12);
        large.setTypeface(Typeface.DEFAULT_BOLD);
        card.addView(small);
        card.addView(large);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(dp(82), dp(41));
        p.rightMargin = dp(5);
        statsRow.addView(card, p);
        return large;
    }

    private Button addAction(LinearLayout row, String title, boolean primary, Runnable action) {
        Button button = new Button(this);
        button.setText(title);
        button.setTextSize(8);
        button.setAllCaps(false);
        button.setMinHeight(0);
        button.setMinimumHeight(0);
        button.setPadding(dp(9), 0, dp(9), 0);
        button.setTypeface(Typeface.DEFAULT_BOLD);
        button.setTextColor(primary ? Color.WHITE : Color.rgb(45, 61, 78));
        button.setBackground(panelBackground(primary ? CYAN : Color.WHITE, dp(9)));
        button.setElevation(dp(1));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, dp(29));
        p.rightMargin = dp(4);
        row.addView(button, p);
        button.setOnClickListener(v -> action.run());
        return button;
    }

    private void buildWorldBadge() {
        LinearLayout badge = new LinearLayout(this);
        badge.setOrientation(LinearLayout.VERTICAL);
        badge.setPadding(dp(10), dp(7), dp(10), dp(7));
        badge.setBackground(panelBackground(Color.rgb(255, 255, 255), dp(11)));
        badge.setElevation(dp(3));
        worldTitle = new TextView(this);
        worldTitle.setText("MUNDO INICIAL");
        worldTitle.setTextColor(INK);
        worldTitle.setTextSize(9);
        worldTitle.setTypeface(Typeface.DEFAULT_BOLD);
        worldHint = new TextView(this);
        worldHint.setText("Evento da Praia em 05:00");
        worldHint.setTextColor(MUTED);
        worldHint.setTextSize(8);
        badge.addView(worldTitle);
        badge.addView(worldHint);
        viewerStat = smallLabel("0 ASSISTINDO");
        viewerStat.setTextColor(CYAN);
        badge.addView(viewerStat);
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.LEFT);
        p.setMargins(dp(8), 0, 0, dp(98));
        root.addView(badge, p);
    }

    private void buildMiniMap() {
        miniMap = new MiniMapView();
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(dp(112), dp(74), Gravity.BOTTOM | Gravity.RIGHT);
        p.setMargins(0, 0, dp(8), dp(99));
        root.addView(miniMap, p);
    }

    private void buildKingCard() {
        kingCard = new LinearLayout(this);
        kingCard.setOrientation(LinearLayout.HORIZONTAL);
        kingCard.setGravity(Gravity.CENTER_VERTICAL);
        kingCard.setPadding(dp(10), dp(7), dp(12), dp(7));
        kingCard.setBackground(panelBackground(Color.rgb(255, 255, 255), dp(13)));
        kingCard.setElevation(dp(5));

        TextView crown = new TextView(this);
        crown.setText("♛");
        crown.setTextColor(Color.rgb(190, 139, 28));
        crown.setTextSize(23);
        kingCard.addView(crown, new LinearLayout.LayoutParams(dp(30), dp(38)));

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        kingName = new TextView(this);
        kingName.setText("Aguardando espectadores...");
        kingName.setTextColor(INK);
        kingName.setTextSize(11);
        kingName.setTypeface(Typeface.DEFAULT_BOLD);
        kingMeta = new TextView(this);
        kingMeta.setText("Comente na live para entrar na arena");
        kingMeta.setTextColor(MUTED);
        kingMeta.setTextSize(8);
        info.addView(kingName);
        info.addView(kingMeta);
        kingCard.addView(info, new LinearLayout.LayoutParams(0, -2, 1f));

        LinearLayout score = new LinearLayout(this);
        score.setOrientation(LinearLayout.VERTICAL);
        score.setGravity(Gravity.RIGHT | Gravity.CENTER_VERTICAL);
        kingScore = new TextView(this);
        kingScore.setText("—");
        kingScore.setTextColor(Color.rgb(155, 116, 27));
        kingScore.setTextSize(14);
        kingScore.setTypeface(Typeface.DEFAULT_BOLD);
        TextView pts = smallLabel("PONTOS");
        score.addView(kingScore);
        score.addView(pts);
        kingCard.addView(score);

        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(Math.min(getResources().getDisplayMetrics().widthPixels - dp(18), dp(390)), dp(58), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        p.bottomMargin = dp(8);
        root.addView(kingCard, p);
    }

    private void buildDrawer() {
        drawerPanel = new LinearLayout(this);
        drawerPanel.setOrientation(LinearLayout.VERTICAL);
        drawerPanel.setPadding(dp(10), dp(10), dp(10), dp(8));
        drawerPanel.setBackground(panelBackground(Color.rgb(255, 255, 255), dp(15)));
        drawerPanel.setElevation(dp(10));
        drawerPanel.setVisibility(View.GONE);

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = smallLabel("PLACAR DA LIVE");
        title.setTextColor(INK);
        title.setTextSize(10);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(title, new LinearLayout.LayoutParams(0, dp(30), 1f));
        TextView close = new TextView(this);
        close.setText("×");
        close.setTextSize(22);
        close.setTextColor(MUTED);
        close.setGravity(Gravity.CENTER);
        header.addView(close, new LinearLayout.LayoutParams(dp(30), dp(30)));
        close.setOnClickListener(v -> toggleDrawer());
        drawerPanel.addView(header);

        LinearLayout tabs = new LinearLayout(this);
        Button ranking = smallTab("RANKING", true);
        Button activity = smallTab("ATIVIDADE", false);
        tabs.addView(ranking, new LinearLayout.LayoutParams(0, dp(32), 1f));
        tabs.addView(activity, new LinearLayout.LayoutParams(0, dp(32), 1f));
        drawerPanel.addView(tabs);
        ranking.setOnClickListener(v -> { feedTab = false; ranking.setBackground(panelBackground(Color.rgb(228, 245, 251), dp(8))); activity.setBackground(panelBackground(Color.rgb(241, 245, 248), dp(8))); renderDrawer(); });
        activity.setOnClickListener(v -> { feedTab = true; activity.setBackground(panelBackground(Color.rgb(228, 245, 251), dp(8))); ranking.setBackground(panelBackground(Color.rgb(241, 245, 248), dp(8))); renderDrawer(); });

        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        drawerContent = new LinearLayout(this);
        drawerContent.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(drawerContent);
        drawerPanel.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(dp(248), dp(420), Gravity.RIGHT | Gravity.TOP);
        p.setMargins(0, dp(165), dp(8), 0);
        root.addView(drawerPanel, p);
    }

    private Button smallTab(String text, boolean selected) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(8);
        b.setAllCaps(false);
        b.setPadding(0, 0, 0, 0);
        b.setTextColor(selected ? Color.rgb(8, 126, 168) : MUTED);
        b.setBackground(panelBackground(selected ? Color.rgb(228, 245, 251) : Color.rgb(241, 245, 248), dp(8)));
        return b;
    }

    private void buildCleanHud() {
        cleanHud = new LinearLayout(this);
        cleanHud.setOrientation(LinearLayout.VERTICAL);
        cleanHud.setPadding(dp(10), dp(10), dp(10), dp(10));
        cleanHud.setBackground(panelBackground(Color.argb(230, 255, 255, 255), dp(14)));
        cleanHud.setElevation(dp(6));
        cleanHud.setVisibility(View.GONE);

        TextView participate = new TextView(this);
        participate.setText("●  PARA PARTICIPAR, BASTA COMENTAR E VOCÊ ESTARÁ NO JOGO!\n     Entre na live, comente e sua célula aparecerá na arena");
        participate.setTextColor(Color.rgb(22, 77, 104));
        participate.setTextSize(9);
        participate.setTypeface(Typeface.DEFAULT_BOLD);
        cleanHud.addView(participate);
        cleanBoard = new TextView(this);
        cleanBoard.setText("TOP DA LIVE\nAguardando comentários...");
        cleanBoard.setTextColor(INK);
        cleanBoard.setTextSize(8);
        cleanBoard.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams board = new LinearLayout.LayoutParams(dp(178), -2);
        board.topMargin = dp(8);
        board.gravity = Gravity.RIGHT;
        cleanHud.addView(cleanBoard, board);

        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        p.setMargins(dp(7), dp(7), dp(7), 0);
        root.addView(cleanHud, p);

        TextView reveal = new TextView(this);
        reveal.setText("UI");
        reveal.setTextColor(Color.WHITE);
        reveal.setTextSize(9);
        reveal.setTypeface(Typeface.DEFAULT_BOLD);
        reveal.setGravity(Gravity.CENTER);
        reveal.setBackground(panelBackground(CYAN, dp(30)));
        reveal.setVisibility(View.GONE);
        reveal.setOnClickListener(v -> setUiHidden(false));
        FrameLayout.LayoutParams rp = new FrameLayout.LayoutParams(dp(38), dp(38), Gravity.TOP | Gravity.RIGHT);
        rp.setMargins(0, dp(8), dp(8), 0);
        root.addView(reveal, rp);
        reveal.setTag("reveal");
    }

    private void createBackend() {
        backend = new BackendClient(new BackendClient.Listener() {
            @Override public void onConnected(String username) {
                mainHandler.post(() -> {
                    liveConnecting = true;
                    currentUsername = username;
                    updateLiveBadge("CONECTANDO · @" + username, Color.rgb(142, 101, 18));
                    Toast.makeText(MainActivity.this, "LIVE localizada. Conectando...", Toast.LENGTH_SHORT).show();
                });
            }
            @Override public void onDisconnected() {
                mainHandler.post(() -> {
                    liveConnected = false;
                    liveConnecting = false;
                    currentUsername = "";
                    synchronized (narrationQueue) { narrationQueue.clear(); }
                    stopNarration();
                    updateLiveBadge("●  AGUARDANDO LIVE", Color.rgb(163, 39, 78));
                    Toast.makeText(MainActivity.this, "Transmissão desconectada.", Toast.LENGTH_SHORT).show();
                });
            }
            @Override public void onStatus(String status, String username, int viewers, String message) {
                mainHandler.post(() -> {
                    if ("connected".equals(status)) {
                        liveConnected = true;
                        liveConnecting = false;
                        currentUsername = username;
                        renderer.startMatch(false);
                        updateLiveBadge("●  LIVE · @" + username, Color.rgb(22, 130, 91));
                        if (!TextUtils.isEmpty(message)) statusLine.setText(message);
                    } else if ("connecting".equals(status)) {
                        liveConnecting = true;
                        updateLiveBadge("●  CONECTANDO", Color.rgb(164, 122, 22));
                    } else if ("error".equals(status)) {
                        liveConnected = false;
                        liveConnecting = false;
                        updateLiveBadge("●  ERRO NA LIVE", Color.rgb(190, 48, 66));
                        if (!TextUtils.isEmpty(message)) Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
                    } else if ("idle".equals(status) || "disconnected".equals(status)) {
                        liveConnected = false;
                        liveConnecting = false;
                        updateLiveBadge("●  AGUARDANDO LIVE", Color.rgb(163, 39, 78));
                    }
                    updateHud();
                });
            }
            @Override public void onAudience(int viewers) {
                mainHandler.post(() -> viewerStat.setText(viewers + " ASSISTINDO"));
            }
            @Override public void onEvent(JSONObject event) {
                int playersBefore = renderer.getPlayerCount();
                renderer.acceptEvent(event);
                int playersAfter = renderer.getPlayerCount();
                mainHandler.post(() -> {
                    String type = event.optString("type", "");
                    String name = event.optString("username", "Espectador");
                    if ("gift".equals(type)) {
                        String gift = event.optString("gift", event.optString("giftName", "um presente"));
                        addFeed("🎁", name + " enviou " + gift, "Presente recebido");
                        enqueueNarration(name + " enviou " + gift + "!");
                    } else {
                        String comment = event.optString("text", "Comentário recebido");
                        addFeed("💬", name + " comentou", comment);
                        if (playersAfter > playersBefore) enqueueNarration(name + " entrou na arena!");
                    }
                    updateHud();
                });
            }
            @Override public void onError(String message) {
                mainHandler.post(() -> {
                    liveConnecting = false;
                    updateLiveBadge("●  FALHA NA CONEXÃO", Color.rgb(190, 48, 66));
                    Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    private void showConnectDialog() {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setTextColor(INK);
        input.setHintTextColor(MUTED);
        input.setHint("@usuario do TikTok");
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setPadding(dp(12), dp(10), dp(12), dp(10));
        input.setBackground(panelBackground(Color.rgb(250, 252, 253), dp(10)));

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(4), dp(4), dp(4), dp(2));
        TextView explanation = new TextView(this);
        explanation.setText("Conecte pelo nick de quem está AO VIVO. Cada espectador entra na arena ao comentar. Não informe senha, cookie ou código do TikTok.");
        explanation.setTextColor(MUTED);
        explanation.setTextSize(11);
        explanation.setPadding(0, 0, 0, dp(12));
        content.addView(explanation);
        content.addView(input);
        statusLine = new TextView(this);
        statusLine.setText("Backend Tik.io: " + BACKEND);
        statusLine.setTextColor(MUTED);
        statusLine.setTextSize(9);
        statusLine.setPadding(0, dp(10), 0, 0);
        content.addView(statusLine);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Conectar TikTok LIVE")
                .setView(content)
                .setNegativeButton("Voltar", null)
                .setPositiveButton("Conectar transmissão", null)
                .setNeutralButton("Desconectar", (d, which) -> disconnectLive())
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String identifier = input.getText().toString().trim();
            if (identifier.isEmpty()) { input.setError("Digite o @usuário"); return; }
            statusLine.setText("Preparando a conexão segura...");
            liveConnecting = true;
            updateLiveBadge("●  CONECTANDO", Color.rgb(164, 122, 22));
            backend.connectLive(identifier);
            dialog.dismiss();
        }));
        dialog.show();
    }

    private void startDemo() {
        if (liveConnected || liveConnecting) {
            Toast.makeText(this, "A demonstração fica indisponível durante uma LIVE real.", Toast.LENGTH_SHORT).show();
            return;
        }
        renderer.startMatch(true);
        addFeed("🧪", "Modo demonstração iniciado", "Jogadores fictícios");
        Toast.makeText(this, "Demonstração offline iniciada.", Toast.LENGTH_SHORT).show();
    }

    private void togglePause() {
        boolean next = !renderer.isPaused();
        renderer.setPaused(next);
        pauseButton.setText(next ? "CONTINUAR" : "PAUSAR");
        pauseButton.setBackground(panelBackground(next ? Color.rgb(228, 245, 251) : Color.WHITE, dp(9)));
    }

    private void toggleCamera() {
        renderer.toggleCamera();
        updateCameraButtons();
    }

    private void toggleDirector() {
        renderer.toggleDirector();
        updateCameraButtons();
    }

    private void updateCameraButtons() {
        cameraButton.setText(renderer.isFollowingLeader() ? "VISÃO GERAL" : "SEGUIR LÍDER");
        directorButton.setText(renderer.isDirectorEnabled() ? "DIRETOR ON" : "DIRETOR OFF");
        directorButton.setBackground(panelBackground(renderer.isDirectorEnabled() ? CYAN : Color.WHITE, dp(9)));
        directorButton.setTextColor(renderer.isDirectorEnabled() ? Color.WHITE : INK);
    }

    private void toggleDrawer() {
        drawerOpen = !drawerOpen;
        drawerPanel.setVisibility(drawerOpen ? View.VISIBLE : View.GONE);
        drawerButton.setBackground(panelBackground(drawerOpen ? Color.rgb(228, 245, 251) : Color.WHITE, dp(9)));
        renderDrawer();
    }

    private void showSimulationDialog() {
        if (liveConnected || liveConnecting) {
            Toast.makeText(this, "A simulação fica bloqueada durante uma LIVE real.", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] options = {"COMENTÁRIO", "ROSE", "HEART ME", "GALAXY", "ADICIONAR BOT", "LIMPAR ARENA"};
        new AlertDialog.Builder(this).setTitle("MODO DE TESTE")
                .setItems(options, (dialog, which) -> {
                    switch (which) {
                        case 0: renderer.simulate("comment"); addFeed("💬", "viewer_mars comentou", "Comando de movimento"); break;
                        case 1: renderer.simulate("rose"); addFeed("🌹", "viewer_mars enviou Rose", "Crescimento +8"); break;
                        case 2: renderer.simulate("heart"); addFeed("💗", "viewer_mars enviou Heart Me", "Crescimento +22"); break;
                        case 3: renderer.simulate("galaxy"); addFeed("🌌", "viewer_mars enviou Galaxy", "Crescimento +55 e turbo"); break;
                        case 4: renderer.spawnBot(); addFeed("🤖", "Bot de teste entrou na arena", "Demonstração"); break;
                        case 5: renderer.clearDemo(); addFeed("🧹", "Arena limpa", "Bots e jogadores fictícios removidos"); break;
                    }
                    updateHud();
                }).show();
    }

    private void showAudioDialog() {
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(5), dp(4), dp(5), dp(4));

        TextView intro = new TextView(this);
        intro.setText("TRILHAS DO TIK.IO");
        intro.setTextColor(INK);
        intro.setTextSize(10);
        intro.setTypeface(Typeface.DEFAULT_BOLD);
        content.addView(intro);

        Spinner track = new Spinner(this);
        String[] tracks = {"Áudio TikTok 1 · 30 segundos", "Áudio TikTok 2 · 60 segundos"};
        track.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, tracks));
        content.addView(track);

        TextView musicVolumeLabel = new TextView(this);
        musicVolumeLabel.setText("Volume da música: " + Math.round(musicVolume * 100) + "%");
        musicVolumeLabel.setTextColor(MUTED);
        content.addView(musicVolumeLabel);
        SeekBar volume = new SeekBar(this);
        volume.setMax(100);
        volume.setProgress(Math.round(musicVolume * 100));
        content.addView(volume);

        TextView effectsLabel = new TextView(this);
        effectsLabel.setText("Volume dos efeitos e narrador: " + Math.round(effectsVolume * 100) + "%");
        effectsLabel.setTextColor(MUTED);
        content.addView(effectsLabel);
        SeekBar effects = new SeekBar(this);
        effects.setMax(100);
        effects.setProgress(Math.round(effectsVolume * 100));
        content.addView(effects);

        TextView voiceTitle = new TextView(this);
        voiceTitle.setText("NARRADOR FISH AUDIO · PORTUGUÊS BRASILEIRO");
        voiceTitle.setTextColor(INK);
        voiceTitle.setTextSize(10);
        voiceTitle.setTypeface(Typeface.DEFAULT_BOLD);
        voiceTitle.setPadding(0, dp(12), 0, dp(4));
        content.addView(voiceTitle);

        EditText voiceInput = new EditText(this);
        voiceInput.setSingleLine(true);
        voiceInput.setText(fishVoiceId);
        voiceInput.setHint("Voice ID do Fish Audio");
        voiceInput.setTextColor(INK);
        voiceInput.setTextSize(10);
        voiceInput.setInputType(InputType.TYPE_CLASS_TEXT);
        content.addView(voiceInput);

        CheckBox narratorToggle = new CheckBox(this);
        narratorToggle.setText("Narrar entradas e presentes recebidos na LIVE");
        narratorToggle.setTextColor(INK);
        narratorToggle.setTextSize(10);
        narratorToggle.setChecked(narratorEnabled);
        content.addView(narratorToggle);

        voiceStatus = new TextView(this);
        voiceStatus.setText("A chave Fish Audio fica protegida no servidor. Conecte uma LIVE para testar a voz.");
        voiceStatus.setTextColor(MUTED);
        voiceStatus.setTextSize(9);
        voiceStatus.setPadding(0, dp(5), 0, dp(6));
        content.addView(voiceStatus);

        LinearLayout voiceButtons = new LinearLayout(this);
        voiceButtons.setOrientation(LinearLayout.HORIZONTAL);
        Button saveVoice = makeDialogButton("SALVAR VOZ");
        Button testVoice = makeDialogButton("TESTAR NARRADOR");
        voiceButtons.addView(saveVoice, new LinearLayout.LayoutParams(0, dp(40), 1f));
        LinearLayout.LayoutParams testParams = new LinearLayout.LayoutParams(0, dp(40), 1f);
        testParams.leftMargin = dp(6);
        voiceButtons.addView(testVoice, testParams);
        content.addView(voiceButtons);

        saveVoice.setOnClickListener(v -> {
            String entered = voiceInput.getText().toString().trim();
            if (!entered.matches("[A-Za-z0-9_-]{20,80}")) {
                voiceInput.setError("Voice ID inválido");
                return;
            }
            fishVoiceId = entered;
            voiceStatus.setText("Voice ID salvo nesta sessão do aplicativo.");
        });
        testVoice.setOnClickListener(v -> {
            String entered = voiceInput.getText().toString().trim();
            if (!entered.matches("[A-Za-z0-9_-]{20,80}")) {
                voiceInput.setError("Voice ID inválido");
                return;
            }
            fishVoiceId = entered;
            narratorToggle.setChecked(true);
            enqueueNarration("Olá! Este é o narrador do Tik.io.");
            if (!liveConnected) voiceStatus.setText("Conecte uma LIVE pelo aplicativo para autorizar o teste de voz.");
            else voiceStatus.setText("Solicitando áudio ao Fish Audio...");
        });
        narratorToggle.setOnCheckedChangeListener((button, checked) -> {
            narratorEnabled = checked;
            if (!checked) {
                synchronized (narrationQueue) { narrationQueue.clear(); }
                stopNarration();
                voiceStatus.setText("Narrador desativado.");
            } else if (!liveConnected) {
                voiceStatus.setText("Narrador ativado. Conecte sua LIVE para começar.");
            } else {
                voiceStatus.setText("Narrador ativado para entradas e presentes.");
            }
        });

        volume.setOnSeekBarChangeListener(new SimpleSeekListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                musicVolume = progress / 100f;
                if (musicPlayer != null) musicPlayer.setVolume(musicVolume, musicVolume);
                musicVolumeLabel.setText("Volume da música: " + progress + "%");
            }
        });
        effects.setOnSeekBarChangeListener(new SimpleSeekListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                effectsVolume = progress / 100f;
                if (narrationPlayer != null) narrationPlayer.setVolume(effectsVolume, effectsVolume);
                effectsLabel.setText("Volume dos efeitos e narrador: " + progress + "%");
            }
        });
        track.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> parent, View view, int position, long id) {
                String asset = position == 1 ? "tiktok-audio-2.m4a" : "tiktok-audio-1.m4a";
                if (musicEnabled) playMusic(asset);
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) { }
        });

        new AlertDialog.Builder(this).setTitle("Áudio & narração").setView(content)
                .setPositiveButton("FECHAR", null)
                .setNeutralButton(musicEnabled ? "PAUSAR TRILHA" : "TOCAR TRILHA", (d, which) -> toggleMusic())
                .show();
    }

    private Button makeDialogButton(String text) {
        Button button = new Button(this);
        button.setText(text);
        button.setTextSize(9);
        button.setAllCaps(false);
        button.setTextColor(INK);
        button.setBackground(panelBackground(Color.rgb(238, 246, 250), dp(9)));
        return button;
    }

    private void enqueueNarration(String text) {
        if (!narratorEnabled || text == null || text.trim().isEmpty()) return;
        synchronized (narrationQueue) {
            if (narrationQueue.size() >= 10) narrationQueue.removeFirst();
            narrationQueue.addLast(text.trim().substring(0, Math.min(220, text.trim().length())));
        }
        drainNarrationQueue();
    }

    private void drainNarrationQueue() {
        if (!narratorEnabled || !liveConnected || speechGenerating) return;
        if (narrationPlayer != null && narrationPlayer.isPlaying()) return;
        String next;
        synchronized (narrationQueue) {
            next = narrationQueue.pollFirst();
        }
        if (next == null || backend == null) return;
        speechGenerating = true;
        backend.generateSpeech(next, fishVoiceId, new BackendClient.SpeechCallback() {
            @Override public void onAudio(byte[] audio) {
                mainHandler.post(() -> saveAndPlayNarration(audio));
            }
            @Override public void onError(String message) {
                mainHandler.post(() -> {
                    speechGenerating = false;
                    synchronized (narrationQueue) { narrationQueue.clear(); }
                    if (voiceStatus != null) voiceStatus.setText(message);
                });
            }
        });
    }

    private void saveAndPlayNarration(byte[] audio) {
        if (!narratorEnabled || !liveConnected) {
            speechGenerating = false;
            drainNarrationQueue();
            return;
        }
        imageExecutor.execute(() -> {
            File output = new File(getCacheDir(), "tikio-narrator.mp3");
            try (FileOutputStream stream = new FileOutputStream(output)) {
                stream.write(audio);
                mainHandler.post(() -> {
                    speechGenerating = false;
                    try {
                        if (narrationPlayer != null) {
                            narrationPlayer.release();
                            narrationPlayer = null;
                        }
                        narrationPlayer = new MediaPlayer();
                        narrationPlayer.setDataSource(output.getAbsolutePath());
                        narrationPlayer.setVolume(effectsVolume, effectsVolume);
                        narrationPlayer.setOnCompletionListener(player -> {
                            player.release();
                            narrationPlayer = null;
                            drainNarrationQueue();
                        });
                        narrationPlayer.setOnErrorListener((player, what, extra) -> {
                            player.release();
                            narrationPlayer = null;
                            drainNarrationQueue();
                            return true;
                        });
                        narrationPlayer.setOnPreparedListener(MediaPlayer::start);
                        narrationPlayer.prepareAsync();
                        if (voiceStatus != null) voiceStatus.setText("Narrador tocando.");
                    } catch (Exception error) {
                        if (voiceStatus != null) voiceStatus.setText("Não foi possível reproduzir a narração.");
                        if (narrationPlayer != null) {
                            narrationPlayer.release();
                            narrationPlayer = null;
                        }
                        drainNarrationQueue();
                    }
                });
            } catch (Exception error) {
                mainHandler.post(() -> {
                    speechGenerating = false;
                    if (voiceStatus != null) voiceStatus.setText("Não foi possível salvar o áudio recebido.");
                    drainNarrationQueue();
                });
            }
        });
    }

    private void stopNarration() {
        speechGenerating = false;
        if (narrationPlayer != null) {
            try { narrationPlayer.stop(); } catch (Exception ignored) { }
            narrationPlayer.release();
            narrationPlayer = null;
        }
    }

    private void toggleMusic() {
        if (musicEnabled) {
            musicEnabled = false;
            if (musicPlayer != null) { musicPlayer.pause(); musicPlayer.seekTo(0); }
            musicButton.setText("MÚSICA: OFF");
            musicButton.setBackground(panelBackground(Color.WHITE, dp(9)));
        } else {
            musicEnabled = true;
            musicButton.setText("MÚSICA: ON");
            musicButton.setBackground(panelBackground(Color.rgb(228, 245, 251), dp(9)));
            playMusic(resolveMusicAsset());
        }
    }

    private String resolveMusicAsset() {
        String event = renderer.getWorldEventId();
        if ("tacos".equals(event)) return "tacos-audio.m4a";
        if ("childhood".equals(event)) return "event-childhood-games-audio.m4a";
        if ("aura".equals(event)) return "event-aura.m4a";
        if ("space".equals(event)) return "tiktok-audio-2.m4a";
        return "tiktok-audio-1.m4a";
    }

    private void playMusic(String asset) {
        if (!musicEnabled || asset == null || asset.equals(currentMusicAsset)) return;
        currentMusicAsset = asset;
        if (musicPlayer != null) {
            try { musicPlayer.stop(); } catch (Exception ignored) { }
            musicPlayer.release();
            musicPlayer = null;
        }
        try {
            musicPlayer = new MediaPlayer();
            musicPlayer.setDataSource(BACKEND + "/assets/" + asset);
            musicPlayer.setLooping(true);
            musicPlayer.setVolume(musicVolume, musicVolume);
            musicPlayer.setOnPreparedListener(player -> {
                if (musicEnabled) player.start();
            });
            musicPlayer.setOnErrorListener((player, what, extra) -> {
                Toast.makeText(this, "Não foi possível carregar a trilha do Tik.io.", Toast.LENGTH_SHORT).show();
                return true;
            });
            musicPlayer.prepareAsync();
        } catch (Exception error) {
            Toast.makeText(this, "Falha ao iniciar a música.", Toast.LENGTH_SHORT).show();
        }
    }

    private void disconnectLive() {
        if (backend == null) return;
        backend.disconnectLive();
    }

    private void setUiHidden(boolean hidden) {
        uiHidden = hidden;
        topHud.setVisibility(hidden ? View.GONE : View.VISIBLE);
        kingCard.setVisibility(hidden ? View.GONE : View.VISIBLE);
        drawerPanel.setVisibility(View.GONE);
        drawerOpen = false;
        miniMap.setVisibility(hidden ? View.GONE : View.VISIBLE);
        for (int i = 0; i < root.getChildCount(); i++) {
            View child = root.getChildAt(i);
            if (child instanceof TextView && "reveal".equals(child.getTag())) child.setVisibility(hidden ? View.VISIBLE : View.GONE);
        }
        cleanHud.setVisibility(hidden ? View.VISIBLE : View.GONE);
        if (hidden) updateCleanBoard();
    }

    private void updateLiveBadge(String text, int color) {
        liveBadge.setText(text);
        liveBadge.setTextColor(color);
    }

    private String videoForEvent(String event) {
        if ("tacos".equals(event)) return "tacos-background.mp4";
        if ("childhood".equals(event)) return "event-childhood-games.mp4";
        if ("aura".equals(event)) return "event-aura.mp4";
        return "";
    }

    private void syncEventVideo(String event) {
        String wanted = videoForEvent(event);
        if (wanted.equals(desiredEventVideo)) {
            if (!wanted.isEmpty() && eventVideoPlayer == null && !eventVideoPreparing) startWantedEventVideo();
            return;
        }
        desiredEventVideo = wanted;
        stopEventVideo();
        if (eventVideoView != null) {
            eventVideoView.setVisibility(wanted.isEmpty() ? View.GONE : View.VISIBLE);
        }
        if (!wanted.isEmpty()) startWantedEventVideo();
    }

    private void startWantedEventVideo() {
        if (desiredEventVideo.isEmpty() || eventVideoSurface == null || eventVideoPreparing || eventVideoPlayer != null) return;
        eventVideoPreparing = true;
        try {
            MediaPlayer player = new MediaPlayer();
            player.setDataSource(BACKEND + "/assets/" + desiredEventVideo);
            player.setSurface(eventVideoSurface);
            player.setLooping(true);
            player.setVolume(0f, 0f);
            player.setOnPreparedListener(media -> {
                eventVideoPreparing = false;
                if (eventVideoPlayer == media && !desiredEventVideo.isEmpty()) media.start();
            });
            player.setOnErrorListener((media, what, extra) -> {
                eventVideoPreparing = false;
                if (eventVideoPlayer == media) {
                    media.release();
                    eventVideoPlayer = null;
                }
                return true;
            });
            eventVideoPlayer = player;
            player.prepareAsync();
        } catch (Exception error) {
            eventVideoPreparing = false;
            stopEventVideo();
        }
    }

    private void stopEventVideo() {
        eventVideoPreparing = false;
        if (eventVideoPlayer != null) {
            try { eventVideoPlayer.stop(); } catch (Exception ignored) { }
            eventVideoPlayer.release();
            eventVideoPlayer = null;
        }
    }

    private void updateHud() {
        if (renderer == null || playersStat == null) return;
        playersStat.setText(String.valueOf(renderer.getPlayerCount()));
        leaderStat.setText(renderer.getLeaderName());
        killsStat.setText(String.valueOf(renderer.getKills()));
        foodStat.setText(String.valueOf(renderer.getFoodCount()));
        powerStat.setText(String.valueOf(renderer.getPowerupsCollected()));
        kingName.setText(renderer.getLeaderName().equals("—") ? "Aguardando espectadores..." : renderer.getLeaderName());
        kingScore.setText(renderer.getLeaderScore());
        if (renderer.getLeaderName().equals("—")) kingMeta.setText("Comente na live para entrar na arena");
        else kingMeta.setText("Líder atual da partida · massa e pontuação em tempo real");
        miniMap.setPlayers(renderer.getPlayers());
        if (drawerOpen) renderDrawer();
        if (uiHidden) updateCleanBoard();

        String event = renderer.getWorldEventId();
        syncEventVideo(event);
        if (musicEnabled && !event.equals(lastWorldEvent)) {
            lastWorldEvent = event;
            String asset = resolveMusicAsset();
            if (!asset.equals(currentMusicAsset)) playMusic(asset);
        }
    }

    private void updateWorldBadge() {
        if (worldTitle == null) return;
        worldTitle.setText(renderer.getWorldTitle());
        worldHint.setText(renderer.getWorldHint());
    }

    private void updateCleanBoard() {
        List<ArenaRenderer.PlayerInfo> players = renderer.getPlayers();
        StringBuilder text = new StringBuilder("TOP DA LIVE");
        int count = Math.min(7, players.size());
        for (int i = 0; i < count; i++) {
            ArenaRenderer.PlayerInfo p = players.get(i);
            text.append("\n").append(String.format(Locale.ROOT, "%02d", i + 1)).append("  ")
                    .append(p.username).append("   ").append(Math.round(p.score));
        }
        if (count == 0) text.append("\nAguardando comentários...");
        cleanBoard.setText(text.toString());
    }

    private void updatePlayerOverlays() {
        if (overlayLayer == null || renderer == null) return;
        List<ArenaRenderer.PlayerInfo> players = renderer.getPlayers();
        Set<String> visible = new HashSet<>();
        for (int i = 0; i < players.size(); i++) {
            ArenaRenderer.PlayerInfo p = players.get(i);
            if (p.screenX < -70 || p.screenX > overlayLayer.getWidth() + 70 ||
                    p.screenY < -90 || p.screenY > overlayLayer.getHeight() + 90) continue;
            visible.add(p.id);
            PlayerOverlay overlay = playerOverlays.get(p.id);
            if (overlay == null) {
                overlay = new PlayerOverlay(p);
                playerOverlays.put(p.id, overlay);
                overlayLayer.addView(overlay, new FrameLayout.LayoutParams(dp(92), dp(56)));
            }
            overlay.bind(p);
            float diameter = Math.max(dp(28), Math.min(dp(62), p.displayRadius * 2f));
            float scale = diameter / dp(42);
            overlay.setX(p.screenX - dp(46));
            overlay.setY(p.screenY - dp(28) + dp(9) * scale);
            overlay.setScaleX(scale);
            overlay.setScaleY(scale);
            if (p.avatar != null && !p.avatar.isEmpty()) loadAvatar(p.avatar, overlay.avatar);
        }
        ArrayList<String> stale = new ArrayList<>();
        for (String id : playerOverlays.keySet()) if (!visible.contains(id)) stale.add(id);
        for (String id : stale) {
            PlayerOverlay view = playerOverlays.remove(id);
            if (view != null) overlayLayer.removeView(view);
        }
    }

    private void loadAvatar(String url, ImageView target) {
        if (avatarCache.containsKey(url)) {
            target.setImageBitmap(avatarCache.get(url));
            return;
        }
        if (!url.startsWith("https://") || avatarLoading.contains(url)) return;
        avatarLoading.add(url);
        imageExecutor.execute(() -> {
            Bitmap bitmap = null;
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) new URL(url).openConnection();
                connection.setConnectTimeout(6000);
                connection.setReadTimeout(6000);
                connection.setInstanceFollowRedirects(true);
                connection.setRequestProperty("User-Agent", "Tik.io-Android");
                try (InputStream in = connection.getInputStream()) {
                    bitmap = BitmapFactory.decodeStream(in);
                }
            } catch (Exception ignored) {
            } finally {
                if (connection != null) connection.disconnect();
            }
            Bitmap result = bitmap;
            mainHandler.post(() -> {
                avatarLoading.remove(url);
                if (result != null) {
                    avatarCache.put(url, result);
                    for (PlayerOverlay overlay : playerOverlays.values()) {
                        if (url.equals(overlay.avatarUrl)) overlay.avatar.setImageBitmap(result);
                    }
                }
            });
        });
    }

    private void renderDrawer() {
        if (drawerContent == null) return;
        drawerContent.removeAllViews();
        if (!feedTab) {
            List<ArenaRenderer.PlayerInfo> players = renderer.getPlayers();
            if (players.isEmpty()) {
                addDrawerEmpty("Aguardando espectadores...");
                return;
            }
            int limit = Math.min(12, players.size());
            for (int i = 0; i < limit; i++) {
                ArenaRenderer.PlayerInfo p = players.get(i);
                LinearLayout row = new LinearLayout(this);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(4), dp(6), dp(4), dp(6));
                TextView rank = smallLabel(String.valueOf(i + 1));
                rank.setTextColor(MUTED);
                row.addView(rank, new LinearLayout.LayoutParams(dp(20), dp(30)));
                TextView name = new TextView(this);
                name.setText(p.username + "\nMassa " + Math.round(p.mass) + " · ⚡ " + p.powerups);
                name.setTextColor(INK);
                name.setTextSize(9);
                name.setMaxLines(2);
                name.setEllipsize(TextUtils.TruncateAt.END);
                row.addView(name, new LinearLayout.LayoutParams(0, -2, 1f));
                TextView score = smallLabel(String.valueOf(Math.round(p.score)));
                score.setTextColor(CYAN);
                row.addView(score);
                drawerContent.addView(row);
                View divider = new View(this);
                divider.setBackgroundColor(Color.rgb(236, 241, 245));
                drawerContent.addView(divider, new LinearLayout.LayoutParams(-1, dp(1)));
            }
        } else {
            if (activityFeed.isEmpty()) {
                addDrawerEmpty("Aguardando comentários e presentes...");
                return;
            }
            for (String line : activityFeed) {
                TextView item = new TextView(this);
                item.setText(line);
                item.setTextColor(INK);
                item.setTextSize(9);
                item.setPadding(dp(5), dp(8), dp(5), dp(8));
                drawerContent.addView(item);
                View divider = new View(this);
                divider.setBackgroundColor(Color.rgb(236, 241, 245));
                drawerContent.addView(divider, new LinearLayout.LayoutParams(-1, dp(1)));
            }
        }
    }

    private void addDrawerEmpty(String message) {
        TextView empty = new TextView(this);
        empty.setText(message);
        empty.setTextColor(MUTED);
        empty.setTextSize(10);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(0, dp(28), 0, dp(28));
        drawerContent.addView(empty);
    }

    private void addFeed(String icon, String title, String detail) {
        activityFeed.add(0, icon + "  " + title + "\n     " + detail);
        while (activityFeed.size() > 36) activityFeed.remove(activityFeed.size() - 1);
    }

    private TextView smallLabel(String value) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextSize(8);
        t.setTextColor(MUTED);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private GradientDrawable panelBackground(int color, int radius) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(radius);
        bg.setStroke(dp(1), BORDER);
        return bg;
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private abstract class SimpleSeekListener implements SeekBar.OnSeekBarChangeListener {
        @Override public void onStartTrackingTouch(SeekBar seekBar) { }
        @Override public void onStopTrackingTouch(SeekBar seekBar) { }
    }

    private final class PlayerOverlay extends FrameLayout {
        final ImageView avatar;
        final TextView initials;
        final TextView handle;
        String avatarUrl = "";

        PlayerOverlay(ArenaRenderer.PlayerInfo player) {
            super(MainActivity.this);
            setClipChildren(false);
            setClipToPadding(false);
            setClickable(false);
            avatar = new ImageView(MainActivity.this);
            avatar.setScaleType(ImageView.ScaleType.CENTER_CROP);
            avatar.setBackground(panelBackground(player.color | 0xff000000, dp(50)));
            avatar.setClipToOutline(true);
            avatar.setOutlineProvider(new ViewOutlineProvider() {
                @Override public void getOutline(View view, Outline outline) {
                    outline.setOval(0, 0, view.getWidth(), view.getHeight());
                }
            });
            FrameLayout.LayoutParams ap = new FrameLayout.LayoutParams(dp(38), dp(38), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            addView(avatar, ap);

            initials = new TextView(MainActivity.this);
            initials.setTextColor(Color.WHITE);
            initials.setTextSize(10);
            initials.setTypeface(Typeface.DEFAULT_BOLD);
            initials.setGravity(Gravity.CENTER);
            initials.setBackground(panelBackground(player.color | 0xff000000, dp(50)));
            addView(initials, ap);

            handle = new TextView(MainActivity.this);
            handle.setTextColor(Color.WHITE);
            handle.setTextSize(7);
            handle.setGravity(Gravity.CENTER);
            handle.setSingleLine(true);
            handle.setEllipsize(TextUtils.TruncateAt.END);
            handle.setPadding(dp(4), dp(1), dp(4), dp(1));
            handle.setBackground(panelBackground(Color.argb(220, 24, 43, 58), dp(8)));
            FrameLayout.LayoutParams hp = new FrameLayout.LayoutParams(dp(88), dp(15), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            addView(handle, hp);
            setVisibility(View.VISIBLE);
            bind(player);
        }

        void bind(ArenaRenderer.PlayerInfo p) {
            avatarUrl = p.avatar == null ? "" : p.avatar;
            String[] parts = p.username.trim().split("\\s+");
            StringBuilder in = new StringBuilder();
            for (int i = 0; i < Math.min(2, parts.length); i++) if (!parts[i].isEmpty()) in.append(parts[i].charAt(0));
            initials.setText(in.length() == 0 ? "?" : in.toString().toUpperCase(Locale.ROOT));
            initials.setVisibility(avatarCache.containsKey(avatarUrl) ? View.GONE : View.VISIBLE);
            if (avatarCache.containsKey(avatarUrl)) avatar.setImageBitmap(avatarCache.get(avatarUrl));
            handle.setText(p.handle == null || p.handle.isEmpty() ? "@" + p.username : p.handle);
            if (p.leader) {
                handle.setText("♛ " + handle.getText());
                handle.setBackground(panelBackground(Color.rgb(255, 246, 213), dp(8)));
                handle.setTextColor(Color.rgb(117, 83, 18));
            } else {
                handle.setBackground(panelBackground(Color.argb(220, 24, 43, 58), dp(8)));
                handle.setTextColor(Color.WHITE);
            }
            if (p.killLeader) handle.setText("K.O. " + p.handle);
        }
    }

    private final class MiniMapView extends View {
        private final android.graphics.Paint paint = new android.graphics.Paint(3);
        private List<ArenaRenderer.PlayerInfo> current = new ArrayList<>();
        MiniMapView() { super(MainActivity.this); }
        void setPlayers(List<ArenaRenderer.PlayerInfo> players) { current = players; invalidate(); }
        @Override protected void onDraw(android.graphics.Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth(), h = getHeight();
            paint.setColor(Color.argb(238, 255, 255, 255));
            canvas.drawRoundRect(0, 0, w, h, dp(10), dp(10), paint);
            paint.setColor(BORDER);
            paint.setStyle(android.graphics.Paint.Style.STROKE);
            canvas.drawRoundRect(0.5f, 0.5f, w - 0.5f, h - 0.5f, dp(10), dp(10), paint);
            paint.setStyle(android.graphics.Paint.Style.FILL);
            paint.setColor(MUTED);
            paint.setTextSize(dp(7));
            canvas.drawText("ÁREA EXPLORADA", dp(7), dp(11), paint);
            float top = dp(16);
            for (ArenaRenderer.PlayerInfo p : current) {
                float x = Math.max(dp(4), Math.min(w - dp(4), dp(5) + (p.screenX / Math.max(1, overlayLayer.getWidth())) * (w - dp(10))));
                float y = Math.max(top + dp(3), Math.min(h - dp(3), top + (p.screenY / Math.max(1, overlayLayer.getHeight())) * (h - top - dp(4))));
                paint.setColor(p.color);
                canvas.drawCircle(x, y, p.leader ? dp(3) : dp(2), paint);
            }
        }
    }

    @Override protected void onResume() {
        super.onResume();
        if (glView != null) glView.onResume();
        if (eventVideoPlayer != null && !desiredEventVideo.isEmpty()) {
            try { if (!eventVideoPlayer.isPlaying()) eventVideoPlayer.start(); } catch (Exception ignored) { }
        }
        mainHandler.removeCallbacks(hudTicker);
        mainHandler.post(hudTicker);
    }

    @Override protected void onPause() {
        mainHandler.removeCallbacks(hudTicker);
        if (glView != null) glView.onPause();
        if (eventVideoPlayer != null && eventVideoPlayer.isPlaying()) eventVideoPlayer.pause();
        if (musicPlayer != null && musicPlayer.isPlaying()) musicPlayer.pause();
        super.onPause();
    }

    @Override protected void onDestroy() {
        mainHandler.removeCallbacks(hudTicker);
        if (backend != null) backend.release();
        if (musicPlayer != null) {
            try { musicPlayer.stop(); } catch (Exception ignored) { }
            musicPlayer.release();
            musicPlayer = null;
        }
        stopNarration();
        stopEventVideo();
        if (eventVideoSurface != null) {
            eventVideoSurface.release();
            eventVideoSurface = null;
        }
        imageExecutor.shutdownNow();
        super.onDestroy();
    }
}