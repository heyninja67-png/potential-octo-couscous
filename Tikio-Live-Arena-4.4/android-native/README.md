# Tik.io Native — Android foundation

Este aplicativo Android é separado do site. O código fica em android-native/ e não substitui index.html, retro.css, assets/ ou o deploy do GitHub Pages.

## Tecnologias
- Java 17 e Android SDK
- OpenGL ES 2.0 (GLSurfaceView) para desenhar a arena
- OkHttp para HTTP e WebSocket
- BuildConfig.TIKIO_BACKEND_URL para apontar ao backend compartilhado

O aplicativo não usa WebView.

## Backend
O app usa o mesmo backend do site:
- POST /api/live/connect
- POST /api/live/disconnect
- WS /ws

O servidor envia mensagens status, audience e lotes events com eventos comment e gift. A URL atual está em app/build.gradle, na propriedade TIKIO_BACKEND_URL. Nenhuma chave Fish Audio é embutida no app. O token da sessão fica em memória e é enviado no cabeçalho X-Live-Owner-Token ao desconectar.

## Estado desta etapa
Esta é uma base nativa inicial para validar renderização OpenGL ES e conexão com o protocolo atual. Ela desenha a arena sem WebView e cria/aumenta células com comentários e presentes, mas ainda não tem paridade completa com o site: faltam texturas/fotos de perfil, nomes desenhados sobre cada célula, câmeras, mundos/eventos do site, áudio/narração e menus avançados.

Limite atual do backend: server.mjs mantém uma conexão TikTok LIVE global por processo. Site e app compartilham a sessão ativa, mas streamers diferentes ainda não conseguem manter várias arenas simultâneas no mesmo processo. Isso exige uma evolução separada para sessões isoladas por streamer.

## Compilar
Com JDK 17, Android SDK 35 e Gradle 8.9:
gradle --no-daemon -p android-native :app:assembleDebug :app:assembleRelease

APK de teste: app/build/outputs/apk/debug/app-debug.apk. O APK release do workflow é unsigned até ser assinado.
