import http from 'node:http';
import { timingSafeEqual, randomUUID } from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { WebSocketServer, WebSocket } from 'ws';
import { TikTokLiveConnection, isStreakEnd } from '@tokioapp/connector';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
try { process.loadEnvFile(path.join(__dirname, '.env')); } catch (error) { if (error?.code !== 'ENOENT') console.warn('Não foi possível carregar .env:', error.message); }
const FISH_AUDIO_API_KEY = String(process.env.FISH_AUDIO_API_KEY || '').trim();
const FISH_AUDIO_MODEL = ['s2.1-pro-free', 's2.1-pro'].includes(String(process.env.FISH_AUDIO_MODEL || '').trim()) ? String(process.env.FISH_AUDIO_MODEL).trim() : 's2.1-pro-free';
const FISH_DEFAULT_VOICE_ID = String(process.env.FISH_AUDIO_VOICE_ID || 'f3282a1dd177420b852d24169e398d31').trim();
const PORT = Number(process.env.PORT || 3000);
const HOST = process.env.HOST || '0.0.0.0';
const MAX_BODY = 4096;
const CONFIGURED_ADMIN_TOKEN = String(process.env.ADMIN_TOKEN || '').trim();
const ALLOWED_ORIGINS = new Set(
  String(process.env.ALLOWED_ORIGINS || 'http://localhost:3000,http://127.0.0.1:3000')
    .split(',').map(origin => origin.trim()).filter(Boolean)
);
const clients = new Set();
const rateBuckets = new Map();
let liveConnection = null;
let liveIdentifier = '';
let liveIdentifierType = '';
let liveUsername = '';
let liveRoomId = '';
let liveStatus = 'idle';
let lastError = '';
let liveViewerCount = 0;
let liveChatReceived = 0;
let liveGiftReceived = 0;

const json = (res, status, body) => {
  res.writeHead(status, {
    'content-type': 'application/json; charset=utf-8',
    'cache-control': 'no-store',
    'x-content-type-options': 'nosniff'
  });
  res.end(JSON.stringify(body));
};

function applyCors(req, res) {
  const origin = String(req.headers.origin || '');
  if (!origin) return true;
  if (!ALLOWED_ORIGINS.has(origin)) return false;
  res.setHeader('Access-Control-Allow-Origin', origin);
  res.setHeader('Vary', 'Origin');
  res.setHeader('Access-Control-Allow-Methods', 'GET, POST, OPTIONS');
  res.setHeader('Access-Control-Allow-Headers', 'Content-Type, X-Admin-Token, X-Audio-Kind, X-Audio-Filename');
  res.setHeader('Access-Control-Max-Age', '86400');
  return true;
}

function isLoopback(req) {
  const address = String(req.socket.remoteAddress || '').toLowerCase();
  return address === '127.0.0.1' || address === '::1' || address === '::ffff:127.0.0.1';
}

function authMode(req) {
  if (CONFIGURED_ADMIN_TOKEN) return 'token';
  return isLoopback(req) ? 'local' : 'misconfigured';
}

function isAuthorized(req) {
  if (CONFIGURED_ADMIN_TOKEN) {
    const supplied = Buffer.from(String(req.headers['x-admin-token'] || ''));
    const expected = Buffer.from(CONFIGURED_ADMIN_TOKEN);
    return supplied.length === expected.length && timingSafeEqual(supplied, expected);
  }
  return isLoopback(req);
}

function statusMessage() {
  return {
    type: 'status',
    status: liveStatus,
    username: liveUsername,
    identifier: liveIdentifier,
    identifierType: liveIdentifierType,
    roomId: liveRoomId,
    viewers: liveViewerCount,
    chatReceived: liveChatReceived,
    giftsReceived: liveGiftReceived,
    message: lastError
  };
}

function broadcast(data) {
  const raw = JSON.stringify(data);
  for (const socket of clients) {
    if (socket.readyState === WebSocket.OPEN) socket.send(raw);
  }
}

