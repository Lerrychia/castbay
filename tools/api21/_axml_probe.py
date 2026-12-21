import zipfile, struct, sys

T_STRING, T_INT_DEC, T_INT_HEX, T_INT_BOOL, T_REF = 0x03, 0x10, 0x11, 0x12, 0x01
ANDROID_NS = "http://schemas.android.com/apk/res/android"

class AXML:
    def __init__(self, data):
        self.d = data
        self.strings = []

    def u16(self, o): return struct.unpack_from('<H', self.d, o)[0]
    def u32(self, o): return struct.unpack_from('<I', self.d, o)[0]

    def parse_pool(self, off):
        flags = self.u32(off + 16)
        sstart = self.u32(off + 20)
        count = self.u32(off + 8)
        utf8 = bool(flags & 0x100)
        offs = [self.u32(off + 28 + i * 4) for i in range(count)]
        base = off + sstart
        out = []
        for o in offs:
            p = base + o
            if utf8:
                n = self.d[p]; p += 1
                if n & 0x80: p += 1
                n = self.d[p]; p += 1
                if n & 0x80:
                    n = ((n & 0x7F) << 8) | self.d[p]; p += 1
                s = self.d[p:p + n].decode('utf-8', 'replace')
            else:
                n = self.u16(p); p += 2
                if n & 0x8000:
                    n = ((n & 0x7FFF) << 16) | self.u16(p); p += 2
                s = self.d[p:p + n * 2].decode('utf-16-le', 'replace')
            out.append(s)
        self.strings = out

    def s(self, idx):
        return self.strings[idx] if 0 <= idx < len(self.strings) else None

    def parse_start(self, off):
        name = self.s(self.u32(off + 20))
        astart = self.u16(off + 24); asize = self.u16(off + 26)
        acount = self.u16(off + 28)
        base = off + 16 + astart
        attrs = []
        for i in range(acount):
            a = base + i * asize
            ns = self.s(self.u32(a))
            an = self.s(self.u32(a + 4))
            raw = self.s(self.u32(a + 8))
            dt = self.d[a + 15]
            data = self.u32(a + 16)
            if dt == T_STRING:
                val = self.s(data)
            elif dt == T_INT_BOOL:
                val = bool(data)
            elif dt == T_REF:
                val = "@0x%08x" % data
            else:
                val = data
            attrs.append((ns, an, raw, dt, val))
        return name, attrs

    def run(self):
        off = 8
        res_ids = []
        events = []
        while off + 8 <= len(self.d):
            ctype = self.u16(off); hsize = self.u16(off + 2); csize = self.u32(off + 4)
            if csize == 0: break
            if ctype == 0x0001:
                self.parse_pool(off)
            elif ctype == 0x0180:
                res_ids = [self.u32(off + 8 + i * 4) for i in range((csize - 8) // 4)]
            elif ctype == 0x0102:
                events.append(self.parse_start(off))
            off += csize
        return events, res_ids

def fmt(v):
    if isinstance(v, str) and v.startswith("@0x"):
        return v
    return v

def main(path):
    with zipfile.ZipFile(path) as z:
        names = z.namelist()
        data = z.read('AndroidManifest.xml')
    print("APK:", path)
    libs = sorted({n.split('/')[1] for n in names if n.startswith('lib/') and n.count('/') >= 2})
    print("  native libs ABI dirs:", libs if libs else "(none)")
    a = AXML(data)
    events, res_ids = a.run()
    for name, attrs in events:
        if name in ('manifest', 'uses-sdk', 'uses-feature'):
            print("  <%s>" % name)
            for ns, an, raw, dt, val in attrs:
                pref = "android:" if ns == ANDROID_NS else (ns or "")
                print("      %-28s = %r" % (pref + an if ns == ANDROID_NS else an, fmt(val)))
    # top-level element list
    print("  elements:", ", ".join(n for n, _ in events[:40]))

for p in sys.argv[1:]:
    main(p)
