const { chromium } = require('playwright');
(async()=>{
 const b=await chromium.launch(); const p=await b.newPage(); const errs=[]; p.on('pageerror',e=>errs.push('PAGEERR '+e.message));
 await p.addInitScript(()=>{ localStorage.setItem('dummy:aikeys',JSON.stringify([{p:'groq',k:'gsk_abc'}])); });
 await p.goto('file:///home/claude/d.u.m.m.y/index.html'); await p.waitForTimeout(1000);
 const r=await p.evaluate(async()=>{
  const log=[]; let mode='tpd';
  window.fetch=async(url,o)=>{ const body=JSON.parse(o.body); log.push(body.model+(body.reasoning_effort?'/r':'')+(body.max_completion_tokens?'/m':''));
    const h=new Headers();
    if(mode==='tpd' && /gpt-oss/.test(body.model)) return new Response(JSON.stringify({error:{message:'Rate limit reached for model on tokens per day (TPD): Limit 200000, Used 199900, Requested 3000. Please try again in 1h2m3s.'}}),{status:429,headers:{'retry-after':'3723'}});
    if(mode==='all') return new Response(JSON.stringify({error:{message:'Rate limit reached ... tokens per day (TPD): Limit 200000, Used 199999. Please try again in 2h.'}}),{status:429,headers:{'retry-after':'7200'}});
    if(mode==='big' ) return new Response(JSON.stringify({error:{message:'Request too large for model on tokens per minute (TPM): Limit 8000, Requested 9000'}}),{status:413});
    return new Response(JSON.stringify({choices:[{message:{content:'<think>hmm</think>hello there'}}],usage:{total_tokens:50}}),{status:200});};
  window.DummyApp={notifyNow(){log.push('NOTIFY')}};
  const o1=await GroqMind.call([{role:'user',content:'hi'}],'default',null,null).catch(e=>'ERR '+JSON.stringify(e));
  const l1=log.splice(0); mode='all'; Energy.rest={};
  const o2=await GroqMind.call([{role:'user',content:'hi'}],'default',null,null).catch(e=>'ERR '+e.code);
  const l2=log.splice(0), out=Energy.out; mode='big'; Energy.rest={}; Energy.out=false;
  const o3=await GroqMind.call([{role:'user',content:'hi'}],'default',null,null).catch(e=>'ERR '+e.code);
  return {o1,l1,o2,l2,out,o3,l3:log.splice(0),errText:errText({code:'rate_limited'})};
 });
 console.log(JSON.stringify(r,null,1)); console.log(errs.join('\n')||'no errors'); await b.close();
})();
