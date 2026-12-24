import {pitch,readout,note,presets} from './dsp.mjs';
const $=id=>document.getElementById(id);
const cz=(navigator.language||'').startsWith('cs'),tr=(e,c)=>cz?c:e;
const labels=['Chromaticky','Kytara · standard','Kytara · Drop D','Basa · 4 struny','Basa · 5 strun','Basa · Drop G','Ukulele · vysoké G'];
if(cz){document.documentElement.lang='cs';document.querySelector('header small').textContent='NÁSTROJOVÁ LADIČKA';
 ['Ladění','Cílová struna','Referenční výška (A4)'].forEach((v,i)=>document.querySelectorAll('label')[i].textContent=v);$('privacy').textContent='Zvuk z mikrofonu neopouští zařízení.'}
let saved={};try{saved=JSON.parse(localStorage.getItem('intoniva.web.settings.v1'))||{}}catch{}
try{const raw=JSON.parse(localStorage.getItem("intoniva.custom.v1"));if(Array.isArray(raw)&&raw.length>0&&raw.length<=12&&raw.every(n=>Number.isInteger(n)&&n>=18&&n<=83))presets.Custom=raw}catch{} const keys=Object.keys(presets); keys.forEach((v,i)=>$('preset').add(new Option(cz?(labels[i]||v):v,v)));
$('preset').value=keys.includes(saved.preset)?saved.preset:keys[1];
let ref=Number(saved.ref);if(!Number.isFinite(ref)||ref<410||ref>480)ref=440;
$('ref').value=ref;
function save(){try{localStorage.setItem('intoniva.web.settings.v1',JSON.stringify({preset:$('preset').value,ref}));}catch{}}
function populate(){const s=presets[$('preset').value];$('target').replaceChildren(new Option(tr('Automatic','Automaticky'),''));s.forEach((m,i)=>$('target').add(new Option((s.length-i)+' · '+note(m),String(m))));$('target').disabled=!s.length;}
populate();
let session=null,seq=0,pending=false;
function clear(){for(const [k,v] of [['note','—'],['hz','— Hz'],['cents','— ¢'],['guide',session?tr('Listening…','Poslouchám…'):tr('Ready when you are','Připraveno')]])$(k).textContent=v;$('scale').className='';$('needle').style.left='50%';}
function buttons(){const active=!!session;$('mic').disabled=pending;$('mic').setAttribute('aria-pressed',String(active));$('mic').textContent=pending?tr('Requesting microphone…','Žádám o mikrofon…'):active?tr('Stop microphone','Vypnout mikrofon'):tr('Start microphone','Zapnout mikrofon');$('state').textContent=active?tr('MIC LIVE','MIKROFON ZAP.'):tr('MIC OFF','MIKROFON VYP.');$('refLabel').textContent='A4 · '+ref+' Hz';}
function stop(message){++seq;const s=session;session=null;pending=false;if(s){clearInterval(s.timer);s.stream.getTracks().forEach(t=>t.stop());s.source.disconnect();s.analyser.disconnect();s.ctx.close().catch(()=>{});}clear();buttons();$('status').textContent=message||tr('Pluck one open string at a time.','Rozezvuč vždy jednu prázdnou strunu.');}
function update(s){if(session!==s)return;s.analyser.getFloatTimeDomainData(s.buf);const hz=pitch(s.buf,s.ctx.sampleRate);if(!hz){if(++s.misses>=4){s.history=[];clear()}return;}s.misses=0;s.history.push(hz);if(s.history.length>3)s.history.shift();const order=[...s.history].sort((a,b)=>a-b);const shown=order[Math.floor(order.length/2)];const locked=$('target').value;
 const p=readout(shown,ref,presets[$('preset').value],locked===''?null:Number(locked));const c=Math.round(p.cents);
 $('note').textContent=p.name;$('hz').textContent=shown.toFixed(2)+' Hz';$('cents').textContent=(c>0?'+':'')+c+' ¢';$('guide').textContent=Math.abs(c)<=5?tr('In tune','Naladěno'):c<0?tr('Flat · tune up','Nízký tón · zvýšit'):tr('Sharp · tune down','Vysoký tón · snížit');
 $('scale').className=Math.abs(c)<=5?'active good':'active';$('needle').style.left=(Math.max(-50,Math.min(50,c))+50)+'%';}
async function start(){if(pending)return;if(session){stop();return}if(!navigator.mediaDevices?.getUserMedia){stop(tr('Microphone requires HTTPS or localhost and a supported browser.','Mikrofon vyžaduje HTTPS nebo localhost a podporovaný prohlížeč.'));return;}
 const id=++seq;pending=true;buttons();let ctx,stream;
 try{const Audio=window.AudioContext||window.webkitAudioContext;ctx=new Audio();await ctx.resume();
 stream=await navigator.mediaDevices.getUserMedia({audio:{echoCancellation:false,noiseSuppression:false,autoGainControl:false},video:false});
 if(seq!==id||document.hidden){stream.getTracks().forEach(t=>t.stop());await ctx.close();return;}
 const source=ctx.createMediaStreamSource(stream),analyser=ctx.createAnalyser();analyser.fftSize=ctx.sampleRate>60000?16384:8192;source.connect(analyser);
 const s={ctx,source,analyser,stream,buf:new Float32Array(analyser.fftSize),history:[],misses:0};session=s;pending=false;buttons();clear();$('status').textContent=tr('Pluck a single string, then let it ring.','Rozezvuč jednu strunu a nech ji znít.');stream.getTracks()[0].addEventListener('ended',()=>{if(session===s)stop();},{once:true});s.timer=setInterval(()=>update(s),100);
 }catch(e){stream?.getTracks().forEach(t=>t.stop());if(ctx&&ctx.state!=='closed')ctx.close().catch(()=>{});if(seq===id)stop(e.name==='NotAllowedError'?tr('Microphone denied. Allow it in site settings and try again.','Mikrofon zamítnut. Povol ho v nastavení webu a zkus znovu.'):tr('Microphone unavailable. Check your input and try again.','Mikrofon není dostupný. Zkontroluj vstup a zkus znovu.'));}}
$('mic').onclick=start;$('preset').onchange=()=>{populate();save();if(session)session.history=[];clear()};$('target').onchange=()=>{if(session)session.history=[];clear()};$('ref').onchange=()=>{const v=$('ref').valueAsNumber;if(Number.isFinite(v)&&v>=410&&v<=480){ref=Math.round(v*100)/100;save()}$('ref').value=ref;buttons()};
document.addEventListener('visibilitychange',()=>{if(document.hidden&&(session||pending))stop()});window.addEventListener('pagehide',()=>{if(session||pending)stop()});stop();
if('serviceWorker' in navigator){navigator.serviceWorker.register('./sw.js').then(()=>navigator.serviceWorker.ready).then(()=>{$('offline').textContent=tr('Available offline','Dostupné offline')}).catch(()=>{$('offline').textContent=tr('Online mode','Online režim')});}
