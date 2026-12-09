const fs = require('fs');
const puppeteer = require('puppeteer-core');

(async () => {
  const browser = await puppeteer.launch({
    executablePath: '/usr/bin/chromium',
    headless: 'new',
    args: ['--no-sandbox', '--disable-setuid-sandbox', '--autoplay-policy=no-user-gesture-required', '--disable-dev-shm-usage']
  });
  const page = await browser.newPage();
  await page.setUserAgent('Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36');
  await page.evaluateOnNewDocument(() => {
    window.__appended = [];
    const orig = SourceBuffer.prototype.appendBuffer;
    SourceBuffer.prototype.appendBuffer = function (buf) {
      try {
        const u8 = new Uint8Array(buf);
        if (u8.length > 10000 && window.__appended.length < 30) {
          window.__appended.push(Array.from(u8));
        }
      } catch (e) {}
      return orig.apply(this, arguments);
    };
  });
  await page.goto('https://tv.cctv.com/live/cctv1/', { waitUntil: 'networkidle2', timeout: 45000 });
  await new Promise(r => setTimeout(r, 20000));
  const data = await page.evaluate(() => window.__appended);
  console.error('captured buffers:', data.length, data.map(x => x.length));
  data.forEach((arr, i) => {
    fs.writeFileSync(`mse_decrypted_${i}.ts`, Buffer.from(arr));
  });
  await browser.close();
})().catch(e => { console.error('FATAL', e); process.exit(1); });
