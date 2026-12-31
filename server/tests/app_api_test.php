<?php
// Runs against an isolated copy of the app using PHP's local HTTP server.
if (PHP_SAPI !== 'cli') exit(1);
require_once __DIR__ . '/../app/api/storage.php';

function api_check(bool $condition, string $message): void {
    if (!$condition) throw new RuntimeException($message);
}
function api_remove_fixture(string $directory): void {
    foreach (new FilesystemIterator($directory) as $entry) {
        if ($entry->isDir()) api_remove_fixture($entry->getPathname());
        else unlink($entry->getPathname());
    }
    rmdir($directory);
}

$root = sys_get_temp_dir() . '/oabos-api-test-' . bin2hex(random_bytes(8));
mkdir("$root/api", 0700, true);
mkdir("$root/data/user/1", 0700, true);
mkdir("$root/data/user/2", 0700, true);
mkdir("$root/data/cache", 0700, true);
foreach (glob(__DIR__ . '/../app/api/*.php') as $source) copy($source, "$root/api/" . basename($source));
copy(__DIR__ . '/../app/pair.php', "$root/pair.php");
copy(__DIR__ . '/../app/index.php', "$root/index.php");
$write = fn($file, $data) => \OAbos\JsonStorage::write("$root/data/$file", $data);
$write('users.json', [
    ['user_id' => '1', 'username' => 'first', 'password' => password_hash('first-password', PASSWORD_DEFAULT), 'admin' => true],
    ['user_id' => '2', 'username' => 'second', 'password' => password_hash('second-password', PASSWORD_DEFAULT), 'admin' => false],
]);
$write('sessions.json', []);
$channel_id = 'UC' . str_repeat('a', 22);
$url = "https://www.youtube.com/feeds/videos.xml?channel_id=$channel_id";
$write('user/1/feed.json', [['id' => '101', 'name' => 'Test channel', 'url' => $url]]);
$videos = [];
for ($i = 0; $i < 61; $i++) {
    $videos[] = ['id' => sprintf('v%010d', $i), 'title' => "Video $i", 'channel' => 'Test channel',
        'date' => date('c', time() - $i), 'description' => 'Saved description', 'views' => 100 + $i, 'duration' => 90];
}
$write('cache/' . md5('channel:' . $url) . '.cache', $videos);

$socket = stream_socket_server('tcp://127.0.0.1:0', $errno, $error);
api_check($socket !== false, 'Cannot select test HTTP port.');
$address = stream_socket_get_name($socket, false);
fclose($socket);
$process = proc_open([PHP_BINARY, '-d', 'display_errors=0', '-S', $address, '-t', $root],
    [0 => ['pipe', 'r'], 1 => ['file', "$root/http.log", 'a'], 2 => ['file', "$root/http.log", 'a']], $pipes);
api_check(is_resource($process), 'Cannot start test HTTP server.');
fclose($pipes[0]);

$request = function (array $fields = [], array $cookies = [], string $path = '/api/app.php', string $method = 'POST', array $extra_headers = []) use ($address): array {
    $headers = ['Content-Type: application/x-www-form-urlencoded'];
    if ($cookies) $headers[] = 'Cookie: ' . implode('; ', array_map(fn($name, $value) => "$name=$value", array_keys($cookies), $cookies));
    $context = stream_context_create(['http' => [
        'method' => $method, 'header' => implode("\r\n", array_merge($headers, $extra_headers)),
        'content' => $method === 'POST' ? http_build_query($fields) : '',
        'ignore_errors' => true, 'follow_location' => 0, 'timeout' => 5,
    ]]);
    $body = file_get_contents("http://$address$path", false, $context);
    api_check($body !== false, 'HTTP test request failed.');
    preg_match('/HTTP\/\S+ (\d+)/', $http_response_header[0], $status);
    foreach ($http_response_header as $header) {
        if (preg_match('/^Set-Cookie: ([^=]+)=([^;]*)/i', $header, $match)) $cookies[$match[1]] = $match[2];
    }
    return [(int) $status[1], json_decode($body, true), $cookies, $body, $http_response_header];
};
$checks = 0;
$check = function (bool $condition, string $message) use (&$checks) { api_check($condition, $message); $checks++; };
$reset_poll = function () use ($root) {
    $file = "$root/data/device_pairings.json";
    $requests = \OAbos\JsonStorage::read($file);
    foreach ($requests as &$entry) $entry['last_poll'] = 0;
    unset($entry);
    \OAbos\JsonStorage::write($file, $requests);
};

