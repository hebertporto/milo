import bpy,math,sys,os
from mathutils import Vector
A=os.path.dirname(os.path.abspath(__file__))+'/'
def reset(w,h,spp=64):
    bpy.ops.wm.read_factory_settings(use_empty=True); s=bpy.context.scene
    s.render.engine='CYCLES'; s.cycles.device='CPU'; s.cycles.samples=spp; s.cycles.use_denoising=True; s.cycles.denoiser='OPENIMAGEDENOISE'; s.cycles.use_adaptive_sampling=True; s.cycles.adaptive_threshold=.02
    s.cycles.max_bounces=8; s.cycles.sample_clamp_indirect=4; s.cycles.caustics_reflective=False
    s.render.resolution_x=w; s.render.resolution_y=h; s.view_settings.view_transform='Khronos PBR Neutral'
    s.world=bpy.data.worlds.new('w'); s.world.use_nodes=True; s.render.threads_mode='AUTO'; return s
def mat(name,color=(.8,.8,.8),rough=.5,metal=0,coat=0,emis=None,es=0,**k):
    m=bpy.data.materials.new(name); m.use_nodes=True; b=m.node_tree.nodes['Principled BSDF']; I=b.inputs
    I['Base Color'].default_value=(*color,1); I['Roughness'].default_value=rough; I['Metallic'].default_value=metal; I['Coat Weight'].default_value=coat; I['Coat Roughness'].default_value=.03
    if emis: I['Emission Color'].default_value=(*emis,1); I['Emission Strength'].default_value=es
    return m
def slab(name,w,h,d,r,m,bev=.001,seg=10):
    'rounded rectangle in XY, thickness in Z, centred'
    c=bpy.data.curves.new(name,'CURVE'); c.dimensions='2D'; s=c.splines.new('POLY'); P=[]
    w2,h2=w/2-bev,h/2-bev; r=max(r-bev,1e-5)
    for cx,cy,a in ((w2-r,h2-r,0),(-w2+r,h2-r,90),(-w2+r,-h2+r,180),(w2-r,-h2+r,270)):
        for i in range(25): t=math.radians(a+90*i/24); P.append((cx+r*math.cos(t),cy+r*math.sin(t)))
    s.points.add(len(P)-1); [setattr(p,'co',(x,y,0,1)) for p,(x,y) in zip(s.points,P)]; s.use_cyclic_u=True
    c.extrude=max(d/2-bev,0); c.bevel_depth=bev; c.bevel_resolution=seg; c.fill_mode='BOTH'
    o=bpy.data.objects.new(name,c); bpy.context.collection.objects.link(o); bpy.context.view_layer.update()
    me=bpy.data.meshes.new_from_object(o); n=bpy.data.objects.new(name,me); bpy.context.collection.objects.link(n); bpy.data.objects.remove(o); me.materials.clear(); me.materials.append(m)
    for p in me.polygons: p.use_smooth=True
    x=n.modifiers.new('e','EDGE_SPLIT'); x.split_angle=math.radians(35); return n
def mini(m=None):
    e=bpy.data.objects.new('mini',None); bpy.context.collection.objects.link(e)
    b=slab('mini',.127,.127,.0465,.028,m or mat('al',(.62,.63,.64),.32,1),.0022); b.location.z=.0265; b.parent=e
    f=slab('foot',.104,.104,.004,.05,mat('ft',(.02,.02,.02),.6),.0005); f.location.z=.002; f.parent=e
    dk=mat('dk',(.004,.004,.004),.5)
    for x in (-.040,-.026):
        p=slab('p',.0088,.0031,.0008,.00155,dk,.0002); p.rotation_euler=(math.pi/2,0,0); p.location=(x,-.0635,.021); p.parent=e
    for x,r,mm in ((.036,.0019,dk),(.047,.0009,mat('led',(1,1,1),.3,0,0,(1,1,1),1.2))):
        bpy.ops.mesh.primitive_cylinder_add(radius=r,depth=.0008,rotation=(math.pi/2,0,0),location=(x,-.0635,.021)); q=bpy.context.object; q.data.materials.append(mm); q.parent=e
    return e
def cam(loc,target,lens,f=0,focus=None):
    c=bpy.data.cameras.new('c'); c.lens=lens; c.clip_start=.005; o=bpy.data.objects.new('c',c); bpy.context.collection.objects.link(o); o.location=loc; o.rotation_euler=(Vector(target)-Vector(loc)).to_track_quat('-Z','Y').to_euler(); bpy.context.scene.camera=o
    if f: c.dof.use_dof=True; c.dof.aperture_fstop=f; c.dof.focus_distance=(Vector(focus or target)-Vector(loc)).length
    return o
def world(col,st,hdr=None,rot=0):
    t=bpy.context.scene.world.node_tree; b=t.nodes['Background']; b.inputs[0].default_value=(*col,1); b.inputs[1].default_value=st
    if hdr:
        e=t.nodes.new('ShaderNodeTexEnvironment'); e.image=bpy.data.images.load(f'{A}assets/{hdr}/{hdr}.hdr'); mp=t.nodes.new('ShaderNodeMapping'); tc=t.nodes.new('ShaderNodeTexCoord'); mp.inputs['Rotation'].default_value=(0,0,rot); t.links.new(tc.outputs['Generated'],mp.inputs[0]); t.links.new(mp.outputs[0],e.inputs[0]); t.links.new(e.outputs[0],b.inputs[0])
def plane(x,y,m,loc=(0,0,0),rot=(0,0,0)):
    bpy.ops.mesh.primitive_plane_add(size=1,location=loc,rotation=rot); o=bpy.context.object; o.scale=(x,y,1); bpy.ops.object.transform_apply(location=False,rotation=False,scale=True); o.data.materials.append(m); return o
def go(out): bpy.context.scene.render.filepath=out; bpy.ops.render.render(write_still=True)
