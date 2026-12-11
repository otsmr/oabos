<?php

require_once __DIR__ . "/cache.php";
require_once __DIR__ . "/db.php";

// Older versions cached the whole sorted feed under one key for all subscriptions,
// sometimes as a JSON object. It seeds channel caches on first use.
function load_legacy_feed($cache, $yt_abos) {
    $legacy_feed = $cache->load(md5(json_encode($yt_abos)));
    return is_array($legacy_feed) || is_object($legacy_feed) ? (array) $legacy_feed : [];
}

// Channel caches are shared by every account subscribed to the same feed URL
function channel_cache_id($feed_url) {
    return md5('channel:' . $feed_url);
}

// The feed URL subscriptions use; older ones used the ?user= form of the same channel
function canonical_feed_url($youtube_id) {
    return "https://www.youtube.com/feeds/videos.xml?channel_id=$youtube_id";
}

function youtube_channel_id($yt_abo) {
    return preg_match('/channel_id=(UC[a-zA-Z0-9_-]{22})/', (string) $yt_abo->url, $matches) ? $matches[1] : null;
}

// Returns all videos ever seen of a channel. Videos are never removed from the cache,
// downloads only add new ones and update the known ones, so the feed builds up over time.
// With $download the RSS feed is fetched when the cache is missing or expired (always with $force),
// otherwise only the cache is read and "stale" tells whether a download is due.
function load_channel_feed($yt_abo, $cache, $legacy_feed, $download, $force = false) {
    $channel_name = trim((string) $yt_abo->name);
    // Subscription changes must not invalidate other channels' video history.
    $cacheID = channel_cache_id($yt_abo->url);
    $cached_channel = $cache->load($cacheID);
    $has_channel_cache = is_array($cached_channel);

    if (!$has_channel_cache) {
        $cached_channel = array_values(array_filter($legacy_feed, function ($item) use ($channel_name) {
            return isset($item->channel) && $item->channel === $channel_name;
        }));
    }

    $channel_by_id = [];
    foreach ($cached_channel as $item) {
        if (isset($item->id)) {
            $channel_by_id[$item->id] = (array) $item;
        }
    }

    // Caches written before descriptions were stored are downloaded again right away
    $missing_details = $has_channel_cache && !empty($cached_channel) && !array_filter($cached_channel, function ($item) {
        return isset($item->description);
    });
    $stale = $force || !$has_channel_cache || $missing_details || $cache->is_expired($cacheID);
    $download_succeeded = false;
    $youtube_id = null;
    if ($download && $stale) {
        $context = stream_context_create([
            'http' => [
                'user_agent' => 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10.15; rv:101.0) Gecko/20100101 Firefox/101.0',
                'timeout' => 2
            ]
        ]);
        $data = @file_get_contents($yt_abo->url, false, $context);
        // Connections to YouTube time out now and then; a second attempt usually works
        if ($data === false) {
            $data = @file_get_contents($yt_abo->url, false, $context);
        }

        if ($data !== false) {
            $data = str_replace(
                ["<media:group>", "</media:group>", "<media:thumbnail", "<media:description>", "</media:description>", "<media:community>", "</media:community>", "<media:statistics"],
                ["<mediagroup>", "</mediagroup>", "<mediathumbnail", "<mediadescription>", "</mediadescription>", "<mediacommunity>", "</mediacommunity>", "<mediastatistics"],
                $data
            );
            $xml_data = @simplexml_load_string($data);

            if ($xml_data !== false && $xml_data->getName() === 'feed') {
                $download_succeeded = true;
                if (preg_match('#<link rel="alternate" href="https://www\.youtube\.com/channel/(UC[a-zA-Z0-9_-]{22})"#', $data, $matches)) {
                    $youtube_id = $matches[1];
                }
                foreach ($xml_data->entry as $video) {
                    $link = (string) $video->link["href"];
                    parse_str((string) parse_url($link, PHP_URL_QUERY), $query);
                    $video_id = $query['v'] ?? '';
                    $published = (string) $video->published;
                    if (!is_string($video_id) || $video_id === '' || strtotime($published) === false) {
                        continue;
                    }

                    $channel_by_id[$video_id] = [
                        "id" => $video_id,
                        "channel" => $channel_name,
                        "title" => (string) $video->title,
                        "link" => $link,
                        "img" => "/img/youtube.php?id=$video_id",
                        "date" => $published,
                        "description" => (string) $video->mediagroup->mediadescription,
                        "views" => (int) $video->mediagroup->mediacommunity->mediastatistics["views"],
                    ];
                }
            }
        }
    }

    $channel_feed = array_values($channel_by_id);

    // Failed downloads and invalid XML leave the last good cache untouched.
    // Expired channels retry next request.
    if ($download_succeeded) {
        if (!$has_channel_cache || json_encode($channel_feed) !== json_encode($cached_channel)) {
            $cache->update($cacheID, $channel_feed);
        } else {
            $cache->touch($cacheID);
        }
        // A subscription with an old ?user= URL also fills the cache under the channel id,
        // the one everybody else subscribed to this channel reads. Merged, so no video gets lost there.
        $canonical_cache_id = $youtube_id !== null ? channel_cache_id(canonical_feed_url($youtube_id)) : null;
        if ($canonical_cache_id !== null && $canonical_cache_id !== $cacheID) {
            $canonical_channel = $cache->load($canonical_cache_id);
            $merged = [];
            foreach (array_merge(is_array($canonical_channel) ? $canonical_channel : [], $channel_feed) as $item) {
                $item = (array) $item;
                if (isset($item['id'])) $merged[$item['id']] = $item;
            }
            $cache->update($canonical_cache_id, array_values($merged));
        }
    }

    $video_channel_id = $youtube_id ?? youtube_channel_id($yt_abo);
    $videos = [];
    foreach ($channel_feed as $item) {
        $item['channel'] = $channel_name;
        $item['channel_id'] = (string) $yt_abo->id;
        if ($video_channel_id !== null) $item['youtube_id'] = $video_channel_id;
        $videos[] = (object) $item;
    }

    return [
        "videos" => $videos,
        "stale" => $stale && !$download_succeeded,
        "failed" => $download && $stale && !$download_succeeded,
        // YouTube channel id from the downloaded feed, null without a download
        "youtube_id" => $youtube_id,
    ];
}