const pendingGiftEvents = [];
const pendingChatEvents = [];
function queueLiveEvent(event) {
  if (!event) return;
  const queue = event.type === 'gift' ? pendingGiftEvents : pendingChatEvents;
  const max = event.type === 'gift' ? 240 : 1500;
  if (queue.length >= max) queue.shift();
  queue.push({ ...event, _queuedAt: Date.now() });
}
function flushLiveEvents() {
  if (!pendingGiftEvents.length && !pendingChatEvents.length) return;
  if (!clients.size) {
    // Keep a short, bounded backlog so early LIVE messages are not lost while
    // the phone is opening/reopening its WebSocket after the HTTP connect call.
    const cutoff = Date.now() - 30000;
    while (pendingGiftEvents.length && pendingGiftEvents[0]._queuedAt < cutoff) pendingGiftEvents.shift();
    while (pendingChatEvents.length && pendingChatEvents[0]._queuedAt < cutoff) pendingChatEvents.shift();
    return;
  }
  // Gifts are prioritized, but chat still flows in each batch so neither can starve.
  const gifts = pendingGiftEvents.splice(0, 30);
  const comments = pendingChatEvents.splice(0, 60);
  const batch = gifts.concat(comments);
  const raw = JSON.stringify({ type: 'events', events: batch });
  for (const socket of clients) {
    if (socket.readyState === WebSocket.OPEN && socket.bufferedAmount < 768 * 1024) {
      socket.send(raw);
    }
  }
}
const eventFlushTimer = setInterval(flushLiveEvents, 50);
eventFlushTimer.unref?.();

function setStatus(status, message = '') {
  liveStatus = status;
  lastError = message;
  broadcast(statusMessage());
}

function getClientIp(req) {
  return req.socket.remoteAddress || 'unknown';
}

function rateLimit(req, scope = 'general') {
  const ip = `${getClientIp(req)}|${scope}`;
  const now = Date.now();
  const bucket = rateBuckets.get(ip) || { start: now, count: 0 };
  if (now - bucket.start > 60_000) { bucket.start = now; bucket.count = 0; }
  bucket.count++;
  rateBuckets.set(ip, bucket);
  if (rateBuckets.size > 1000) {
    for (const [key, value] of rateBuckets) if (now - value.start > 120_000) rateBuckets.delete(key);
  }
  return bucket.count <= 12;
}

function readJson(req) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let size = 0;
    req.on('data', chunk => {
      size += chunk.length;
      if (size > MAX_BODY) {
        reject(new Error('Corpo da solicitação muito grande.'));
        req.destroy();
        return;
      }
      chunks.push(chunk);
    });
    req.on('end', () => {
      try { resolve(JSON.parse(Buffer.concat(chunks).toString('utf8') || '{}')); }
      catch { reject(new Error('JSON inválido.')); }
    });
    req.on('error', reject);
  });
}

function parseLiveIdentifier(input, type) {
  const value = String(input || '').trim();
  if (!value || value.length > 500) throw new Error('Informe o @nick de quem está ao vivo ou o link do perfil TikTok.');

  if (type === 'roomId') {
    const roomId = value.replace(/\s/g, '');
    if (!/^\d{6,30}$/.test(roomId)) throw new Error('O ID da sala deve conter somente números (6 a 30 dígitos).');
    return { type: 'roomId', value: roomId, username: '', roomId };
  }

  let username = value;
  const normalizedInput = /^(?:www\.)?tiktok\.com\//i.test(value) ? `https://${value}` : value;
  if (/^https?:\/\//i.test(normalizedInput)) {
    let url;
    try { url = new URL(normalizedInput); } catch { throw new Error('O link informado não é válido.'); }
    if (!/(^|\.)tiktok\.com$/i.test(url.hostname)) throw new Error('Use um link do TikTok.');
    const roomFromQuery = url.searchParams.get('room_id') || url.searchParams.get('roomId');
    if (roomFromQuery && /^\d{6,30}$/.test(roomFromQuery)) {
      return { type: 'roomId', value: roomFromQuery, username: '', roomId: roomFromQuery };
    }
    const match = url.pathname.match(/\/@([a-zA-Z0-9._]+)/);
    if (!match) throw new Error('Não encontrei o @usuário no link. Cole o @nick diretamente.');
    username = match[1];
  }
  username = username.replace(/^@/, '').replace(/\s/g, '');
  if (!/^[a-zA-Z0-9._]{2,24}$/.test(username)) {
    throw new Error('Informe um @nick válido, como @nycolas, ou cole o link do perfil TikTok.');
  }
  return { type: 'username', value: username, username, roomId: '' };
}

