package com.tikio.livearena;

import android.opengl.GLES20;
import android.opengl.GLSurfaceView;

import org.json.JSONObject;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Random;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

public final class ArenaRenderer implements GLSurfaceView.Renderer {
    private static final int SEGMENTS = 36;
    private final Object lock = new Object();
    private final LinkedHashMap<String, Player> players = new LinkedHashMap<>();
    private final Random random = new Random();
    private final FloatBuffer circleBuffer = ByteBuffer.allocateDirect((SEGMENTS + 2) * 4 * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer();
    private final FloatBuffer lineBuffer = ByteBuffer.allocateDirect(4 * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer();

    private int circleProgram;
    private int lineProgram;
    private int width = 1;
    private int height = 1;
    private long lastFrameNanos;
    private int eventCount;

    @Override
    public void onSurfaceCreated(GL10 gl, EGLConfig config) {
        GLES20.glClearColor(0.025f, 0.028f, 0.035f, 1f);
        GLES20.glEnable(GLES20.GL_BLEND);
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA);
        circleProgram = createProgram(
                "attribute vec2 aPosition; attribute vec2 aLocal; varying vec2 vLocal; " +
                "void main(){ gl_Position=vec4(aPosition,0.0,1.0); vLocal=aLocal; }",
                "precision mediump float; uniform vec4 uColor; varying vec2 vLocal; " +
                "void main(){ float d=length(vLocal); float a=1.0-smoothstep(0.92,1.0,d); " +
                "float rim=1.0-smoothstep(0.82,0.94,d); vec3 c=mix(uColor.rgb*0.70,uColor.rgb,rim); " +
                "gl_FragColor=vec4(c,uColor.a*a); }"
        );
        lineProgram = createProgram(
                "attribute vec2 aPosition; void main(){ gl_Position=vec4(aPosition,0.0,1.0); }",
                "precision mediump float; uniform vec4 uColor; void main(){ gl_FragColor=uColor; }"
        );
        synchronized (lock) {
            if (players.isEmpty()) {
                addDemoPlayer("spectator-demo-1", "LIVE");
                addDemoPlayer("spectator-demo-2", "CHAT");
                addDemoPlayer("spectator-demo-3", "GIFT");
            }
        }
        lastFrameNanos = System.nanoTime();
    }

    @Override
    public void onSurfaceChanged(GL10 gl, int width, int height) {
        this.width = Math.max(1, width);
        this.height = Math.max(1, height);
        GLES20.glViewport(0, 0, this.width, this.height);
    }

    @Override
    public void onDrawFrame(GL10 gl) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        long now = System.nanoTime();
        float delta = Math.min(0.05f, Math.max(0.001f, (now - lastFrameNanos) / 1_000_000_000f));
        lastFrameNanos = now;

        List<Player> snapshot;
        synchronized (lock) {
            updateWorld(delta);
            snapshot = new ArrayList<>(players.values());
        }

        drawGrid();
        for (Player player : snapshot) {
            float pulse = 1f + (float) Math.sin(now / 220_000_000.0 + player.phase) * 0.035f;
            drawCircle(player.x, player.y, player.radius * pulse * 1.22f,
                    player.red, player.green, player.blue, 0.12f);
            drawCircle(player.x, player.y, player.radius * pulse,
                    player.red, player.green, player.blue, 0.94f);
            drawCircle(player.x - player.radius * 0.22f, player.y + player.radius * 0.24f,
                    player.radius * 0.22f, 1f, 1f, 1f, 0.18f);
        }
    }

    public void acceptEvent(JSONObject event) {
        if (event == null) return;
        String type = event.optString("type", "");
        if (!"comment".equals(type) && !"gift".equals(type)) return;

        String id = event.optString("uniqueId", "");
        String username = event.optString("username", "Espectador");
        if (id.isEmpty()) id = username.toLowerCase(Locale.ROOT);
        if (id.isEmpty()) id = "viewer-" + System.nanoTime();

        synchronized (lock) {
            Player player = players.get(id);
            if (player == null) {
                if (players.size() >= 70) {
                    String firstKey = players.keySet().iterator().next();
                    players.remove(firstKey);
                }
                player = new Player(id, username,
                        random.nextFloat() * 1.35f - 0.675f,
                        random.nextFloat() * 1.35f - 0.675f,
                        0.045f + random.nextFloat() * 0.018f);
                players.put(id, player);
            }
            player.name = username;
            player.phase = random.nextFloat() * 6.28f;
            if ("gift".equals(type)) {
                int repeat = Math.max(1, Math.min(99, event.optInt("repeat", 1)));
                player.radius = Math.min(0.19f, player.radius + 0.009f * repeat);
                player.boost = 1f;
            } else {
                player.boost = 0.55f;
            }
            eventCount++;
        }
    }

    public int getPlayerCount() {
        synchronized (lock) { return players.size(); }
    }

    public int getEventCount() {
        synchronized (lock) { return eventCount; }
    }

    private void addDemoPlayer(String id, String name) {
        players.put(id, new Player(id, name,
                random.nextFloat() * 1.1f - 0.55f,
                random.nextFloat() * 1.1f - 0.55f, 0.055f));
    }

