const puppeteer = require('puppeteer-core');
const fs = require('fs');

(async () => {
  const inFile = process.argv[2] || 'oracle_inputs.json';
  const outFile = process.argv[3] || 'oracle_pairs.json';
  const nals = JSON.parse(fs.readFileSync(inFile, 'utf8'));
  const browser = await puppeteer.launch({
    executablePath: '/usr/bin/chromium', headless: 'new',
    args: ['--no-sandbox', '--disable-setuid-sandbox', '--autoplay-policy=no-user-gesture-required', '--disable-dev-shm-usage']
  });
  const page = await browser.newPage();
  await page.setUserAgent('Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36');
  await page.evaluateOnNewDocument(() => {
    let _mod = null;
    Object.defineProperty(window, 'CNTVModule', {
      configurable: true,
      get() { return _mod; },
      set(v) {
        const o = v;
        _mod = function (...a) { const inst = o.apply(this, a); if (inst) window.__inst = inst; return inst; };
      }
    });
  });
  await page.goto('https://tv.cctv.com/live/cctv1/', { waitUntil: 'networkidle2', timeout: 45000 });
  await new Promise(r => setTimeout(r, 10000));

  const result = await page.evaluate((nals) => {
    const inst = window.__inst;
    if (!inst) return { err: 'no wasm instance' };
    const host = 'https://tv.cctv.com';
    const tag = 'h5player_player';
    const tagAddr = inst._jsmalloc(tag.length + 2048);
    inst.HEAP8.fill(0, tagAddr, tagAddr + tag.length + 2048);
    inst.HEAP8.set(Array.from(tag, c => c.charCodeAt(0)), tagAddr);
    inst._CNTV_InitPlayer(tagAddr);
    const addr2 = inst._jsmalloc(tag.length + 1);
    inst.HEAP8.set(Array.from(tag, c => c.charCodeAt(0)), addr2);

    const out = [];
    for (const n of nals) {
      const enc = new Uint8Array(n.hex.match(/../g).map(x => parseInt(x, 16)));
      const len = enc.length;
      const addr = inst._jsmalloc(len + 1 + host.length + 64);
      inst.HEAP8.fill(0, addr, addr + len + 1 + host.length + 64);
      inst.HEAP8.set(enc, addr);
      inst.HEAP8.set(Array.from(host, c => c.charCodeAt(0)), addr + len + 1);
      inst._CNTV_UpdatePlayer(tagAddr);
      inst._CNTV_UpdatePlayer(tagAddr);
      const before = Array.from(inst.HEAP8.subarray(addr, addr + len));
      const ret = inst._CNTV_jsdecLive8(addr2, addr, len + 1, host.length);
      const after = Array.from(inst.HEAP8.subarray(addr, addr + ret));
      let diffCount = 0, firstDiff = -1;
      for (let i = 0; i < Math.min(before.length, after.length); i++) {
        if (before[i] !== after[i]) { diffCount++; if (firstDiff < 0) firstDiff = i; }
      }
      out.push({ type: n.type, len, ret, diffCount, firstDiff, before, after });
      inst._jsfree(addr);
    }
    inst._jsfree(addr2);
    inst._jsfree(tagAddr);
    return { out };
  }, nals);

  if (result.err) throw new Error(result.err);
  fs.writeFileSync(outFile, JSON.stringify(result));
  const types = {};
  for (const x of result.out) types[x.type] = (types[x.type] || 0) + 1;
  console.error('oracle pairs saved:', result.out.length, types);
  await browser.close();
})().catch(e => { console.error('FATAL', e); process.exit(1); });
