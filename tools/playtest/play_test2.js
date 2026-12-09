const puppeteer = require('puppeteer-core');

(async () => {
  const browser = await puppeteer.launch({
    executablePath: '/usr/bin/google-chrome', headless: 'new',
    protocolTimeout: 60000,
    args: ['--no-sandbox', '--disable-setuid-sandbox', '--autoplay-policy=no-user-gesture-required',
           '--disable-dev-shm-usage', '--disable-gpu']
  });
  const page = await browser.newPage();
  await page.setViewport({ width: 1000, height: 640 });
  const logs = [];
  page.on('console', m => logs.push('[console] ' + m.text()));
  page.on('pageerror', e => logs.push('[pageerror] ' + e.message));

  await page.goto('http://127.0.0.1:8791/play.html', { waitUntil: 'domcontentloaded', timeout: 30000 });
  await page.waitForFunction(() => {
    const v = document.getElementById('v');
    return v && v.readyState >= 2 && v.duration > 0;
  }, { timeout: 20000, polling: 500 }).catch(e => logs.push('[wait] ' + e.message));

  console.log('初始状态:', JSON.stringify(await page.evaluate(() => window.__state())));

  for (const t of [1, 4, 8, 11]) {
    await page.evaluate((tt) => {
      const v = document.getElementById('v');
      v.pause();
      try { v.currentTime = tt; } catch (e) {}
    }, t);
    await new Promise(r => setTimeout(r, 1200));
    const st = await page.evaluate(() => window.__state());
    await page.screenshot({ path: `play_frame_${t}s.png` });
    console.log(`t=${t}s 状态=${JSON.stringify(st)} 截图=play_frame_${t}s.png`);
  }

  // 连续播放推进验证
  await page.evaluate(() => { const v = document.getElementById('v'); v.currentTime = 0; v.play().catch(()=>{}); });
  const tA = await page.evaluate(() => document.getElementById('v').currentTime);
  await new Promise(r => setTimeout(r, 3000));
  const tB = await page.evaluate(() => document.getElementById('v').currentTime);
  console.log(`连续播放: ${tA.toFixed(2)}s -> ${tB.toFixed(2)}s (推进 ${(tB-tA).toFixed(2)}s)`);
  console.log('最终状态:', JSON.stringify(await page.evaluate(() => ({ ...window.__state(), playerr: window.__playerr || null }))));
  console.log('日志:', logs.join(' | ') || '(无)');
  await browser.close();
})().catch(e => { console.error('FATAL', e.message); process.exit(1); });
