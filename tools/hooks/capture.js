const puppeteer = require('puppeteer-core');

(async () => {
  const browser = await puppeteer.launch({
    executablePath: '/usr/bin/chromium',
    headless: 'new',
    args: ['--no-sandbox', '--disable-setuid-sandbox', '--autoplay-policy=no-user-gesture-required', '--disable-dev-shm-usage']
  });
  const page = await browser.newPage();
  await page.setUserAgent('Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36');

  const records = [];
  page.on('request', req => {
    const u = req.url();
    if (/vdn|m3u8|\.ts|epg|ctlist|api\.|getHttp|livestatic|getIpadInfoAd|cntv\.cn\/api/i.test(u)) {
      records.push({ type: 'REQ', method: req.method(), url: u, postData: req.postData() || '' });
    }
  });
  page.on('response', async res => {
    const u = res.url();
    if (/vdn|m3u8|epg|ctlist|api\.|getHttp|livestatic|getIpadInfoAd|cntv\.cn\/api/i.test(u)) {
      let body = '';
      try { body = (await res.text()).slice(0, 1200); } catch(e) { body = 'ERR ' + e.message; }
      records.push({ type: 'RES', status: res.status(), url: u, body });
    }
  });

  try {
    await page.goto('https://tv.cctv.com/live/cctv1/', { waitUntil: 'networkidle2', timeout: 45000 });
  } catch(e) { console.error('GOTO ERR', e.message); }
  await new Promise(r => setTimeout(r, 8000));

  // try clicking play if there's a play button
  try {
    await page.evaluate(() => { const p = document.querySelector('#player'); if (p) p.click(); });
  } catch(e){}
  await new Promise(r => setTimeout(r, 6000));

  console.log('=== RECORDS (' + records.length + ') ===');
  for (const r of records) {
    if (r.type === 'REQ') console.log(`[REQ ${r.method}] ${r.url}${r.postData ? ' POST=' + r.postData.slice(0,300) : ''}`);
    else console.log(`[RES ${r.status}] ${r.url}\n    BODY: ${r.body.replace(/\n/g,' ').slice(0,600)}`);
  }
  await browser.close();
})().catch(e => { console.error('FATAL', e); process.exit(1); });
