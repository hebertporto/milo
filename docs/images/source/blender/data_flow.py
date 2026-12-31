# The base picture of docs/images/data-flow.png, rendered with Blender (pip install bpy).
# Usage: python data_flow.py SCALE [#floor]. Put Geist-Medium.ttf and Geist-SemiBold.ttf (github.com/vercel/geist-font) in ./fonts first.
import os,sys
sys.path.insert(0,os.path.dirname(os.path.abspath(__file__)))
from lib import *
q=float(sys.argv[1]) if len(sys.argv)>1 else 1
s=reset(int(1200*q),int(690*q),70 if q<=1 else 130)
world((.86,.93,1),.75)
def hx(h): return tuple(((int(h[i:i+2],16)/255+.055)/1.055)**2.4 if int(h[i:i+2],16)>10 else int(h[i:i+2],16)/3294 for i in (1,3,5))
floor=mat('floor',hx(sys.argv[2] if len(sys.argv)>2 else '#a6dcf8'),.75); plane(30,30,floor)
ink=mat('ink',hx('#0c2229'),.5); white=mat('wh',(.92,.93,.93),.4)
F={k:bpy.data.fonts.load(f'{A}fonts/Geist-{k}.ttf') for k in ('Medium','SemiBold')}
def txt(t,p,size,m,font='Medium',parent=None,al='LEFT'):
    c=bpy.data.curves.new('t','FONT'); c.body=t; c.font=F[font]; c.size=size; c.align_x=al; c.align_y='CENTER'; c.space_character=1.0; c.extrude=.00006; o=bpy.data.objects.new('t',c); bpy.context.collection.objects.link(o); o.location=p; o.data.materials.append(m); o.parent=parent; return o
def phone2(z,face):
    fr=slab('frame',.0738,.1581,.0079,.0088,mat('fr',hx('#b9a8dc'),.24,.85),.0022); gl=slab('glass',.0724,.1567,.0014,.0082,mat('gl',(.002,.002,.0025),.10,0,.5),.0006)
    fr.location.z=z; gl.location.z=z+.0036
    bpy.ops.mesh.primitive_plane_add(size=1); k=bpy.context.object; k.scale=(.0676,.139,1); k.location.z=z+.0045
    m=mat('sc',(0,0,0),.25); t=m.node_tree; i=t.nodes.new('ShaderNodeTexImage'); i.image=bpy.data.images.load(A+face); b=t.nodes['Principled BSDF']; b.inputs['Specular IOR Level'].default_value=.15; t.links.new(i.outputs[0],b.inputs['Emission Color']); b.inputs['Emission Strength'].default_value=1.12; k.data.materials.append(m)
sun=bpy.data.lights.new('s','SUN'); sun.energy=3.6; sun.angle=.02; sun.color=(1,.94,.84); o=bpy.data.objects.new('s',sun); bpy.context.collection.objects.link(o); o.rotation_euler=(math.radians(38),math.radians(-10),math.radians(38))

def ribbon(pts,w,m,z=.004,r=.07):
    # rounded polyline laid on the floor
    P=[Vector(p) for p in pts]; L=[P[0]]
    for a,b,c in zip(P,P[1:],P[2:]):
        u=(a-b).normalized(); v=(c-b).normalized(); ce=b+(u+v)*r
        s0=math.atan2(*(b+u*r-ce).yx); s1=math.atan2(*(b+v*r-ce).yx); d=(s1-s0+math.pi)%(2*math.pi)-math.pi
        L+=[ce+Vector((math.cos(s0+d*k/20),math.sin(s0+d*k/20)))*r for k in range(21)]
    L.append(P[-1]); n=len(L); V=[]
    for k,p in enumerate(L):
        d=(L[min(k+1,n-1)]-L[max(k-1,0)]).normalized(); no=Vector((-d.y,d.x))*w/2; V+=[(*(p+no),z),(*(p-no),z)]
    me=bpy.data.meshes.new('r'); me.from_pydata(V,[],[(2*k,2*k+1,2*k+3,2*k+2) for k in range(n-1)]); o=bpy.data.objects.new('r',me); bpy.context.collection.objects.link(o)
    s_=o.modifiers.new('s','SOLIDIFY'); s_.thickness=.006; s_.offset=0; b=o.modifiers.new('b','BEVEL'); b.width=.0015; b.segments=3; me.materials.append(m)
