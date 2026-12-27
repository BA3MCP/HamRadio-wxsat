import base64,json,math,uuid,sys,shutil,subprocess
from pathlib import Path
from collections import defaultdict
P=Path(__file__).resolve().parents[1]; A=P/'src/main/resources/assets/hamradio_wxsat'
G=[('94890b7671034b16878a148610516195','qfh turnstile v_dipole yagi137 lpda137 helix137 helix1700 grid12 grid18 dish18 dish24 dish30 dish_fixed horn cantenna'),('7393035645874cad833fb639ea892388','station_pc sbc sdr_node sdr_dongle speaker mast_box usb_hub headphones'),('84b852c63e644267a6060dac66d56ffa','inline_lna inline_bpf inline_att inline_dcblock inline_down inline_bias splitter2 coax_switch'),('15e3a5b72971496e9573a3fd59c26d03','mast mast_bracket tripod rotator ground_rod lightning_arrestor'),('6e699b87dc354a66bf2f651247b81133','feed_septum feed_helix sma_n_adapter sma_bnc_adapter n_sma_adapter hardline_reel usb_cable lan_cable audio_cable ground_wire')]
F='north south east west up down'.split(); STEEL,DARK,BRASS,BLACK,SILVER,TEAL,BLUE,COPPER,REEL,GREEN,RED,CAST,STAMP,SCREEN,GRILLE,LABEL=range(16)
def write(p,d):p.parent.mkdir(parents=True,exist_ok=True);p.write_text(json.dumps(d,ensure_ascii=False,separators=(',',':'))+'\n')
def uid(s):return str(uuid.uuid5(uuid.NAMESPACE_URL,'hamradio-wxsat/'+s))
def rounded(a):return [round(x,4) for x in a]
class Model:
 def __init__(self):self.c=[]
 def box(self,n,a,b,m=STEEL,rot=None):self.c.append((n,rounded(a),rounded(b),m,rot))
 def bar(self,n,x,y,z,w,h,d,m=STEEL,rot=None):self.box(n,(x-w/2,y-h/2,z-d/2),(x+w/2,y+h/2,z+d/2),m,rot)
 def tube(self,n,x,y,z,r,d,m=STEEL,axis='z',inside=0):
  # Four orthogonal plates and four corner cuts provide an octagonal aperture.
  def b(dx,dy,w,h,cz=z,depth=d):
   if axis=='y':self.bar(n,x+dx,y+(cz-z),z+dy,w,depth,h,m)
   elif axis=='x':self.bar(n,x+(cz-z),y+dy,z+dx,depth,h,w,m)
   else:self.bar(n,x+dx,y+dy,cz,w,h,depth,m)
  if inside:
   w=r-inside
   for s in [-1,1]:b(s*(r+inside)/2,0,w,2*inside);b(0,s*(r+inside)/2,2*inside,w)
   for s in [-1,1]:
    for t in [-1,1]:b(s*(inside+w*.27),t*(inside+w*.27),w*.56,w*.56)
  else:
   b(0,0,r*2,r*1.26); b(0,-r*.81,r*1.26,r*.36);b(0,r*.81,r*1.26,r*.36)
 def bolts(self,xs,ys,z):
  for x in xs:
   for y in ys:self.bar('bolt',x,y,z,.65,.65,.32,SILVER)
 def port(self,x,y,z,r=1,back=False):
  s=1 if back else -1
  self.tube('connector collar',x,y,z,r,.9,BRASS,inside=r*.5);self.tube('socket recess',x,y,z-s*.28,r*.54,.13,BLACK);self.tube('pin',x,y,z+s*.17,r*.19,.65,SILVER)
 def base(self,y=5):
  self.bar('rubber foot',8,.7,8,6,1.4,5.8,DARK);self.bar('mount plate',8,1.55,8,5.5,.6,5,SILVER);self.bar('mast',8,1.9+(y-1.9)/2,8,1.1,y-1.9,1.1,STEEL)
  self.bar('mount collar',8,y-.7,8,2.3,1.35,2.2,CAST);self.port(8,2,5.1,.55)
 def helix(self,n,r,steps,turns,py,height,material=STEEL,phase=0,x=8,z=8):
  for i in range(steps):
   a=(i+.5)*math.tau*turns/steps+phase; w=2*r*math.sin(math.pi*turns/steps)+.42; px=x+r*math.cos(a);pz=z+r*math.sin(a); cy=py+height*(i+.5)/steps
   angle=((round(math.degrees(a)/45)*45+90)%180+90)%180-90
   if abs(angle)==90:w,d=.52,w
   else:w,d=w,.54
   self.bar(n,px,cy,pz,w,max(.56,height/steps+.2),d,material,('y',angle,(px,cy,pz)) if angle not in (0,-90,90) else None)
 def dish(self,r,y,grid,fixed):
  z=7.8
  if grid:
   for i in range(24):
    a=(i+.5)*math.tau/24;x=8+r*math.cos(a);h=y+r*math.sin(a);angle=round((math.degrees(a)+90)/22.5)*22.5;angle=(angle+90)%180-90;l=r*.30;vertical=abs(angle)>45;angle=angle+90 if angle<-45 else angle-90 if angle>45 else angle
    self.bar('rim',x,h,z,.55 if vertical else l,l if vertical else .55,.58,CAST,('z',angle,(x,h,z)) if angle else None)
   for t in [-.78,-.52,-.26,0,.26,.52,.78]:
    q=r*math.sqrt(1-t*t);self.bar('grid horizontal',8,y+t*r,z+.5,q*2,.27,.4,SILVER);self.bar('grid vertical',8+t*r,y,z+.28,.25,q*2,.4,STEEL)
  else:
   step=r/5
   for j in range(-5,6):
    for i in range(-5,6):
     k=math.hypot(i,j)
     if k<=5.25:
      x=8+i*step;h=y+j*step;dep=z+2.2*(1-(k/5.4)**2)
      self.bar('reflector facet',x,h,dep,step+.018,step+.018,.46,SILVER if j>=-1 else STEEL)
  self.bar('back hub',8,y,10.1,2.9,2.75,2.5,DARK);self.bar('receiver mount',8,y,7.9,1.5,1.5,2.4,CAST)
  for angle in [-45,45]:self.bar('rear brace',8,y,10.3,1,1.6*r,.48,DARK,('z',angle,(8,y,10.3)))
  if fixed:
   self.bar('offset boom',8,y-r*.62,5.15,.63,.54,5.55,DARK,('x',22.5,(8,y-r*.62,5.15)));self.bar('pickup',8,y-r*.43,2.55,1.7,1.7,1.7,CAST);self.port(8,y-r*.43,1.55,.49)
 def horn(self,x,y,z,wide,deep,sept=False):
  for k in range(5):
   w=wide*(1-k*.102)/2; d=wide*(.67-k*.055)/2; a=z+k*deep/5
   for sign in [-1,1]:
    self.bar('waveguide wall',x+sign*(w-.31),y,a,.65,d*2,deep/5+.04,STEEL);self.bar('waveguide lip',x,y+sign*(d-.31),a,2*w-.65,.65,deep/5+.04,SILVER if not k else CAST)
  self.bar('waveguide rear',x,y,z+deep,wide*.5,wide*.42,1.15,DARK)
  if sept:self.bar('vertical septum',x,y,z+.26,.36,wide*.56,1.15,SILVER);self.bar('horizontal septum',x,y,z+.26,wide*.74,.35,1.1,SILVER)
 def case(self,x,y,z,w,h,d,face=STAMP):
  self.bar('chassis',x,y,z,w,h,d,DARK);self.bar('front panel',x,y,z-d/2-.07,w-.64,h-.64,.27,face)
  for s in [-1,1]:
   self.bar('edge rail',x+s*(w/2-.24),y,z,.49,h+.16,d+.22,STEEL)
   self.bar('mounting foot',x+s*(w/2-.7),y-h/2-.3,z,.88,.6,d*.8,BLACK)
  self.bolts([x-w/2+.75,x+w/2-.75],[y-h/2+.59,y+h/2-.59],z-d/2-.24)
