const { chromium } = require('playwright');
(async()=>{const b=await chromium.launch();const p=await b.newPage({viewport:{width:800,height:1280}});
await p.addInitScript(()=>{window.DummyApp=new Proxy({partSync(){return true},voiceOn(){return true}},{get:(t,k)=>k in t?t[k]:(()=>"")});});
await p.goto('file:///home/claude/d.u.m.m.y/index.html');await p.waitForTimeout(1500);
const r=await p.evaluate(()=>{state.lessons=["x y z test lesson here"];openBrainPortal();const m=document.getElementById('brainMem');return {sec:m.dataset.sec,secs:[...m.children].map(c=>c.className+':'+getComputedStyle(c).display),pe:getComputedStyle(m).pointerEvents}});
console.log(JSON.stringify(r));await b.close()})();