try {
    for ($i = 0; $i < 100; $i++) {
        $connection = @stream_socket_client("tcp://$address", $errno, $error, 0.1);
        if ($connection) { fclose($connection); break; }
        usleep(20000);
    }
    [$status] = $request(['type' => 'bootstrap']);
    $check($status === 401, 'Anonymous feed must be rejected.');
    [$status] = $request([], [], '/api/app.php', 'GET');
    $check($status === 405, 'API must reject unsupported HTTP methods.');
    [$status, $json, $phone] = $request(['type' => 'authenticate', 'username' => 'first', 'password' => 'wrong']);
    $check($status === 400 && !isset($phone['odmin_token']), 'Wrong password issued a session.');
    [$status, $json, $phone] = $request(['type' => 'authenticate', 'username' => 'first', 'password' => 'first-password']);
    $check($status === 200 && isset($phone['odmin_token']), 'Native password login failed.');
    [$status, $json] = $request(['type' => 'bootstrap'], $phone);
    $check($status === 200 && $json['api_version'] === 1 && $json['user'] === '1', 'Bootstrap account or version is wrong.');
    $check(count($json['videos']) === 60 && $json['cursor'] !== null, 'Bootstrap pagination failed.');
    $check($json['videos'][0]['title'] === 'Video 0' && !isset($json['videos'][0]['html']), 'Bootstrap returned rendered cards.');
    $check($json['videos'][0]['youtube_id'] === $channel_id, 'Feed video omitted the player channel link.');
    $check($json['channels'][0]['id'] === '101' && count($json['resetAccounts']) === 2, 'Bootstrap omitted subscriptions or account capabilities.');
    $cursor = $json['cursor'];
    [$status, $json] = $request(['type' => 'feed_page', 'channels' => '101', 'before_date' => $cursor['date'], 'before_id' => $cursor['id']], $phone);
    $check($status === 200 && count($json['videos']) === 1 && $json['cursor'] === null && !isset($json['videos'][0]['html']), 'JSON feed pagination failed.');
    [$status, $json] = $request(['type' => 'channel_feed', 'id' => '101'], $phone);
    $check($status === 200 && count($json['videos']) === 15 && isset($json['videos'][0]['title']), 'Channel refresh returned HTML.');
    [$status, $json] = $request(['type' => 'channel_videos', 'youtube_id' => $channel_id], $phone);
    $check($status === 200 && count($json['videos']) === 61 && !isset($json['html']), 'Channel discovery returned HTML.');
    $check($json['videos'][0]['youtube_id'] === $channel_id, 'Discovered video omitted the player channel link.');
    [$status] = $request(['type' => 'not_an_operation'], $phone);
    $check($status === 404, 'Unknown operation reported success.');
    [$status] = $request(['type' => 'bootstrap'], $phone, '/api/app.php', 'POST', ['Origin: https://untrusted.example']);
    $check($status === 403, 'Cross-origin API request was accepted.');

    // Talks from media.ccc.de, with both kinds of ids it uses
    $talk = ['event' => '40C3', 'tags' => ['Science', '<b>'], 'language' => 'deu', 'link' => 'https://media.ccc.de/v/nightmares'];
    $star = ['type' => 'star', 'id' => '580d3ef0-eb55-5a27-acb8-9670d3317519', 'title' => 'Security Nightmares',
        'channel' => 'Ron, Constanze Kurz', 'date' => '1798637400', 'views' => '7514', 'duration' => '3596',
        'talk' => json_encode($talk), 'thumbnail' => 'https://static.media.ccc.de/a.jpg'];
    [$status, $json] = $request($star, $phone);
    $check($status === 200 && ($json['ok'] ?? false) === true, 'A talk could not become a favorite.');
    [, $json] = $request(['id' => 'import-15e4361b2ab005ddb4', 'thumbnail' => 'https://evil.example/a.jpg',
        'talk' => json_encode(['link' => 'javascript:alert(1)'] + $talk)] + $star, $phone, '/api/public.php');
    $check(($json['ok'] ?? false) === true, 'The website could not save an older talk as a favorite.');
    [, $json] = $request(['id' => 'v0000000005', 'talk' => ''] + $star, $phone);
    $check(($json['ok'] ?? false) === true, 'A YouTube video could not become a favorite.');
    [, $json] = $request(['talk' => ''] + $star, $phone);
    $check(isset($json['error']), 'A talk id without talk data was accepted.');
    [, $json] = $request(['id' => '../../users'] + $star, $phone);
    $check(isset($json['error']), 'An invalid talk id was accepted.');
    [, $json] = $request(['type' => 'bootstrap'], $phone);
    [$youtube, $import, $saved] = $json['favorites'];
    $check(!isset($youtube['talk']) && str_starts_with($youtube['thumbnail'], 'https://i.ytimg.com/'), 'A YouTube favorite changed.');
    $check($import['talk']['link'] === 'https://media.ccc.de/' && $import['thumbnail'] === '', 'Foreign links were kept.');
    $check($saved['id'] === $star['id'] && $saved['thumbnail'] === $star['thumbnail'] && $saved['date'] === 1798637400 &&
        $saved['duration'] === 3596 && $saved['views'] === 7514 && $saved['talk']['tags'] === $talk['tags'] &&
        $saved['talk']['language'] === 'deu' && $saved['channel'] === $star['channel'], 'A favorite talk lost its details.');
    [$status, , , $home] = $request([], $phone, '/index.php', 'GET');
    $check($status === 200 && str_contains($home, 'data-star="' . $star['id'] . '"') && str_contains($home, 'Science · &lt;b&gt;') &&
        !str_contains($home, 'data-tv-queue="' . $star['id'] . '"'), 'The website did not render the favorite talk.');
    foreach ($json['favorites'] as $favorite) $request(['type' => 'unstar', 'id' => $favorite['id']], $phone);
    [, $json] = $request(['type' => 'bootstrap'], $phone);
    $check($json['favorites'] === [], 'Favorites could not be removed.');

    $watched = ['type' => 'mark_watched', 'ids' => 'v0000000000,v0000000060'];
    [$status] = $request($watched);
    $check($status === 401, 'Anonymous client marked videos as watched.');
    [$status] = $request(['type' => 'mark_watched', 'ids' => 'v0000000001,invalid'], $phone);
    $check($status === 400, 'Invalid watched batch was accepted.');
    [$status, $json] = $request($watched, $phone);
    $check($status === 200 && $json['ok'] === true, 'Phone could not mark a watched batch.');
    $request($watched, $phone);
    [$status, $json] = $request(['type' => 'get_watched'], $phone, '/api/public.php');
    $check($status === 200 && $json['ids'] === ['v0000000000', 'v0000000060'], 'Browser did not get the same watched IDs.');
    [$status, $json] = $request(['type' => 'bootstrap'], $phone);
    $check($status === 200 && $json['watched'] === ['v0000000000', 'v0000000060'], 'Bootstrap omitted watched state.');
    [$status, , , $html] = $request([], $phone, '/index.php', 'GET');
    $check($status === 200 && !str_contains($html, 'data-video-id="v0000000000"') &&
        str_contains($html, 'data-video-id="v0000000001"'), 'The website rendered a watched video or hid an unwatched one.');
    [$status, $json] = $request(['type' => 'feed_page', 'channels' => '101',
        'before_date' => $cursor['date'], 'before_id' => $cursor['id']], $phone, '/api/public.php');
    $check($status === 200 && $json['videos'] === [], 'Browser pagination resurfaced a watched video.');
    [$status, $json] = $request(['type' => 'channel_feed', 'id' => '101'], $phone, '/api/public.php');
    $check($status === 200 && $json['count'] === 59 && $json['videos'][0]['id'] === 'v0000000001',
        'Browser feed refresh resurfaced a watched video.');
    [$status, $json] = $request(['type' => 'channel_videos', 'youtube_id' => $channel_id], $phone, '/api/public.php');
    $check($status === 200 && !str_contains($json['html'], 'data-video-id="v0000000000"') &&
        str_contains($json['html'], 'data-video-id="v0000000001"'), 'Browser channel view included a watched video.');

    $check(str_contains($html, 'data-mark-watched="v0000000001"') && str_contains($html, 'id="sponsorBlockToggle"'),
        'Browser watched button or SponsorBlock setting is missing.');
    [$status, $json] = $request(['type' => 'mark_watched', 'ids' => 'v0000000001'], $phone, '/api/public.php');
    $check($status === 200 && $json['ok'] === true, 'Browser could not mark a video as watched.');
    [$status, $json] = $request(['type' => 'bootstrap'], $phone);
    $check(in_array('v0000000001', $json['watched'], true), 'Browser watched state did not reach Android.');

    $users = \OAbos\JsonStorage::read("$root/data/users.json");
    $users[] = ['user_id' => '3', 'username' => 'third', 'password' => password_hash('third-password', PASSWORD_DEFAULT), 'admin' => false];
    $write('users.json', $users);
    mkdir("$root/data/user/3", 0700, true);
    $write('user/3/settings.json', ['public_subscriptions' => false]);
    [$status, $json, $new_user] = $request(['type' => 'authenticate', 'username' => 'third', 'password' => 'third-password']);
    [$status, , , $empty_home] = $request([], $new_user, '/index.php', 'GET');
    $check($status === 200 && str_contains($empty_home, 'id="exploreFeedGrid"') &&
        str_contains($empty_home, 'id="starredGrid"') && str_contains($empty_home, 'id="watchLaterGrid"'),
        'A viewer without subscriptions cannot save discoveries.');

    $public_id = 'UC' . str_repeat('b', 22);
    $public_url = "https://www.youtube.com/feeds/videos.xml?channel_id=$public_id";
    $other = ['id' => '902', 'name' => 'New channel', 'url' => $public_url];
    $write('user/2/feed.json', [['id' => '901', 'name' => 'Shared channel', 'url' => $url], $other]);
    $public_videos = [];
    for ($i = 0; $i < 61; $i++) {
        $public_videos[] = ['id' => sprintf('b%010d', $i), 'title' => "Discovery $i",
            'date' => date('c', 1700000000 - $i), 'description' => 'Public video', 'duration' => 80];
    }
    $write('cache/' . md5('channel:' . $public_url) . '.cache', array_merge($public_videos, [$videos[1]]));
    $write('user/2/watched.json', ['b0000000000' => true]);
    $explore = ['type' => 'explore', 'feed' => '1'];
    [$status, $json] = $request($explore, $phone);
    $check($status === 200 && count($json['videos']) === 60 && $json['total'] === 61 &&
        $json['videos'][0]['id'] === 'b0000000000', 'Explore included followed or watched videos, or used another account’s history.');
    $check($json['videos'][0]['youtube_id'] === $public_id && $json['videos'][0]['channel_id'] === '',
        'Explore used a private subscription ID.');
    $check(count($json['profiles']) === 1 && count($json['profiles'][0]['channels']) === 2,
        'Shared subscriptions should remain visible in Profiles.');
    $next = $explore + ['before_date' => $json['cursor']['date'], 'before_id' => $json['cursor']['id']];
    [$status, $json] = $request($next, $phone);
    $check(array_column($json['videos'], 'id') === ['b0000000060'] && $json['cursor'] === null, 'Explore pagination failed.');
    [$status, $json] = $request($explore, $phone, '/api/public.php');
    $check(substr_count($json['html'], 'data-video-id=') === 60 && str_contains($json['html'], 'data-youtube-id="' . $public_id . '"')
        && !str_contains($json['html'], 'data-video-id="v'), 'Explore browser cards did not match the mobile feed.');
    [$status, $json] = $request(['type' => 'explore'], $phone);
    $check(isset($json['profiles']) && !isset($json['videos']), 'Legacy Explore response changed.');
    $write('user/2/settings.json', ['public_subscriptions' => false]);
    [$status, $json] = $request($explore, $phone);
    $check($json['videos'] === [] && $json['profiles'] === [], 'Private subscriptions appeared in Explore.');
    $write('user/2/watched.json', []);
    $write('user/2/settings.json', ['public_subscriptions' => true]);
    $write('user/3/settings.json', ['public_subscriptions' => true]);
    $third_url = 'https://www.youtube.com/feeds/videos.xml?channel_id=UC' . str_repeat('c', 22);
    $write('user/3/feed.json', [$other, ['id' => '903', 'name' => 'Third channel', 'url' => $third_url]]);
    $write('cache/' . md5('channel:' . $third_url) . '.cache', [
        ['id' => 'c0000000000', 'title' => 'Newest', 'date' => date('c', 1700000001), 'duration' => 80]
    ]);
    [$status, $json] = $request($explore, $phone);
    $check($json['total'] === 62 && $json['videos'][0]['id'] === 'c0000000000' &&
        $json['videos'][1]['id'] === 'b0000000000', 'Public feeds were not merged in date order with duplicates removed.');
    $write('user/3/settings.json', ['public_subscriptions' => false]);

    [$status, $pairing] = $request(['type' => 'device_start']);
    $check($status === 200 && strlen($pairing['device_code']) === 64 && strlen($pairing['user_code']) === 9, 'Pairing code creation failed.');
    $stored = \OAbos\JsonStorage::read("$root/data/device_pairings.json");
    $stored_key = hash('sha256', str_replace('-', '', $pairing['user_code']));
    $check($stored[$stored_key]['secret'] === hash('sha256', $pairing['device_code']), 'Pairing secret is not hashed at rest.');
    $poll = ['type' => 'device_poll', 'user_code' => $pairing['user_code'], 'device_code' => $pairing['device_code']];
    [$status, $json] = $request($poll);
    $check($status === 200 && $json['status'] === 'pending', 'Unapproved TV did not wait for approval.');
    [$status] = $request($poll);
    $check($status === 429, 'Fast TV polling was not throttled.');
    [$status] = $request(['type' => 'device_approve', 'user_code' => $pairing['user_code']]);
    $check($status === 401, 'Anonymous client approved a TV.');
    [$status] = $request(['type' => 'device_approve', 'user_code' => $pairing['user_code']], $phone);
    $check($status === 200, 'Phone approval failed.');
    [$status] = $request(array_merge($poll, ['device_code' => 'wrong-secret']));
    $check($status === 404, 'Public user code issued a session without the TV secret.');
    $reset_poll();
    [$status, $json, $tv] = $request($poll);
    $check($status === 200 && $json['status'] === 'approved' && isset($tv['odmin_token']), 'Approved TV did not receive a session.');
    $check($tv['odmin_token'] !== $phone['odmin_token'], 'TV reused the approving phone session.');
    [$status, $json] = $request(['type' => 'bootstrap'], $tv);
    $check($status === 200 && $json['user'] === '1', 'TV session belongs to the wrong account.');
    [$status] = $request($poll);
    $check($status === 404, 'Consumed pairing request could be replayed.');

    [$status, $web_pairing] = $request(['type' => 'device_start']);
    $code = $web_pairing['user_code'];
    [$status, $json, $web, $html, $headers] = $request([], [], '/pair.php?code=' . urlencode($code), 'GET');
    $check($status === 200 && isset($web['oabos_pair_csrf']), 'QR approval page did not create its CSRF token.');
    $check(in_array('referrer-policy: same-origin', array_map('strtolower', $headers), true),
        'QR approval page must preserve Origin on same-origin browser form submissions.');
    $stored = \OAbos\JsonStorage::read("$root/data/device_pairings.json");
    $key = hash('sha256', str_replace('-', '', $code));
    $check($stored[$key]['user_id'] === null, 'Opening a QR link silently approved the TV.');
    [$status] = $request(['action' => 'approve', 'code' => $code], $web, '/pair.php', 'POST', ['Origin: http://' . $address]);
    $check($status === 403, 'Web approval accepted a missing CSRF token.');
    foreach (['null', 'https://untrusted.example'] as $origin) {
        [$status] = $request(['action' => 'login', 'username' => 'first', 'password' => 'first-password',
            'code' => $code, 'csrf' => $web['oabos_pair_csrf']], $web, '/pair.php', 'POST', ['Origin: ' . $origin]);
        $check($status === 403, 'QR browser login accepted an untrusted origin.');
    }
    [$status, $json, $web, $html] = $request(['action' => 'login', 'username' => 'first', 'password' => 'first-password',
        'code' => $code, 'csrf' => $web['oabos_pair_csrf']], $web, '/pair.php', 'POST', ['Origin: http://' . $address]);
    $check($status === 200 && isset($web['odmin_token']) && str_contains($html, 'Diesen TV verbinden'), 'QR browser login failed.');
    $stored = \OAbos\JsonStorage::read("$root/data/device_pairings.json");
    $check($stored[$key]['user_id'] === null, 'Browser login silently approved the TV.');
    [$status, $json, $web, $html] = $request(['action' => 'approve', 'code' => $code, 'csrf' => $web['oabos_pair_csrf']], $web, '/pair.php', 'POST', ['Origin: http://' . $address]);
    $check($status === 200 && str_contains($html, 'Dein TV ist verbunden'), 'Web confirmation did not approve the TV.');
    [$status, $json] = $request(['type' => 'device_poll', 'user_code' => $code, 'device_code' => $web_pairing['device_code']]);
    $check($status === 200 && $json['status'] === 'approved', 'QR-approved request did not complete.');

    [$status, $expired] = $request(['type' => 'device_start']);
    $file = "$root/data/device_pairings.json";
    $stored = \OAbos\JsonStorage::read($file);
    foreach ($stored as &$entry) $entry['expires_at'] = time() - 1;
    unset($entry);
    \OAbos\JsonStorage::write($file, $stored);
    [$status] = $request(['type' => 'device_poll', 'user_code' => $expired['user_code'], 'device_code' => $expired['device_code']]);
    $check($status === 404, 'Expired TV code was accepted.');

    [$status, $json, $second] = $request(['type' => 'authenticate', 'username' => 'second', 'password' => 'second-password']);
    $video = ['type' => 'tv_queue_add', 'id' => 'v0000000000', 'title' => 'Watch on TV', 'channel' => 'Test channel', 'date' => time()];
    [$status] = $request($video);
    $check($status === 401, 'Anonymous client changed the TV watch list.');
    [$status] = $request(array_merge($video, ['id' => '../invalid']), $phone);
    $check($status === 400, 'Invalid TV video ID was accepted.');
    [$status] = $request($video, $phone);
    $check($status === 200, 'Phone could not add a TV video.');
    $request($video, $phone);
    [$status, $json] = $request(['type' => 'tv_queue'], $tv);
    $check($status === 200 && count($json['videos']) === 1 && $json['videos'][0]['title'] === 'Watch on TV', 'TV queue failed to sync or deduplicate.');
    [$status, $json] = $request(['type' => 'tv_queue'], $second);
    $check($status === 200 && $json['videos'] === [], 'Another account can read the TV watch list.');
    $request(['type' => 'tv_queue_remove', 'id' => 'v0000000000'], $second);
    [$status, $json] = $request(['type' => 'tv_queue'], $tv);
    $check(count($json['videos']) === 1, 'Another account removed a TV video.');
    $request(['type' => 'tv_queue_remove', 'id' => 'v0000000000'], $tv);
    [$status, $json] = $request(['type' => 'tv_queue'], $phone);
    $check($json['videos'] === [], 'TV removal did not sync back to the phone.');
    [$status, $json] = $request(['type' => 'bootstrap'], $second);
    $check($json['resetAccounts'] === [], 'Non-admin received admin account data.');
    $check($json['watched'] === [], 'Another account received watched IDs.');
    $request(['type' => 'logout'], $tv);
    [$status] = $request(['type' => 'bootstrap'], $tv);
    $check($status === 401, 'TV session remained valid after sign-out.');
    for ($i = 0; $i < 5; $i++) {
        [$status] = $request(['type' => 'device_start']);
        $check($status === 200, 'Pending request allowance failed.');
    }
    [$status] = $request(['type' => 'device_start']);
    $check($status === 429, 'Excessive pending pairing requests were not throttled.');
    echo "$checks native API, watched-video, pairing, QR approval and TV watch-list checks passed.\n";
} finally {
    proc_terminate($process);
    proc_close($process);
    api_remove_fixture($root);
}