def design(n):
 m=Model(); b=m.bar
 ants=G[0][1].split()
 if n in ants:
  if n=='qfh':
   m.base(8);b('central support',8,14,8,.62,14,.62,SILVER)
   for i in range(4):m.helix('quadrifilar arm',3.35 if i%2==0 else 3.1,16,.88,7.2,13.2,STEEL,i*math.pi/2)
  elif n=='turnstile':
   m.base(12);b('upper crossed dipole',8,12.8,8,19,.54,.62,SILVER);b('lower crossed dipole',8,11.7,8,.57,.54,14,SILVER);b('phase bridge',8,12.2,8,2,1.8,2,CAST)
  elif n=='v_dipole':
   m.base(10);b('hinge',8,10.2,8,2,1.44,1.8,DARK)
   for s in [-1,1]:b('dipole arm',8+s*3.8,14.03,8,10.5,.65,.65,SILVER,('z',s*45,(8+s*3.8,14.03,8)))
  elif n in ['yagi137','lpda137']:
   m.base(11);b('boom',8,11,8,.95,.91,28 if n=='lpda137' else 24,CAST)
   for i in range(7 if n=='lpda137' else 5):
    length=(18-i*2.2) if n=='lpda137' else (15-i*.85);z=18-i*(3.85 if n=='lpda137' else 5.4)
    b('element',8,11+.28*(i%2),z,length,.58,.62,SILVER);b('element clamp',8,11,z,1.8,1.38,1.45,DARK)
  elif n.startswith('helix'):
   m.base(6);r,turns,h=(3.36,5,21) if n=='helix137' else (2.45,7,15.4)
   m.tube('reflector',8,6,8,r+1.55,.72,SILVER,'y');b('spine',8,6+h/2,8,.62,h,.62,CAST);m.helix('wound element',r,turns*10,turns,6.5,h,SILVER)
  elif n.startswith(('grid','dish')):
   r={'grid12':7,'grid18':9.6,'dish18':7.9,'dish24':10.5,'dish30':12.15,'dish_fixed':6.4}[n]; y=6+r;m.base(y);m.dish(r,y,n.startswith('grid'),n=='dish_fixed')
  elif n=='horn':m.base(6);m.horn(8,9,2.7,10.6,9.5)
  elif n=='cantenna':
   m.base(7);m.tube('waveguide barrel',8,9,8,3.4,8,STEEL,inside=2.62);m.tube('front ring',8,9,3.8,3.73,.86,SILVER,inside=2.66);m.tube('back',8,9,12,3.48,1,CAST);m.port(8,9,12.7,.79,True)
 elif n in G[2][1].split():
  if n in ('inline_att','inline_dcblock'):
   m.tube('inline cylinder',8,2.5,8,2.3,5.2,COPPER if n=='inline_att' else SILVER);m.tube('isolation band',8,2.5,8,2.46,1.86,REEL if n=='inline_att' else BLACK)
  else:
   m.case(8,2.85,8,6.3,4.55,8,LABEL if n not in ('inline_bpf','inline_down') else STAMP)
   b('mount rail',8,.37,8,7.35,.54,9.15,CAST)
   if n=='inline_bpf':
    for z in [6.2,9.8]:m.tube('cavity cap',8,5.4,z,1.15,.75,SILVER,'y')
    b('cavity seam',8,5.15,8,6,.1,.36,BLACK)
   if n=='inline_down':
    for x in [5.8,6.9,8,9.1,10.2]:b('heatsink',x,5.3,8,.43,1.05,7.7,CAST)
   if n=='inline_bias':b('DC recess',10.9,2.15,6.7,.64,1.15,1.65,BLACK)
   if n=='coax_switch':b('switch lever',8,6,8,1.35,2,.75,DARK,('x',-22.5,(8,6,8)))
   if n in ('coax_switch','splitter2'):m.port(10.1,2.65,12.65,.81,True)
  b('flow marker',8,4.0 if n in ('inline_att','inline_dcblock') else 5.16,8,2.3,.09,2.5,LABEL);m.port(8,2.65,3.45,.89);m.port(8 if n not in ('splitter2','coax_switch') else 6.05,2.65,12.65,.89,True)
 elif n=='station_pc':
  m.case(8,2.18,8.25,14.1,3.15,12.6,CAST);m.case(8,7.65,11.1,13.4,9.25,4.05,BLACK)
  b('screen glass',8,7.62,8.8,10.7,6.8,.55,SCREEN);b('bezel crown',8,12.05,11,12.7,.73,4.2,SILVER)
  for x in [5,11]:
   b('USB metal surround',x,12.53,11,2.65,.45,2.3,STEEL);b('empty USB slot',x,12.77,11,1.95,.1,1.6,BLACK);b('USB tongue',x,12.8,11.25,1.55,.11,.64,BLUE)
  for i in range(7):
   for j in range(3):b('key',3+i*.92,3.84,3.9+j*.88,.69,.26,.63,DARK)
  m.tube('control knob',12,4.06,4.8,1.18,1.24,STEEL,'y');b('status strip',8,2,1.87,4,.49,.18,TEAL)
  for x in [4,8,12]:b('rear socket',x,2,14.68,1.5,1.05,.4,BLACK)
 elif n=='sdr_dongle':
  m.case(8,1.5,8,3.85,2,7,TEAL);b('usb terminal',8,1.55,3.5,2.8,1.25,2.4,SILVER)
  for x in [7.3,8.7]:b('usb cutout',x,2.19,3.4,.48,.07,.76,BLUE)
  m.port(8,1.55,12.36,.85,True)
 elif n=='sdr_node':
  m.case(8,3.5,8,7,5.7,9,STAMP);m.port(8,3.4,2.84,1.45);b('USB rear',8,3,12.85,2.9,1.38,.75,BLACK)
  for x in [5.45,6.72,8,9.28,10.55]:b('fin',x,6.55,8,.52,.65,7,CAST)
  b('status',8,5.3,3.28,2.15,.34,.28,TEAL)
 elif n in ['sbc','mast_box','speaker','usb_hub']:
  h,w,d={'sbc':(8.5,9,10),'mast_box':(10,10.8,7.9),'speaker':(12.4,8,6.3),'usb_hub':(2.7,12.5,6.8)}[n];y=h/2+.6;m.case(8,y,8,w,h,d,GRILLE if n=='speaker' else STAMP)
  if n=='sbc':
   for x in range(5,12):b('cooling ribs',x,h+.91,8,.47,.68,8.7,CAST)
   for x in [5.6,8,10.4]:b('data port',x,2,2.8,1.8,1.02,.58,BLACK)
  if n=='speaker':m.tube('speaker bezel',8,7.25,4.62,2.75,.63,DARK,inside=2.25);m.tube('speaker cone',8,7.25,4.57,2.16,.29,GRILLE)
  if n=='mast_box':
   b('cover gasket',8,y,3.95,w-1.3,h-1.3,.34,BLACK);b('watertight lid',8,y,3.65,w-1.65,h-1.65,.56,CAST);m.bolts([4.2,11.8],[2,9.1],3.2);b('earth lug',13.8,2.1,7,1.4,1.85,.68,BRASS);m.port(5.2,1.9,3.2,.64);m.port(10.8,1.9,3.2,.64)
  if n=='usb_hub':
   for x in [3.4,6.1,8.8,11.5]:b('port surround',x,1.77,4.35,2.11,1.15,.49,SILVER);b('USB jack',x,1.77,4.06,1.56,.7,.19,BLACK)
  b('status light',8,1.25 if n=='speaker' else h*.65,8-d/2-.44,1.4,.45,.2,TEAL)
 elif n=='headphones':
  b('crown',8,11.1,8,6.7,1.15,2,DARK)
  for s in [-1,1]:
   b('slanted band',8+s*4.25,9.58,8,4,1.19,2,DARK,('z',-s*45,(8+s*4.25,9.58,8)));b('slider',8+s*5.45,7.55,8,1,2.7,1.75,STEEL)
   b('ear cup',8+s*5.15,4.55,8,3,5.9,4.75,DARK);b('ear pad',8+s*3.65,4.55,8,1.05,5.2,4.45,BLACK);b('cup seam',8+s*4.85,4.55,8,1,5.94,4.83,STEEL)
 elif n=='mast':
  b('post',8,8.25,8,2.32,15.5,2.32,STEEL)
  for y in [1.04,8.2,15]:b('splice collar',8,y,8,3.43,1.2,3.34,CAST);m.bolts([7.25,8.75],[y],6.24)
 elif n=='mast_bracket':
  b('wall plate',8,6.5,13.4,6,10,1.1,CAST);m.bolts([5.8,10.2],[2.6,10.4],12.73)
  for y in [4,9]:
   for x in [5.5,10.5]:b('cantilever arm',x,y,9.05,1.06,1.18,8.5,STEEL)
   b('U clamp bridge',8,y,4.9,6.06,1.1,1.15,CAST)
 elif n=='tripod':
  b('centre tube',8,5.65,8,1.75,10.8,1.75,CAST);m.tube('head collar',8,10.3,8,2.25,1.9,STEEL,'y')
  for x,z in [(3.2,10),(12.8,10),(8,2.9)]:
   b('shoe',x,.55,z,2.85,1.1,2.7,CAST);m.bolts([x],[1.22],z-1)
   axis='z' if x!=8 else 'x';a=-22.5 if x<8 or x==8 else 22.5
   b('brace',x*.49+8*.51,5.1,z*.49+8*.51,1.12,10.15,1.22,SILVER,(axis,a,(x*.49+8*.51,5.1,z*.49+8*.51)))
 elif n=='rotator':
  m.tube('mount disk',8,1.2,8,5,2.4,CAST,'y');m.tube('slew ring',8,2.8,8,4.44,.76,SILVER,'y');b('fork bridge',8,4.3,8,8.9,2.2,4.4,STEEL)
  for x in [4.3,11.7]:b('fork tine',x,7.42,8,1.48,5.8,4,STEEL);b('bearing',x,9,8,2.45,2.4,2.8,CAST)
  b('tilt motor',8,8.9,8,6.3,4,5.2,DARK);b('axis cap',8,8.9,5.37,2.2,2.05,.56,CAST);m.bolts([4.3,11.7],[9],5.86)
 elif n=='ground_rod':
  b('copper electrode',8,6.7,8,1.55,13.4,1.55,COPPER);b('earth clamp',8,10.45,8,3.35,2.05,2.45,BRASS);m.bolts([8],[10.45],6.66);b('ground eye',10.05,10.4,8,1.7,.76,2.3,BRASS)
 elif n=='lightning_arrestor':
  b('earth plate',8,.55,8,6.3,1.1,4.15,DARK);m.tube('body',8,2.65,8,2.1,6.3,BRASS);m.tube('gasket',8,2.65,8,2.18,.73,BLACK);m.port(8,2.65,4.33,1);m.port(8,2.65,11.67,1,True);m.bolts([5.55,10.45],[1.2],6.1)
 elif n=='feed_septum':m.horn(8,6.1,3.1,9.5,7.9,True);b('feed foot',8,1,9,4.2,2,4.3,CAST);b('feed saddle',8,2.65,10,2.7,2.1,3.3,STEEL);m.port(8,6.1,12.28,.82,True)
 elif n=='feed_helix':
  m.tube('back plate',8,5.35,12,3.8,1.3,CAST);b('feed foot',8,1.12,11.8,4.5,2.25,4.5,STEEL)
  f=Model();f.helix('copper turns',2.65,32,3.1,0,7.9,COPPER)
  for name,a,c,t,rot in f.c:
   a, c=(a[0],5.35+a[2]-8,11-c[1]),(c[0],5.35+c[2]-8,11-a[1]); rr=None
   if rot:_,an,o=rot;rr=('z',-an,(o[0],5.35+o[2]-8,11-o[1]))
   m.box(name,a,c,t,rr)
  m.port(8,5.35,13.25,.96,True)
 elif n.endswith('adapter'):
  r={'sma_n_adapter':2.8,'sma_bnc_adapter':2.35,'n_sma_adapter':2.53}[n];m.tube('knurled ring',8,3.3,8,r,3.6,STAMP);m.tube('small socket',8,3.3,5.15,r*.7,2.65,SILVER,inside=r*.31);m.tube('large socket',8,3.3,10.9,r*.91,2.95,STEEL,inside=r*.53);m.port(8,3.3,3.73,r*.46);m.port(8,3.3,12.45,r*.54,True)
  if n=='sma_bnc_adapter':
   for x in [5.65,10.35]:b('bayonet lug',x,3.32,11,.8,.84,.95,SILVER)
 elif n=='hardline_reel':
  m.tube('wound feeder',8,6.25,8,4.79,4.05,REEL)
  for z in [5.51,10.49]:
   m.tube('spool flange',8,6.25,z,5.58,.87,DARK,inside=4.05);m.tube('hub',8,6.25,z,1.61,1.2,CAST)
   for angle in [-45,45]:b('cross brace',8,6.25,z,1.11,10,.61,DARK,('z',angle,(8,6.25,z)))
  b('handle top',8,12.5,8.8,5.15,.83,1.39,CAST)
  for x in [5.8,10.2]:b('handle post',x,11.52,8.8,.77,1.54,1.39,DARK);b('shoe',x,.44,8,2,.89,6.9,DARK)
 elif n.endswith(('cable','wire')):
  material={'usb_cable':DARK,'lan_cable':BLUE,'audio_cable':RED,'ground_wire':GREEN}[n]
  for i in range(13):
   a=i*math.pi/12;x=8+4.05*math.cos(a);y=6.12-4.1*math.sin(a)
   b('flexible jacket',x,y,8,1.55,1.37,1.65,material)
  for x in [4,12]:
   b('strain relief',x,7.1,8,1.55,2.7,1.71,material);b('plug housing',x,8.87,8,2.42,2.2,2.19,DARK if material!=BLUE else BLUE)
   if n=='audio_cable':m.tube('jack tip',x,10.7,8,.54,1.95,BRASS,'y');m.tube('insulator',x,10.62,8,.58,.2,BLACK,'y')
   elif n=='ground_wire':m.tube('lug eye',x,10.4,8,1.13,.7,BRASS,inside=.54)
   else:
    b('plug metal',x,10.52,8,1.98,1.35,1.51,SILVER)
    for t in [-.57,-.2,.2,.57]:b('contact',x+t,10.61,7.21,.19,.59,.1,BRASS if material==BLUE else BLACK)
 return m

