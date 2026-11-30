"""Fake Epic Games API + CDN for offline testing of GameCourier's Epic support.

Manifests and chunks are produced with Legendary's own model classes (binary manifests),
plus a hand-built JSON manifest and an encrypted (feature level 24) manifest with encrypted chunks.
Every manifest is re-read with Legendary to make sure the test data is valid.
"""
import base64, hashlib, io, json, os, random, struct, sys, threading, zlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse, parse_qs

sys.path.insert(0, os.path.join(os.path.dirname(__file__), "lgd"))
from legendary.models.manifest import (Manifest, ManifestMeta, CDL, FML, CustomFields, ChunkInfo, FileManifest,
                                       ChunkPart, EncryptedData, EncryptedDataHeader, write_fstring)
from legendary.models.chunk import Chunk
from legendary.models.json_manifest import JSONManifest
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

API_PORT, CDN_PORT = 28090, 28091
OUT = sys.argv[1] if len(sys.argv) > 1 else "/tmp/epic_expected.json"
random.seed(11)
WINDOW = 1024 * 1024
CDN = {}          # path (after /cdnX/) -> bytes
EXPECTED = {}     # app -> {path: sha1}
SECRET_KEY = os.urandom(32)
SECRET_GUID = (0x11111111, 0x22222222, 0x33333333, 0x44444444)
SECRET_HEX = "".join(f"{g:08X}" for g in SECRET_GUID)

def rnd_guid():
    return tuple(random.getrandbits(32) for _ in range(4))

def group_of(guid):
    return (zlib.crc32(struct.pack("<IIII", *guid)) & 0xffffffff) % 100

def text_blob(n, seed):
    r = random.Random(seed)
    words = [bytes(r.choice(b"abcdefghijklmnop") for _ in range(r.randint(2, 9))) for _ in range(300)]
    out = bytearray()
    while len(out) < n:
        out += r.choice(words) + b" "
        if r.random() < 0.03:
            out += os.urandom(r.randint(1, 40))
    return bytes(out[:n])

def pack(files):
    """Pack file contents into 1 MiB windows. Identical files share parts. Returns windows and part lists."""
    windows = [bytearray()]
    parts = {}
    seen = {}
    for name, data in files:
        h = hashlib.sha1(data).hexdigest()
        if h in seen and data:
            parts[name] = seen[h]
            continue
        plist = []
        pos = 0
        while pos < len(data):
            w = windows[-1]
            if len(w) >= WINDOW:
                windows.append(bytearray()); w = windows[-1]
            take = min(WINDOW - len(w), len(data) - pos)
            plist.append((len(windows) - 1, len(w), take))
            w += data[pos:pos + take]
            pos += take
        parts[name] = plist
        seen[h] = plist
    return [bytes(w) for w in windows], parts

def write_chunk_encrypted(c, compressed_payload, secret_guid, key):
    nonce = c.sha_hash[:12]
    ct = AESGCM(key).encrypt(nonce, compressed_payload, None)
    ciphertext, tag = ct[:-16], ct[-16:]
    bio = io.BytesIO()
    bio.write(struct.pack("<I", Chunk.header_magic))
    bio.write(struct.pack("<I", 4))
    bio.write(struct.pack("<I", 98))
    bio.write(struct.pack("<I", len(ciphertext)))
    bio.write(struct.pack("<IIII", *c.guid))
    bio.write(struct.pack("<Q", c.hash))
    bio.write(struct.pack("<B", 0x3))
    bio.write(c.sha_hash)
    bio.write(struct.pack("B", 0x3))
    bio.write(struct.pack("<I", WINDOW))
    bio.write(struct.pack("<IIII", *secret_guid))
    bio.write(tag)
    bio.write(ciphertext)
    return bio.getvalue()