function firstImageUrl(value, depth = 0, seen = new Set()) {
  if (value == null || depth > 7) return '';
  if (typeof value === 'string') {
    const raw = value.trim();
    if (!raw) return '';
    try {
      const parsed = new URL(raw.startsWith('//') ? `https:${raw}` : raw);
      if (parsed.protocol === 'http:') parsed.protocol = 'https:';
      return parsed.protocol === 'https:' && parsed.hostname ? parsed.href.slice(0, 500) : '';
    } catch { return ''; }
  }
  if (Array.isArray(value)) {
    for (const item of value) {
      const found = firstImageUrl(item, depth + 1, seen);
      if (found) return found;
    }
    return '';
  }
  if (typeof value !== 'object' || seen.has(value)) return '';
  seen.add(value);
  const preferred = [
    'urlList', 'url_list', 'urls', 'urlsList', 'urls_list', 'url', 'uri', 'src',
    'profilePictureUrls', 'profile_picture_urls', 'avatarLarger', 'avatarMedium',
    'avatarThumb', 'avatar_larger', 'avatar_medium', 'avatar_thumb'
  ];
  for (const key of preferred) {
    if (key in value) {
      const found = firstImageUrl(value[key], depth + 1, seen);
      if (found) return found;
    }
  }
  for (const [key, item] of Object.entries(value)) {
    if (preferred.includes(key)) continue;
    const found = firstImageUrl(item, depth + 1, seen);
    if (found) return found;
  }
  return '';
}

function userData(user, fallback = {}) {
  const nested = user?.user && typeof user.user === 'object' ? user.user : null;
  const u = nested || (user && typeof user === 'object' ? user : fallback);
  const uniqueId = String(u.uniqueId || u.unique_id || u.displayId || u.display_id || u.userId || u.user_id || u.id || u.secUid || u.sec_uid || u.nickname || fallback.uniqueId || fallback.unique_id || fallback.displayId || fallback.display_id || fallback.userId || fallback.user_id || fallback.id || '');
  const username = String(u.nickname || u.displayName || u.display_name || u.displayId || u.uniqueId || fallback.nickname || fallback.displayName || fallback.display_name || fallback.displayId || fallback.uniqueId || 'Espectador').slice(0, 50);
  const candidates = [
    u.profilePictureUrl, u.profile_picture_url, u.profilePictureUrls, u.profile_picture_urls,
    u.profilePicture, u.profile_picture, u.avatarUrl, u.avatar_url, u.avatar,
    u.avatarThumb?.urlList, u.avatarThumb?.url_list, u.avatarThumb, u.avatar_thumb?.urlList, u.avatar_thumb?.url_list, u.avatar_thumb,
    u.avatarMedium?.urlList, u.avatarMedium?.url_list, u.avatarMedium, u.avatar_medium?.urlList, u.avatar_medium?.url_list, u.avatar_medium,
    u.avatarLarger?.urlList, u.avatarLarger?.url_list, u.avatarLarger, u.avatar_larger?.urlList, u.avatar_larger?.url_list, u.avatar_larger,
    u.userDetails?.profilePictureUrls, u.user_details?.profile_picture_urls, u.userDetails, u.user_details,
    fallback.profilePictureUrl, fallback.profile_picture_url, fallback.profilePictureUrls, fallback.profile_picture_urls,
    fallback.profilePicture, fallback.profile_picture, fallback.avatarUrl, fallback.avatar_url, fallback.avatar,
    fallback.avatarThumb?.urlList, fallback.avatarThumb?.url_list, fallback.avatarThumb,
    fallback.avatarMedium?.urlList, fallback.avatarMedium?.url_list, fallback.avatarMedium,
    fallback.avatarLarger?.urlList, fallback.avatarLarger?.url_list, fallback.avatarLarger,
    fallback.userDetails?.profilePictureUrls, fallback.user_details?.profile_picture_urls,
    u, fallback
  ];
  let avatar = '';
  for (const candidate of candidates) {
    avatar = firstImageUrl(candidate);
    if (avatar) break;
  }
  return {
    uniqueId: uniqueId.slice(0, 100),
    username,
    avatar: avatar.slice(0, 500)
  };
}