    private void updateWorld(float delta) {
        for (Player p : players.values()) {
            p.x += p.vx * delta;
            p.y += p.vy * delta;
            p.boost = Math.max(0f, p.boost - delta * 0.8f);
            float limit = 0.87f - p.radius * 0.15f;
            if (p.x > limit || p.x < -limit) p.vx *= -1f;
            if (p.y > limit || p.y < -limit) p.vy *= -1f;
            p.x = Math.max(-limit, Math.min(limit, p.x));
            p.y = Math.max(-limit, Math.min(limit, p.y));
        }

        ArrayList<Player> list = new ArrayList<>(players.values());
        for (int i = 0; i < list.size(); i++) {
            Player a = list.get(i);
            for (int j = i + 1; j < list.size(); j++) {
                Player b = list.get(j);
                float dx = b.x - a.x;
                float dy = b.y - a.y;
                float distanceSquared = dx * dx + dy * dy;
                float minDistance = (a.radius + b.radius) * 0.58f;
                if (distanceSquared > 0.00001f && distanceSquared < minDistance * minDistance) {
                    float distance = (float) Math.sqrt(distanceSquared);
                    float push = (minDistance - distance) * 0.5f;
                    float nx = dx / distance;
                    float ny = dy / distance;
                    a.x -= nx * push;
                    a.y -= ny * push;
                    b.x += nx * push;
                    b.y += ny * push;
                }
            }
        }
    }

    private void drawGrid() {
        GLES20.glUseProgram(lineProgram);
        int position = GLES20.glGetAttribLocation(lineProgram, "aPosition");
        int color = GLES20.glGetUniformLocation(lineProgram, "uColor");
        GLES20.glUniform4f(color, 0.28f, 0.30f, 0.34f, 0.18f);
        GLES20.glEnableVertexAttribArray(position);

        for (int i = -5; i <= 5; i++) {
            float value = i * 0.16f;
            drawLine(position, value, -0.88f, value, 0.88f);
            drawLine(position, -0.88f, value, 0.88f, value);
        }

        GLES20.glUniform4f(color, 0.78f, 0.80f, 0.84f, 0.48f);
        drawLine(position, -0.90f, -0.90f, 0.90f, -0.90f);
        drawLine(position, 0.90f, -0.90f, 0.90f, 0.90f);
        drawLine(position, 0.90f, 0.90f, -0.90f, 0.90f);
        drawLine(position, -0.90f, 0.90f, -0.90f, -0.90f);
        GLES20.glDisableVertexAttribArray(position);
    }

    private void drawLine(int position, float x1, float y1, float x2, float y2) {
        lineBuffer.position(0);
        lineBuffer.put(x1).put(y1).put(x2).put(y2).position(0);
        GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT, false, 0, lineBuffer);
        GLES20.glDrawArrays(GLES20.GL_LINES, 0, 2);
    }

    private void drawCircle(float x, float y, float radius,
                            float red, float green, float blue, float alpha) {
        float pixelRadius = radius * Math.min(width, height);
        float rx = pixelRadius / width * 2f;
        float ry = pixelRadius / height * 2f;

        circleBuffer.position(0);
        circleBuffer.put(x).put(y).put(0f).put(0f);
        for (int i = 0; i <= SEGMENTS; i++) {
            double angle = Math.PI * 2.0 * i / SEGMENTS;
            float localX = (float) Math.cos(angle);
            float localY = (float) Math.sin(angle);
            circleBuffer.put(x + localX * rx).put(y + localY * ry);
            circleBuffer.put(localX).put(localY);
        }
        circleBuffer.position(0);

        GLES20.glUseProgram(circleProgram);
        int position = GLES20.glGetAttribLocation(circleProgram, "aPosition");
        int local = GLES20.glGetAttribLocation(circleProgram, "aLocal");
        int color = GLES20.glGetUniformLocation(circleProgram, "uColor");
        GLES20.glUniform4f(color, red, green, blue, alpha);
        GLES20.glEnableVertexAttribArray(position);
        GLES20.glEnableVertexAttribArray(local);
        GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT, false, 16, circleBuffer);
        circleBuffer.position(2);
        GLES20.glVertexAttribPointer(local, 2, GLES20.GL_FLOAT, false, 16, circleBuffer);
        circleBuffer.position(0);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_FAN, 0, SEGMENTS + 2);
        GLES20.glDisableVertexAttribArray(position);
        GLES20.glDisableVertexAttribArray(local);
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

    private static final class Player {
        final String id;
        String name;
        float x;
        float y;
        float vx;
        float vy;
        float radius;
        float red;
        float green;
        float blue;
        float phase;
        float boost;

        Player(String id, String name, float x, float y, float radius) {
            this.id = id;
            this.name = name;
            this.x = x;
            this.y = y;
            this.radius = radius;
            this.vx = (float) (Math.random() * 0.22 - 0.11);
            this.vy = (float) (Math.random() * 0.22 - 0.11);
            int hash = id.hashCode() & 0x7fffffff;
            float shade = 0.68f + (hash % 28) / 100f;
            this.red = shade;
            this.green = Math.min(1f, shade + 0.025f);
            this.blue = Math.min(1f, shade + 0.055f);
            this.phase = (hash % 628) / 100f;
        }
    }
}
