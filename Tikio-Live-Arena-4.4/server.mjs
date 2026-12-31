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
const ALLOWED_ORIGINS = new Set(
  String(process.env.ALLOWED_ORIGINS || 'http://localhost:3000,http://127.0.0.1:3000')
    .split(',').map(origin => origin.trim()).filter(Boolean)
);
const rateBuckets = new Map();
const sessions = new Map();
const CLIENT_ID_RE = /^[a-f0-9-]{36}$/i;
function getClientId(req, url) {
  const value = String(req.headers['x-tikio-client-id'] || url?.searchParams?.get('clientId') || '').trim();
  return CLIENT_ID_RE.test(value) ? value : '';
}
function getSession(clientId, create = true) {
  if (!CLIENT_ID_RE.test(String(clientId || ''))) return null;
  let session = sessions.get(clientId);
  if (!session && create) {
    session = { clientId, clients: new Set(), liveConnection: null, ownerToken: null, liveIdentifier: '', liveIdentifierType: '', liveUsername: '', liveRoomId: '', liveStatus: 'idle', lastError: '', liveViewerCount: 0, liveChatReceived: 0, liveGiftReceived: 0, pendingGiftEvents: [], pendingChatEvents: [], lastAccess: Date.now() };
    sessions.set(clientId, session);
  }
  if (session) session.lastAccess = Date.now();
  return session || null;
}
function getRequestSession(req, url, create = true) {
  const clientId = getClientId(req, url);
  return clientId ? getSession(clientId, create) : null;
}
function safeTokenMatch(expectedValue, suppliedValue) {
  const expected = Buffer.from(String(expectedValue || ''));
  const supplied = Buffer.from(String(suppliedValue || ''));
  return Boolean(expected.length && supplied.length === expected.length && timingSafeEqual(supplied, expected));
}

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
  res.setHeader('Access-Control-Allow-Headers', 'Content-Type, X-Tikio-Client-Id, X-Live-Owner-Token, X-Audio-Kind, X-Audio-Filename, X-Provider-Api-Key');
  res.setHeader('Access-Control-Max-Age', '86400');
  return true;
}

