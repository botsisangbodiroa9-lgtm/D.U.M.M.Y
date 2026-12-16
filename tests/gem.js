const { chromium } = require('playwright');
(async()=>{
 const b=await chromium.launch(); const p=await b.newPage(); const errs=[]; p.on('pageerror',e=>errs.push('PAGEERR '+e.message));
 await p.addInitScript(()=>{ localStorage.setItem('dummy:fresh3','1'); localStorage.setItem('dummy:aikeys',JSON.stringify([{p:'groq',k:'gsk_abc'},{p:'gemini',k:'AIzaXYZ'},{p:'openrouter',k:'sk-or-v1-abc'}])); });
 await p.goto('file:///home/claude/d.u.m.m.y/index.html'); await p.waitForTimeout(1000);
 const r=await p.evaluate(async()=>{
  const log=[]; let mode='gem';
  const lim=()=>new Response(JSON.stringify({error:{message:'Rate limit reached tokens per day (TPD): Limit 200000, Used 199999. Please try again in 2h.'}}),{status:429,headers:{'retry-after':'7200'}});
  window.fetch=async(url,o)=>{
    if(/generativelanguage.*\/models$/.test(url)) return new Response(JSON.stringify({data:[{id:'models/gemma-4-e2b-it'},{id:'models/gemma-4-31b-it'},{id:'models/gemini-flash-lite-latest'}]}),{status:200});
    if(/openrouter.ai\/api\/v1\/models/.test(url)) return new Response(JSON.stringify({data:[{id:'x/foo:free',pricing:{prompt:'0',completion:'0'},context_length:32000},{id:'openai/gpt-oss-20b:free',pricing:{prompt:'0',completion:'0'},context_length:131000},{id:'qwen/qwen3-x:free',pricing:{prompt:'0',completion:'0'},context_length:40000},{id:'paid/m',pricing:{prompt:'0.1',completion:'0.1'},context_length:99999}]}),{status:200});
    log.push('groq:'+JSON.parse(o.body).model); return lim(); };
  NativeNet.post=async(url,h,body)=>{ const j=JSON.parse(body); const who=/google/.test(url)?'gem':'or'; log.push(who+':'+j.model+(j.messages.some(m=>m.role==='system')?'+sys':'')+(j.reasoning_effort?'/r':''));
    if(who==='gem' && /lite/.test(j.model)) return {status:429,text:JSON.stringify({error:{message:'quota exceeded for metric requests per day'}}),h:{}};
    if(mode==='or' && who==='gem') return {status:429,text:'{"error":{"message":"quota"}}',h:{}};
    return {status:200,text:JSON.stringify({choices:[{message:{content:'<think>x</think>hello from '+who+':'+j.model}}],usage:{total_tokens:40}}),h:{}}; };
  window.DummyApp={notifyNow(){log.push('NOTIFY')}};
  await GroqMind.discoverOthers();
  const found=JSON.parse(localStorage.getItem('dummy:models2'));
  const o1=await GroqMind.call([{role:'system',content:'SYS'},{role:'user',content:'hi'}],'default',null,null).catch(e=>'ERR '+JSON.stringify(e));
  const l1=log.splice(0); mode='or'; Energy.rest={};
  const o2=await GroqMind.call([{role:'system',content:'SYS'},{role:'user',content:'hi'}],'default',null,null).catch(e=>'ERR '+JSON.stringify(e));
  return {found:{g:found.gemini.ids,o:found.openrouter.ids},o1,l1,o2,l2:log.splice(0),out:Energy.out};
 });
 console.log(JSON.stringify(r,null,1)); console.log(errs.join('\n')||'no errors'); await b.close();
})();
