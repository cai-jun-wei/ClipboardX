/**
 * ClipboardX 同步中转（Cloudflare Worker + Durable Object）
 *
 * 一个匹配码对应一个 Room（Durable Object）。同一匹配码下的所有设备共享一份
 * 剪贴板历史，新内容通过 WebSocket 实时推送。不需要登录，匹配码就是唯一凭据，
 * 所以匹配码要足够长、不要外传。数据不加密，按用户要求保持最简实现。
 *
 * HTTP 接口（{code} 为匹配码）：
 *   POST /api/pair                          生成一个新的匹配码
 *   GET  /api/rooms/{code}/items?since=&limit=  拉取历史（只含元数据和文字）
 *   POST /api/rooms/{code}/items            发送文字：JSON {device, device_name, text}
 *                                           发送图片：原始字节，Content-Type: image/*，
 *                                           头部 X-Device / X-Device-Name（URL 编码）
 *   GET  /api/rooms/{code}/items/{id}/image 下载图片
 *   DELETE /api/rooms/{code}/items          清空该匹配码的全部记录
 *   GET  /api/rooms/{code}/ws?device=       WebSocket，服务器推送 {type:"item", item}
 */

export interface Env {
  ROOMS: DurableObjectNamespace;
}

const CODE_ALPHABET = 'ABCDEFGHJKMNPQRSTUVWXYZ23456789';
const CODE_RE = /^[A-Z2-9]{6,16}$/;
const MAX_TEXT_BYTES = 256 * 1024;
const MAX_IMAGE_BYTES = 10 * 1024 * 1024;
const CHUNK_BYTES = 1024 * 1024; // SQLite 单个 BLOB 上限 2MB，按 1MB 分片
const KEEP_ITEMS = 100;

const CORS: Record<string, string> = {
  'Access-Control-Allow-Origin': '*',
  'Access-Control-Allow-Methods': 'GET,POST,DELETE,OPTIONS',
  'Access-Control-Allow-Headers': 'Content-Type,X-Device,X-Device-Name',
};

function json(data: unknown, status = 200): Response {
  return new Response(JSON.stringify(data), {
    status,
    headers: { 'Content-Type': 'application/json; charset=utf-8', ...CORS },
  });
}

function error(status: number, message: string): Response {
  return json({ error: message }, status);
}

export function normalizeCode(raw: string): string {
  return decodeURIComponent(raw).toUpperCase().replace(/[\s-]/g, '');
}

function newCode(len = 8): string {
  const bytes = new Uint8Array(len);
  crypto.getRandomValues(bytes);
  let s = '';
  for (const b of bytes) s += CODE_ALPHABET[b % CODE_ALPHABET.length];
  return s;
}

export default {
  async fetch(req: Request, env: Env): Promise<Response> {
    if (req.method === 'OPTIONS') return new Response(null, { headers: CORS });
    const url = new URL(req.url);
    const parts = url.pathname.split('/').filter(Boolean);

    if (parts.length === 0) {
      return new Response('ClipboardX sync relay is running.\n', { headers: CORS });
    }
    if (parts[0] !== 'api') return error(404, 'not found');

    if (parts[1] === 'pair' && req.method === 'POST') {
      return json({ code: newCode() });
    }

    if (parts[1] === 'rooms' && parts[2]) {
      const code = normalizeCode(parts[2]);
      if (!CODE_RE.test(code)) return error(400, 'invalid pairing code');
      const stub = env.ROOMS.get(env.ROOMS.idFromName(code));
      // 把匹配码之后的路径交给 Room 处理
      const inner = new URL(req.url);
      inner.pathname = '/' + parts.slice(3).join('/');
      return stub.fetch(new Request(inner.toString(), req));
    }
    return error(404, 'not found');
  },
};

interface ItemRow {
  id: number;
  kind: string;
  text: string | null;
  mime: string | null;
  size: number;
  device: string;
  device_name: string;
  created_at: number;
  [key: string]: SqlStorageValue;
}

