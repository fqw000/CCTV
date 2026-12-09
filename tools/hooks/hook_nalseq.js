const puppeteer = require('puppeteer-core');
(async () => {
  const browser = await puppeteer.launch({executablePath:'/usr/bin/chromium', headless:'new',
    args:['--no-sandbox','--disable-setuid-sandbox','--autoplay-policy=no-user-gesture-required','--disable-dev-shm-usage']});
  const page = await browser.newPage();
  await page.setUserAgent('Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36');
  await page.evaluateOnNewDocument(() => {
    window.__seq=[];
    let _mod=null;
    Object.defineProperty(window,'CNTVModule',{configurable:true,get(){return _mod;},set(v){
      const o=v; _mod=function(...a){const inst=o.apply(this,a);
        if(inst&&!inst.__h){inst.__h=true;
          for(const name of Object.keys(inst).filter(k=>/_CNTV_jsdecLive\d|_CNTV_UpdatePlayer/.test(k))){
            const of=inst[name];
            inst[name]=function(...args){
              if(window.__seq.length<250){
                const rec={fn:name,len:args[2]};
                if(name.includes('jsdec')&&args[1]){
                  rec.nalHeader=[inst.HEAP8[args[1]],inst.HEAP8[args[1]+1]].map(x=>x&0xff);
                  rec.nalType=inst.HEAP8[args[1]]&0x1f;
                  rec.before=Array.from(inst.HEAP8.subarray(args[1],args[1]+8)).map(x=>x&0xff);
                }
                const ret=of.apply(this,args);
                rec.ret=ret;
                if(name.includes('jsdec')) rec.after=Array.from(inst.HEAP8.subarray(args[1],args[1]+8)).map(x=>x&0xff);
                window.__seq.push(rec);
                return ret;
              }
              return of.apply(this,args);
            };
          }
        } return inst;};
    }});
  });
  await page.goto('https://tv.cctv.com/live/cctv1/', {waitUntil:'networkidle2', timeout:45000});
  await new Promise(r=>setTimeout(r,12000));
  const seq=await page.evaluate(()=>window.__seq);
  // 统计jsdecLive调用的NAL type分布
  const types={};
  seq.filter(r=>r.fn.includes('jsdec')&&r.nalType!==undefined).forEach(r=>{types[r.nalType]=(types[r.nalType]||0)+1;});
  console.log("jsdecLive调用的NAL type分布:",JSON.stringify(types));
  console.log("\n前30条jsdec:8调用:");
  seq.filter(r=>r.fn==='_CNTV_jsdecLive8').slice(0,15).forEach(r=>console.log("  type="+r.nalType+" len="+r.len+" before="+JSON.stringify(r.before)+" after="+JSON.stringify(r.after)));
  await browser.close();
})().catch(e=>{console.error('FATAL',e);process.exit(1)});