def export(m,n,dest,texture,gui=True,raw=None,patch=None):
 tex=texture.read_bytes();mats={str(i):'hamradio_wxsat:model/'+n for i in range(16)};mats['particle']=mats['0'];je=[];be=[];out=[]
 preferred=[i for i,(label,*_) in enumerate(m.c) if label in {"front panel","knurled ring","waveguide rear","copper electrode","mast","post","cover gasket","wound feeder","flexible jacket","body","reflector facet"}]; slot=preferred[len(preferred)//2] if preferred else min(2,len(m.c)-1)
 for i,(name,a,b,t,rot) in enumerate(m.c):
  # Pixel coordinates in the 64x32 atlas; convert Java UVs to its 0–16 domain.
  u,v=(t%8)*8,(t//8)*8;coords=[u+.12,v+.12,u+7.88,v+7.88];uv=[round(q/(4 if j%2==0 else 2),4) for j,q in enumerate(coords)];key=uid(n+'/'+str(i));out.append(key)
  e={'from':a,'to':b,'faces':{k:{'texture':'#0','uv':uv} for k in F}}; bb={'name':name,'uuid':key,'type':'cube','from':a,'to':b,'box_uv':False,'faces':{k:{'texture':0,'uv':coords} for k in F}}
  if raw and patch and i==slot:
   bx,by=patch;plane='south' if name in ('waveguide rear','knurled ring') else 'north';uv_raw=[bx+.12,by+.12,bx+7.88,by+7.88];e['faces'][plane]={'texture':'#1','uv':uv_raw};bb['faces'][plane]={'texture':1,'uv':uv_raw}
  if rot:
   ax,an,origin=rot; e['rotation']={'axis':ax,'angle':an,'origin':rounded(origin)};bb['origin']=rounded(origin);bb['rotation']=[an if ax==x else 0 for x in 'xyz']
  else:bb['origin']=[8,8,8]
  je.append(e);be.append(bb)
 size=max(max(e['to'][i] for e in je)-min(e['from'][i] for e in je) for i in range(3)) if je else 16
 scale=min(1.03,12.3/max(7,size));center=(max(e['to'][1] for e in je)+min(e['from'][1] for e in je))/2 if je else 8
 display={'gui':{'rotation':[27,42,0],'translation':[0,(8-center)*scale*.9,0],'scale':[scale]*3},'ground':{'translation':[0,2,0],'scale':[.38]*3},'fixed':{'rotation':[0,180,0],'scale':[min(.9,scale)]*3},'firstperson_righthand':{'rotation':[9,-25,0],'translation':[1,1,0],'scale':[.45]*3},'thirdperson_righthand':{'rotation':[67,0,0],'translation':[0,2,0],'scale':[.34]*3}}
 day={'textures':{'0':mats['0'],'particle':mats['0']},'elements':je}
 if gui:day['display']=display
 if raw:day['textures']['1']='hamradio_wxsat:item/'+n
 write(dest/f'{n}.json',day)
 if gui:
  groups=defaultdict(list)
  for e,k in zip(be,out):groups['mount' if any(x in e['name'] for x in ('mast','mount','foot','bolt','collar')) else 'assembly'].append(k)
  textures=[{'uuid':uid(n+'/texture'),'id':'0','name':n+'.png','relative_path':n+'.png','width':64,'height':32,'uv_width':64,'uv_height':32,'source':'data:image/png;base64,'+base64.b64encode(tex).decode()}]
  if raw:textures.append({'uuid':uid(n+'/source_sprite'),'id':'1','name':raw.name,'relative_path':raw.name,'width':16,'height':16,'uv_width':16,'uv_height':16,'source':'data:image/png;base64,'+base64.b64encode(raw.read_bytes()).decode()})
  write(dest/f'{n}.bbmodel',{'meta':{'format_version':'4.10','model_format':'java_block','box_uv':False},'name':n,'resolution':{'width':64,'height':32},'export_path':n+'.json','elements':be,'outliner':[{'name':g,'uuid':uid(n+'/'+g),'origin':[8,0,8],'children':p} for g,p in groups.items()],'textures':textures,'display':display,'animations':[]})

if __name__=='__main__':
 material=P/'.cache/material'; material.mkdir(parents=True,exist_ok=True)
 source=A/'textures/item'
 java=str(Path(__import__('os').environ.get('WXSAT_JAVA_HOME','/usr/lib/jvm/temurin-25'))/'bin/java')
 info=subprocess.run([java,str(P/'tools/Material.java'),str(source),str(material)],check=True,capture_output=True,text=True)
 coords={name: (int(bx),int(by)) for name,bx,by in (line.split('\t') for line in info.stdout.strip().splitlines())}
 for idx,(gid,ids) in enumerate(G):
  dest=P.parent/gid
  if not dest.exists():dest=P/'artwork'/['antennas','terminals','rf','mounts','feeds'][idx]
  dest.mkdir(parents=True,exist_ok=True)
  for n in ids.split():
   m=design(n);tex=dest/(n+'.png');original=dest/(n+'_swatch.png');shutil.copyfile(material/(n+'.png'),tex);shutil.copyfile(source/(n+'.png'),original);export(m,n,dest,tex,raw=original,patch=coords[n+'.png'])
  for f in ['model.bbmodel','model.json','texture.png']:(dest/f).unlink(missing_ok=True)
 print('47 editable models + 47 Java exports + shared face atlases')
