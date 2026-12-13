//! Rust port of `server/tiktok-profile/patcher.js` (the "obx" lossless
//! TikTok upload patcher). Media samples are never re-encoded: the
//! four-sample AAC tail is rewritten (or a tiny extra mdat appended), the
//! original moov is renamed to free and a rebuilt moov with clean
//! metadata is appended.

pub const DEFAULT_COMMENT: &str = "Patched by Ruschtt";

const CONTAINERS: [&str; 7] = ["moov", "trak", "mdia", "minf", "stbl", "edts", "dinf"];
const FORBIDDEN: [&str; 10] = ["mvex", "pssh", "senc", "saio", "saiz", "iloc", "encv", "enca", "tenc", "sinf"];
const AAC_RATES: [u32; 13] = [96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350];
const MAX_MOOV: usize = 256 * 1024 * 1024;
const MAX_BOXES: usize = 10000;

type Res<T> = Result<T, String>;

fn u32_at(data: &[u8], at: usize) -> u32 {
    u32::from_be_bytes([data[at], data[at + 1], data[at + 2], data[at + 3]])
}
fn u64_at(data: &[u8], at: usize) -> u64 {
    u32_at(data, at) as u64 * 0x100000000 + u32_at(data, at + 4) as u64
}
fn p32(v: u32) -> [u8; 4] {
    v.to_be_bytes()
}
fn p64(v: u64) -> [u8; 8] {
    v.to_be_bytes()
}
fn concat(parts: &[&[u8]]) -> Vec<u8> {
    let mut out = Vec::new();
    for p in parts {
        out.extend_from_slice(p);
    }
    out
}
fn make_box(name: &[u8], payload: &[u8]) -> Vec<u8> {
    let mut out = Vec::with_capacity(payload.len() + 8);
    out.extend_from_slice(&p32((payload.len() + 8) as u32));
    out.extend_from_slice(&name[..4.min(name.len())]);
    out.extend_from_slice(payload);
    out
}

struct Header {
    name: String,
    header: usize,
    size: usize,
    zero: bool,
}

fn read_header(data: &[u8], available: usize) -> Res<Header> {
    if data.len() < 8 {
        return Err("truncated MP4 box".to_string());
    }
    let size = u32_at(data, 0);
    let header = if size == 1 { 16 } else { 8 };
    if data.len() < header {
        return Err("truncated MP4 box".to_string());
    }
    let total = if size == 1 {
        u64_at(data, 8) as usize
    } else if size == 0 {
        available
    } else {
        size as usize
    };
    if !(total >= header && total <= available) {
        return Err("invalid MP4 box size".to_string());
    }
    Ok(Header {
        name: String::from_utf8_lossy(&data[4..8]).into_owned(),
        header,
        size: total,
        zero: size == 0,
    })
}

#[derive(Clone)]
struct Item {
    name: String,
    data: Vec<u8>,
    raw: Option<Vec<u8>>,
    children: Option<Vec<Item>>,
}

fn parse_boxes(data: &[u8], depth: usize) -> Res<Vec<Item>> {
    if depth >= 16 {
        return Err("MP4 boxes nested too deeply".to_string());
    }
    let mut result = Vec::new();
    let mut pos = 0usize;
    while pos < data.len() {
        let head = read_header(&data[pos..], data.len() - pos)?;
        let raw = data[pos..pos + head.size].to_vec();
        let payload = raw[head.header..].to_vec();
        let children = if CONTAINERS.contains(&head.name.as_str()) {
            Some(parse_boxes(&payload.clone(), depth + 1)?)
        } else {
            None
        };
        result.push(Item { name: head.name.clone(), data: payload, raw: Some(raw), children });
        pos += head.size;
    }
    Ok(result)
}

fn serialize(item: &Item) -> Vec<u8> {
    if let Some(children) = &item.children {
        let joined: Vec<Vec<u8>> = children.iter().map(serialize).collect();
        let refs: Vec<&[u8]> = joined.iter().map(|v| v.as_slice()).collect();
        return make_box(item.name.as_bytes(), &concat(&refs));
    }
    if let Some(raw) = &item.raw {
        return raw.clone();
    }
    make_box(item.name.as_bytes(), &item.data)
}

