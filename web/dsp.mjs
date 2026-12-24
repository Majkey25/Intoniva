// Pure YIN estimator. Returns Hz or null; no dependencies and no I/O.
export function pitch(frame, rate) {
  if (!Number.isFinite(rate) || rate < 8000 || !frame?.length) return null;
  const step=Math.max(1,Math.floor(rate/11025)), fs=rate/step;
  const n=Math.floor(frame.length/step), hi=Math.ceil(fs/22), lo=Math.max(2,Math.floor(fs/1100));
  const win=Math.min(hi*2,n-hi-1); if(win<hi) return null;
  const a=new Float32Array(win+hi+1);
  let sum=0,sq=0;
  for(let i=0;i<a.length;i++){let s=0;for(let j=0;j<step;j++)s+=frame[i*step+j];s/=step;a[i]=s;sum+=s;sq+=s*s;}
  if(sq/a.length-(sum/a.length)**2<0.000006) return null;
  const d=new Float64Array(hi+1); d[0]=1; let total=0, pick=0;
  for(let lag=1;lag<=hi;lag++){let e=0;for(let i=0;i<win;i++){const v=a[i]-a[i+lag];e+=v*v;}
    total+=e;d[lag]=total?e*lag/total:1;
    if(lag>lo+1 && d[lag-1]<0.15 && d[lag]>=d[lag-1]){pick=lag-1;break;}
  }
  if(!pick)return null;
  let l=d[pick-1],m=d[pick],r=d[pick+1],den=l-2*m+r;
  const off=den?Math.max(-0.5,Math.min(0.5,(l-r)/(2*den))):0;
  const hz=fs/(pick+off); return hz>=22&&hz<=1100?hz:null;
}
export const presets={
 'Chromatic':[],'Guitar · standard':[40,45,50,55,59,64],'Guitar · Drop D':[38,45,50,55,59,64],
 'Bass · four strings':[28,33,38,43],'Bass · five strings':[23,28,33,38,43],
 'Bass · Drop G':[19,26,31,36,41],'Ukulele · high G':[67,60,64,69]};
Object.assign(presets,{'Guitar · DADGAD':[38,45,50,55,57,62],'Guitar · Open D':[38,45,50,54,57,62],'Guitar · Open G':[38,43,50,55,59,62],'7-string · standard':[35,40,45,50,55,59,64],'7-string · Drop A':[33,40,45,50,55,59,64],'8-string · standard':[30,35,40,45,50,55,59,64],'9-string · standard':[25,30,35,40,45,50,55,59,64],'Bass · BEAD':[23,28,33,38],'Bass · Drop D':[26,33,38,43],'Bass · six strings':[23,28,33,38,43,48],'Ukulele · low G':[55,60,64,69],'Ukulele · baritone':[50,55,59,64],'Violin / mandolin':[55,62,69,76],'Viola':[48,55,62,69],'Cello':[36,43,50,57]});
export function parseTuning(raw){const tokens=raw.trim().split(/[\s,]+/);if(tokens.length<1||tokens.length>12)return null;const ns=[];for(const token of tokens){const m=/^([A-G])([#b]?)([0-8])$/i.exec(token);if(!m)return null;const n=12*(1+Number(m[3]))+({C:0,D:2,E:4,F:5,G:7,A:9,B:11})[m[1].toUpperCase()]+(m[2]==='#'?1:m[2].toLowerCase()==='b'?-1:0);if(n<18||n>83)return null;ns.push(n)}return ns;}
export function tappedBpm(times){if(times.length<2)return null;const gaps=times.slice(1).map((n,i)=>n-times[i]).sort((a,b)=>a-b);const gap=gaps[Math.floor(gaps.length/2)];return Math.max(20,Math.min(400,Math.round(60000/gap)));}
export function note(m){return ['C','C♯','D','D♯','E','F','F♯','G','G♯','A','A♯','B'][((m%12)+12)%12]+(Math.floor(m/12)-1);}
export function readout(hz,ref,strings=[],locked=null){const m=69+12*Math.log2(hz/ref);
 const target=locked??(strings.length?strings.reduce((p,v)=>Math.abs(v-m)<Math.abs(p-m)?v:p):Math.round(m));
 return {target,name:note(target),cents:100*(m-target)};}
