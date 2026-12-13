import re
import subprocess
import sys
from html import unescape

spec_pdf = sys.argv[1]
out_path = sys.argv[2]
page_offset = 24


def layout(first, last):
    return subprocess.run(["pdftotext", "-f", str(first + page_offset), "-l", str(last + page_offset), "-layout", spec_pdf, "-"],
                          capture_output=True, text=True, check=True).stdout


def words(first, last):
    html = subprocess.run(["pdftotext", "-f", str(first + page_offset), "-l", str(last + page_offset), "-bbox", spec_pdf, "-"],
                          capture_output=True, text=True, check=True).stdout
    pages = []
    for page in html.split("<page ")[1:]:
        found = []
        for m in re.finditer(r'xMin="([\d.]+)" yMin="([\d.]+)" xMax="([\d.]+)" yMax="([\d.]+)">([^<]*)</word>', page):
            x0, y0, x1, y1 = map(float, m.groups()[:4])
            found.append(((x0 + x1) / 2, (y0 + y1) / 2, x0, unescape(m.group(5)).replace("−", "-")))
        pages.append(found)
    return pages


def number(text):
    return re.fullmatch(r"-?\d+", text) is not None


init = {}


def put(kind, ctx, m, n):
    key = (kind, ctx)
    if key in init and init[key] != (m, n):
        raise SystemExit(f"conflict at {key}")
    init[key] = (m, n)


def column_tables():
    for page in words(231, 233):
        titles = [w for w in page if w[3] == "Values"]
        bounds = sorted(w[1] for w in titles) + [10000]
        for t in range(len(bounds) - 1):
            top, bottom = bounds[t], bounds[t + 1]
            inside = [w for w in page if top + 5 < w[1] < bottom - 5]

            def alone(lab):
                return not any(abs(w[1] - lab[1]) < 3 and w[0] > lab[0] and not number(w[3]) and w[3] not in ("na", "-") for w in inside)

            labels = sorted([w for w in inside if w[3] in ("m", "n") and w[0] < 300 and alone(w)], key=lambda w: w[1])
            if not labels:
                continue
            label_x = labels[0][2]
            first_y = labels[0][1]
            header = [w for w in inside if number(w[3]) and w[1] < first_y - 8 and w[0] > label_x + 20]
            header_y = max(w[1] for w in header)
            header = [w for w in header if abs(w[1] - header_y) < 3]
            columns = sorted((w[0], int(w[3])) for w in header)
            kinds = {}
            for lab in labels:
                if lab[3] != "m":
                    continue
                left = [w for w in inside if w[0] < label_x - 5 and abs(w[1] - lab[1]) < 3]
                text = " ".join(w[3] for w in sorted(left))
                if text.startswith("I"):
                    kinds[lab[1]] = ["I"]
                elif text in ("0", "1", "2"):
                    kinds[lab[1]] = [int(text)]
                else:
                    kinds[lab[1]] = ["I", 0, 1, 2]
            cells = {}
            for w in inside:
                if w[1] < first_y - 6 or w[0] < label_x + 20:
                    continue
                if not (number(w[3]) or w[3] == "-" or w[3] == "na"):
                    continue
                row = min(labels, key=lambda lab: abs(lab[1] - w[1]))
                if abs(row[1] - w[1]) > 14:
                    continue
                col = min(columns, key=lambda c: abs(c[0] - w[0]))
                cells.setdefault((row[1], row[3], col[1]), []).append(w)
            rows_m = sorted(y for y in kinds)
            for (y, which, ctx), parts in cells.items():
                text = "".join(p[3] for p in sorted(parts, key=lambda p: (p[1], p[0])))
                if text == "na":
                    continue
                m_y = y if which == "m" else max(v for v in rows_m if v < y)
                value = int(text)
                for kind in kinds[m_y]:
                    entry = init.setdefault(("partial", kind, ctx), {})
                    entry[which] = value
    for key, entry in list(init.items()):
        if key[0] == "partial":
            del init[key]
            put(key[1], key[2], entry["m"], entry["n"])


def row_tables():
    text = layout(234, 252)
    for line in text.splitlines():
        tokens = line.replace("−", "-").split()
        if not tokens or not all(number(t) or t == "na" for t in tokens):
            continue
        if len(tokens) % 9 != 0:
            continue
        for g in range(0, len(tokens), 9):
            group = tokens[g:g + 9]
            ctx = int(group[0])
            if ctx >= 460:
                continue
            for k, kind in enumerate(["I", 0, 1, 2]):
                m, n = group[1 + 2 * k], group[2 + 2 * k]
                if m == "na" or n == "na":
                    continue
                put(kind, ctx, int(m), int(n))


def ints_after(text, start_marker, count, stop=None):
    at = text.index(start_marker)
    body = text[at + len(start_marker):]
    if stop:
        body = body[:body.index(stop)]
    found = [int(t) for t in re.findall(r"-?\d+", body.replace("−", "-"))]
    return found


def range_lps():
    text = layout(278, 278)
    table = {}
    for line in text.splitlines():
        tokens = line.split()
        if len(tokens) in (5, 10) and all(number(t) for t in tokens):
            for g in range(0, len(tokens), 5):
                table[int(tokens[g])] = [int(t) for t in tokens[g + 1:g + 5]]
    return [table[s] for s in range(64)]


def transitions():
    text = layout(279, 279)
    lps, mps = [], []
    for line in text.splitlines():
        tokens = line.split()
        if tokens[:1] == ["transIdxLPS"]:
            lps += [int(t) for t in tokens[1:]]
        if tokens[:1] == ["transIdxMPS"]:
            mps += [int(t) for t in tokens[1:]]
    return lps, mps


