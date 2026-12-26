import {readFile, writeFile, mkdir} from 'node:fs/promises';
const names=["studio.mjs","brand.png","app.mjs","dsp.mjs","icon-192.png","icon-512.png","index.html","manifest.webmanifest","mark.svg","style.css","sw.js",
  "blood.mjs","recording.mjs","song.mjs","song-worker.mjs","intoniva.wasm","blood-LICENSE.txt"];
const base=new URL('./',import.meta.url), dst=new URL('../docs/app/',base), check=process.argv.includes('--check');
if(!check)await mkdir(dst,{recursive:true});
for(const name of names){const bytes=await readFile(new URL(name,base)), target=new URL(name,dst);if(check){if(!bytes.equals(await readFile(target)))throw Error('Outdated Pages asset: '+name)}else await writeFile(target,bytes);}
console.log(names.length+' Pages assets '+(check?'verified':'synchronized'));