def build_binary(app, files, feature_level=18, encrypted=False, compress_chunks=True):
    windows, parts = pack(files)
    infos = []
    for wi, w in enumerate(windows):
        c = Chunk()
        c.guid = rnd_guid()
        c.data = w  # pads to 1 MiB and computes hashes
        if encrypted:
            payload = zlib.compress(c.data)
            raw = write_chunk_encrypted(c, payload, SECRET_GUID, SECRET_KEY)
        else:
            raw = c.write(compress=compress_chunks or wi % 2 == 0)
        ci = ChunkInfo(manifest_version=feature_level)
        ci.guid = c.guid
        ci.hash = c.hash
        ci.sha_hash = c.sha_hash
        ci.group_num = group_of(c.guid)
        ci.window_size = WINDOW
        ci.file_size = len(raw)
        if feature_level >= 22:
            ci.secret_guid = SECRET_GUID if encrypted else (0, 0, 0, 0)
            ci.window_size_compressed = len(raw)
            ci.encryption_tag = raw[82:98] if encrypted else b"\0" * 16
        CDN[ci.path] = raw
        infos.append(ci)
    m = Manifest()
    m.meta = ManifestMeta()
    m.meta.app_name = app
    m.meta.build_version = "1.0." + app
    m.meta.launch_exe = "" if encrypted else "Game/Bin/Game.exe"
    m.meta.feature_level = feature_level
    m.chunk_data_list = CDL()
    m.chunk_data_list._manifest_version = feature_level
    m.chunk_data_list.elements = infos
    m.file_manifest_list = FML()
    for name, data in files:
        fm = FileManifest()
        fm.filename = "" if encrypted else name
        fm.hash = hashlib.sha1(data).digest()
        fm.chunk_parts = [ChunkPart(guid=infos[wi].guid, offset=off, size=size) for wi, off, size in parts[name]]
        m.file_manifest_list.elements.append(fm)
    m.custom_fields = CustomFields()
    m.custom_fields["BuildLabel"] = "Live"
    if encrypted:
        plain = io.BytesIO()
        write_fstring(plain, "Game/Bin/Secret.exe")
        write_fstring(plain, "-secret")
        plain.write(struct.pack("<I", 0))
        for _ in range(5):
            write_fstring(plain, "")
        for name, _ in files:
            write_fstring(plain, name)
            write_fstring(plain, "")
        data = zlib.compress(plain.getvalue())
        iv = os.urandom(12)
        ct = AESGCM(SECRET_KEY).encrypt(iv, data, None)
        ed = EncryptedData()
        ed.version = 1
        ed.encrypted_header = EncryptedDataHeader()
        ed.encrypted_header.stored_as = 1
        ed.encrypted_header.data_uncompressed = len(plain.getvalue())
        ed.encrypted_header.data_compressed = len(data)
        ed.encrypted_header.iv = iv
        ed.ciphertext = ct[:-16]
        m.encrypted_data = ed
        m.encryption_tag = ct[-16:]
        m.secret_guid = SECRET_GUID
        m.stored_as = 2
        m.header_size = 41 + 32
    blob = m.write(compress=True)
    # sanity: Legendary must read it back
    back = Manifest.read_all(blob)
    if encrypted:
        assert back.decrypt({SECRET_HEX: SECRET_KEY.hex()}), "legendary could not decrypt"
    assert [f.filename for f in back.file_manifest_list.elements] == [n for n, _ in files]
    for ci in back.chunk_data_list.elements:
        ci._manifest_version = back.meta.feature_level
        assert ci.path in CDN, ci.path
    EXPECTED[app] = {n: hashlib.sha1(d).hexdigest() for n, d in files}
    return blob

def blob_num(n, nbytes):
    return "".join(f"{b:03d}" for b in n.to_bytes(nbytes, "little"))

def build_json(app, files, version=13):
    windows, parts = pack(files)
    guids = []
    cfl, chl, csl, dgl = {}, {}, {}, {}
    for w in windows:
        c = Chunk()
        c.guid = rnd_guid()
        c.data = w
        raw = c.write(compress=True)
        gid = "".join(f"{g:08X}" for g in c.guid)
        ci = ChunkInfo(manifest_version=version)
        ci.guid = c.guid; ci.hash = c.hash; ci.group_num = group_of(c.guid)
        CDN[ci.path] = raw
        cfl[gid] = blob_num(len(raw), 8); chl[gid] = blob_num(c.hash, 8); csl[gid] = c.sha_hash.hex(); dgl[gid] = blob_num(ci.group_num, 1)
        guids.append(gid)
    fml = []
    for name, data in files:
        fml.append({"Filename": name, "FileHash": blob_num(int.from_bytes(hashlib.sha1(data).digest(), "little"), 20),
                    "FileChunkParts": [{"Guid": guids[wi], "Offset": blob_num(off, 4), "Size": blob_num(size, 4)} for wi, off, size in parts[name]]})
    j = {"ManifestFileVersion": blob_num(version, 4), "bIsFileData": False, "AppID": blob_num(0, 4), "AppNameString": app,
         "BuildVersionString": "json-1", "LaunchExeString": "Old.exe", "LaunchCommand": "", "PrereqIds": [], "PrereqName": "",
         "PrereqPath": "", "PrereqArgs": "", "FileManifestList": fml, "ChunkHashList": chl, "ChunkShaList": csl,
         "DataGroupList": dgl, "ChunkFilesizeList": cfl, "CustomFields": {}}
    blob = json.dumps(j).encode()
    back = JSONManifest.read_all(blob)
    assert [f.filename for f in back.file_manifest_list.elements] == [n for n, _ in files]
    for ci in back.chunk_data_list.elements:
        assert ci.path in CDN, ci.path
    EXPECTED[app] = {n: hashlib.sha1(d).hexdigest() for n, d in files}
    return blob

