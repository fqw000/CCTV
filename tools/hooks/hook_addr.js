const puppeteer = require('puppeteer-core');
(async () => {
  const browser = await puppeteer.launch({executablePath:'/usr/bin/chromium', headless:'new',
    args:['--no-sandbox','--disable-setuid-sandbox','--autoplay-policy=no-user-gesture-required','--disable-dev-shm-usage']});
  const page = await browser.newPage();
  await page.setUserAgent('Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36');
  await page.evaluateOnNewDocument(() => {
    window.__details=[];
    let _mod=null;
    const rd=(inst,addr,n)=>{try{const h=inst.HEAP8;let s='';for(let i=0;i<(n||200)&&addr+i<h.length;i++){const c=h[addr+i];if(c===0&&i>0)break;s+=String.fromCharCode(c&0xff);}return s;}catch(e){return 'ERR'}};
    Object.defineProperty(window,'CNTVModule',{configurable:true,get(){return _mod;},set(v){
      const o=v; _mod=function(...a){const inst=o.apply(this,a);
        if(inst&&!inst.__h){inst.__h=true;
          for(const name of ['_CNTV_InitPlayer','_CNTV_UpdatePlayer','_CNTV_jsdecLive8','_CNTV_jsdecLive7']){
            const of=inst[name]; if(!of)continue;
            inst[name]=function(...args){
              if(window.__details.length<30){
                window.__details.push({fn:name,args,
                  arg0str:name.includes('Init')||name.includes('Update')?rd(inst,args[0]):null,
                  // jsdecLive(addr2, addr, len, hostlen): addr2=args[0] mediaTag, addr=args[1]包含NAL
                  arg0str2:name.includes('jsdec')?rd(inst,args[0],100):null,
                  arg1head:name.includes('jsdec')?Array.from(inst.HEAP8.subarray(args[1],args[1]+16)).map(x=>x&0xff):null,
                });
              }
              return of.apply(this,args);
            };
          }
        } return inst;};
    }});
  });
  await page.goto('https://tv.cctv.com/live/cctv1/', {waitUntil:'networkidle2', timeout:45000});
  await new Promise(r=>setTimeout(r,12000));
  const d=await page.evaluate(()=>window.__details);
  console.log(JSON.stringify(d,null,2).slice(0,12000));
  await browser.close();
})().catch(e=>{console.error('FATAL',e);process.exit(1)});
