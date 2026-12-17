#!/usr/bin/env python3
"""Generate a real parameterized-constructor plan for the shadow tree.

Reads the official 1.21.11 server jar + merged tiny mapping and, for every
mapped server class, emits the real public/protected constructors that the
shadow generator should add on top of its allocation constructors.

Output TSV (consumed by ShadowGenerator --ctor-plan):
    <intermediary slash class>\t<comma-separated Java param types>\t<field=arg assignments>
The generated constructor body is:
    super(<instanceBytes>);            // allocation, as the default ctor
    this.<field> = argN; ...           // direct param -> field stores observed in
                                       // the real ctor bytecode, or inherited
                                       // same-type field when the real ctor only
                                       // chains super(...) (e.g. Item(Properties)).
Limitations (documented, honest): constructor computations/validation/branches
are NOT executed (only direct parameter stores); constructors with foreign
param types, anonymous-class params, arrays of unsupported types, or descriptor
(int)/(long) clashes are skipped; classes with no code (native/abstract) get no
real ctor bodies.
"""
from __future__ import annotations
import sys
import zipfile, struct, sys

def parse_class(data):
    off=8
    cpcount=struct.unpack_from('>H',data,off)[0]; off+=2
    cp=[None]*cpcount
    i=1
    while i<cpcount:
        tag=data[off]; off+=1
        if tag==1:
            l=struct.unpack_from('>H',data,off)[0]; off+=2
            cp[i]=data[off:off+l].decode('utf8','replace'); off+=l
        elif tag==3: cp[i]=('int',struct.unpack_from('>i',data,off)[0]); off+=4
        elif tag==4: cp[i]=('float',struct.unpack_from('>f',data,off)[0]); off+=4
        elif tag==5: cp[i]=('long',struct.unpack_from('>q',data,off)[0]); off+=8; i+=1
        elif tag==6: cp[i]=('double',struct.unpack_from('>d',data,off)[0]); off+=8; i+=1
        elif tag==7: cp[i]=('class',struct.unpack_from('>H',data,off)[0]); off+=2
        elif tag==8: cp[i]=('str',struct.unpack_from('>H',data,off)[0]); off+=2
        elif tag in (9,10,11): cp[i]=(tag,)+struct.unpack_from('>HH',data,off); off+=4
        elif tag==12: cp[i]=(12,)+struct.unpack_from('>HH',data,off); off+=4
        elif tag==15: cp[i]=('mh',data[off:off+3]); off+=3
        elif tag in (16,19,20): cp[i]=(tag,struct.unpack_from('>H',data,off)[0]); off+=2
        elif tag in (17,18): cp[i]=(tag,)+struct.unpack_from('>HH',data,off); off+=4
        else: raise Exception('tag %d'%tag)
        i+=1
    def utf(idx): return cp[idx] if isinstance(cp[idx],str) else None
    def cls(idx):
        e=cp[idx]
        return utf(e[1]) if e and e[0]=='class' else None
    access,thisc,superc=struct.unpack_from('>HHH',data,off); off+=6
    ic=struct.unpack_from('>H',data,off)[0]; off+=2
    ifaces=[cls(struct.unpack_from('>H',data,off+2*k)[0]) for k in range(ic)]; off+=2*ic
    fc=struct.unpack_from('>H',data,off)[0]; off+=2
    fields=[]
    for _ in range(fc):
        acc,nidx,didx=struct.unpack_from('>HHH',data,off); off+=6
        ac=struct.unpack_from('>H',data,off)[0]; off+=2
        for _ in range(ac):
            nl,al=struct.unpack_from('>HI',data,off); off+=6+al
        fields.append((utf(nidx),utf(didx),acc))
    mc=struct.unpack_from('>H',data,off)[0]; off+=2
    methods=[]
    for _ in range(mc):
        acc,nidx,didx=struct.unpack_from('>HHH',data,off); off+=6
        name=utf(nidx); desc=utf(didx)
        ac=struct.unpack_from('>H',data,off)[0]; off+=2
        code=None
        for _ in range(ac):
            an=utf(struct.unpack_from('>H',data,off)[0]); al=struct.unpack_from('>I',data,off+2)[0]; off+=6
            payload=data[off:off+al]; off+=al
            if an=='Code': code=payload
        methods.append((name,desc,acc,code))
    return {'access':access,'name':cls(thisc),'super':cls(superc) if superc else None,'interfaces':ifaces,'fields':fields,'methods':methods,'cp':cp}

