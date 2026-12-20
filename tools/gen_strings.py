"""Compiles i18n/strings.txt into S.java (app) and the string table of the Windows installer.

strings.txt:  [key] then lines "en = ...", "ru = ...", "uk = ...", "pl = ..." (Java/C# escapes: \\n, \\", \\\\).
Keys starting with pc_ belong to the Windows installer (patchtool/apply.cs, between the STRINGS markers);
file_bat (the installer's file name) goes to both.
usage: gen_strings.py <strings.txt> <S.java> <apply.cs>
"""
import re, sys

LANGS = ['en', 'ru', 'uk', 'pl']


def parse(path):
    entries, cur = [], None
    for n, line in enumerate(open(path, encoding='utf-8'), 1):
        line = line.rstrip('\n')
        if not line.strip() or line.startswith('#'):
            continue
        m = re.match(r'^\[(\w+)\]$', line)
        if m:
            cur = {'key': m.group(1)}
            entries.append(cur)
            continue
        m = re.match(r'^(en|ru|uk|pl) = (.*)$', line)
        if not m or cur is None:
            raise SystemExit('%s:%d: bad line: %r' % (path, n, line))
        cur[m.group(1)] = m.group(2)
    keys = set()
    for e in entries:
        if e['key'] in keys:
            raise SystemExit('duplicate key ' + e['key'])
        keys.add(e['key'])
        for l in LANGS:
            if l not in e:
                raise SystemExit('%s: missing %s' % (e['key'], l))
            if re.search(r'(?<!\\)"', e[l].replace('\\\\', '')):
                raise SystemExit('%s/%s: unescaped quote' % (e['key'], l))
        spec = lambda s: sorted(re.findall(r'%[0-9.]*[sdf%]|\{\d\}', s))
        for l in LANGS[1:]:
            if spec(e[l]) != spec(e['en']):
                raise SystemExit('%s/%s: format specifiers differ from en' % (e['key'], l))
    # every .bat the app writes has a key file_bat*; a text that names a .bat must use one of those names
    bats = [e for e in entries if e['key'].startswith('file_bat')]
    for e in entries:
        for l in LANGS:
            if not e['key'].startswith('file_bat') and '.bat' in e[l] and not any(b[l] in e[l] for b in bats):
                raise SystemExit('%s/%s names an installer differently from the file_bat* keys' % (e['key'], l))
    return entries


def java(entries, out):
    app = [e for e in entries if not e['key'].startswith('pc_')]
    lines = ['package com.h_ide4pda.gamecourier.core;', '',
             '/** Generated from i18n/strings.txt by tools/gen_strings.py; do not edit. */',
             'public final class S {', '    private S() { }', '']
    for i, e in enumerate(app):
        lines.append('    public static final int %s = %d;' % (e['key'].upper(), i))
    for l in LANGS:
        lines.append('')
        lines.append('    static String[] %s() {' % l)
        lines.append('        return new String[]{')
        for e in app:
            lines.append('            "%s",' % e[l])
        lines.append('        };')
        lines.append('    }')
    lines.append('}')
    open(out, 'w', encoding='utf-8').write('\n'.join(lines) + '\n')


def csharp(entries, path):
    pc = [e for e in entries if e['key'].startswith('pc_') or e['key'] == 'file_bat']
    src = open(path, encoding='utf-8').read()
    block = ['    // @@STRINGS-BEGIN (generated from i18n/strings.txt by tools/gen_strings.py)']
    for i, e in enumerate(pc):
        name = e['key'][3:] if e['key'].startswith('pc_') else e['key']
        block.append('    const int %s = %d;' % (name.upper(), i))
    block.append('    static readonly string[] Langs = { "en", "ru", "uk", "pl" };')
    block.append('    static readonly string[][] Texts = {')
    for l in LANGS:
        block.append('        new string[] {')
        for e in pc:
            block.append('            "%s",' % e[l])
        block.append('        },')
    block.append('    };')
    block.append('    // @@STRINGS-END')
    new = re.sub(r'    // @@STRINGS-BEGIN.*?// @@STRINGS-END', lambda m: '\n'.join(block), src, flags=re.S)
    if new == src and '@@STRINGS-BEGIN' not in src:
        raise SystemExit('apply.cs has no STRINGS markers')
    open(path, 'w', encoding='utf-8').write(new)


if __name__ == '__main__':
    e = parse(sys.argv[1])
    java(e, sys.argv[2])
    csharp(e, sys.argv[3])
    print(len(e), 'strings')