function toItem(r: ItemRow) {
  return {
    id: r.id,
    kind: r.kind,
    text: r.text,
    mime: r.mime,
    size: r.size,
    device: r.device,
    device_name: r.device_name,
    created_at: r.created_at,
  };
}

export class Room {
  private sql: SqlStorage;

  constructor(
    private state: DurableObjectState,
    _env: Env,
  ) {
    this.sql = state.storage.sql;
    this.sql.exec(`CREATE TABLE IF NOT EXISTS items (
      id INTEGER PRIMARY KEY AUTOINCREMENT,
      kind TEXT NOT NULL,
      text TEXT,
      mime TEXT,
      size INTEGER NOT NULL,
      device TEXT NOT NULL,
      device_name TEXT NOT NULL,
      created_at INTEGER NOT NULL
    )`);
    this.sql.exec(`CREATE TABLE IF NOT EXISTS chunks (
      item_id INTEGER NOT NULL,
      idx INTEGER NOT NULL,
      data BLOB NOT NULL,
      PRIMARY KEY (item_id, idx)
    )`);
    // 客户端发 "ping" 时直接回 "pong"，不唤醒 DO，也不计费
    state.setWebSocketAutoResponse(new WebSocketRequestResponsePair('ping', 'pong'));
  }

  async fetch(req: Request): Promise<Response> {
    const url = new URL(req.url);
    const parts = url.pathname.split('/').filter(Boolean);

    if (parts[0] === 'ws') return this.acceptSocket(req, url);

    if (parts[0] === 'items' && parts.length === 1) {
      if (req.method === 'GET') return this.list(url);
      if (req.method === 'POST') return this.create(req);
      if (req.method === 'DELETE') return this.clear();
    }
    if (parts[0] === 'items' && parts[2] === 'image' && req.method === 'GET') {
      return this.image(Number(parts[1]));
    }
    return error(404, 'not found');
  }

  private acceptSocket(req: Request, url: URL): Response {
    if (req.headers.get('Upgrade') !== 'websocket') return error(426, 'expected websocket');
    const pair = new WebSocketPair();
    const device = (url.searchParams.get('device') ?? '').slice(0, 64);
    // Hibernation API：连接空闲时 DO 可以休眠，免费额度够用
    this.state.acceptWebSocket(pair[1], [device || 'anon']);
    return new Response(null, { status: 101, webSocket: pair[0] });
  }

  // 客户端不需要通过 WebSocket 发数据，收到非 ping 的消息直接忽略
  async webSocketMessage(): Promise<void> {}

  async webSocketClose(ws: WebSocket, code: number): Promise<void> {
    try {
      ws.close(code, 'closed');
    } catch {
      /* 已关闭 */
    }
  }

  private list(url: URL): Response {
    const since = Number(url.searchParams.get('since') ?? 0) || 0;
    const limit = Math.min(Math.max(Number(url.searchParams.get('limit') ?? 50) || 50, 1), KEEP_ITEMS);
    // since=0 时返回最新的 limit 条；否则返回 id 更大的记录
    const rows =
      since > 0
        ? this.sql
            .exec<ItemRow>('SELECT * FROM items WHERE id > ? ORDER BY id ASC LIMIT ?', since, limit)
            .toArray()
        : this.sql
            .exec<ItemRow>('SELECT * FROM items ORDER BY id DESC LIMIT ?', limit)
            .toArray()
            .reverse();
    return json({ items: rows.map(toItem) });
  }

