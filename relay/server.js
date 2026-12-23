const http = require('http');
const { WebSocketServer } = require('ws');
const rooms = new Map();
const misses = new Map();
setInterval(() => misses.clear(), 60000);

const server = http.createServer((req, res) => {
  res.writeHead(200, { 'content-type': 'application/json', 'access-control-allow-origin': '*' });
  res.end(JSON.stringify({ ok: true, rooms: rooms.size, uptimeSec: Math.round(process.uptime()) }));
});
const wss = new WebSocketServer({ server, maxPayload: 65536 });

const send = (ws, m) => { if (ws.readyState === 1) ws.send(typeof m === 'string' ? m : JSON.stringify(m)); };
const all = (r, m) => r.players.forEach(p => send(p.ws, m));
const clean = s => String(s || 'Player').replace(/[\x00-\x1f]/g, '').trim().slice(0, 20) || 'Player';
const clamp = (v, lo, hi, d) => Number.isInteger(v) ? Math.min(hi, Math.max(lo, v)) : d;
const host = r => [...r.players.values()].find(p => !p.gone);

function state(r) {
  if (r.pending) return;
  r.pending = setTimeout(() => {
    r.pending = null;
    all(r, { t: 'state', over: r.over, host: host(r)?.id || 0,
      players: [...r.players.values()].map(({ ws, profile, lastHit, shield, ...p }) => p) });
  }, 250);
}

function add(ws, r, name) {
  const p = { ws, id: r.nextId++, name: clean(name), hp: 10, hits: 0, taken: 0, shots: 0, kills: 0, deaths: 0, hs: 0,
    gone: false, lastHit: 0, shield: 0, profile: null };
  r.players.set(p.id, p);
  ws.room = r; ws.player = p;
  send(ws, { t: 'ack', id: p.id, code: r.code });
  r.players.forEach(o => { if (o.profile) send(ws, o.profile); });
  state(r);
}

function handle(ws, m, ip) {
  const r = ws.room, me = ws.player;
  if (!r) {
    if (m.t === 'create' && rooms.size < 500) {
      let code;
      do code = String(100000 + Math.floor(Math.random() * 900000)); while (rooms.has(code));
      const room = { code, players: new Map(), nextId: 1, started: false, over: false, startAt: 0,
        max: clamp(m.max, 2, 50, 10), seconds: clamp(m.minutes, 5, 30, 15) * 60,
        damage: clamp(m.damage, 1, 2, 1), headshots: m.headshots !== false };
      rooms.set(code, room);
      add(ws, room, m.name);
    } else if (m.t === 'join') {
      const room = rooms.get(String(m.code));
      if ((misses.get(ip) || 0) < 20 && room && !room.started && room.players.size < room.max) add(ws, room, m.name);
      else { misses.set(ip, (misses.get(ip) || 0) + 1); send(ws, { t: 'reject' }); }
    }
    return;
  }
  const now = Date.now();
  if (m.t === 'profile') {
    me.profile = JSON.stringify({ ...m, owner: me.id });
    all(r, me.profile);
  } else if (m.t === 'start' && host(r) === me && !r.started && r.players.size >= 2) {
    r.started = true;
    r.startAt = now + 5000;
    all(r, { t: 'start', seconds: r.seconds, headshots: r.headshots });
    r.timer = setTimeout(() => { r.over = true; state(r); }, 5000 + r.seconds * 1000);
  } else if (m.t === 'hit') {
    const v = r.players.get(m.target);
    if (!r.started || r.over || now < r.startAt || !v || v === me || me.hp <= 0 || v.hp <= 0 ||
        v.gone || now < v.shield || now - v.lastHit < 220) return;
    const head = r.headshots && m.head === true;
    v.lastHit = now; v.taken++; me.hits++; if (head) me.hs++;
    v.hp = Math.max(0, v.hp - r.damage * (head ? 2 : 1));
    send(v.ws, { t: 'damage', target: v.id, by: me.name, head });
    if (v.hp === 0) {
      v.deaths++; me.kills++;
      all(r, { t: 'killed', target: v.id, feed: me.name + (head ? ' 🎯 ' : ' ☠ ') + v.name });
      setTimeout(() => {
        if (r.over || v.gone) return;
        v.hp = 10; v.shield = Date.now() + 3000;
        send(v.ws, { t: 'respawn', target: v.id });
        state(r);
      }, 5000);
    }
    state(r);
  } else if (m.t === 'report') {
    me.shots = clamp(m.shots, 0, 100000, 0);
    state(r);
  }
}

wss.on('connection', (ws, req) => {
  const ip = String(req.headers['x-forwarded-for'] || req.socket.remoteAddress).split(',')[0];
  ws.alive = true;
  ws.on('pong', () => { ws.alive = true; });
  ws.on('ping', () => { ws.alive = true; });
  ws.on('error', () => {});
  ws.on('message', data => {
    try { handle(ws, JSON.parse(data), ip); } catch (e) { console.error(e.message); }
  });
  ws.on('close', () => {
    const r = ws.room, me = ws.player;
    if (!r) return;
    if (r.started) { me.gone = true; me.hp = 0; } else r.players.delete(me.id);
    if (!host(r)) { clearTimeout(r.timer); rooms.delete(r.code); } else state(r);
  });
});
setInterval(() => wss.clients.forEach(ws => {
  if (!ws.alive) return ws.terminate();
  ws.alive = false; ws.ping();
}), 30000);
server.listen(process.env.PORT || 8080, '0.0.0.0');
