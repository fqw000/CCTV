const puppeteer = require('puppeteer-core');
(async () => {
  const browser = await puppeteer.launch({
    executablePath:'/usr/bin/chromium', headless:'new',
    args:['--no-sandbox','--disable-setuid-sandbox','--autoplay-policy=no-user-gesture-required','--disable-dev-shm-usage']
  });
  const page = await browser.newPage();
  await page.setUserAgent('Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36');

  const logs = [];
  page.on('console', msg => { const t = msg.text(); if(/decrypt|jsdec|sdrm|drm|wasm|CNTV/i.test(t)) logs.push('[console] '+t.slice(0,200)); });
  page.on('request', req => { const u=req.url(); if(/\.wasm|worker|jsdec|drm|key/i.test(u)) logs.push('[req] '+u.slice(0,200)); });

  await page.goto('https://tv.cctv.com/live/cctv1/', {waitUntil:'networkidle2',timeout:45000});
  await new Promise(r=>setTimeout(r,8000));
  try { await page.evaluate(()=>{const p=document.querySelector('#player'); if(p) p.click();}); }catch(e){}
  await new Promise(r=>setTimeout(r,8000));

  // 检查全局解密模块状态
  const state = await page.evaluate(() => {
    const out = {};
    out.hasCNTVModule = typeof CNTVH5PlayerModule !== 'undefined';
    out.hasWorker = typeof Worker !== 'undefined';
    // 找 wasm 导出
    if (typeof CNTVH5PlayerModule !== 'undefined') {
      out.exports = Object.keys(CNTVH5PlayerModule).filter(k=>/dec|jsdec|Init/i.test(k));
    }
    // 找 video 元素的 src / MSE
    out.videos = Array.from(document.querySelectorAll('video')).map(v => ({
      src: (v.src||'').slice(0,150),
      currentSrc: (v.currentSrc||'').slice(0,150),
      error: v.error ? v.error.code : null
    }));
    return out;
  });
  console.log('=== STATE ===');
  console.log(JSON.stringify(state,null,2));
  console.log('\n=== LOGS ('+logs.length+') ===');
  logs.slice(0,40).forEach(l=>console.log(l));
  await browser.close();
})().catch(e=>{console.error('FATAL',e);process.exit(1)});
