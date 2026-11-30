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
| `ADMIN_TOKEN` | Um token aleatório longo gerado por você |
| `ALLOWED_ORIGINS` | `https://heyninja67-png.github.io` |

Para gerar um token no Termux, rode:

```bash
node -e "console.log(require('crypto').randomBytes(32).toString('hex'))"
```

Copie o resultado diretamente para a variável `ADMIN_TOKEN) no Railway. Não envie sua chave Fish Audio nem seu token pelo chat, não os coloque no GitHub e não os inclua no frontend.

Se também for acessar o backend a partir de um frontend local, use em `ALLOWED_ORIGINS`:
`https://heyninja67-png.github.io,http://localhost:3000,http://127.0.0.1:3000`

Se usar um domínio próprio no frontend, adicione a origem HTTPS exata, sem barra no final.

## 3. Implantar e gerar o domínio

1. Salve as variáveis e implante o serviço.
2. Em **Settings → Networking → Public Networking**, clique em **Generate Domain**.
3. Copie o domínio HTTPS criado, por exemplo `https://seu-servico.up.railway.app`.

O servidor utiliza WebSocket no caminho `/ws); a infraestrutura do Railway oferece suporte a WebSockets sobre HTTP/1.1.

## 4. Verificar o backend

Abra estes endereços, trocando o domínio de exemplo pelo seu:

- `https://SEU-DOMINIO.up.railway.app/api/health`: deve retornar `"ok": true` e `"authMode": "token"`.
- `https://SEU-DOMINIO.up.railway.app/api/fish-audio/status`: deve retornar `"configured": true` quando a chave Fish Audio estiver correta.

Se `authMode` aparecer como `misconfigured`, confira se `ADMIN_TOKEN` foi salvo no serviço e se o deploy terminou depois dessa alteração. Se `configured` for `false`, confira `FISH_AUDIO_API_KEY`.

## 5. Ligar o jogo ao servidor

1. Abra o site publicado no GitHub Pages.
2. Clique em **Conectar LIVE**.
3. No campo **URL DO BACKEND (API + WEBSOCKET)**, cole o domínio HTTPS do Railway, sem adicionar `/api` nem `/ws).
4. Clique em **Salvar endereço do servidor**.
5. Digite o mesmo `ADMIN_TOKEN` no campo de chave administrativa do painel.
6. Informe o @usuário que está ao vivo e conecte.

O endereço do backend fica salvo no armazenamento local do navegador. A URL HTTPS é convertida pelo jogo em WSS para os eventos em tempo real.

## Observações importantes

- O GitHub Pages não executa Node.js. Ele hospeda apenas o frontend e os arquivos estáticos.
- O serviço Railway precisa continuar ativo para receber a LIVE e gerar a narração do Fish Audio.
- A demonstração offline do jogo não depende do backend.
- O endpoint de saúde é público; operações administrativas de conexão, desconexão e geração de voz exigem o `ADMIN_TOKEN`.
- Não compartilhe o token administrativo. Se ele for exposto, gere outro e atualize a variável no Railway.
