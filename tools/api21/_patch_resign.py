"""Patch an APK's minSdkVersion and re-sign it with a v1 (JAR) signature.

Manifest line wrapping and section-digest conventions were verified byte-for-byte
against a real apksigner/Gradle output.
"""
import zipfile, struct, sys, os, hashlib, base64, datetime, io, re
from cryptography import x509
from cryptography.x509.oid import NameOID
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import rsa
from cryptography.hazmat.primitives.serialization import pkcs7

T_INT_DEC = 0x10
ANDROID_NS = "http://schemas.android.com/apk/res/android"
def is_sig_file(name):
    """True for the APK's own v1 signature files (top-level META-INF only).
    Must NOT match META-INF/versions/*/OSGI-INF/MANIFEST.MF etc., which are real content."""
    n = name.lower()
    if not n.startswith('meta-inf/'):
        return False
    rest = n[len('meta-inf/'):]
    if '/' in rest:
        return False           # nested (OSGi / services / androidx) -> keep
    if rest == 'manifest.mf':
        return True
    return rest.endswith(('.sf', '.rsa', '.dsa', '.ec'))
MAX_LINE = 70   # content bytes per manifest line (apksigner convention)


class AXML:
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
        """Return (int_value, byte_offset_of_typedvalue_data) for an android: attribute."""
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
                        return data, a + 16
            off += csize
        return None, None


def b64(b):
    return base64.b64encode(b).decode('ascii')


def wrap_attr(name, value):
    """JAR manifest attribute line, wrapped at MAX_LINE content bytes.
    Continuation lines start with a single space (apksigner/JAR convention)."""
    logical = ("%s: %s" % (name, value)).encode('utf-8')
    out = bytearray()
    out += logical[:MAX_LINE] + b'\r\n'
    rest = logical[MAX_LINE:]
    while rest:
        out += b' ' + rest[:MAX_LINE - 1] + b'\r\n'
        rest = rest[MAX_LINE - 1:]
    return bytes(out)


def section_bytes(name, digest_b64):
    """One MANIFEST.MF section: Name attr + digest attr + blank line."""
    return wrap_attr('Name', name) + wrap_attr('SHA-256-Digest', digest_b64) + b'\r\n'


def build_manifest(entries):
    """entries: ordered list of (name, bytes). Returns (mf_bytes, {name: section_bytes})."""
    mf = bytearray()
    mf += wrap_attr('Manifest-Version', '1.0')
    mf += wrap_attr('Created-By', '1.0 (Android)')
    mf += b'\r\n'
    main_bytes = bytes(mf)
    sections = {}
    for name, data in entries:
        sec = section_bytes(name, b64(hashlib.sha256(data).digest()))
        mf += sec
        sections[name] = sec
    return bytes(mf), sections, main_bytes


def build_sf(mf_bytes, sections, main_bytes):
    sf = bytearray()
    sf += wrap_attr('Signature-Version', '1.0')
    sf += wrap_attr('Created-By', '1.0 (Android)')
    sf += wrap_attr('SHA-256-Digest-Manifest', b64(hashlib.sha256(mf_bytes).digest()))
    sf += wrap_attr('SHA-256-Digest-Manifest-Main-Attributes', b64(hashlib.sha256(main_bytes).digest()))
    sf += b'\r\n'
    for name, sec in sections.items():
        sf += wrap_attr('Name', name)
        sf += wrap_attr('SHA-256-Digest', b64(hashlib.sha256(sec).digest()))
        sf += b'\r\n'
    return bytes(sf)


def sign_and_write(entries, dst):
    mf_bytes, sections, main_bytes = build_manifest(entries)
    sf_bytes = build_sf(mf_bytes, sections, main_bytes)

    key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    subject = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "Android Debug"),
                         x509.NameAttribute(NameOID.ORGANIZATION_NAME, "Android")])
    cert = (x509.CertificateBuilder().subject_name(subject).issuer_name(subject)
            .public_key(key.public_key()).serial_number(x509.random_serial_number())
            .not_valid_before(datetime.datetime(2024, 1, 1))
            .not_valid_after(datetime.datetime(2054, 1, 1)).sign(key, hashes.SHA256()))
    sig = (pkcs7.PKCS7SignatureBuilder().set_data(sf_bytes)
           .add_signer(cert, key, hashes.SHA256())
           .sign(serialization.Encoding.DER, [pkcs7.PKCS7Options.DetachedSignature]))

    if os.path.exists(dst):
        os.remove(dst)
    zout = zipfile.ZipFile(dst, 'w', zipfile.ZIP_DEFLATED)
    for name, data in entries:
        ni = zipfile.ZipInfo(name, date_time=(2024, 1, 1, 0, 0, 0))
        ni.compress_type = zipfile.ZIP_DEFLATED
        ni.external_attr = 0o600 << 16
        zout.writestr(ni, data)
    zout.writestr('META-INF/MANIFEST.MF', mf_bytes)
    zout.writestr('META-INF/CERT.SF', sf_bytes)
    zout.writestr('META-INF/CERT.RSA', sig)
    zout.close()
    return mf_bytes, sf_bytes, sections


