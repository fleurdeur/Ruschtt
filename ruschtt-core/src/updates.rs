//! Update checking against Ruschtt's own GitHub releases
//! (the download path for updates; replaces any upstream endpoints).

pub const RELEASES_URL: &str = "https://github.com/fleurdeur/Ruschtt/releases";
pub const LATEST_API_URL: &str = "https://api.github.com/repos/fleurdeur/Ruschtt/releases/latest";
pub const REPO: &str = "fleurdeur/Ruschtt";

#[derive(Clone, Debug)]
pub struct ReleaseInfo {
    pub tag: String,
    pub version: (u32, u32, u32),
    pub apk_url: String,
    pub prerelease: bool,
}

/// Parse "v0.2.0" / "0.2.0" into (major, minor, patch).
pub fn parse_version(tag: &str) -> Option<(u32, u32, u32)> {
    let t = tag.trim().trim_start_matches('v');
    let mut it = t.split('.');
    let major: u32 = it.next()?.parse().ok()?;
    let minor: u32 = it.next()?.parse().ok()?;
    let patch: u32 = it.next()?.split('-').next()?.parse().ok()?;
    Some((major, minor, patch))
}

pub fn is_newer(current: (u32, u32, u32), latest: (u32, u32, u32)) -> bool {
    latest > current
}

/// Parse a GitHub latest-release JSON body. Prefers the universal APK asset.
pub fn parse_latest_release(json: &str) -> Option<ReleaseInfo> {
    let v: serde_json::Value = serde_json::from_str(json).ok()?;
    let tag = v.get("tag_name")?.as_str()?.to_string();
    let version = parse_version(&tag)?;
    let prerelease = v.get("prerelease").and_then(|p| p.as_bool()).unwrap_or(false);
    let mut universal: Option<String> = None;
    let mut fallback: Option<String> = None;
    if let Some(assets) = v.get("assets").and_then(|a| a.as_array()) {
        for a in assets {
            let name = a.get("name").and_then(|n| n.as_str()).unwrap_or("");
            let url = a.get("browser_download_url").and_then(|u| u.as_str()).unwrap_or("");
            if name.ends_with("-universal.apk") {
                universal = Some(url.to_string());
            } else if name.ends_with(".apk") && fallback.is_none() {
                fallback = Some(url.to_string());
            }
        }
    }
    Some(ReleaseInfo { tag, version, apk_url: universal.or(fallback).unwrap_or_default(), prerelease })
}

/// Fetch-free version compare: `fetch(url)` returns the response body.
pub fn check_latest<F: FnOnce(&str) -> Result<String, String>>(fetch: F, current: &str) -> Result<Option<ReleaseInfo>, String> {
    let body = fetch(LATEST_API_URL)?;
    let Some(info) = parse_latest_release(&body) else {
        return Err("unparseable release response".to_string());
    };
    let Some(cur) = parse_version(current) else {
        return Err("bad current version".to_string());
    };
    Ok(if is_newer(cur, info.version) { Some(info) } else { None })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn version_parsing() {
        assert_eq!(parse_version("v0.2.0"), Some((0, 2, 0)));
        assert_eq!(parse_version("1.10.3"), Some((1, 10, 3)));
        assert_eq!(parse_version("v2.0.0-rc1"), Some((2, 0, 0)));
        assert_eq!(parse_version("nightly"), None);
        assert!(is_newer((0, 1, 0), (0, 2, 0)));
        assert!(!is_newer((0, 2, 0), (0, 2, 0)));
        assert!(!is_newer((1, 0, 0), (0, 9, 9)));
    }

    #[test]
    fn parses_release_json() {
        let json = r#"{"tag_name":"v0.3.1","prerelease":false,"assets":[
            {"name":"Ruschtt-0.3.1-arm64-v8a.apk","browser_download_url":"https://example/arm.apk"},
            {"name":"Ruschtt-0.3.1-universal.apk","browser_download_url":"https://example/uni.apk"}]}"#;
        let info = parse_latest_release(json).unwrap();
        assert_eq!(info.version, (0, 3, 1));
        assert_eq!(info.apk_url, "https://example/uni.apk");
        let got = check_latest(|_url| Ok(json.to_string()), "0.2.0").unwrap();
        assert!(got.is_some());
        let none = check_latest(|_url| Ok(json.to_string()), "0.3.1").unwrap();
        assert!(none.is_none());
    }
}
