const { chromium } = require('playwright');
(async()=>{const b=await chromium.launch();const p=await b.newPage();
await p.addInitScript(()=>{localStorage.setItem('dummy:aikeys',JSON.stringify([{p:'groq',k:'gsk_abc'}]));localStorage.setItem('dummy:fresh3','1');});
const errs=[];p.on('pageerror',e=>errs.push(String(e)));
await p.goto('file:///home/claude/d.u.m.m.y/index.html');await p.waitForTimeout(1200);
const r=await p.evaluate(()=>{const yes=["rest","go rest","you should rest","You should sleep.","I told you to sleep","I said sleep","I want you to sleep","I need you to sleep now","go to bed","you should go to bed","go to sleep dummy","sleep please","just sleep already","go and sleep","time for you to sleep","sleep tight","you must sleep","sleep now","dummy sleep","get some rest","go away","you need to rest","go sleep","sleep!"];
const no=["I need to sleep","I want to sleep","I need to rest","I'm going to bed","I should go to bed","what is sleep","tell me about sleep","do you sleep","help me sleep better","I told her to sleep","remind me to sleep at 10","i want to go to bed","let me sleep","tell me a bedtime story"];
return {missed:yes.filter(x=>!SLEEP.test(x)),wrong:no.filter(x=>SLEEP.test(x)),ident:identity().includes('WHO IS WHO')}});
console.log(JSON.stringify(r),errs.length?errs:'no errors');await b.close();})();
