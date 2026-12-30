package com.tikio.livearena;

import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.opengl.GLUtils;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import org.json.JSONObject;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.net.HttpURLConnection;
import java.net.URL;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

public final class ArenaRenderer implements GLSurfaceView.Renderer {
    public static final class PlayerInfo {
        public final String id;
        public final String username;
        public final String handle;
        public final String avatar;
        public final int color;
        public final float score;
        public final float mass;
        public final float radius;
        public final int kills;
        public final int powerups;
        public final float screenX;
        public final float screenY;
        public final float displayRadius;
        public final boolean leader;
        public final boolean killLeader;
        public final boolean shielded;
        public final boolean demo;

        PlayerInfo(Player p, float sx, float sy, float dr, boolean isLeader, boolean isKillLeader, long now) {
            id = p.id;
            username = p.username;
            handle = p.handle;
            avatar = p.avatar;
            color = p.color;
            score = p.score;
            mass = p.mass;
            radius = p.radius;
            kills = p.kills;
            powerups = p.powerups;
            screenX = sx;
            screenY = sy;
            displayRadius = dr;
            leader = isLeader;
            killLeader = isKillLeader;
            shielded = now < p.shieldUntil;
            demo = p.demo || p.bot;
        }
    }

    private static final int SEGMENTS = 48;
    private static final int FOOD_TARGET = 560;
    private static final int POWERUP_TARGET = 10;
    private static final int MAX_CELLS = 115;
    private static final float MAX_RADIUS = 270f;
    private static final String[] COLORS = {
            "#ff4d32", "#13b9d4", "#7046dc", "#35bf61", "#f4b51f",
            "#2479e8", "#ed4b88", "#16a3a0", "#8554ce", "#ff7c32"
    };

    private final Object lock = new Object();
    private final LinkedHashMap<String, Player> players = new LinkedHashMap<>();
    private final ArrayList<Food> foods = new ArrayList<>();
    private final ArrayList<PowerUp> powerups = new ArrayList<>();
    private final ArrayList<Particle> particles = new ArrayList<>();
    private final Random random = new Random();

