<?php

require_once __DIR__ . "/auth.php";
$odmin = $odmin ?? new \ODMIN\OAuth();
require_once __DIR__ . "/db.php";

$odmin->init_session_from_cookie();

if (!$odmin->is_logged_in() || !isset($_POST["type"]) || !\ODMIN\OAuth::is_same_origin()) die();

$db = new DB($odmin->session->user_id);

function getRandID($l = 9, $c = "1234567890", $u = FALSE) {
    for ($s = '', $i = 0, $z = strlen($c)-1; $i < $l; $x = rand(0,$z), $s .= $c[$x], $i++);
    return $s;
}

function fetch_channel_details_from_feed($channel_id) {
    $feed_url = "https://www.youtube.com/feeds/videos.xml?channel_id=$channel_id";
    $options = [
        'http' => [
            'user_agent' => 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10.15; rv:101.0) Gecko/20100101 Firefox/101.0',
            'timeout' => 5
        ]
    ];
    $context = stream_context_create($options);
    $feed_content = @file_get_contents($feed_url, false, $context);
    if (!$feed_content) {
        return [
            'id' => $channel_id,
            'name' => 'Kanal ' . substr($channel_id, 0, 6)
        ];
    }
    
    $channel_name = '';
    if (preg_match('/<title>([^<]+)<\/title>/i', $feed_content, $matches)) {
        $channel_name = html_entity_decode($matches[1]);
    }
    
    return [
        'id' => $channel_id,
        'name' => !empty($channel_name) ? trim($channel_name) : 'Kanal ' . substr($channel_id, 0, 6)
    ];
}

function resolve_youtube_channel($url) {
    $url = trim($url);
    
    // 1. Check if we can parse the channel ID directly from the URL to avoid loading HTML
    if (preg_match('/^(UC[a-zA-Z0-9_-]{22})$/', $url, $matches)) {
        return fetch_channel_details_from_feed($matches[1]);
    }
    if (preg_match('/youtube\.com\/channel\/(UC[a-zA-Z0-9_-]{22})/i', $url, $matches)) {
        return fetch_channel_details_from_feed($matches[1]);
    }
    if (preg_match('/youtube\.com\/feeds\/videos\.xml\?channel_id=(UC[a-zA-Z0-9_-]{22})/i', $url, $matches)) {
        return fetch_channel_details_from_feed($matches[1]);
    }
    
    // 2. Fetch the URL content; only YouTube is asked, anything else would let users
    // make the server request internal addresses or read local files (file://, php://)
    if (!preg_match('#^https?://#i', $url)) $url = "https://$url";
    $host = strtolower((string) parse_url($url, PHP_URL_HOST));
    if (!in_array($host, ["youtube.com", "www.youtube.com", "m.youtube.com", "youtu.be"], true)) {
        return null;
    }

    $options = [
        'http' => [
            'user_agent' => 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10.15; rv:101.0) Gecko/20100101 Firefox/101.0',
            'timeout' => 5
        ]
    ];
    $context = stream_context_create($options);
    $html = @file_get_contents($url, false, $context);
    if (!$html) {
        return null;
    }
    
    // 3. Extract Channel ID from HTML
    $channel_id = null;
    if (preg_match('/<link rel="canonical" href="https:\/\/www\.youtube\.com\/channel\/(UC[a-zA-Z0-9_-]{22})"/i', $html, $matches)) {
        $channel_id = $matches[1];
    }
    if (!$channel_id && preg_match('/<meta property="og:url" content="https:\/\/www\.youtube\.com\/channel\/(UC[a-zA-Z0-9_-]{22})"/i', $html, $matches)) {
        $channel_id = $matches[1];
    }
    if (!$channel_id && preg_match('/youtube\.com\/feeds\/videos\.xml\?channel_id=(UC[a-zA-Z0-9_-]{22})/', $html, $matches)) {
        $channel_id = $matches[1];
    }
    if (!$channel_id && preg_match('/"externalChannelId"\s*:\s*"(UC[a-zA-Z0-9_-]{22})"/i', $html, $matches)) {
        $channel_id = $matches[1];
    }
    if (!$channel_id && preg_match('/"channelId"\s*:\s*"(UC[a-zA-Z0-9_-]{22})"/i', $html, $matches)) {
        $channel_id = $matches[1];
    }
    if (!$channel_id && preg_match('/itemprop="channelId"\s+content="(UC[a-zA-Z0-9_-]{22})"/i', $html, $matches)) {
        $channel_id = $matches[1];
    }
    
    if (!$channel_id) {
        return null;
    }
    
    // 4. Extract Channel Name from HTML
    $channel_name = "";
    if (preg_match('/<link itemprop="name" content="([^"]+)"/i', $html, $matches)) {
        $channel_name = html_entity_decode($matches[1]);
    }
    
    if (empty($channel_name)) {
        return fetch_channel_details_from_feed($channel_id);
    }
    
    return [
        'id' => $channel_id,
        'name' => trim($channel_name)
    ];
}

