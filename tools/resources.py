from models import *
import re
r=P/'src/main/resources';data=r/'data/hamradio_wxsat'; am=A/'models/block'; raw=A/'textures/item'; targettex=A/'textures/model'
zh={};en={};items=[]; blocks=[];compact=[]
for typ,id,eng,chn in re.findall(r'\b(ant|dev|gear|inline)\("([a-z_0-9]+)","([^"]+)","([^"]+)"', (P/'src/main/java/wxsat/Catalog.java').read_text()):
 if typ=='inline':id='inline_'+id
 if typ=='gear':key='item'
 elif typ=='inline' or id in ('sdr_node','sdr_dongle','splitter2','coax_switch'):key='item';compact.append(id)
 else:key='block';blocks.append(id)
 zh[f'{key}.hamradio_wxsat.{id}']=chn;en[f'{key}.hamradio_wxsat.{id}']=eng
for id,eng,chn in re.findall(r'\{"([a-z_]+)","([^"]+)","([^"]+)"\}',(P/'src/main/java/wxsat/Catalog.java').read_text()):
 if any(id in t[1].split() for t in G):zh['item.hamradio_wxsat.'+id]=chn;en['item.hamradio_wxsat.'+id]=eng
zh.update({'itemGroup.hamradio_wxsat.equipment':'HamRadio 气象地面站','tip.hamradio_wxsat.compact':'可左右双摆；空手潜行右键只拆这一件','tip.hamradio_wxsat.metres':'剩余馈管：%s 格','block.hamradio_wxsat.compact_mount':'双半格设备','block.hamradio_wxsat.antenna_part':'天线占地'})
en.update({'itemGroup.hamradio_wxsat.equipment':'HamRadio Weather Station','tip.hamradio_wxsat.compact':'Two per block; sneak with an empty hand to remove one.','tip.hamradio_wxsat.metres':'Hardline remaining: %s blocks','block.hamradio_wxsat.compact_mount':'Dual equipment mount','block.hamradio_wxsat.antenna_part':'Antenna reserved space'})
write(A/'lang/zh_cn.json',zh);write(A/'lang/en_us.json',en)
# Interactive blocks are rendered from the same item geometry and atlas, with movable parts drawn separately.
for id in blocks+['compact_mount','antenna_part']:
 ref=id if id in blocks else 'station_pc'
 write(am/f'world_{id}.json',{'textures':{'particle':'hamradio_wxsat:model/'+ref}})
 write(A/f'blockstates/{id}.json',{'variants':{'':{'model':'hamradio_wxsat:block/world_'+id}}})
 if id in blocks:write(data/f'loot_table/blocks/{id}.json',{'type':'minecraft:block','pools':[{'rolls':1,'entries':[{'type':'minecraft:item','name':'hamradio_wxsat:'+id}],'conditions':[{'condition':'minecraft:survives_explosion'}]}]})
def add_def(n,base):write(A/f'items/{n}.json',{'model':{'type':'minecraft:model','model':'hamradio_wxsat:block/'+base}})
def prereq(n):
 if n in G[0][1].split():
  return ['iron_ingot','copper_ingot','iron_bars'] if not n.startswith(('dish','grid')) else ['iron_ingot','iron_bars','copper_ingot','smooth_stone_slab']+(['iron_ingot'] if n in ['dish24','dish30'] else [])
 return {
 'station_pc':['iron_ingot','glass_pane','redstone','copper_ingot','comparator'],'sbc':['iron_ingot','redstone','copper_ingot','repeater'],'sdr_node':['iron_ingot','redstone','copper_ingot','amethyst_shard'],'sdr_dongle':['copper_ingot','redstone','iron_nugget'],'speaker':['copper_ingot','note_block','iron_nugget'],'mast_box':['iron_ingot','copper_ingot','iron_trapdoor'],'usb_hub':['iron_nugget','redstone','copper_ingot','repeater'],'headphones':['leather','copper_ingot','note_block'],'inline_lna':['gold_nugget','redstone','copper_ingot','amethyst_shard'],'inline_bpf':['iron_nugget','redstone','copper_ingot','quartz'],'inline_att':['iron_nugget','copper_ingot','charcoal'],'inline_dcblock':['iron_nugget','copper_ingot','glass_pane'],'inline_down':['iron_ingot','redstone','quartz','comparator'],'inline_bias':['iron_nugget','copper_ingot','redstone_torch'],'splitter2':['copper_ingot','copper_ingot','redstone','iron_nugget'],'coax_switch':['iron_nugget','copper_ingot','lever'],'mast':['iron_ingot','iron_bars'],'mast_bracket':['iron_nugget','iron_bars'],'tripod':['iron_ingot','iron_bars','iron_bars'],'rotator':['iron_ingot','piston','redstone','comparator'],'ground_rod':['copper_ingot','lightning_rod'],'lightning_arrestor':['lightning_rod','iron_nugget','gold_nugget'],'feed_septum':['iron_ingot','gold_nugget','iron_nugget','glass_pane'],'feed_helix':['copper_ingot','gold_nugget','iron_nugget','string'],'sma_n_adapter':['gold_nugget','iron_nugget','copper_ingot'],'sma_bnc_adapter':['gold_nugget','iron_nugget','iron_nugget'],'n_sma_adapter':['gold_nugget','iron_nugget','copper_ingot','copper_ingot'],'hardline_reel':['copper_ingot','string','iron_ingot','iron_nugget','paper'],'usb_cable':['copper_ingot','string','redstone'],'lan_cable':['copper_ingot','string','blue_dye'],'audio_cable':['copper_ingot','string','red_dye'],'ground_wire':['copper_ingot','string','green_dye']}.get(n)