    private final FloatBuffer circleBuffer = ByteBuffer.allocateDirect((SEGMENTS + 2) * 4 * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer();
    private final FloatBuffer lineBuffer = ByteBuffer.allocateDirect(4 * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer();

    private int circleProgram;
    private int lineProgram;
    private int textureProgram;
    private int backgroundTexture;
    private volatile Bitmap pendingBackground;
    private volatile String pendingBackgroundKey = "";
    private String requestedBackgroundKey = "";
    private String uploadedBackgroundKey = "";
    private boolean nightTheme;
    private final FloatBuffer textureBuffer = ByteBuffer.allocateDirect(4 * 4 * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer();
    private int width = 1;
    private int height = 1;
    private long lastFrameNanos;
    private long matchStartedAt;
    private long directorSwitchAt;
    private long lastPickupRefresh;
    private int kills;
    private int powerupsCollected;
    private boolean started;
    private boolean paused;
    private boolean demo;
    private boolean directorEnabled = true;
    private boolean followLeader;
    private boolean cameraInitialized;
    private float cameraX;
    private float cameraY;
    private float zoom = 0.45f;
    private float targetX;
    private float targetY;
    private float targetZoom = 0.45f;
    private String worldEvent = "none";
    private String worldTitle = "MUNDO INICIAL";
    private String worldHint = "Evento da Praia em 05:00";
    private long worldEventEndsAt;
    private Player leaderCache;
    private Player killLeaderCache;

    public ArenaRenderer() {
        for (int i = 0; i < FOOD_TARGET; i++) foods.add(makeFood());
        for (int i = 0; i < POWERUP_TARGET; i++) powerups.add(makePowerUp());
    }

    @Override
    public void onSurfaceCreated(GL10 gl, EGLConfig config) {
        GLES20.glClearColor(0.975f, 0.982f, 0.986f, 1f);
        GLES20.glEnable(GLES20.GL_BLEND);
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA);
        backgroundTexture = 0;
        textureProgram = createProgram(
                "attribute vec2 aPosition;attribute vec2 aUv;varying vec2 vUv;void main(){gl_Position=vec4(aPosition,0.0,1.0);vUv=aUv;}",
                "precision mediump float;uniform sampler2D uTexture;varying vec2 vUv;void main(){gl_FragColor=texture2D(uTexture,vUv);}"
        );
        circleProgram = createProgram(
                "attribute vec2 aPosition; attribute vec2 aLocal; varying vec2 vLocal; " +
                "void main(){gl_Position=vec4(aPosition,0.0,1.0);vLocal=aLocal;}",
                "precision mediump float; uniform vec4 uColor; varying vec2 vLocal; " +
                "void main(){float d=length(vLocal);float edge=1.0-smoothstep(0.94,1.0,d);" +
                "float light=0.18*max(0.0,1.0-d)+0.12*max(0.0,-vLocal.y);" +
                "vec3 rgb=mix(uColor.rgb*0.68,uColor.rgb,clamp(0.55+light,0.0,1.0));" +
                "gl_FragColor=vec4(rgb,uColor.a*edge);}"
        );
        lineProgram = createProgram(
                "attribute vec2 aPosition;void main(){gl_Position=vec4(aPosition,0.0,1.0);}",
                "precision mediump float;uniform vec4 uColor;void main(){gl_FragColor=uColor;}"
        );
        lastFrameNanos = System.nanoTime();
    }

    @Override
    public void onSurfaceChanged(GL10 gl, int w, int h) {
        width = Math.max(1, w);
        height = Math.max(1, h);
        GLES20.glViewport(0, 0, width, height);
        currentWidth = this.width;
        currentHeight = this.height;
        synchronized (lock) { cameraInitialized = false; }
    }

    @Override
    public void onDrawFrame(GL10 gl) {
        long now = System.nanoTime();
        float dt = Math.min(0.05f, Math.max(0.001f, (now - lastFrameNanos) / 1_000_000_000f));
        lastFrameNanos = now;
        synchronized (lock) {
            if (started && !paused) {
                updateWorld(dt, now / 1_000_000L);
                updateEvents(now / 1_000_000L);
            }
            updateDirector(now / 1_000_000L);
            updateCamera(dt);
            GLES20.glClearColor(backgroundRed(), backgroundGreen(), backgroundBlue(), 1f);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            drawEventTexture();
            drawBackground(now / 1_000_000L);
            drawPickups(now / 1_000_000L);
            Player leader = findLeader();
            Player killer = findKillLeader(leader);
            for (Player player : players.values()) drawPlayer(player, now / 1_000_000L, leader, killer);
            drawParticles(now / 1_000_000L);
        }
    }

    public void startMatch(boolean isDemo) {
        synchronized (lock) {
            started = true;
            demo = isDemo;
            matchStartedAt = System.currentTimeMillis();
            directorSwitchAt = System.nanoTime() / 1_000_000L + 30000;
            followLeader = false;
            cameraInitialized = false;
            updateEvents(System.nanoTime() / 1_000_000L);
            if (isDemo && players.isEmpty()) {
                String[] names = {"Mars", "Sanik", "bob", "team", "Sweden", "Earth", "Green", "Nova", "Pixel"};
                for (String name : names) createCell("bot-" + name.toLowerCase(Locale.ROOT), name, "", "", true).bot = true;
            }
        }
    }

    public void setPaused(boolean value) {
        synchronized (lock) { paused = value; }
    }

    public boolean isPaused() {
        synchronized (lock) { return paused; }
    }

    public void toggleCamera() {
        synchronized (lock) {
            directorEnabled = false;
            followLeader = !followLeader;
            cameraInitialized = false;
        }
    }

    public void toggleDirector() {
        synchronized (lock) {
            directorEnabled = !directorEnabled;
            if (directorEnabled) {
                followLeader = false;
                directorSwitchAt = System.nanoTime() / 1_000_000L + 30000;
            }
            cameraInitialized = false;
        }
    }

    public boolean isFollowingLeader() {
        synchronized (lock) { return followLeader; }
    }

    public boolean isDirectorEnabled() {
        synchronized (lock) { return directorEnabled; }
    }

    public void acceptEvent(JSONObject event) {
        if (event == null) return;
        synchronized (lock) {
            String type = event.optString("type", "");
            if (!"comment".equals(type) && !"gift".equals(type)) return;
            String id = event.optString("uniqueId", event.optString("userId", event.optString("username", "")));
            String name = event.optString("username", event.optString("nickname", "Espectador"));
            if (id.trim().isEmpty()) id = name.toLowerCase(Locale.ROOT);
            String avatar = event.optString("avatar", "");
            if (avatar.isEmpty()) avatar = event.optString("profilePictureUrl", event.optString("avatarUrl", ""));
            Player player = createCell("viewer-" + id.toLowerCase(Locale.ROOT), name,
                    "@" + id.replaceFirst("^@", ""), avatar, event.optBoolean("isDemo", false));
            long now = System.nanoTime() / 1_000_000L;
            player.lastSeen = now;
            if ("comment".equals(type)) {
                String command = event.optString("text", event.optString("content", ""));
                applyDirection(player, command, now);
                player.score += 1;
                player.flash = 0.5f;
            } else {
                applyGift(player, event);
            }
            started = true;
            if (matchStartedAt == 0) matchStartedAt = System.currentTimeMillis();
            cameraInitialized = false;
        }
    }

    public void simulate(String action) {
        synchronized (lock) {
            if (!started) startMatch(true);
            String[] users = {"viewer_mars", "pixelbr", "ninjafox", "star_girl", "neonplayer", "cloudbr"};
            String id = users[random.nextInt(users.length)];
            String username = id.replace('_', ' ');
            Player p = createCell("viewer-" + id, username, "@" + id, "", true);
            if ("comment".equals(action)) {
                String[] messages = {"!up", "!right", "!left", "!down", "boraaa!"};
                applyDirection(p, messages[random.nextInt(messages.length)], System.nanoTime() / 1_000_000L);
                p.score += 1;
            } else {
                JSONObject gift = new JSONObject();
                try { gift.put("gift", "rose".equals(action) ? "Rose" : "heart".equals(action) ? "Heart Me" : "Galaxy"); }
                catch (Exception ignored) { }
                applyGift(p, gift);
            }
            demo = true;
        }
    }

    public void spawnBot() {
        synchronized (lock) {
            String[] names = {"Mars", "Sanik", "bob", "team", "Sweden", "Earth", "Nova", "Lime", "Pixel", "Comet", "8"};
            String name = names[random.nextInt(names.length)] + (random.nextFloat() < 0.3f ? " " + random.nextInt(99) : "");
            createCell("bot-" + System.nanoTime(), name, "@" + name.toLowerCase(Locale.ROOT).replace(" ", ""), "", true).bot = true;
            started = true;
            demo = true;
            if (matchStartedAt == 0) matchStartedAt = System.currentTimeMillis();
        }
    }

    public void clearDemo() {
        synchronized (lock) {
            ArrayList<String> remove = new ArrayList<>();
            for (Player p : players.values()) if (p.demo || p.bot) remove.add(p.id);
            for (String id : remove) players.remove(id);
            demo = false;
        }
    }

    public List<PlayerInfo> getPlayers() {
        synchronized (lock) {
            Player lead = findLeader();
            Player killer = findKillLeader(lead);
            ArrayList<Player> ordered = new ArrayList<>(players.values());
            ordered.sort((a, b) -> Float.compare(b.score, a.score));
            ArrayList<PlayerInfo> result = new ArrayList<>();
            int cap = Math.min(72, ordered.size());
            for (int i = 0; i < cap; i++) {
                Player p = ordered.get(i);
                float sx = (p.x - cameraX) * zoom + width * 0.5f;
                float sy = (p.y - cameraY) * zoom + height * 0.5f;
                float displayRadius = Math.max(p.radius * zoom, p == lead ? 18f : 13f);
                result.add(new PlayerInfo(p, sx, sy, displayRadius, p == lead, p == killer, System.nanoTime() / 1_000_000L));
            }
            return result;
        }
    }

    public int getPlayerCount() { synchronized (lock) { return players.size(); } }
    public int getFoodCount() { synchronized (lock) { return foods.size(); } }
    public int getPowerupsCollected() { synchronized (lock) { return powerupsCollected; } }
    public int getKills() { synchronized (lock) { return kills; } }
    public String getWorldTitle() { synchronized (lock) { return worldTitle; } }
    public String getWorldEventId() { synchronized (lock) { return worldEvent; } }
    public String getWorldHint() { synchronized (lock) { return worldHint; } }
    public String getLeaderName() { synchronized (lock) { Player p = findLeader(); return p == null ? "—" : p.username; } }
    public String getLeaderScore() { synchronized (lock) { Player p = findLeader(); return p == null ? "—" : String.valueOf(Math.round(p.score)); } }
    public boolean isDemo() { synchronized (lock) { return demo; } }

    private Player createCell(String id, String username, String handle, String avatar, boolean isDemo) {
        Player existing = players.get(id);
        long now = System.nanoTime() / 1_000_000L;
        if (existing != null) {
            existing.username = username == null || username.isEmpty() ? existing.username : username;
            if (handle != null && !handle.isEmpty()) existing.handle = handle.startsWith("@") ? handle : "@" + handle;
            if (avatar != null && !avatar.isEmpty()) existing.avatar = avatar;
            existing.lastSeen = now;
            existing.demo = isDemo || existing.demo;
            return existing;
        }
        if (players.size() >= MAX_CELLS) {
            Player oldest = null;
            for (Player p : players.values()) if (oldest == null || p.lastSeen < oldest.lastSeen) oldest = p;
            if (oldest != null) players.remove(oldest.id);
        }
        Player anchor = findLeader();
        float ax = anchor == null ? cameraX : anchor.x;
        float ay = anchor == null ? cameraY : anchor.y;
        float x = ax + randomRange(-420, 420);
        float y = ay + randomRange(-320, 320);
        for (int attempt = 0; attempt < 40; attempt++) {
            float tx = ax + randomRange(-850, 850);
            float ty = ay + randomRange(-700, 700);
            boolean clear = true;
            for (Player other : players.values()) {
                float dx = tx - other.x, dy = ty - other.y;
                float gap = 240f + other.radius;
                if (dx * dx + dy * dy < gap * gap) { clear = false; break; }
            }
            if (clear) { x = tx; y = ty; break; }
        }
        int color = parseColor(COLORS[(id.hashCode() & 0x7fffffff) % COLORS.length]);
        Player p = new Player(id, username == null || username.isEmpty() ? "Espectador" : username,
                handle == null || handle.isEmpty() ? "@" + (username == null ? "player" : username.replace(" ", "")) : (handle.startsWith("@") ? handle : "@" + handle),
                avatar == null ? "" : avatar, color, x, y, randomRange(-1, 1), randomRange(-1, 1), 54f, isDemo);
        p.spawnUntil = now + 650;
        players.put(id, p);
        cameraInitialized = false;
        return p;
    }

    private void applyDirection(Player p, String raw, long now) {
        String t = raw == null ? "" : raw.toLowerCase(Locale.ROOT);
        if (t.contains("!up") || t.contains(" cima ") || t.equals("cima") || t.contains("⬆") || t.contains("↑")) {
            p.dx = 0; p.dy = -1; p.turnAt = now + 3800;
        } else if (t.contains("!down") || t.contains("baixo") || t.contains("⬇") || t.contains("↓")) {
            p.dx = 0; p.dy = 1; p.turnAt = now + 3800;
        } else if (t.contains("!left") || t.contains("esquerda") || t.contains("⬅") || t.contains("←")) {
            p.dx = -1; p.dy = 0; p.turnAt = now + 3800;
        } else if (t.contains("!right") || t.contains("direita") || t.contains("➡") || t.contains("→")) {
            p.dx = 1; p.dy = 0; p.turnAt = now + 3800;
        } else if (t.contains("!stop") || t.contains("parar") || t.contains("stop") || t.contains("⏸")) {
            p.dx = 0; p.dy = 0; p.stoppedUntil = now + 1800; p.turnAt = p.stoppedUntil;
        } else if (t.contains("!boost") || t.contains("turbo") || t.contains("boost") || t.contains("⚡")) {
            p.boostUntil = now + 2400;
        } else if (Math.abs(p.dx) + Math.abs(p.dy) < 0.01f) {
            float a = randomRange(0f, (float) (Math.PI * 2));
            p.dx = (float) Math.cos(a); p.dy = (float) Math.sin(a);
        }
    }

    private void applyGift(Player p, JSONObject event) {
        String gift = event.optString("giftName", event.optString("gift", event.optString("name", "Presente")));
        String key = gift.toLowerCase(Locale.ROOT).replace(" ", "").replace("_", "");
        int count = Math.max(1, Math.min(99, event.optInt("repeat", event.optInt("repeatCount", 1))));
        float growth;
        int score;
        if (key.contains("galaxy") || key.contains("galaxia")) {
            growth = 55f * count; score = 140 * count; p.powerUntil = System.nanoTime() / 1_000_000L + 9000;
            burst(p.x, p.y, 0xffffc95d, 14);
        } else if (key.contains("heart") || key.contains("cora") || key.contains("fingerheart")) {
            growth = 22f * count; score = 30 * count; burst(p.x, p.y, 0xffec4899, 9);
        } else if (key.contains("rose") || key.contains("rosa")) {
            growth = 8f * count; score = 8 * count; burst(p.x, p.y, 0xfffb7185, 7);
        } else {
            float small = Math.max(2f, Math.min(14f, (float) Math.sqrt(count) * 4f));
            p.radius = Math.min(MAX_RADIUS, (float) Math.sqrt(p.radius * p.radius + small * small * 0.45f));
            p.mass = p.radius * p.radius / 4f;
            p.score += Math.max(3, small);
            p.flash = 0.7f;
            burst(p.x, p.y, 0xfff5c65d, 7);
            return;
        }
        p.radius = Math.min(MAX_RADIUS, (float) Math.sqrt(p.radius * p.radius + growth * growth * 0.6f));
        p.mass = p.radius * p.radius / 4f;
        p.score += score;
        p.flash = 0.9f;
    }

    private void updateWorld(float dt, long now) {
        for (Player p : players.values()) {
            if (now < p.stoppedUntil) {
                p.dx = 0; p.dy = 0;
                p.vx = lerp(p.vx, 0, Math.min(1, 10 * dt));
                p.vy = lerp(p.vy, 0, Math.min(1, 10 * dt));
            } else {
                boolean noDirection = Math.abs(p.dx) + Math.abs(p.dy) < 0.001f;
                boolean watchdog = now - p.lastMovedAt > 3200;
                if ((p.bot || now > p.turnAt || noDirection || watchdog) && now > p.boostUntil) {
                    float a = randomRange(0f, (float) (Math.PI * 2));
                    p.dx = (float) Math.cos(a); p.dy = (float) Math.sin(a);
                    p.turnAt = now + (long) (p.bot ? randomRange(1900, 4300) : randomRange(3600, 6800));
                }
                float personal = now < p.powerUntil ? 1.5f : now < p.boostUntil ? 1.3f : 1f;
                float eventBoost = "space".equals(worldEvent) ? 1.55f : "crab".equals(worldEvent) ? 1.28f :
                        "rainbow".equals(worldEvent) ? 1.24f : "tacos".equals(worldEvent) ? 1.32f :
                        "childhood".equals(worldEvent) ? 1.22f : 1f;
                float speed = (p.bot ? 72f : 88f) / (float) Math.pow(Math.max(1f, p.radius / 24f), 0.18) * personal * eventBoost;
                p.vx = lerp(p.vx, p.dx * speed, Math.min(1, 8 * dt));
                p.vy = lerp(p.vy, p.dy * speed, Math.min(1, 8 * dt));
            }
            p.x += p.vx * dt; p.y += p.vy * dt;
            if (Math.hypot(p.x - p.lastX, p.y - p.lastY) > 0.18) { p.lastMovedAt = now; p.lastX = p.x; p.lastY = p.y; }
            p.flash = Math.max(0f, p.flash - dt);
            p.jellyStrength *= Math.exp(-dt * 4.4);
        }

        for (Player p : players.values()) {
            if (now >= p.magnetUntil) continue;
            for (Food f : foods) {
                float dx = p.x - f.x, dy = p.y - f.y;
                float d2 = dx * dx + dy * dy;
                if (d2 > 1f && d2 < 440f * 440f) {
                    float d = (float) Math.sqrt(d2);
                    f.x += dx / d * dt * 115f;
                    f.y += dy / d * dt * 115f;
                }
            }
        }

        for (Player p : players.values()) {
            for (int i = foods.size() - 1; i >= 0; i--) {
                Food f = foods.get(i);
                float dx = p.x - f.x, dy = p.y - f.y, rr = p.radius + f.radius;
                if (dx * dx + dy * dy < rr * rr) {
                    float growth = "space".equals(worldEvent) ? 0.62f : "crab".equals(worldEvent) ? 0.38f :
                            "rainbow".equals(worldEvent) ? 0.42f : "tacos".equals(worldEvent) ? 0.44f :
                            "childhood".equals(worldEvent) ? 0.36f : "treasure".equals(worldEvent) ? 0.32f : 0.26f;
                    p.radius = Math.min(MAX_RADIUS, p.radius + growth);
                    p.mass = p.radius * p.radius / 4f;
                    p.score += "space".equals(worldEvent) ? 3 : ("none".equals(worldEvent) ? 1 : 2);
                    if (foods.size() < FOOD_TARGET + 25) foods.set(i, makeFood());
                    else foods.remove(i);
                }
            }
        }

        for (Player p : players.values()) {
            for (int i = powerups.size() - 1; i >= 0; i--) {
                PowerUp power = powerups.get(i);
                float dx = p.x - power.x, dy = p.y - power.y, rr = p.radius + power.radius;
                if (dx * dx + dy * dy < rr * rr) {
                    p.powerups++; p.score += 12; p.flash = 0.7f; powerupsCollected++;
                    if ("speed".equals(power.type)) p.boostUntil = Math.max(p.boostUntil, now) + 6500;
                    else if ("shield".equals(power.type)) p.shieldUntil = Math.max(p.shieldUntil, now) + 6500;
                    else if ("growth".equals(power.type)) { p.radius = Math.min(MAX_RADIUS, p.radius * 1.075f); p.mass = p.radius * p.radius / 4f; }
                    else if ("magnet".equals(power.type)) p.magnetUntil = Math.max(p.magnetUntil, now) + 8000;
                    burst(power.x, power.y, power.color, 8);
                    powerups.remove(i);
                }
            }
        }
        while (foods.size() < FOOD_TARGET) foods.add(makeFood());
        while (powerups.size() < powerupTarget()) powerups.add(makePowerUp());

        ArrayList<Player> list = new ArrayList<>(players.values());
        ArrayList<Player> removed = new ArrayList<>();
        for (int i = 0; i < list.size(); i++) {
            Player a = list.get(i);
            if (removed.contains(a)) continue;
            for (int j = i + 1; j < list.size(); j++) {
                Player b = list.get(j);
                if (removed.contains(b)) continue;
                float dx = b.x - a.x, dy = b.y - a.y;
                float distance = (float) Math.hypot(dx, dy);
                float sum = a.radius + b.radius;
                if (distance < sum + 22f) {
                    float pressure = clamp((sum + 22f - distance) / Math.max(18f, Math.min(a.radius, b.radius) * 0.34f), 0f, 0.96f);
                    float angle = (float) Math.atan2(dy, dx);
                    markJelly(a, angle, pressure);
                    markJelly(b, angle + (float) Math.PI, pressure);
                }
                if (distance >= sum) continue;
                Player eater = a.radius >= b.radius ? a : b;
                Player victim = eater == a ? b : a;
                boolean protectedVictim = now < victim.spawnUntil || now < victim.shieldUntil;
                boolean canEat = eater.radius >= victim.radius * 1.10f &&
                        distance <= Math.max(4f, eater.radius - victim.radius * 0.25f) && !protectedVictim;
                if (canEat) {
                    removed.add(victim);
                    kills++;
                    eater.kills++;
                    eater.radius = Math.min(MAX_RADIUS, (float) Math.sqrt(eater.radius * eater.radius + victim.radius * victim.radius * 0.62f));
                    eater.mass = eater.radius * eater.radius / 4f;
                    eater.score += Math.max(15f, victim.score * 0.65f + victim.radius * 2f);
                    eater.flash = 1f;
                    burst(victim.x, victim.y, victim.color, 16);
                } else {
                    boolean sizeAdvantage = eater.radius >= victim.radius * 1.10f;
                    if (sizeAdvantage && !protectedVictim) continue;
                    float d = Math.max(0.001f, distance);
                    float nx = dx / d, ny = dy / d;
                    float overlap = Math.max(0f, sum - distance);
                    float totalMass = a.radius * a.radius + b.radius * b.radius;
                    float pushA = overlap * (b.radius * b.radius / totalMass) * 0.92f;
                    float pushB = overlap * (a.radius * a.radius / totalMass) * 0.92f;
                    a.x -= nx * pushA; a.y -= ny * pushA;
                    b.x += nx * pushB; b.y += ny * pushB;
                    a.vx -= nx * 18f; a.vy -= ny * 18f;
                    b.vx += nx * 18f; b.vy += ny * 18f;
                }
            }
        }
        for (Player p : removed) players.remove(p.id);
        for (int i = particles.size() - 1; i >= 0; i--) {
            Particle p = particles.get(i);
            p.x += p.vx * dt; p.y += p.vy * dt; p.life -= dt;
            if (p.life <= 0) particles.remove(i);
        }
        if (now - lastPickupRefresh > 6000) {
            lastPickupRefresh = now;
            while (powerups.size() < powerupTarget()) powerups.add(makePowerUp());
        }
    }

    private void markJelly(Player p, float angle, float strength) {
        p.jellyStrength = clamp(Math.max(p.jellyStrength * 0.78f, strength) + Math.min(0.10f, strength * 0.16f), 0f, 0.96f);
        p.jellyAngle = angle;
    }

    private void updateDirector(long now) {
        if (!directorEnabled) return;
        if (!started || players.isEmpty()) {
            followLeader = false;
            directorSwitchAt = 0;
        } else if (directorSwitchAt == 0) {
            directorSwitchAt = now + 30000;
        } else if (now >= directorSwitchAt) {
            followLeader = !followLeader;
            directorSwitchAt = now + 30000;
        }
    }

    private void updateCamera(float dt) {
        Player lead = findLeader();
        float availableW = Math.max(160, width - 36);
        float availableH = Math.max(180, height - 220);
        if (followLeader && lead != null) {
            float halfX = Math.max(lead.radius, 85f), halfY = Math.max(lead.radius, 85f);
            int seen = 0;
            for (Player p : players.values()) {
                float d = (float) Math.hypot(p.x - lead.x, p.y - lead.y);
                if (d < 620f || p == lead) {
                    halfX = Math.max(halfX, Math.abs(p.x - lead.x) + p.radius);
                    halfY = Math.max(halfY, Math.abs(p.y - lead.y) + p.radius);
                    if (++seen >= 5) break;
                }
            }
            targetX = lead.x;
            targetY = lead.y - 40f;
            targetZoom = clamp(Math.min(availableW / (2f * (halfX + Math.max(130f, halfX * 0.25f))),
                    availableH / (2f * (halfY + Math.max(160f, halfY * 0.25f)))), 0.22f, 0.88f);
        } else {
            if (players.isEmpty()) {
                targetX = 0; targetY = 0; targetZoom = 0.45f;
            } else {
                float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
                for (Player p : players.values()) {
                    minX = Math.min(minX, p.x - p.radius); minY = Math.min(minY, p.y - p.radius);
                    maxX = Math.max(maxX, p.x + p.radius); maxY = Math.max(maxY, p.y + p.radius);
                }
                minX -= 220f; maxX += 220f; minY -= 190f; maxY += 190f;
                targetX = (minX + maxX) * 0.5f; targetY = (minY + maxY) * 0.5f;
                targetZoom = clamp(Math.min(availableW / Math.max(1f, maxX - minX), availableH / Math.max(1f, maxY - minY)) * 0.97f, 0.0001f, 0.86f);
            }
        }
        if (!cameraInitialized) {
            cameraX = targetX; cameraY = targetY; zoom = targetZoom; cameraInitialized = true;
        } else {
            float panRate = followLeader ? 15.5f : 7.2f;
            float zoomRate = followLeader ? 9f : 4.8f;
            cameraX = lerp(cameraX, targetX, 1f - (float) Math.exp(-dt * panRate));
            cameraY = lerp(cameraY, targetY, 1f - (float) Math.exp(-dt * panRate));
            zoom = lerp(zoom, targetZoom, 1f - (float) Math.exp(-dt * zoomRate));
        }
    }

    private void updateEvents(long now) {
        if (matchStartedAt == 0) return;
        long elapsed = Math.max(0, System.currentTimeMillis() - matchStartedAt) % 3600000L;
        long minute = elapsed / 60000L;
        nightTheme = ((elapsed / 600000L) % 2L) == 1L;
        String next = "none", title = nightTheme ? "NOITE" : "MUNDO INICIAL", hint = "Próximo evento em " + Math.max(0, 5 - minute) + " min";
        long end = 0;
        if (minute >= 5 && minute < 10) { next = "crab"; title = "EVENTO DA PRAIA"; hint = "Maré turbo + crescimento extra"; end = 600000L; }
        else if (minute >= 10 && minute < 15) { next = "tacos"; title = "ESTÁ CHOVENDO TACOS"; hint = "Chuva de tacos e energia"; end = 900000L; }
        else if (minute >= 15 && minute < 20) { next = "treasure"; title = "POWER-UP RUSH"; hint = "Mais poderes na arena"; end = 1200000L; }
        else if (minute >= 20 && minute < 25) { next = "childhood"; title = "CHILDHOOD GAMES"; hint = "Velocidade e nostalgia"; end = 1500000L; }
        else if (minute >= 25 && minute < 50) { next = "space"; title = "EVENTO ESPACIAL"; hint = "Turbo + crescimento extra"; end = 3000000L; }
        else if (minute >= 52 && minute < 57) { next = "rainbow"; title = "RAINBOW RUSH"; hint = "Trilhas coloridas + crescimento"; end = 3420000L; }
        else if (minute >= 57) { next = "aura"; title = "AURA"; hint = "Energia e efeitos especiais"; end = 3600000L; }
        if (!next.equals(worldEvent)) {
            worldEvent = next;
            if ("treasure".equals(worldEvent)) while (powerups.size() < POWERUP_TARGET * 2) powerups.add(makePowerUp());
        }
        worldTitle = title;
        long remaining = Math.max(0, end - elapsed);
        if (end > 0) worldHint = "Termina em " + String.format(Locale.ROOT, "%02d:%02d", remaining / 60000L, (remaining / 1000L) % 60L) + " · " + hint;
        else worldHint = hint;
    }

    private int powerupTarget() { return "treasure".equals(worldEvent) ? POWERUP_TARGET * 2 : POWERUP_TARGET; }

    private Food makeFood() {
        float x = cameraX + randomRange(-Math.max(900, width / Math.max(0.001f, zoom)), Math.max(900, width / Math.max(0.001f, zoom)));
        float y = cameraY + randomRange(-Math.max(700, height / Math.max(0.001f, zoom)), Math.max(700, height / Math.max(0.001f, zoom)));
        return new Food(x, y, randomRange(4.8f, 6.8f), parseColor(COLORS[random.nextInt(COLORS.length)]));
    }

    private PowerUp makePowerUp() {
        String[] types = {"speed", "shield", "growth", "magnet"};
        int[] colors = {0xff52c8ff, 0xff6f9dff, 0xffffc95a, 0xffc28bff};
        int index = random.nextInt(types.length);
        float x = cameraX + randomRange(-Math.max(900, width / Math.max(0.001f, zoom)), Math.max(900, width / Math.max(0.001f, zoom)));
        float y = cameraY + randomRange(-Math.max(700, height / Math.max(0.001f, zoom)), Math.max(700, height / Math.max(0.001f, zoom)));
        return new PowerUp(x, y, types[index], colors[index]);
    }

    private void burst(float x, float y, int color, int amount) {
        for (int i = 0; i < amount && particles.size() < 100; i++) {
            float a = randomRange(0f, (float) (Math.PI * 2));
            float speed = randomRange(35f, 145f);
            particles.add(new Particle(x, y, (float) Math.cos(a) * speed, (float) Math.sin(a) * speed, 0.5f, color));
        }
    }

    private void drawBackground(long now) {
        float grid = Math.max(34f, 92f * zoom);
        float left = width * 0.5f - cameraX * zoom;
        float top = height * 0.5f - cameraY * zoom;
        float ox = positiveMod(left, grid), oy = positiveMod(top, grid);
        int linePos = GLES20.glGetAttribLocation(lineProgram, "aPosition");
        int color = GLES20.glGetUniformLocation(lineProgram, "uColor");
        GLES20.glUseProgram(lineProgram);
        GLES20.glUniform4f(color, 0.40f, 0.51f, 0.58f, 0.13f);
        GLES20.glEnableVertexAttribArray(linePos);
        for (float x = ox; x < width; x += grid) drawLine(linePos, toNdcX(x), -1, toNdcX(x), 1);
        for (float y = oy; y < height; y += grid) drawLine(linePos, -1, toNdcY(y), 1, toNdcY(y));
        GLES20.glDisableVertexAttribArray(linePos);
    }

    private void drawPickups(long now) {
        for (Food f : foods) {
            float sx = (f.x - cameraX) * zoom + width * 0.5f;
            float sy = (f.y - cameraY) * zoom + height * 0.5f;
            if (sx < -12 || sx > width + 12 || sy < -12 || sy > height + 12) continue;
            float radius = Math.max(1.5f, f.radius * zoom);
            drawDisc(sx, sy, radius, f.color, 0.95f);
        }
        for (PowerUp p : powerups) {
            float sx = (p.x - cameraX) * zoom + width * 0.5f;
            float sy = (p.y - cameraY) * zoom + height * 0.5f;
            if (sx < -25 || sx > width + 25 || sy < -25 || sy > height + 25) continue;
            float pulse = 1f + (float) Math.sin(now * 0.005f + p.phase) * 0.08f;
            float radius = Math.max(7f, p.radius * zoom) * pulse;
            drawDisc(sx, sy, radius * 1.25f, p.color, 0.15f);
            drawDisc(sx, sy, radius, p.color, 1f);
        }
    }

    private void drawPlayer(Player p, long now, Player leader, Player killer) {
        float sx = (p.x - cameraX) * zoom + width * 0.5f;
        float sy = (p.y - cameraY) * zoom + height * 0.5f;
        float r = Math.max(p.radius * zoom, p == leader ? 18f : 13f);
        if (sx < -r - 32 || sx > width + r + 32 || sy < -r - 40 || sy > height + r + 40) return;
        float phase = (p.id.hashCode() & 65535) * 0.013f;
        float breathe = 1f + (float) Math.sin(now * (p == leader ? 0.0022f : 0.0017f) + phase) * (p == leader ? 0.012f : 0.007f);
        float rr = r * breathe;
        if (p == leader || p == killer) {
            int glow = p == killer ? 0xffff364f : 0xffe6b647;
            drawDisc(sx, sy, rr * 1.8f, glow, 0.12f);
            drawDisc(sx, sy, rr * 1.32f, glow, 0.22f);
        }
        drawBlob(sx, sy, rr, p.color, p.jellyStrength, p.jellyAngle, phase, now);
        if (p.flash > 0) drawDisc(sx, sy, rr * 0.72f, 0xffffffff, Math.min(0.18f, p.flash * 0.2f));
        if (now < p.shieldUntil) drawDisc(sx, sy, rr * 1.28f, 0xff6f9dff, 0.22f);
    }

    private void drawBlob(float sx, float sy, float radius, int color, float strength, float angle, float phase, long now) {
        circleBuffer.position(0);
        circleBuffer.put(toNdcX(sx)).put(toNdcY(sy)).put(0f).put(0f);
        for (int i = 0; i <= SEGMENTS; i++) {
            float a = (float) (i * Math.PI * 2d / SEGMENTS);
            float facing = Math.max(0f, (float) Math.cos(a - angle));
            float flank = (float) Math.pow(Math.abs(Math.sin(a - angle)), 5);
            float ripple = ((float) Math.sin(a * 16 + now * 0.016f + phase) * 0.022f +
                    (float) Math.sin(a * 23 - now * 0.011f + phase * 0.7f) * 0.012f) * strength;
            float dent = radius * strength * 0.40f * (float) Math.pow(facing, 4);
            float bulge = radius * strength * 0.13f * flank;
            float r = Math.max(radius * 0.72f, radius - dent + bulge + radius * ripple);
            float localX = (float) Math.cos(a), localY = (float) Math.sin(a);
            float px = sx + localX * r, py = sy + localY * r;
            circleBuffer.put(toNdcX(px)).put(toNdcY(py)).put(localX).put(localY);
        }
        circleBuffer.position(0);
        GLES20.glUseProgram(circleProgram);
        int pos = GLES20.glGetAttribLocation(circleProgram, "aPosition");
        int local = GLES20.glGetAttribLocation(circleProgram, "aLocal");
        GLES20.glUniform4f(GLES20.glGetUniformLocation(circleProgram, "uColor"),
                ((color >> 16) & 255) / 255f, ((color >> 8) & 255) / 255f, (color & 255) / 255f, 1f);
        GLES20.glEnableVertexAttribArray(pos);
        GLES20.glEnableVertexAttribArray(local);
        GLES20.glVertexAttribPointer(pos, 2, GLES20.GL_FLOAT, false, 16, circleBuffer);
        circleBuffer.position(2);
        GLES20.glVertexAttribPointer(local, 2, GLES20.GL_FLOAT, false, 16, circleBuffer);
        circleBuffer.position(0);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_FAN, 0, SEGMENTS + 2);
        GLES20.glDisableVertexAttribArray(pos);
        GLES20.glDisableVertexAttribArray(local);
    }

    private void drawDisc(float sx, float sy, float radius, int color, float alpha) {
        float r = Math.max(1f, radius);
        circleBuffer.position(0);
        circleBuffer.put(toNdcX(sx)).put(toNdcY(sy)).put(0f).put(0f);
        float rx = r * 2f / width;
        float ry = r * 2f / height;
        for (int i = 0; i <= SEGMENTS; i++) {
            float a = (float) (i * Math.PI * 2d / SEGMENTS);
            float lx = (float) Math.cos(a), ly = (float) Math.sin(a);
            circleBuffer.put(toNdcX(sx) + lx * rx).put(toNdcY(sy) + ly * ry).put(lx).put(ly);
        }
        circleBuffer.position(0);
        GLES20.glUseProgram(circleProgram);
        int pos = GLES20.glGetAttribLocation(circleProgram, "aPosition");
        int local = GLES20.glGetAttribLocation(circleProgram, "aLocal");
        GLES20.glUniform4f(GLES20.glGetUniformLocation(circleProgram, "uColor"),
                ((color >> 16) & 255) / 255f, ((color >> 8) & 255) / 255f, (color & 255) / 255f, alpha);
        GLES20.glEnableVertexAttribArray(pos);
        GLES20.glEnableVertexAttribArray(local);
        GLES20.glVertexAttribPointer(pos, 2, GLES20.GL_FLOAT, false, 16, circleBuffer);
        circleBuffer.position(2);
        GLES20.glVertexAttribPointer(local, 2, GLES20.GL_FLOAT, false, 16, circleBuffer);
        circleBuffer.position(0);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_FAN, 0, SEGMENTS + 2);
        GLES20.glDisableVertexAttribArray(pos);
        GLES20.glDisableVertexAttribArray(local);
    }

