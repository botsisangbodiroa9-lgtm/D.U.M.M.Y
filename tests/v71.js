const { chromium } = require('playwright');
(async()=>{const b=await chromium.launch();const p=await b.newPage({viewport:{width:800,height:1280}});const errs=[];p.on('pageerror',e=>errs.push(e.message));
await p.addInitScript(()=>{window.__sent=[];window.DummyApp=new Proxy({partSync(){return true},voiceOn(){return true},stopSpeak(){},speak(t){window.__sent.push(t);setTimeout(()=>dummyTalk(false),30)}},{get:(t,k)=>k in t?t[k]:(()=>"")});});
await p.goto('file:///home/claude/d.u.m.m.y/index.html');await p.waitForTimeout(2000);
const r=await p.evaluate(async()=>{
 state.history.push({role:'assistant',content:"I am enjoying the game, which one would you like to play?",t:Date.now()});
 const o={};
 o.echo=echoOfHer("enjoying the game which one would you like to play");
 o.notEcho=echoOfHer("what game are you talking about");
 Caps.his("Can you set a reminder for my workout at nine tonight please and then tell me the weather for tomorrow");
 await new Promise(r=>setTimeout(r,1500)); o.sub=document.getElementById('subs').textContent+"|"+document.getElementById('subs').className;
 document.getElementById('voiceRow').hidden=false; document.getElementById('voiceTest').click();
 await new Promise(r=>setTimeout(r,1500)); o.vt=window.__sent.length+" "+document.getElementById('voiceMsg').textContent;
 return o;});
await p.screenshot({path:'v1.png'});
console.log(JSON.stringify(r),errs.length?errs:'no errors');await b.close()})();
