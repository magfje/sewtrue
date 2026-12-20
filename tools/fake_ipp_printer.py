#!/usr/bin/env python3
"""A fake AirPrint/IPP Everywhere printer for testing SewTrue without hardware.

Independent of the app's Kotlin code: its own IPP parser and URF/PWG decoder. Every received job is saved as PNG
(one per page) plus a JSON summary of the job attributes, so you can check the size of the test square:
at 300 dpi, 5 cm must be ~590.6 px.

  python3 tools/fake_ipp_printer.py --port 8631 --out /tmp/jobs [--no-urf] [--no-pwg] [--name "Canon TS5300 (fake)"]

From the Android emulator, add the printer by address 10.0.2.2:8631 (Advanced → Add printer by IP).
"""
import argparse, json, os, struct, sys, zlib, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

TAG_NAMES = {0x21: "int", 0x22: "bool", 0x23: "enum", 0x32: "res", 0x33: "range", 0x34: "col"}


# ------------------------------------------------------------------ IPP parsing

def parse_ipp(data):
    major, minor, code, req_id = struct.unpack(">BBHI", data[:8])
    p = 8
    groups = []
    cur = None
    last = None

    def read_value(tag, p):
        vlen = struct.unpack(">H", data[p:p + 2])[0]; p += 2
        raw = data[p:p + vlen]; p += vlen
        if tag in (0x21, 0x23):
            return struct.unpack(">i", raw)[0], p
        if tag == 0x22:
            return raw[0] != 0, p
        if tag == 0x32:
            return struct.unpack(">iib", raw), p
        if tag == 0x33:
            return struct.unpack(">ii", raw), p
        if 0x40 <= tag <= 0x5f:
            return raw.decode("utf-8", "replace"), p
        return raw.hex(), p

    def read_collection(p):
        members = {}
        name = None
        while True:
            tag = data[p]; p += 1
            nlen = struct.unpack(">H", data[p:p + 2])[0]; p += 2 + nlen
            if tag == 0x37:
                vlen = struct.unpack(">H", data[p:p + 2])[0]; p += 2 + vlen
                return members, p
            if tag == 0x4A:
                name, p = read_value(tag, p)
                members[name] = []
            elif tag == 0x34:
                vlen = struct.unpack(">H", data[p:p + 2])[0]; p += 2 + vlen
                v, p = read_collection(p)
                members[name].append(v)
            else:
                v, p = read_value(tag, p)
                members[name].append(v)

    while True:
        tag = data[p]; p += 1
        if tag == 0x03:
            break
        if tag < 0x10:
            cur = {"tag": tag, "attrs": {}}
            groups.append(cur)
            continue
        nlen = struct.unpack(">H", data[p:p + 2])[0]; p += 2
        name = data[p:p + nlen].decode(); p += nlen
        if tag == 0x34:
            vlen = struct.unpack(">H", data[p:p + 2])[0]; p += 2 + vlen
            value, p = read_collection(p)
        else:
            value, p = read_value(tag, p)
        if name:
            last = name
            cur["attrs"][name] = [value]
        else:
            cur["attrs"][last].append(value)
    return {"version": (major, minor), "code": code, "id": req_id, "groups": groups}, data[p:]


# ------------------------------------------------------------------ IPP encoding

def s(tag, name, value):
    v = value.encode() if isinstance(value, str) else value
    return bytes([tag]) + struct.pack(">H", len(name)) + name.encode() + struct.pack(">H", len(v)) + v


def i(tag, name, value):
    return bytes([tag]) + struct.pack(">H", len(name)) + name.encode() + struct.pack(">Hi", 4, value)


def multi(tag, name, values, enc=s):
    out = b""
    for k, v in enumerate(values):
        out += enc(tag, name if k == 0 else "", v)
    return out


def media_col(name, x, y, m):
    def member(n, val):
        return s(0x4A, "", n) + i(0x21, "", val)
    body = s(0x34, name, b"")
    body += s(0x4A, "", "media-size") + s(0x34, "", b"") + member("x-dimension", x) + member("y-dimension", y) + s(0x37, "", b"")
    for side in ("top", "bottom", "left", "right"):
        body += member(f"media-{side}-margin", m)
    return body + s(0x37, "", b"")


def response(req_id, status, groups=b""):
    op = b"\x01" + s(0x47, "attributes-charset", "utf-8") + s(0x48, "attributes-natural-language", "en")
    return struct.pack(">BBHI", 1, 1, status, req_id) + op + groups + b"\x03"


# ------------------------------------------------------------------ raster decoding

def decode_lines(data, p, width, height, bpp):
    lines = []
    while len(lines) < height:
        rep = data[p] + 1; p += 1
        line = bytearray()
        while len(line) < width * bpp:
            c = data[p]; p += 1
            if c == 128:
                line += b"\xff" * (width * bpp - len(line))
            elif c < 128:
                line += data[p:p + bpp] * (c + 1); p += bpp
            else:
                n = 257 - c
                line += data[p:p + n * bpp]; p += n * bpp
        for _ in range(rep):
            if len(lines) < height:
                lines.append(bytes(line))
    return lines, p


