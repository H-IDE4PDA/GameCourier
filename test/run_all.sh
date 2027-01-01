#!/bin/bash
# Runs all tests. Needs: JDK 11+, python3 with websockets/zstandard/cryptography/protobuf, mono + mcs,
# and the SteamKit2 test files in /home/claude/ref/steamkit/SteamKit2/Tests/Files (ChunkTests, ManifestTests).
set -e
cd "$(dirname "$0")/.."
export LC_ALL=C.UTF-8 LANG=C.UTF-8
python3 tools/gen_strings.py i18n/strings.txt src/com/h_ide4pda/gamecourier/core/S.java patchtool/apply.cs
python3 patchtool/gen_patchtool.py src/com/h_ide4pda/gamecourier/core/PatchTool.java
rm -rf build/test && mkdir -p build/test
javac -nowarn -encoding UTF-8 -d build/test $(find src/com/h_ide4pda/gamecourier/core src/org -name '*.java') test/*.java
(cd fake && python3 fake_steam.py /tmp/fake_expected.json > /tmp/fake_steam.log 2>&1 & echo $! > /tmp/fake_steam.pid)
(cd fake && python3 fake_epic.py /tmp/epic_expected.json > /tmp/fake_epic.log 2>&1 & echo $! > /tmp/fake_epic.pid)
trap 'kill $(cat /tmp/fake_steam.pid /tmp/fake_epic.pid) 2>/dev/null' EXIT
sleep 2
J="java -Dfile.encoding=UTF-8 -Dsun.jnu.encoding=UTF-8 -cp build/test"
$J ChunkTests && $J ManifestTests && $J CodeTest && $J QueueTest && $J ServerPoolTest && $J LibraryTest && $J NewsTest
# updates of large games must plan in a small heap (a phone gives an app 256 MB), and the same way as with full
# manifests: many small files, and Battlefield 6's shape (few huge files, a plan of 300 000 chunks)
rm -rf /tmp/gc-mem /tmp/gc-big
$J -Xmx2g MemoryTest gen /tmp/gc-mem files && $J -Xmx2g MemoryTest same /tmp/gc-mem && $J -Xmx200m MemoryTest run /tmp/gc-mem
$J -Xmx2g MemoryTest gen /tmp/gc-big big && $J -Xmx2g MemoryTest same /tmp/gc-big && $J -Xmx128m MemoryTest run /tmp/gc-big
rm -rf /tmp/gc-it /tmp/gc-epic /tmp/gc-patch
$J IntegrationTest /tmp/fake_expected.json /tmp/gc-it
$J EpicTest /tmp/epic_expected.json /tmp/gc-epic patchtool/apply.cs
$J PatchTest /tmp/fake_expected.json /tmp/gc-patch patchtool/apply.cs