def cp_utf(cp, idx):
    return cp[idx] if isinstance(cp[idx], str) else None
def cp_class(cp, idx):
    e=cp[idx]
    return cp_utf(cp, e[1]) if isinstance(e,tuple) and e[0]=='class' else None
def cp_nat(cp, idx):
    e=cp[idx]
    if isinstance(e,tuple) and e[0]==12:
        return cp_utf(cp,e[1]), cp_utf(cp,e[2])
    return None,None
def cp_member(cp, idx):
    # tag 9/10/11: (tag, class_idx, nat_idx)
    e=cp[idx]
    if isinstance(e,tuple) and e[0] in (9,10,11):
        return cp_class(cp,e[1])+'.'+cp_nat(cp,e[2])[0], cp_nat(cp,e[2])[1]
    return '?','?'
def cp_const(cp, idx):
    e=cp[idx]
    if isinstance(e,str): return ('str',e)
    if isinstance(e,tuple):
        if e[0]=='int': return ('int',e[1])
        if e[0]=='long': return ('long',e[1])
        if e[0]=='float': return ('float',e[1])
        if e[0]=='double': return ('double',e[1])
        if e[0] in (7,): return ('class',cp_class(cp,idx))
        if e[0]==8: return ('str',cp_utf(cp,e[1]))
        if e[0] in (16,19,20): return ('methodtype',cp_utf(cp,e[1]))
    return ('const',repr(e))

def parse_code(code):
    ms,ml,cl=struct.unpack_from('>HHI',code,0)
    return bytes(code[8:8+cl])

LEN={op:1 for op in range(0x100)}
LEN.update({0x10:2,0x11:3,0x12:2,0x13:3,0x14:3,0x15:2,0x16:2,0x17:2,0x18:2,0x19:2,0x36:2,0x37:2,0x38:2,0x39:2,0x3a:2,0x84:3})
for op in range(0x99,0xa9): LEN[op]=3
LEN.update({0xc6:3,0xc7:3,0xb2:3,0xb3:3,0xb4:3,0xb5:3,0xb6:3,0xb7:3,0xb8:3,0xb9:5,0xba:5,0xbb:3,0xbc:2,0xbd:3,0xc0:3,0xc1:3,0xc5:4,0xc8:5,0xc9:5,0xaa:-1,0xab:-1,0xc4:-1})

def insn_len(code, pc):
    op=code[pc]
    if op==0xaa:
        pad=(4-((pc+1)%4))%4; base=pc+1+pad
        lo,hi=struct.unpack_from('>ii',code,base+4)
        return base+12+4*(hi-lo+1)-pc
    if op==0xab:
        pad=(4-((pc+1)%4))%4; base=pc+1+pad
        lo,hi=struct.unpack_from('>ii',code,base+4)
        return base+12+8*(hi-lo+1)-pc
    if op==0xc4:
        return 6 if code[pc+1]==0x84 else 4
    return LEN[op]

def desc_nargs(params):
    cnt=0; i=0
    while i<len(params):
        c=params[i]
        while params[i]=='[': i+=1
        if params[i]=='L':
            i=params.index(';',i)+1
        else: i+=1
        cnt+=1
    return cnt