def sig8x8():
    text = layout(273, 274)
    table = {}
    for line in text.splitlines():
        tokens = line.split()
        if len(tokens) in (4, 8) and all(number(t) for t in tokens):
            for g in range(0, len(tokens), 4):
                table[int(tokens[g])] = [int(t) for t in tokens[g + 1:g + 4]]
    return [table[i] for i in range(63)]


def deblock_tables():
    text = layout(209, 210).replace("−", "-")
    lines = text.splitlines()
    alpha, beta = [], []
    tc0 = {1: [], 2: [], 3: []}
    for line in lines:
        tokens = line.split()
        if not tokens:
            continue
        if tokens[0] == chr(0xF061) + chr(0x2032):
            alpha += [int(t) for t in tokens[1:] if number(t)]
        if tokens[0] == chr(0xF062) + chr(0x2032):
            beta += [int(t) for t in tokens[1:] if number(t)]
        if tokens[:2] in (["bS", "="],):
            tc0[int(tokens[2])] += [int(t) for t in tokens[3:]]
    return alpha, beta, tc0


def chroma_qp():
    text = layout(185, 186)
    lines = text.splitlines()
    for i, line in enumerate(lines):
        if line.strip().startswith("qPI") and "<30" in line:
            tens = lines[i].split()[2:]
            ones = lines[i + 1].split()
            q_tens = lines[i + 2].split()[3:]
            q_ones = lines[i + 3].split()[2:]
            qpi = [int(a + b) for a, b in zip(tens, ones)]
            qpc = [int(a + b) for a, b in zip(q_tens, q_ones)]
            return dict(zip(qpi, qpc))
    raise SystemExit("chroma qp table not found")


def scans():
    text = layout(183, 185)
    zig4, zig8 = [], []
    seen4 = False
    for line in text.splitlines():
        tokens = line.split()
        if tokens[:1] == ["zig-zag"]:
            cells = [t for t in tokens[1:] if re.fullmatch(r"c\d\d", t)]
            if not seen4 and len(cells) == 16 and not zig8 and not zig4:
                zig4 = cells
                seen4 = True
            else:
                zig8 += cells
    return [int(c[1]) * 4 + int(c[2]) for c in zig4], [int(c[1]) * 8 + int(c[2]) for c in zig8]


column_tables()
row_tables()
lps = range_lps()
trans_lps, trans_mps = transitions()
sig = sig8x8()
alpha, beta, tc0 = deblock_tables()
qpc = chroma_qp()
zig4, zig8 = scans()

wanted = list(range(0, 460))
for kind in ["I", 0, 1, 2]:
    for ctx in wanted:
        if (kind, ctx) not in init:
            if kind == "I" and (11 <= ctx <= 59):
                continue
            if ctx == 276:
                continue
            raise SystemExit(f"missing {kind} {ctx}")
assert len(lps) == 64 and len(trans_lps) == 64 and len(trans_mps) == 64
assert len(sig) == 63
assert len(alpha) == 52 and len(beta) == 52, (len(alpha), len(beta))
assert all(len(tc0[b]) == 52 for b in (1, 2, 3))
assert sorted(zig4) == list(range(16)) and sorted(zig8) == list(range(64))
assert sorted(qpc) == list(range(30, 52))


def row(values):
    return ", ".join(str(v) for v in values)


out = ["#include \"avcenc.h\"", "", "namespace absent::avc {", ""]
out.append("const int8_t cabacInit[4][460][2] = {")
for kind in ["I", 0, 1, 2]:
    entries = []
    for ctx in wanted:
        m, n = init.get((kind, ctx), (0, 0))
        entries.append(f"{{{m}, {n}}}")
    out.append("    {")
    for i in range(0, len(entries), 10):
        out.append("        " + ", ".join(entries[i:i + 10]) + ",")
    out.append("    },")
out.append("};")
out.append("")
out.append("const uint8_t rangeLps[64][4] = {")
for s in range(64):
    out.append(f"    {{{row(lps[s])}}},")
out.append("};")
out.append(f"const uint8_t nextLps[64] = {{{row(trans_lps)}}};")
out.append(f"const uint8_t nextMps[64] = {{{row(trans_mps)}}};")
out.append(f"const uint8_t sig8x8Frame[63] = {{{row(s[0] for s in sig)}}};")
out.append(f"const uint8_t last8x8[63] = {{{row(s[2] for s in sig)}}};")
out.append(f"const uint8_t alphaTable[52] = {{{row(alpha)}}};")
out.append(f"const uint8_t betaTable[52] = {{{row(beta)}}};")
out.append("const uint8_t tc0Table[52][3] = {")
for i in range(0, 52, 8):
    out.append("    " + ", ".join(f"{{{tc0[1][k]}, {tc0[2][k]}, {tc0[3][k]}}}" for k in range(i, min(52, i + 8))) + ",")
out.append("};")
chroma = [q if q < 30 else qpc[q] for q in range(52)]
out.append(f"const uint8_t chromaQp[52] = {{{row(chroma)}}};")
out.append(f"const uint8_t zigzag4x4[16] = {{{row(zig4)}}};")
out.append(f"const uint8_t zigzag8x8[64] = {{{row(zig8)}}};")
out.append("")
out.append("}")
open(out_path, "w").write("\n".join(out) + "\n")
print("ok", len(init))