    private void drawParticles(long now) {
        for (Particle p : particles) {
            float sx = (p.x - cameraX) * zoom + width * 0.5f;
            float sy = (p.y - cameraY) * zoom + height * 0.5f;
            if (sx < -10 || sx > width + 10 || sy < -10 || sy > height + 10) continue;
            drawDisc(sx, sy, Math.max(1.5f, 4f * p.life), p.color, clamp(p.life / 0.5f, 0f, 1f));
        }
    }

    private void drawLine(int position, float x1, float y1, float x2, float y2) {
        lineBuffer.position(0);
        lineBuffer.put(x1).put(y1).put(x2).put(y2).position(0);
        GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT, false, 0, lineBuffer);
        GLES20.glDrawArrays(GLES20.GL_LINES, 0, 2);
    }

    private int createProgram(String vertexSource, String fragmentSource) {
        int vertex = compileShader(GLES20.GL_VERTEX_SHADER, vertexSource);
        int fragment = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentSource);
        int program = GLES20.glCreateProgram();
        GLES20.glAttachShader(program, vertex);
        GLES20.glAttachShader(program, fragment);
        GLES20.glLinkProgram(program);
        int[] result = new int[1];
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, result, 0);
        if (result[0] == 0) {
            String error = GLES20.glGetProgramInfoLog(program);
            GLES20.glDeleteProgram(program);
            throw new IllegalStateException("Falha ao criar shader: " + error);
        }
        GLES20.glDeleteShader(vertex);
        GLES20.glDeleteShader(fragment);
        return program;
    }

    private int compileShader(int type, String source) {
        int shader = GLES20.glCreateShader(type);
        GLES20.glShaderSource(shader, source);
        GLES20.glCompileShader(shader);
        int[] result = new int[1];
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, result, 0);
        if (result[0] == 0) {
            String error = GLES20.glGetShaderInfoLog(shader);
            GLES20.glDeleteShader(shader);
            throw new IllegalStateException("Falha ao compilar shader: " + error);
        }
        return shader;
    }

    private Player findLeader() {
        Player best = null;
        for (Player p : players.values()) if (best == null || p.score > best.score) best = p;
        leaderCache = best;
        return best;
    }

    private Player findKillLeader(Player main) {
        Player best = null;
        for (Player p : players.values()) {
            if (p == main || p.kills <= 0) continue;
            if (best == null || p.kills > best.kills) best = p;
        }
        killLeaderCache = best;
        return best;
    }

    private void drawLeaderCrown(Player p, long now) { }

    private float backgroundRed() { return "space".equals(worldEvent) ? 0.035f : nightTheme && "none".equals(worldEvent) ? 0.04f : "crab".equals(worldEvent) ? 0.86f : "rainbow".equals(worldEvent) ? 0.96f : "treasure".equals(worldEvent) ? 0.99f : 0.975f; }
    private float backgroundGreen() { return "space".equals(worldEvent) ? 0.05f : nightTheme && "none".equals(worldEvent) ? 0.07f : "crab".equals(worldEvent) ? 0.96f : "rainbow".equals(worldEvent) ? 0.93f : "treasure".equals(worldEvent) ? 0.95f : 0.982f; }
    private float backgroundBlue() { return "space".equals(worldEvent) ? 0.14f : nightTheme && "none".equals(worldEvent) ? 0.12f : "crab".equals(worldEvent) ? 0.96f : "rainbow".equals(worldEvent) ? 1f : "treasure".equals(worldEvent) ? 0.83f : 0.986f; }

    private String backgroundAssetForEvent() {
        if ("crab".equals(worldEvent)) return "event-beach.webp";
        if ("space".equals(worldEvent)) return "event-galaxy.webp";
        if ("rainbow".equals(worldEvent)) return "event-rainbow.webp";
        if ("none".equals(worldEvent) && nightTheme) return "event-night.webp";
        return "";
    }

    private void drawEventTexture() {
        String asset = backgroundAssetForEvent();
        String key = asset.isEmpty() ? "none" : asset;
        if (!key.equals(requestedBackgroundKey)) {
            requestedBackgroundKey = key;
            uploadedBackgroundKey = "";
            if (backgroundTexture != 0) {
                GLES20.glDeleteTextures(1, new int[]{backgroundTexture}, 0);
                backgroundTexture = 0;
            }
            if (!asset.isEmpty()) loadBackground(asset, key);
        }
        Bitmap ready = pendingBackground;
        if (ready != null && key.equals(pendingBackgroundKey)) {
            int[] textures = new int[1];
            GLES20.glGenTextures(1, textures, 0);
            backgroundTexture = textures[0];
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, backgroundTexture);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, ready, 0);
            ready.recycle();
            pendingBackground = null;
            uploadedBackgroundKey = key;
        }
        if (backgroundTexture == 0 || !key.equals(uploadedBackgroundKey)) return;

        textureBuffer.position(0);
        textureBuffer.put(-1f).put(-1f).put(0f).put(1f);
        textureBuffer.put(1f).put(-1f).put(1f).put(1f);
        textureBuffer.put(-1f).put(1f).put(0f).put(0f);
        textureBuffer.put(1f).put(1f).put(1f).put(0f);
        textureBuffer.position(0);
        GLES20.glUseProgram(textureProgram);
        int pos = GLES20.glGetAttribLocation(textureProgram, "aPosition");
        int uv = GLES20.glGetAttribLocation(textureProgram, "aUv");
        GLES20.glEnableVertexAttribArray(pos);
        GLES20.glEnableVertexAttribArray(uv);
        GLES20.glVertexAttribPointer(pos, 2, GLES20.GL_FLOAT, false, 16, textureBuffer);
        textureBuffer.position(2);
        GLES20.glVertexAttribPointer(uv, 2, GLES20.GL_FLOAT, false, 16, textureBuffer);
        textureBuffer.position(0);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, backgroundTexture);
        GLES20.glUniform1i(GLES20.glGetUniformLocation(textureProgram, "uTexture"), 0);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glDisableVertexAttribArray(pos);
        GLES20.glDisableVertexAttribArray(uv);
    }

    private void loadBackground(String asset, String key) {
        Thread worker = new Thread(() -> {
            Bitmap bitmap = null;
            HttpURLConnection connection = null;
            try {
                URL url = new URL(BuildConfig.TIKIO_BACKEND_URL + "/assets/" + asset);
                connection = (HttpURLConnection) url.openConnection();
                connection.setConnectTimeout(8000);
                connection.setReadTimeout(8000);
                connection.setInstanceFollowRedirects(true);
                try (java.io.InputStream input = connection.getInputStream()) {
                    bitmap = BitmapFactory.decodeStream(input);
                }
            } catch (Exception ignored) {
            } finally {
                if (connection != null) connection.disconnect();
            }
            if (bitmap != null) {
                synchronized (lock) {
                    if (key.equals(requestedBackgroundKey)) {
                        Bitmap old = pendingBackground;
                        pendingBackground = bitmap;
                        pendingBackgroundKey = key;
                        if (old != null && old != bitmap && !old.isRecycled()) old.recycle();
                    } else {
                        bitmap.recycle();
                    }
                }
            }
        }, "Tikio-World-Background");
        worker.setDaemon(true);
        worker.start();
    }

    private static float toNdcX(float x) { return x * 2f / Math.max(1, currentWidth) - 1f; }
    private static float toNdcY(float y) { return 1f - y * 2f / Math.max(1, currentHeight); }
    private static int currentWidth = 1;
    private static int currentHeight = 1;

    private float positiveMod(float x, float y) { return ((x % y) + y) % y; }
    private float randomRange(float min, float max) { return min + random.nextFloat() * (max - min); }
    private static float lerp(float a, float b, float t) { return a + (b - a) * t; }
    private static float clamp(float value, float min, float max) { return Math.max(min, Math.min(max, value)); }
    private static int parseColor(String hex) { try { return (int) (0xff000000L | Long.parseLong(hex.substring(1), 16)); } catch (Exception e) { return 0xff159fc7; } }

    private final class Player {
        final String id;
        String username, handle, avatar;
        int color;
        float x, y, vx, vy, dx, dy, radius, mass, score, flash, jellyStrength, jellyAngle;
        int kills, powerups;
        long spawnUntil, shieldUntil, magnetUntil, powerUntil, boostUntil, stoppedUntil, turnAt, lastSeen, lastMovedAt;
        float lastX, lastY;
        boolean demo, bot;
        Player(String id, String name, String handle, String avatar, int color,
               float x, float y, float dx, float dy, float radius, boolean demo) {
            this.id=id;this.username=name;this.handle=handle;this.avatar=avatar;this.color=color;
            this.x=x;this.y=y;this.dx=dx;this.dy=dy;this.radius=radius;this.mass=radius*radius/4f;
            this.demo=demo;this.lastX=x;this.lastY=y;this.score=0;
            this.turnAt=System.nanoTime()/1_000_000L+(long)randomRange(1800,4200);
            this.lastSeen=System.nanoTime()/1_000_000L;this.lastMovedAt=this.lastSeen;
        }
    }

    private static final class Food {
        float x,y,radius; int color;
        Food(float x,float y,float radius,int color){this.x=x;this.y=y;this.radius=radius;this.color=color;}
    }
    private static final class PowerUp {
        float x,y,radius=18f,phase;String type;int color;
        PowerUp(float x,float y,String type,int color){this.x=x;this.y=y;this.type=type;this.color=color;this.phase=(float)Math.random()*6.28f;}
    }
    private static final class Particle {
        float x,y,vx,vy,life;int color;
        Particle(float x,float y,float vx,float vy,float life,int color){this.x=x;this.y=y;this.vx=vx;this.vy=vy;this.life=life;this.color=color;}
    }

    private void updateViewportStatics() {
        currentWidth = width;
        currentHeight = height;
    }
}