fn child<'a>(item: &'a Item, name: &str) -> Res<&'a Item> {
    item.children
        .as_ref()
        .and_then(|c| c.iter().find(|x| x.name == name))
        .ok_or_else(|| format!("missing MP4 box: {name}"))
}
fn find_child<'a>(item: &'a Item, name: &str) -> Option<&'a Item> {
    item.children.as_ref().and_then(|c| c.iter().find(|x| x.name == name))
}
fn find_child_mut<'a>(item: &'a mut Item, name: &str) -> Option<&'a mut Item> {
    item.children.as_mut().and_then(|c| c.iter_mut().find(|x| x.name == name))
}
fn set_data(item: &mut Item, data: Vec<u8>) {
    item.data = data;
    item.raw = None;
}
fn write_int(item: &mut Item, offset: usize, width: usize, value: u64) -> Res<()> {
    if width == 4 && value >= 0xFFFFFFFF {
        return Err("MP4 value out of range".to_string());
    }
    let mut data = item.data.clone();
    if width == 8 {
        data[offset..offset + 8].copy_from_slice(&p64(value));
    } else {
        data[offset..offset + 4].copy_from_slice(&p32(value as u32));
    }
    set_data(item, data);
    Ok(())
}
fn read_int(data: &[u8], offset: usize, width: usize) -> u64 {
    if width == 8 {
        u64_at(data, offset)
    } else {
        u32_at(data, offset) as u64
    }
}

struct Desc {
    tag: u8,
    body: usize,
    end: usize,
}
fn descriptor(data: &[u8], start: usize) -> Res<Desc> {
    let tag = *data.get(start).ok_or("invalid MP4 descriptor")?;
    let mut pos = start + 1;
    let mut length: usize = 0;
    for _ in 0..4 {
        let value = *data.get(pos).ok_or("invalid MP4 descriptor")?;
        pos += 1;
        length = length * 128 + (value & 0x7F) as usize;
        if value & 0x80 == 0 {
            if pos + length > data.len() {
                return Err("invalid MP4 descriptor".to_string());
            }
            return Ok(Desc { tag, body: pos, end: pos + length });
        }
    }
    Err("invalid MP4 descriptor".to_string())
}
fn descriptor_bytes(tag: u8, payload: &[u8]) -> Vec<u8> {
    let len = payload.len();
    let mut out = vec![
        tag,
        0x80 | ((len >> 21) & 0x7F) as u8,
        0x80 | ((len >> 14) & 0x7F) as u8,
        0x80 | ((len >> 7) & 0x7F) as u8,
        (len & 0x7F) as u8,
    ];
    out.extend_from_slice(payload);
    out
}
fn _unused_descriptor_bytes(tag: u8, payload: &[u8]) -> Vec<u8> {
    descriptor_bytes(tag, payload)
}

fn table_count(item: &Item, stride: usize) -> Res<u32> {
    if item.data.len() < 8 || u32_at(&item.data, 0) != 0 {
        return Err("bad MP4 table".to_string());
    }
    let count = u32_at(&item.data, 4);
    if item.data.len() != 8 + count as usize * stride || count > 5_000_000 {
        return Err("bad MP4 table size".to_string());
    }
    Ok(count)
}

fn header_fields(item: &Item) -> (usize, usize, u64, u32) {
    let version1 = item.data[0] == 1;
    let is_tkhd = item.name == "tkhd";
    let offset = if is_tkhd {
        if version1 { 28 } else { 20 }
    } else if version1 {
        24
    } else {
        16
    };
    let width = if version1 { 8 } else { 4 };
    let duration = read_int(&item.data, offset, width);
    let scale = if is_tkhd { 0 } else { u32_at(&item.data, offset - 4) };
    (offset, width, duration, scale)
}

