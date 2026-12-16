const { chromium } = require('playwright');
(async()=>{const b=await chromium.launch();const p=await b.newPage();const errs=[];p.on('pageerror',e=>errs.push(e.message));
await p.addInitScript(()=>{localStorage.setItem('dummy:aikeys',JSON.stringify([{p:'groq',k:'gsk_abc'},{p:'gemini',k:'AIzaabc'}]));});
await p.goto('file:///home/claude/d.u.m.m.y/index.html');await p.waitForTimeout(1000);
const r=await p.evaluate(()=>{const o={};o.start=[Energy.real(),$("#eText").textContent];
const m=Energy.rowIds(0,"main");for(let i=0;i<100;i++)Energy.log.push({t:Date.now(),tok:1500,m});Energy.render();o.after=[Energy.real(),$("#eText").textContent,Energy.slotPct(0),Energy.slotPct(1)];
Energy.out=true;Energy.render();o.out=$("#eText").textContent;Energy.out=false;return o});
console.log(JSON.stringify(r,null,1),errs);await b.close()})();
