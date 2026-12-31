<?php

require_once __DIR__ . "/duration.php";
require_once __DIR__ . "/feed.php";

function human_time_diff($date_str) {
    $d_time = strtotime(substr($date_str, 0, 10));
    $n_time = strtotime(date("Y-m-d"));
    $diff = (int)(($n_time - $d_time) / 86400);

    if ($diff <= 0) {
        return "Heute";
    } elseif ($diff === 1) {
        return "Gestern";
    } else {
        if ($diff > 365) {
            return "vor " . (int)($diff / 365) . " Jahr(en)";
        } else {
            return "vor " . $diff . " Tagen";
        }
    }
}

// Short form for cards and lists, like YouTube: 666.396 Aufrufe, 1,2 Mio. Aufrufe
function format_views($views) {
    if ($views === 1) {
        return "1 Aufruf";
    } elseif ($views >= 1000000000) {
        return number_format($views / 1000000000, 1, ",", ".") . " Mrd. Aufrufe";
    } elseif ($views >= 1000000) {
        return number_format($views / 1000000, 1, ",", ".") . " Mio. Aufrufe";
    }
    return number_format($views, 0, ",", ".") . " Aufrufe";
}

function icon($name, $size = 20) {
    static $paths = [
        "add" => "M19 13h-6v6h-2v-6H5v-2h6V5h2v6h6v2z",
        "arrow_back" => "M20 11H7.83l5.59-5.59L12 4l-8 8 8 8 1.41-1.41L7.83 13H20v-2z",
        "watched" => "M12 4C7 4 2.73 7.11 1 12c1.73 4.89 6 8 11 8s9.27-3.11 11-8c-1.73-4.89-6-8-11-8zm0 13a5 5 0 1 1 0-10 5 5 0 0 1 0 10zm0-8a3 3 0 1 0 0 6 3 3 0 0 0 0-6z",
        "check" => "M9 16.17 4.83 12l-1.42 1.41L9 19 21 7l-1.41-1.41z",
        "chevron_down" => "M16.59 8.59 12 13.17 7.41 8.59 6 10l6 6 6-6z",
        "edit" => "M3 17.25V21h3.75L17.81 9.94l-3.75-3.75L3 17.25zM20.71 7.04a.996.996 0 0 0 0-1.41l-2.34-2.34a.996.996 0 0 0-1.41 0l-1.83 1.83 3.75 3.75 1.83-1.83z",
        "folder" => "M10 4H4c-1.1 0-1.99.9-1.99 2L2 18c0 1.1.9 2 2 2h16c1.1 0 2-.9 2-2V8c0-1.1-.9-2-2-2h-8l-2-2z",
        "new_folder" => "M20 6h-8l-2-2H4c-1.11 0-1.99.89-1.99 2L2 18c0 1.11.89 2 2 2h16c1.11 0 2-.89 2-2V8c0-1.11-.89-2-2-2zm-1 8h-3v3h-2v-3h-3v-2h3V9h2v3h3v2z",
        "playlist_add" => "M14 10H3v2h11v-2zm0-4H3v2h11V6zm4 8v-4h-2v4h-4v2h4v4h2v-4h4v-2h-4zM3 16h7v-2H3v2z",
        "playlist_play" => "M19 9H2v2h17V9zm0-4H2v2h17V5zM2 15h13v-2H2v2zm15-2v6l5-3-5-3z",
        "star" => "M22 9.24l-7.19-.62L12 2 9.19 8.63 2 9.24l5.46 4.73L5.82 21 12 17.27 18.18 21l-1.63-7.03L22 9.24zM12 15.4l-3.76 2.27 1-4.28-3.32-2.88 4.38-.38L12 6.1l1.71 4.04 4.38.38-3.32 2.88 1 4.28L12 15.4z",
        "star_filled" => "M12 17.27 18.18 21l-1.64-7.03L22 9.24l-7.19-.61L12 2 9.19 8.63 2 9.24l5.46 4.73L5.82 21z",
        "cinema" => "M21 6H3c-1.1 0-2 .9-2 2v8c0 1.1.9 2 2 2h18c1.1 0 2-.9 2-2V8c0-1.1-.9-2-2-2zm0 10H3V8h18v8z",
        "tv" => "M21 3H3c-1.1 0-2 .9-2 2v12c0 1.1.9 2 2 2h5v2h8v-2h5c1.1 0 2-.9 2-2V5c0-1.1-.9-2-2-2zm0 14H3V5h18v12z",
        "copy" => "M16 1H4c-1.1 0-2 .9-2 2v14h2V3h12V1zm3 4H8c-1.1 0-2 .9-2 2v14c0 1.1.9 2 2 2h11c1.1 0 2-.9 2-2V7c0-1.1-.9-2-2-2zm0 16H8V7h11v14z",
        "close" => "M19 6.41 17.59 5 12 10.59 6.41 5 5 6.41 10.59 12 5 17.59 6.41 19 12 13.41 17.59 19 19 17.59 13.41 12z",
        "delete" => "M6 19c0 1.1.9 2 2 2h8c1.1 0 2-.9 2-2V7H6v12zM19 4h-3.5l-1-1h-5l-1 1H5v2h14V4z",
        "error" => "M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm1 15h-2v-2h2v2zm0-4h-2V7h2v6z",
        "explore" => "M12 10.9c-.61 0-1.1.49-1.1 1.1s.49 1.1 1.1 1.1c.61 0 1.1-.49 1.1-1.1s-.49-1.1-1.1-1.1zM12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm2.19 12.19L6 18l3.81-8.19L18 6l-3.81 8.19z",
        "expand" => "M21 11V3h-8l3.29 3.29-10 10L3 13v8h8l-3.29-3.29 10-10z",
        "logout" => "M17 7l-1.41 1.41L18.17 11H8v2h10.17l-2.58 2.58L17 17l5-5zM4 5h8V3H4c-1.1 0-2 .9-2 2v14c0 1.1.9 2 2 2h8v-2H4V5z",
        "mini_player" => "M19 11h-8v6h8v-6zm4 8V4.98C23 3.88 22.1 3 21 3H3c-1.1 0-2 .88-2 1.98V19c0 1.1.9 2 2 2h18c1.1 0 2-.9 2-2zm-2 .02H3V4.97h18v14.05z",
        "open_external" => "M19 19H5V5h7V3H5a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h14c1.1 0 2-.9 2-2v-7h-2v7zM14 3v2h3.59l-9.83 9.83 1.41 1.41L19 6.41V10h2V3h-7z",
        "pip" => "M19 7h-8v6h8V7zm2-4H3c-1.1 0-2 .9-2 2v14c0 1.1.9 1.98 2 1.98h18c1.1 0 2-.88 2-1.98V5c0-1.1-.9-2-2-2zm0 16.01H3V4.98h18v14.03z",
        "passkey" => "M12.65 10C11.83 7.67 9.61 6 7 6c-3.31 0-6 2.69-6 6s2.69 6 6 6c2.61 0 4.83-1.67 5.65-4H17v4h4v-4h2v-4H12.65zM7 14c-1.1 0-2-.9-2-2s.9-2 2-2 2 .9 2 2-.9 2-2 2z",
        "people" => "M16 11c1.66 0 2.99-1.34 2.99-3S17.66 5 16 5c-1.66 0-3 1.34-3 3s1.34 3 3 3zm-8 0c1.66 0 2.99-1.34 2.99-3S9.66 5 8 5C6.34 5 5 6.34 5 8s1.34 3 3 3zm0 2c-2.33 0-7 1.17-7 3.5V19h14v-2.5c0-2.33-4.67-3.5-7-3.5zm8 0c-.29 0-.62.02-.97.05 1.16.84 1.97 1.97 1.97 3.45V19h6v-2.5c0-2.33-4.67-3.5-7-3.5z",
        "play" => "M8 5v14l11-7z",
        "refresh" => "M17.65 6.35A7.958 7.958 0 0 0 12 4c-4.42 0-7.99 3.58-7.99 8s3.57 8 7.99 8c3.73 0 6.84-2.55 7.73-6h-2.08A5.99 5.99 0 0 1 12 18c-3.31 0-6-2.69-6-6s2.69-6 6-6c1.66 0 3.14.69 4.22 1.78L13 11h7V4l-2.35 2.35z",
        "settings" => "M19.14 12.94c.04-.3.06-.61.06-.94 0-.32-.02-.64-.07-.94l2.03-1.58a.49.49 0 0 0 .12-.61l-1.92-3.32a.488.488 0 0 0-.59-.22l-2.39.96c-.5-.38-1.03-.7-1.62-.94l-.36-2.54a.484.484 0 0 0-.48-.41h-3.84c-.24 0-.43.17-.47.41l-.36 2.54c-.59.24-1.13.57-1.62.94l-2.39-.96a.49.49 0 0 0-.59.22L2.74 8.87c-.12.21-.08.47.12.61l2.03 1.58c-.05.3-.09.63-.09.94s.02.64.07.94l-2.03 1.58a.49.49 0 0 0-.12.61l1.92 3.32c.12.22.37.29.59.22l2.39-.96c.5.38 1.03.7 1.62.94l.36 2.54c.05.24.24.41.48.41h3.84c.24 0 .44-.17.47-.41l.36-2.54c.59-.24 1.13-.56 1.62-.94l2.39.96c.22.08.47 0 .59-.22l1.92-3.32c.12-.22.07-.47-.12-.61l-2.01-1.58zM12 15.6c-1.98 0-3.6-1.62-3.6-3.6s1.62-3.6 3.6-3.6 3.6 1.62 3.6 3.6-1.62 3.6-3.6 3.6z",
        "talk" => "M21 3H3v2h1v10c0 1.1.9 2 2 2h4.2l-2.9 4h2.4l2.3-3.2 2.3 3.2h2.4l-2.9-4H18c1.1 0 2-.9 2-2V5h1V3zm-3 12H6V5h12v10zm-8-8v6l5-3-5-3z",
        "subscriptions" => "M20 8H4V6h16v2zm-2-6H6v2h12V2zm4 10v8c0 1.1-.9 2-2 2H4c-1.1 0-2-.9-2-2v-8c0-1.1.9-2 2-2h16c1.1 0 2 .9 2 2zm-6 4-6-3.27v6.53L16 16z",
    ];
    return '<svg xmlns="http://www.w3.org/2000/svg" width="' . $size . '" height="' . $size . '" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><path d="' . $paths[$name] . '"/></svg>';
}

