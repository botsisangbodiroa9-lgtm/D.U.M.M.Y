const { chromium } = require('playwright');
(async()=>{const b=await chromium.launch();const p=await b.newPage();const errs=[];p.on('pageerror',e=>errs.push(String(e)));
await p.addInitScript(()=>{localStorage.setItem('dummy:fresh3','1');localStorage.setItem('dummy:soul9','1');
 localStorage.setItem('dummy:hist',JSON.stringify({messages:[{role:'user',content:'earlier talk',t:Date.now()-5000}],learnedAt:0}));
 document.addEventListener('DOMContentLoaded',()=>{setTimeout(()=>{window.dummyAnswered&&dummyAnswered("the book chapter is ready")},0)});});
await p.goto('file:///home/claude/d.u.m.m.y/index.html');await p.waitForTimeout(4000);
console.log(JSON.stringify(await p.evaluate(()=>({booted:window.__booted,h:state.history.map(m=>m.role+': '+m.content)}))),errs);await b.close()})();
