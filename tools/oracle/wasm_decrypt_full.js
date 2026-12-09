const puppeteer = require('puppeteer-core');
const fs=require('fs');
(async () => {
  // 从 browser_ts.ts 解析所有视频NAL (PID 0x101)
  const d=fs.readFileSync('browser_ts.ts');
  const pkts=[]; for(let i=0;i+188<=d.length;i+=188) pkts.push(d.subarray(i,i+188));
  let vd=[];
  for(const p of pkts){
    if(p[0]!==0x47) continue;
    const pid=((p[1]&0x1f)<<8)|p[2];
    if(pid!==0x101) continue;
    const afc=(p[3]>>4)&3; let off=4;
    if(afc===2||afc===3) off+=1+p[4];
    for(let j=off;j<188;j++) vd.push(p[j]);
  }
  vd=Uint8Array.from(vd);
  // 找NAL起始码
  const positions=[];
  for(let i=0;i+2<vd.length;i++) if(vd[i]===0&&vd[i+1]===0&&vd[i+2]===1) positions.push(i);
  const nals=[];
  for(let i=0;i<positions.length;i++){
    const st=positions[i]+3, en=(i+1<positions.length?positions[i+1]:vd.length);
    const nal=vd.subarray(st,en);
    if(nal.length>10) nals.push({type:nal[0]&0x1f, len:nal.length, data:Array.from(nal)});
  }
  console.error('NAL数:',nals.length);

  const browser = await puppeteer.launch({executablePath:'/usr/bin/chromium', headless:'new',
    args:['--no-sandbox','--disable-setuid-sandbox','--autoplay-policy=no-user-gesture-required','--disable-dev-shm-usage']});
  const page = await browser.newPage();
  await page.setUserAgent('Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36');
  await page.evaluateOnNewDocument(() => {
    let _mod=null;
    Object.defineProperty(window,'CNTVModule',{configurable:true,get(){return _mod;},set(v){
      const o=v; _mod=function(...a){const inst=o.apply(this,a); window.__inst=inst; return inst;};
    }});
  });
  await page.goto('https://tv.cctv.com/live/cctv1/', {waitUntil:'networkidle2', timeout:45000});
  await new Promise(r=>setTimeout(r,10000));
  const decrypted=await page.evaluate((nals)=>{
    const inst=window.__inst;
    const host='https://tv.cctv.com', tag='h5player_player';
    const tagAddr=inst._jsmalloc(tag.length+2048);
    inst.HEAP8.fill(0,tagAddr,tagAddr+tag.length+2048);
    inst.HEAP8.set(Array.from(tag,c=>c.charCodeAt(0)),tagAddr);
    inst._CNTV_InitPlayer(tagAddr);
    inst._CNTV_UpdatePlayer(tagAddr);
    inst._CNTV_UpdatePlayer(tagAddr);
    const out=[];
    for(const n of nals){
      // 只解密 type 1/5，其它直通
      if(n.type!==1 && n.type!==5){ out.push(n.data); continue; }
      const enc=Uint8Array.from(n.data), len=enc.length;
      const addr=inst._jsmalloc(len+1+host.length+64);
      inst.HEAP8[addr]=enc[0];
      inst.HEAP8.set(enc.subarray(1),addr+1);
      inst.HEAP8.set(Array.from(host,c=>c.charCodeAt(0)),addr+len+1);
      const addr2=inst._jsmalloc(tag.length+1);
      inst.HEAP8.set(Array.from(tag,c=>c.charCodeAt(0)),addr2);
      const ret=inst._CNTV_jsdecLive8(addr2,addr,len+1,host.length);
      const dec=Array.from(inst.HEAP8.subarray(addr,addr+ret));
      out.push(dec);
      inst._jsfree(addr); inst._jsfree(addr2);
    }
    inst._CNTV_UnInitPlayer(tagAddr);
    return out;
  },nals);
  fs.writeFileSync('decrypted_nals.json',JSON.stringify(decrypted));
  // 重建 TS: 把解密后的NAL拼回PES再封装。简化：直接输出 concatenation 供分析
  console.error('解密后NAL数:',decrypted.length);
  await browser.close();
})().catch(e=>{console.error('FATAL',e);process.exit(1)});
