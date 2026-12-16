const { chromium } = require('playwright');
(async()=>{const b=await chromium.launch();const p=await b.newPage();const errs=[];p.on('pageerror',e=>errs.push(e.message));
await p.goto('file:///home/claude/d.u.m.m.y/index.html');await p.waitForTimeout(800);
const r=await p.evaluate(()=>{const t=["sir (patiently) it is time for workout (short pause) come on now it's easy.... (energetic and encouraging) YOU CAN DO IT","(loud) THIS IS NOOOOOT WHAT I SAID... SIIIRRRRR","(Low voice) I'm sorry... Can you please forgive me? (Bribing) I'll make it up","{laugh} fine {shout} go","the name(s) and (see below) are fine, call me (maybe)","half (pa","wait (a bit","and so (the 9 things) stay"];
const o=t.map(x=>[noDir(x).replace(/\s+/g," ").trim()]);
// streaming carry
Say.reset(); const sent=[]; window.DummyApp={speakBegin(){},speakPart(c){sent.push(c)},speakEnd(){}, speak(){}}; viaNotif=false;
Say.say("sir (patiently) it is time for workout."); Say.say("Come on now it's easy."); Say.say("(laugh) ok."); Say.say("Then go.");
return {o,sent,soul:state.soul&&state.soul.includes("round brackets")}});
console.log(JSON.stringify(r,null,1),errs);await b.close()})();
