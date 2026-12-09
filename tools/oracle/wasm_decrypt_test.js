const puppeteer = require('puppeteer-core');
const fs=require('fs');
(async () => {
  const nals=JSON.parse(fs.readFileSync('nals_for_wasm.json','utf8'));
  const browser = await puppeteer.launch({executablePath:'/usr/bin/chromium', headless:'new',
    args:['--no-sandbox','--disable-setuid-sandbox','--autoplay-policy=no-user-gesture-required','--disable-dev-shm-usage']});
  const page = await browser.newPage();
  await page.setUserAgent('Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36');
  // 保存 wasm 实例
  await page.evaluateOnNewDocument(() => {
    let _mod=null;
    Object.defineProperty(window,'CNTVModule',{configurable:true,get(){return _mod;},set(v){
      const o=v; _mod=function(...a){const inst=o.apply(this,a); window.__inst=inst; return inst;};
    }});
  });
  await page.goto('https://tv.cctv.com/live/cctv1/', {waitUntil:'networkidle2', timeout:45000});
  await new Promise(r=>setTimeout(r,10000));
  const results=await page.evaluate((nals)=>{
    const inst=window.__inst;
    if(!inst) return {err:'no wasm instance'};
    const host='https://tv.cctv.com';
    const out=[];
    // 模拟官方流程: InitPlayer/UpdatePlayer
    const tag='h5player_player';
    const tagAddr=inst._jsmalloc(tag.length+2048);
    inst.HEAP8.fill(0,tagAddr,tagAddr+tag.length+2048);
    inst.HEAP8.set(Array.from(tag,c=>c.charCodeAt(0)),tagAddr);
    inst._CNTV_InitPlayer(tagAddr);
    inst._CNTV_UpdatePlayer(tagAddr);
    inst._CNTV_UpdatePlayer(tagAddr);
    for(const n of nals){
      const enc=new Uint8Array(n.hex.match(/../g).map(x=>parseInt(x,16)));
      const len=enc.length;
      // 布局: [header][payload][host]
      const addr=inst._jsmalloc(len+1+host.length+64);
      inst.HEAP8[addr]=enc[0];
      inst.HEAP8.set(enc.subarray(1),addr+1);
      inst.HEAP8.set(Array.from(host,c=>c.charCodeAt(0)),addr+len+1);
      const addr2=inst._jsmalloc(tag.length+1);
      inst.HEAP8.set(Array.from(tag,c=>c.charCodeAt(0)),addr2);
      const before=Array.from(inst.HEAP8.subarray(addr,addr+len));
      const ret=inst._CNTV_jsdecLive8(addr2,addr,len+1,host.length);
      const after=Array.from(inst.HEAP8.subarray(addr,addr+ret));
      let dc=0,fd=-1;
      for(let i=0;i<Math.min(before.length,after.length);i++) if(before[i]!==after[i]){dc++;if(fd<0)fd=i;}
      out.push({type:n.type,len,ret,diffCount:dc,firstDiff:fd,
        beforeHead:before.slice(0,48),afterHead:after.slice(0,48)});
      inst._jsfree(addr); inst._jsfree(addr2);
    }
    return {out};
  },nals);
  console.log(JSON.stringify(results,null,2).slice(0,6000));
  fs.writeFileSync('wasm_decrypt_result.json',JSON.stringify(results,null,2));
  await browser.close();
})().catch(e=>{console.error('FATAL',e);process.exit(1)});
