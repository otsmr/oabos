<?php

// The RSS feeds have no video length, so it is read once from the video page and kept.
// A video's length never changes; only live streams and premieres have none yet.
const DURATION_CACHE_DIR = __DIR__ . "/../data/cache/durations";

function valid_video_id($video_id) {
    return is_string($video_id) && preg_match('/^[a-zA-Z0-9_-]{11}$/', $video_id);
}

// Ids of talks from media.ccc.de: a UUID, or "import-…" for older ones. Never as short as a YouTube id.
function valid_talk_id($id) {
    return is_string($id) && preg_match('/^[a-zA-Z0-9._-]{12,64}$/', $id);
}

// What a talk has on top of a YouTube video, from the JSON a client sends; null when it is not usable
function read_talk($json, $thumbnail) {
    $talk = is_string($json) ? json_decode($json, true) : null;
    if (!is_array($talk)) return null;
    $text = fn($value, $length) => is_string($value) ? mb_substr($value, 0, $length) : "";
    $link = $text($talk["link"] ?? "", 500);
    $thumbnail = $text($thumbnail, 500);
    $tags = array_filter(is_array($talk["tags"] ?? null) ? $talk["tags"] : [], fn($tag) => is_string($tag) && $tag !== "");
    return [
        "event" => $text($talk["event"] ?? "", 300),
        "tags" => array_map(fn($tag) => mb_substr($tag, 0, 100), array_slice(array_values($tags), 0, 20)),
        "language" => $text($talk["language"] ?? "", 40),
        "link" => str_starts_with($link, "https://media.ccc.de/") ? $link : "https://media.ccc.de/",
        "thumbnail" => str_starts_with($thumbnail, "https://static.media.ccc.de/") ? $thumbnail : "",
    ];
}

// Seconds, or null when the length is not known (yet)
function cached_duration($video_id) {
    if (!valid_video_id($video_id)) return null;
    $file = DURATION_CACHE_DIR . "/$video_id";
    if (!is_file($file)) return null;
    $seconds = (int) @file_get_contents($file);
    return $seconds > 0 ? $seconds : null;
}

function format_duration($seconds) {
    $seconds = (int) $seconds;
    $hours = intdiv($seconds, 3600);
    $minutes = intdiv($seconds % 3600, 60);
    return $hours > 0
        ? sprintf("%d:%02d:%02d", $hours, $minutes, $seconds % 60)
        : sprintf("%d:%02d", $minutes, $seconds % 60);
}

// The length is in the page's microdata, about halfway through the page,
// so the download stops as soon as it shows up. Returns 0 for live streams and premieres.
function fetch_video_duration($video_id) {
    $context = stream_context_create([
        'http' => [
            'user_agent' => 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10.15; rv:101.0) Gecko/20100101 Firefox/101.0',
            'timeout' => 5,
            // Skips the cookie consent page YouTube shows to servers in the EU
            'header' => "Cookie: SOCS=CAI\r\nAccept-Language: de-DE,de;q=0.9\r\n",
        ]
    ]);
    $handle = @fopen("https://www.youtube.com/watch?v=$video_id", "r", false, $context);
    if ($handle === false) return null;

    $buffer = "";
    $read = 0;
    $seconds = null;
    while (!feof($handle) && $read < 3000000) {
        $chunk = fread($handle, 65536);
        if ($chunk === false || $chunk === "") break;
        $read += strlen($chunk);
        // A little of the previous chunk is kept, the match can span two chunks
        $buffer = substr($buffer, -200) . $chunk;

        if (preg_match('/itemprop="duration" content="PT(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?"/', $buffer, $matches)) {
            $seconds = (int) ($matches[1] ?? 0) * 3600 + (int) ($matches[2] ?? 0) * 60 + (int) ($matches[3] ?? 0);
            break;
        }
        if (preg_match('/"lengthSeconds":"(\d+)"/', $buffer, $matches)) {
            $seconds = (int) $matches[1];
            break;
        }
    }
    fclose($handle);
    return $seconds;
}

// Lengths of the given videos, downloading at most $max_downloads missing ones.
// Videos whose length could not be found are retried after six hours, so a blocked
// or unavailable video does not reach YouTube on every page view.
function video_durations($video_ids, $max_downloads) {
    if (!is_dir(DURATION_CACHE_DIR)) @mkdir(DURATION_CACHE_DIR, 0700, true);

    $durations = [];
    $downloads = 0;
    foreach ($video_ids as $video_id) {
        if (!valid_video_id($video_id) || array_key_exists($video_id, $durations)) continue;

        $seconds = cached_duration($video_id);
        $missing_marker = DURATION_CACHE_DIR . "/$video_id.missing";
        $recently_missing = is_file($missing_marker) && filemtime($missing_marker) > time() - 6 * 3600;

        if ($seconds === null && !$recently_missing && $downloads < $max_downloads) {
            $downloads++;
            $seconds = fetch_video_duration($video_id);
            if ($seconds > 0) {
                @file_put_contents(DURATION_CACHE_DIR . "/$video_id", (string) $seconds);
                @unlink($missing_marker);
            } else {
                $seconds = null;
                @touch($missing_marker);
            }
        }
        $durations[$video_id] = $seconds;
    }
    return $durations;
}
