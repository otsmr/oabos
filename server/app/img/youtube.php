<?php
require_once __DIR__ . "/image_cache.php";

$ytid = htmlentities((string) ($_GET["id"] ?? ""));
$ytid = preg_replace("/[^a-zA-Z0-9-_]+/", "", $ytid);

if ($ytid === "" || strlen($ytid) > 15) die();

// Thumbnails are refreshed daily, creators sometimes change them after the upload
serve_cached_image("thumbnails/$ytid.jpg", function () use ($ytid) {
    return download_image("https://img.youtube.com/vi/$ytid/mqdefault.jpg");
}, 86400, __DIR__ . "/placeholder.png");
