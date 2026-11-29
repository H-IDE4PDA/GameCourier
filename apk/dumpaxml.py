import struct, sys
d=open(sys.argv[1],'rb').read()
def u16(o): return struct.unpack_from('<H',d,o)[0]
def u32(o): return struct.unpack_from('<I',d,o)[0]
pos=8; strings=[]; resmap=[]
while pos < len(d):
    t,hs,sz=u16(pos),u16(pos+2),u32(pos+4)
    if t==1:
        cnt=u32(pos+8); flags=u32(pos+16); sstart=u32(pos+20)
        utf8=flags & 0x100
        for i in range(cnt):
            off=u32(pos+28+4*i); p=pos+sstart+off
            if utf8:
                l=d[p]; p+=1
                if l&0x80: p+=1
                bl=d[p]; p+=1
                if bl&0x80: bl=((bl&0x7f)<<8)|d[p]; p+=1
                strings.append(d[p:p+bl].decode())
            else:
                l=u16(p); p+=2
                strings.append(d[p:p+2*l].decode('utf-16le'))
    elif t==0x180:
        resmap=[u32(pos+8+4*i) for i in range((sz-8)//4)]
    elif t==0x102:
        name=strings[u32(pos+16+4)]
        ac=u16(pos+16+12)
        astart=pos+16+20
        for i in range(ac):
            a=astart+20*i
            nm=u32(a+4); raw=u32(a+8); dtype=d[a+15]; data=u32(a+16)
            rid=hex(resmap[nm]) if nm < len(resmap) else 'NONE'
            rv=strings[raw] if raw!=0xffffffff else ''
            print(f"{name:16s} {strings[nm]:26s} resid={rid:12s} type=0x{dtype:02x} data=0x{data:08x} raw={rv}")
    pos+=sz