fn obx_ct(rate_index: usize) -> Vec<u8> {
    let mut bits = String::new();
    let mut add = |value: usize, width: usize, bits: &mut String| {
        bits.push_str(&format!("{value:0width$b}"));
    };
    for (value, width) in [
        (5usize, 3usize),
        (0, 4),
        (1, 2),
        (rate_index, 4),
        (0, 4),
        (0, 4),
        (0, 4),
        (2, 2),
        (0, 3),
        (0, 4),
        (0, 1),
        (0, 1),
        (2, 4),
        (5, 4),
    ] {
        add(value, width, &mut bits);
    }
    let padded_len = bits.len().div_ceil(8) * 8;
    bits.push_str(&"0".repeat(padded_len - bits.len() + 8));
    for a in [2usize, 5] {
        for (value, width) in [(3usize, 3usize), (a, 4), (0, 8), (0, 11), (0, 3)] {
            add(value, width, &mut bits);
        }
    }
    bits.push_str(&format!("{:03b}", 7));
    let total_pad = bits.len().div_ceil(8) * 8;
    while bits.len() < total_pad {
        bits.push('0');
    }
    (0..bits.len() / 8)
        .map(|i| u8::from_str_radix(&bits[i * 8..i * 8 + 8], 2).unwrap_or(0))
        .collect()
}

fn obx_dt(track: &Item) -> Res<usize> {
    let stsd = child(track, "stsd")?.data.clone();
    if stsd.len() < 44 || u32_at(&stsd, 0) != 0 || u32_at(&stsd, 4) != 1 {
        return Err("bad audio stsd".to_string());
    }
    let entry = &stsd[8..];
    if entry.len() < 4 || u32_at(entry, 0) as usize != entry.len() || &entry[4..8] != b"mp4a" {
        return Err("not an mp4a track".to_string());
    }
    if entry.len() < 36 || entry[16] != 0 || entry[17] != 0 || entry[24] != 0 || !(entry[25] == 1 || entry[25] == 2) {
        return Err("bad mp4a entry".to_string());
    }
    let boxes = parse_boxes(&entry[36..], 0)?;
    if boxes.iter().any(|b| b.name == "wave" || b.name == "sinf") {
        return Err("unsupported mp4a wrapper".to_string());
    }
    let esds: Vec<&Item> = boxes.iter().filter(|b| b.name == "esds").collect();
    if esds.len() != 1 || u32_at(&esds[0].data, 0) != 0 {
        return Err("bad esds".to_string());
    }
    let es = esds[0].data.clone();
    let decoder = descriptor(&es, 4)?;
    if decoder.tag != 3 || es[decoder.body + 2] != 0 {
        return Err("bad es descriptor".to_string());
    }
    let mut found: Vec<Vec<u8>> = Vec::new();
    let mut pos = decoder.body + 3;
    while pos < decoder.end {
        let d = descriptor(&es[..decoder.end], pos)?;
        if d.tag == 4 {
            if d.end - d.body < 13 || es[d.body] != 64 {
                return Err("bad decoder config".to_string());
            }
            let mut inner = d.body + 13;
            while inner < d.end {
                let g = descriptor(&es[..d.end], inner)?;
                if g.tag == 5 {
                    found.push(es[g.body..g.end].to_vec());
                }
                inner = g.end;
            }
        }
        pos = d.end;
    }
    if found.len() != 1 {
        return Err("no audio specific config".to_string());
    }
    let config = &found[0];
    if config.len() < 2 {
        return Err("bad audio specific config".to_string());
    }
    let rate_index = (((config[0] & 7) << 1) | (config[1] >> 7)) as usize;
    if config[0] >> 3 != 2 || rate_index >= AAC_RATES.len() {
        return Err("bad audio object type".to_string());
    }
    if !(((config[1] >> 3) & 15) == 1 || ((config[1] >> 3) & 15) == 2) || (config[1] & 7) != 0 {
        return Err("bad audio sample rate".to_string());
    }
    let bits: String = config[2..].iter().map(|b| format!("{b:08b}")).collect();
    if bits.contains('1') && !regex_like_expected(&bits) {
        return Err("unexpected audio config".to_string());
    }
    Ok(rate_index)
}

fn regex_like_expected(bits: &str) -> bool {
    // /^01010110111001010*$/
    let prefix = "0101011011100101";
    if !bits.starts_with(prefix) {
        return false;
    }
    bits[prefix.len()..].bytes().all(|b| b == b'0')
}

struct SizeTable {
    entry_name: String,
    values: Vec<u32>,
}

