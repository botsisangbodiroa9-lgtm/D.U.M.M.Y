const { chromium } = require('playwright');
(async()=>{
 const b=await chromium.launch(); const p=await b.newPage(); const errs=[]; p.on('pageerror',e=>errs.push(e.message));
 await p.addInitScript(()=>{ localStorage.setItem('dummy:aikeys',JSON.stringify([{p:'groq',k:'gsk_abc'}]));
   const r={}; for(const m of ['openai/gpt-oss-120b','openai/gpt-oss-20b','qwen/qwen3.8-27b','groq/compound-mini','groq/compound']) r[m]=Date.now()+5*3600000;
   localStorage.setItem('dummy:energy2',JSON.stringify({log:[],rest:r,lim:{}})); });
 await p.goto('file:///home/claude/d.u.m.m.y/index.html'); await p.waitForTimeout(800);
 const r=await p.evaluate(async()=>{ const log=[]; window.fetch=async(u,o)=>{log.push(JSON.parse(o.body).model); return new Response(JSON.stringify({choices:[{message:{content:'hi'}}],usage:{total_tokens:5}}),{status:200});};
   window.DummyApp={notifyNow(){log.push('NOTIFY')}};
   const out=await GroqMind.call([{role:'user',content:'x'}],'default',null,null).catch(e=>'ERR '+e.code); return {out,log,eo:Energy.out}; });
 console.log(JSON.stringify(r), errs.join('|')||'no errors'); await b.close(); })();