def parse_sections(mf_raw):
    """Parse a MANIFEST.MF/SF into {name: (digest, raw_section_bytes)}."""
    out = {}
    for m in re.finditer(rb'((?:Name: [^\r\n]*\r\n(?: [^\r\n]*\r\n)?)'
                         rb'(?:SHA-256-Digest: [^\r\n]*\r\n(?: [^\r\n]*\r\n)?)\r\n)',
                         mf_raw, re.S):
        blk = m.group(1)
        # unfold continuation lines
        flat = blk.replace(b'\r\n ', b'')
        name = flat.split(b'\r\n')[0][len(b'Name: '):].decode('utf-8')
        dig = flat.split(b'\r\n')[1][len(b'SHA-256-Digest: '):].decode('utf-8')
        out[name] = (dig, blk)
    return out


def verify(dst):
    """Mimic Android's JarVerifier: every zip entry needs a matching MANIFEST.MF digest."""
    z = zipfile.ZipFile(dst)
    mf_raw = z.read('META-INF/MANIFEST.MF')
    listed = parse_sections(mf_raw)
    problems = []
    for name in z.namelist():
        if is_sig_file(name):
            continue
        if name not in listed:
            problems.append("NO DIGEST FOR: " + name)
            continue
        if b64(hashlib.sha256(z.read(name)).digest()) != listed[name][0]:
            problems.append("DIGEST MISMATCH: " + name)
    sf_raw = z.read('META-INF/CERT.SF')
    sf = parse_sections(sf_raw)
    for name, (dig, _) in sf.items():
        if name not in listed:
            problems.append("SF lists unknown entry: " + name)
            continue
        if b64(hashlib.sha256(listed[name][1]).digest()) != dig:
            problems.append("SF SECTION DIGEST MISMATCH: " + name)
    if b64(hashlib.sha256(mf_raw).digest()) not in sf_raw.decode('utf-8', 'replace'):
        problems.append("SF whole-manifest digest mismatch")
    maxlen = max(len(l) for l in mf_raw.split(b'\r\n'))
    if maxlen > MAX_LINE:
        problems.append("MANIFEST.MF line longer than %d bytes: %d" % (MAX_LINE, maxlen))
    return problems, len(listed), maxlen


def validate_against_reference(src):
    """Prove our MANIFEST.MF section bytes are byte-identical to apksigner's."""
    z = zipfile.ZipFile(src)
    if 'META-INF/MANIFEST.MF' not in z.namelist():
        print("reference has no v1 MANIFEST.MF - skipping cross-validation")
        return
    ref = parse_sections(z.read('META-INF/MANIFEST.MF'))
    entries = []
    for info in z.infolist():
        if is_sig_file(info.filename):
            continue
        entries.append((info.filename, z.read(info.filename)))
    _, sections, _ = build_manifest(entries)
    same = diff = 0
    for name, sec in sections.items():
        if name in ref:
            if ref[name][1] == sec:
                same += 1
            else:
                diff += 1
                if diff <= 3:
                    print("   DIFFERS %r\n     apksigner: %r\n     ours     : %r" % (name, ref[name][1], sec))
    print("cross-validation vs apksigner: %d sections byte-identical, %d differ" % (same, diff))


def main(src, dst, new_min_sdk):
    zin = zipfile.ZipFile(src, 'r')
    manifest = zin.read('AndroidManifest.xml')
    cur, off = AXML(manifest).find_attr('uses-sdk', 'minSdkVersion')
    print("original minSdkVersion = %s (typed-value @%s)" % (cur, off))
    if cur is None:
        sys.exit("minSdkVersion attribute not found")
    if cur <= new_min_sdk:
        sys.exit("already <= %d" % new_min_sdk)
    patched = bytearray(manifest)
    struct.pack_into('<I', patched, off, new_min_sdk)
    assert AXML(bytes(patched)).find_attr('uses-sdk', 'minSdkVersion')[0] == new_min_sdk
    print("patched minSdkVersion -> %d" % new_min_sdk)

    entries = []
    for info in zin.infolist():
        if is_sig_file(info.filename):
            continue
        # hash exactly the bytes that will land in the zip
        data = bytes(patched) if info.filename == 'AndroidManifest.xml' else zin.read(info.filename)
        entries.append((info.filename, data))
    zin.close()

    validate_against_reference(src)
    sign_and_write(entries, dst)
    problems, nlisted, maxlen = verify(dst)
    print("wrote %s (%d bytes); manifest lists %d entries; longest line %d bytes"
          % (dst, os.path.getsize(dst), nlisted, maxlen))
    if problems:
        print("SELF-CHECK FAILED:")
        for p in problems[:20]:
            print("   ", p)
        sys.exit(3)
    print("SELF-CHECK PASSED")


if __name__ == '__main__':
    main(sys.argv[1], sys.argv[2], int(sys.argv[3]))