async function disconnectLive() {
  const old = liveConnection;
  liveConnection = null;
  liveIdentifier = '';
  liveIdentifierType = '';
  liveUsername = '';
  liveRoomId = '';
  liveViewerCount = 0;
  if (old) {
    try { await old.disconnect(); }
    catch (error) { console.warn('Erro ao encerrar conexão:', error?.message || error); }
  }
  setStatus('idle');
}

async function connectLive(rawIdentifier, identifierType) {
  const target = parseLiveIdentifier(rawIdentifier, identifierType);
  if (liveConnection) await disconnectLive();

  liveIdentifier = target.value;
  liveIdentifierType = target.type;
  liveUsername = target.username || 'Live por ID';
  liveRoomId = target.roomId || '';
  liveViewerCount = 0;
  liveChatReceived = 0;
  liveGiftReceived = 0;
  setStatus('connecting');

  // Tokio Connector aceita @nick, nick ou URL. Room ID é passado como opção
  // para pular a busca do identificador público quando ele for informado.
  const connection = new TikTokLiveConnection(target.username || 'room', {
    ...(target.roomId ? { roomId: target.roomId } : {}),
    // Load the recent chat backlog too. Without this, a viewer who commented
    // just before the streamer connected would not spawn until commenting again.
    processInitialData: true,
    reconnect: { maxAttempts: 10, maxDelayMs: 60_000 }
  });
  liveConnection = connection;

  connection.on('chat', event => {
    const user = userData(event?.user, event);
    const text = String(event?.content || event?.text || event?.comment || '').slice(0, 300);
    if (!user.uniqueId) return;
    if (!text.trim()) return;
    liveChatReceived++;
    queueLiveEvent({ type: 'comment', ...user, text });
  });

  // Emoji-only messages use a separate event in the current Tokio Connector.
  connection.on('emote', event => {
    const user = userData(event?.user, event);
    if (!user.uniqueId) return;
    const emotes = Array.isArray(event?.emoteList) ? event.emoteList : [];
    const text = emotes.map(item => String(item?.name || item?.emoteId || item?.id || '🎭')).join(' ').slice(0, 120) || '🎭';
    liveChatReceived++;
    queueLiveEvent({ type: 'comment', ...user, text });
  });

  // Keep audience count visible without forcing viewers to spawn before they comment.
  connection.on('roomUser', event => {
    const total = Number(event?.total ?? event?.totalUser ?? event?.viewerCount ?? 0);
    if (Number.isFinite(total) && total >= 0) {
      liveViewerCount = Math.min(100000000, Math.floor(total));
      broadcast({ type: 'audience', viewers: liveViewerCount });
    }
  });
  connection.on('member', event => {
    const total = Number(event?.memberCount ?? event?.total ?? 0);
    if (Number.isFinite(total) && total > 0) {
      liveViewerCount = Math.min(100000000, Math.floor(total));
      broadcast({ type: 'audience', viewers: liveViewerCount });
    }
  });

  connection.on('gift', event => {
    // Do not drop non-streak gifts (including Heart Me). Only wait for the final
    // update when the connector explicitly marks a gift as repeatable/streakable.
    const streakable = Boolean(
      event?.gift?.streakable ?? event?.gift?.repeatable ?? event?.gift?.isStreakable ??
      event?.streakable ?? event?.repeatable ?? event?.isStreakable ?? false
    );
    if (streakable && !isStreakEnd(event)) return;
    const user = userData(event?.user, event);
    if (!user.uniqueId) return;
    const giftObject = event?.gift && typeof event.gift === 'object' ? event.gift : {};
    const gift = String(
      giftObject?.name || giftObject?.giftName || giftObject?.title || event?.giftName ||
      event?.extendedGiftInfo?.name || event?.giftInfo?.name ||
      (event?.giftId || giftObject?.id ? `Presente #${event?.giftId || giftObject?.id}` : 'Presente')
    ).trim().slice(0, 80);
    const giftId = String(event?.giftId || giftObject?.giftId || giftObject?.id || '').slice(0, 40);
    const giftImageValue = giftObject?.image || giftObject?.imageUrl || giftObject?.icon || giftObject?.imageInfo ||
      event?.giftImage || event?.giftImageUrl || event?.extendedGiftInfo?.image;
    const giftImage = firstImageUrl(giftImageValue);
    const safeGiftImage = /^https:\/\//i.test(giftImage) ? giftImage.slice(0, 500) : '';
    const repeat = Math.max(1, Math.min(99, Number(event?.repeatCount ?? event?.repeat ?? giftObject?.repeatCount ?? 1)));
    liveGiftReceived++;
    queueLiveEvent({ type: 'gift', ...user, gift, giftId, giftImage: safeGiftImage, repeat });
  });

  connection.on('connected', event => {
    if (liveConnection !== connection) return;
    liveRoomId = String(event?.roomId || connection.roomId || liveRoomId || '');
    setStatus('connected');
  });

  connection.on('reconnecting', event => {
    if (liveConnection !== connection) return;
    setStatus('connecting', `Reconectando à LIVE (tentativa ${event?.attempt || '?'})...`);
  });

  connection.on('disconnected', event => {
    if (liveConnection !== connection) return;
    if (event?.willReconnect) {
      setStatus('connecting', 'Conexão interrompida; tentando reconectar automaticamente.');
      return;
    }
    liveConnection = null;
    const reason = String(event?.reason || 'A conexão foi encerrada.');
    setStatus('error', reason.slice(0, 220));
  });

  connection.on('streamEnd', event => {
    if (liveConnection !== connection) return;
    liveConnection = null;
    const detail = event?.action === 'suspended' ? 'A transmissão foi suspensa.' : 'A transmissão terminou.';
    setStatus('error', detail);
  });

  connection.on('error', error => {
    const code = String(error?.code || 'CONNECTOR_ERROR');
    let message = String(error?.message || 'Erro recebido do Tokio Connector.');
    if (code === 'PREMIUM_REQUIRED') {
      message = 'O assinador Euler recusou esta conexão por exigir um plano pago. O Tokio Connector é open-source, mas o assinador padrão ainda usa o serviço Euler; é necessário configurar outro Signer compatível para eliminar essa dependência.';
    } else if (code === 'RATE_LIMITED') {
      message = 'Limite temporário do assinador atingido. Aguarde antes de tentar novamente.';
    }
    console.error(`Tokio Connector [${code}]:`, message);
    if (liveConnection === connection && liveStatus !== 'connected') setStatus('error', message.slice(0, 260));
  });

  try {
    const result = await connection.connect();
    if (liveConnection === connection) {
      liveRoomId = String(result?.roomId || connection.roomId || liveRoomId || '');
      setStatus('connected');
    }
    return { identifier: target.value, identifierType: target.type, username: liveUsername, roomId: liveRoomId };
  } catch (error) {
    if (liveConnection === connection) liveConnection = null;
    const code = String(error?.code || 'CONNECT_FAILED');
    let message = String(error?.message || 'Não foi possível conectar à transmissão.');
    if (code === 'PREMIUM_REQUIRED') {
      message = 'O assinador padrão Euler exigiu um plano pago. O Tokio Connector é gratuito/open-source, mas seu assinador padrão depende do Euler. Para conexão sem esse serviço, será necessário um Signer alternativo compatível.';
    } else if (code === 'RATE_LIMITED') {
      message = 'Limite gratuito do assinador atingido. Aguarde e tente novamente mais tarde.';
    } else if (code === 'OFFLINE') {
      message = 'Esse perfil não está ao vivo agora. Inicie a LIVE e tente novamente.';
    } else if (code === 'ROOM_NOT_FOUND') {
      message = 'Não foi possível localizar uma LIVE para esse @nick. Confira o identificador e se a transmissão está pública.';
    }
    setStatus('error', `${code}: ${message}`.slice(0, 280));
    throw new Error(message);
  }
}

