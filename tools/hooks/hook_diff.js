const puppeteer = require('puppeteer-core');
const crypto=require('crypto');
(async () => {
  const browser = await puppeteer.launch({executablePath:'/usr/bin/chromium', headless:'new',
    args:['--no-sandbox','--disable-setuid-sandbox','--autoplay-policy=no-user-gesture-required','--disable-dev-shm-usage']});
  const page = await browser.newPage();
  await page.setUserAgent('Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36');
  await page.evaluateOnNewDocument(() => {
    window.__diff=[];
    let _mod=null;
    Object.defineProperty(window,'CNTVModule',{configurable:true,get(){return _mod;},set(v){
      const o=v; _mod=function(...a){const inst=o.apply(this,a);
        if(inst&&!inst.__h){inst.__h=true;
          const name='_CNTV_jsdecLive8'; const of=inst[name];
          inst[name]=function(...args){
            const addr=args[1], len=args[2];
            // 复制解密前整个NAL
            const before=Array.from(inst.HEAP8.subarray(addr,addr+Math.min(len,40000)));
            const ret=of.apply(this,args);
            const after=Array.from(inst.HEAP8.subarray(addr,addr+Math.min(len,40000)));
            if(window.__diff.length<20){
              let diffCount=0, firstDiff=-1;
              for(let i=0;i<Math.min(before.length,after.length);i++) if(before[i]!==after[i]){diffCount++; if(firstDiff<0)firstDiff=i;}
              window.__diff.push({len,ret,diffCount,firstDiff,
                sample:firstDiff>=0?{at:firstDiff,b:before[firstDiff],a:after[firstDiff],ctxB:before.slice(firstDiff,firstDiff+8),ctxA:after.slice(firstDiff,firstDiff+8)}:null});
            }
            return ret;
          };
        } return inst;};
    }});
  });
  await page.goto('https://tv.cctv.com/live/cctv1/', {waitUntil:'networkidle2', timeout:45000});
  await new Promise(r=>setTimeout(r,12000));
  const d=await page.evaluate(()=>window.__diff);
  console.log(JSON.stringify(d,null,2).slice(0,8000));
  await browser.close();
})().catch(e=>{console.error('FATAL',e);process.exit(1)});