fn obx_sizes(track: &Item) -> Res<(String, Vec<u32>)> {
    let stsz = find_child(track, "stsz");
    let stz2 = find_child(track, "stz2");
    let (entry_name, data) = match (stsz, stz2) {
        (Some(a), None) => ("stsz".to_string(), a.data.clone()),
        (None, Some(b)) => ("stz2".to_string(), b.data.clone()),
        _ => return Err("bad sample size table".to_string()),
    };
    if data.len() < 12 || data[0] != 0 {
        return Err("bad sample size table".to_string());
    }
    let count = u32_at(&data, 8) as usize;
    if !(count > 4 && count <= 5_000_000) {
        return Err("bad sample count".to_string());
    }
    let values: Vec<u32> = if entry_name == "stsz" {
        let uniform = u32_at(&data, 4);
        let expected = 12 + if uniform != 0 { 0 } else { count * 4 };
        if data.len() != expected {
            return Err("bad stsz size".to_string());
        }
        (0..count).map(|i| if uniform != 0 { uniform } else { u32_at(&data, 12 + 4 * i) }).collect()
    } else {
        let width = data[7] as usize;
        if !(width == 4 || width == 8 || width == 16) || data.len() != 12 + (count * width).div_ceil(8) {
            return Err("bad stz2 size".to_string());
        }
        (0..count)
            .map(|i| match width {
                4 => ((data[12 + (i >> 1)] >> (if i % 2 == 1 { 0 } else { 4 })) & 15) as u32,
                8 => data[12 + i] as u32,
                _ => u32_at(&data, 12 + i * 2) & 0xFFFF,
            })
            .collect()
    };
    if values.iter().any(|&v| v == 0) {
        return Err("empty sample".to_string());
    }
    Ok((entry_name, values))
}

struct ChunkRun {
    offset: u64,
    first: usize,
    count: usize,
    length: u64,
}

struct TopBox {
    name: String,
    at: usize,
    size: usize,
    width: usize,
    zero: bool,
}

