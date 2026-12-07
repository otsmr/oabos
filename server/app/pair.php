<?php
require_once __DIR__ . '/api/auth.php';
require_once __DIR__ . '/api/devices.php';

header('Cache-Control: no-store');
// Form POSTs need their Origin header for the same-origin check below.
// Keep referrers on this site only so pairing codes do not leak to other sites.
header('Referrer-Policy: same-origin');
header('X-Frame-Options: DENY');
header("Content-Security-Policy: default-src 'self'; style-src 'self' 'unsafe-inline'; frame-ancestors 'none'; form-action 'self'; base-uri 'none'");
$error = '';
$done = false;
$code = (string) ($_POST['code'] ?? $_GET['code'] ?? '');
$csrf = (string) ($_COOKIE['oabos_pair_csrf'] ?? '');
if (!preg_match('/^[a-f0-9]{64}$/', $csrf)) {
    $csrf = bin2hex(random_bytes(32));
    setcookie('oabos_pair_csrf', $csrf, ['expires' => time() + 1800, 'path' => '/',
        'secure' => isset($_SERVER['HTTPS']) && $_SERVER['HTTPS'] === 'on', 'httponly' => true, 'samesite' => 'Strict']);
}
try {
    $auth = new \ODMIN\OAuth();
    $auth->init_session_from_cookie();
    if ($_SERVER['REQUEST_METHOD'] === 'POST') {
        if (!\ODMIN\OAuth::is_same_origin() || !hash_equals($csrf, (string) ($_POST['csrf'] ?? ''))) {
            http_response_code(403);
            $error = 'Bitte öffne die Seite erneut und versuche es noch einmal.';
        } elseif (($_POST['action'] ?? '') === 'login') {
            if (!$auth->login((string) ($_POST['username'] ?? ''), (string) ($_POST['password'] ?? ''))) $error = $auth->error_message;
        } elseif (($_POST['action'] ?? '') === 'approve' && $auth->is_logged_in()) {
            (new \OAbos\DevicePairing(__DIR__ . '/data'))->approve($code, $auth->session->user_id);
            $done = true;
        }
    }
} catch (\OAbos\DeviceException $exception) {
    $error = $exception->getMessage();
} catch (\OAbos\StorageException $exception) {
    error_log((string) $exception);
    http_response_code(503);
    $error = 'Der Serverspeicher ist momentan nicht verfügbar.';
}
function pair_escape($value) { return htmlspecialchars((string) $value, ENT_QUOTES, 'UTF-8'); }
?>
<!doctype html>
<html lang="de"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>TV verbinden · OAbos</title>
<style>
body{margin:0;background:#111817;color:#edf4ee;font:18px/1.5 system-ui,sans-serif;display:grid;min-height:100vh;place-items:center}
main{max-width:440px;margin:24px;padding:32px;background:#1c2724;border-radius:20px}
h1{margin-top:0}label{display:block;margin:16px 0}input,button{box-sizing:border-box;width:100%;padding:14px;border:1px solid #718a7b;border-radius:8px;font:inherit}
input{display:block;margin-top:6px;background:#111817;color:inherit}button{background:#b3e2be;color:#102117;cursor:pointer;margin-top:16px}a{color:#b3e2be}.error{color:#ffb4ab}
</style></head><body><main>
<h1>TV verbinden</h1>
<?php if ($error): ?><p class="error" role="alert"><?= pair_escape($error) ?></p><?php endif; ?>
<?php if ($done): ?>
<p>Dein TV ist verbunden. Du kannst diese Seite schließen und am TV fortfahren.</p>
<?php else: ?>
<p>Gib den Code ein, der auf deinem TV angezeigt wird. Bestätige nur einen TV, den du selbst verbinden möchtest.</p>
<form method="post">
<input type="hidden" name="csrf" value="<?= pair_escape($csrf) ?>">
<label>TV-Code<input name="code" value="<?= pair_escape($code) ?>" required maxlength="9" autocomplete="off" autocapitalize="characters" spellcheck="false" placeholder="ABCD-EFGH"></label>
<?php if (isset($auth) && $auth->is_logged_in()): ?>
<p>Verbinden mit <strong><?= pair_escape($auth->session->user_name) ?></strong></p>
<button name="action" value="approve">Diesen TV verbinden</button>
<?php else: ?>
<label>Benutzername<input name="username" required autocomplete="username"></label>
<label>Passwort<input type="password" name="password" required autocomplete="current-password"></label>
<button name="action" value="login">Anmelden</button>
<?php endif; ?>
</form>
<?php endif; ?>
<p><a href="index.php">Zurück zu OAbos</a></p>
</main></body></html>
