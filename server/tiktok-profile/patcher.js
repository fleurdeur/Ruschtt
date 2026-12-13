// Lossless MP4 patcher for TikTok uploads - the "obx" method, ported from
// tiktok-lossless-upload (MIT, https://github.com/buwryme/tiktok-lossless-upload).
//
// The media samples are never re-encoded: the four-sample AAC tail is rewritten
// (or a tiny extra mdat is appended), the original moov is renamed to free and a
// rebuilt moov with clean metadata is appended. The output is byte-checked
// against the reference implementation by patcher.test.mjs.

const CONTAINERS = new Set(["moov", "trak", "mdia", "minf", "stbl", "edts", "dinf"]);
const FORBIDDEN = new Set(["mvex", "pssh", "senc", "saio", "saiz", "iloc", "encv", "enca", "tenc", "sinf"]);
const AAC_RATES = [96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350];
const MAX_MOOV = 256 * 1024 * 1024;
const MAX_BOXES = 10000;

export const DEFAULT_COMMENT = "Patched by Schnitt";

function u32(data, at) {
  return ((data[at] << 24) | (data[at + 1] << 16) | (data[at + 2] << 8) | data[at + 3]) >>> 0;
}

function u64(data, at) {
  return u32(data, at) * 0x100000000 + u32(data, at + 4);
}

function p32(value) {
  const out = new Uint8Array(4);
  const view = new DataView(out.buffer);
  view.setUint32(0, value >>> 0);
  return out;
}

function p64(value) {
  const out = new Uint8Array(8);
  const view = new DataView(out.buffer);
  view.setUint32(0, Math.floor(value / 0x100000000) >>> 0);
  view.setUint32(4, value >>> 0);
  return out;
}

function p32s(...values) {
  return concat(values.map(p32));
}

function concat(parts) {
  let size = 0;
  for (const part of parts) size += part.length;
  const out = new Uint8Array(size);
  let at = 0;
  for (const part of parts) {
    out.set(part, at);
    at += part.length;
  }
  return out;
}

function ascii(text) {
  const out = new Uint8Array(text.length);
  for (let i = 0; i < text.length; i++) out[i] = text.charCodeAt(i) & 0xFF;
  return out;
}

function utf8(text) {
  return new TextEncoder().encode(text);
}

function box(name, payload) {
  return concat([p32(payload.length + 8), ascii(name).subarray(0, 4), payload]);
}

function readHeader(data, available) {
  if (data.length < 8) throw new Error("truncated MP4 box");
  const size = u32(data, 0);
  const header = size === 1 ? 16 : 8;
  if (data.length < header) throw new Error("truncated MP4 box");
  const total = size === 1 ? u64(data, 8) : (size || available);
  if (!(total >= header && total <= available)) throw new Error("invalid MP4 box size");
  return { name: String.fromCharCode(data[4], data[5], data[6], data[7]), header, size: total, zero: size === 0 };
}

function parseBoxes(data, depth = 0) {
  if (depth >= 16) throw new Error("MP4 boxes nested too deeply");
  const result = [];
  let pos = 0;
  while (pos < data.length) {
    const head = readHeader(data.subarray(pos), data.length - pos);
    const raw = data.subarray(pos, pos + head.size);
    const payload = raw.subarray(head.header);
    result.push({
      name: head.name,
      data: payload,
      raw,
      children: CONTAINERS.has(head.name) ? parseBoxes(payload, depth + 1) : null,
    });
    pos += head.size;
  }
  return result;
}

function serialize(item) {
  if (item.children !== null) return box(item.name, concat(item.children.map(serialize)));
  if (item.raw !== null) return item.raw;
  return box(item.name, item.data);
}

function child(item, name) {
  const found = (item.children || []).find((c) => c.name === name);
  if (!found) throw new Error(`missing MP4 box: ${name}`);
  return found;
}

function findChild(item, name) {
  return (item.children || []).find((c) => c.name === name) || null;
}

function setData(item, data) {
  item.data = data;
  item.raw = null;
}

function writeInt(item, offset, width, value) {
  if (!(value >= 0) || (width === 4 && value >= 0xFFFFFFFF)) throw new Error("MP4 value out of range");
  const data = Uint8Array.from(item.data);
  data.set(width === 8 ? p64(value) : p32(value), offset);
  setData(item, data);
}

function readInt(data, offset, width) {
  return width === 8 ? u64(data, offset) : u32(data, offset);
}

function descriptor(data, start) {
  const tag = data[start];
  let pos = start + 1;
  let length = 0;
  for (let i = 0; i < 4; i++) {
    const value = data[pos++];
    length = length * 128 + (value & 0x7F);
    if (!(value & 0x80)) {
      if (pos + length > data.length) throw new Error("invalid MP4 descriptor");
      return { tag, body: pos, end: pos + length };
    }
  }
  throw new Error("invalid MP4 descriptor");
}