def walk(code, cp):
    n=len(code)
    targets=set()
    p=0
    while p<n:
        op=code[p]; l=insn_len(code,p)
        if l<=0: break
        if 0x99<=op<=0xa8 or op in (0xc6,0xc7):
            targets.add(p+struct.unpack_from('>h',code,p+1)[0])
        elif op in (0xc8,0xc9):
            targets.add(p+struct.unpack_from('>i',code,p+1)[0])
        elif op in (0xaa,0xab):
            pad=(4-((p+1)%4))%4; base=p+1+pad
            default=struct.unpack_from('>i',code,base)[0]
            lo,hi=struct.unpack_from('>ii',code,base+4)
            targets.add(p+default)
            step=4 if op==0xaa else 8
            for k in range(hi-lo+1):
                off=struct.unpack_from('>i',code,base+12+step*k)[0]
                targets.add(p+off)
        p+=l
    stack=[]; events=[]; pc=0
    written=set()  # a reassigned parameter is no longer the original ctor input
    def pop():
        return stack.pop() if stack else ('U',)
    def push(v): stack.append(v)
    while pc<n:
        if pc in targets: stack.clear()
        op=code[pc]
        if insn_len(code,pc)<=0: break
        if 0x36 <= op <= 0x3a or op == 0x84:
            written.add(code[pc+1])
            if op in (0x37, 0x39): written.add(code[pc+1]+1)
        elif 0x3b <= op <= 0x4e:
            index = (op-0x3b) % 4
            written.add(index)
            if (op-0x3b)//4 in (1,3): written.add(index+1)
        if 0x02<=op<=0x08: push(('C','int',op-3))
        elif op==0x09: push(('C','long',0))
        elif op==0x0a: push(('C','long',1))
        elif op==0x0b: push(('C','float',0.0))
        elif op==0x0c: push(('C','float',1.0))
        elif op==0x0d: push(('C','float',2.0))
        elif op==0x0e: push(('C','double',0.0))
        elif op==0x0f: push(('C','double',1.0))
        elif op==0x01: push(('C','null',None))
        elif op==0x10: push(('C','int',struct.unpack_from('>b',code,pc+1)[0]))
        elif op==0x11: push(('C','int',struct.unpack_from('>h',code,pc+1)[0]))
        elif op==0x12: push(('C','ldc',cp_const(cp,code[pc+1])))
        elif op==0x13: push(('C','ldc',cp_const(cp,struct.unpack_from('>H',code,pc+1)[0])))
        elif op==0x14: push(('U',))  # ldc2_w is a constant, not a local
        elif 0x15<=op<=0x19:
            # iload/lload/fload/dload/aload use an explicit JVM local index. The
            # old walker lost every record component beyond the first 3 slots.
            push(('L',code[pc+1]) if code[pc+1] not in written else ('U',))
        elif 0x1a<=op<=0x2d:
            index = (op-0x1a) % 4
            push(('L',index) if index not in written else ('U',))
        elif 0x2e<=op<=0x35: pop(); pop(); push(('U',))
        elif 0x36<=op<=0x4e: pop()  # one stack entry per value, also for long/double
        elif 0x4f<=op<=0x56: pop(); pop(); pop()
        elif 0x57<=op<=0x58: pop()
        elif op==0x59:
            v=pop(); push(v); push(v)
        elif op==0x5a:
            v1=pop(); v2=pop(); push(v1); push(v2); push(v1)
        elif op==0x5b:
            v1=pop(); v2=pop(); v3=pop(); push(v1); push(v3); push(v2); push(v1)
        elif op==0x5c:
            v1=pop(); v2=pop(); v3=pop(); v4=pop(); push(v2); push(v1); push(v4); push(v3); push(v2); push(v1)
        elif op==0x5d:
            v1=pop(); v2=pop(); v3=pop(); push(v2); push(v1); push(v3); push(v2); push(v1)
        elif op==0x5e:
            v1=pop(); v2=pop(); push(v1); push(v2); push(v1)
        elif op==0x5f:
            v1=pop(); v2=pop(); push(v1); push(v2); push(v1)
        elif 0x60<=op<=0x83:
            pop(); pop(); push(('U',))
        elif 0x84<=op<=0x93:
            if op!=0x84: pop(); pop(); push(('U',))
        elif 0x94<=op<=0x98: pop(); pop(); push(('C','int',0))
        elif 0x99<=op<=0x9e: pop(); pop()
        elif 0x9f<=op<=0xa6: pop(); pop()
        elif 0xa7<=op<=0xa8: pass
        elif op in (0xa9,0xaa,0xab): pass
        elif op==0xac: pop()
        elif op==0xad: pop(); pop()
        elif op==0xae: pop()
        elif op==0xaf: pop(); pop()
        elif op==0xb0: pop()
        elif op==0xb1: events.append(('RETURN',))
        elif op==0xb2:
            idx=struct.unpack_from('>H',code,pc+1)[0]; push(('G',)+cp_member(cp,idx))
        elif op==0xb3:
            idx=struct.unpack_from('>H',code,pc+1)[0]; val=pop(); events.append(('PUTSTATIC',)+cp_member(cp,idx)+(val,))
        elif op==0xb4:
            pop(); idx=struct.unpack_from('>H',code,pc+1)[0]; push(('U',))
        elif op==0xb5:
            val=pop(); obj=pop(); idx=struct.unpack_from('>H',code,pc+1)[0]
            events.append(('PUTFIELD',)+cp_member(cp,idx)+(val,obj))
        elif op in (0xb6,0xb7,0xb8,0xb9):
            idx=struct.unpack_from('>H',code,pc+1)[0]
            owner,desc=cp_member(cp,idx)
            nargs=desc_nargs(desc[1:desc.index(')')]) if desc and desc.startswith('(') else 0
            args=[pop() for _ in range(nargs)][::-1]
            recv=pop() if op!=0xb8 else None
            if op==0xb7:
                events.append(('INVOKESPECIAL',owner,desc,args,recv))
            elif op==0xb6:
                push(('U',))
            else:
                push(('U',))
        elif op==0xba:
            push(('U',))
        elif op==0xbb: push(('U',))
        elif op==0xbc: pop(); push(('U',))
        elif op==0xbd: pop(); push(('U',))
        elif op==0xbe: pop(); push(('U',))
        elif op==0xbf: pop()
        elif op==0xc0: pass
        elif op==0xc1: pop(); push(('U',))
        elif op==0xc2: pop()
        elif op==0xc3: pop()
        elif op==0xc5: pop(); push(('U',))
        elif op in (0xc6,0xc7): pop()
        elif op==0xc4:
            if code[pc+1]==0x84: pass
            else: pop()
        pc+=insn_len(code,pc)
    return events


