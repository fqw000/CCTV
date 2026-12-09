const puppeteer = require('puppeteer-core');
(async () => {
  const browser = await puppeteer.launch({executablePath:'/usr/bin/chromium', headless:'new',
    args:['--no-sandbox','--disable-setuid-sandbox','--autoplay-policy=no-user-gesture-required','--disable-dev-shm-usage']});
  const page = await browser.newPage();
  await page.setUserAgent('Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36');
  await page.evaluateOnNewDocument(() => {
    window.__patterns=[];
    let _mod=null;
    Object.defineProperty(window,'CNTVModule',{configurable:true,get(){return _mod;},set(v){
      const o=v; _mod=function(...a){const inst=o.apply(this,a);
        if(inst&&!inst.__h){inst.__h=true;
          const of=inst['_CNTV_jsdecLive8'];
          inst['_CNTV_jsdecLive8']=function(...args){
            const addr=args[1], len=args[2];
            const before=new Uint8Array(inst.HEAP8.subarray(addr,addr+len));
            const nalHeader=before[0]&0x1f;
            const ret=of.apply(this,args);
            const after=new Uint8Array(inst.HEAP8.subarray(addr,addr+len));
            if(window.__patterns.length<30 && len>1000){
              // 记录所有变化位置
              const diffs=[];
              for(let i=0;i<len;i++) if((before[i]&0xff)!==(after[i]&0xff)) diffs.push(i);
              // 计算相邻diff间距
              const gaps=[]; for(let i=1;i<Math.min(diffs.length,30);i++) gaps.push(diffs[i]-diffs[i-1]);
              window.__patterns.push({len,nalType:nalHeader,diffCount:diffs.length,
                firstDiffs:diffs.slice(0,20), gaps:gaps.slice(0,20),
                ret});
            }
            return ret;
          };
        } return inst;};
    }});
  });
  await page.goto('https://tv.cctv.com/live/cctv1/', {waitUntil:'networkidle2', timeout:45000});
  await new Promise(r=>setTimeout(r,12000));
  const d=await page.evaluate(()=>window.__patterns);
  d.slice(0,6).forEach(p=>console.log(JSON.stringify(p)));
  await browser.close();
})().catch(e=>{console.error('FATAL',e);process.exit(1)});
