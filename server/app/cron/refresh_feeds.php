<?php

// Downloads the RSS feeds of all subscribed channels, so the feed is up to date
// without someone visiting the page first. Run by cron in the container (see Dockerfile):
//   php cron/refresh_feeds.php

if (PHP_SAPI !== "cli") {
    http_response_code(404);
    die();
}

require_once __DIR__ . "/../api/feed.php";

$cache = new Cache();
$done = [];
$failed = [];

foreach (glob(__DIR__ . "/../data/user/*/feed.json") ?: [] as $feed_file) {
    $yt_abos = @json_decode(file_get_contents($feed_file));
    if (!is_array($yt_abos)) continue;

    $legacy_feed = load_legacy_feed($cache, $yt_abos);
    foreach ($yt_abos as $yt_abo) {
        if (!isset($yt_abo->url)) continue;

        // Channel caches are shared, so every channel is downloaded once
        $cache_id = channel_cache_id($yt_abo->url);
        if (isset($done[$cache_id])) continue;
        $done[$cache_id] = true;

        // Channels downloaded by a visit in the last 30 minutes are skipped
        $channel = load_channel_feed($yt_abo, $cache, $legacy_feed, true);
        if ($channel["failed"]) {
            $failed[] = [$yt_abo, $legacy_feed];
        }
    }
}

// YouTube times out now and then, failed channels get one more try a bit later
$failed_count = 0;
if ($failed) {
    sleep(30);
    foreach ($failed as [$yt_abo, $legacy_feed]) {
        if (load_channel_feed($yt_abo, $cache, $legacy_feed, true)["failed"]) {
            $failed_count++;
            fwrite(STDERR, "Download failed: {$yt_abo->url}\n");
        }
    }
}

echo date("c") . " refresh_feeds: " . count($done) . " channels, $failed_count failed\n";
