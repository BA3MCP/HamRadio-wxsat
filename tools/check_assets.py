"""Static source/release asset checks; no Minecraft launch. Run from any directory."""
import json,re,sys,zipfile,struct,hashlib
from pathlib import Path
from models import P,G
Z=zipfile.ZipFile(sys.argv[1]) if len(sys.argv)>1 else None

def read(path):
 return Z.read(path) if Z else (P/'src/main/resources'/path).read_bytes()
def load(path):return json.loads(read(path))
def png(path,size):
 b=read(path);assert b[:8]==b'\x89PNG\r\n\x1a\n' and struct.unpack('>2I',b[16:24])==size,path
 return b

def modelref(key):return 'assets/hamradio_wxsat/models/'+key.removeprefix('hamradio_wxsat:')+'.json'
def texref(key):return 'assets/hamradio_wxsat/textures/'+key.removeprefix('hamradio_wxsat:')+'.png'

items=[x for _,seq in G for x in seq.split()];seen={}; ids='hamradio_wxsat:'
meta=load('fabric.mod.json');assert meta['id']=='hamradio_wxsat' and meta['depends']['fabricloader']=='>=0.20.1' and meta['depends']['fabric-api']=='>=0.161.0' and meta['depends']['hamradio']=='=3.2.3'
if Z:
 assert meta['version']=='1.0.0'
 assert not any(n.startswith('assets/hamradio/') or n in ('radio/HamRadio.class','radio/Device.class','radio/orbit/Orbit.class') or n.endswith('hamradio-3.2.3.jar') for n in Z.namelist())
 for path in ('wxsat/mixin/ReelMixin.class','wxsat/mixin/PersonalScreenMixin.class','wxsat/client/EquipmentRenderer.class','wxsat/client/StationScreen.class'):
  assert path in Z.namelist(),path
assert len(items)==len(set(items))==47
for name in items:
 a='assets/hamradio_wxsat';r=load(f'{a}/items/{name}.json')['model'];assert r['type']=='minecraft:model' and r['model']==ids+'block/'+name
 m=load(modelref(r['model']));assert len(m['elements'])>=3 and m['textures']['1']==ids+'item/'+name
 assert any(f['texture']=='#1' for e in m['elements'] for f in e['faces'].values()),name
 png(texref(m['textures']['0']),(64,32));raw=png(texref(m['textures']['1']),(16,16))
 candidates=list((P/'artwork').glob('*/'+name+'_swatch.png'));assert len(candidates)==1 and candidates[0].read_bytes()==raw,name
 for e in m['elements']:
  assert all(-16<=x<y<=32 for x,y in zip(e['from'],e['to'])),(name,e['from'],e['to'])
  if 'rotation' in e:assert e['rotation']['axis'] in 'xyz' and e['rotation']['angle'] in (-45,-22.5,0,22.5,45)
 for suffix in ('_mount','_head') if name in G[0][1].split() or name=='rotator' else ():
  r=load(f'{a}/items/{name}{suffix}.json')['model'];g=load(modelref(r['model']));assert g['elements'] and g['textures']['0']==m['textures']['0']
 lang=load(f'{a}/lang/zh_cn.json');assert 'item.'+ids.replace(':','.')+name in lang or 'block.'+ids.replace(':','.')+name in lang
 recipe=load(f'data/hamradio_wxsat/recipe/{name}.json');assert recipe['result']['id']==ids+name
 if 'pattern' in recipe:
  rows=[[recipe['key'].get(c,' ') for c in row] for row in recipe['pattern'] if row.strip()]
  cols=[i for i in range(len(rows[0])) if any(row[i]!=' ' for row in rows)];pat=tuple(tuple(row[min(cols):max(cols)+1]) for row in rows);signature=min(pat,tuple(row[::-1] for row in pat))
 else:signature=tuple(sorted(recipe['ingredients']))
 assert signature not in seen,(name,seen.get(signature));seen[signature]=name
print(f'{len(items)} equipment IDs, distinct recipes, final game model + texture bindings; parent not embedded' if Z else f'{len(items)} equipment IDs, distinct recipes, model + texture bindings')
