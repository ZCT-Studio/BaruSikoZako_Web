// Captures 1:1 crops so typography and spacing can be inspected without downscaling.
const { spawn } = require('child_process');
const fs = require('fs');
const http = require('http');

const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe';
const BASE = process.argv[2];
const USER = process.argv[3];
const PASS = process.argv[4];
const OUT = process.argv[5] || 'build/crops';
const PORT = 9336;
fs.mkdirSync(OUT, { recursive: true });
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const get = (p) => new Promise((res, rej) => http.get({ host: '127.0.0.1', port: PORT, path: p }, (r) => {
  let d = ''; r.on('data', (c) => (d += c)); r.on('end', () => res(JSON.parse(d)));
}).on('error', rej));

(async () => {
  const edge = spawn(EDGE, ['--headless=new', '--disable-gpu', '--no-first-run', '--ignore-certificate-errors',
    '--force-device-scale-factor=1', `--remote-debugging-port=${PORT}`,
    `--user-data-dir=${process.cwd()}/build/edge-crops`, '--window-size=1422,870', 'about:blank'], { stdio: 'ignore' });
  let targets = null;
  for (let i = 0; i < 60; i++) { try { targets = await get('/json/list'); if (targets.some((t) => t.type === 'page')) break; } catch {} await sleep(250); }
  const page = targets.find((t) => t.type === 'page');
  const ws = new WebSocket(page.webSocketDebuggerUrl);
  await new Promise((res, rej) => { ws.onopen = res; ws.onerror = rej; });
  let id = 1; const pending = new Map();
  ws.onmessage = (e) => { const m = JSON.parse(e.data); if (m.id && pending.has(m.id)) { pending.get(m.id)(m.result); pending.delete(m.id); } };
  const send = (method, params = {}) => new Promise((res) => { const n = id++; pending.set(n, res); ws.send(JSON.stringify({ id: n, method, params })); });
  const evaluate = async (expression) => (await send('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true })).result.value;
  const crop = async (name, x, y, width, height) => {
    await sleep(300);
    const { data } = await send('Page.captureScreenshot', { format: 'png', clip: { x, y, width, height, scale: 1 } });
    fs.writeFileSync(`${OUT}/${name}.png`, Buffer.from(data, 'base64'));
    console.log('crop', name, `${width}x${height}`);
  };

  await send('Page.enable'); await send('Runtime.enable');
  await send('Page.navigate', { url: BASE + '/' });
  await sleep(2200);
  await crop('01-login-card', 360, 180, 700, 480);
  await evaluate(`(() => { const u=document.querySelector('input[name=username]'); const p=document.querySelector('input[name=password]'); u.value=${JSON.stringify(USER)}; p.value=${JSON.stringify(PASS)}; document.querySelector('form').requestSubmit(); return true; })()`);
  await sleep(2600);
  await crop('02-sidebar', 0, 0, 300, 640);
  await crop('03-hero', 220, 40, 900, 210);
  await crop('04-tiles', 220, 180, 900, 150);
  await crop('05-task-row', 640, 250, 560, 140);

  await evaluate(`location.hash = '#/snapshots'`);
  await sleep(1500);
  await crop('06-table', 200, 90, 1000, 330);

  await evaluate(`document.querySelector('table.table tbody tr').click()`);
  await sleep(700);
  await crop('07-drawer', 880, 0, 542, 700);

  await evaluate(`document.querySelector('.drawer-foot .btn.danger').click()`);
  await sleep(800);
  await crop('08-dialog', 420, 200, 620, 520);

  await evaluate(`document.querySelector('.dialog-foot .btn').click()`);
  await sleep(300);
  await evaluate(`document.querySelector('.drawer-foot .btn').click()`);
  await evaluate(`location.hash = '#/system'`);
  await sleep(1500);
  await crop('09-system', 220, 40, 900, 560);

  await evaluate(`location.hash = '#/create'`);
  await sleep(1300);
  await crop('10-create', 220, 40, 900, 480);

  ws.close(); edge.kill();
})();
