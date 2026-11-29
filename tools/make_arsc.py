"""Writes a minimal resources.arsc: package 0x7f, one type "mipmap" with one entry "ic_launcher"
(resource id 0x7f010000) in five density configurations, each pointing to res/mipmap-<d>-v4/ic_launcher.png.
The app has no other resources, so this replaces aapt2 for the launcher icon.

usage: make_arsc.py <package_name> <out.arsc>
"""
import struct, sys

DENSITY = [('mdpi', 160), ('hdpi', 240), ('xhdpi', 320), ('xxhdpi', 480), ('xxxhdpi', 640)]
UTF8_FLAG = 0x100


def pad4(b):
    return b + b'\0' * ((4 - len(b) % 4) % 4)


def utf8_len(n):
    return bytes([n]) if n < 0x80 else bytes([0x80 | (n >> 8), n & 0xFF])


def string_pool(strings):
    data = b''
    offsets = []
    for s in strings:
        offsets.append(len(data))
        raw = s.encode('utf-8')
        data += utf8_len(len(s)) + utf8_len(len(raw)) + raw + b'\0'
    data = pad4(data)
    header_size = 28
    strings_start = header_size + 4 * len(strings)
    size = strings_start + len(data)
    head = struct.pack('<HHI', 0x0001, header_size, size)
    head += struct.pack('<IIIII', len(strings), 0, UTF8_FLAG, strings_start, 0)
    return head + b''.join(struct.pack('<I', o) for o in offsets) + data


def config(density):
    c = bytearray(64)
    struct.pack_into('<I', c, 0, 64)        # size
    struct.pack_into('<H', c, 14, density)  # density
    struct.pack_into('<H', c, 24, 4)        # sdkVersion (the -v4 qualifier density folders get)
    return bytes(c)


def type_chunk(type_id, density, value_index):
    header_size = 20 + 64
    entries_start = header_size + 4
    entry = struct.pack('<HHI', 8, 0, 0)                     # ResTable_entry: size, flags, key 0 ("ic_launcher")
    entry += struct.pack('<HBBI', 8, 0, 0x03, value_index)   # Res_value: TYPE_STRING -> global pool index
    size = entries_start + len(entry)
    head = struct.pack('<HHI', 0x0201, header_size, size)
    head += struct.pack('<BBHII', type_id, 0, 0, 1, entries_start)
    return head + config(density) + struct.pack('<I', 0) + entry


def type_spec(type_id):
    head = struct.pack('<HHI', 0x0202, 16, 16 + 4)
    head += struct.pack('<BBHI', type_id, 0, 0, 1)
    return head + struct.pack('<I', 0x0100)  # entry varies by density


def package(name):
    types = string_pool(['mipmap'])
    keys = string_pool(['ic_launcher'])
    body = types + keys + type_spec(1)
    for i, (_, dens) in enumerate(DENSITY):
        body += type_chunk(1, dens, i)
    header_size = 288
    pname = name.encode('utf-16-le')[:254].ljust(256, b'\0')
    head = struct.pack('<HHI', 0x0200, header_size, header_size + len(body))
    head += struct.pack('<I', 0x7f) + pname
    head += struct.pack('<IIIII', header_size, 1, header_size + len(types), 1, 0)
    assert len(head) == header_size
    return head + body


def table(name):
    paths = ['res/mipmap-%s-v4/ic_launcher.png' % d for d, _ in DENSITY]
    body = string_pool(paths) + package(name)
    return struct.pack('<HHII', 0x0002, 12, 12 + len(body), 1) + body


if __name__ == '__main__':
    open(sys.argv[2], 'wb').write(table(sys.argv[1]))
