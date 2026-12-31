<?php

require_once __DIR__ . '/feed.php';
require_once __DIR__ . '/view.php';

// Stable native-client representation; no rendered cards or page scripts.
function app_video($value): array {
    $item = (object) $value;
    $duration = !empty($item->duration) ? (int) $item->duration : cached_duration($item->id);
    $talk = (array) ($item->talk ?? []);
    return [
        'id' => (string) $item->id,
        'title' => (string) ($item->title ?? ''),
        'channel' => (string) ($item->channel ?? ''),
        'channel_id' => (string) ($item->channel_id ?? ''),
        'youtube_id' => (string) ($item->youtube_id ?? ''),
        'thumbnail' => $talk ? $talk['thumbnail'] : 'https://i.ytimg.com/vi/' . rawurlencode($item->id) . '/hqdefault.jpg',
        'date' => is_numeric($item->date ?? null) ? (int) $item->date : (int) strtotime($item->date ?? ''),
        'duration' => $duration,
        'duration_label' => $duration ? format_duration($duration) : '',
        'views' => isset($item->views) ? (int) $item->views : null,
    ] + ($talk ? ['talk' => $talk] : []);
}

function app_bootstrap(\ODMIN\OAuth $auth, DB $db): array {
    $subscriptions = $db->get_content() ?: [];
    $feed = build_feed($subscriptions, false);
    $page = feed_page($feed['videos']);
    $accounts = [];
    if ($auth->is_admin()) {
        foreach ($auth->get_user_names() as $id => $name) $accounts[] = ['id' => (string) $id, 'name' => $name];
    }
    return [
        'api_version' => 1,
        'user' => $auth->session->user_id,
        'username' => $auth->session->user_name,
        'videos' => array_map('app_video', $page['videos']),
        'channels' => array_map('channel_info', array_values((array) $subscriptions)),
        'cursor' => $page['cursor'],
        'progress' => $db->get_watch_progress(),
        'watched' => array_map('strval', array_keys($db->get_watched())),
        'favorites' => array_map('app_video', $db->get_starred()),
        'queue' => array_map('app_video', $db->get_watch_later()),
        'tv_queue' => array_map('app_video', $db->get_tv_queue()),
        'groups' => $db->get_groups(),
        'public' => $db->get_settings()['public_subscriptions'],
        'stale' => $feed['stale_channel_ids'],
        'modern' => true,
        'passkeys' => $auth->get_passkeys(),
        'resetAccounts' => $accounts,
    ];
}