function isLiveOwnerAuthorized(req, session) {
  return Boolean(session && safeTokenMatch(session.ownerToken, req.headers['x-live-owner-token']));
}
function statusMessage(session) {
  return { type: 'status', status: session.liveStatus, username: session.liveUsername, viewers: session.liveViewerCount, message: String(session.lastError || '').slice(0, 160) };
}
function broadcast(session, data) {
  if (!session) return;
  const raw = JSON.stringify(data);
  for (const socket of session.clients) if (socket.readyState === WebSocket.OPEN && socket.bufferedAmount < 768 * 1024) socket.send(raw);
}
function queueLiveEvent(session, event) {
  if (!session || !event) return;
  const queue = event.type === 'gift' ? session.pendingGiftEvents : session.pendingChatEvents;
  const max = event.type === 'gift' ? 240 : 1500;
  if (queue.length >= max) queue.shift();
  queue.push({ ...event, _queuedAt: Date.now() });
}
function flushLiveEvents(session) {
  if (!session) return;
  const giftsQueue = session.pendingGiftEvents, chatQueue = session.pendingChatEvents;
  if (!giftsQueue.length && !chatQueue.length) return;
  if (!session.clients.size) {
    const cutoff = Date.now() - 30000;
    while (giftsQueue.length && giftsQueue[0]._queuedAt < cutoff) giftsQueue.shift();
    while (chatQueue.length && chatQueue[0]._queuedAt < cutoff) chatQueue.shift();
    return;
  }
  const batch = giftsQueue.splice(0, 30).concat(chatQueue.splice(0, 14));
  const raw = JSON.stringify({ type: 'events', events: batch });
  for (const socket of session.clients) if (socket.readyState === WebSocket.OPEN && socket.bufferedAmount < 768 * 1024) socket.send(raw);
}
const eventFlushTimer = setInterval(() => { for (const session of sessions.values()) flushLiveEvents(session); }, 50);
eventFlushTimer.unref?.();
const sessionCleanupTimer = setInterval(() => {
  const cutoff = Date.now() - 4 * 60 * 60 * 1000;
  for (const [id, session] of sessions) if (!session.liveConnection && !session.clients.size && session.lastAccess < cutoff) sessions.delete(id);
}, 15 * 60 * 1000);
sessionCleanupTimer.unref?.();
function setStatus(session, status, message = '') {
  session.liveStatus = status; session.lastError = message; session.lastAccess = Date.now();
  broadcast(session, statusMessage(session));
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
  const username = String(u.nickname || u.displayName || u.display_name || u.displayId || u.display_id || u.uniqueId || u.unique_id || fallback.nickname || fallback.displayName || fallback.display_name || fallback.displayId || fallback.display_id || fallback.uniqueId || 'Espectador').slice(0, 50);
  const detectedId = String(u.uniqueId || u.unique_id || u.displayId || u.display_id || u.userId || u.user_id || u.id || u.secUid || u.sec_uid || u.openId || u.open_id || u.uid || u.shortId || u.short_id || fallback.uniqueId || fallback.unique_id || fallback.displayId || fallback.display_id || fallback.userId || fallback.user_id || fallback.id || fallback.secUid || fallback.sec_uid || fallback.openId || fallback.open_id || '');
  const safeName = username.trim().toLowerCase().replace(/[^a-z0-9._-]+/g, '_').slice(0, 72);
  const uniqueId = detectedId || (safeName && safeName !== 'espectador' ? `name:${safeName}` : '');
  const candidates = [
    u.avatarLarger?.urlList, u.avatarLarger?.url_list, u.avatarLarger, u.avatar_larger?.urlList, u.avatar_larger?.url_list, u.avatar_larger,
    u.profilePictureUrls, u.profile_picture_urls, u.profilePictureUrl, u.profile_picture_url,
    u.userDetails?.profilePictureUrls, u.user_details?.profile_picture_urls,
    u.avatarMedium?.urlList, u.avatarMedium?.url_list, u.avatarMedium, u.avatar_medium?.urlList, u.avatar_medium?.url_list, u.avatar_medium,
    u.profilePicture, u.profile_picture, u.avatarUrl, u.avatar_url,
    u.avatarThumb?.urlList, u.avatarThumb?.url_list, u.avatarThumb, u.avatar_thumb?.urlList, u.avatar_thumb?.url_list, u.avatar_thumb,
    fallback.avatarLarger?.urlList, fallback.avatarLarger?.url_list, fallback.avatarLarger,
    fallback.profilePictureUrls, fallback.profile_picture_urls, fallback.profilePictureUrl, fallback.profile_picture_url,
    fallback.userDetails?.profilePictureUrls, fallback.user_details?.profile_picture_urls,
    fallback.avatarMedium?.urlList, fallback.avatarMedium?.url_list, fallback.avatarMedium,
    fallback.profilePicture, fallback.profile_picture, fallback.avatarUrl, fallback.avatar_url,
    fallback.avatarThumb?.urlList, fallback.avatarThumb?.url_list, fallback.avatarThumb,
    u.avatar, fallback.avatar, u, fallback
  ];
  let avatar = '';
  for (const candidate of candidates) { avatar = firstImageUrl(candidate); if (avatar) break; }
  return { uniqueId: uniqueId.slice(0, 100), username, avatar: avatar.slice(0, 500) };
}

async function disconnectLive(session) {
  const old = session.liveConnection;
  session.liveConnection = null;
  session.liveIdentifier = ''; session.liveIdentifierType = ''; session.liveUsername = ''; session.liveRoomId = '';
  session.liveViewerCount = 0; session.liveChatReceived = 0; session.liveGiftReceived = 0;
  session.pendingGiftEvents.length = 0; session.pendingChatEvents.length = 0;
  if (old) { try { await old.disconnect(); } catch (error) { console.warn('Erro ao encerrar conexão:', error?.message || error); } }
  setStatus(session, 'idle');
}

