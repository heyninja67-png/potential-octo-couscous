# Publicar o backend do Tik.io no Railway

Este procedimento publica somente o servidor Node.js. O frontend continua no GitHub Pages.

## 1. Criar o serviço

1. Abra https://railway.com/new e conecte sua conta GitHub, se for solicitado.
2. Escolha **Deploy from GitHub Repo** e selecione `heyninja67-png/potential-octo-couscous`.
3. Nas configurações do serviço, defina **Root Directory** como `/Tikio-Live-Arena-4.4`.
4. Confirme que o Railway detectou o `Dockerfile` dessa pasta. Ele instala as dependências e inicia `npm start` com Node.js 24.
5. Em **Settings → Deploy**, configure **Healthcheck Path** como `/api/health`.

Não configure uma porta fixa: o servidor usa a variável `PORT` fornecida pela hospedagem e escuta em `0.0.0.0`.

## 2. Configurar as variáveis privadas

Na guia **Variables** do serviço, adicione:

| Nome | Valor |
| --- | --- |
| `FISH_AUDIO_API_KEY` | Sua chave privada do Fish Audio |
| `FISH_AUDIO_MODEL` | `s2.1-pro-free` |
| `FISH_AUDIO_VOICE_ID` | O ID da voz que você decidiu usar |
| `ALLOWED_ORIGINS` | `https://heyninja67-png.github.io` |

O Tik.io não exige mais `ADMIN_TOKEN`. Quando um streamer inicia uma LIVE, o backend gera um token privado de sessão e o navegador salva esse token localmente. O token não é colocado no código público.

## 3. Implantar e gerar o domínio

1. Salve as variáveis e implante o serviço.
2. Em **Settings → Networking → Public Networking**, clique em **Generate Domain**.
3. Copie o domínio HTTPS criado, por exemplo `https://seu-servico.up.railway.app`.

O servidor utiliza WebSocket no caminho `/ws`; a infraestrutura do Railway oferece suporte a WebSockets sobre HTTP/1.1.

## 4. Verificar o backend

Abra estes endereços, trocando o domínio de exemplo pelo seu:

- `https://SEU-DOMINIO.up.railway.app/api/health`: deve retornar `"ok": true` e `"authMode": "public-session"`.
- `https://SEU-DOMINIO.up.railway.app/api/fish-audio/status`: deve retornar `"configured": true` quando a chave Fish Audio estiver correta.

Se `configured` for `false`, confira se `FISH_AUDIO_API_KEY` foi salva corretamente e se o serviço foi implantado novamente.

## 5. Ligar o jogo ao servidor

1. Abra o site publicado no GitHub Pages.
2. Clique em **Conectar LIVE**.
3. Digite o @usuário que está ao vivo e conecte.

A URL padrão do backend já está gravada no frontend. Não é necessário colar endereço nem chave administrativa. O backend entrega uma sessão privada ao navegador que iniciou a LIVE.

**Limite atual:** o backend ainda opera uma conexão compartilhada por vez. Um segundo streamer recebe aviso de que a arena está ocupada até a primeira LIVE terminar.

## Observações importantes

- O GitHub Pages não executa Node.js. Ele hospeda apenas o frontend e os arquivos estáticos.
- O serviço Railway precisa continuar ativo para receber a LIVE e gerar a narração do Fish Audio.
- A demonstração offline do jogo não depende do backend.
- O endpoint de saúde é público; os recursos de controle da LIVE e de áudio são autorizados pela sessão privada emitida ao navegador do streamer.
- A chave `FISH_AUDIO_API_KEY` continua privada e deve existir somente nas variáveis do backend.