big = text_blob(2_500_000, 1) + os.urandom(400_000)
GAMES = {
    "AppAlpha": dict(ns="nsalpha", cat="catalpha", title="Alpha Quest", folder="AlphaQuest",
                     manifest=build_binary("AppAlpha", [("Game/Bin/Game.exe", os.urandom(700_000)), ("Game/Content/big.pak", big),
                                                        ("Game/Content/copy.pak", big[:]), ("Game/empty.txt", b""),
                                                        ("Game/Привет мир.txt", "Привет".encode() * 1000)], compress_chunks=False)),
    "AppBeta": dict(ns="nsbeta", cat="catbeta", title="beta Legacy (JSON)", folder=None,
                    manifest=build_json("AppBeta", [("Bin/Old.exe", os.urandom(300_000)), ("Data/a.dat", text_blob(1_300_000, 2))])),
    "AppGamma": dict(ns="nsgamma", cat="catgamma", title="Gamma Encrypted", folder="Gamma",
                     manifest=build_binary("AppGamma", [("Bin/Secret.exe", os.urandom(200_000)), ("Data/s.dat", text_blob(1_200_000, 3))],
                                           feature_level=24, encrypted=True)),
    "AppDlc": dict(ns="nsalpha", cat="catdlc", title="Alpha DLC", folder=None, dlc=True, manifest=None),
    "UEThing": dict(ns="ue", cat="catue", title="Unreal Asset", folder=None, manifest=None),
}
TOKENS = {"access": "acc-1", "refresh": "ref-1"}
STATE = {"refreshes": 0, "manifest_requests": 0, "cdn1_failures": 0}

