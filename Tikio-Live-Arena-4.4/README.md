# Tik.io Live Arena 4.5

Projeto web Tik.io com servidor Node.js/Tokio Connector e app Android WebView.


## Atualização 4.5 — AURA, kill leader e interface revisada

- Adicionado o evento **AURA** (57–60 minutos do ciclo), com o vídeo `event-aura.mp4` e a trilha `event-aura.m4a`, ambos em loop.
- Removida a tela de introdução dos eventos: as mudanças de atmosfera acontecem diretamente na arena.
- Cada jogador agora acumula eliminações próprias. Quem lidera em kills recebe uma aura animada vermelha/preta e uma coroa vermelha acima da célula.
- Ampliada a leitura de campos de avatar do TikTok e adicionado fallback visual quando uma imagem falha.
- Unificadas as superfícies da interface escura, mantendo a versão clara para o tema diurno.
- HTML web e HTML Android sincronizados; versão do APK e do pacote atualizada para 4.5.

## Atualização 4.4 — sem tela inicial e narrador Fish Audio

- Removida a tela inicial que cobria a arena ao abrir. O jogo abre diretamente; **Conectar LIVE** e **Demo** ficam acessíveis na barra superior.
- Atualizada a interface para um visual premium de transmissão: painéis de vidro escuro, contrastes melhores, gradientes, destaques e estados mais claros em telas pequenas e grandes.
- Mantidos o Canvas, as transições e as animações temáticas dos eventos da versão 4.3.
- Substituído o narrador ElevenLabs pelo **Fish Audio**, usando o modelo `s2.1-pro-free` por padrão e a voz da comunidade **Narrador Brooklyn — Todo Mundo Odeia o Chris** como predefinição.
- A chave Fish Audio é lida somente pelo backend a partir do `.env`; ela não é pedida, armazenada nem enviada pelo JavaScript do navegador.
- A voz narra os eventos já cobertos pelo sistema de anúncios: entradas, eliminações, presentes, power-ups, eventos e liderança.

### Configurar a API Fish Audio

1. Crie/acesse sua conta e gere uma chave em [Fish Audio Developers](https://fish.audio/pt/app/developers/get-started/).
2. Dentro da pasta do projeto, copie o modelo de configuração e abra o arquivo: `cp .env.example .env` e depois `nano .env`.
3. Substitua `cole_sua_chave_fish_audio_aqui` pela sua chave real em `FISH_AUDIO_API_KEY=...`. Não coloque aspas e não compartilhe o arquivo `.env`.
4. Salve o arquivo e reinicie o servidor com `npm start`.
5. No jogo, abra **Áudio / Voz**, confira o Voice ID e toque em **Testar narrador**. Depois marque **Narrar a partida**.

A voz padrão é a página da biblioteca Fish Audio [Narrador Brooklyn — Todo Mundo Odeia o Chris](https://fish.audio/pt/m/f3282a1dd177420b852d24169e398d31/). O Voice ID pode ser alterado no painel para outro modelo compatível. O modelo configurado por padrão é `s2.1-pro-free`; para usar o modelo de produção, mude `FISH_AUDIO_MODEL=s2.1-pro` no `.env` e reinicie o servidor. O plano, saldo e limites da API são controlados pela Fish Audio.

## Atualização 4.3 — entradas cinematográficas e atmosfera dos eventos

- Os eventos mantêm atmosferas animadas próprias durante toda a duração, sem uma tela de introdução bloqueando a arena.
- Os eventos têm atmosferas animadas próprias durante toda a duração: Praia (bolhas e ondas), Estás Chovendo Tacos (chuva de tacos e brilho quente), Power-Up Rush (faíscas de energia), Childhood Games (pixels e estética retrô/CRT), Espaço (estrelas e partículas cósmicas), Rainbow Rush (luz multicolorida) e as transições de Dia/Noite.
- A física, a câmera, o Canvas e a conexão com o TikTok continuam rodando durante a transição direta dos eventos.
- Animações respeitam a configuração do sistema `prefers-reduced-motion`.
- O HTML principal e a cópia incluída no APK Android foram atualizados juntos.

## Eventos de vídeo (4.2)

- **ESTÁ CHOVENDO TACOS 🌮** e **CHILDHOOD GAMES** usam seus vídeos de fundo e seus áudios próprios em loop.
- Os vídeos são desenhados no fundo do Canvas, mantendo jogadores, comidas, efeitos e interface em primeiro plano.
- Os eventos são agendados em ciclos de uma hora: Tacos de 10 a 15 minutos e Childhood Games de 20 a 25 minutos. Os eventos originais foram mantidos.
- Os vídeos são reproduzidos sem áudio e suas faixas extraídas tocam separadamente. Toque em Música uma vez para liberar o áudio no navegador.

## O que mudou na 4.1

- Adicionado projeto Android nativo (WebView) em `android/`.
- Adicionado workflow GitHub Actions em `.github/workflows/build-apk-and-zip.yml`.
- O workflow compila APK debug instalável, APK release sem assinatura e ZIPs do código-fonte.
- Adicionado seletor nativo de servidor no APK.
- O APK inclui uma cópia local dos arquivos do jogo para abrir a demonstração offline.
- O app aceita `http://127.0.0.1:3000` quando o servidor Node.js estiver rodando no Termux do mesmo celular, ou uma URL HTTPS pública.
- Para restaurar a UI após escondê-la, recarregue a página/app ou use `H`/`F2` com teclado físico.

## Importante sobre o APK e o servidor

O APK é um cliente Android WebView, não um runtime Node.js embutido. Para conectar a uma LIVE TikTok, o servidor Node.js (`server.mjs`) e `@tokioapp/connector` precisam estar em execução:

- No mesmo telefone, pelo Termux, inicie o servidor e configure no APK `http://127.0.0.1:3000`.
- Ou em hospedagem, configure uma URL HTTPS do servidor no botão **Servidor** do APK.

A conexão real de LIVE não funciona apenas com o APK offline, pois o conector Tokio requer o backend Node.js.

## Gerar APK e ZIP pelo GitHub Actions

1. Envie todo o conteúdo desta pasta para a branch `main` (incluindo `.github/workflows/`).
2. Abra a aba **Actions** do repositório.
3. Selecione **Tik.io 4.5 - Build APK and source ZIP** e clique em **Run workflow**.
4. Baixe o artefato **Tikio-4.5-APK-e-ZIP** quando a execução terminar com sucesso.

O artefato contém o APK debug, o APK release sem assinatura e os ZIPs do código-fonte.

## Requisitos locais

- Node.js 24 ou superior.
- JDK 17, Android SDK Platform 35, Build Tools 35.0.0 e Gradle 8.9 para compilar o APK.

## Rodar no localhost (Termux / Android)

Na pasta do projeto:

```bash
npm install --no-audit --no-fund
npm start
```

Abra no navegador do mesmo dispositivo: `http://localhost:3000`. Mantenha o Termux aberto enquanto o jogo estiver em execução.
