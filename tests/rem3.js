const { chromium } = require('playwright');
(async()=>{const b=await chromium.launch();const p=await b.newPage();const errs=[];p.on('pageerror',e=>errs.push(String(e)));
await p.addInitScript(()=>{localStorage.setItem('dummy:fresh3','1');localStorage.setItem('dummy:aikeys',JSON.stringify([{p:'groq',k:'gsk_abc'}]));
 window.__al=[];window.DummyApp={addAlarm(at,ti,tx,rp,kd){const id=String(100+__al.length);__al.push({id,at:+at,text:tx,kind:kd});return id},alarms(){return JSON.stringify(__al)},cancelAlarm(){},calendar(){return "[]"},voiceOn(){return false}};});
await p.goto('file:///home/claude/d.u.m.m.y/index.html');await p.waitForTimeout(1200);
const r=await p.evaluate(async()=>{const o=[];
 for(const t of ["set a reminder for workout 9 o'clock pm","set a reminder for workout at nine now","set a reminder for workout 9 o'clock pm","remind me to work out at 9 pm","set a reminder for workout 9 o'clock pm","remind me at 9:30 pm to call mum","call me at 9 pm about the workout","set an alarm for 6 am","wake me at 5:30","set a timer for 10 minutes","set a timer for 10 minutes"]){ o.push([t, await localCommand(t)]); }
 o.push(['stored', __al.length]); return o});
console.log(JSON.stringify(r,null,1),errs.length?errs:'no errors');await b.close();})();