async function connectLive(session, rawIdentifier, identifierType) {
  const target = parseLiveIdentifier(rawIdentifier, identifierType);
  if (session.liveConnection) await disconnectLive(session);
  session.liveIdentifier = target.value; session.liveIdentifierType = target.type;
  session.liveUsername = target.username || 'Live por ID'; session.liveRoomId = target.roomId || '';
  session.liveViewerCount = 0; session.liveChatReceived = 0; session.liveGiftReceived = 0;
  session.pendingGiftEvents.length = 0; session.pendingChatEvents.length = 0;
  setStatus(session, 'connecting');
  const connection = new TikTokLiveConnection(target.username || 'room', { ...(target.roomId ? { roomId: target.roomId } : {}), processInitialData: true, reconnect: { maxAttempts: 10, maxDelayMs: 60_000 } });
  session.liveConnection = connection;
  connection.on('chat', event => {
    if (session.liveConnection !== connection) return;
    const user = userData(event?.user, event), text = String(event?.content || event?.text || event?.comment || '').slice(0, 300);
    if (!user.uniqueId || !text.trim()) return;
    session.liveChatReceived++; queueLiveEvent(session, { type: 'comment', ...user, text });
  });
  connection.on('emote', event => {
    if (session.liveConnection !== connection) return;
    const user = userData(event?.user, event); if (!user.uniqueId) return;
    const emotes = Array.isArray(event?.emoteList) ? event.emoteList : [];
    const text = emotes.map(item => String(item?.name || item?.emoteId || item?.id || '🎭')).join(' ').slice(0, 120) || '🎭';
    session.liveChatReceived++; queueLiveEvent(session, { type: 'comment', ...user, text });
  });
  connection.on('roomUser', event => {
    if (session.liveConnection !== connection) return;
    const total = Number(event?.total ?? event?.totalUser ?? event?.viewerCount ?? 0);
    if (Number.isFinite(total) && total >= 0) { session.liveViewerCount = Math.min(100000000, Math.floor(total)); broadcast(session, { type: 'audience', viewers: session.liveViewerCount }); }
  });
  connection.on('member', event => {
    if (session.liveConnection !== connection) return;
    const total = Number(event?.memberCount ?? event?.total ?? 0);
    if (Number.isFinite(total) && total > 0) { session.liveViewerCount = Math.min(100000000, Math.floor(total)); broadcast(session, { type: 'audience', viewers: session.liveViewerCount }); }
  });
  connection.on('gift', event => {
    if (session.liveConnection !== connection) return;
    const streakable = Boolean(event?.gift?.streakable ?? event?.gift?.repeatable ?? event?.gift?.isStreakable ?? event?.streakable ?? event?.repeatable ?? event?.isStreakable ?? false);
    if (streakable && !isStreakEnd(event)) return;
    const user = userData(event?.user, event); if (!user.uniqueId) return;
    const giftObject = event?.gift && typeof event.gift === 'object' ? event.gift : {};
    const gift = String(giftObject?.name || giftObject?.giftName || giftObject?.title || event?.giftName || event?.extendedGiftInfo?.name || event?.giftInfo?.name || (event?.giftId || giftObject?.id ? `Presente #${event?.giftId || giftObject?.id}` : 'Presente')).trim().slice(0, 80);
    const giftId = String(event?.giftId || giftObject?.giftId || giftObject?.id || '').slice(0, 40);
    const giftImageValue = giftObject?.image || giftObject?.imageUrl || giftObject?.icon || giftObject?.imageInfo || event?.giftImage || event?.giftImageUrl || event?.extendedGiftInfo?.image;
    const giftImage = firstImageUrl(giftImageValue), safeGiftImage = /^https:\/\//i.test(giftImage) ? giftImage.slice(0, 500) : '';
    const repeat = Math.max(1, Math.min(99, Number(event?.repeatCount ?? event?.repeat ?? giftObject?.repeatCount ?? 1)));
    session.liveGiftReceived++; queueLiveEvent(session, { type: 'gift', ...user, gift, giftId, giftImage: safeGiftImage, repeat });
  });
  connection.on('connected', event => {
    if (session.liveConnection !== connection) return;
    session.liveRoomId = String(event?.roomId || connection.roomId || session.liveRoomId || ''); setStatus(session, 'connected');
  });
  connection.on('reconnecting', event => {
    if (session.liveConnection === connection) setStatus(session, 'connecting', `Reconectando à LIVE (tentativa ${event?.attempt || '?'})...`);
  });
  connection.on('disconnected', event => {
    if (session.liveConnection !== connection) return;
    if (event?.willReconnect) { setStatus(session, 'connecting', 'Conexão interrompida; tentando reconectar automaticamente.'); return; }
    session.liveConnection = null; setStatus(session, 'error', String(event?.reason || 'A conexão foi encerrada.').slice(0, 220));
  });
  connection.on('streamEnd', event => {
    if (session.liveConnection !== connection) return;
    session.liveConnection = null; setStatus(session, 'error', event?.action === 'suspended' ? 'A transmissão foi suspensa.' : 'A transmissão terminou.');
  });
  connection.on('error', error => {
    const code = String(error?.code || 'CONNECTOR_ERROR'); let message = String(error?.message || 'Erro recebido do Tokio Connector.');
    if (code === 'PREMIUM_REQUIRED') message = 'O assinador Euler recusou esta conexão por exigir um plano pago. O Tokio Connector é open-source, mas o assinador padrão ainda usa o serviço Euler; é necessário configurar outro Signer compatível para eliminar essa dependência.';
    else if (code === 'RATE_LIMITED') message = 'Limite temporário do assinador atingido. Aguarde antes de tentar novamente.';
    console.error(`Tokio Connector [${code}]:`, message);
    if (session.liveConnection === connection && session.liveStatus !== 'connected') setStatus(session, 'error', message.slice(0, 260));
  });
  try {
    const result = await connection.connect();
    if (session.liveConnection === connection) { session.liveRoomId = String(result?.roomId || connection.roomId || session.liveRoomId || ''); setStatus(session, 'connected'); }
    return { identifier: target.value, identifierType: target.type, username: session.liveUsername, roomId: session.liveRoomId };
  } catch (error) {
    if (session.liveConnection === connection) session.liveConnection = null;
    const code = String(error?.code || 'CONNECT_FAILED'); let message = String(error?.message || 'Não foi possível conectar à transmissão.');
    if (code === 'PREMIUM_REQUIRED') message = 'O assinador padrão Euler exigiu um plano pago. O Tokio Connector é gratuito/open-source, mas seu assinador padrão depende do Euler. Para conexão sem esse serviço, será necessário um Signer alternativo compatível.';
    else if (code === 'RATE_LIMITED') message = 'Limite gratuito do assinador atingido. Aguarde e tente novamente mais tarde.';
    else if (code === 'OFFLINE') message = 'Esse perfil não está ao vivo agora. Inicie a LIVE e tente novamente.';
    else if (code === 'ROOM_NOT_FOUND') message = 'Não foi possível localizar uma LIVE para esse @nick. Confira o identificador e se a transmissão está pública.';
    setStatus(session, 'error', `${code}: ${message}`.slice(0, 280)); throw new Error(message);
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

  const clientId = getClientId(req, url);
  const session = clientId ? getSession(clientId) : null;

  if (req.method === 'POST' && url.pathname === '/api/session') {
    if (!session) return json(res, 400, { error: 'Identificador local do dispositivo inválido.' });
    if (!rateLimit(req, 'session-init')) return json(res, 429, { error: 'Muitas tentativas para iniciar a sessão local.' });
    const supplied = String(req.headers['x-live-owner-token'] || '');
    if (session.ownerToken && !safeTokenMatch(session.ownerToken, supplied)) return json(res, 403, { error: 'Esta sessão local já está vinculada a outro token.' });
    if (!session.ownerToken) session.ownerToken = supplied || randomUUID();
    return json(res, 200, { ok: true, ownerToken: session.ownerToken });
  }

  if (req.method === 'GET' && url.pathname === '/api/health') {
    if (!session) return json(res, 200, { ok: true });
    return json(res, 200, { ok: true, status: session.liveStatus, username: session.liveUsername, viewers: session.liveViewerCount });
  }

  if (req.method === 'POST' && url.pathname === '/api/audio/upload') {
    if (!session || !isLiveOwnerAuthorized(req, session)) {
      return json(res, 403, { error: 'Este recurso só pode ser usado pelo dono desta sessão neste dispositivo.' });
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

  if (req.method === 'GET' && (url.pathname === '/api/voice/status' || url.pathname === '/api/fish-audio/status')) {
    return json(res, 200, { providers: { fishAudio: { serverConfigured: Boolean(FISH_AUDIO_API_KEY), model: FISH_AUDIO_MODEL, defaultVoiceId: FISH_DEFAULT_VOICE_ID }, elevenLabs: { supported: true }, hume: { supported: false, retired: true, retiredAt: '2026-11-13' } } });
  }

  if (req.method === 'POST' && (url.pathname === '/api/voice/speech' || url.pathname === '/api/fish-audio/speech')) {
    if (!session || !isLiveOwnerAuthorized(req, session)) return json(res, 403, { error: 'Inicie ou recupere a sessão deste dispositivo antes de gerar a narração.' });
    if (!rateLimit(req, 'voice-speech')) return json(res, 429, { error: 'Muitas narrações em sequência. Aguarde um minuto.' });
    try {
      const body = await readJson(req);
      const provider = String(body.provider || (url.pathname.endsWith('/fish-audio/speech') ? 'fish' : '')).toLowerCase();
      const voiceId = String(body.voiceId || (provider === 'fish' ? FISH_DEFAULT_VOICE_ID : '')).trim();
      const speech = String(body.text || '').trim();
      const suppliedKey = String(req.headers['x-provider-api-key'] || '').trim();
      if (!speech || speech.length > 240) return json(res, 400, { error: 'O texto da narração deve ter entre 1 e 240 caracteres.' });
      if (suppliedKey.length > 300) return json(res, 400, { error: 'A chave do provedor excede o tamanho permitido.' });
      let upstream, providerName;
      if (provider === 'fish') {
        const apiKey = suppliedKey || FISH_AUDIO_API_KEY;
        if (!apiKey) return json(res, 503, { error: 'Fish Audio não configurado neste dispositivo. Salve sua API key no painel de Áudio / Voz.' });
        if (!/^[A-Za-z0-9_-]{20,80}$/.test(voiceId)) return json(res, 400, { error: 'Voice ID do Fish Audio inválido.' });
        providerName = 'Fish Audio';
        upstream = await fetch('https://api.fish.audio/v1/tts', { method: 'POST', headers: { 'Authorization': `Bearer ${apiKey}`, 'Content-Type': 'application/json', 'Accept': 'audio/mpeg', 'model': FISH_AUDIO_MODEL }, body: JSON.stringify({ text: speech, reference_id: voiceId, format: 'mp3' }), signal: AbortSignal.timeout(30000) });
      } else if (provider === 'elevenlabs') {
        if (!suppliedKey) return json(res, 503, { error: 'Salve sua API key da ElevenLabs nas configurações locais de Áudio / Voz.' });
        if (!/^[A-Za-z0-9_-]{8,100}$/.test(voiceId)) return json(res, 400, { error: 'Informe um Voice ID válido da ElevenLabs.' });
        providerName = 'ElevenLabs';
        upstream = await fetch(`https://api.elevenlabs.io/v1/text-to-speech/${encodeURIComponent(voiceId)}?output_format=mp3_44100_128`, { method: 'POST', headers: { 'xi-api-key': suppliedKey, 'Content-Type': 'application/json', 'Accept': 'audio/mpeg' }, body: JSON.stringify({ text: speech, model_id: 'eleven_multilingual_v2' }), signal: AbortSignal.timeout(30000) });
      } else if (provider === 'hume') {
        return json(res, 410, { error: 'Hume AI encerrou as APIs hosted de voz Octave TTS e EVI em 13 de novembro de 2026. Este provedor não está disponível.' });
      } else {
        return json(res, 400, { error: 'Provedor de voz inválido. Escolha Fish Audio ou ElevenLabs.' });
      }
      if (!upstream.ok) {
        let detail = `${providerName} recusou a solicitação (HTTP ${upstream.status}).`;
        try { const payload = await upstream.json(); detail = String(payload?.detail?.message || payload?.detail?.status || payload?.message || payload?.error || detail).slice(0, 240); } catch {}
        const status = upstream.status === 401 || upstream.status === 403 ? 401 : upstream.status === 429 ? 429 : upstream.status >= 500 ? 502 : 400;
        return json(res, status, { error: detail });
      }
      const audio = Buffer.from(await upstream.arrayBuffer());
      if (!audio.length || audio.length > 8 * 1024 * 1024) return json(res, 502, { error: 'A resposta de áudio está vazia ou é grande demais.' });
      res.writeHead(200, { 'content-type': 'audio/mpeg', 'content-length': String(audio.length), 'cache-control': 'no-store', 'x-content-type-options': 'nosniff' });
      return res.end(audio);
    } catch (error) {
      const message = error?.name === 'TimeoutError' ? 'O provedor de voz demorou demais para responder. Tente novamente.' : String(error?.message || 'Falha ao gerar a narração.').slice(0, 240);
      return json(res, 502, { error: message });
    }
  }
  if (req.method === 'POST' && (url.pathname === '/api/live/connect' || url.pathname === '/api/live/disconnect')) {
    if (!session) return json(res, 400, { error: 'Sessão local ausente. Recarregue o Tik.io neste dispositivo.' });
    if (!rateLimit(req, 'live-control')) return json(res, 429, { error: 'Muitas solicitações. Aguarde um minuto e tente novamente.' });
    if (!isLiveOwnerAuthorized(req, session)) return json(res, 403, { error: 'Sessão não autorizada neste dispositivo. Recarregue a página e tente novamente.' });
    if (url.pathname === '/api/live/disconnect') { await disconnectLive(session); return json(res, 200, { ok: true, status: session.liveStatus }); }
    try {
      const body = await readJson(req);
      const identifier = body.identifier ?? body.username;
      const identifierType = body.identifierType || 'username';
      const result = await connectLive(session, identifier, identifierType);
      return json(res, 200, { ok: true, status: session.liveStatus, ...result, ownerToken: session.ownerToken });
    } catch (error) { return json(res, 400, { error: String(error?.message || 'Erro ao conectar.') }); }
  }
  if (req.method !== 'GET' && req.method !== 'HEAD') return json(res, 405, { error: 'Método não permitido.' });
  let pathname;
  try { pathname = decodeURIComponent(url.pathname); }
  catch { return json(res, 400, { error: 'Caminho inválido.' }); }
  if (pathname === '/') pathname = '/index.html';
  if (pathname.split('/').some(segment => segment.startsWith('.'))) {
    return json(res, 403, { error: 'Acesso negado.' });
  }
  const publicPage = pathname === '/index.html' || pathname === '/retro.css';
  const publicAsset = pathname.startsWith('/assets/');
  if (!publicPage && !publicAsset) return json(res, 404, { error: 'Recurso não encontrado.' });
  const filePath = path.resolve(__dirname, `.${pathname}`);
  const assetRoot = path.resolve(__dirname, 'assets') + path.sep;
  if (!filePath.startsWith(__dirname + path.sep) || (publicAsset && !filePath.startsWith(assetRoot))) {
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
  try { url = new URL(req.url || '/', `http://${req.headers.host || 'localhost'}`); } catch { socket.destroy(); return; }
  if (url.pathname !== '/ws') { socket.destroy(); return; }
  const origin = req.headers.origin;
  if (origin && !ALLOWED_ORIGINS.has(String(origin))) { socket.destroy(); return; }
  const clientId = getClientId(req, url);
  if (!clientId) { socket.destroy(); return; }
  wss.handleUpgrade(req, socket, head, ws => wss.emit('connection', ws, getSession(clientId)));
});
wss.on('connection', (socket, session) => {
  if (!session) { socket.close(1008, 'Sessão local inválida'); return; }
  session.clients.add(socket); session.lastAccess = Date.now();
  socket.send(JSON.stringify(statusMessage(session))); flushLiveEvents(session);
  socket.on('close', () => { session.clients.delete(socket); session.lastAccess = Date.now(); });
  socket.on('error', () => { session.clients.delete(socket); session.lastAccess = Date.now(); });
});
server.listen(PORT, HOST, () => {
  console.log(`Tik.io backend iniciado na porta ${PORT}.`);
  console.log('Health check: /api/health');
  console.log('Sessões públicas ativas: o streamer que conecta recebe um token privado para controlar sua LIVE.');
});

async function shutdown() {
  for (const session of sessions.values()) await disconnectLive(session);
  for (const session of sessions.values()) for (const socket of session.clients) socket.close(1001, 'Servidor encerrando');
  server.close(() => process.exit(0));
  setTimeout(() => process.exit(0), 3000).unref();
}
process.on('SIGINT', shutdown);
process.on('SIGTERM', shutdown);
