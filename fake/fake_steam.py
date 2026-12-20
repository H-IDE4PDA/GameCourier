"""Fake Steam CM (WebSocket) + CDN (HTTP) for offline end-to-end testing of GameCourier.

Messages are built with the official Steam .proto definitions (compiled with protoc),
so field numbers and wire types are checked independently of the Java code.
"""
import asyncio, gzip, hashlib, io, json, lzma, os, random, struct, sys, threading, time, zipfile, zlib, base64
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

sys.path.insert(0, os.path.join(os.path.dirname(__file__), "pb"))
import steammessages_base_pb2 as base_pb
import steammessages_clientserver_login_pb2 as login_pb
import steammessages_clientserver_pb2 as cs_pb
import steammessages_clientserver_2_pb2 as cs2_pb
import steammessages_clientserver_appinfo_pb2 as appinfo_pb
import content_manifest_pb2 as cm_pb
from steammessages_auth import steamclient_pb2 as auth_pb
from steammessages_contentsystem import steamclient_pb2 as cdir_pb
import zstandard
from cryptography.hazmat.primitives.asymmetric import rsa, padding
from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes
import websockets
from websockets.asyncio.server import serve

CM_PORT, CDN_PORT = 27999, 28080
OUT = sys.argv[1] if len(sys.argv) > 1 else "/tmp/fake_expected.json"
random.seed(42)
LOG = []

def log(*a):
    s = " ".join(str(x) for x in a)
    LOG.append(s)
    print("[fake]", s, flush=True)

# ------------------------------------------------------------------ content
APP = 1000
STEAMID = 76561198000000001
REFRESH = "refresh.token.value"
ACCOUNT = "tester"
PASSWORD = "secret pässword"
CHUNK = 256 * 1024
KEYS = {d: os.urandom(32) for d in (1000, 1001, 1002, 1003, 1004, 1005, 1006, 1007, 1008)}

def aes_encrypt(key, payload):
    iv = os.urandom(16)
    enc_iv = Cipher(algorithms.AES(key), modes.ECB()).encryptor().update(iv)
    pad = 16 - len(payload) % 16
    payload = payload + bytes([pad]) * pad
    e = Cipher(algorithms.AES(key), modes.CBC(iv)).encryptor()
    return enc_iv + e.update(payload) + e.finalize()

