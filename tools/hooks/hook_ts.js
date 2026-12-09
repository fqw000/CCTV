const puppeteer = require('puppeteer-core');
const fs=require('fs');
(async () => {
  const browser = await puppeteer.launch({executablePath:'/usr/bin/chromium', headless:'new',
    args:['--no-sandbox','--disable-setuid-sandbox','--autoplay-policy=no-user-gesture-required','--disable-dev-shm-usage']});
  const page = await browser.newPage();
  await page.setUserAgent('Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36');
  // 抓所有 .ts 响应
  page.on('response', async resp=>{
    const u=resp.url();
    if(u.includes('.ts')&&!global.__saved){
      try{
        const buf=await resp.buffer();
        global.__saved={url:u, len:buf.length, head:Array.from(buf.slice(0,16)).map(x=>x.toString(16).padStart(2,'0')).join(' ')};
        fs.writeFileSync('browser_ts.ts',buf);
        console.log('[TS SAVED]',u.slice(0,160),'\n  len',buf.length,'\n  head',global.__saved.head);
      }catch(e){console.log('[TS ERR]',e.message)}
    }
  });
  await page.goto('https://tv.cctv.com/live/cctv1/', {waitUntil:'networkidle2', timeout:45000});
  await new Promise(r=>setTimeout(r,12000));
  console.log('saved:', !!global.__saved);
  await browser.close();
})().catch(e=>{console.error('FATAL',e);process.exit(1)});
