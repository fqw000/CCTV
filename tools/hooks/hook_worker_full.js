const puppeteer = require('puppeteer-core');
const fs = require('fs');
(async () => {
  const browser = await puppeteer.launch({
    executablePath:'/usr/bin/chromium', headless:'new',
    args:['--no-sandbox','--disable-setuid-sandbox','--autoplay-policy=no-user-gesture-required','--disable-dev-shm-usage']
  });
  const page = await browser.newPage();
  await page.setUserAgent('Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36');

  const workerUrls = [];
  // CDP: 监听 Worker 创建
  const client = await page.createCDPSession();
  await client.send('Target.setAutoAttach', {autoAttach:true, waitForDebuggerOnStart:false, flatten:true});
  client.on('Target.attachedToTarget', async (ev) => {
    if (ev.targetInfo.type === 'worker') {
      workerUrls.push(ev.targetInfo.url);
      console.log('[WORKER ATTACHED]', ev.targetInfo.url.slice(0,200));
      try {
        const wc = await browser.targets().find(t=>t._targetId===ev.targetInfo.targetId)?.createCDPSession?.() || null;
      } catch(e){}
    }
  });

  // 主线程: hook Worker 构造 + postMessage/onmessage
  await page.evaluateOnNewDocument(() => {
    window.__workerLog = [];
    window.__workerUrls = [];
    const OrigWorker = window.Worker;
    window.Worker = function(url, opts) {
      window.__workerUrls.push(String(url).slice(0,300));
      let w;
      try { w = new OrigWorker(url, opts); }
      catch(e) { window.__workerLog.push({err:String(e)}); throw e; }
      // hook postMessage
      const origPost = w.postMessage.bind(w);
      w.postMessage = function(msg, transfer) {
        let summary = {dir:'main->worker'};
        try {
          if (msg && typeof msg === 'object') {
            summary.keys = Object.keys(msg);
            for (const k of Object.keys(msg)) {
              const v = msg[k];
              if (typeof v === 'string') summary[k] = v.length<300?v:v.slice(0,120)+'...('+v.length+')';
              else if (typeof v === 'number' || typeof v === 'boolean') summary[k]=v;
              else if (v && v.buffer) summary[k+'_len']=v.buffer.byteLength;
              else if (ArrayBuffer.isView(v)) summary[k+'_len']=v.byteLength;
              else summary[k]=typeof v;
            }
          } else summary.val = String(msg).slice(0,200);
        } catch(e){ summary.err=String(e); }
        window.__workerLog.push(summary);
        return origPost(msg, transfer);
      };
      // hook onmessage
      w.addEventListener('message', function(ev){
        let summary={dir:'worker->main'};
        try{
          const d=ev.data;
          if(d&&typeof d==='object'){ summary.keys=Object.keys(d); for(const k of Object.keys(d)){const v=d[k]; if(typeof v==='string')summary[k]=v.length<200?v:v.slice(0,80)+'...'; else if(typeof v==='number'||typeof v==='boolean')summary[k]=v; else summary[k]=typeof v;}}
          else summary.val=String(d).slice(0,150);
        }catch(e){}
        window.__workerLog.push(summary);
      });
      return w;
    };
  });

  await page.goto('https://tv.cctv.com/live/cctv1/', {waitUntil:'networkidle2', timeout:45000});
  await new Promise(r=>setTimeout(r,10000));
  try { await page.evaluate(()=>{const p=document.querySelector('#player'); if(p)p.click();}); }catch(e){}
  await new Promise(r=>setTimeout(r,8000));

  const result = await page.evaluate(()=>({
    workerUrls: window.__workerUrls,
    log: window.__workerLog.slice(0,80)
  }));
  console.log('=== Worker URLs ===');
  console.log(JSON.stringify(result.workerUrls,null,2));
  console.log('\n=== Worker Messages ===');
  console.log(JSON.stringify(result.log,null,2).slice(0,12000));
  fs.writeFileSync('worker_msg_capture.json', JSON.stringify(result,null,2));
  await browser.close();
})().catch(e=>{console.error('FATAL',e);process.exit(1)});
