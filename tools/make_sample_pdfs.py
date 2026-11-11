#!/usr/bin/env python3
"""Generate sample sewing-pattern PDFs for manual testing (no dependencies).

  sample-a4-layers.pdf  2 A4 pages, sizes S/M/L on separate layers (OCGs) + an Info layer with a
                        5 cm test square and a 1 inch square.
  sample-a0-copyshop.pdf one A0 page with pattern pieces in the top-left area only (tiling + blank-tile skipping).
  sample-letter.pdf     one US Letter page with a 2 inch test square.

Usage: python3 tools/make_sample_pdfs.py OUTDIR
"""
import sys, os, zlib

MM = 72 / 25.4


def pdf(pages, layers, path, compress=True):
    """pages: list of (w_pt, h_pt, content_by_layer: dict name->ops, base_ops)"""
    objs = {}
    n = [0]

    def new(body=None):
        n[0] += 1
        if body is not None:
            objs[n[0]] = body
        return n[0]

    catalog = new(); pages_obj = new()
    ocg_nums = {name: new(f"<< /Type /OCG /Name ({name}) >>") for name in layers}
    kids = []
    font = new("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>")
    for (w, h, by_layer, base) in pages:
        props = " ".join(f"/oc{i} {ocg_nums[name]} 0 R" for i, name in enumerate(layers))
        content = base
        for i, name in enumerate(layers):
            if name in by_layer:
                content += f"\n/OC /oc{i} BDC\n{by_layer[name]}\nEMC\n"
        data = content.encode()
        if compress:
            data = zlib.compress(data)
            stream = new(b"<< /Length %d /Filter /FlateDecode >>\nstream\n" % len(data) + data + b"\nendstream")
        else:
            stream = new(b"<< /Length %d >>\nstream\n" % len(data) + data + b"\nendstream")
        page = new(f"<< /Type /Page /Parent {pages_obj} 0 R /MediaBox [0 0 {w:.2f} {h:.2f}] /Contents {stream} 0 R "
                   f"/Resources << /Font << /F1 {font} 0 R >> /Properties << {props} >> >> >>")
        kids.append(page)
    objs[pages_obj] = f"<< /Type /Pages /Kids [{' '.join(f'{k} 0 R' for k in kids)}] /Count {len(kids)} >>"
    refs = " ".join(f"{ocg_nums[x]} 0 R" for x in layers)
    if layers:
        objs[catalog] = (f"<< /Type /Catalog /Pages {pages_obj} 0 R /OCProperties << /OCGs [{refs}] "
                         f"/D << /Name (Sizes) /Order [{refs}] /ON [{refs}] >> >> >>")
    else:
        objs[catalog] = f"<< /Type /Catalog /Pages {pages_obj} 0 R >>"

    out = bytearray(b"%PDF-1.5\n%\xe2\xe3\xcf\xd3\n")
    offsets = {}
    for num in sorted(objs):
        offsets[num] = len(out)
        body = objs[num]
        out += f"{num} 0 obj\n".encode() + (body if isinstance(body, bytes) else body.encode()) + b"\nendobj\n"
    xref = len(out)
    out += f"xref\n0 {n[0] + 1}\n0000000000 65535 f\r\n".encode()
    for num in range(1, n[0] + 1):
        out += f"{offsets[num]:010d} 00000 n\r\n".encode()
    out += f"trailer\n<< /Size {n[0] + 1} /Root {catalog} 0 R >>\nstartxref\n{xref}\n%%EOF\n".encode()
    with open(path, "wb") as f:
        f.write(out)


def rect(x, y, w, h, page_h):
    """mm from top-left → PDF ops"""
    return f"{x * MM:.3f} {(page_h - y - h) * MM:.3f} {w * MM:.3f} {h * MM:.3f} re S"


def text(x, y, size, s, page_h):
    return f"BT /F1 {size} Tf {x * MM:.2f} {(page_h - y) * MM:.2f} Td ({s}) Tj ET"


def piece(cx, cy, scale, page_h, color):
    pts = [(-40, -60), (35, -62), (45, 0), (38, 65), (-38, 66), (-46, 0)]
    p = [(cx + x * scale, page_h - (cy + y * scale)) for x, y in pts]
    ops = f"{color} RG 0.8 w " + f"{p[0][0] * MM:.2f} {p[0][1] * MM:.2f} m " + " ".join(f"{x * MM:.2f} {y * MM:.2f} l" for x, y in p[1:]) + " h S"
    return ops


def main(outdir):
    os.makedirs(outdir, exist_ok=True)
    W, H = 210, 297
    sizes = {"Size S": ("0.75 0.2 0.2", 0.92), "Size M": ("0.2 0.5 0.2", 1.0), "Size L": ("0.2 0.3 0.8", 1.08)}
    pages = []
    for pg in range(2):
        by_layer = {name: piece(105, 150, s, H, c) for name, (c, s) in sizes.items()}
        info = "0 0 0 RG 0.6 w " + text(20, 20, 14, f"Sample pattern - page {pg + 1} of 2", H)
        if pg == 0:
            info += "\n" + rect(20, 235, 50, 50, H) + "\n" + text(20, 232, 9, "Test square: 5 cm", H)
            info += "\n" + rect(150, 259.6, 25.4, 25.4, H) + "\n" + text(150, 256.6, 9, "1 inch", H)
        by_layer["Info"] = info
        pages.append((W * MM, H * MM, by_layer, "0.85 0.85 0.85 RG 0.3 w " + rect(5, 5, 200, 287, H)))
    pdf(pages, ["Size S", "Size M", "Size L", "Info"], os.path.join(outdir, "sample-a4-layers.pdf"))

    AW, AH = 841, 1189
    ops = "0 0 0 RG 0.6 w " + rect(20, 20, 50, 50, AH) + "\n" + text(20, 17, 12, "Test square 5 cm", AH)
    ops += "\n" + piece(180, 220, 1.6, AH, "0.7 0.3 0.2") + "\n" + piece(330, 260, 1.4, AH, "0.2 0.4 0.7")
    ops += "\n" + text(100, 420, 30, "A0 copy-shop sample", AH)
    pdf([(AW * MM, AH * MM, {}, ops)], [], os.path.join(outdir, "sample-a0-copyshop.pdf"))

    LW, LH = 215.9, 279.4
    ops = "0 0 0 RG 0.6 w " + rect(25.4, 25.4, 50.8, 50.8, LH) + "\n" + text(25.4, 22, 10, "Test square: 2 inches", LH)
    ops += "\n" + piece(120, 160, 1.0, LH, "0.6 0.2 0.5")
    pdf([(LW * MM, LH * MM, {}, ops)], [], os.path.join(outdir, "sample-letter.pdf"))


if __name__ == "__main__":
    main(sys.argv[1] if len(sys.argv) > 1 else "samples")
