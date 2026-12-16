const { chromium } = require('playwright');
(async()=>{
 const b=await chromium.launch(); const p=await b.newPage({viewport:{width:800,height:1280}});
 const errs=[]; p.on('pageerror',e=>errs.push('PAGEERR '+e.message));
 await p.addInitScript(()=>{ window.__stops=0; window.DummyApp=new Proxy({stopSpeak(){window.__stops++}},{get:(t,k)=>k in t?t[k]:(()=>"")}); });
 await p.goto('file:///home/claude/d.u.m.m.y/index.html'); await p.waitForTimeout(1200);
 await p.waitForTimeout(300); console.log(errs.join('\n')); const r=await p.evaluate(()=>{ window.dummyEar('interrupt',''); const a=window.__stops; speaking=true; document.getElementById('orbcore').click(); return {viaEar:a, afterTap:window.__stops}; });
 console.log(JSON.stringify(r)); console.log(errs.join('\n')||'no errors'); await b.close();
})();