// Channels get a stable avatar color and letter derived from their name
function channel_hue($name) {
    return crc32((string) $name) % 360;
}

function channel_initial($name) {
    return mb_strtoupper(mb_substr(trim((string) $name), 0, 1));
}

// Real avatars come through img/avatar.php (cached)
function channel_avatar_url($yt_abo) {
    $channel_id = youtube_channel_id($yt_abo);
    return $channel_id ? "/img/avatar.php?id=$channel_id" : null;
}

// What main.js knows about a channel, for the sidebar and the explore view
function channel_info($yt_abo) {
    return [
        "id" => (string) $yt_abo->id,
        "youtube_id" => youtube_channel_id($yt_abo),
        "name" => trim((string) $yt_abo->name),
        "avatar" => channel_avatar_url($yt_abo),
        "hue" => channel_hue($yt_abo->name),
        "initial" => channel_initial($yt_abo->name),
    ];
}

// The letter stays underneath and shows when the avatar image cannot be loaded
function render_channel_avatar($name, $avatar_url) {
    $image = $avatar_url ? '<img src="' . htmlspecialchars($avatar_url) . '" alt="" loading="lazy" decoding="async" onerror="this.remove()">' : '';
    return '<span class="channel-avatar" style="--avatar-hue: ' . channel_hue($name) . '" aria-hidden="true">' . htmlspecialchars(channel_initial($name)) . $image . '</span>';
}