switch ((string) $_POST["type"]) {

    case "remove":

        $data = $db->get_content();

        $new = [];

        foreach ($data as $key => $item) {
            if($item->id != (string) $_POST["id"])
                array_push($new, $item);
        }

        $db->update_content($new);

        break;

    case "add":

        if (isset($_POST["url"])) {
            $youtube_url = (string) $_POST["url"];
            $resolved = resolve_youtube_channel($youtube_url);
            
            if (!$resolved) {
                die(json_encode([
                    "error" => "Kanal oder Video konnte nicht gefunden werden. Bitte überprüfe die URL."
                ]));
            }
            
            $name = $resolved['name'];
            $channel_id = $resolved['id'];
        } else {
            $name = htmlentities((string) $_POST["name"]);
            $channel_id = htmlentities((string) $_POST["id"]);
        }

        $url = "https://www.youtube.com/feeds/videos.xml?channel_id=$channel_id";

        $options = [
            'http' => [
                'user_agent' => 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10.15; rv:101.0) Gecko/20100101 Firefox/101.0',
                'timeout' => 5
            ]
        ];
        $context = stream_context_create($options);
        $content = @file_get_contents($url, false, $context);

        if (!$content) die(json_encode([
            "error" => "Kanal-Feed nicht gefunden."
        ]));

        $data = $db->get_content();

        foreach ($data as $item) {
            if ($item->url === $url) {
                die(json_encode([
                    "error" => "Dieser Kanal ist bereits abonniert."
                ]));
            }
        }

        $subscription = [
            "id" => getRandID(15),
            "name" => $name,
            "url" => $url
        ];
        array_push($data, $subscription);

        $db->update_content($data);

        // The explore view adds the channel to the page without reloading it
        require_once __DIR__ . "/view.php";
        die(json_encode([
            "subscription" => channel_info((object) $subscription)
        ]));

    case "save_progress":
        if (isset($_POST["video_id"]) && isset($_POST["time"]) && isset($_POST["duration"]) && isset($_POST["percentage"])) {
            $video_id = (string) $_POST["video_id"];
            $time = (float) $_POST["time"];
            $duration = (float) $_POST["duration"];
            $percentage = (float) $_POST["percentage"];
            
            $db->save_watch_progress($video_id, $time, $duration, $percentage);
            die(json_encode(["ok" => true]));
        }
        die(json_encode(["error" => "Fehlende Parameter"]));
        break;

    case "get_progress":
        $progress = $db->get_watch_progress();
        die(json_encode($progress));
        break;

    case "get_watched":
        die(json_encode(["ids" => array_map("strval", array_keys($db->get_watched()))]));

    case "mark_watched":
        require_once __DIR__ . "/duration.php";
        $ids = explode(",", (string) ($_POST["ids"] ?? ""));
        if (count($ids) > 500 || count(array_filter($ids, "valid_video_id")) !== count($ids)) {
            if (defined('OABOS_APP_API')) app_reply(["error" => "Invalid video list."], 400);
            http_response_code(400);
            die(json_encode(["error" => "Ungültige Videoliste."]));
        }
        $db->mark_watched($ids);
        die(json_encode(["ok" => true]));

    // Downloads one subscription's feed (when stale or forced) and returns its newest rendered cards.
    // main.js calls this per channel in parallel after the page has rendered the cached feed.
    // An RSS feed holds the newest 15 videos, older ones are on the page already.
    case "channel_feed":
        require_once __DIR__ . "/feed.php";
        require_once __DIR__ . "/view.php";

        $yt_abos = $db->get_content() ?: [];
        foreach ($yt_abos as $yt_abo) {
            if ((string) $yt_abo->id !== (string) ($_POST["id"] ?? "")) continue;

            $cache = new Cache();
            $channel = load_channel_feed($yt_abo, $cache, load_legacy_feed($cache, $yt_abos), true, isset($_POST["force"]));

            // Old ?user= subscriptions move to the channel id URL, so they share the cache
            // with everybody else and get an avatar. Skipped when that URL is subscribed already.
            if ($channel["youtube_id"] !== null && youtube_channel_id($yt_abo) === null) {
                $canonical_url = canonical_feed_url($channel["youtube_id"]);
                $subscribed = array_filter($yt_abos, function ($other) use ($canonical_url) {
                    return $other->url === $canonical_url;
                });
                if (!$subscribed) {
                    $yt_abo->url = $canonical_url;
                    $db->update_content($yt_abos);
                }
            }
            $avatar_url = channel_avatar_url($yt_abo);
            if (defined('OABOS_APP_API')) app_reply([
                'failed' => $channel['failed'], 'count' => count($channel['videos']),
                'videos' => array_map('app_video', array_slice(sort_feed($channel['videos']), 0, 15)),
            ]);
            $videos = unwatched_feed($channel['videos'], $db->get_watched());
            die(json_encode([
                "failed" => $channel["failed"],
                "count" => count($videos),
                "videos" => array_map(function ($video) use ($avatar_url) {
                    return [
                        "id" => $video->id,
                        "date" => (int) strtotime($video->date),
                        "html" => render_video_card($video, $avatar_url),
                    ];
                }, array_slice(sort_feed($videos), 0, 15)),
            ]));
        }
        die(json_encode([
            "error" => "Kanal nicht gefunden."
        ]));
        break;

    // The next page of the feed for some subscriptions (the current view), only from the caches
    case "feed_page":
        require_once __DIR__ . "/feed.php";
        require_once __DIR__ . "/view.php";

        $channel_ids = array_flip(explode(",", (string) ($_POST["channels"] ?? "")));
        $yt_abos = array_values(array_filter($db->get_content() ?: [], function ($yt_abo) use ($channel_ids) {
            return isset($channel_ids[(string) $yt_abo->id]);
        }));
        $before = isset($_POST["before_date"]) ? [
            "date" => (int) $_POST["before_date"],
            "id" => (string) ($_POST["before_id"] ?? ""),
        ] : null;
        $videos = build_feed($yt_abos, false)["videos"];
        if (!defined('OABOS_APP_API')) $videos = unwatched_feed($videos, $db->get_watched());
        $page = feed_page($videos, $before);
        if (defined('OABOS_APP_API')) app_reply([
            'cursor' => $page['cursor'], 'videos' => array_map('app_video', $page['videos']),
        ]);

        $avatar_urls = [];
        foreach ($yt_abos as $yt_abo) {
            $avatar_urls[(string) $yt_abo->id] = channel_avatar_url($yt_abo);
        }
        die(json_encode([
            "cursor" => $page["cursor"],
            "videos" => array_map(function ($video) use ($avatar_urls) {
                return [
                    "id" => $video->id,
                    "date" => (int) strtotime($video->date),
                    "html" => render_video_card($video, $avatar_urls[$video->channel_id] ?? null),
                ];
            }, $page["videos"]),
        ]));
        break;

    case "save_settings":
        $settings = $db->get_settings();
        if (isset($_POST["public_subscriptions"])) {
            $settings["public_subscriptions"] = (string) $_POST["public_subscriptions"] === "1";
        }
        $db->update_settings($settings);
        die(json_encode(["settings" => $settings]));
        break;

    case "change_password":
        if (!$odmin->change_password((string) ($_POST["current_password"] ?? ""), (string) ($_POST["password"] ?? ""), (string) ($_POST["confirm_password"] ?? ""))) {
            die(json_encode(["error" => $odmin->error_message, "field" => $odmin->error_field]));
        }
        die(json_encode(["ok" => true]));
        break;

    // Admins create a link for any account; main.js turns the token into the full URL
    case "create_reset_link":
        $token = $odmin->create_reset_token((string) ($_POST["user_id"] ?? ""));
        if ($token === null) die(json_encode(["error" => "Link konnte nicht erstellt werden."]));
        die(json_encode(["token" => $token]));
        break;

    case "passkey_options":
        die(json_encode($odmin->passkey_registration_options()));
        break;

    case "add_passkey":
        $credential = json_decode((string) ($_POST["credential"] ?? ""), true);
        if (!is_array($credential) || !$odmin->add_passkey($credential)) {
            die(json_encode(["error" => $odmin->error_message ?? "Ungültige Antwort des Browsers."]));
        }
        die(json_encode(["passkeys" => $odmin->get_passkeys()]));
        break;

    case "delete_passkey":
        $odmin->delete_passkey((string) ($_POST["id"] ?? ""));
        die(json_encode(["passkeys" => $odmin->get_passkeys()]));
        break;

    // Older clients request just the directory. Feed pages use the same public subscriptions.
    case "explore":
        require_once __DIR__ . "/view.php";

        $with_videos = ($_POST["feed"] ?? "") === "1";
        $before = $with_videos && isset($_POST["before_date"]) ? [
            "date" => (int) $_POST["before_date"],
            "id" => (string) ($_POST["before_id"] ?? ""),
        ] : null;
        $profiles = [];
        $public_channels = [];
        foreach ($odmin->get_user_names() as $user_id => $user_name) {
            $user_id = (string) $user_id;
            if ($user_id === (string) $odmin->session->user_id || !DB::exists($user_id)) continue;

            $other = new DB($user_id);
            if (!$other->get_settings()["public_subscriptions"]) continue;

            $channels = [];
            $youtube_ids = [];
            foreach ($other->get_content() ?: [] as $yt_abo) {
                $youtube_id = youtube_channel_id($yt_abo);
                if ($youtube_id === null) continue;
                if ($with_videos) {
                    // Use the canonical cache without exposing anyone else's subscription ID.
                    $public_channels[$youtube_id] ??= youtube_channel_abo($youtube_id, $yt_abo->name);
                }
                if ($before !== null) continue;
                $channel = channel_info($yt_abo);
                $youtube_ids[$channel["id"]] = $channel["youtube_id"];
                unset($channel["id"]);
                $channels[] = $channel;
            }

            if ($before !== null) continue;
            // Groups list their channels by YouTube id, so the subscription ids stay here too
            $groups = [];
            foreach ($other->get_groups() as $group) {
                $members = [];
                foreach ((array) ($group["channels"] ?? []) as $channel_id) {
                    if (isset($youtube_ids[(string) $channel_id])) $members[] = $youtube_ids[(string) $channel_id];
                }
                if ($members) $groups[] = ["name" => (string) $group["name"], "channels" => $members];
            }

            $profiles[] = [
                "name" => $user_name,
                "hue" => channel_hue($user_name),
                "initial" => channel_initial($user_name),
                "channels" => $channels,
                "groups" => $groups,
            ];
        }
        $result = $before === null ? ["profiles" => $profiles] : [];
        if ($with_videos) {
            foreach ($db->get_content() ?: [] as $own) unset($public_channels[youtube_channel_id($own)]);
            $videos = build_feed(array_values($public_channels), false)["videos"];
            $videos = unwatched_feed($videos, $db->get_watched());
            $page = feed_page($videos, $before);
            $result["cursor"] = $page["cursor"];
            $result["total"] = count($videos);
            if (defined('OABOS_APP_API')) {
                $result["videos"] = array_map('app_video', $page["videos"]);
            } else {
                $result["html"] = implode("", array_map(function ($video) use ($public_channels) {
                    $video->img = "/img/youtube.php?id=" . rawurlencode($video->id);
                    return render_video_card($video, channel_avatar_url($public_channels[$video->youtube_id]));
                }, $page["videos"]));
            }
        }
        die(json_encode($result));

    // Videos cached before descriptions were stored return null until their channel is downloaded again.
    // Videos of channels opened in the explore view come with the YouTube channel id instead.
    case "video_details":
        require_once __DIR__ . "/feed.php";

        $channel_abo = youtube_channel_abo($_POST["youtube_id"] ?? "");
        foreach ($db->get_content() ?: [] as $yt_abo) {
            if ((string) $yt_abo->id === (string) ($_POST["channel_id"] ?? "")) {
                $channel_abo = $yt_abo;
                break;
            }
        }
        if (!$channel_abo) die(json_encode([
            "error" => "Kanal nicht gefunden."
        ]));

        $video = find_cached_video($channel_abo, (string) ($_POST["id"] ?? ""));
        // Starred videos older than the cache still have what was saved with them
        if (!$video) {
            foreach ($db->get_starred() as $item) {
                if ($item["id"] === (string) ($_POST["id"] ?? "")) {
                    $video = (object) $item;
                    break;
                }
            }
        }
        die(json_encode([
            "description" => $video->description ?? null,
            "views" => $video->views ?? null,
        ]));
        break;

    // Lengths of a few videos; missing ones are read from YouTube (see duration.php)
    case "video_durations":
        require_once __DIR__ . "/duration.php";
        $ids = array_slice(explode(",", (string) ($_POST["ids"] ?? "")), 0, 4);
        die(json_encode(["durations" => (object) video_durations($ids, 4)]));
        break;

    // Single additions and removals instead of the whole list, so a page left open
    // on another device cannot overwrite favorites added meanwhile
    case "star":
        require_once __DIR__ . "/feed.php";
        require_once __DIR__ . "/view.php";

        $video_id = (string) ($_POST["id"] ?? "");
        $talk = valid_talk_id($video_id) ? read_talk($_POST["talk"] ?? null, $_POST["thumbnail"] ?? "") : null;
        if (!valid_video_id($video_id) && $talk === null) die(json_encode(["error" => "Ungültiges Video."]));

        $starred = array_values(array_filter($db->get_starred(), function ($item) use ($video_id) {
            return $item["id"] !== $video_id;
        }));

        // The YouTube channel id keeps avatar and details working after unsubscribing
        $channel_id = preg_replace('/[^0-9]/', '', (string) ($_POST["channel_id"] ?? ""));
        $youtube_id = preg_match('/^UC[a-zA-Z0-9_-]{22}$/', (string) ($_POST["youtube_id"] ?? "")) ? (string) $_POST["youtube_id"] : null;
        $channel_abo = $youtube_id ? youtube_channel_abo($youtube_id) : null;
        foreach ($db->get_content() ?: [] as $yt_abo) {
            if ((string) $yt_abo->id === $channel_id) {
                $channel_abo = $yt_abo;
                $youtube_id = youtube_channel_id($yt_abo) ?: $youtube_id;
                break;
            }
        }
        $cached = $channel_abo ? find_cached_video($channel_abo, $video_id) : null;

        array_unshift($starred, [
            "id" => $video_id,
            "title" => mb_substr((string) ($_POST["title"] ?? ""), 0, 300),
            "channel" => mb_substr((string) ($_POST["channel"] ?? ""), 0, $talk ? 300 : 100),
            "channel_id" => $channel_id,
            "youtube_id" => $youtube_id,
            "date" => date("c", (int) ($_POST["date"] ?? time())),
            "views" => isset($cached->views) ? (int) $cached->views : (($_POST["views"] ?? "") !== "" ? (int) $_POST["views"] : null),
            "duration" => cached_duration($video_id) ?? ((int) ($_POST["duration"] ?? 0) ?: null),
            "description" => $cached->description ?? null,
            "starred_at" => time(),
        ] + ($talk ? ["talk" => $talk] : []));

        $db->update_starred(array_slice($starred, 0, 5000));
        die(json_encode(["ok" => true]));
        break;

    case "unstar":
        $video_id = (string) ($_POST["id"] ?? "");
        $db->update_starred(array_values(array_filter($db->get_starred(), function ($item) use ($video_id) {
            return $item["id"] !== $video_id;
        })));
        die(json_encode(["ok" => true]));
        break;

    // Videos of any channel, for the explore view
    case "channel_videos":
        require_once __DIR__ . "/feed.php";
        require_once __DIR__ . "/view.php";

        $youtube_id = (string) ($_POST["youtube_id"] ?? "");
        $yt_abo = youtube_channel_abo($youtube_id, trim(mb_substr((string) ($_POST["name"] ?? ""), 0, 100)));
        if (!$yt_abo) die(json_encode([
            "error" => "Kanal nicht gefunden."
        ]));

        $channel = load_channel_feed($yt_abo, new Cache(), [], true);
        $avatar_url = channel_avatar_url($yt_abo);
        if (defined('OABOS_APP_API')) app_reply([
            'failed' => $channel['failed'], 'videos' => array_map('app_video', sort_feed($channel['videos'])),
        ]);
        $videos = unwatched_feed($channel['videos'], $db->get_watched());
        die(json_encode([
            "failed" => $channel["failed"],
            "html" => implode("", array_map(fn($video) => render_video_card($video, $avatar_url), sort_feed($videos))),
        ]));
        break;

    // The client always sends all groups; unknown channels and duplicates are dropped
    case "save_groups":
        $groups = json_decode((string) ($_POST["groups"] ?? ""), true);
        if (!is_array($groups)) die(json_encode(["error" => "Ungültige Gruppen."]));

        $channel_ids = array_map(function ($yt_abo) {
            return (string) $yt_abo->id;
        }, $db->get_content() ?: []);

        $clean = [];
        $grouped = [];
        foreach (array_slice($groups, 0, 100) as $group) {
            $group_id = preg_replace('/[^a-z0-9]/', '', (string) ($group["id"] ?? ""));
            $name = trim(mb_substr((string) ($group["name"] ?? ""), 0, 40));
            if ($group_id === "" || $name === "") continue;

            $channels = [];
            foreach ((array) ($group["channels"] ?? []) as $channel_id) {
                $channel_id = (string) $channel_id;
                if (in_array($channel_id, $channel_ids, true) && !isset($grouped[$channel_id])) {
                    $channels[] = $channel_id;
                    $grouped[$channel_id] = true;
                }
            }
            $clean[] = ["id" => substr($group_id, 0, 20), "name" => $name, "channels" => $channels];
        }

        $db->update_groups($clean);
        die(json_encode(["groups" => $clean]));
        break;

    // The client always sends the whole queue; thumbnails are derived from the video id
    case "save_watch_later":
        $items = json_decode((string) ($_POST["items"] ?? ""), true);
        if (!is_array($items)) die(json_encode(["error" => "Ungültige Liste."]));

        $queue = [];
        foreach (array_slice($items, 0, 500) as $item) {
            $video_id = (string) ($item["id"] ?? "");
            if (!preg_match('/^[a-zA-Z0-9_-]{6,15}$/', $video_id) || isset($queue[$video_id])) continue;
            $queue[$video_id] = [
                "id" => $video_id,
                "title" => mb_substr((string) ($item["title"] ?? ""), 0, 300),
                "channel" => mb_substr((string) ($item["channel"] ?? ""), 0, 100),
                "channel_id" => preg_replace('/[^0-9]/', '', (string) ($item["channel_id"] ?? "")),
                "date" => date("c", (int) ($item["date"] ?? time())),
                "views" => isset($item["views"]) ? (int) $item["views"] : null,
                "duration" => !empty($item["duration"]) ? (int) $item["duration"] : null,
                "youtube_id" => preg_match('/^UC[a-zA-Z0-9_-]{22}$/', (string) ($item["youtube_id"] ?? "")) ? $item["youtube_id"] : null,
            ];
        }

        $db->update_watch_later(array_values($queue));
        die(json_encode(["ok" => true]));
        break;
    
    default:
        break;
}

die(json_encode([
    "ok" => "sucess"
]));