def decode_raster(doc):
    pages = []
    if doc[:8] == b"UNIRAST\0":
        count = struct.unpack(">I", doc[8:12])[0]
        p = 12
        for _ in range(count):
            h = doc[p:p + 32]; p += 32
            bpp = h[0] // 8
            w, ht, dpi = struct.unpack(">III", h[12:24])
            lines, p = decode_lines(doc, p, w, ht, bpp)
            pages.append({"width": w, "height": ht, "dpi": dpi, "bpp": bpp, "colorspace": h[1], "lines": lines})
    elif doc[:4] == b"RaS2":
        p = 4
        while p < len(doc):
            h = doc[p:p + 1796]; p += 1796
            dpi = struct.unpack(">I", h[276:280])[0]
            w, ht = struct.unpack(">II", h[372:380])
            bpp = struct.unpack(">I", h[388:392])[0] // 8
            lines, p = decode_lines(doc, p, w, ht, bpp)
            pages.append({"width": w, "height": ht, "dpi": dpi, "bpp": bpp, "media": h[1732:1796].rstrip(b"\0").decode(), "lines": lines})
    return pages


def write_png(path, page, scale=4):
    """Downscaled greyscale PNG (keeps files small)."""
    w, h, bpp = page["width"], page["height"], page["bpp"]
    ow, oh = w // scale, h // scale
    raw = bytearray()
    for y in range(oh):
        line = page["lines"][y * scale]
        raw.append(0)
        for x in range(ow):
            px = line[x * scale * bpp:(x * scale + 1) * bpp]
            raw.append(min(px))
    def chunk(t, d):
        return struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d) & 0xffffffff)
    png = b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", ow, oh, 8, 0, 0, 0, 0)) + chunk(b"IDAT", zlib.compress(bytes(raw))) + chunk(b"IEND", b"")
    with open(path, "wb") as f:
        f.write(png)


def ink_boxes(page):
    """Bounding box of dark (<64) ink, in mm. Good enough to measure an isolated test square."""
    bpp, dpi = page["bpp"], page["dpi"]
    minx = miny = 10 ** 9; maxx = maxy = -1
    for y, line in enumerate(page["lines"]):
        for x in range(0, page["width"]):
            if line[x * bpp] < 64:
                minx = min(minx, x); maxx = max(maxx, x); miny = min(miny, y); maxy = max(maxy, y)
                break
        for x in range(page["width"] - 1, -1, -1):
            if line[x * bpp] < 64:
                maxx = max(maxx, x); break
    if maxx < 0:
        return None
    mm = 25.4 / dpi
    return {"left": minx * mm, "top": miny * mm, "width": (maxx - minx + 1) * mm, "height": (maxy - miny + 1) * mm}


