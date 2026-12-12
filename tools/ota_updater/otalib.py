"""Shared helpers for the MiTV OTA CDN.

The CDN needs no auth and no signature: a package is addressable by
(device, incremental, buildtype) alone.  The upgrade API is only needed when
you want to know what the server *advertises* -- which is strictly less than
what the CDN actually holds (see README).
"""
import concurrent.futures as cf
import io
import struct
import urllib.error
import urllib.request
import zlib

CDN = "https://ota-mitv.cdn.pandora.xiaomi.com/translator"
UA = "Mozilla/5.0 (Linux; Android 9; MiTV) ota_updater/1.0"

def package_url(device, incremental, buildtype, kind="full"):
    return f"{CDN}/{kind}/package-{device}-{incremental}-{buildtype}.zip"


def _request(url, headers=None, method="GET", timeout=30):
    req = urllib.request.Request(url, method=method)
    req.add_header("User-Agent", UA)
    for k, v in (headers or {}).items():
        req.add_header(k, v)
    return urllib.request.urlopen(req, timeout=timeout)


def head(url, timeout=20):
    """-> (status, size, last_modified). status 0 means transport error."""
    try:
        with _request(url, method="HEAD", timeout=timeout) as r:
            return r.status, int(r.headers.get("Content-Length") or 0), r.headers.get("Last-Modified")
    except urllib.error.HTTPError as e:
        return e.code, 0, None
    except Exception:
        return 0, 0, None


def get_range(url, start, length, timeout=60):
    hdr = {"Range": f"bytes={start}-{start + length - 1}"}
    with _request(url, headers=hdr, timeout=timeout) as r:
        return r.read()


def parallel(fn, items, workers=24):
    with cf.ThreadPoolExecutor(max_workers=workers) as ex:
        yield from ex.map(fn, items)


class RemoteZip:
    """Read single entries out of a multi-GB zip over HTTP range requests.

    Gotcha this class exists for: the streamed local file headers in these
    packages carry sizes of 0.  Only the central directory is trustworthy.
    """

    def __init__(self, url):
        self.url = url
        status, self.size, _ = head(url)
        if status != 200 or not self.size:
            raise FileNotFoundError(f"{url} -> HTTP {status}")
        self._entries = None

    def _load_central_directory(self):
        tail_len = min(65536 + 22, self.size)
        tail = get_range(self.url, self.size - tail_len, tail_len)
        pos = tail.rfind(b"PK\x05\x06")
        if pos < 0:
            raise ValueError("EOCD not found (zip64 package?)")
        cd_size, cd_off = struct.unpack("<II", tail[pos + 12:pos + 20])
        if cd_off == 0xFFFFFFFF:
            raise ValueError("zip64 central directory, unsupported")
        cd = get_range(self.url, cd_off, cd_size)
        entries, off = {}, 0
        while off + 46 <= len(cd) and cd[off:off + 4] == b"PK\x01\x02":
            method, = struct.unpack("<H", cd[off + 10:off + 12])
            csize, usize = struct.unpack("<II", cd[off + 20:off + 28])
            nlen, elen, clen = struct.unpack("<HHH", cd[off + 28:off + 34])
            lho, = struct.unpack("<I", cd[off + 42:off + 46])
            name = cd[off + 46:off + 46 + nlen].decode("utf-8", "replace")
            entries[name] = {"method": method, "csize": csize, "usize": usize, "lho": lho}
            off += 46 + nlen + elen + clen
        self._entries = entries

    @property
    def entries(self):
        if self._entries is None:
            self._load_central_directory()
        return self._entries

    def read(self, name):
        e = self.entries[name]
        lh = get_range(self.url, e["lho"], 30)
        nlen, elen = struct.unpack("<HH", lh[26:30])
        data = get_range(self.url, e["lho"] + 30 + nlen + elen, e["csize"])
        if e["method"] == 0:
            return data
        return zlib.decompress(data, -zlib.MAX_WBITS)


def parse_metadata(blob):
    """META-INF/com/android/metadata is plain key=value lines."""
    out = {}
    for line in io.BytesIO(blob).read().decode("utf-8", "replace").splitlines():
        if "=" in line:
            k, v = line.split("=", 1)
            out[k.strip()] = v.strip()
    return out
