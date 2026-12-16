const { chromium } = require('playwright');
(async()=>{const b=await chromium.launch();const p=await b.newPage({viewport:{width:800,height:1280}});const errs=[];p.on('pageerror',e=>errs.push(String(e)));
await p.addInitScript(()=>{let st={has:false,on:true,voice:''};const calls=[];window.__c=calls;
 window.DummyApp={voiceOn:()=>true,voices:()=>'[{"id":"edge:x","label":"X"}]',voiceId:()=>'edge:x',pickVoice(){},voiceNote:()=>'',setVoice(){},fishState:()=>JSON.stringify(st),fishSave(k,v){calls.push(['save',k,v]);st.has=!!k||st.has;st.voice=v},fishOn(o){st.on=o},fishClear(){st.has=false},fishTry(){calls.push("try")},speak(){},ack:()=>true,hasKey:()=>true,getKey:()=>'',netPost(){},};});
await p.goto('file:///home/claude/d.u.m.m.y/index.html');await p.waitForTimeout(1200);
const r=await p.evaluate(()=>{const o={};o.box=!$("#fishBox").hidden;$("#fishKey").value="abc 123";$("#fishVoiceId").value="v1";$("#fishSave").click();o.calls=window.__c;o.ph=$("#fishKey").placeholder;return o});
console.log(JSON.stringify(r),errs.length?errs:'no errors');await b.close()})();
