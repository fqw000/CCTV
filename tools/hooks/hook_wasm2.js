const puppeteer = require('puppeteer-core');
const fs = require('fs');
(async () => {
  const browser = await puppeteer.launch({executablePath:'/usr/bin/chromium', headless:'new',
    args:['--no-sandbox','--disable-setuid-sandbox','--autoplay-policy=no-user-gesture-required','--disable-dev-shm-usage']});
  const page = await browser.newPage();
  await page.setUserAgent('Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36');

  await page.evaluateOnNewDocument(() => {
    window.__calls = [];
    window.__strings = {};
    let _mod = null;
    const readStr = (inst, addr) => {
      try {
        const h = inst.HEAP8; let s='';
        for(let i=0; addr+i<h.length && i<256; i++){const c=h[addr+i]; if(c===0)break; s+=String.fromCharCode(c&0xff);}
        return s;
      } catch(e){return 'ERR:'+e.message;}
    };
    Object.defineProperty(window, 'CNTVModule', {
      configurable:true,
      get(){return _mod;},
      set(v){
        const orig=v;
        _mod=function(...args){
          const inst=orig.apply(this,args);
          if(inst && !inst.__h){
            inst.__h=true;
            window.__inst=inst; // 保存实例供后续读取
            const names=Object.keys(inst).filter(k=>/^_(CNTV_|GetAudio|GetDecrypt)/i.test(k)&&typeof inst[k]==='function');
            for(const name of names){
              const of=inst[name];
              inst[name]=function(...a){
                const ret=of.apply(this,a);
                if(window.__calls.length<300){
                  const rec={fn:name,args:a,ret:ret};
                  // 读字符串参数
                  if(/InitPlayer|UpdatePlayer|UnInit/i.test(name) && a[0]){
                    rec.str0=readStr(inst,a[0]);
                  }
                  window.__calls.push(rec);
                }
                return ret;
              };
            }
          }
          return inst;
        };
      }
    });
  });

  await page.goto('https://tv.cctv.com/live/cctv1/', {waitUntil:'networkidle2', timeout:45000});
  await new Promise(r=>setTimeout(r,12000));
  const result=await page.evaluate(()=>({
    calls:window.__calls.slice(0,150).map(c=>({
      fn:c.fn,
      args:c.args.map(x=>typeof x==='number'?x:'obj'),
      ret:c.ret,
      retHex:(typeof c.ret==='number')?'0x'+(c.ret>>>0).toString(16):c.ret,
      str0:c.str0
    })),
    hasInst:!!window.__inst,
    heapLen:window.__inst?window.__inst.HEAP8.length:0
  }));
  console.log(JSON.stringify(result,null,2).slice(0,20000));
  fs.writeFileSync('wasm_calls2.json',JSON.stringify(result,null,2));
  await browser.close();
})().catch(e=>{console.error('FATAL',e);process.exit(1)});
