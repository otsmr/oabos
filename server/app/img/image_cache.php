<?php
error_reporting(0);

// Images from Google are cached in data/cache so each one is downloaded once per $max_age,
// instead of on every page view.
const IMAGE_CACHE_DIR = __DIR__ . "/../data/cache";

// Returns [status code, body]; the status is 0 when the request itself failed (timeout, DNS)
function http_get($url, $extra_headers = "") {
    $context = stream_context_create([
        'http' => [
            'user_agent' => 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10.15; rv:101.0) Gecko/20100101 Firefox/101.0',
            'timeout' => 5,
            'ignore_errors' => true,
            'header' => $extra_headers
        ]
    ]);
    $body = @file_get_contents($url, false, $context);
    $headers = function_exists('http_get_last_response_headers') ? (http_get_last_response_headers() ?? []) : ($http_response_header ?? []);

    // The last status line wins when redirects were followed
    $status = 0;
    foreach ($headers as $header) {
        if (preg_match('#^HTTP/\S+\s+(\d{3})#', $header, $matches)) $status = (int) $matches[1];
    }
    return [$body === false ? 0 : $status, (string) $body];
}

// Returns the image, false when it does not exist, or null when the download should be retried soon
function download_image($url) {
    [$status, $data] = http_get($url);
    if ($status === 404 || $status === 410) return false;
    if ($status !== 200) return null;

    $info = @getimagesizefromstring($data);
    if ($info === false || !in_array($info['mime'], ['image/jpeg', 'image/png', 'image/webp'], true)) return false;
    return $data;
}

function send_image($data, $browser_max_age) {
    $info = getimagesizefromstring($data);
    header("Content-Type: " . $info['mime']);
    header("Content-Length: " . strlen($data));
    header($browser_max_age > 0 ? "Cache-Control: public, max-age=$browser_max_age" : "Cache-Control: no-store");
    echo $data;
    exit;
}

// Serves $key from the cache while it is younger than $max_age, otherwise calls $download
// (see download_image for its return values). When a refresh fails the old copy is kept.
// Images that do not exist are remembered for an hour, so they do not reach Google on every
// request; other failures (timeouts, rate limits) are retried with the next request.
function serve_cached_image($key, $download, $max_age, $fallback = null) {
    $file = IMAGE_CACHE_DIR . "/$key";
    $missing_marker = "$file.missing";
    $dir = dirname($file);
    if (!is_dir($dir)) @mkdir($dir, 0700, true);

    $fresh = is_file($file) && filemtime($file) > time() - $max_age;
    $recently_missing = is_file($missing_marker) && filemtime($missing_marker) > time() - 3600;
    $retry_soon = false;
    $data = null;

    if (!$fresh && !$recently_missing) {
        $data = $download();
        if (is_string($data)) {
            // Write and rename, so parallel requests never read a half-written file
            $tmp = "$file." . getmypid() . ".tmp";
            if (@file_put_contents($tmp, $data) === false || !@rename($tmp, $file)) @unlink($tmp);
            @unlink($missing_marker);
        } elseif ($data === false) {
            touch($missing_marker);
        } else {
            $retry_soon = true;
        }
    }

    // Images nobody asked for in three months (old videos, removed channels) are deleted now and then
    if (mt_rand(1, 200) === 1) {
        foreach (glob("$dir/*") ?: [] as $old) {
            if (filemtime($old) < time() - 90 * 86400) @unlink($old);
        }
    }

    // A fresh download is sent even when the cache could not be written
    if (is_string($data)) send_image($data, 6 * 3600);
    if (is_file($file)) send_image(file_get_contents($file), 6 * 3600);
    if ($fallback !== null) send_image(file_get_contents($fallback), $retry_soon ? 0 : 300);

    http_response_code(404);
    exit;
}