// Used for the initial page and for videos loaded later by main.js
// Videos cached before view counts were stored have none.
// Without a known length the card gets none, main.js asks for it once the card is visible.
function render_video_card($item, $avatar_url = null) {
    $views = isset($item->views) ? (int) $item->views : null;
    $duration = !empty($item->duration) ? (int) $item->duration : cached_duration($item->id);
    $talk = (array) ($item->talk ?? []); // a favorite from media.ccc.de
    ob_start();
?>
<li class="feed-item" data-channel-id="<?php echo htmlspecialchars($item->channel_id); ?>" data-date="<?php echo (int) strtotime($item->date); ?>"<?php if ($views !== null): ?> data-views="<?php echo $views; ?>"<?php endif; ?><?php if ($duration !== null): ?> data-duration="<?php echo $duration; ?>"<?php endif; ?><?php if (!empty($item->youtube_id)): ?> data-youtube-id="<?php echo htmlspecialchars($item->youtube_id); ?>"<?php endif; ?><?php if ($talk): ?> data-talk="<?php echo htmlspecialchars(json_encode($talk)); ?>"<?php endif; ?>>
    <button type="button" class="video-card clickable" data-video-id="<?php echo htmlspecialchars($item->id); ?>">
        <span class="thumbnail-wrapper">
            <img class="video-thumbnail" src="<?php echo htmlspecialchars($talk ? $talk["thumbnail"] : $item->img); ?>" alt="" loading="lazy" decoding="async">
            <span class="play-overlay"><span class="play-overlay-icon"><?php echo icon("play", 32); ?></span></span>
            <span class="playing-badge"><?php echo icon("play", 14); ?>Läuft</span>
            <?php if ($duration !== null): ?><span class="video-duration"><?php echo format_duration($duration); ?></span><?php endif; ?>
        </span>
        <span class="video-info">
            <?php echo render_channel_avatar($item->channel, $avatar_url); ?>
            <span class="video-text">
                <span class="video-title"><?php echo htmlspecialchars($item->title); ?></span>
                <span class="video-meta">
                    <span class="video-meta-row">
                        <span class="channel-name"><?php echo htmlspecialchars($item->channel); ?></span>
                        <?php // No whitespace inside, it would show as extra space around the dots ?>
                        <span class="video-stats"><?php if ($views !== null): ?><span class="views"><?php echo format_views($views); ?></span><span class="meta-dot" aria-hidden="true">&bull;</span><?php endif; ?><span class="time"><?php echo htmlspecialchars(human_time_diff($item->date)); ?></span></span>
                    </span>
                    <?php if (!empty($talk["tags"])): ?><span class="talk-tags"><?php echo htmlspecialchars(implode(" · ", $talk["tags"])); ?></span><?php endif; ?>
                </span>
            </span>
        </span>
    </button>
    <?php // The other lists only take YouTube videos ?>
    <?php if (!$talk): ?>
    <button type="button" class="card-action-btn clickable" data-mark-watched="<?php echo htmlspecialchars($item->id); ?>" aria-label="Als gesehen markieren" title="Als gesehen markieren">
        <?php echo icon("watched", 18); ?>
    </button>
    <?php endif; ?>
    <span class="card-actions">
        <?php if (!$talk): ?>
        <button type="button" class="card-action-btn clickable" data-tv-queue="<?php echo htmlspecialchars($item->id); ?>" aria-label="Zur TV-Watchlist hinzufügen" title="Zur TV-Watchlist hinzufügen">TV</button>
        <button type="button" class="card-action-btn watch-later-btn clickable" data-watch-later="<?php echo htmlspecialchars($item->id); ?>" aria-pressed="false" aria-label="Zu Autoplay hinzufügen" title="Zu Autoplay hinzufügen">
            <?php echo icon("playlist_add", 18); ?><?php echo icon("check", 18); ?>
        </button>
        <?php endif; ?>
        <button type="button" class="card-action-btn star-btn clickable" data-star="<?php echo htmlspecialchars($item->id); ?>" aria-pressed="false" aria-label="Zu Favoriten hinzufügen" title="Zu Favoriten hinzufügen">
            <?php echo icon("star", 18); ?><?php echo icon("star_filled", 18); ?>
        </button>
    </span>
</li>
<?php
    return ob_get_clean();
}
