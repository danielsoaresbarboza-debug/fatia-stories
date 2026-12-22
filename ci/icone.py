# Gera o ícone (três fatias verticais) em PNG 192.
import cairocffi as c, sys
n=192; s=c.ImageSurface(c.FORMAT_ARGB32,n,n); x=c.Context(s)
import math
def rr(a,b,w,h,r):
    x.new_sub_path()
    for cx,cy,q in((a+w-r,b+r,-90),(a+w-r,b+h-r,0),(a+r,b+h-r,90),(a+r,b+r,180)): x.arc(cx,cy,r,math.radians(q),math.radians(q+90))
    x.close_path()
rr(0,0,n,n,44); g=c.LinearGradient(0,0,n,n); g.add_color_stop_rgb(0,.20,.13,.20); g.add_color_stop_rgb(1,.04,.05,.08); x.set_source(g); x.fill()
for k,al in enumerate((1,.78,.5)):
    rr(36+k*43,48,34,96,9); x.set_source_rgba(1,.48+.06*k,.35+.08*k,al); x.fill()
s.write_to_png(sys.argv[1])
