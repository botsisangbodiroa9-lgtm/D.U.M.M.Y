const {chromium}=require('playwright');
(async()=>{const b=await chromium.launch();const p=await b.newPage();const errs=[];p.on('pageerror',e=>errs.push(e.message));
await p.addInitScript(()=>{window.__sent=[];window.DummyApp={addAlarm:()=>0,chatNotify:t=>window.__sent.push(t),wakeOn:()=>false,speak:()=>{},voiceOn:()=>false,openApp:()=>"x",log:()=>{}};});
await p.goto('file:///home/claude/d.u.m.m.y/index.html');await p.waitForTimeout(1500);
const r=await p.evaluate(async()=>{const o=[];for(const q of ["Send me a text","dummy can you send me a text please","send me a message saying hello there","text me a note about the royals","send me a text to the royals"]){let r=null;try{r=await localCommand(q)}catch(e){r="ERR "+e.message}o.push([q,r,window.__sent.slice(-1)[0]])}return o});
console.log(JSON.stringify(r,null,1),errs);await b.close()})();