# ---------------------------------------------------------------------------
#  mapping + plan
# ---------------------------------------------------------------------------
PRIM = {'B':'byte','C':'char','D':'double','F':'float','I':'int','J':'long','S':'short','Z':'boolean'}

def parse_desc_params(desc):
    """Split method descriptor params -> list of official type descriptors."""
    assert desc.startswith('(')
    i = 1
    out = []
    while desc[i] != ')':
        start = i
        while desc[i] == '[':
            i += 1
        if desc[i] == 'L':
            i = desc.index(';', i) + 1
        else:
            i += 1
        out.append(desc[start:i])
    return out

def parse_tiny(path):
    classes = {}          # official -> intermediary
    fields = {}           # owner official -> list of (desc, off_name, inter_name, named)
    cur = None
    for line in open(path, encoding='utf8'):
        parts = line.rstrip('\n').split('\t')
        if not parts:
            continue
        if parts[0] == 'c' and len(parts) >= 4:
            cur = parts[1]
            classes[cur] = parts[2]
        elif len(parts) >= 6 and parts[0] == '' and parts[1] == 'f' and cur is not None:
            # tiny v2 member lines are indented: \t f <desc> <official> <intermediary> <named>
            fields.setdefault(cur, []).append((parts[2], parts[3], parts[4], parts[5]))
    return classes, fields

def java_type(desc, classes):
    """Official type descriptor -> Java source type in the generated intermediary tree, or None."""
    dims = 0
    while desc.startswith('['):
        dims += 1
        desc = desc[1:]
    if desc in PRIM:
        base = PRIM[desc]
    elif desc.startswith('L') and desc.endswith(';'):
        off = desc[1:-1]
        if off == 'java/lang/String':
            base = 'java.lang.String'
        elif off in classes:
            inter = classes[off]
            if not inter.startswith('net/minecraft/'):
                return None
            import re
            if re.search(r'\$[0-9]+$', inter):
                return None  # anonymous nested class: emitted name differs (_1)
            base = inter.replace('/', '.').replace('$', '.')
        elif off.startswith(('java/', 'com/mojang/')):
            # real library classes guaranteed on the mod runtime classpath (JDK + DFU/logging/authlib);
            # netty/guava/slf4j/brigadier are NOT guaranteed at heavy-mod runtime, so ctors with those
            # parameter types are skipped (avoid ClassNotFoundException during verification).
            base = off.replace('/', '.').replace('$', '.')
        else:
            return None
    else:
        return None
    return base + '[]' * dims