// A channel nobody here has to be subscribed to, e.g. from the explore view.
// It shares the cache with subscriptions of the same channel.
function youtube_channel_abo($youtube_id, $name = "") {
    if (!preg_match('/^UC[a-zA-Z0-9_-]{22}$/', (string) $youtube_id)) {
        return null;
    }
    return (object) [
        "id" => "",
        "name" => (string) $name,
        "url" => "https://www.youtube.com/feeds/videos.xml?channel_id=$youtube_id",
    ];
}

// Description and views of a cached video, loaded by the player when it opens the video
function find_cached_video($yt_abo, $video_id) {
    $channel = load_channel_feed($yt_abo, new Cache(), [], false);
    foreach ($channel["videos"] as $video) {
        if ($video->id === $video_id) {
            return $video;
        }
    }
    return null;
}

// Newest first; videos with the same date by id, so pages have a fixed order (main.js compares the same way)
function sort_feed($videos) {
    usort($videos, function ($a, $b) {
        return strtotime($b->date) <=> strtotime($a->date) ?: strcmp($b->id, $a->id);
    });
    return $videos;
}

// The feed is shown in pages, main.js loads the next one when the end comes near
const FEED_PAGE_SIZE = 60;

// The next page of a sorted feed after $before ["date" => unix time, "id" => video id], from the start without it
function feed_page($videos, $before = null) {
    if ($before !== null) {
        $videos = array_values(array_filter($videos, function ($video) use ($before) {
            $date = (int) strtotime($video->date);
            return $date < $before["date"] || ($date === $before["date"] && strcmp($video->id, $before["id"]) < 0);
        }));
    }
    $page = array_slice($videos, 0, FEED_PAGE_SIZE);
    $last = end($page);
    return [
        "videos" => $page,
        // Where the next page starts, null when this one is the last
        "cursor" => count($videos) > FEED_PAGE_SIZE ? ["date" => (int) strtotime($last->date), "id" => $last->id] : null,
    ];
}

// Videos per subscription, so the page can show the full count before everything is loaded
function unwatched_feed(array $videos, array $watched): array {
    return array_values(array_filter($videos, fn($video) => !isset($watched[$video->id])));
}

function feed_channel_counts($videos) {
    $counts = [];
    foreach ($videos as $video) {
        $counts[$video->channel_id] = ($counts[$video->channel_id] ?? 0) + 1;
    }
    return (object) $counts;
}

// Merges all subscriptions into one feed, newest first.
// Without $download it only reads caches and lists the channels that still need a download.
function build_feed($yt_abos, $download) {
    $cache = new Cache();
    $legacy_feed = load_legacy_feed($cache, $yt_abos);

    $feed_by_id = [];
    $stale_channel_ids = [];
    foreach ($yt_abos as $yt_abo) {
        $channel = load_channel_feed($yt_abo, $cache, $legacy_feed, $download);
        foreach ($channel["videos"] as $video) {
            $feed_by_id[$video->id] = $video;
        }
        if ($channel["stale"]) {
            $stale_channel_ids[] = (string) $yt_abo->id;
        }
    }

    return [
        "videos" => sort_feed(array_values($feed_by_id)),
        "stale_channel_ids" => $stale_channel_ids,
    ];
}
