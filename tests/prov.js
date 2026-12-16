const { chromium } = require('playwright');
(async()=>{
 const b=await chromium.launch(); const p=await b.newPage(); const errs=[]; p.on('pageerror',e=>errs.push('PAGEERR '+e.message));
 await p.addInitScript(()=>{ localStorage.setItem('dummy:fresh3','1'); localStorage.setItem('dummy:aikeys',JSON.stringify([{p:'groq',k:'gsk_abc'},{p:'nvidia',k:'nvapi-abcdef'},{p:'zai',k:'abc123.defXYZ'},{p:'groq',k:'0123456789abcdef0123456789abcdef:tokentokentokentoken12345'}])); });
 await p.goto('file:///home/claude/d.u.m.m.y/index.html'); await p.waitForTimeout(1000);
 const r=await p.evaluate(async()=>{
  const log=[]; let lim=true;
  window.fetch=async(url,o)=>{ log.push('groq'); return new Response(JSON.stringify({error:{message:'Rate limit reached tokens per day (TPD): Limit 200000, Used 199999. Please try again in 2h.'}}),{status:429,headers:{'retry-after':'7200'}}); };
  NativeNet.post=async(url,h,body)=>{ const j=JSON.parse(body); log.push(url.replace(/https:\/\//,'').slice(0,60)+' | '+h.Authorization.slice(0,24)+' | '+j.model);
    if(/nvidia/.test(url)) return {status:404,text:'{"error":{"message":"model not found"}}',h:{}};
    if(/z\.ai/.test(url)) return {status:429,text:'{"error":{"message":"rate limit"}}',h:{}};
    return {status:200,text:JSON.stringify({choices:[{message:{content:'hello from cloudflare'}}],usage:{total_tokens:30}}),h:{}}; };
  window.DummyApp={notifyNow(){}};
  const rows=GroqMind.rows().map(x=>x.p);
  const o=await GroqMind.call([{role:'system',content:'SYS'},{role:'user',content:'hi'}],'default',null,null).catch(e=>'ERR '+JSON.stringify(e));
  return {rows,o,log};
 });
 console.log(JSON.stringify(r,null,1)); console.log(errs.join('\n')||'no errors'); await b.close();
})();
