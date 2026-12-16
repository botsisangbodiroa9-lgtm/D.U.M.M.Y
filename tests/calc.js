const { chromium } = require('playwright');
(async()=>{
 const b=await chromium.launch(); const p=await b.newPage({viewport:{width:800,height:1280}});
 const errs=[]; p.on('pageerror',e=>errs.push('PAGEERR '+e.message));
 await p.addInitScript(()=>{ window.__log=[]; window.DummyApp=new Proxy({stopSpeak(){}, partSync(){return true}, voiceOn(){return true}, speakPart(){}, speakBegin(){}, speakEnd(){}},{get:(t,k)=>k in t?t[k]:(()=>"")}); });
 await p.goto('file:///home/claude/d.u.m.m.y/index.html'); await p.waitForTimeout(1500);
 const r=await p.evaluate(async()=>{
  const out={};
  for (const q of ["what is 15% of 340","what's 12 times 8 plus 5","calculate (3+4)*2.5","how much is 1,200 divided by 8","I was born on 2006-10-25","call me at 9","what is 7 squared","10 - 3 - 2"]) out[q]=calcNote(q).replace(/\n/g,' ').slice(0,90);
  // subtitles: simulate
  const d=document.createElement('div'); d.className='msg typing'; document.body.append(d);
  Sub.start(d,"Hello there my friend, how are you doing today? I am fine.");
  const snaps=[]; dummyPart("Hello there my friend, how are you doing today?", 1000);
  snaps.push(d.textContent);
  await new Promise(r=>setTimeout(r,450)); snaps.push(d.textContent);
  await new Promise(r=>setTimeout(r,700)); snaps.push(d.textContent);
  dummyPart("I am fine.", 600); snaps.push(d.textContent);
  await new Promise(r=>setTimeout(r,700)); snaps.push(d.textContent);
  dummyTalk(false); snaps.push(d.textContent+"|"+Sub.on);
  for (let i=0;i<10;i++){ dummyLevel(.2); }
  return {out,snaps,mode:Orb.mode()};
 });
 console.log(JSON.stringify(r,null,1)); console.log(errs.join('\n')||'no errors'); await b.close();
})();
