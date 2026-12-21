"""Audit the minSdkVersion declared by every AAR in the Gradle module cache.

Anything with minSdk > the target device's API level cannot be used on the
projector (which is really API 22, despite advertising "Android 9.0").

Usage:
    python tools/api21/audit-aar-minsdk.py [--cache <dir>] [--threshold 21] [--csv out.csv]
"""
import argparse
import os
import struct
import sys
import zipfile

T_INT_DEC = 0x10
ANDROID_NS = "http://schemas.android.com/apk/res/android"


class AXML:
    """Minimal binary AndroidManifest.xml reader (string pool + attribute scan)."""

    def __init__(self, data):
        self.d = data
        self.strings = []

    def u16(self, o):
        return struct.unpack_from('<H', self.d, o)[0]

    def u32(self, o):
        return struct.unpack_from('<I', self.d, o)[0]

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
                n = self.d[p]
                p += 1
                if n & 0x80:
                    p += 1
                n = self.d[p]
                p += 1
                if n & 0x80:
                    n = ((n & 0x7F) << 8) | self.d[p]
                    p += 1
                out.append(self.d[p:p + n].decode('utf-8', 'replace'))
            else:
                n = self.u16(p)
                p += 2
                if n & 0x8000:
                    n = ((n & 0x7FFF) << 16) | self.u16(p)
                    p += 2
                out.append(self.d[p:p + n * 2].decode('utf-16-le', 'replace'))
        self.strings = out

    def s(self, i):
        return self.strings[i] if 0 <= i < len(self.strings) else None

    def find_attr(self, elem, attr):
        """Return the int value of an android: attribute, or None."""
        off = 8
        while off + 8 <= len(self.d):
            ctype = self.u16(off)
            csize = self.u32(off + 4)
            if csize == 0:
                break
            if ctype == 0x0001:
                self.parse_pool(off)
            elif ctype == 0x0102:
                name = self.s(self.u32(off + 20))
                astart = self.u16(off + 24)
                asize = self.u16(off + 26)
                acount = self.u16(off + 28)
                base = off + 16 + astart
                for i in range(acount):
                    a = base + i * asize
                    an = self.s(self.u32(a + 4))
                    ns = self.s(self.u32(a))
                    dt = self.d[a + 15]
                    data = self.u32(a + 16)
                    if name == elem and an == attr and ns == ANDROID_NS and dt == T_INT_DEC:
                        return data
            off += csize
        return None


def read_min_sdk(aar_path):
    try:
        with zipfile.ZipFile(aar_path) as z:
            if 'AndroidManifest.xml' not in z.namelist():
                return None
            ax = AXML(z.read('AndroidManifest.xml'))
            # minSdkVersion lives on <uses-sdk>; some AARs put it on <manifest>
            return ax.find_attr('uses-sdk', 'minSdkVersion') or ax.find_attr('manifest', 'minSdkVersion')
    except Exception:
        return None


def default_cache():
    # The workspace pins GRADLE_USER_HOME to D:\CastBay\env\gradle-home (see
    # README / env\setup-env.ps1). Default to it when set, so the audit scans the
    # cache Gradle actually uses instead of the empty one under C:\Users\...\.gradle.
    base = os.environ.get('GRADLE_USER_HOME') or os.path.expanduser('~/.gradle')
    return os.path.join(base, 'caches', 'modules-2', 'files-2.1')


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--cache', default=default_cache())
    ap.add_argument('--threshold', type=int, default=21)
    ap.add_argument('--csv', default=None)
    args = ap.parse_args()

    if not os.path.isdir(args.cache):
        print("gradle cache not found: %s" % args.cache)
        sys.exit(2)

    rows = []
    for root, _dirs, files in os.walk(args.cache):
        for f in files:
            if not f.endswith('.aar'):
                continue
            path = os.path.join(root, f)
            ms = read_min_sdk(path)
            if ms is None:
                continue
            rows.append((f[:-4], ms, path))

    too_high = sorted([r for r in rows if r[1] > args.threshold], key=lambda r: (-r[1], r[0]))

    if not rows:
        print("scanned 0 AARs - the Gradle module cache is empty or --cache points elsewhere.")
        print("  cache checked: %s" % args.cache)
        print("  Run a Gradle build first (assembleDebug), or pass --cache <dir>.")
        print("  This workspace pins GRADLE_USER_HOME to D:\\CastBay\\env\\gradle-home.")
        sys.exit(2)

    print("scanned %d AARs with a readable minSdkVersion" % len(rows))
    print("declaring minSdk > %d: %d\n" % (args.threshold, len(too_high)))
    for name, ms, path in too_high:
        print("  minSdk=%-3d  %s" % (ms, name))

    if args.csv:
        with open(args.csv, 'w', encoding='utf-8', newline='') as fh:
            fh.write('artifact,minSdk,path\n')
            for name, ms, path in sorted(rows):
                fh.write('"%s",%d,"%s"\n' % (name, ms, path.replace('"', '""')))
        print("\ncsv written: %s" % args.csv)

    if too_high:
        print("\nDowngrade or replace every artifact listed above before shipping to the projector.")
        sys.exit(1)
    print("\nAll AARs are compatible with minSdk %d." % args.threshold)


if __name__ == '__main__':
    main()
