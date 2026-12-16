const { chromium } = require('playwright');
(async()=>{
 const b=await chromium.launch(); const p=await b.newPage();
 const errs=[]; p.on('pageerror',e=>errs.push('PAGEERR '+e.message));
 await p.addInitScript(()=>{ localStorage.setItem('dummy:aikeys',JSON.stringify([{p:'groq',k:'gsk_abc'},{p:'groq',k:'abcdefghijklmnopqrstuvwxyz123456'}])); });
 await p.goto('file:///home/claude/d.u.m.m.y/index.html'); await p.waitForTimeout(1200);
 const r=await p.evaluate(async()=>{
   const rows=GroqMind.rows().map(x=>x.p);
   let calls=[]; NativeNet.post=async(url,h,body)=>{calls.push(url); return {status: calls.length<2?429:200, text: calls.length<2?'{"error":{"message":"rate"}}':JSON.stringify({choices:[{message:{content:'{"a":1}'}}],usage:{total_tokens:10}})};};
   const id0=Energy.rid('groq',PROV.groq.main,0), id1=Energy.rid('mistral',PROV.gemini.main,1);
   Energy.rest[id0]=Date.now()+600000; Energy.rest[id1]=Date.now()+600000;
   window.DummyApp={netPost(){}, ear:1};
   const out=await Mind.json({prompt:'x'}).catch(e=>'ERR '+JSON.stringify(e));
   return {rows,out,calls,style:styleNow()};
 });
 console.log(JSON.stringify(r)); console.log(errs.join('\n')||'no errors'); await b.close();
})();
