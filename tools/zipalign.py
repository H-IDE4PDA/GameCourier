"""Rewrites a zip so that every stored (uncompressed) entry's data starts on a 4-byte boundary,
as Android requires for resources.arsc when targetSdk >= 30. Same effect as `zipalign 4` for
an unsigned APK; apksigner keeps the alignment when it signs afterwards.

usage: zipalign.py <in.zip> <out.zip>      zipalign.py --check <file.zip>
"""
import struct, sys, zipfile


def align(src, dst):
    with zipfile.ZipFile(src) as zin, zipfile.ZipFile(dst, 'w') as zout:
        for info in zin.infolist():
            data = zin.read(info)
            out = zipfile.ZipInfo(info.filename, date_time=info.date_time)
            out.compress_type = info.compress_type
            out.external_attr = info.external_attr
            out.extra = b''
            if info.compress_type == zipfile.ZIP_STORED:
                start = zout.fp.tell() + 30 + len(info.filename.encode('utf-8'))
                out.extra = b'\0' * ((4 - start % 4) % 4)
            zout.writestr(out, data)


def check(path):
    ok = True
    raw = open(path, 'rb').read()
    with zipfile.ZipFile(path) as z:
        for info in z.infolist():
            if info.compress_type != zipfile.ZIP_STORED:
                continue
            o = info.header_offset
            n, e = struct.unpack_from('<HH', raw, o + 26)
            data = o + 30 + n + e
            if data % 4:
                ok = False
                print('NOT aligned:', info.filename, data)
    print('aligned' if ok else 'misaligned')
    return ok


if __name__ == '__main__':
    if sys.argv[1] == '--check':
        sys.exit(0 if check(sys.argv[2]) else 1)
    align(sys.argv[1], sys.argv[2])