function descriptorBytes(tag, payload) {
  const length = payload.length;
  return concat([
    new Uint8Array([tag, 0x80 | (length >> 21), 0x80 | ((length >> 14) & 0x7F), 0x80 | ((length >> 7) & 0x7F), length & 0x7F]),
    payload,
  ]);
}

function tableCount(item, stride) {
  if (item.data.length < 8 || u32(item.data, 0) !== 0) throw new Error("bad MP4 table");
  const count = u32(item.data, 4);
  if (item.data.length !== 8 + count * stride || count > 5000000) throw new Error("bad MP4 table size");
  return count;
}

function headerFields(item) {
  const version1 = item.data[0] === 1;
  const isTkhd = item.name === "tkhd";
  const offset = isTkhd ? (version1 ? 28 : 20) : (version1 ? 24 : 16);
  const width = version1 ? 8 : 4;
  return { offset, width, duration: readInt(item.data, offset, width), scale: isTkhd ? 0 : u32(item.data, offset - 4) };
}

function obxCt(rateIndex) {
  const bits = [];
  const add = (value, width) => bits.push(value.toString(2).padStart(width, "0"));
  for (const [value, width] of [
    [5, 3], [0, 4], [1, 2], [rateIndex, 4], [0, 4], [0, 4], [0, 4],
    [2, 2], [0, 3], [0, 4], [0, 1], [0, 1], [0, 1], [2, 4], [5, 4],
  ]) add(value, width);
  let text = bits.join("").padEnd(Math.ceil(bits.join("").length / 8) * 8, "0") + "00000000";
  for (const a of [2, 5]) for (const [value, width] of [[3, 3], [a, 4], [0, 8], [0, 11], [0, 3]]) text += value.toString(2).padStart(width, "0");
  text += (7).toString(2).padStart(3, "0");
  text = text.padEnd(Math.ceil(text.length / 8) * 8, "0");
  const out = new Uint8Array(text.length / 8);
  for (let i = 0; i < out.length; i++) out[i] = parseInt(text.slice(i * 8, i * 8 + 8), 2);
  return out;
}

function obxDt(track) {
  const stsd = child(track, "stsd").data;
  if (!(stsd.length >= 44) || u32(stsd, 0) !== 0 || u32(stsd, 4) !== 1) throw new Error("bad audio stsd");
  const entry = stsd.subarray(8);
  if (u32(entry, 0) !== entry.length || String.fromCharCode(entry[4], entry[5], entry[6], entry[7]) !== "mp4a") throw new Error("not an mp4a track");
  if (entry[16] !== 0 || entry[17] !== 0 || entry[24] !== 0 || !(entry[25] === 1 || entry[25] === 2)) throw new Error("bad mp4a entry");
  const boxes = parseBoxes(entry.subarray(36));
  if (boxes.some((b) => b.name === "wave" || b.name === "sinf")) throw new Error("unsupported mp4a wrapper");
  const esds = boxes.filter((b) => b.name === "esds");
  if (esds.length !== 1 || u32(esds[0].data, 0) !== 0) throw new Error("bad esds");
  const es = esds[0].data;
  const decoder = descriptor(es, 4);
  if (decoder.tag !== 3 || es[decoder.body + 2] !== 0) throw new Error("bad es descriptor");
  const found = [];
  let pos = decoder.body + 3;
  while (pos < decoder.end) {
    const d = descriptor(es.subarray(0, decoder.end), pos);
    if (d.tag === 4) {
      if (d.end - d.body < 13 || es[d.body] !== 64) throw new Error("bad decoder config");
      let inner = d.body + 13;
      while (inner < d.end) {
        const g = descriptor(es.subarray(0, d.end), inner);
        if (g.tag === 5) found.push(es.subarray(g.body, g.end));
        inner = g.end;
      }
    }
    pos = d.end;
  }
  if (found.length !== 1) throw new Error("no audio specific config");
  const config = found[0];
  if (config.length < 2) throw new Error("bad audio specific config");
  const rateIndex = ((config[0] & 7) << 1) | (config[1] >> 7);
  if (config[0] >> 3 !== 2 || rateIndex >= AAC_RATES.length) throw new Error("bad audio object type");
  if (!(((config[1] >> 3) & 15) === 1 || ((config[1] >> 3) & 15) === 2) || (config[1] & 7) !== 0) throw new Error("bad audio sample rate");
  const bits = Array.from(config.subarray(2), (b) => b.toString(2).padStart(8, "0")).join("");
  if (bits.includes("1") && !/^01010110111001010*$/.test(bits)) throw new Error("unexpected audio config");
  return rateIndex;
}

