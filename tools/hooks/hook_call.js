const puppeteer = require('puppeteer-core');
(async () => {
  const browser = await puppeteer.launch({
    executablePath:'/usr/bin/chromium', headless:'new',
    args:['--no-sandbox','--disable-setuid-sandbox','--autoplay-policy=no-user-gesture-required','--disable-dev-shm-usage']
  });
  const page = await browser.newPage();
  await page.setUserAgent('Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36');

  await page.evaluateOnNewDocument(() => {
    window.__decCalls = [];
    // 拦截 Worker: 记录 postMessage 类型
    const OrigWorker = window.Worker;
    window.Worker = function(url, opts){
      const w = new OrigWorker(url, opts);
      const origPost = w.postMessage.bind(w);
      w.postMessage = function(msg, transfer){
        try {
          const m = msg;
          let summary = { keys: Object.keys(m||{}) };
          if (m && m.type) summary.type = m.type;
          if (m && m.cmd) summary.cmd = m.cmd;
          // 探测 buffer 大小
          for (const k of Object.keys(m||{})) {
            const v = m[k];
            if (v && v.buffer && v.buffer.byteLength) summary[k+'_len'] = v.buffer.byteLength;
            if (typeof v === 'string' && v.length < 200) summary[k] = v.slice(0,100);
          }
          window.__decCalls.push(summary);
        } catch(e){}
        return origPost(msg, transfer);
      };
      return w;
    };
  });

  await page.goto('https://tv.cctv.com/live/cctv1/', {waitUntil:'networkidle2',timeout:45000});
  await new Promise(r=>setTimeout(r,10000));
  const calls = await page.evaluate(()=>window.__decCalls.slice(0,30));
  console.log('=== Worker postMessage 调用 ===');
  console.log(JSON.stringify(calls,null,2).slice(0,6000));
  await browser.close();
})().catch(e=>{console.error('FATAL',e);process.exit(1)});
