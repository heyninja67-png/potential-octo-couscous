# Tik.io Live Arena 4.5

Projeto web Tik.io com servidor Node.js/Tokio Connector e app Android WebView.

## Publicar o jogo no GitHub Pages

O GitHub Pages hospeda o **frontend estático**. O jogo, a interface, as imagens, os vídeos e as músicas ficam no Pages; a conexão real com TikTok LIVE, o WebSocket e a narração Fish Audio continuam no backend Node.js separado.

O workflow `.github/workflows/deploy-tikio-pages.yml` publica automaticamente o conteúdo de `index.html` e `assets/` quando esses arquivos mudam na branch `main`.

1. No GitHub, abra **Settings → Pages** do repositório.
2. Em **Build and deployment → Source**, selecione **GitHub Actions**.
3. Abra **Actions → Deploy Tik.io to GitHub Pages → Run workflow**, selecione a branch `main` e clique em **Run workflow**. Aguarde a execução terminar com sucesso.

Endereço previsto do frontend deste repositório:

`https://heyninja67-png.github.io/potential-octo-couscous/`

O Pages não executa `server.mjs`. Para conectar uma LIVE e usar o Fish Audio, hospede o backend descrito abaixo.

## Hospedar o backend Node.js no Railway

Guia dedicado: [DEPLOY-BACKEND-RAILWAY.md](DEPLOY-BACKEND-RAILWAY.md), com configuração do serviço, variáveis privadas, health check e conexão do jogo.

O projeto inclui `Tikio-Live-Arena-4.4/Dockerfile`. No Railway, crie um serviço conectado ao repositório `heyninja67-png/potential-octo-couscous` e configure o **Root Directory** como:

`/Tikio-Live-Arena-4.4`

O Railway detectará o Dockerfile nessa pasta e iniciará o serviço com `npm start`. Depois de criar o serviço, gere um domínio público HTTPS nas configurações de rede do serviço.

Configure estas variáveis na área **Variables** do serviço Railway:

| Variável | Valor |
| --- | --- |
| `FISH_AUDIO_API_KEY` | Sua chave privada atual do Fish Audio |
| `FISH_AUDIO_MODEL` | `s2.1-pro-free` |
| `FISH_AUDIO_VOICE_ID` | O Voice ID que você escolheu no seu arquivo `.env` |
| `ADMIN_TOKEN` | Um token aleatório longo, gerado por você |
| `ALLOWED_ORIGINS` | `https://heyninja67-png.github.io,http://localhost:3000,http://127.0.0.1:3000` |

Para gerar um token administrativo no Termux, execute:

```bash
node -e "console.log(require('crypto').randomBytes(32).toString('hex'))"
```

Copie o resultado diretamente para a variável `ADMIN_TOKEN` no Railway. Não publique esse token nem a chave Fish Audio no GitHub. Se usar um domínio próprio para o frontend, acrescente somente a origem HTTPS exata desse domínio em `ALLOWED_ORIGINS`, separando as origens por vírgula.

Depois que o backend estiver implantado:

1. Copie o domínio HTTPS do serviço Railway, sem acrescentar caminhos como `/api`.
2. Abra o Tik.io no GitHub Pages e clique em **Conectar LIVE**.
3. Cole o domínio no campo **URL DO BACKEND (API + WEBSOCKET)** e clique em **Salvar endereço do servidor**.
4. Informe o mesmo valor de `ADMIN_TOKEN` no campo de chave administrativa.
5. Digite o @usuário que está ao vivo e conecte.

A URL do backend é salva somente no armazenamento local desse navegador. O token administrativo é informado no painel e não é incorporado ao frontend.

Para conferir o serviço, abra `https://SEU-DOMINIO-DO-BACKEND/api/health`: a resposta deve indicar `"ok": true` e `"authMode": "token"`. Em `/api/fish-audio/status`, o campo `"configured"` deve ser `true` quando a chave Fish Audio estiver configurada. O jogo converte automaticamente a URL HTTPS do backend em WSS para receber comentários, presentes e estados da LIVE.

**Importante:** o GitHub Pages sozinho permite abrir o jogo e usar a demonstração offline, mas não mantém a conexão TikTok LIVE nem gera áudio. Essas funções dependem do backend Node.js estar online.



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
