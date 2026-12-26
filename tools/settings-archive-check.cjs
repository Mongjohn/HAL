const fs=require('node:fs/promises'),vm=require('node:vm'),assert=require('node:assert/strict');
(async()=>{
  const context={window:{},Blob,TextEncoder,TextDecoder,Map,Set,Uint8Array,Uint32Array,DataView,ArrayBuffer,Error,JSON};
  vm.createContext(context);vm.runInContext(await fs.readFile('app/src/main/assets/dashboard-editor/settings-archive.js','utf8'),context);
  const api=context.window.HalSettingsArchive,id='12345678-1234-1234-1234-123456789012_image.png';
  const settings={format:'hal-settings',version:1,appearance:{theme:'Calm'},uploadedArtwork:[{id,name:'image.png'}]};
  const image=new Blob([Uint8Array.from([123,45,67,89,101,0,234,17])]);
  const zip=await api.create(settings,new Map([[id,image]])),decoded=await api.read(zip);
  assert.equal(JSON.stringify(decoded.settings),JSON.stringify(settings));
  const raw=new Uint8Array(await zip.arrayBuffer());
  const damaged=raw.slice();const signature=[123,45,67,89,101,0,234,17];
  const offset=damaged.findIndex((value,i)=>value===123&&signature.every((v,n)=>damaged[i+n]===v));assert.ok(offset>0);damaged[offset]^=1;
  const badImage=await api.read(new Blob([damaged]));await assert.rejects(badImage.images(),/damaged/);
  const traversal=raw.slice(),needle=new TextEncoder().encode('artwork/');
  for(let i=0;i<traversal.length;i++)if(needle.every((v,n)=>traversal[i+n]===v))traversal.set(new TextEncoder().encode('../xxxx'),i);
  await assert.rejects(api.read(new Blob([traversal])),/Unsafe|unsupported/);
  const compressed=raw.slice(),view=new DataView(compressed.buffer);let central=-1;
  for(let i=0;i<compressed.length-4;i++)if(view.getUint32(i,true)===0x02014b50){central=i;break;}
  view.setUint16(central+10,8,true);await assert.rejects(api.read(new Blob([compressed])),/unsupported/);
  const invalidDirectory=raw.slice();new DataView(invalidDirectory.buffer).setUint16(raw.length-12,22,true);
  await assert.rejects(api.read(new Blob([invalidDirectory])),/directory/);
  await assert.rejects(api.read({size:api.maxBytes+1}),/at most 20/);
  await assert.rejects(api.create({...settings,uploadedArtwork:[{id:'../../escape.png',name:'bad'}]},new Map([['../../escape.png',image]])),/selection changed/);
  const jsonZip=await api.create({format:'hal-settings',version:1,weather:{card:'both'}},new Map());
  assert.equal((await api.read(jsonZip)).settings.weather.card,'both');
  console.log('HAL archive roundtrip, checksum, traversal, method, count and size checks passed');
})().catch(error=>{console.error(error);process.exitCode=1;});
