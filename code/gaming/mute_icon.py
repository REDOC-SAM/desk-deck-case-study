from PIL import Image, ImageDraw
S=384; im=Image.new('RGBA',(S,S),(0,0,0,0)); d=ImageDraw.Draw(im); c=(0x9a,0xa0,0xaa,255); w=22
pad=S*0.14
# speaker body + cone
d.line([(pad+20,150),(pad+70,150),(pad+70,234),(pad+20,234),(pad+20,150)],fill=c,width=w,joint='curve')
d.line([(pad+70,150),(pad+150,86),(pad+150,298),(pad+70,234)],fill=c,width=w,joint='curve')
# X
x0=pad+195; d.line([(x0,148),(x0+88,236)],fill=c,width=w); d.line([(x0+88,148),(x0,236)],fill=c,width=w)
im=im.resize((96,96),Image.LANCZOS); im.save('mute.webp','WEBP',quality=90,method=6)
