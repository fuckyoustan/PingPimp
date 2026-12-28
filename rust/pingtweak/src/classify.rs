//! Foreground app -> preset, by name. The manager app can add exact categories
//! (Play metadata the daemon cannot read) to `categories.conf`.

const GAME_PREFIXES: &[&str] = &[
    "com.tencent.ig",
    "com.pubg",
    "com.activision",
    "com.mobile.legends",
    "com.moonton",
    "com.garena",
    "com.supercell",
    "com.miHoYo",
    "com.HoYoverse",
    "com.epicgames",
    "com.riotgames",
];
const STREAMING_SUBSTR: &[&str] = &[
    "youtube",
    "netflix",
    "spotify",
    "twitch",
    "hotstar",
    "primevideo",
    "disney",
    "mxtech",
    "music",
    "video",
    "movie",
    "stream",
    "player",
    "anime",
    "iptv",
    "radio",
    "podcast",
    "vimeo",
    "dailymotion",
    "soundcloud",
    "deezer",
    "tidal",
    "crunchyroll",
    "bilibili",
    "iqiyi",
    "youku",
    "vidio",
    "wetv",
    "tving",
    "hulu",
    "peacock",
    "paramount",
    "jellyfin",
    "kodi",
    "shahid",
    "jiocinema",
    "zee5",
    "sonyliv",
    "catchplay",
    "sonara",
];
const STREAMING_TOKEN: &[&str] = &[
    "vlc",
    "tv",
    "hbo",
    "emby",
    "dazn",
    "plex",
    "viu",
    "nrk",
    "bbc",
    "itv",
];
const SOCIAL_SUBSTR: &[&str] = &[
    "whatsapp",
    "telegram",
    "instagram",
    "facebook",
    "twitter",
    "tiktok",
    "discord",
    "snapchat",
    "messenger",
    "threads",
    "reddit",
    "pinterest",
    "linkedin",
    "kakao",
    "wechat",
    "viber",
    "weibo",
    "bluesky",
    "mastodon",
    "tumblr",
    "sharechat",
    "douyin",
    "kuaishou",
    "xiaohongshu",
    "bereal",
    "zhihu",
    "social",
    "tencent.mm",
    "thoughtcrime.securesms",
    "entinygram",
];
const SOCIAL_TOKEN: &[&str] = &[
    "line",
    "vk",
    "imo",
    "zalo",
    "kik",
];
const BROWSING_SUBSTR: &[&str] = &[
    "chrome",
    "firefox",
    "browser",
    "opera",
    "brave",
    "duckduckgo",
    "vivaldi",
    "sbrowser",
];
const BROWSING_TOKEN: &[&str] = &[
    "edge",
    "kiwi",
    "via",
    "puffin",
];

pub fn classify(package: &str, categories: &str) -> &'static str {
    if package.is_empty() || package == "org.pingpimp" {
        return "default";
    }
    let exact = categories.lines().find_map(|l| l.split_once('=').filter(|(k, _)| *k == package).map(|p| p.1));
    if let Some(p) = exact.and_then(|v| crate::store::PRESETS.iter().find(|p| **p == v)) {
        return p;
    }
    if GAME_PREFIXES.iter().any(|p| package.starts_with(p)) {
        return "game";
    }
    let lower = package.to_lowercase();
    let tokens: Vec<&str> = lower.split(['.', '_', '-']).collect();
    let hit = |sub: &[&str], tok: &[&str]| {
        sub.iter().any(|s| lower.contains(s)) || tokens.iter().any(|t| tok.contains(t))
    };
    if hit(STREAMING_SUBSTR, STREAMING_TOKEN) {
        "streaming"
    } else if hit(SOCIAL_SUBSTR, SOCIAL_TOKEN) {
        "social"
    } else if hit(BROWSING_SUBSTR, BROWSING_TOKEN) {
        "browsing"
    } else {
        "default"
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn names_and_exact_categories() {
        assert_eq!(classify("com.tencent.ig", ""), "game");
        assert_eq!(classify("com.google.android.youtube", ""), "streaming");
        assert_eq!(classify("com.whatsapp", ""), "social");
        assert_eq!(classify("ua.entaytion.entinygram", ""), "social");
        assert_eq!(classify("com.sonara.app", ""), "streaming");
        assert_eq!(classify("com.android.chrome", ""), "browsing");
        assert_eq!(classify("com.example.notes", "com.example.notes=game\n"), "game");
        assert_eq!(classify("com.example.notes", "com.example.notes=rm -rf\n"), "default");
    }
}