class API(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    def log_message(self, *a): pass
    def send_json(self, code, obj):
        b = json.dumps(obj).encode()
        self.send_response(code); self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(b))); self.end_headers(); self.wfile.write(b)
    def authed(self):
        return self.headers.get("Authorization") == "bearer " + TOKENS["access"]
    def do_POST(self):
        u = urlparse(self.path)
        body = self.rfile.read(int(self.headers.get("Content-Length", "0"))).decode()
        form = {k: v[0] for k, v in parse_qs(body).items()}
        if u.path == "/account/api/oauth/token":
            basic = "Basic " + base64.b64encode(b"34a02cf8f4414e29b15921876da36f9a:daafbccc737745039dffe53d94fc76cf").decode()
            if self.headers.get("Authorization") != basic:
                return self.send_json(401, {"errorCode": "errors.com.epicgames.oauth.invalid_client", "errorMessage": "bad client"})
            if form.get("grant_type") == "authorization_code" and form.get("code") == "CODE123" and form.get("token_type") == "eg1":
                pass
            elif form.get("grant_type") == "refresh_token" and form.get("refresh_token") == TOKENS["refresh"]:
                STATE["refreshes"] += 1
                TOKENS["access"] = f"acc-{STATE['refreshes'] + 1}"
            else:
                return self.send_json(400, {"errorCode": "errors.com.epicgames.account.oauth.authorization_code_not_found", "errorMessage": "Sorry the authorization code you supplied was not found."})
            return self.send_json(200, {"access_token": TOKENS["access"], "expires_in": 28800, "token_type": "bearer",
                                        "refresh_token": TOKENS["refresh"], "refresh_expires": 1987200,
                                        "account_id": "acct1", "displayName": "Tester"})
        self.send_json(404, {"errorCode": "not_found"})
    def do_GET(self):
        u = urlparse(self.path)
        q = {k: v[0] for k, v in parse_qs(u.query).items()}
        if not self.authed():
            return self.send_json(401, {"errorCode": "errors.com.epicgames.common.authentication.token_verification_failed", "errorMessage": "bad token"})
        p = u.path.strip("/").split("/")
        if u.path == "/launcher/api/public/assets/Windows" and q.get("label") == "Live":
            return self.send_json(200, [{"appName": a, "labelName": "Live", "buildVersion": "1", "catalogItemId": g["cat"],
                                         "namespace": g["ns"], "assetId": a} for a, g in GAMES.items()])
        if p[:4] == ["catalog", "api", "shared", "namespace"] and p[5:] == ["bulk", "items"]:
            ns, cid = p[4], q["id"]
            for a, g in GAMES.items():
                if g["ns"] == ns and g["cat"] == cid:
                    item = {"id": cid, "title": g["title"], "categories": [{"path": "games"}]}
                    if g.get("folder"):
                        item["customAttributes"] = {"FolderName": {"type": "STRING", "value": g["folder"]}}
                    if a == "AppGamma":
                        item["customAttributes"].update({"CanRunOffline": {"type": "STRING", "value": "false"},
                                                         "OwnershipToken": {"type": "STRING", "value": "True"}})
                    if g.get("dlc"):
                        item["mainGameItem"] = {"id": "catalpha"}
                    return self.send_json(200, {cid: item})
            return self.send_json(200, {})
        if p[:6] == ["launcher", "api", "public", "assets", "v2", "platform"] and p[6] == "Windows":
            ns, cid, app = p[8], p[10], p[12]
            g = GAMES[app]
            assert g["ns"] == ns and g["cat"] == cid and p[13:] == ["label", "Live"]
            STATE["manifest_requests"] += 1
            h = hashlib.sha1(g["manifest"]).hexdigest()
            el = {"appName": app, "labelName": "Live", "buildVersion": "1", "hash": h, "manifests": [
                {"uri": f"http://127.0.0.1:{CDN_PORT}/cdn1/Builds/{app}/{h}.manifest", "queryParams": [{"name": "sig", "value": "abc"}, {"name": "exp", "value": "1"}]},
                {"uri": f"http://127.0.0.1:{CDN_PORT}/cdn2/Builds/{app}/{h}.manifest"}]}
            if app == "AppGamma":
                el["secrets"] = {SECRET_HEX.lower(): SECRET_KEY.hex()}
            return self.send_json(200, {"elements": [el]})
        self.send_json(404, {"errorCode": "not_found", "errorMessage": u.path})

class CDNH(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    count = 0
    def log_message(self, *a): pass
    def send_bytes(self, code, b):
        self.send_response(code); self.send_header("Content-Length", str(len(b))); self.end_headers(); self.wfile.write(b)
    def do_GET(self):
        u = urlparse(self.path)
        parts = u.path.split("/")
        cdn, rest = parts[1], "/".join(parts[2:])
        if "/Chunks" in "/" + rest:
            # cdn1 fails every 4th chunk request to exercise failover
            CDNH.count += 1
            if cdn == "cdn1" and CDNH.count % 4 == 0:
                STATE["cdn1_failures"] += 1
                return self.send_bytes(500, b"oops")
            key = rest[rest.index("Chunks"):]
            if key in CDN:
                return self.send_bytes(200, CDN[key])
        elif rest.startswith("Builds/") and rest.endswith(".manifest"):
            _, app, fname = rest.split("/")
            if cdn == "cdn1" and u.query != "sig=abc&exp=1":
                return self.send_bytes(403, b"no sig")
            return self.send_bytes(200, GAMES[app]["manifest"])
        self.send_bytes(404, b"missing " + rest.encode())

def main():
    with open(OUT, "w") as f:
        json.dump({"expected": EXPECTED, "manifests": {a: hashlib.sha1(g["manifest"]).hexdigest() for a, g in GAMES.items() if g["manifest"]}},
                  f, ensure_ascii=False)
    threading.Thread(target=lambda: ThreadingHTTPServer(("127.0.0.1", CDN_PORT), CDNH).serve_forever(), daemon=True).start()
    print("[fake-epic] ready", flush=True)
    ThreadingHTTPServer(("127.0.0.1", API_PORT), API).serve_forever()

if __name__ == "__main__":
    main()
