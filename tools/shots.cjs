// Manual visual check for BaruSikoZako Web. Drives headless Edge over the DevTools protocol.
const { spawn } = require('child_process');
const fs = require('fs');
const http = require('http');

const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe';
const URL_BASE = process.argv[2];
const USER = process.argv[3];
const PASS = process.argv[4];
const OUT = process.argv[5] || 'build/shots';
const DEBUG_PORT = 9333;

fs.mkdirSync(OUT, { recursive: true });

const get = (path) => new Promise((resolve, reject) => {
  http.get({ host: '127.0.0.1', port: DEBUG_PORT, path }, (res) => {
    let data = '';
    res.on('data', (chunk) => (data += chunk));
    res.on('end', () => resolve(JSON.parse(data)));
  }).on('error', reject);
});

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

async function main() {
  const edge = spawn(EDGE, [
    '--headless=new', '--disable-gpu', '--no-first-run', '--no-default-browser-check',
    '--ignore-certificate-errors', '--force-device-scale-factor=1', '--disable-features=msEdgeFirstRunExperience,msEdgeSidebar',
    `--remote-debugging-port=${DEBUG_PORT}`,
    `--user-data-dir=${process.cwd()}/build/edge-profile`,
    '--window-size=1440,1000', 'about:blank',
  ], { stdio: 'ignore' });

  let targets = null;
  for (let i = 0; i < 60; i++) {
    try {
      targets = await get('/json/list');
      if (targets && targets.some((t) => t.type === 'page')) break;
    } catch (e) { /* not up yet */ }
    await sleep(250);
  }
  if (!targets) throw new Error('DevTools endpoint did not start');
  const page = targets.find((t) => t.type === 'page');
  const ws = new WebSocket(page.webSocketDebuggerUrl);
  await new Promise((resolve, reject) => { ws.onopen = resolve; ws.onerror = reject; });

  let nextId = 1;
  const pending = new Map();
  ws.onmessage = (event) => {
    const message = JSON.parse(event.data);
    if (message.id && pending.has(message.id)) {
      const { resolve, reject } = pending.get(message.id);
      pending.delete(message.id);
      if (message.error) reject(new Error(JSON.stringify(message.error)));
      else resolve(message.result);
    }
  };
  const send = (method, params = {}) => new Promise((resolve, reject) => {
    const id = nextId++;
    pending.set(id, { resolve, reject });
    ws.send(JSON.stringify({ id, method, params }));
  });

  const evaluate = async (expression) => {
    const result = await send('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true });
    return result.result && result.result.value;
  };
  const shot = async (name) => {
    await sleep(350);
    // Crop to the layout viewport so the PNG is 1:1 with CSS pixels.
    const size = await evaluate('[window.innerWidth, window.innerHeight]');
    const { data } = await send('Page.captureScreenshot', {
      format: 'png',
      clip: { x: 0, y: 0, width: size[0], height: size[1], scale: 1 },
    });
    fs.writeFileSync(`${OUT}/${name}.png`, Buffer.from(data, 'base64'));
    console.log('shot', name, size.join('x'));
  };

  await send('Page.enable');
  await send('Runtime.enable');
  await send('Page.navigate', { url: URL_BASE + '/' });
  await sleep(2200);
  await shot('01-login');

  await evaluate(`
    (() => {
      const u = document.querySelector('input[name=username]');
      const p = document.querySelector('input[name=password]');
      u.value = ${JSON.stringify(USER)};
      p.value = ${JSON.stringify(PASS)};
      document.querySelector('form').requestSubmit();
      return true;
    })()`);
  await sleep(2800);
  await shot('02-dashboard');

  for (const [route, name] of [['snapshots', '03-snapshots'], ['create', '04-create'], ['tasks', '05-tasks'], ['audit', '05b-audit'], ['system', '06-system']]) {
    await evaluate(`location.hash = '#/${route}'`);
    await sleep(1400);
    await shot(name);
  }

  await evaluate(`location.hash = '#/snapshots'`);
  await sleep(1400);
  await evaluate(`document.querySelector('table.table tbody tr').click()`);
  await sleep(700);
  await shot('07-drawer');

  await evaluate(`document.querySelector('.drawer-foot .btn.danger').click()`);
  await sleep(800);
  await shot('08-delete-dialog');

  await evaluate(`document.querySelector('.dialog-foot .btn.danger').click()`);
  await sleep(900);
  await shot('09-delete-confirm-error');

  await evaluate(`document.querySelector('.dialog-foot .btn').click()`);
  await sleep(400);
  await evaluate(`document.querySelector('.drawer-foot .btn').click()`);
  await sleep(500);

  // Dark theme on the snapshots page.
  await evaluate(`document.documentElement.dataset.theme = 'dark'; localStorage.setItem('barusikozako_web.theme','dark');`);
  await sleep(600);
  await shot('10-dark');

  // Small viewport to confirm the compact navigation rail.
  await send('Emulation.setDeviceMetricsOverride', { width: 820, height: 900, deviceScaleFactor: 1, mobile: false });
  await sleep(800);
  await shot('11-narrow');
  await send('Emulation.clearDeviceMetricsOverride');

  ws.close();
  edge.kill();
  console.log('done');
}

main().catch((error) => { console.error(error); process.exit(1); });
