fn main() {
    let path = std::env::args().nth(1).expect("usage: read_absproj <file.absproj>");
    let bytes = std::fs::read(&path).unwrap();
    let p = ruschtt_core::media::read_absproj(&bytes).expect("parse failed");
    println!("project_xml_len={}", p.project_xml.len());
    println!("manifest_title={}", p.manifest.get("title").and_then(|v| v.as_str()).unwrap_or(""));
    println!("entries={:?}", p.entries.keys().collect::<Vec<_>>());
}