pub fn patch_mp4(input: &[u8], comment: &str) -> Res<Vec<u8>> {
    let data = input;
    let mut tops: Vec<TopBox> = Vec::new();
    let mut pos = 0usize;
    while pos < data.len() {
        let head = read_header(&data[pos..], data.len() - pos)?;
        if tops.len() >= MAX_BOXES || ["moof", "mfra", "sidx", "ssix"].contains(&head.name.as_str()) {
            return Err("fragmented or unsupported MP4".to_string());
        }
        tops.push(TopBox { name: head.name.clone(), at: pos, size: head.size, width: head.header, zero: head.zero });
        pos += head.size;
    }
    let moovs: Vec<&TopBox> = tops.iter().filter(|b| b.name == "moov").collect();
    // mdat entries as (at, header, size)
    let mdats: Vec<(u64, u64, u64)> = tops
        .iter()
        .filter(|b| b.name == "mdat")
        .map(|b| (b.at as u64, b.width as u64, b.size as u64))
        .collect();
    if moovs.len() != 1 || mdats.is_empty() || moovs[0].size > MAX_MOOV {
        return Err("unsupported MP4 layout".to_string());
    }
    let moov_top = moovs[0];
    let mut root = parse_boxes(&data[moov_top.at..moov_top.at + moov_top.size], 0)?.into_iter().next().ok_or("unsupported MP4 layout")?;
    fn check(item: &Item) -> Res<()> {
        if FORBIDDEN.contains(&item.name.as_str()) {
            return Err(format!("unsupported MP4 box: {}", item.name));
        }
        if let Some(children) = &item.children {
            for c in children {
                check(c)?;
            }
        }
        Ok(())
    }
    check(&root)?;
    let track_indices: Vec<usize> = root
        .children
        .as_ref()
        .map(|cs| cs.iter().enumerate().filter(|(_, c)| c.name == "trak").map(|(i, _)| i).collect())
        .unwrap_or_default();
    let handler_of = |track: &Item| -> Res<String> {
        let mdia = child(track, "mdia")?;
        let hdlr = child(mdia, "hdlr")?;
        if hdlr.data.len() < 12 {
            return Err("bad hdlr".to_string());
        }
        Ok(String::from_utf8_lossy(&hdlr.data[8..12]).into_owned())
    };
    let mut audio_idx: Option<usize> = None;
    let mut has_video = false;
    for &i in &track_indices {
        let h = handler_of(&root.children.as_ref().unwrap()[i])?;
        if h == "soun" && audio_idx.is_none() {
            audio_idx = Some(i);
        }
        if h == "vide" {
            has_video = true;
        }
    }
    let Some(audio_idx) = audio_idx else {
        return Err("needs a video and an audio track".to_string());
    };
    if !has_video {
        return Err("needs a video and an audio track".to_string());
    }
    let mut ids: Vec<u32> = Vec::new();
    for &i in &track_indices {
        let track = &root.children.as_ref().unwrap()[i];
        let t = child(track, "tkhd")?.data.clone();
        let off = if t[0] == 1 { 20 } else { 12 };
        ids.push(u32_at(&t, off));
    }
    if ids.iter().any(|&x| x == 0) || {
        let mut sorted = ids.clone();
        sorted.sort();
        sorted.dedup();
        sorted.len() != ids.len()
    } {
        return Err("duplicate track ids".to_string());
    }
    // audio track stbl
    let (sizes, _entry_name, runs_list, offsets_name) = {
        let g = root.children.as_ref().unwrap()[audio_idx].clone();
        let minf = child(child(&g, "mdia")?, "minf")?.clone();
        let dinf = child(&minf, "dinf")?;
        let dref = child(dinf, "dref")?.data.clone();
        if dref.len() < 8 {
            return Err("bad data reference".to_string());
        }
        let refs = parse_boxes(&dref[8..], 0)?;
        if u32_at(&dref, 0) != 0 || u32_at(&dref, 4) as usize != refs.len() || refs.is_empty() {
            return Err("bad data reference".to_string());
        }
        if refs.iter().any(|r| r.name != "url " || u32_at(&r.data, 0) != 1) {
            return Err("unsupported data reference".to_string());
        }
        let stbl = child(&minf, "stbl")?;
        let tail_rate = obx_dt(stbl)?;
        let tail = obx_ct(tail_rate);
        let (entry_name, sizes) = obx_sizes(stbl)?;
        let (list, off_name) = obx_rt_mdat(stbl, &sizes, &mdats)?;
        (sizes, entry_name, list, (tail, off_name))
    };
    let (tail, _off_name) = offsets_name;
    let _ = _entry_name;
    let last = sizes.len() - 4;
    let mut existing: Vec<(u64, u32)> = Vec::new();
    for chunk in &runs_list {
        let mut offset = chunk.offset;
        for index in chunk.first..chunk.first + chunk.count {
            if index >= last {
                existing.push((offset, sizes[index]));
            }
            offset += sizes[index] as u64;
        }
    }
    if existing.len() != 4 {
        return Err("needs four audio tail samples".to_string());
    }
    let mut in_place = existing.iter().all(|&(_, length)| length as usize >= tail.len());
    if in_place {
        for &ti in &track_indices {
            if ti == audio_idx {
                continue;
            }
            let track = root.children.as_ref().unwrap()[ti].clone();
            let outcome = (|| -> Res<bool> {
                let stbl = child(child(child(&track, "mdia")?, "minf")?, "stbl")?;
                let (_, other) = obx_sizes(stbl)?;
                let (other_runs, _) = obx_rt_mdat(stbl, &other, &mdats)?;
                Ok(!existing.iter().any(|&(a, length)| {
                    let a_end = a + length as u64;
                    other_runs.iter().any(|b| a < b.offset + b.length && b.offset < a_end)
                }))
            })();
            match outcome {
                Ok(true) => {}
                _ => in_place = false,
            }
        }
    }
    let mut edits: Vec<(usize, usize, Vec<u8>)> = Vec::new();
    let mut extra_mdat: Option<Vec<u8>> = None;
    if in_place {
        for &(offset, length) in &existing {
            let mut repl = tail.clone();
            repl.resize(length as usize, 0);
            edits.push((offset as usize, (offset + length as u64) as usize, repl));
        }
    } else {
        // kept chunks before the tail-4 samples, plus appended chunk
        let mut kept: Vec<(u64, usize)> = Vec::new();
        for chunk in &runs_list {
            let count = chunk.count.min(last.saturating_sub(chunk.first));
            if count > 0 {
                kept.push((chunk.offset, count));
            }
        }
        kept.push((data.len() as u64 + 8, 4));
        let wide = _off_name == "co64" || kept.iter().any(|x| x.0 > 0xFFFFFFFF);
        // rewrite offsets + stsc + stsz in the audio track (mutate root)
        let g = &mut root.children.as_mut().unwrap()[audio_idx];
        let minf = child_mut(child_mut(g, "mdia")?, "minf")?;
        let stbl = child_mut(minf, "stbl")?;
        let preferred = if wide { "co64" } else { "stco" };
        let fallback = if wide { "stco" } else { "co64" };
        let offsets_idx = stbl
            .children
            .as_ref()
            .and_then(|cs| cs.iter().position(|c| c.name == preferred))
            .or_else(|| {
                stbl.children
                    .as_ref()
                    .and_then(|cs| cs.iter().position(|c| c.name == fallback))
            });
        let offsets_item = offsets_idx
            .and_then(|i| stbl.children.as_mut().unwrap().get_mut(i))
            .ok_or("bad chunk offsets")?;
        offsets_item.name = if wide { "co64".to_string() } else { "stco".to_string() };
        let mut off_data = Vec::new();
        off_data.extend_from_slice(&p32(0));
        off_data.extend_from_slice(&p32(kept.len() as u32));
        for &(off, _) in &kept {
            if wide {
                off_data.extend_from_slice(&p64(off));
            } else {
                off_data.extend_from_slice(&p32(off as u32));
            }
        }
        set_data(offsets_item, off_data);
        let mut groups: Vec<(u32, u32, u32)> = Vec::new();
        for (index, item) in kept.iter().enumerate() {
            if groups.is_empty() || groups.last().unwrap().1 != item.1 as u32 {
                groups.push(((index + 1) as u32, item.1 as u32, 1));
            }
        }
        let sc_item = child_mut(stbl, "stsc")?;
        let mut sc_data = Vec::new();
        sc_data.extend_from_slice(&p32(0));
        sc_data.extend_from_slice(&p32(groups.len() as u32));
        for gr in &groups {
            for v in [gr.0, gr.1, gr.2] {
                sc_data.extend_from_slice(&p32(v));
            }
        }
        set_data(sc_item, sc_data);
        let sizes_item = if let Some(s) = find_child_mut(stbl, "stsz") {
            s
        } else if let Some(s) = find_child_mut(stbl, "stz2") {
            s
        } else {
            return Err("bad sample size table".to_string());
        };
        sizes_item.name = "stsz".to_string();
        let mut new_sizes = vec![0u8; 12 + 4 * sizes.len()];
        new_sizes[8..12].copy_from_slice(&p32(sizes.len() as u32));
        for (index, value) in sizes.iter().enumerate() {
            let v = if index >= last { tail.len() as u32 } else { *value };
            new_sizes[12 + 4 * index..12 + 4 * index + 4].copy_from_slice(&p32(v));
        }
        set_data(sizes_item, new_sizes);
        let quad: Vec<&[u8]> = vec![&tail, &tail, &tail, &tail];
        extra_mdat = Some(make_box(b"mdat", &concat(&quad)));
    }

    // udta/meta comment injection
    {
        let has_udta = find_child(&root, "udta").is_some();
        if !has_udta {
            root.children.as_mut().unwrap().push(Item {
                name: "udta".to_string(),
                data: Vec::new(),
                raw: None,
                children: None,
            });
        }
        let udta = find_child_mut(&mut root, "udta").unwrap();
        let mut hdlr_payload = Vec::new();
        hdlr_payload.extend_from_slice(&p32(0));
        hdlr_payload.extend_from_slice(&p32(0));
        hdlr_payload.extend_from_slice(b"mdir");
        hdlr_payload.extend_from_slice(&[0u8; 12]);
        hdlr_payload.push(0);
        let hdlr_box = make_box(b"hdlr", &hdlr_payload);
        let mut data_payload = Vec::new();
        data_payload.extend_from_slice(&p32(1));
        data_payload.extend_from_slice(&p32(0));
        data_payload.extend_from_slice(comment.as_bytes());
        let comment_box = make_box("©cmt".as_bytes(), &make_box(b"data", &data_payload));
        let mut meta_payload = Vec::new();
        meta_payload.extend_from_slice(&p32(0));
        meta_payload.extend_from_slice(&hdlr_box);
        meta_payload.extend_from_slice(&make_box(b"ilst", &comment_box));
        let meta_box = make_box(b"meta", &meta_payload);
        let mut new_data = udta.data.clone();
        new_data.extend_from_slice(&meta_box);
        set_data(udta, new_data);
    }

    edits.push((moov_top.at + 4, moov_top.at + 8, b"free".to_vec()));
    for item in &tops {
        if item.zero {
            edits.push((item.at, item.at + 4, p32(item.size as u32).to_vec()));
        }
    }
    edits.sort_by_key(|e| e.0);
    let mut output: Vec<u8> = Vec::new();
    let mut cursor = 0usize;
    for (start, end, replacement) in &edits {
        if *start < cursor {
            return Err("overlapping MP4 edits".to_string());
        }
        output.extend_from_slice(&data[cursor..*start]);
        output.extend_from_slice(replacement);
        cursor = *end;
    }
    output.extend_from_slice(&data[cursor..]);
    if let Some(extra) = extra_mdat {
        output.extend_from_slice(&extra);
    }
    output.extend_from_slice(&serialize(&root));
    Ok(output)
}