function obxAt(track) {
  const isStsz = findChild(track, "stsz");
  const isStz2 = findChild(track, "stz2");
  const entry = isStsz || isStz2;
  if (!entry || (isStsz && isStz2)) throw new Error("bad sample size table");
  const data = entry.data;
  if (data.length < 12 || data[0] !== 0) throw new Error("bad sample size table");
  const count = u32(data, 8);
  if (!(count > 4 && count <= 5000000)) throw new Error("bad sample count");
  let values;
  if (entry.name === "stsz") {
    const uniform = u32(data, 4);
    if (data.length !== 12 + (uniform ? 0 : count * 4)) throw new Error("bad stsz size");
    values = Array.from({ length: count }, (_, i) => uniform || u32(data, 12 + 4 * i));
  } else {
    const width = data[7];
    if (!(width === 4 || width === 8 || width === 16) || data.length !== 12 + Math.ceil((count * width) / 8)) throw new Error("bad stz2 size");
    values = [];
    for (let i = 0; i < count; i++) {
      if (width === 4) values.push((data[12 + (i >> 1)] >> (i % 2 ? 0 : 4)) & 15);
      else if (width === 8) values.push(data[12 + i]);
      else values.push(u32(data, 12 + i * 2) & 0xFFFF);
    }
  }
  if (values.some((v) => !v)) throw new Error("empty sample");
  return { entry, values };
}

function obxRt(track, sizes, mdats) {
  const offsets = findChild(track, "stco") || findChild(track, "co64");
  if (!offsets || (findChild(track, "stco") && findChild(track, "co64"))) throw new Error("bad chunk offsets");
  const width = offsets.name === "stco" ? 4 : 8;
  const chunks = tableCount(offsets, width);
  const sc = child(track, "stsc");
  const runs = [];
  for (let i = 0; i < tableCount(sc, 12); i++) {
    runs.push([u32(sc.data, 8 + 12 * i), u32(sc.data, 12 + 12 * i), u32(sc.data, 16 + 12 * i)]);
  }
  if (!chunks || !runs.length || runs[0][0] !== 1 || runs[runs.length - 1][0] > chunks) throw new Error("bad stsc");
  runs.forEach(([first, per, desc], i) => {
    if (!(per > 0 && desc === 1 && (i === 0 || first > runs[i - 1][0]))) throw new Error("bad stsc entry");
  });
  let run = 0;
  let sampled = 0;
  const list = [];
  for (let index = 0; index < chunks; index++) {
    if (run + 1 < runs.length && runs[run + 1][0] <= index + 1) run++;
    const per = runs[run][1];
    const offset = readInt(offsets.data, 8 + index * width, width);
    if (sampled + per > sizes.length) throw new Error("chunk past sample table");
    let length = 0;
    for (let i = sampled; i < sampled + per; i++) length += sizes[i];
    if (!mdats.some((m) => offset >= m.at + m.width && offset + length <= m.at + m.size)) throw new Error("chunk outside mdat");
    list.push({ offset, first: sampled, count: per, length });
    sampled += per;
  }
  if (sampled !== sizes.length) throw new Error("sample count mismatch");
  return { offsets, sc, list };
}

/**
 * Patches one MP4 for a lossless TikTok upload. Returns a new Uint8Array.
 * `comment` lands in the movie metadata (the reference writes its watermark).
 */