def chev(x,y,ang,m,z=.0085,k_=1):
    for sgn in (1,-1):
        k=slab('v',.020*k_,.0046*k_,.0014,.0022*k_,m,.0004); k.rotation_euler=(0,0,ang+sgn*math.radians(-42)); o=Vector((-.0068*k_,.0062*k_*sgn,0)); o.rotate(__import__('mathutils').Euler((0,0,ang))); k.location=(x+o.x,y+o.y,z)
def card(lines,col,loc,w,h,sz=.0225):
    e=bpy.data.objects.new('c',None); bpy.context.collection.objects.link(e)
    b=slab('b',w,h,.010,.016,mat('c',hx(col),.42,0,.25),.0025); b.parent=e
    for i,l in enumerate(lines): txt(l,(-w/2+.017,((len(lines)-1)/2-i)*sz*1.28,.0052),sz,ink,'Medium',e)
    e.location=loc
a=.25; blue=mat('rb',hx('#7ea3ff'),.5); green=mat('rg',hx('#74dd98'),.5); apr=mat('ra',hx('#ffb27a'),.5)
ribbon([(-a,-a),(a,-a),(a,a)],.034,blue); ribbon([(a,a),(-a,a),(-a,-a)],.034,green)
ribbon([(a,a+.32),(a,a)],.034,apr); ribbon([(-a-.215,-a),(-a,-a)],.034,mat('rl',hx('#c9b8f0'),.5))
for x in (.135,): chev(x,-a,0,ink)
for y in (-.10,.02): chev(a,y,math.pi/2,ink)
for x in (-.135,): chev(x,a,math.pi,ink)
for y in (.13,.01): chev(-a,y,-math.pi/2,ink)
chev(a,a+.120,-math.pi/2,ink)
n=mini(mat('al',(.86,.87,.88),.34,.55)); n.location=(a,a,.0075); n.scale=(1.35,)*3
before=set(bpy.data.objects); phone2(.030,'face.png'); g=bpy.data.objects.new('ph',None); bpy.context.collection.objects.link(g)
for o in set(bpy.data.objects)-before-{g}: o.parent=g
g.scale=(1.55,)*3; g.location=(-a,-a,.0)
card(['We’re out','of milk'],'#ffffff',(-a-.215,-a,.034),.140,.078)
card(['The words,','and Milo’s tools'],'#ffffff',(.0,-a,.034),.205,.078)
card(['Add milk to','the list'],'#ffffff',(.030,a,.034),.155,.078)
# family site: a tablet-like slab with the week
S=(a,a+.32); sl=slab('site',.250,.170,.010,.014,mat('al2',(.86,.87,.88),.34,.55),.003); sl.location=(*S,.012); sc_=slab('scr',.236,.156,.001,.009,mat('w',(.95,.95,.93),.5),.0003); sc_.location=(*S,.0176)
CO=['#7ea3ff','#74dd98','#ffb27a','#c9b8f0']
for r_ in range(3):
    for c_ in range(4):
        if (r_,c_) in ((1,1),(2,3),(0,3)): continue
        k=slab('k',.046,.030,.003,.006,mat('k',hx(CO[(r_*2+c_)%4]),.5),.0008); k.location=(S[0]-.081+c_*.054,S[1]+.032-r_*.038,.0196)
txt('This week',(S[0]-.102,S[1]+.061,.0185),.014,ink,'Medium')
c=cam((.52,-.62,.66),(0,0,0),50); c.data.type='ORTHO'; c.data.clip_end=50; c.data.ortho_scale=1.36; c.data.shift_x=.045; c.data.shift_y=.012
go(A+'../data-flow-base.png')
