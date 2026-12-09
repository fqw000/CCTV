const puppeteer = require('puppeteer-core');
(async () => {
  const browser = await puppeteer.launch({
    executablePath: '/usr/bin/chromium', headless: 'new',
    args: ['--no-sandbox','--disable-setuid-sandbox','--autoplay-policy=no-user-gesture-required','--disable-dev-shm-usage']
  });
  const page = await browser.newPage();
  await page.setUserAgent('Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36');

  page.on('request', req => {
    if (req.url().includes('/api/v3/vdn/live')) {
      console.log('=== VDN REQUEST ===');
      console.log('URL:', req.url());
      console.log('HEADERS:', JSON.stringify(req.headers(), null, 2));
    }
  });
  page.on('response', async res => {
    if (res.url().includes('/api/v3/vdn/live')) {
      try { console.log('=== VDN RESPONSE ===\n', (await res.text()).slice(0,500)); } catch(e){}
    }
  });

  await page.goto('https://tv.cctv.com/live/cctv1/', { waitUntil: 'networkidle2', timeout: 45000 });
  await new Promise(r => setTimeout(r, 6000));
  console.log('=== COOKIES ===');
  const cookies = await page.cookies();
  console.log(JSON.stringify(cookies, null, 2));

  // 在页面上下文里直接 fetch，验证能否成功
  const r = await page.evaluate(async () => {
    const u = 'https://vdnx.live.cntv.cn/api/v3/vdn/live?channel=cctv1&vn=1&pdrm=1&uid=&hbss=' + Date.now();
    const res = await fetch(u, { credentials: 'include' });
    return (await res.text()).slice(0,400);
  });
  console.log('=== IN-PAGE FETCH ===\n', r);
  await browser.close();
})().catch(e => { console.error('FATAL', e); process.exit(1); });