# ------------------------------------------------------------------ server

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--port", type=int, default=8631)
    ap.add_argument("--out", default="fake-printer-jobs")
    ap.add_argument("--name", default="Canon PIXMA TS5350 (fake)")
    ap.add_argument("--no-urf", action="store_true")
    ap.add_argument("--no-pwg", action="store_true")
    ap.add_argument("--rate", type=float, default=0, help="take in print jobs at most this many KB/s, like a slow inkjet")
    ap.add_argument("--stall", type=float, default=0, help="stop reading a print job for this many seconds halfway through")
    args = ap.parse_args()
    os.makedirs(args.out, exist_ok=True)
    jobs = {"n": 0}

    formats = ["application/octet-stream"] + ([] if args.no_urf else ["image/urf"]) + ([] if args.no_pwg else ["image/pwg-raster"])

    def printer_attrs():
        g = b"\x04"
        g += s(0x41, "printer-make-and-model", args.name) + s(0x42, "printer-name", "fake")
        g += s(0x41, "printer-info", args.name) + s(0x45, "printer-uuid", "urn:uuid:00000000-0000-0000-0000-000000000042")
        g += i(0x23, "printer-state", 3) + s(0x44, "printer-state-reasons", "none") + bytes([0x22]) + struct.pack(">H", 25) + b"printer-is-accepting-jobs" + struct.pack(">HB", 1, 1)
        g += multi(0x49, "document-format-supported", formats)
        g += multi(0x44, "media-supported", ["iso_a4_210x297mm", "na_letter_8.5x11in", "iso_a5_148x210mm"])
        g += s(0x44, "media-default", "iso_a4_210x297mm") + s(0x44, "media-ready", "iso_a4_210x297mm")
        g += media_col("media-col-database", 21000, 29700, 300)
        g += media_col("", 21000, 29700, 0)
        g += media_col("", 21590, 27940, 300)
        g += media_col("", 21590, 27940, 0)
        g += multi(0x44, "print-scaling-supported", ["auto", "auto-fit", "fill", "fit", "none"])
        g += s(0x44, "print-scaling-default", "auto")
        if not args.no_urf:
            g += multi(0x44, "urf-supported", ["V1.4", "CP1", "PQ3-4-5", "RS300-600", "SRGB24", "W8", "DM3", "IS1-7"])
        g += multi(0x44, "pwg-raster-document-type-supported", ["sgray_8", "srgb_8"])
        res = lambda tag, name, v: bytes([tag]) + struct.pack(">H", len(name)) + name.encode() + struct.pack(">Hiib", 9, v, v, 3)
        g += res(0x32, "pwg-raster-document-resolution-supported", 300) + res(0x32, "", 600)
        g += multi(0x44, "print-color-mode-supported", ["auto", "color", "monochrome"])
        g += multi(0x23, "operations-supported", [2, 4, 8, 9, 11], enc=i)
        return g

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def log_message(self, fmt, *a):
            pass

        def read_slowly(self, total):
            """Reads like a printer that prints while it receives. Small requests are read at once."""
            if total < 4 * 1024:
                return self.rfile.read(total)
            body, stalled, start = bytearray(), False, time.time()
            while len(body) < total:
                if args.stall and not stalled and len(body) >= total // 2:
                    print(f"{time.strftime('%H:%M:%S')} stalling {args.stall:.0f} s (paper feed / drying)", flush=True)
                    time.sleep(args.stall); stalled = True
                try:
                    chunk = self.rfile.read(min(4 * 1024, total - len(body)))
                except OSError:
                    chunk = b""
                if not chunk:
                    print(f"{time.strftime('%H:%M:%S')} CONNECTION DROPPED after {len(body)} of {total} bytes: job abandoned", flush=True)
                    return None
                body += chunk
                if args.rate:
                    ahead = len(body) / (args.rate * 1024) - (time.time() - start)
                    if ahead > 0:
                        time.sleep(ahead)
            return bytes(body)

        def do_POST(self):
            if self.headers.get("Transfer-Encoding", "").lower() == "chunked":
                body = b""
                while True:
                    size = int(self.rfile.readline().split(b";")[0], 16)
                    if size == 0:
                        self.rfile.readline(); break
                    body += self.rfile.read(size); self.rfile.readline()
            elif args.rate or args.stall:
                body = self.read_slowly(int(self.headers["Content-Length"]))
                if body is None:
                    return
            else:
                body = self.rfile.read(int(self.headers["Content-Length"]))
            req, doc = parse_ipp(body)
            code = req["code"]
            names = {2: "Print-Job", 4: "Validate-Job", 9: "Get-Job-Attributes", 11: "Get-Printer-Attributes"}
            print(f"{time.strftime('%H:%M:%S')} {names.get(code, hex(code))} from {self.client_address[0]} ({len(body)} bytes)", flush=True)
            if code == 11:
                out = response(req["id"], 0, printer_attrs())
            elif code == 4:
                out = response(req["id"], 0)
            elif code == 2:
                jobs["n"] += 1
                n = jobs["n"]
                summary = {"job": n, "attributes": {g["tag"]: g["attrs"] for g in req["groups"]}}
                pages = decode_raster(doc)
                summary["pages"] = []
                for k, pg in enumerate(pages):
                    png = os.path.join(args.out, f"job{n}-page{k + 1}.png")
                    write_png(png, pg)
                    info = {k2: v for k2, v in pg.items() if k2 != "lines"}
                    info["page_mm"] = (round(pg["width"] * 25.4 / pg["dpi"], 2), round(pg["height"] * 25.4 / pg["dpi"], 2))
                    info["ink_box_mm"] = ink_boxes(pg)
                    info["png"] = png
                    summary["pages"].append(info)
                    print(f"   page {k + 1}: {info['width']}x{info['height']} @ {pg['dpi']} dpi = {info['page_mm']} mm, ink {info['ink_box_mm']}", flush=True)
                with open(os.path.join(args.out, f"job{n}.json"), "w") as f:
                    json.dump(summary, f, indent=1, default=str)
                with open(os.path.join(args.out, f"job{n}.bin"), "wb") as f:
                    f.write(doc)
                job = b"\x02" + i(0x21, "job-id", n) + i(0x23, "job-state", 5) + s(0x45, "job-uri", f"ipp://localhost/jobs/{n}")
                out = response(req["id"], 0, job)
            elif code == 9:
                out = response(req["id"], 0, b"\x02" + i(0x23, "job-state", 9))
            else:
                out = response(req["id"], 0x0501)
            self.send_response(200)
            self.send_header("Content-Type", "application/ipp")
            self.send_header("Content-Length", str(len(out)))
            self.end_headers()
            self.wfile.write(out)

    print(f"Fake printer '{args.name}' on port {args.port}, formats {formats}, saving to {args.out}", flush=True)
    ThreadingHTTPServer(("0.0.0.0", args.port), Handler).serve_forever()


if __name__ == "__main__":
    main()