def compress(data, mode):
    crc = zlib.crc32(data) & 0xFFFFFFFF
    if mode == "zstd":
        comp = zstandard.ZstdCompressor(level=3).compress(data)
        return b"VSZa" + struct.pack("<I", crc) + comp + struct.pack("<I", crc) + struct.pack("<i", len(data)) + b"\0\0\0\0" + b"zsv"
    if mode == "lzma":
        lc, lp, pb, dict_size = 3, 0, 2, 1 << 20
        raw = lzma.compress(data, format=lzma.FORMAT_RAW, filters=[{"id": lzma.FILTER_LZMA1, "dict_size": dict_size, "lc": lc, "lp": lp, "pb": pb}])
        props = bytes([(pb * 5 + lp) * 9 + lc]) + struct.pack("<I", dict_size)
        return b"VZa" + struct.pack("<I", crc) + props + raw + struct.pack("<I", crc) + struct.pack("<i", len(data)) + b"zv"
    bio = io.BytesIO()
    with zipfile.ZipFile(bio, "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr("z", data)
    return bio.getvalue()

CHUNKS = {}  # (depot, shahex) -> encrypted bytes
EXPECTED = {}  # relative path -> sha1 hex of content (for selected depots)

def text_blob(n, seed):
    r = random.Random(seed)
    words = [bytes(r.choice(b"abcdefghij") for _ in range(r.randint(2, 8))) for _ in range(200)]
    out = bytearray()
    while len(out) < n:
        out += r.choice(words) + b" "
        if r.random() < 0.05:
            out += os.urandom(r.randint(1, 50))
    return bytes(out[:n])

def build_depot(depot, files, gid, modes_cycle):
    """files: list of (path, bytes or None for directory, flags)."""
    key = KEYS[depot]
    mappings = []
    total_orig = total_comp = 0
    seen = set()
    mi = 0
    for path, data, flags in files:
        enc_name = base64.b64encode(aes_encrypt(key, path.replace("/", "\\").encode("utf-8") + b"\0")).decode()
        fm = cm_pb.ContentManifestPayload.FileMapping(filename=enc_name, flags=flags,
                                                       sha_filename=hashlib.sha1(path.replace("/", "\\").lower().encode()).digest())
        if data is None:
            fm.size = 0
            mappings.append(fm)
            continue
        fm.size = len(data)
        fm.sha_content = hashlib.sha1(data).digest()
        for off in range(0, len(data), CHUNK):
            part = data[off:off + CHUNK]
            sha = hashlib.sha1(part).digest()
            shahex = sha.hex()
            if (depot, shahex) not in CHUNKS:
                mode = modes_cycle[mi % len(modes_cycle)]; mi += 1
                CHUNKS[(depot, shahex)] = aes_encrypt(key, compress(part, mode))
            enc = CHUNKS[(depot, shahex)]
            fm.chunks.add(sha=sha, crc=zlib.adler32(part, 0) & 0xFFFFFFFF, offset=off,
                          cb_original=len(part), cb_compressed=len(enc))
            if shahex not in seen:
                seen.add(shahex)
                total_comp += len(enc)
            total_orig += len(part)
        mappings.append(fm)
    payload = cm_pb.ContentManifestPayload(mappings=mappings).SerializeToString()
    meta = cm_pb.ContentManifestMetadata(depot_id=depot, gid_manifest=gid, creation_time=1700000000,
                                          filenames_encrypted=True, cb_disk_original=total_orig,
                                          cb_disk_compressed=total_comp, unique_chunks=len(seen),
                                          crc_encrypted=123, crc_clear=456).SerializeToString()
    sig = cm_pb.ContentManifestSignature(signature=b"x" * 131).SerializeToString()
    blob = (struct.pack("<Ii", 0x71F617D0, len(payload)) + payload +
            struct.pack("<Ii", 0x1F4812BE, len(meta)) + meta +
            struct.pack("<Ii", 0x1B81B817, len(sig)) + sig + struct.pack("<I", 0x32C415AB))
    bio = io.BytesIO()
    with zipfile.ZipFile(bio, "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr("z", blob)
    return bio.getvalue(), total_orig

big = text_blob(900_000, 1) + os.urandom(300_000)
exe = os.urandom(CHUNK) + text_blob(700_000, 2)
dup = big[:CHUNK]  # identical to the first chunk of big.dat -> shared chunk
static = text_blob(300_000, 9)
DEPOT_FILES = {
    1001: [("bin/game.exe", exe, 32), ("data/big.dat", big, 0), ("data/dup.dat", dup, 0),
           ("empty.txt", b"", 0), ("saves", None, 64), ("data/static.dat", static, 0),
           ("cfg/user.cfg", b"volume 5\n", 1), ("readonly.dat", b"old read-only " * 100, 8),
           ("data/gone.dat", text_blob(20_000, 11), 0)],
    1002: [("loc/english.txt", text_blob(50_000, 3), 0)],
    1003: [("loc/русский.txt", "Привет, мир! ".encode() * 3000, 0)],
    1004: [("linux/only.so", b"linux", 0)],
    1005: [("dlc/pack1.dat", text_blob(400_000, 5), 0)],
    1006: [("dlc/pack2.dat", b"not owned", 0)],
    1007: [("redist/vcredist.exe", b"redist", 0)],
}
# Version 2 (build 778): what an update changes.
exe2 = os.urandom(CHUNK) + exe[CHUNK:]                                  # first chunk new, the rest reused
big2 = big[:2 * CHUNK] + os.urandom(CHUNK) + big[3 * CHUNK:] + os.urandom(100_000)   # one chunk replaced, data appended
DEPOT_FILES_V2 = {
    1001: [("bin/game.exe", exe2, 32), ("data/big.dat", big2, 0),
           ("empty.txt", b"", 0), ("saves", None, 64), ("newdir", None, 64), ("data/static.dat", static, 0),
           ("cfg/user.cfg", b"volume 5\n", 1), ("readonly.dat", b"new read-only " * 120, 8),
           ("data/moved.dat", big[CHUNK:2 * CHUNK], 0),       # a chunk of the old big.dat in a new file
           ("data/renamed.dat", dup, 0),                       # content of dup.dat, which is deleted
           ("newdir/fresh.bin", os.urandom(70_000), 0)],
    1002: DEPOT_FILES[1002],
    1003: DEPOT_FILES[1003],                                    # unchanged depot
    1004: DEPOT_FILES[1004],
    1005: [("dlc/pack1.dat", text_blob(450_000, 55), 0)],
    1006: DEPOT_FILES[1006],
    1007: DEPOT_FILES[1007],
    1008: [("extra/new.txt", "новый депо ".encode() * 500, 0)],   # depot that appears in build 778
}
GIDS = {d: 5000000000000000000 + d for d in DEPOT_FILES}
GIDS_V2 = {d: (GIDS[d] if DEPOT_FILES_V2[d] is DEPOT_FILES.get(d) else 6000000000000000000 + d) for d in DEPOT_FILES_V2}
MANIFESTS = {}   # (depot, gid) -> zip
SIZES = {}
SIZES_V2 = {}
cycles = {1001: ["zstd", "lzma", "zip"], 1002: ["lzma"], 1003: ["zip"], 1004: ["zstd"], 1005: ["zstd"], 1006: ["zstd"], 1007: ["zstd"], 1008: ["lzma"]}
for d, files in DEPOT_FILES.items():
    MANIFESTS[(d, GIDS[d])], SIZES[d] = build_depot(d, files, GIDS[d], cycles[d])
for d, files in DEPOT_FILES_V2.items():
    if (d, GIDS_V2[d]) not in MANIFESTS:
        MANIFESTS[(d, GIDS_V2[d])], SIZES_V2[d] = build_depot(d, files, GIDS_V2[d], cycles[d])
    else:
        SIZES_V2[d] = SIZES[d]
# Workshop: the game has no workshopdepot, so its items are manifests of depot 1000 (the app's own id).
WS_FILES = {
    9001: [("maps", None, 64), ("maps/test_map.vpk", text_blob(600_000, 21) + os.urandom(50_000), 0), ("readme.txt", "карта ".encode() * 300, 0)],
    9002: [("skin.vpk", text_blob(300_000, 22), 0)],
}
WS_LEGACY = text_blob(5000, 23)
WS_GIDS = {i: 7000000000000000000 + i for i in WS_FILES}
WS_SIZES = {}
for i, files in WS_FILES.items():
    MANIFESTS[(1000, WS_GIDS[i])], WS_SIZES[i] = build_depot(1000, files, WS_GIDS[i], ["zstd", "lzma"])
WS_ITEMS = {
    9001: {"result": 1, "app": APP, "title": "Test Map", "gid": WS_GIDS[9001], "size": WS_SIZES[9001], "time": 1700001000},
    9002: {"result": 1, "app": APP, "title": "Skin Pack\tv2", "gid": WS_GIDS[9002], "size": WS_SIZES[9002], "time": 1700002000},
    # an old item kept as one web file: hcontent_file is the file's handle, file_url its address
    9003: {"result": 1, "app": APP, "title": "Old Single File", "gid": 575691590883977885, "size": len(WS_LEGACY), "time": 1600000000,
           "url": f"http://127.0.0.1:{CDN_PORT}/ugc/575691590883977885/ABCDEF0123/"},
    9004: {"result": 1, "app": 2000, "title": "Item of another game", "gid": 7000000000000009004, "size": 10, "time": 1700000000},
}
WS_SUBSCRIBED = [9001, 9002, 9003]
WS_EXPECTED = {str(i): {p: hashlib.sha1(d).hexdigest() for p, d, f in files if d is not None} for i, files in WS_FILES.items()}
WS_EXPECTED["9003"] = {"575691590883977885_legacy.bin": hashlib.sha1(WS_LEGACY).hexdigest()}

def pb_varint(v):
    out = b""
    while True:
        b = v & 0x7F
        v >>= 7
        if v:
            out += bytes([b | 0x80])
        else:
            return out + bytes([b])

def pb_uint(f, v): return pb_varint(f << 3) + pb_varint(v)
def pb_fixed64(f, v): return pb_varint((f << 3) | 1) + struct.pack("<Q", v)
def pb_bytes(f, b): return pb_varint((f << 3) | 2) + pb_varint(len(b)) + b
def pb_str(f, s): return pb_bytes(f, s.encode("utf-8"))

def pb_parse(b):
    out, p = {}, 0
    while p < len(b):
        key, shift = 0, 0
        while True:
            c = b[p]; p += 1
            key |= (c & 0x7F) << shift; shift += 7
            if not c & 0x80: break
        f, w = key >> 3, key & 7
        if w == 0:
            v, shift = 0, 0
            while True:
                c = b[p]; p += 1
                v |= (c & 0x7F) << shift; shift += 7
                if not c & 0x80: break
        elif w == 1:
            v = struct.unpack_from("<Q", b, p)[0]; p += 8
        elif w == 2:
            n, shift = 0, 0
            while True:
                c = b[p]; p += 1
                n |= (c & 0x7F) << shift; shift += 7
                if not c & 0x80: break
            v = b[p:p + n]; p += n
        elif w == 5:
            v = struct.unpack_from("<I", b, p)[0]; p += 4
        else:
            raise ValueError("wire type %d" % w)
        out.setdefault(f, []).append(v)
    return out

def ws_details(i):
    it = WS_ITEMS.get(i)
    if it is None:
        return pb_uint(1, 9) + pb_uint(2, i)
    m = pb_uint(1, it["result"]) + pb_uint(2, i) + pb_fixed64(3, STEAMID) + pb_uint(5, it["app"]) + pb_uint(8, it["size"])
    if it.get("url"):
        m += pb_str(10, it["url"])
    if it["gid"]:
        m += pb_fixed64(14, it["gid"])
    return m + pb_str(16, it["title"]) + pb_uint(20, it["time"])

SELECTED = (1001, 1003, 1005)  # russian + owned DLC
for d in SELECTED:
    for path, data, flags in DEPOT_FILES[d]:
        if data is not None:
            EXPECTED[path] = hashlib.sha1(data).hexdigest()
EXPECTED_V2 = {}
for d in (1001, 1003, 1005, 1008):
    for path, data, flags in DEPOT_FILES_V2[d]:
        if data is not None:
            EXPECTED_V2[path] = hashlib.sha1(data).hexdigest()
DELETED_V2 = sorted(set(EXPECTED) - set(EXPECTED_V2))
VERSION = {"current": 1}

def cur_gid(d):
    return (GIDS_V2 if VERSION["current"] == 2 else GIDS).get(d)

def cur_size(d):
    return (SIZES_V2 if VERSION["current"] == 2 else SIZES).get(d)

def vdf(name, obj, ind=0):
    t = "\t" * ind
    s = f'{t}"{name}"\n{t}{{\n'
    for k, v in obj.items():
        if isinstance(v, dict):
            s += vdf(k, v, ind + 1)
        else:
            s += f'{t}\t"{k}"\t\t"{v}"\n'
    return s + f"{t}}}\n"

def depot_entry(d, cfg, extra=None):
    e = {"name": f"Depot {d}", "config": cfg,
         "manifests": {"public": {"gid": str(cur_gid(d)), "size": str(cur_size(d)), "download": str(cur_size(d) // 2)}}}
    if extra:
        e.update(extra)
    return e

def appinfo():
  depots = {
        "1001": depot_entry(1001, {"oslist": "windows", "osarch": "64"}),
        "1002": depot_entry(1002, {"oslist": "windows", "language": "english"}),
        "1003": depot_entry(1003, {"oslist": "windows", "language": "russian"}),
        "1004": depot_entry(1004, {"oslist": "linux"}),
        "1005": depot_entry(1005, {"oslist": "windows"}, {"dlcappid": "1100"}),
        "1006": depot_entry(1006, {"oslist": "windows"}, {"dlcappid": "1200"}),
        "1007": {"name": "redist", "depotfromapp": "228980", "sharedinstall": "1", "config": {"oslist": "windows"}},
  }
  if VERSION["current"] == 2:
      depots["1008"] = depot_entry(1008, {"oslist": "windows"})
  depots["branches"] = {"public": {"buildid": "778" if VERSION["current"] == 2 else "777", "timeupdated": "1700000000"}}
  return {
    "appid": str(APP),
    "common": {"name": "Test Game ™", "type": "Game", "oslist": "windows", "workshop_visible": "1",
               "supported_languages": {"english": {"supported": "true", "full_audio": "true"},
                                       "russian": {"supported": "true", "subtitles": "true"},
                                       "german": {"supported": "true"}}},
    "config": {"installdir": "Test Game Dir"},
    "depots": depots,
  }

OTHER_APPS = {
    1100: {"appid": "1100", "common": {"name": "Test DLC", "type": "DLC"}, "extended": {"dlcforappid": "1000", "optionaldlc": "1"}},
    1200: {"appid": "1200", "common": {"name": "Other DLC", "type": "DLC"}},
    2000: {"appid": "2000", "common": {"name": "Another Game", "type": "game"}},
    3000: {"appid": "3000", "common": {"name": "Soundtrack", "type": "Music"}},
}

def bkv(name, obj):
    out = b"\x00" + name.encode() + b"\x00"
    for k, v in obj.items():
        if isinstance(v, dict):
            out += bkv(k, v)
        elif isinstance(v, int):
            out += b"\x02" + k.encode() + b"\x00" + struct.pack("<i", v)
        else:
            out += b"\x01" + k.encode() + b"\x00" + str(v).encode() + b"\x00"
    return out + b"\x08"

PACKAGES = {
    500: {"packageid": 500, "billingtype": 1, "appids": {"0": 1000, "1": 1100, "2": 3000}, "depotids": {"0": 1001, "1": 1002, "2": 1003, "3": 1004, "4": 1005, "5": 1008}},
    600: {"packageid": 600, "appids": {"0": 2000}, "depotids": {"0": 2001}},
}

def package_buffer(pid):
    return struct.pack("<I", 1) + bkv(str(pid), PACKAGES[pid]) + b"\x08"

# ---------------------------------------------------------------- CM server
RSA_KEY = rsa.generate_private_key(public_exponent=65537, key_size=2048)
AUTH = {"code_ok": False, "polls": 0}
STATE = {"logon_ok": False, "license_list_sent": False, "heartbeats": 0}
CDN_TOKEN_DEPOT = 1003
CDN_STATE = {"token_requests": 0, "errors_injected": 0, "chunk_requests": 0}

def frame(emsg, body: bytes, **hdr):
    h = base_pb.CMsgProtoBufHeader(**hdr).SerializeToString()
    return struct.pack("<II", emsg | 0x80000000, len(h)) + h + body

def multi(msgs):
    inner = b"".join(struct.pack("<I", len(m)) + m for m in msgs)
    body = base_pb.CMsgMulti(size_unzipped=len(inner), message_body=gzip.compress(inner)).SerializeToString()
    return frame(1, body)

def service_reply(job, body, eresult=1):
    return frame(147, body, jobid_target=job, eresult=eresult)

async def handle(ws):
    path = ws.request.path
    log("CM connection", path)
    assert path == "/cmsocket/", path
    async for raw in ws:
        emsg_raw, hlen = struct.unpack_from("<II", raw)
        assert emsg_raw & 0x80000000, "client sent non-protobuf message"
        emsg = emsg_raw & 0x7FFFFFFF
        hdr = base_pb.CMsgProtoBufHeader.FromString(raw[8:8 + hlen])
        body = raw[8 + hlen:]
        job = hdr.jobid_source
        if emsg == 9805:
            m = login_pb.CMsgClientHello.FromString(body)
            log("Hello protocol", m.protocol_version)
        elif emsg in (9804, 151):
            name = hdr.target_job_name
            log("service", name, "authed" if emsg == 151 else "nonauthed", "steamid", hdr.steamid, "session", hdr.client_sessionid)
            if name == "Authentication.GetPasswordRSAPublicKey#1":
                req = auth_pb.CAuthentication_GetPasswordRSAPublicKey_Request.FromString(body)
                assert req.account_name == ACCOUNT
                pn = RSA_KEY.public_key().public_numbers()
                r = auth_pb.CAuthentication_GetPasswordRSAPublicKey_Response(publickey_mod=format(pn.n, "X"), publickey_exp=format(pn.e, "X"), timestamp=987654321)
                await ws.send(service_reply(job, r.SerializeToString()))
            elif name == "Authentication.BeginAuthSessionViaCredentials#1":
                req = auth_pb.CAuthentication_BeginAuthSessionViaCredentials_Request.FromString(body)
                pw = RSA_KEY.decrypt(base64.b64decode(req.encrypted_password), padding.PKCS1v15()).decode("utf-8")
                log("begin auth: account", req.account_name, "pw ok", pw == PASSWORD, "ts", req.encryption_timestamp,
                    "persistence", req.persistence, "website", req.website_id, "device", req.device_details.device_friendly_name,
                    "platform", req.device_details.platform_type, "os", req.device_details.os_type)
                if pw != PASSWORD or req.encryption_timestamp != 987654321:
                    await ws.send(service_reply(job, b"", eresult=5))
                    continue
                r = auth_pb.CAuthentication_BeginAuthSessionViaCredentials_Response(client_id=111, request_id=b"req-id", interval=0.5, steamid=STEAMID)
                r.allowed_confirmations.add(confirmation_type=4)
                r.allowed_confirmations.add(confirmation_type=3)
                await ws.send(service_reply(job, r.SerializeToString()))
            elif name == "Authentication.UpdateAuthSessionWithSteamGuardCode#1":
                req = auth_pb.CAuthentication_UpdateAuthSessionWithSteamGuardCode_Request.FromString(body)
                log("guard code", req.code, "type", req.code_type, "client", req.client_id, "steamid", req.steamid)
                if req.code == "ABCDE" and req.client_id == 111 and req.steamid == STEAMID and req.code_type == 3:
                    AUTH["code_ok"] = True
                    await ws.send(service_reply(job, b""))
                else:
                    await ws.send(service_reply(job, b"", eresult=88))
            elif name == "Authentication.PollAuthSessionStatus#1":
                req = auth_pb.CAuthentication_PollAuthSessionStatus_Request.FromString(body)
                AUTH["polls"] += 1
                assert req.client_id == 111 and req.request_id == b"req-id"
                if AUTH["code_ok"]:
                    r = auth_pb.CAuthentication_PollAuthSessionStatus_Response(refresh_token=REFRESH, access_token="acc", account_name=ACCOUNT, new_guard_data="guard-data")
                else:
                    r = auth_pb.CAuthentication_PollAuthSessionStatus_Response()
                await ws.send(service_reply(job, r.SerializeToString()))
            elif name == "ContentServerDirectory.GetServersForSteamPipe#1":
                req = cdir_pb.CContentServerDirectory_GetServersForSteamPipe_Request.FromString(body)
                log("servers for cell", req.cell_id, "max", req.max_servers)
                r = cdir_pb.CContentServerDirectory_GetServersForSteamPipe_Response()
                r.servers.add(type="CDN", source_id=1, cell_id=5, load=10, weighted_load=10.5, num_entries_in_client_list=2,
                              host="127.0.0.1", vhost=f"127.0.0.1:{CDN_PORT}", https_support="none")
                r.servers.add(type="SteamCache", source_id=2, cell_id=5, load=50, num_entries_in_client_list=1,
                              host="localhost", vhost=f"localhost:{CDN_PORT}", https_support="none", allowed_app_ids=[1000])
                r.servers.add(type="CDN", host="other.example", vhost="other.example", https_support="none", allowed_app_ids=[42])
                r.servers.add(type="OpenCache", host="proxy.example", vhost="proxy.example", use_as_proxy=True)
                await ws.send(service_reply(job, r.SerializeToString()))
            elif name == "ContentServerDirectory.GetManifestRequestCode#1":
                req = cdir_pb.CContentServerDirectory_GetManifestRequestCode_Request.FromString(body)
                log("manifest code", req.app_id, req.depot_id, req.manifest_id, repr(req.app_branch))
                assert (req.depot_id, req.manifest_id) in MANIFESTS, (req.depot_id, req.manifest_id)
                # no code for Workshop manifests: the client must then ask the content server without one
                r = cdir_pb.CContentServerDirectory_GetManifestRequestCode_Response(manifest_request_code=0 if req.depot_id == APP else 9000 + req.depot_id)
                await ws.send(service_reply(job, r.SerializeToString()))
            elif name == "ContentServerDirectory.GetCDNAuthToken#1":
                req = cdir_pb.CContentServerDirectory_GetCDNAuthToken_Request.FromString(body)
                CDN_STATE["token_requests"] += 1
                log("cdn token", req.depot_id, req.host_name, req.app_id)
                r = cdir_pb.CContentServerDirectory_GetCDNAuthToken_Response(token="?token=abc123", expiration_time=int(time.time()) + 3600)
                await ws.send(service_reply(job, r.SerializeToString()))
            elif name == "PublishedFile.GetDetails#1":
                ids = pb_parse(body).get(1, [])
                log("workshop details", ids)
                await ws.send(service_reply(job, b"".join(pb_bytes(1, ws_details(i)) for i in ids)))
            elif name == "PublishedFile.GetUserFiles#1":
                q = pb_parse(body)
                steamid, appid, page, kind = q[1][0], q[2][0], q.get(4, [1])[0], q[6][0].decode()
                log("workshop user files", steamid, appid, page, kind, "per page", q.get(5))
                assert steamid == STEAMID and kind == "mysubscriptions", (steamid, kind)
                subs = WS_SUBSCRIBED if appid == APP else []
                shown = subs[(page - 1) * 2:page * 2]     # two per page, whatever was asked: the client must follow the pages
                r = pb_uint(1, len(subs)) + b"".join(pb_bytes(3, ws_details(i)) for i in shown)
                await ws.send(service_reply(job, r))
            else:
                log("UNKNOWN SERVICE", name)
                await ws.send(service_reply(job, b"", eresult=2))
        elif emsg == 5514:
            m = login_pb.CMsgClientLogon.FromString(body)
            log("logon: account", m.account_name, "token ok", m.access_token == REFRESH, "proto", m.protocol_version,
                "os", m.client_os_type, "hdr steamid", hex(hdr.steamid), "machine_id", len(m.machine_id), "remember", m.should_remember_password)
            ok = m.access_token == REFRESH and m.account_name == ACCOUNT and hdr.steamid == 0x0110000100000000
            if m.machine_id:
                assert m.machine_id.startswith(b"\x00MessageObject\x00") and m.machine_id.endswith(b"\x08\x08"), m.machine_id
            r = login_pb.CMsgClientLogonResponse(eresult=1 if ok else 5, heartbeat_seconds=9, cell_id=5)
            await ws.send(frame(751, r.SerializeToString(), steamid=STEAMID, client_sessionid=4242))
            if ok:
                STATE["logon_ok"] = True
                ll = cs_pb.CMsgClientLicenseList(eresult=1)
                ll.licenses.add(package_id=500, access_token=55)
                ll.licenses.add(package_id=600)
                # deliver inside a gzip Multi, together with an unrelated message
                other = frame(5501, b"")
                await ws.send(multi([other, frame(780, ll.SerializeToString())]))
                STATE["license_list_sent"] = True
        elif emsg == 703:
            STATE["heartbeats"] += 1
        elif emsg == 8905:
            req = appinfo_pb.CMsgClientPICSAccessTokenRequest.FromString(body)
            assert hdr.steamid == STEAMID and hdr.client_sessionid == 4242, (hdr.steamid, hdr.client_sessionid)
            r = appinfo_pb.CMsgClientPICSAccessTokenResponse()
            for a in req.appids:
                if a == 1000:
                    r.app_access_tokens.add(appid=a, access_token=999)
                else:
                    r.app_denied_tokens.append(a)
            await ws.send(frame(8906, r.SerializeToString(), jobid_target=job))
        elif emsg == 8903:
            req = appinfo_pb.CMsgClientPICSProductInfoRequest.FromString(body)
            log("PICS request: packages", [(p.packageid, p.access_token) for p in req.packages], "apps", [(a.appid, a.access_token) for a in req.apps])
            parts = []
            r1 = appinfo_pb.CMsgClientPICSProductInfoResponse(response_pending=True)
            r2 = appinfo_pb.CMsgClientPICSProductInfoResponse(response_pending=False)
            for i, p in enumerate(req.packages):
                tgt = r1 if i % 2 == 0 else r2
                if p.packageid in PACKAGES:
                    if p.packageid == 500:
                        assert p.access_token == 55
                    tgt.packages.add(packageid=p.packageid, change_number=1, buffer=package_buffer(p.packageid))
                else:
                    tgt.unknown_packageids.append(p.packageid)
            for i, a in enumerate(req.apps):
                tgt = r1 if i % 2 == 0 else r2
                if a.appid == APP:
                    assert a.access_token == 999, a.access_token
                    tgt.apps.add(appid=APP, change_number=2, buffer=vdf("appinfo", appinfo()).encode("utf-8") + b"\0")
                elif a.appid in OTHER_APPS:
                    tgt.apps.add(appid=a.appid, change_number=2, buffer=vdf("appinfo", OTHER_APPS[a.appid]).encode("utf-8") + b"\0")
                else:
                    tgt.unknown_appids.append(a.appid)
            await ws.send(frame(8904, r1.SerializeToString(), jobid_target=job))
            await asyncio.sleep(0.05)
            await ws.send(frame(8904, r2.SerializeToString(), jobid_target=job))
        elif emsg == 5438:
            req = cs2_pb.CMsgClientGetDepotDecryptionKey.FromString(body)
            owned = req.depot_id in (1000, 1001, 1002, 1003, 1004, 1005, 1008)
            log("depot key", req.depot_id, req.app_id, "owned" if owned else "DENIED")
            r = cs2_pb.CMsgClientGetDepotDecryptionKeyResponse(eresult=1 if owned else 15, depot_id=req.depot_id,
                                                               depot_encryption_key=KEYS[req.depot_id] if owned else b"")
            await ws.send(frame(5439, r.SerializeToString(), jobid_target=job))
        elif emsg == 706:
            log("logoff")
        else:
            log("unhandled emsg", emsg)

# ---------------------------------------------------------------- CDN server
class CDN(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    def log_message(self, *a):
        pass
    def send_bytes(self, code, data):
        self.send_response(code)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)
    def do_GET(self):
        path, _, query = self.path.partition("?")
        parts = path.strip("/").split("/")
        try:
            if parts[0] == "control" and parts[1] == "delay":
                VERSION["delay"] = int(parts[2]) / 1000.0
                return self.send_bytes(200, b"ok")
            if parts[0] == "control" and parts[1] == "version":
                VERSION["current"] = int(parts[2])
                log("switched to version", VERSION["current"])
                return self.send_bytes(200, b"ok")
            if parts[0] == "depot" and parts[2] == "manifest":
                depot, gid, ver = int(parts[1]), int(parts[3]), parts[4]
                code = int(parts[5]) if len(parts) > 5 else 0
                assert ver == "5" and (depot, gid) in MANIFESTS and code == (0 if depot == APP else 9000 + depot), parts
                return self.send_bytes(200, MANIFESTS[(depot, gid)])
            if parts[0] == "ugc" and parts[1] == "575691590883977885":
                CDN_STATE["ugc_requests"] = CDN_STATE.get("ugc_requests", 0) + 1
                if CDN_STATE["ugc_requests"] == 1:
                    return self.send_bytes(503, b"busy")       # the first try fails: the client must try again
                return self.send_bytes(200, WS_LEGACY)
            if parts[0] == "depot" and parts[2] == "chunk":
                depot, sha = int(parts[1]), parts[3]
                if VERSION.get("delay"):
                    time.sleep(VERSION["delay"])
                CDN_STATE["chunk_requests"] += 1
                if depot == CDN_TOKEN_DEPOT and query != "token=abc123":
                    return self.send_bytes(403, b"forbidden")
                if CDN_STATE["chunk_requests"] % 7 == 3:
                    CDN_STATE["errors_injected"] += 1
                    return self.send_bytes(503, b"busy")
                return self.send_bytes(200, CHUNKS[(depot, sha)])
        except Exception as e:
            log("CDN error", self.path, e)
        self.send_bytes(404, b"nope")

def run_cdn():
    ThreadingHTTPServer(("127.0.0.1", CDN_PORT), CDN).serve_forever()

async def main():
    threading.Thread(target=run_cdn, daemon=True).start()
    with open(OUT, "w") as f:
        json.dump({"files": EXPECTED, "gids": {str(k): str(v) for k, v in GIDS.items()}, "sizes": {str(k): v for k, v in SIZES.items()},
                   "files_v2": EXPECTED_V2, "deleted_v2": DELETED_V2, "gids_v2": {str(k): str(v) for k, v in GIDS_V2.items()},
                   "sizes_v2": {str(k): v for k, v in SIZES_V2.items()},
                   "ws_files": WS_EXPECTED, "ws_gids": {str(k): str(v) for k, v in WS_GIDS.items()},
                   "ws_sizes": {str(k): v for k, v in WS_SIZES.items()}}, f, ensure_ascii=False)
    async with serve(handle, "127.0.0.1", CM_PORT, max_size=None):
        log("ready")
        await asyncio.Future()

if __name__ == "__main__":
    asyncio.run(main())
