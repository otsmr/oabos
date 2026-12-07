<?php
require_once __DIR__ . "/image_cache.php";

$channel_id = (string) ($_GET["id"] ?? "");
if (!preg_match('/^UC[a-zA-Z0-9_-]{22}$/', $channel_id)) {
    http_response_code(404);
    die();
}

// The avatar URL is only published on the channel page, so it is looked up there once a week
serve_cached_image("avatars/$channel_id.jpg", function () use ($channel_id) {
    // The cookie skips the consent page YouTube shows to servers in the EU
    [$status, $html] = http_get("https://www.youtube.com/channel/$channel_id", "Cookie: SOCS=CAI\r\n");
    if ($status === 404) return false;
    if ($status !== 200) return null;

    // A page without avatar (layout change, consent page) counts as missing, so it is not fetched again right away
    if (!preg_match('/<meta property="og:image" content="([^"]+)"/', $html, $matches)) return false;
    $url = html_entity_decode($matches[1]);
    if (!preg_match('#^https://yt3\.(googleusercontent|ggpht)\.com/#', $url)) return false;

    // The URL takes any size; 176px is sharp enough for the largest avatar on a 3x screen
    return download_image(preg_replace('/=s\d+/', '=s176', $url));
}, 7 * 86400);
