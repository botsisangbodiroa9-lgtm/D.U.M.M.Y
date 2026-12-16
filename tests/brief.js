const { chromium } = require('playwright');
(async()=>{const b=await chromium.launch();const p=await b.newPage();const errs=[];p.on('pageerror',e=>errs.push(String(e)));
await p.addInitScript(()=>{localStorage.setItem('dummy:fresh3','1');localStorage.setItem('dummy:aikeys',JSON.stringify([{p:'groq',k:'gsk_abc'}]));
 window.__al=[];window.DummyApp={addAlarm(at,ti,tx,rp,kd){const id=String(100+__al.length);__al.push({id,at:+at,text:tx,kind:kd});return id},alarms(){return JSON.stringify(__al)},cancelAlarm(){},calendar(){return "[]"},voiceOn(){return false}};});
await p.goto('file:///home/claude/d.u.m.m.y/index.html');await p.waitForTimeout(1200);
const r=await p.evaluate(async()=>{const o=[];
 for(const t of ["call me at 7 o'clock and brief me the weather and pull up daily updates","brief me at 7 in the morning","brief me","brief me tomorrow at 6:30 am","call me at 8 pm","what is 3 plus 4"]){ o.push([t, await localCommand(t)]); }
 o.push(['stored', __al.length]); return o});
console.log(JSON.stringify(r,null,1),errs.length?errs:'no errors');await b.close();})();
