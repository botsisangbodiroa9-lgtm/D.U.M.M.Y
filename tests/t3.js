const { chromium } = require('playwright');
(async()=>{const b=await chromium.launch();const p=await b.newPage();const errs=[];p.on('pageerror',e=>errs.push(String(e)));
await p.addInitScript(()=>{localStorage.setItem('dummy:fresh3','1');localStorage.setItem('dummy:soul7','1');localStorage.setItem('dummy:aikeys',JSON.stringify([{p:'groq',k:'gsk_abc'}]));});
await p.goto('file:///home/claude/d.u.m.m.y/index.html');await p.waitForTimeout(1200);
const r=await p.evaluate(()=>{
 const out={};
 for(const t of ["call me now","call me right now please","remind me now to stretch","call me in 10 minutes","call me","call me at 5pm"]){const x=parseReminder(t);out[t]=x?(x.need?'NEED TIME':x.error||(Math.round((x.at-Date.now())/1000)+'s '+x.kind)):null;}
 const now=Date.now(); state.history=[{role:'user',content:'remind me about the gym, I will go in two hours',t:now-7500000},{role:'assistant',content:'Okay, two hours.',t:now-7490000},{role:'user',content:'go away',t:now-1000}];
 out.note=timeNote();
 out.strip=noTags('[08:56] Hello there');
 out.id=identity().includes('HOW TO BE SMART');
 return out;});
console.log(JSON.stringify(r,null,1),errs.length?errs:'no errors');await b.close();})();