  private async create(req: Request): Promise<Response> {
    const type = (req.headers.get('Content-Type') ?? '').split(';')[0].trim().toLowerCase();
    let kind: string;
    let text: string | null = null;
    let mime: string | null = null;
    let device: string;
    let deviceName: string;
    let bytes: Uint8Array | null = null;

    if (type.startsWith('image/')) {
      const len = Number(req.headers.get('Content-Length') ?? 0);
      if (len > MAX_IMAGE_BYTES) return error(413, 'image too large (max 10MB)');
      bytes = new Uint8Array(await req.arrayBuffer());
      if (bytes.byteLength === 0) return error(400, 'empty image');
      if (bytes.byteLength > MAX_IMAGE_BYTES) return error(413, 'image too large (max 10MB)');
      kind = 'image';
      mime = type;
      device = safeHeader(req.headers.get('X-Device'));
      deviceName = safeHeader(req.headers.get('X-Device-Name'));
    } else {
      let body: { device?: string; device_name?: string; text?: string };
      try {
        body = await req.json();
      } catch {
        return error(400, 'invalid json');
      }
      if (typeof body.text !== 'string' || body.text.trim() === '') return error(400, 'text required');
      if (new TextEncoder().encode(body.text).byteLength > MAX_TEXT_BYTES) {
        return error(413, 'text too large (max 256KB)');
      }
      kind = 'text';
      text = body.text;
      device = String(body.device ?? '').slice(0, 64);
      deviceName = String(body.device_name ?? '').slice(0, 64);
    }

    const size = bytes ? bytes.byteLength : new TextEncoder().encode(text ?? '').byteLength;
    const now = Date.now();

    // 和上一条内容相同则不重复入库（两端互相回写时常见）
    const last = this.sql.exec<ItemRow>('SELECT * FROM items ORDER BY id DESC LIMIT 1').toArray()[0];
    if (last && kind === 'text' && last.kind === 'text' && last.text === text) {
      return json({ item: toItem(last), duplicate: true });
    }

    const row = this.sql
      .exec<ItemRow>(
        'INSERT INTO items (kind, text, mime, size, device, device_name, created_at) VALUES (?, ?, ?, ?, ?, ?, ?) RETURNING *',
        kind,
        text,
        mime,
        size,
        device,
        deviceName,
        now,
      )
      .one();
    if (bytes) {
      for (let i = 0, idx = 0; i < bytes.byteLength; i += CHUNK_BYTES, idx++) {
        this.sql.exec(
          'INSERT INTO chunks (item_id, idx, data) VALUES (?, ?, ?)',
          row.id,
          idx,
          bytes.slice(i, i + CHUNK_BYTES),
        );
      }
    }
    this.prune();

    const item = toItem(row);
    const msg = JSON.stringify({ type: 'item', item });
    for (const ws of this.state.getWebSockets()) {
      try {
        ws.send(msg);
      } catch {
        /* 连接已断开 */
      }
    }
    return json({ item }, 201);
  }

  private image(id: number): Response {
    const row = this.sql.exec<ItemRow>('SELECT * FROM items WHERE id = ?', id).toArray()[0];
    if (!row || row.kind !== 'image') return error(404, 'image not found');
    const chunks = this.sql
      .exec<{ data: ArrayBuffer }>('SELECT data FROM chunks WHERE item_id = ? ORDER BY idx ASC', id)
      .toArray();
    const out = new Uint8Array(row.size);
    let off = 0;
    for (const c of chunks) {
      const part = new Uint8Array(c.data);
      out.set(part, off);
      off += part.byteLength;
    }
    return new Response(out, {
      headers: {
        'Content-Type': row.mime ?? 'application/octet-stream',
        'Cache-Control': 'private, max-age=86400',
        ...CORS,
      },
    });
  }

  private clear(): Response {
    this.sql.exec('DELETE FROM chunks');
    this.sql.exec('DELETE FROM items');
    return json({ ok: true });
  }

  private prune() {
    const cutoff = this.sql
      .exec<{ id: number }>('SELECT id FROM items ORDER BY id DESC LIMIT 1 OFFSET ?', KEEP_ITEMS - 1)
      .toArray()[0];
    if (!cutoff) return;
    this.sql.exec('DELETE FROM chunks WHERE item_id < ?', cutoff.id);
    this.sql.exec('DELETE FROM items WHERE id < ?', cutoff.id);
  }
}

function safeHeader(v: string | null): string {
  if (!v) return '';
  try {
    return decodeURIComponent(v).slice(0, 64);
  } catch {
    return v.slice(0, 64);
  }
}