const MIME = {
  '.html': 'text/html; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.json': 'application/json; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.png': 'image/png',
  '.jpg': 'image/jpeg',
  '.jpeg': 'image/jpeg',
  '.webp': 'image/webp',
  '.mp3': 'audio/mpeg',
  '.m4a': 'audio/mp4',
  '.mp4': 'video/mp4',
  '.m4v': 'video/mp4',
  '.mov': 'video/quicktime',
  '.3gp': 'audio/3gpp',
  '.aac': 'audio/aac',
  '.ogg': 'audio/ogg',
  '.webm': 'audio/webm',
  '.wav': 'audio/wav',
  '.ico': 'image/x-icon'
};

const server = http.createServer(async (req, res) => {
  if (!applyCors(req, res)) return json(res, 403, { error: 'Origem não autorizada. Confira ALLOWED_ORIGINS no servidor.' });
  if (req.method === 'OPTIONS') {
    res.writeHead(204);
    return res.end();
  }

  let url;
  try { url = new URL(req.url || '/', `http://${req.headers.host || 'localhost'}`); }
  catch { return json(res, 400, { error: 'URL inválida.' }); }

  if (req.method === 'GET' && url.pathname === '/api/health') {
    return json(res, 200, {
      ok: true,
      status: liveStatus,
      username: liveUsername,
      roomId: liveRoomId,
      identifierType: liveIdentifierType,
      viewers: liveViewerCount,
      chatReceived: liveChatReceived,
      giftsReceived: liveGiftReceived,
      queuedComments: pendingChatEvents.length,
      queuedGifts: pendingGiftEvents.length,
      authMode: authMode(req),
      message: authMode(req) === 'misconfigured' ? 'Configure ADMIN_TOKEN nas variáveis do servidor para administrar uma conexão remota.' : ''
    });
  }

  if (req.method === 'POST' && url.pathname === '/api/audio/upload') {
    if (!isAuthorized(req)) {
      const status = !CONFIGURED_ADMIN_TOKEN && !isLoopback(req) ? 503 : 401;
      return json(res, status, { error: status === 503 ? 'Servidor remoto sem proteção configurada. Defina ADMIN_TOKEN.' : 'Chave de administração inválida.' });
    }
    if (!rateLimit(req, 'audio-upload')) return json(res, 429, { error: 'Muitos envios em sequência. Aguarde um minuto.' });
    const kind = String(req.headers['x-audio-kind'] || '');
    if (!['crab', 'deathbed'].includes(kind)) return json(res, 400, { error: 'Tipo de áudio inválido.' });
    const rawName = String(req.headers['x-audio-filename'] || 'audio.mp3');
    let originalName = 'audio.mp3';
    try { originalName = decodeURIComponent(rawName).slice(0, 180); } catch { return json(res, 400, { error: 'Nome de arquivo inválido.' }); }
    const extension = path.extname(originalName).toLowerCase();
    const allowed = new Set(['.mp3', '.m4a', '.wav', '.ogg', '.aac', '.webm', '.mp4', '.m4v', '.mov', '.3gp']);
    if (!allowed.has(extension)) return json(res, 415, { error: 'Formato não suportado. Use MP3, M4A, WAV, OGG, AAC, WEBM ou vídeo MP4/MOV/3GP do TikTok.' });
    const declaredLength = Number(req.headers['content-length'] || 0);
    const maxAudioBytes = 50 * 1024 * 1024;
    if (declaredLength > maxAudioBytes) return json(res, 413, { error: 'O arquivo deve ter no máximo 50 MB.' });
    try {
      const chunks = []; let total = 0;
      for await (const chunk of req) {
        total += chunk.length;
        if (total > maxAudioBytes) return json(res, 413, { error: 'O arquivo deve ter no máximo 50 MB.' });
        chunks.push(chunk);
      }
      if (!total) return json(res, 400, { error: 'O arquivo enviado está vazio.' });
      const directory = path.join(__dirname, 'assets', 'user-audio');
      await fs.promises.mkdir(directory, { recursive: true });
      const filename = `${kind}-${randomUUID()}${extension}`;
      await fs.promises.writeFile(path.join(directory, filename), Buffer.concat(chunks), { flag: 'wx' });
      return json(res, 201, { ok: true, kind, name: originalName, url: `/assets/user-audio/${filename}`, size: total });
    } catch (error) {
      console.warn('Upload de áudio falhou:', error);
      return json(res, 500, { error: 'Não foi possível salvar o áudio no servidor.' });
    }
  }

  if (req.method === 'GET' && url.pathname === '/api/fish-audio/status') {
    return json(res, 200, {
      configured: Boolean(FISH_AUDIO_API_KEY),
      model: FISH_AUDIO_MODEL,
      defaultVoiceId: FISH_DEFAULT_VOICE_ID,
      provider: 'Fish Audio'
    });
  }

  if (req.method === 'POST' && url.pathname === '/api/fish-audio/speech') {
    if (!isAuthorized(req)) {
      const status = !CONFIGURED_ADMIN_TOKEN && !isLoopback(req) ? 503 : 401;
      const message = status === 503
        ? 'Servidor remoto sem proteção configurada. Defina ADMIN_TOKEN nas variáveis do host.'
        : 'Chave administrativa inválida.';
      return json(res, status, { error: message });
    }
    if (!FISH_AUDIO_API_KEY) return json(res, 503, { error: 'Fish Audio não configurado. Adicione FISH_AUDIO_API_KEY ao arquivo .env e reinicie o servidor.' });
    if (!rateLimit(req, 'fish-audio-speech')) return json(res, 429, { error: 'Muitas narrações em sequência. Aguarde um minuto.' });
    try {
      const body = await readJson(req);
      const voiceId = String(body.voiceId || FISH_DEFAULT_VOICE_ID).trim();
      const speech = String(body.text || '').trim();
      if (!/^[A-Za-z0-9_-]{20,80}$/.test(voiceId)) return json(res, 400, { error: 'Voice ID do Fish Audio inválido.' });
      if (!speech || speech.length > 240) return json(res, 400, { error: 'O texto da narração deve ter entre 1 e 240 caracteres.' });

      const upstream = await fetch('https://api.fish.audio/v1/tts', {
        method: 'POST',
        headers: {
          'Authorization': `Bearer ${FISH_AUDIO_API_KEY}`,
          'Content-Type': 'application/json',
          'Accept': 'audio/mpeg',
          'model': FISH_AUDIO_MODEL
        },
        body: JSON.stringify({ text: speech, reference_id: voiceId, format: 'mp3' }),
        signal: AbortSignal.timeout(30000)
      });
      if (!upstream.ok) {
        let detail = 'O Fish Audio recusou a solicitação.';
        try {
          const payload = await upstream.json();
          detail = String(payload?.detail?.message || payload?.detail?.status || payload?.message || payload?.error || detail).slice(0, 240);
        } catch {}
        const status = upstream.status === 401 || upstream.status === 403 ? 401 : upstream.status === 429 ? 429 : upstream.status >= 500 ? 502 : 400;
        return json(res, status, { error: detail });
      }
      const audio = Buffer.from(await upstream.arrayBuffer());
      if (!audio.length || audio.length > 8 * 1024 * 1024) return json(res, 502, { error: 'A resposta de áudio está vazia ou é grande demais.' });
      res.writeHead(200, {
        'content-type': 'audio/mpeg',
        'content-length': String(audio.length),
        'cache-control': 'no-store',
        'x-content-type-options': 'nosniff'
      });
      return res.end(audio);
    } catch (error) {
      const message = error?.name === 'TimeoutError'
        ? 'Fish Audio demorou demais para responder. Tente novamente.'
        : String(error?.message || 'Falha ao gerar a narração no Fish Audio.').slice(0, 240);
      return json(res, 502, { error: message });
    }
  }

  if (req.method === 'POST' && (url.pathname === '/api/live/connect' || url.pathname === '/api/live/disconnect')) {
    if (!isAuthorized(req)) {
      const status = !CONFIGURED_ADMIN_TOKEN && !isLoopback(req) ? 503 : 401;
      const message = status === 503
        ? 'Servidor remoto sem proteção configurada. Defina ADMIN_TOKEN nas variáveis de ambiente do host.'
        : 'Chave de administração inválida.';
      return json(res, status, { error: message });
    }
    if (!rateLimit(req, 'live-control')) return json(res, 429, { error: 'Muitas solicitações. Aguarde um minuto e tente novamente.' });

    if (url.pathname === '/api/live/disconnect') {
      await disconnectLive();
      return json(res, 200, { ok: true, status: liveStatus });
    }

    try {
      const body = await readJson(req);
      const identifier = body.identifier ?? body.username;
      const identifierType = body.identifierType || 'username';
      const result = await connectLive(identifier, identifierType);
      return json(res, 200, { ok: true, status: liveStatus, ...result });
    } catch (error) {
      return json(res, 400, { error: String(error?.message || 'Erro ao conectar.') });
    }
  }

  if (req.method !== 'GET' && req.method !== 'HEAD') return json(res, 405, { error: 'Método não permitido.' });
  let pathname;
  try { pathname = decodeURIComponent(url.pathname); }
  catch { return json(res, 400, { error: 'Caminho inválido.' }); }
  if (pathname === '/') pathname = '/index.html';
  // Never expose dotfiles such as .env, .git, or project configuration over HTTP.
  if (pathname.split('/').some(segment => segment.startsWith('.'))) {
    return json(res, 403, { error: 'Acesso negado.' });
  }
  const filePath = path.resolve(__dirname, `.${pathname}`);
  if (!filePath.startsWith(__dirname + path.sep) && filePath !== path.join(__dirname, 'index.html')) {
    return json(res, 403, { error: 'Acesso negado.' });
  }
  fs.stat(filePath, (error, stats) => {
    if (error || !stats.isFile()) return json(res, 404, { error: 'Arquivo não encontrado.' });
    const headers = {
      'content-type': MIME[path.extname(filePath)] || 'application/octet-stream',
      'x-content-type-options': 'nosniff',
      'accept-ranges': 'bytes',
      'cache-control': path.basename(filePath) === 'index.html' ? 'no-cache' : 'public, max-age=3600'
    };
    const range = String(req.headers.range || '');
    if (range) {
      const match = /^bytes=(\d*)-(\d*)$/.exec(range);
      if (!match) { res.writeHead(416, { 'content-range': `bytes */${stats.size}` }); return res.end(); }
      const hasStart = match[1] !== '';
      const start = hasStart ? Number(match[1]) : Math.max(0, stats.size - Number(match[2] || 0));
      const requestedEnd = hasStart && match[2] ? Number(match[2]) : stats.size - 1;
      const end = Math.min(requestedEnd, stats.size - 1);
      if (!Number.isSafeInteger(start) || !Number.isSafeInteger(end) || start < 0 || start > end || start >= stats.size) {
        res.writeHead(416, { 'content-range': `bytes */${stats.size}` }); return res.end();
      }
      headers['content-length'] = end - start + 1;
      headers['content-range'] = `bytes ${start}-${end}/${stats.size}`;
      res.writeHead(206, headers);
      if (req.method === 'HEAD') return res.end();
      return fs.createReadStream(filePath, { start, end }).pipe(res);
    }
    headers['content-length'] = stats.size;
    res.writeHead(200, headers);
    if (req.method === 'HEAD') return res.end();
    fs.createReadStream(filePath).pipe(res);
  });
});

