"""Locate API-23+ framework calls inside an APK's dex, and map the calling
method back to its original .kt source file via class_def source_file_idx."""
import struct, zipfile, sys

# instruction sizes in 16-bit code units, indexed by opcode
SIZE = [1] * 256
for op in range(0x02, 0x03): SIZE[op] = 2   # move/from16
for op in (0x03,): SIZE[op] = 3            # move/16
SIZE[0x05] = 2; SIZE[0x06] = 3            # move-wide
SIZE[0x08] = 2; SIZE[0x09] = 3            # move-object
for op in range(0x13, 0x14): SIZE[op] = 2  # const/16
SIZE[0x14] = 3; SIZE[0x15] = 2           # const, const/high16
SIZE[0x16] = 2; SIZE[0x17] = 3; SIZE[0x18] = 5; SIZE[0x19] = 2
SIZE[0x1a] = 2; SIZE[0x1b] = 3; SIZE[0x1c] = 2
for op in range(0x1f, 0x22): SIZE[op] = 2  # check-cast, instance-of
SIZE[0x22] = 2; SIZE[0x23] = 2; SIZE[0x24] = 3; SIZE[0x25] = 3; SIZE[0x26] = 3
for op in range(0x28, 0x2a): SIZE[op] = 2 if op == 0x29 else 1
SIZE[0x29] = 2; SIZE[0x2a] = 3            # goto/16, goto/32
SIZE[0x2b] = 3; SIZE[0x2c] = 3            # packed/sparse-switch
for op in range(0x2d, 0x32): SIZE[op] = 2  # cmp*
for op in range(0x32, 0x3e): SIZE[op] = 2  # if*
for op in range(0x44, 0x6e): SIZE[op] = 2  # aget/aput/iget/iput/sget/sput
for op in range(0x6e, 0x73): SIZE[op] = 3  # invoke-kind
for op in range(0x74, 0x79): SIZE[op] = 3  # invoke-kind/range
for op in range(0x90, 0xb0): SIZE[op] = 2  # binop
for op in range(0xd0, 0xd8): SIZE[op] = 2  # binop/lit16
for op in range(0xd8, 0xe3): SIZE[op] = 2  # binop/lit8
SIZE[0xfa] = 4; SIZE[0xfb] = 4            # invoke-polymorphic
SIZE[0xfc] = 3; SIZE[0xfd] = 3            # invoke-custom
SIZE[0xfe] = 2; SIZE[0xff] = 2            # const-method-handle/type

INVOKE = set(range(0x6e, 0x73)) | set(range(0x74, 0x79)) | {0xfa, 0xfb, 0xfc, 0xfd}


def uleb128(data, off):
    result = 0
    shift = 0
    while True:
        b = data[off]
        off += 1
        result |= (b & 0x7F) << shift
        if not (b & 0x80):
            break
        shift += 7
    return result, off


