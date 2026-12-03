'use strict';

/**
 * 遥控 App 的信令中转服务器 v2
 *
 * 职责：
 *  1. 给被控端分配一次性短效连接码（默认 5 分钟）
 *  2. 把「谁想连」告诉被控端，等被控端点「允许」后才配对
 *  3. 配对成功后原样转发 SDP / ICE，画面和声音不经过这里
 */

const { WebSocketServer } = require('ws');

const PORT = Number(process.env.PORT || 8080);
const CODE_TTL_MS = Number(process.env.CODE_TTL_SECONDS || 300) * 1000;
const APPROVE_TIMEOUT_MS = Number(process.env.APPROVE_TIMEOUT_SECONDS || 30) * 1000;
const MAX_FAILED_PER_MIN = Number(process.env.MAX_FAILED_JOINS || 10);

const wss = new WebSocketServer({ port: PORT });

/** code -> host ws */
const codes = new Map();
/** 所有被控端 ws */
const hosts = new Set();

function send(ws, obj) {
  if (ws && ws.readyState === 1) {
    ws.send(JSON.stringify(obj));
  }
}

function fail(ws, message) {
  send(ws, { type: 'error', message });
}

function randomCode() {
  let code;
  do {
    code = String(Math.floor(100000 + Math.random() * 900000));
  } while (codes.has(code));
  return code;
}

function issueCode(host) {
  if (host.code && codes.get(host.code) === host) {
    codes.delete(host.code);
  }
  const code = randomCode();
  host.code = code;
  host.codeExpiresAt = Date.now() + CODE_TTL_MS;
  codes.set(code, host);
  send(host, { type: 'code', code, expiresIn: Math.round(CODE_TTL_MS / 1000) });
}

function dropCode(host) {
  if (host.code && codes.get(host.code) === host) {
    codes.delete(host.code);
  }
  host.code = null;
}

function clearPending(host) {
  const guest = host.pending;
  if (!guest) return;
  host.pending = null;
  if (guest.pendingTimer) {
    clearTimeout(guest.pendingTimer);
    guest.pendingTimer = null;
  }
  guest.pendingHost = null;
}

function pair(host, guest) {
  clearPending(host);
  dropCode(host);
  host.peer = guest;
  guest.peer = host;
  send(host, { type: 'peer', state: 'joined' });
  send(guest, { type: 'peer', state: 'joined' });
}

/** 简单限流：同一 IP 每分钟最多 N 次失败 */
const failures = new Map();
function recordFailure(ip) {
  const now = Date.now();
  const bucket = failures.get(ip) || { count: 0, resetAt: now + 60000 };
  if (now > bucket.resetAt) {
    bucket.count = 0;
    bucket.resetAt = now + 60000;
  }
  bucket.count += 1;
  failures.set(ip, bucket);
  return bucket.count > MAX_FAILED_PER_MIN;
}

function guestJoin(ws, code) {
  const host = codes.get(code);
  if (!host || host.readyState !== 1) {
    recordFailure(ws.ip);
    return fail(ws, '连接码已过期或不存在');
  }
  if (Date.now() > (host.codeExpiresAt || 0)) {
    codes.delete(code);
    recordFailure(ws.ip);
    return fail(ws, '连接码已过期，请让对方刷新');
  }
  if (host.peer) return fail(ws, '对方正在被连接');
  if (host.pending) return fail(ws, '对方正在处理其他请求，请稍后再试');

  host.pending = ws;
  ws.pendingHost = host;
  send(host, { type: 'peer', state: 'requesting' });
  send(ws, { type: 'waiting' });

  ws.pendingTimer = setTimeout(() => {
    if (host.pending === ws) {
      host.pending = null;
      ws.pendingHost = null;
      ws.pendingTimer = null;
      fail(ws, '对方未响应，请重试');
    }
  }, APPROVE_TIMEOUT_MS);
}

function hostApprove(host, accept) {
  const guest = host.pending;
  if (!guest) return;
  if (!accept) {
    clearPending(host);
    fail(guest, '对方拒绝了连接');
    return;
  }
  pair(host, guest);
}

function cleanup(ws) {
  if (ws.role === 'host') {
    hosts.delete(ws);
    dropCode(ws);
    clearPending(ws);
    if (ws.peer) {
      send(ws.peer, { type: 'peer', state: 'left' });
      ws.peer.peer = null;
      ws.peer = null;
    }
    return;
  }

  const host = ws.peer || ws.pendingHost;
  if (ws.peer) {
    ws.peer.peer = null;
    send(host, { type: 'peer', state: 'left' });
    ws.peer = null;
  }
  if (ws.pendingHost) {
    clearPending(ws.pendingHost);
  }
  if (host && hosts.has(host) && !host.peer && !host.code) {
    issueCode(host);
  }
}

wss.on('connection', (ws, req) => {
  ws.isAlive = true;
  ws.ip = ipOf(req);
  ws.role = null;
  ws.code = null;
  ws.peer = null;
  ws.pending = null;

  ws.on('pong', () => {
    ws.isAlive = true;
  });

  ws.on('message', (raw) => {
    let msg;
    try {
      msg = JSON.parse(raw.toString());
    } catch {
      return fail(ws, '消息格式错误');
    }
    if (!msg || typeof msg !== 'object') return;

    switch (msg.type) {
      case 'register': {
        if (ws.role === 'guest') return fail(ws, '角色冲突');
        ws.role = 'host';
        hosts.add(ws);
        issueCode(ws);
        break;
      }

      case 'refresh': {
        if (ws.role !== 'host') return fail(ws, '只有被控端可以刷新连接码');
        if (ws.peer) return fail(ws, '正在连接中，无法刷新');
        clearPending(ws);
        issueCode(ws);
        break;
      }

      case 'hello': {
        const code = String(msg.code || '');
        if (msg.role === 'guest') {
          if (!/^\d{4,12}$/.test(code)) return fail(ws, '连接码格式不正确');
          ws.role = 'guest';
          guestJoin(ws, code);
        }
        break;
      }

      case 'approve': {
        if (ws.role !== 'host') return;
        hostApprove(ws, msg.accept === true);
        break;
      }

      case 'signal': {
        if (ws.peer && ws.peer.readyState === 1) {
          send(ws.peer, { type: 'signal', data: msg.data });
        }
        break;
      }

      case 'bye': {
        cleanup(ws);
        break;
      }

      default:
        break;
    }
  });

  ws.on('close', () => cleanup(ws));
  ws.on('error', () => cleanup(ws));
});

function ipOf(req) {
  const fwd = req.headers['x-forwarded-for'];
  if (typeof fwd === 'string' && fwd.length) return fwd.split(',')[0].trim();
  return req.socket.remoteAddress || 'unknown';
}

// 连接码过期就自动换一个新的，被控端界面会实时更新
setInterval(() => {
  for (const host of hosts) {
    if (host.peer || host.pending) continue;
    if (!host.code || Date.now() > host.codeExpiresAt) {
      issueCode(host);
    }
  }
}, 15000);

// 心跳，清掉半开连接
const heartbeat = setInterval(() => {
  for (const client of wss.clients) {
    if (client.isAlive === false) {
      client.terminate();
      continue;
    }
    client.isAlive = false;
    client.ping();
  }
}, 30000);

wss.on('close', () => {
  clearInterval(heartbeat);
});

console.log(`[relay] listening on ws://0.0.0.0:${PORT}`);
console.log(`[relay] code ttl=${CODE_TTL_MS / 1000}s approve timeout=${APPROVE_TIMEOUT_MS / 1000}s`);