export function patchMp4(input, comment = DEFAULT_COMMENT) {
  const data = input instanceof Uint8Array ? input : new Uint8Array(input);
  const tops = [];
  let pos = 0;
  while (pos < data.length) {
    const head = readHeader(data.subarray(pos, pos + 16), data.length - pos);
    if (tops.length >= MAX_BOXES || ["moof", "mfra", "sidx", "ssix"].includes(head.name)) throw new Error("fragmented or unsupported MP4");
    tops.push({ name: head.name, at: pos, size: head.size, width: head.header, zero: head.zero });
    pos += head.size;
  }
  const moovs = tops.filter((b) => b.name === "moov");
  const mdats = tops.filter((b) => b.name === "mdat");
  if (moovs.length !== 1 || !mdats.length || moovs[0].size > MAX_MOOV) throw new Error("unsupported MP4 layout");
  const moov = moovs[0];
  const root = parseBoxes(data.subarray(moov.at, moov.at + moov.size))[0];
  const check = (item) => {
    if (FORBIDDEN.has(item.name)) throw new Error(`unsupported MP4 box: ${item.name}`);
    for (const c of item.children || []) check(c);
  };
  check(root);
  const tracks = root.children.filter((x) => x.name === "trak");
  const handler = (track) => {
    const hdlr = child(child(track, "mdia"), "hdlr").data;
    return String.fromCharCode(hdlr[8], hdlr[9], hdlr[10], hdlr[11]);
  };
  const audio = tracks.filter((x) => handler(x) === "soun");
  if (!audio.length || !tracks.some((x) => handler(x) === "vide")) throw new Error("needs a video and an audio track");
  const ids = tracks.map((track) => {
    const t = child(track, "tkhd").data;
    return u32(t, t[0] === 1 ? 20 : 12);
  });
  if (ids.some((id) => !id) || new Set(ids).size !== ids.length) throw new Error("duplicate track ids");
  const g = audio[0];
  const minf = child(child(g, "mdia"), "minf");
  const dref = child(child(minf, "dinf"), "dref").data;
  const refs = parseBoxes(dref.subarray(8));
  if (u32(dref, 0) !== 0 || u32(dref, 4) !== refs.length || !refs.length) throw new Error("bad data reference");
  if (refs.some((r) => r.name !== "url " || u32(r.data, 0) !== 1)) throw new Error("unsupported data reference");

  const stbl = child(minf, "stbl");
  const sizeTable = obxAt(stbl);
  const sizesBox = sizeTable.entry;
  const sizes = sizeTable.values;
  const runs = obxRt(stbl, sizes, mdats);
  const tail = obxCt(obxDt(stbl));
  const last = sizes.length - 4;
  const existing = [];
  for (const chunk of runs.list) {
    let offset = chunk.offset;
    for (let index = chunk.first; index < chunk.first + chunk.count; index++) {
      if (index >= last) existing.push([offset, sizes[index]]);
      offset += sizes[index];
    }
  }
  if (existing.length !== 4) throw new Error("needs four audio tail samples");
  let inPlace = existing.every(([, length]) => length >= tail.length);
  if (inPlace) {
    for (const track of tracks) {
      if (track === g) continue;
      try {
        const otherStbl = child(child(child(track, "mdia"), "minf"), "stbl");
        const other = obxAt(otherStbl).values;
        const otherRuns = obxRt(otherStbl, other, mdats).list;
        if (existing.some(([a, length]) => otherRuns.some((b) => a < b.offset + b.length && b.offset < a + length))) inPlace = false;
      } catch {
        inPlace = false;
      }
    }
  }
  const edits = [];
  let extraMdat = null;
  if (inPlace) {
    for (const [offset, length] of existing) edits.push([offset, offset + length, concat([tail, new Uint8Array(length - tail.length)])]);
  } else {
    const kept = [];
    for (const chunk of runs.list) {
      const count = Math.min(chunk.count, Math.max(0, last - chunk.first));
      if (count) kept.push({ offset: chunk.offset, count });
    }
    kept.push({ offset: data.length + 8, count: 4 });
    const wide = runs.offsets.name === "co64" || kept.some((x) => x.offset > 0xFFFFFFFF);
    runs.offsets.name = wide ? "co64" : "stco";
    setData(runs.offsets, concat([
      p32s(0, kept.length),
      ...kept.map((x) => (wide ? p64 : p32)(x.offset)),
    ]));
    const groups = [];
    kept.forEach((item, index) => {
      if (!groups.length || groups[groups.length - 1][1] !== item.count) groups.push([index + 1, item.count, 1]);
    });
    setData(runs.sc, concat([p32s(0, groups.length), ...groups.map((gr) => p32s(...gr))]));
    sizesBox.name = "stsz";
    const newSizes = new Uint8Array(12 + 4 * sizes.length);
    newSizes.set(p32(sizes.length), 8);
    sizes.forEach((value, index) => newSizes.set(p32(value), 12 + 4 * index));
    // The four tail samples now live in the appended mdat.
    for (let index = last; index < sizes.length; index++) newSizes.set(p32(tail.length), 12 + 4 * index);
    setData(sizesBox, newSizes);
    extraMdat = box("mdat", concat([tail, tail, tail, tail]));
  }

  let udta = findChild(root, "udta");
  if (!udta) {
    udta = { name: "udta", data: new Uint8Array(0), raw: null, children: null };
    root.children.push(udta);
  }
  const hdlr = box("hdlr", concat([p32s(0, 0), ascii("mdir"), new Uint8Array(12), new Uint8Array(1)]));
  const commentBox = box("\u00a9cmt", box("data", concat([p32s(1, 0), utf8(comment)])));
  setData(udta, concat([udta.data, box("meta", concat([p32(0), hdlr, box("ilst", commentBox)]))]));

  edits.push([moov.at + 4, moov.at + 8, ascii("free")]);
  for (const item of tops) {
    if (item.zero) edits.push([item.at, item.at + 4, p32(item.size)]);
  }
  edits.sort((a, b) => a[0] - b[0]);
  const output = [];
  let cursor = 0;
  for (const [start, end, replacement] of edits) {
    if (start < cursor) throw new Error("overlapping MP4 edits");
    output.push(data.subarray(cursor, start), replacement);
    cursor = end;
  }
  output.push(data.subarray(cursor));
  if (extraMdat) output.push(extraMdat);
  output.push(serialize(root));
  return concat(output);
}
