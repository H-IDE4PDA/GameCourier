"""Compiles apk/AndroidManifest.xml to binary XML with pyaxml.

Numeric attributes are written as numbers in the XML on purpose (pyaxml would store enum names as strings),
and resource references as @7F010000 (pyaxml turns that form into a TYPE_REFERENCE).
usage: make_manifest.py <AndroidManifest.xml> <out.bin>
"""
import sys
import pyaxml

a = pyaxml.AXML()
a.from_xml(open(sys.argv[1], encoding='utf-8').read())
a.compute()
open(sys.argv[2], 'wb').write(a.pack())
