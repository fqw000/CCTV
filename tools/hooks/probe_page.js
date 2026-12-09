const puppeteer = require('puppeteer-core');
(async () => {
  const browser = await puppeteer.launch({executablePath:'/usr/bin/chromium', headless:'new',
    args:['--no-sandbox','--disable-setuid-sandbox','--autoplay-policy=no-user-gesture-required','--disable-dev-shm-usage']});
  const page = await browser.newPage();
  await page.setUserAgent('Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36');
  const reqs=[];
  page.on('request', r=>{const u=r.url(); if(/worker|\.wasm|jsdec|drm|h5|\.js(\?|$)/i.test(u)) reqs.push(u);});
  await page.goto('https://tv.cctv.com/live/cctv1/', {waitUntil:'networkidle2', timeout:45000});
  await new Promise(r=>setTimeout(r,10000));
  // 列出所有 script 标签、video、iframe
  const dom=await page.evaluate(()=>({
    scripts:Array.from(document.querySelectorAll('script[src]')).map(s=>s.src),
    videos:Array.from(document.querySelectorAll('video')).map(v=>({src:(v.src||'').slice(0,200),cur:(v.currentSrc||'').slice(0,200),error:v.error?{code:v.error.code,msg:v.error.message}:null})),
    iframes:Array.from(document.querySelectorAll('iframe')).map(f=>f.src.slice(0,200)),
    workerType:typeof Worker,
    cntvGlobals:Object.keys(window).filter(k=>/cntv|player|drm|decrypt|h5/i.test(k)).slice(0,40)
  }));
  console.log('=== 相关请求 ===');
  reqs.slice(0,50).forEach(u=>console.log(' ',u.slice(0,180)));
  console.log('\n=== DOM ===');
  console.log(JSON.stringify(dom,null,2).slice(0,6000));
  await browser.close();
})().catch(e=>{console.error('FATAL',e);process.exit(1)});