# (intermediary class, comma-joined Java param types) -> "field=argN;..."
SPECIAL_ASSIGNS = {
    # record EntityDimensions(width, height, eyeHeight, attachments, fixed): the
    # 3-arg ctor chains this(width, height, height*0.85f, defaultAttachments, fixed).
    ('net/minecraft/class_4048', 'float,float,boolean'):
        'comp_2185=arg0;comp_2186=arg1;comp_2189=arg2',
    # TextColor(int): the real body stores (value & 0xFFFFFF), so the PUTFIELD input is not the
    # bare parameter and the automatic pass drops it. frostiful resolves colours through
    # TextColor.fromLegacyFormat during static init and needs the value present.
    ('net/minecraft/class_5251', 'int'):
        'field_24364=arg0',
    # BlockSetType(String name): record component stored via a canonical constructor whose
    # PUTFIELD is not a bare parameter pass. biomeswevegone reads it while building custom wood
    # sets; a missing name produced "biomeswevegone:null" Identifier failures.
    ('net/minecraft/class_8177', 'java.lang.String'):
        'comp_1289=arg0',
    # Block(Properties): the generated ctor stored no reference to Properties, so a block's
    # description id / id could not be derived afterwards. BlockBehaviour keeps the reference in
    # field_23155 (properties); store it here through the inherited field so
    # ShadowBlockBehaviour.descriptionId() can read the effective description id.
    ('net/minecraft/class_2248', 'net.minecraft.class_4970.class_2251'):
        'field_23155=arg0',
    # WoodType(String name, BlockSetType setType): the real 2-arg ctor delegates to the 6-arg one
    # with default sounds, so the name store is not visible in this method's bytecode.
    ('net/minecraft/class_4719', 'java.lang.String,net.minecraft.class_8177'):
        'comp_1299=arg0;comp_1300=arg1',
}

def block_entity_support(c, classes, field_by_off):
    """Read BlockEntityType.<clinit>'s register(id, factory, Blocks.*...) arrays.

    A shadow constructor does not reproduce class initializers. Emit only the proven
    type -> supported-block edges, not an invented factory or a writable global set.
    Reject an unexpected array shape rather than silently dropping blocks.
    """
    owner, cp = c['name'], c['cp']
    (payload,) = (data for name, _, _, data in c['methods'] if name == '<clinit>')
    code = parse_code(payload)
    desc = 'L' + owner + ';'
    expected = {name for name, dtype, flags in c['fields'] if dtype == desc and flags & 8}
    found = {}
    pc, prev = 0, None
    blocks, array_size, stores = [], None, 0
    while pc < len(code):
        op = code[pc]
        if op == 0xbd:  # ANEWARRAY Block
            item = cp_class(cp, struct.unpack_from('>H', code, pc+1)[0])
            if classes.get(item) == 'net/minecraft/class_2248':
                size = code[prev]
                if array_size is not None or not (0x03 <= size <= 0x08 or size == 0x10):
                    raise ValueError('unexpected BlockEntityType registration size')
                array_size = code[prev+1] if size == 0x10 else size - 3
        elif op == 0x53 and array_size is not None:  # AASTORE
            stores += 1
        elif op in (0xb2, 0xb3):
            member, dtype = cp_member(cp, struct.unpack_from('>H', code, pc+1)[0])
            src, name = member.rsplit('.', 1)
            if op == 0xb2 and classes.get(src) == 'net/minecraft/class_2246' and array_size is not None:
                blocks.append(field_by_off[(src, dtype, name)])
            if op == 0xb3 and src == owner and dtype == desc:
                if not blocks or len(blocks) != stores or stores != array_size or code[prev] != 0xb8:
                    raise ValueError('incomplete BlockEntityType registration ' + name)
                found[name] = blocks
                blocks, array_size, stores = [], None, 0
        prev, pc = pc, pc + insn_len(code, pc)
    if set(found) != expected:
        raise ValueError('missing BlockEntityType registrations')
    return ['#block-entity\t%s\t%s' % (field_by_off[(owner, desc, n)], ','.join(values))
            for n, values in sorted(found.items())]