class Dex:
    def __init__(self, data):
        self.d = data
        self.string_ids_size, self.string_ids_off = struct.unpack_from('<II', data, 0x38)
        self.type_ids_size, self.type_ids_off = struct.unpack_from('<II', data, 0x40)
        self.proto_ids_size, self.proto_ids_off = struct.unpack_from('<II', data, 0x48)
        self.method_ids_size, self.method_ids_off = struct.unpack_from('<II', data, 0x58)
        self.class_defs_size, self.class_defs_off = struct.unpack_from('<II', data, 0x60)
        self.strings = self._load_strings()
        self.types = [self.strings[self.u32(self.type_ids_off + 4 * i)]
                      for i in range(self.type_ids_size)]

    def u16(self, o):
        return struct.unpack_from('<H', self.d, o)[0]

    def u32(self, o):
        return struct.unpack_from('<I', self.d, o)[0]

    def _load_strings(self):
        out = []
        for i in range(self.string_ids_size):
            off = self.u32(self.string_ids_off + 4 * i)
            _, p = uleb128(self.d, off)
            end = self.d.index(b'\x00', p)
            out.append(self.d[p:end].decode('utf-8', 'replace'))
        return out

    def proto(self, idx):
        base = self.proto_ids_off + 12 * idx
        ret = self.types[self.u32(base + 4)]
        poff = self.u32(base + 8)
        params = []
        if poff:
            n = self.u32(poff)
            for k in range(n):
                params.append(self.types[self.u16(poff + 4 + 2 * k)])
        return "(%s)%s" % (",".join(params), ret)

    def method_ref(self, idx):
        base = self.method_ids_off + 8 * idx
        return (self.types[self.u16(base)],
                self.strings[self.u32(base + 4)],
                self.proto(self.u16(base + 2)))

    def class_defs(self):
        out = []
        for i in range(self.class_defs_size):
            base = self.class_defs_off + 32 * i
            class_idx, access, super_idx, ifaces, src_idx, annot, cdata, svalues = \
                struct.unpack_from('<IIIIIIII', self.d, base)
            out.append({
                'type': self.types[class_idx],
                'source': self.strings[src_idx] if src_idx != 0xFFFFFFFF else None,
                'class_data_off': cdata,
            })
        return out

    def methods_of(self, class_data_off):
        """yield (method_idx, code_off) for a class_data_item"""
        if not class_data_off:
            return []
        off = class_data_off
        sf, off = uleb128(self.d, off)
        inf, off = uleb128(self.d, off)
        dm, off = uleb128(self.d, off)
        vm, off = uleb128(self.d, off)
        for _ in range(sf):
            _, off = uleb128(self.d, off)
            _, off = uleb128(self.d, off)
        for _ in range(inf):
            _, off = uleb128(self.d, off)
            _, off = uleb128(self.d, off)
        out = []
        for count in (dm, vm):
            idx = 0
            for _ in range(count):
                diff, off = uleb128(self.d, off)
                idx += diff
                _, off = uleb128(self.d, off)
                code_off, off = uleb128(self.d, off)
                out.append((idx, code_off))
        return out

    def code_calls(self, code_off, target_idx):
        """return True if this code_item invokes method index target_idx"""
        if not code_off:
            return False
        regs = self.u16(code_off)
        ins = self.u16(code_off + 2)
        outs = self.u16(code_off + 4)
        tries = self.u16(code_off + 6)
        insns_size = self.u32(code_off + 12)
        base = code_off + 16
        i = 0
        while i < insns_size:
            op = self.u16(base + 2 * i)
            opcode = op & 0xFF
            if opcode in INVOKE:
                midx = self.u16(base + 2 * (i + 1))
                if midx == target_idx:
                    return True
            size = SIZE[opcode]
            if size == 0:
                size = 1
            i += size
        return False


def main(apk, want_classes):
    z = zipfile.ZipFile(apk)
    dexdata = z.read('classes.dex')
    dex = Dex(dexdata)
    print("APK %s: %d classes, %d method refs" % (apk, dex.class_defs_size, dex.method_ids_size))

    targets = {}
    for i in range(dex.method_ids_size):
        cls, name, proto = dex.method_ref(i)
        if cls.startswith('Landroid/') and name in ('getSystemService', 'getActiveNetwork'):
            targets[i] = (cls, name, proto)
    print("\n=== API-23 framework methods this APK references ===")
    for i, t in sorted(targets.items()):
        print("  #%d %s.%s%s" % (i, t[0].replace('/', '.'), t[1], t[2]))

    cdefs = dex.class_defs()
    print("\n=== source files for classes named %s ===" % want_classes)
    for cd in cdefs:
        simple = cd['type'].rsplit('/', 1)[-1].strip('L;')
        if simple in want_classes:
            print("  %-12s source file: %s" % (simple, cd['source']))

    print("\n=== callers of those API-23 methods ===")
    for cd in cdefs:
        for midx, code_off in dex.methods_of(cd['class_data_off']):
            for t_idx, t in targets.items():
                if dex.code_calls(code_off, t_idx):
                    cls, name, proto = dex.method_ref(midx)
                    simple = cd['type'].rsplit('/', 1)[-1].strip('L;')
                    print("  %s.%s   [source: %s]\n      calls %s.%s%s"
                          % (simple, name, cd['source'],
                             t[0].replace('/', '.'), t[1], t[2]))
                    break


if __name__ == '__main__':
    main(sys.argv[1], sys.argv[2].split(','))
