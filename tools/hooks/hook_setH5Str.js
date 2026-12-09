const puppeteer = require('puppeteer-core');
(async () => {
  const browser = await puppeteer.launch({
    executablePath:'/usr/bin/chromium', headless:'new',
    args:['--no-sandbox','--disable-setuid-sandbox','--autoplay-policy=no-user-gesture-required','--disable-dev-shm-usage']
  });
  const page = await browser.newPage();
  await page.evaluateOnNewDocument(() => {
    window.__md5calls = [];
  });
  await page.goto('https://tv.cctv.com/live/cctv1/', {waitUntil:'networkidle2',timeout:45000});
  // 页面加载后，setH5Str 已定义为全局函数，此时包装它
  await page.evaluate(() => {
    const orig = window.setH5Str;
    window.__origMd5 = orig;
    window.setH5Str = function(s){
      const r = orig.apply(this, arguments);
      window.__md5calls.push({input:String(s), out:r});
      return r;
    };
    // 同时记录 auth-key
    window.__authKeys = [];
    const origSet = XMLHttpRequest.prototype.setRequestHeader;
    XMLHttpRequest.prototype.setRequestHeader = function(k,v){
      if(k && k.toLowerCase()==='auth-key') window.__authKeys.push(v);
      return origSet.apply(this, arguments);
    };
  });
  // 触发重新加载直播数据：切换清晰度/重新进入
  await page.reload({waitUntil:'networkidle2',timeout:45000}).catch(()=>{});
  // reload 会清掉 hook，所以改为点击播放触发重试
  await new Promise(r=>setTimeout(r,6000));
  try {
    await page.evaluate(() => { const p=document.querySelector('#player'); if(p) p.click(); });
  }catch(e){}
  await new Promise(r=>setTimeout(r,6000));
  const info = await page.evaluate(() => ({calls:window.__md5calls, authKeys:window.__authKeys}));
  console.log(JSON.stringify(info,null,2).slice(0,6000));
  await browser.close();
})().catch(e=>{console.error(e);process.exit(1)});