const wss = new WebSocketServer({ noServer: true, maxPayload: 64 * 1024 });
server.on('upgrade', (req, socket, head) => {
  let url;
  try { url = new URL(req.url || '/', `http://${req.headers.host || 'localhost'}`); }
  catch { socket.destroy(); return; }
  if (url.pathname !== '/ws') { socket.destroy(); return; }
  const origin = req.headers.origin;
  if (origin && !ALLOWED_ORIGINS.has(String(origin))) { socket.destroy(); return; }
  wss.handleUpgrade(req, socket, head, ws => wss.emit('connection', ws, req));
});
wss.on('connection', socket => {
  clients.add(socket);
  socket.send(JSON.stringify(statusMessage()));
  flushLiveEvents();
  socket.on('close', () => clients.delete(socket));
  socket.on('error', () => clients.delete(socket));
});

server.listen(PORT, HOST, () => {
  console.log(`Tik.io backend iniciado na porta ${PORT}.`);
  console.log('Health check: /api/health');
  if (CONFIGURED_ADMIN_TOKEN) {
    console.log('ADMIN_TOKEN está configurado. Insira essa mesma chave no painel do Tik.io.');
  } else {
    console.log('Modo local: conexão administrativa sem chave é permitida somente pelo próprio dispositivo (localhost).');
    console.log('Para hospedagem pública, defina ADMIN_TOKEN nas variáveis de ambiente do servidor.');
  }
});

async function shutdown() {
  await disconnectLive();
  for (const socket of clients) socket.close(1001, 'Servidor encerrando');
  server.close(() => process.exit(0));
  setTimeout(() => process.exit(0), 3000).unref();
}
process.on('SIGINT', shutdown);
process.on('SIGTERM', shutdown);