rows=[]
for idx,(gid,ids) in enumerate(G):
 for num,id in enumerate(ids.split()):
  target=P.parent/gid
  if not target.exists():target=P/'artwork'/['antennas','terminals','rf','mounts','feeds'][idx]
  items.append(id);targettex.mkdir(exist_ok=True,parents=True);shutil.copyfile(target/(id+'.png'),targettex/(id+'.png'))
  am.mkdir(exist_ok=True,parents=True);shutil.copyfile(target/(id+'.json'),am/(id+'.json'));add_def(id,id)
  if idx==0 or id=='rotator':
   m=design(id);body=Model();head=Model();
   for piece in m.c:
    n, a,b,t,rot=piece
    fixed=(n in {'rubber foot','mount plate','mast','mount collar'} or (b[1]<4 and n in {'connector collar','socket recess','pin'})) if idx==0 else n in {'mount disk','slew ring'}
    (body if fixed else head).c.append(piece)
   for suffix,part in [('mount',body),('head',head)]:
    key=id+'_'+suffix; export(part,id,P/'.cache'/key,target/(id+'.png'),False);shutil.copyfile(P/'.cache'/key/(id+'.json'),am/(key+'.json')); add_def(key,key)
  cost=prereq(id);assert cost and (f'block.hamradio_wxsat.{id}' in zh or f'item.hamradio_wxsat.{id}' in zh),id
  # Distinguish antenna designs with positional codes, not recipe priority.
  patterns=['I  ',' CB','   '],[' I ','C B','   '],['  I','C B','   '],['B I',' C ','   '],['I B','C  ','   '],[' C ','B I','   '],['C  ','I B','   ']
  if idx==0:
   sym={'I':'minecraft:'+cost[0],'C':'minecraft:'+cost[1],'B':'minecraft:'+cost[2]};p=patterns[num%7];p=list(p)
   if len(cost)>=4:
    sym['S']='minecraft:'+cost[3];p[2]=' S ' if num<11 else 'S  '
    if len(cost)==5:p[2]='SSI';p[2]=list(p[2]);p[2][1]=' ';p[2]=''.join(p[2])
   if num>=14:p=['I B',' C ','  I']
   if num==13:p=['B I',' C ','  B']
   if num==12:p=['B I',' C ','  S']
   if num==11:p=[' C ','B I','  S']
   if num==10:p=['  I','C B','  S']
   # Vanilla mirrors shaped crafting; rightmost form at your crafting table also works.
   recipe={'type':'minecraft:crafting_shaped','category':'misc','pattern':p,'key':sym}
   recipe['key']={k:v for k,v in sym.items() if any(k in row for row in p)}
  else:recipe={'type':'minecraft:crafting_shapeless','category':'misc','ingredients':['minecraft:'+i for i in cost]}
  recipe['result']={'id':'hamradio_wxsat:'+id,'count':2 if id in ('mast','mast_bracket','usb_cable','lan_cable','audio_cable','ground_wire') else 1};write(data/f'recipe/{id}.json',recipe);rows.append((id,recipe));
  first=(list(recipe['key'].values()) if idx==0 else recipe['ingredients'])[0]
  write(data/f'advancement/recipes/{id}.json',{'parent':'minecraft:recipes/root','criteria':{'ingredients':{'trigger':'minecraft:inventory_changed','conditions':{'items':[{'items':first}]}},'unlocked':{'trigger':'minecraft:recipe_unlocked','conditions':{'recipe':'hamradio_wxsat:'+id}}},'requirements':[['ingredients','unlocked']],'rewards':{'recipes':['hamradio_wxsat:'+id]}})
assert len(items)==len(set(items))==47
remaining=[id for id in items if not (targettex/(id+'.png')).is_file() or not (am/(id+'.json')).is_file()];assert not remaining,remaining
print('All 47 active IDs have individual model/UV PNG and a recipe')
