const puppeteer = require('puppeteer-core');
const fs = require('fs');
(async () => {
  const browser = await puppeteer.launch({executablePath:'/usr/bin/chromium', headless:'new',
    args:['--no-sandbox','--disable-setuid-sandbox','--autoplay-policy=no-user-gesture-required','--disable-dev-shm-usage']});
  const page = await browser.newPage();
  await page.setUserAgent('Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36');

  // 在 worker.js 脚本加载前注入：hook CNTVModule 工厂函数
  await page.evaluateOnNewDocument(() => {
    window.__wasmCalls = [];
    window.__wasmState = {};
    // worker.js 定义 var CNTVModule = function(){...return function(CNTVModule){...}}
    // 用 Object.defineProperty 拦截 CNTVModule 赋值
    let _mod = null;
    Object.defineProperty(window, 'CNTVModule', {
      configurable: true,
      get(){ return _mod; },
      set(v){
        // v 是工厂函数，包装它
        const origFactory = v;
        const wrapped = function(...args){
          const inst = origFactory.apply(this, args);
          // inst 是 wasm module 实例，hook 它的导出函数
          if (inst && !inst.__hooked) {
            inst.__hooked = true;
            const fnNames = Object.keys(inst).filter(k => /CNTV_|jsdec|InitPlayer|UpdatePlayer|UnInit|GetDecrypt|GetAudio/i.test(k) && typeof inst[k]==='function');
            window.__wasmState.availableFns = fnNames;
            for (const name of fnNames) {
              const orig = inst[name];
              inst[name] = function(...a){
                // 记录调用，重头函数记参数
                const rec = {fn:name, args:a.map(x=>typeof x==='number'?x:(typeof x))};
                if (window.__wasmCalls.length < 200) window.__wasmCalls.push(rec);
                return orig.apply(this, a);
              };
            }
          }
          return inst;
        };
        _mod = wrapped;
      }
    });
  });

  await page.goto('https://tv.cctv.com/live/cctv1/', {waitUntil:'networkidle2', timeout:45000});
  await new Promise(r=>setTimeout(r,10000));
  const result = await page.evaluate(()=>({
    availableFns: window.__wasmState.availableFns,
    callCount: window.__wasmCalls.length,
    calls: window.__wasmCalls.slice(0,120),
    // 关键：抓 CNTV_UpdatePlayer 的返回值 (vmpTag)
    vmpTags: window.__wasmCalls.filter(c=>/UpdatePlayer/i.test(c.fn)).map(c=>c.ret)
  }));
  console.log('=== wasm 可用函数 ===');
  console.log(JSON.stringify(result.availableFns,null,2));
  console.log('\n=== 调用序列 (前120) ===');
  console.log(JSON.stringify(result.calls,null,2).slice(0,15000));
  fs.writeFileSync('wasm_calls.json', JSON.stringify(result,null,2));
  await browser.close();
})().catch(e=>{console.error('FATAL',e);process.exit(1)});