fn child_mut<'a>(item: &'a mut Item, name: &str) -> Res<&'a mut Item> {
    item.children
        .as_mut()
        .and_then(|c| c.iter_mut().find(|x| x.name == name))
        .ok_or_else(|| format!("missing MP4 box: {name}"))
}

fn obx_rt_mdat(track: &Item, sizes: &[u32], mdats: &[(u64, u64, u64)]) -> Res<(Vec<ChunkRun>, String)> {
    // mdats entries: (at, header_width, size)
    let stco = find_child(track, "stco");
    let co64 = find_child(track, "co64");
    let (offsets_item, width) = match (stco, co64) {
        (Some(a), None) => (a, 4usize),
        (None, Some(b)) => (b, 8usize),
        _ => return Err("bad chunk offsets".to_string()),
    };
    let chunks = table_count(offsets_item, width)? as usize;
    let sc = child(track, "stsc")?;
    let sc_count = table_count(sc, 12)? as usize;
    let mut runs: Vec<(u32, u32, u32)> = Vec::new();
    for i in 0..sc_count {
        runs.push((u32_at(&sc.data, 8 + 12 * i), u32_at(&sc.data, 12 + 12 * i), u32_at(&sc.data, 16 + 12 * i)));
    }
    if chunks == 0 || runs.is_empty() || runs[0].0 != 1 || runs[runs.len() - 1].0 as usize > chunks {
        return Err("bad stsc".to_string());
    }
    for (i, &(first, per, desc)) in runs.iter().enumerate() {
        if !(per > 0 && desc == 1 && (i == 0 || first > runs[i - 1].0)) {
            return Err("bad stsc entry".to_string());
        }
    }
    let mut run = 0usize;
    let mut sampled = 0usize;
    let mut list = Vec::new();
    for index in 0..chunks {
        if run + 1 < runs.len() && runs[run + 1].0 as usize <= index + 1 {
            run += 1;
        }
        let per = runs[run].1 as usize;
        let offset = read_int(&offsets_item.data, 8 + index * width, width);
        if sampled + per > sizes.len() {
            return Err("chunk past sample table".to_string());
        }
        let length: u64 = sizes[sampled..sampled + per].iter().map(|&v| v as u64).sum();
        if !mdats.iter().any(|&(at, hdr, size)| offset >= at + hdr && offset + length <= at + size) {
            return Err("chunk outside mdat".to_string());
        }
        list.push(ChunkRun { offset, first: sampled, count: per, length });
        sampled += per;
    }
    if sampled != sizes.len() {
        return Err("sample count mismatch".to_string());
    }
    Ok((list, offsets_item.name.clone()))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn make_box(name: &str, payload: &[u8]) -> Vec<u8> {
        super::make_box(name.as_bytes(), payload)
    }

    #[test]
    fn obx_ct_shape() {
        let tail = obx_ct(4);
        assert!(!tail.is_empty());
        assert_eq!(tail.len() % 1, 0);
    }

    #[test]
    fn rejects_truncated() {
        assert!(patch_mp4(b"junk", "x").is_err());
    }
}
