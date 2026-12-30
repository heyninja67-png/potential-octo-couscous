package com.tikio.livearena;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

public final class BackendClient {
    public interface SpeechCallback {
        void onAudio(byte[] audio);
        void onError(String message);
    }

    public interface Listener {
        void onConnected(String username);
        void onDisconnected();
        void onStatus(String status, String username, int viewers, String message);
        void onAudience(int viewers);
        void onEvent(JSONObject event);
        void onError(String message);
    }

    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    private final OkHttpClient http;
    private final Listener listener;
    private volatile WebSocket socket;
    private volatile String ownerToken;
    private volatile boolean disconnecting;

    public BackendClient(Listener listener) {
        this.listener = listener;
        this.http = new OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .writeTimeout(20, TimeUnit.SECONDS)
                .build();
    }

    public void connectLive(String identifier) {
        String clean = identifier == null ? "" : identifier.trim();
        if (clean.isEmpty()) {
            listener.onError("Digite o @usuário do TikTok.");
            return;
        }

        disconnecting = false;
        JSONObject payload = new JSONObject();
        try {
            payload.put("identifier", clean);
            payload.put("identifierType", "username");
        } catch (JSONException error) {
            listener.onError("Não foi possível preparar a conexão.");
            return;
        }

        Request request = new Request.Builder()
                .url(BuildConfig.TIKIO_BACKEND_URL + "/api/live/connect")
                .post(RequestBody.create(JSON, payload.toString()))
                .build();

        http.newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(Call call, IOException error) {
                listener.onError("Falha ao acessar o servidor: " + safeMessage(error));
            }

            @Override
            public void onResponse(Call call, Response response) {
                try (Response closeable = response) {
                    String raw = closeable.body() == null ? "{}" : closeable.body().string();
                    JSONObject data = new JSONObject(raw);
                    if (!closeable.isSuccessful()) {
                        listener.onError(data.optString("error", "O servidor recusou a conexão."));
                        return;
                    }
                    ownerToken = data.optString("ownerToken", "");
                    if (ownerToken.isEmpty()) {
                        listener.onError("O servidor não retornou o token privado desta sessão.");
                        return;
                    }
                    listener.onConnected(data.optString("username", clean));
                    openSocket();
                } catch (Exception error) {
                    listener.onError("Resposta inválida do servidor: " + safeMessage(error));
                }
            }
        });
    }

    private void openSocket() {
        String backend = BuildConfig.TIKIO_BACKEND_URL;
        String wsBase;
        if (backend.startsWith("https://")) {
            wsBase = "wss://" + backend.substring(8);
        } else if (backend.startsWith("http://")) {
            wsBase = "ws://" + backend.substring(7);
        } else {
            listener.onError("URL do backend inválida.");
            return;
        }

        Request request = new Request.Builder().url(wsBase + "/ws").build();
        socket = http.newWebSocket(request, new WebSocketListener() {
            @Override
            public void onOpen(WebSocket webSocket, Response response) {
                listener.onStatus("connecting", "", 0, "Canal de eventos aberto. Sincronizando arena...");
            }

            @Override
            public void onMessage(WebSocket webSocket, String text) {
                handleMessage(text);
            }

            @Override
            public void onClosed(WebSocket webSocket, int code, String reason) {
                if (!disconnecting) listener.onStatus("disconnected", "", 0, "Canal ao vivo encerrado.");
            }

            @Override
            public void onFailure(WebSocket webSocket, Throwable error, Response response) {
                if (!disconnecting) listener.onError("Conexão em tempo real perdida: " + safeMessage(error));
            }
        });
    }

    private void handleMessage(String raw) {
        try {
            JSONObject message = new JSONObject(raw);
            String type = message.optString("type", "");
            if ("status".equals(type)) {
                listener.onStatus(
                        message.optString("status", "unknown"),
                        message.optString("username", ""),
                        message.optInt("viewers", 0),
                        message.optString("message", "")
                );
            } else if ("audience".equals(type)) {
                listener.onAudience(message.optInt("viewers", 0));
            } else if ("events".equals(type)) {
                JSONArray events = message.optJSONArray("events");
                if (events == null) return;
                for (int i = 0; i < events.length(); i++) {
                    JSONObject event = events.optJSONObject(i);
                    if (event != null) listener.onEvent(event);
                }
            }
        } catch (JSONException error) {
            listener.onError("O servidor enviou um evento em formato inválido.");
        }
    }

    public void generateSpeech(String text, String voiceId, SpeechCallback callback) {
        String token = ownerToken;
        if (token == null || token.isEmpty()) {
            callback.onError("Conecte sua LIVE pelo aplicativo para liberar o narrador.");
            return;
        }
        JSONObject payload = new JSONObject();
        try {
            payload.put("text", text == null ? "" : text.trim());
            payload.put("voiceId", voiceId == null ? "" : voiceId.trim());
        } catch (JSONException error) {
            callback.onError("Não foi possível preparar a narração.");
            return;
        }

        Request request = new Request.Builder()
                .url(BuildConfig.TIKIO_BACKEND_URL + "/api/fish-audio/speech")
                .header("X-Live-Owner-Token", token)
                .post(RequestBody.create(JSON, payload.toString()))
                .build();

        http.newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(Call call, IOException error) {
                callback.onError("Falha ao solicitar a voz: " + safeMessage(error));
            }

            @Override
            public void onResponse(Call call, Response response) {
                try (Response closeable = response) {
                    if (!closeable.isSuccessful()) {
                        String raw = closeable.body() == null ? "{}" : closeable.body().string();
                        JSONObject data = new JSONObject(raw);
                        callback.onError(data.optString("error", "Fish Audio não conseguiu gerar a narração."));
                        return;
                    }
                    byte[] audio = closeable.body() == null ? new byte[0] : closeable.body().bytes();
                    if (audio.length == 0) {
                        callback.onError("O Fish Audio retornou um áudio vazio.");
                        return;
                    }
                    callback.onAudio(audio);
                } catch (Exception error) {
                    callback.onError("Resposta de áudio inválida: " + safeMessage(error));
                }
            }
        });
    }

    public void disconnectLive() {
        disconnecting = true;
        WebSocket currentSocket = socket;
        socket = null;
        if (currentSocket != null) currentSocket.close(1000, "Streamer desconectou");

        String token = ownerToken;
        ownerToken = null;
        if (token == null || token.isEmpty()) {
            listener.onDisconnected();
            return;
        }

        Request request = new Request.Builder()
                .url(BuildConfig.TIKIO_BACKEND_URL + "/api/live/disconnect")
                .header("X-Live-Owner-Token", token)
                .post(RequestBody.create(JSON, "{}"))
                .build();

        http.newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(Call call, IOException error) {
                listener.onError("Não consegui confirmar a desconexão no servidor.");
                listener.onDisconnected();
            }

            @Override
            public void onResponse(Call call, Response response) {
                response.close();
                listener.onDisconnected();
            }
        });
    }

    public void release() {
        disconnectLive();
    }

    private static String safeMessage(Throwable error) {
        String message = error == null ? "" : error.getMessage();
        if (message == null || message.trim().isEmpty()) return "erro de rede";
        return message.length() > 180 ? message.substring(0, 180) : message;
    }
}
