<?php

// Version 1 API for the phone and Android TV apps. Browser endpoints stay compatible.
define('OABOS_APP_API', true);
header('Content-Type: application/json; charset=utf-8');
header('Cache-Control: no-store');
header('X-Content-Type-Options: nosniff');

require_once __DIR__ . '/auth.php';
require_once __DIR__ . '/db.php';
require_once __DIR__ . '/devices.php';
require_once __DIR__ . '/app_data.php';

function app_reply(array $body, int $status = 200): never {
    http_response_code($status);
    echo json_encode($body, JSON_THROW_ON_ERROR | JSON_INVALID_UTF8_SUBSTITUTE);
    exit;
}

try {
    if ($_SERVER['REQUEST_METHOD'] !== 'POST') app_reply(['error' => 'Use POST for this API.'], 405);
    if ((int) ($_SERVER['CONTENT_LENGTH'] ?? 0) > 1024 * 1024) app_reply(['error' => 'Request too large.'], 413);
    if (!\ODMIN\OAuth::is_same_origin()) app_reply(['error' => 'Origin is not allowed.'], 403);
    $type = (string) ($_POST['type'] ?? '');
    $odmin = new \ODMIN\OAuth();
    $devices = new \OAbos\DevicePairing(__DIR__ . '/../data');
    if ($type === 'authenticate') {
        $action = (string) ($_POST['auth_action'] ?? 'login');
        $username = (string) ($_POST['username'] ?? '');
        $password = (string) ($_POST['password'] ?? '');
        $confirmed = (string) ($_POST['confirm_password'] ?? '');
        $ok = match ($action) {
            'login' => $odmin->login($username, $password),
            'register' => $odmin->register($username, $password, $confirmed, (string) ($_POST['invite_token'] ?? '')),
            'reset' => $odmin->reset_password((string) ($_POST['reset_token'] ?? ''), $password, $confirmed),
            default => false,
        };
        app_reply($ok ? ['ok' => true] : ['error' => $odmin->error_message ?? 'Sign-in failed.'], $ok ? 200 : 400);
    }
    if ($type === 'device_start') app_reply($devices->start((string) ($_SERVER['REMOTE_ADDR'] ?? '')));
    if ($type === 'device_poll') {
        app_reply($devices->poll((string) ($_POST['user_code'] ?? ''), (string) ($_POST['device_code'] ?? ''),
            fn($id) => $odmin->sign_in_paired_device($id)));
    }
    $odmin->init_session_from_cookie();
    if (!$odmin->is_logged_in()) app_reply(['error' => 'Sign in to continue.'], 401);
    $db = new DB($odmin->session->user_id);
    switch ($type) {
        case 'bootstrap': app_reply(app_bootstrap($odmin, $db));
        case 'logout': $odmin->handle_logout(); app_reply(['ok' => true]);
        case 'device_approve':
            $devices->approve((string) ($_POST['user_code'] ?? ''), $odmin->session->user_id);
            app_reply(['ok' => true]);
        case 'tv_queue': app_reply(['videos' => array_map('app_video', $db->get_tv_queue())]);
        case 'tv_queue_add':
            if (!valid_video_id($_POST['id'] ?? '')) app_reply(['error' => 'Invalid video.'], 400);
            $db->add_tv_video([
                'id' => $_POST['id'], 'title' => mb_substr((string) ($_POST['title'] ?? ''), 0, 300),
                'channel' => mb_substr((string) ($_POST['channel'] ?? ''), 0, 100),
                'channel_id' => (string) ($_POST['channel_id'] ?? ''),
                'youtube_id' => (string) ($_POST['youtube_id'] ?? ''),
                'date' => (int) ($_POST['date'] ?? time()),
                'duration' => max(0, (int) ($_POST['duration'] ?? 0)),
                'views' => ($_POST['views'] ?? '') !== '' ? max(0, (int) $_POST['views']) : null,
            ]);
            app_reply(['ok' => true]);
        case 'tv_queue_remove':
            $db->remove_tv_video((string) ($_POST['id'] ?? ''));
            app_reply(['ok' => true]);
    }
    // Reuse account, subscription, favorites, progress and discovery operations.
    // The native response branches return video objects instead of rendered HTML.
    if (!in_array($type, ['remove', 'add', 'save_progress', 'get_progress', 'channel_feed', 'feed_page',
        'save_settings', 'change_password', 'create_reset_link', 'passkey_options', 'add_passkey',
        'delete_passkey', 'explore', 'video_details', 'video_durations', 'star', 'unstar',
        'channel_videos', 'save_groups', 'save_watch_later', 'get_watched', 'mark_watched'], true)) app_reply(['error' => 'Unknown API operation.'], 404);
    require __DIR__ . '/public.php';
} catch (\OAbos\DeviceException $error) {
    app_reply(['error' => $error->getMessage()], $error->status);
} catch (\OAbos\StorageException $error) {
    error_log((string) $error);
    app_reply(['error' => 'Server storage is unavailable. Please try again later.'], 503);
} catch (\Throwable $error) {
    error_log((string) $error);
    app_reply(['error' => 'The server could not complete the request.'], 500);
}