def main():
    if len(sys.argv) != 4:
        raise SystemExit('usage: ctor_plan.py <server-jar> <merged-tiny> <out.tsv>')
    jar_path, tiny_path, out_path = sys.argv[1], sys.argv[2], sys.argv[3]
    classes, fields = parse_tiny(tiny_path)
    field_by_off = {}
    for owner, flist in fields.items():
        for desc, oname, iname, named in flist:
            field_by_off[(owner, desc, oname)] = iname
    field_names_by_type = {}
    for owner, flist in fields.items():
        for desc, oname, iname, named in flist:
            field_names_by_type.setdefault((owner, desc), []).append(iname)

    z = zipfile.ZipFile(jar_path)
    names = set(z.namelist())
    parsed_super = {}
    parsed_fields = {}
    # Pre-pass: fill parsed_super for every class first. The ctor loop used to populate it
    # lazily in sorted-name order, so a subclass processed before its ancestors saw a truncated
    # super chain and the Block properties fallback below missed e.g. class_2356 -> class_2261 ->
    # class_2248 -> class_4970 (field_23155=properties).
    for entry in sorted(names):
        if not entry.endswith('.class'):
            continue
        off = entry[:-6]
        if off not in classes:
            continue
        try:
            c0 = parse_class(z.read(entry))
        except Exception:
            continue
        parsed_super[off] = c0['super']
    block_official = next((o for o, v in classes.items() if v == 'net/minecraft/class_2248'), None)
    block_behaviour_official = next((o for o, v in classes.items()
                                     if v == 'net/minecraft/class_4970'), None)
    properties_desc = None
    for (fd, on, inn, named) in fields.get(block_behaviour_official, []):
        if inn == 'field_23155':
            properties_desc = fd
            break
    block_descendants = set()
    if block_official is not None:
        block_descendants.add(block_official)
    for off2 in parsed_super:
        cur2 = parsed_super.get(off2)
        guard = 0
        while cur2 is not None and guard < 12:
            if cur2 == block_official:
                block_descendants.add(off2)
                break
            cur2 = parsed_super.get(cur2)
            guard += 1
    initializers = []
    rows = []
    skipped_ctors = 0
    skipped_classes = 0
    for entry in sorted(names):
        if not entry.endswith('.class'):
            continue
        off = entry[:-6]
        if off not in classes:
            continue
        inter = classes[off]
        if not inter.startswith('net/minecraft/'):
            continue
        try:
            c = parse_class(z.read(entry))
        except Exception:
            skipped_classes += 1
            continue
        if inter == 'net/minecraft/class_2591':
            initializers = block_entity_support(c, classes, field_by_off)
        parsed_super[off] = c['super']
        parsed_fields[off] = fields.get(off, [])
        access = c['access']
        if access & 0x0200 or access & 0x4000:  # interface / enum
            continue
        import re
        if re.search(r'\$[0-9]+$', inter):
            continue  # anonymous nested: emitted name differs
        ctors = []
        seen = set()
        for mname, mdesc, macc, code in c['methods']:
            if mname != '<init>' or code is None:
                continue
            # Include non-public real ctors too: Fabric Access Wideners make e.g.
            # Activity(String)/LevelResource(String) callable from mods; the shadow
            # tree has no access-widener ctor injection, so emit them public.
            if macc & 0x1000:  # synthetic
                continue
            try:
                pdescs = parse_desc_params(mdesc)
            except Exception:
                skipped_ctors += 1
                continue
            jtypes = []
            ok = True
            for pd in pdescs:
                # This record already requires Guava in both its fields and its accessors.
                # Keep the generic foreign-type filter for classes without that dependency.
                if inter in ('net/minecraft/class_3852', 'net/minecraft/class_1299') and pd == 'Lcom/google/common/collect/ImmutableSet;':
                    # EntityType's full ctor takes ImmutableSet<Block>; bigglobe builds custom
                    # entity types with it (BigGlobeEntityTypes.register).
                    jt = 'com.google.common.collect.ImmutableSet'
                else:
                    jt = java_type(pd, classes)
                if jt is None:
                    ok = False
                    break
                jtypes.append(jt)
            if not ok:
                skipped_ctors += 1
                continue
            # MerchantOffer's full copy path has ten parameters, and the
            # dual-input provider factory has nine. Keep the usual cap elsewhere.
            limit = {'net/minecraft/class_1914': 10, 'net/minecraft/class_3853$class_4164': 9,
                     'net/minecraft/class_8177': 14, 'net/minecraft/class_1299': 16}.get(inter, 8)
            if not 0 < len(jtypes) <= limit:
                continue
            # Single-param (int)/(long) real ctors (e.g. ColorRGBA(int rgba), Weapon(int),
            # BlockPos(long packed)) are kept: the shadow generator disambiguates its own
            # allocation ctors to (int,boolean)/(long,boolean) for such classes.
            key = tuple(jtypes)
            if key in seen:
                continue
            seen.add(key)
            slot_map = {}
            slot = 1
            for pi, pd in enumerate(pdescs):
                slot_map[slot] = pi
                slot += 2 if pd in ('J', 'D') else 1
            try:
                ev = walk(parse_code(code), c['cp'])
            except Exception:
                ev = []
            assigns = []
            assigned_params = set()
            assigned_fields = set()
            for e in ev:
                if e[0] != 'PUTFIELD':
                    continue
                member, fdesc, val, obj = e[1], e[2], e[3], e[4]
                if obj != ('L', 0):
                    continue
                if '.' not in member:
                    continue
                fowner, fname = member.rsplit('.', 1)
                if not (isinstance(val, tuple) and val[0] == 'L' and val[1] in slot_map):
                    continue
                pidx = slot_map[val[1]]
                # field must be declared on a mapped class and have same official descriptor
                if fowner not in classes:
                    continue
                if pdescs[pidx] != fdesc:
                    continue
                iname = field_by_off.get((fowner, fdesc, fname))
                if iname is None or iname in assigned_fields:
                    continue
                assigned_fields.add(iname)
                assigned_params.add(pidx)
                assigns.append((iname, pidx))
            # Block subclasses: store the Properties argument into BlockBehaviour.field_23155.
            # Generated subclass ctors call super(shadowBytes) directly and never run the real
            # super ctor, so properties-derived state would be lost. Only the properties parameter
            # is targeted: a generic "same-type inherited field" fallback misfired (it assigned
            # explosionResistance = effectDuration, both float).
            if off in block_descendants and properties_desc is not None:
                for pidx, pd in enumerate(pdescs):
                    if (pd == properties_desc and pidx not in assigned_params
                            and 'field_23155' not in assigned_fields):
                        assigned_fields.add('field_23155')
                        assigned_params.add(pidx)
                        assigns.append(('field_23155', pidx))
                        break
            # hand-verified overrides where the real ctor only chains this(...) and the
            # chained ctor's parameter stores are not visible in this method's bytecode
            spec_key = (inter, ','.join(jtypes))
            if spec_key in SPECIAL_ASSIGNS:
                assigns = [(tok.split('=')[0], int(tok.split('=')[1][3:]))
                           for tok in SPECIAL_ASSIGNS[spec_key].split(';') if tok]
            ctors.append((jtypes, assigns))
        ctors.sort(key=lambda x: len(x[0]))
        for jtypes, assigns in ctors:
            assign_text = ';'.join('%s=arg%d' % (f, i) for f, i in assigns)
            rows.append('%s\t%s\t%s' % (inter, ','.join(jtypes), assign_text))
    with open(out_path, 'w', encoding='utf8', newline='\n') as fh:
        fh.write('# generated by tools/codegen/gen-nms/ctor_plan.py -- do not edit\n')
        for row in initializers + rows:
            fh.write(row + '\n')
    print('block-entity support sets:', len(initializers))
    ctor_count = len(rows)
    class_count = len(set(r.split('\t')[0] for r in rows))
    print('ctor-plan: classes=%d constructors=%d skipped-ctors=%d skipped-classes=%d out=%s'
          % (class_count, ctor_count, skipped_ctors, skipped_classes, out_path))
    for probe in ('net/minecraft/class_3414', 'net/minecraft/class_8710$class_9154',
                  'net/minecraft/class_5218', 'net/minecraft/class_3545',
                  'net/minecraft/class_4168', 'net/minecraft/class_1792',
                  'net/minecraft/class_1826', 'net/minecraft/class_1761$class_7913'):
        hits = [r for r in rows if r.startswith(probe + '\t')]
        print('  sample', probe, '->', len(hits), 'ctor(s):', [h.split('\t')[1] for h in hits][:3])

if __name__ == '__main__':
    main()
