<?php

require_once __DIR__ . "/api/auth.php";
require_once __DIR__ . "/api/view.php";
$odmin = new \ODMIN\OAuth();

$auth_error = "";
$default_mode = "login";
// main.js submits the forms in the background and gets JSON, so the typed values stay in the form
$auth_json = ($_POST["ajax"] ?? "") === "1";
// Password reset links created by an admin: index.php?reset=<token>
$reset_token = (string) ($_GET["reset"] ?? $_POST["reset_token"] ?? "");

// Handle Login / Registration POST requests
if ($_SERVER["REQUEST_METHOD"] === "POST" && isset($_POST["auth_action"]) && \ODMIN\OAuth::is_same_origin()) {
    $action = $_POST["auth_action"];
    if ($action === "login") {
        $username = $_POST["username"] ?? "";
        $password = $_POST["password"] ?? "";
        if ($odmin->login($username, $password)) {
            if ($auth_json) die(json_encode(["ok" => true]));
            header("Location: index.php");
            die();
        } else {
            $auth_error = $odmin->error_message;
            $default_mode = "login";
        }
    } elseif ($action === "register") {
        $username = $_POST["username"] ?? "";
        $password = $_POST["password"] ?? "";
        $confirm_password = $_POST["confirm_password"] ?? "";
        $invite_token = $_POST["invite_token"] ?? "";
        if ($odmin->register($username, $password, $confirm_password, $invite_token)) {
            if ($auth_json) die(json_encode(["ok" => true]));
            header("Location: index.php");
            die();
        } else {
            $auth_error = $odmin->error_message;
            $default_mode = "register";
        }
    } elseif ($action === "reset") {
        $password = $_POST["password"] ?? "";
        $confirm_password = $_POST["confirm_password"] ?? "";
        if ($odmin->reset_password($reset_token, $password, $confirm_password)) {
            if ($auth_json) die(json_encode(["ok" => true]));
            header("Location: index.php");
            die();
        } else {
            $auth_error = $odmin->error_message;
        }
    } elseif ($action === "passkey_options") {
        die(json_encode($odmin->passkey_login_options()));
    } elseif ($action === "passkey_login") {
        $credential = json_decode((string) ($_POST["credential"] ?? ""), true);
        if (is_array($credential) && $odmin->login_with_passkey($credential)) {
            die(json_encode(["ok" => true]));
        }
        $auth_error = $odmin->error_message ?? "Anmeldung mit Passkey fehlgeschlagen.";
    }
    if ($auth_json) die(json_encode(["error" => $auth_error, "field" => $odmin->error_field]));
}

// Without JavaScript the page reloads; everything except the passwords is filled in again
function auth_value($mode, $field) {
    global $default_mode;
    return $default_mode === $mode ? htmlspecialchars((string) ($_POST[$field] ?? "")) : "";
}

$odmin->init_session_from_cookie();

// A reset link shows the form for the new password, even when someone else is logged in here
$reset_user = $reset_token !== "" ? $odmin->get_reset_user($reset_token) : null;
if ($reset_user !== null) {
    $default_mode = "reset";
} elseif ($reset_token !== "" && empty($auth_error)) {
    $auth_error = "Dieser Link ist ungültig oder abgelaufen.";
}
$show_auth = !$odmin->is_logged_in() || $reset_user !== null;

// Handle Logout GET requests
if (isset($_GET["action"]) && $_GET["action"] === "logout") {
    $odmin->handle_logout(1);
    header("Location: index.php");
    die();
}

if (!$show_auth) {
  require_once "api/feed.php";
  $db = new DB($odmin->session->user_id);
  $yt_abos = $db->get_content() ?: [];
  // Only cached videos are rendered here, so the page returns right away.
  // main.js downloads the stale channels afterwards and shows the progress.
  $built_feed = build_feed($yt_abos, false);
  $watched = $db->get_watched();
  $feed = unwatched_feed($built_feed["videos"], $watched);
  // Only the first page is rendered, main.js loads the rest while scrolling
  $feed_page = feed_page($feed);
  $stale_channel_ids = $built_feed["stale_channel_ids"];
  $watch_later = $db->get_watch_later();
  $starred = $db->get_starred();
  $settings = $db->get_settings();
  $is_admin = $odmin->is_admin();
  $user_names = $odmin->get_user_names();
  natcasesort($user_names);

  $avatar_urls = [];
  foreach ($yt_abos as $yt_abo) {
    $avatar_urls[(string) $yt_abo->id] = channel_avatar_url($yt_abo);
  }
}

?>

<!DOCTYPE html>
<html lang="de">
<head>
    <meta charset="UTF-8">
    <meta name="viewport" content="width=device-width, initial-scale=1.0, viewport-fit=cover">
    <meta name="referrer" content="strict-origin-when-cross-origin">
    <meta http-equiv="X-UA-Compatible" content="ie=edge">
    <title>OwnAbo</title>

    <meta name="theme-color" content="#0a0a0a">
    <meta name="mobile-web-app-capable" content="yes">
    <meta name="apple-mobile-web-app-capable" content="yes">
    <meta name="apple-mobile-web-app-status-bar-style" content="black-translucent">
    <meta name="apple-mobile-web-app-title" content="OwnAbo">
    <link rel="manifest" href="manifest.webmanifest">
    <link rel="apple-touch-icon" href="img/apple-touch-icon.png">
    <link rel="icon" type="image/svg+xml" href="img/logo.svg">
    <link rel="alternate icon" type="image/png" href="img/logo.png">
    <link rel="stylesheet" href="own.css?v=2.11.0">
    <link rel="stylesheet" href="style.css?v=2.16.0">
    <script>
        // Applied before the first paint, so a resized sidebar does not jump
        try {
            const sidebarWidth = localStorage.getItem('oabos_sidebar_width');
            if (sidebarWidth) document.documentElement.style.setProperty('--sidebar-width', `${sidebarWidth}px`);
        } catch (e) { }
    </script>
</head>
<body>

<?php if ($show_auth): ?>

    <div class="login-wrapper">
        <main class="auth-card" id="authContainer" data-mode="<?php echo $default_mode; ?>">
            <!-- Brand Panel (Left Side) -->
            <div class="auth-brand-side">
                <div class="brand-content">
                    <div class="brand-mark">
                        <img src="img/logo.svg" alt="">
                        <span>OwnAbo</span>
                    </div>
                    <h2 class="brand-headline">Dein YouTube Feed.<br><span class="accent-text">Ohne Ablenkung.</span></h2>
                    <p class="brand-subline">Erlebe deine Abonnements in einem schnellen, datensparenden und werbefreien Dashboard. Keine Algorithmen, nur deine Kanäle.</p>

                    <div class="brand-visual" aria-hidden="true">
                        <div class="visual-card visual-card-1">
                            <div class="visual-avatar"></div>
                            <div class="visual-lines">
                                <div class="visual-line line-long"></div>
                                <div class="visual-line line-short"></div>
                            </div>
                            <div class="visual-badge">Abonniert</div>
                        </div>
                        <div class="visual-card visual-card-2">
                            <div class="visual-play-btn"><?php echo icon("play", 18); ?></div>
                            <div class="visual-progress"></div>
                        </div>
                    </div>
                </div>

                <footer class="brand-footer">
                    <p class='desc'>Ein Service von <a class="clickable" href='https://tsmr.eu' target="_blank">tsmr.eu</a></p>
                </footer>
            </div>

            <!-- Form Panel (Right Side) -->
            <div class="auth-form-side">
                <!-- Loading Overlay -->
                <div class="auth-loading-overlay" id="authLoadingOverlay">
                    <div class="spinner"></div>
                    <p id="authLoadingText">Anmeldung läuft...</p>
                </div>

                <div class="auth-form-content">
                    <div class="auth-mobile-brand">
                        <img src="img/logo.svg" alt="">
                        <span>OwnAbo</span>
                    </div>

                    <header class="auth-form-header">
                        <h3 class="auth-title-login">Willkommen zurück</h3>
                        <h3 class="auth-title-register">Konto erstellen</h3>
                        <h3 class="auth-title-reset">Neues Passwort</h3>
                        <p class="auth-subtitle-login">Melde dich an, um auf deine Feeds zuzugreifen.</p>
                        <p class="auth-subtitle-register">Tritt bei und verwalte deine Kanäle.</p>
                        <p class="auth-subtitle-reset">Lege ein neues Passwort für dein Konto fest. Danach bist du auf allen Geräten abgemeldet.</p>
                    </header>

                    <div class="auth-error-banner" id="authError" role="alert" <?php echo empty($auth_error) ? "hidden" : ""; ?>>
                        <?php echo icon("error"); ?>
                        <span id="authErrorText"><?php echo htmlspecialchars($auth_error); ?></span>
                    </div>

                    <!-- Login Form -->
                    <form method="post" class="auth-form login-form">
                        <input type="hidden" name="auth_action" value="login">
                        <div class="input-group">
                            <input type="text" name="username" placeholder="Benutzername" value="<?php echo auth_value("login", "username"); ?>" autocomplete="username" autocapitalize="off" autocorrect="off" spellcheck="false" required>
                        </div>
                        <div class="input-group">
                            <input type="password" name="password" placeholder="Passwort" autocomplete="current-password" required>
                        </div>
                        <button type="submit" class="button button-primary clickable">Anmelden</button>
                        <button type="button" class="button button-secondary clickable" id="passkeyLogin" hidden><?php echo icon("passkey"); ?>Mit Passkey anmelden</button>
                        <p class="auth-switch-text">Noch kein Konto? <a href="#" class="clickable" id="switchToRegister">Registrieren</a></p>
                    </form>

                    <!-- Register Form -->
                    <form method="post" class="auth-form register-form">
                        <input type="hidden" name="auth_action" value="register">
                        <div class="input-group">
                            <input type="text" name="username" placeholder="Benutzername" value="<?php echo auth_value("register", "username"); ?>" autocomplete="username" autocapitalize="off" autocorrect="off" spellcheck="false" required>
                        </div>
                        <div class="input-group">
                            <input type="password" name="password" placeholder="Passwort" autocomplete="new-password" required>
                        </div>
                        <div class="input-group">
                            <input type="password" name="confirm_password" placeholder="Passwort wiederholen" autocomplete="new-password" required>
                        </div>
                        <div class="input-group">
                            <input type="text" name="invite_token" placeholder="Einladungstoken" value="<?php echo auth_value("register", "invite_token"); ?>" autocapitalize="off" autocorrect="off" spellcheck="false" required autocomplete="off">
                        </div>
                        <button type="submit" class="button button-primary clickable">Registrieren</button>
                        <p class="auth-switch-text">Bereits ein Konto? <a href="#" class="clickable" id="switchToLogin">Anmelden</a></p>
                    </form>

                    <?php if ($reset_user !== null): ?>
                        <!-- Password Reset Form (from a link created by an admin) -->
                        <form method="post" class="auth-form reset-form">
                            <input type="hidden" name="auth_action" value="reset">
                            <input type="hidden" name="reset_token" value="<?php echo htmlspecialchars($reset_token); ?>">
                            <div class="input-group">
                                <input type="text" name="username" value="<?php echo htmlspecialchars($reset_user["username"]); ?>" autocomplete="username" readonly>
                            </div>
                            <div class="input-group">
                                <input type="password" name="password" placeholder="Neues Passwort" autocomplete="new-password" required autofocus>
                            </div>
                            <div class="input-group">
                                <input type="password" name="confirm_password" placeholder="Passwort wiederholen" autocomplete="new-password" required>
                            </div>
                            <button type="submit" class="button button-primary clickable">Passwort speichern</button>
                        </form>
                    <?php endif; ?>
                </div>
            </div>
        </main>
    </div>

<?php else: ?>

    <!-- Your API-Key: <?php echo $db->get_api_key(); ?> -->
    <!-- Your User-ID: <?php echo $odmin->session->user_id; ?> -->
    <!-- API-LINK: https://oabos.de/api.php?api_key=<?php echo $db->get_api_key(); ?>&user_id=<?php echo $odmin->session->user_id; ?> -->

    <?php
        $user_name = $odmin->session->user_name;
        $video_count = count($feed);
        $video_count_text = $video_count === 1 ? "1 Video" : number_format($video_count, 0, ",", ".") . " Videos";
    ?>

    <div class="app-layout">

        <!-- Backdrop for the channel sheet on mobile -->
        <div class="sidebar-overlay" id="sidebarOverlay"></div>

        <aside class="sidebar" id="sidebar" aria-label="Kanäle">
            <div class="sheet-handle" aria-hidden="true"></div>

            <div class="sidebar-top">
                <button type="button" class="icon-btn clickable" data-own-apps aria-label="Apps"></button>
                <a class="brand clickable" href="index.php">
                    <img class="brand-logo" src="img/logo.svg" alt="">
                    <span>OwnAbo</span>
                </a>
            </div>

            <ul class="sub-list sidebar-nav">
                <li class="sub-item">
                    <button type="button" class="sub-filter clickable" data-filter="explore" aria-pressed="false">
                        <span class="sub-icon"><?php echo icon("explore"); ?></span>
                        <span class="sub-name">Entdecken</span>
                    </button>
                </li>
                <li class="sub-item">
                    <button type="button" class="sub-filter clickable" data-filter="ccc" aria-pressed="false">
                        <span class="sub-icon"><?php echo icon("talk"); ?></span>
                        <span class="sub-name">CCC</span>
                    </button>
                </li>
            </ul>

            <div class="sidebar-section-header">
                <span class="sidebar-label">Kanäle</span>
                <h2 class="sheet-title">Deine Kanäle</h2>
                <div class="sidebar-section-actions">
                    <button type="button" class="icon-btn icon-btn-sm clickable" data-action="add-group" aria-label="Neue Gruppe" title="Neue Gruppe">
                        <?php echo icon("new_folder", 18); ?>
                    </button>
                    <button type="button" class="icon-btn icon-btn-sm clickable" data-action="add-channel" aria-label="Kanal hinzufügen" title="Kanal hinzufügen">
                        <?php echo icon("add"); ?>
                    </button>
                </div>
            </div>

            <div class="sidebar-scrollable">
                <ul class="sub-list">
                    <li class="sub-item is-active">
                        <button type="button" class="sub-filter clickable" data-filter="all" aria-pressed="true">
                            <span class="sub-icon"><?php echo icon("subscriptions"); ?></span>
                            <span class="sub-name">Alle Videos</span>
                        </button>
                    </li>
                    <li class="sub-item">
                        <button type="button" class="sub-filter clickable" data-filter="watch-later" aria-pressed="false">
                            <span class="sub-icon"><?php echo icon("playlist_play"); ?></span>
                            <span class="sub-name">Autoplay</span>
                            <span class="sub-count" id="watchLaterCount"><?php echo count($watch_later) ?: ""; ?></span>
                        </button>
                    </li>
                    <li class="sub-item">
                        <button type="button" class="sub-filter clickable" data-filter="starred" aria-pressed="false">
                            <span class="sub-icon"><?php echo icon("star"); ?></span>
                            <span class="sub-name">Favoriten</span>
                            <span class="sub-count" id="starredCount"><?php echo count($starred) ?: ""; ?></span>
                        </button>
                    </li>
                </ul>

                <!-- Groups and channels, rendered by main.js (drag channels into groups) -->
                <div class="channel-nav" id="channelNav"></div>
            </div>

            <div class="sidebar-footer">
                <button type="button" class="user-info clickable" data-action="open-settings" title="Einstellungen">
                    <span class="user-avatar"><?php echo htmlspecialchars(channel_initial($user_name)); ?></span>
                    <span class="username"><?php echo htmlspecialchars($user_name); ?></span>
                    <span class="user-info-icon"><?php echo icon("settings", 18); ?></span>
                </button>
                <a class="logout-btn clickable" href='<?php echo $odmin->get_signout_url(); ?>'>
                    <?php echo icon("logout", 18); ?>
                    Abmelden
                </a>
            </div>

            <div class="sidebar-resizer" id="sidebarResizer" role="separator" aria-orientation="vertical" aria-label="Breite der Seitenleiste" tabindex="0"></div>
        </aside>

        <main class="content-area">
            <header class="app-header" id="appHeader">
                <div class="app-bar">
                    <button type="button" class="icon-btn clickable app-bar-mobile-only" data-own-apps aria-label="Apps"></button>
                    <a class="brand clickable" href="index.php">
                        <img class="brand-logo" src="img/logo.svg" alt="">
                        <span>OwnAbo</span>
                    </a>

                    <div class="feed-heading">
                        <h1 id="feedTitle">Alle Videos</h1>
                        <span class="feed-count" id="feedCount"><?php echo $video_count_text; ?></span>
                    </div>

                    <div class="app-bar-actions">
                        <button type="button" class="icon-btn clickable" id="refreshButton" aria-label="Feed aktualisieren" title="Feed aktualisieren">
                            <?php echo icon("refresh"); ?>
                        </button>
                        <button type="button" class="icon-btn clickable app-bar-mobile-only" data-action="add-channel" aria-label="Kanal hinzufügen">
                            <?php echo icon("add", 24); ?>
                        </button>
                        <button type="button" class="icon-btn account-btn clickable app-bar-mobile-only" id="mobileSidebarToggle" aria-label="Kanäle und Konto">
                            <span class="user-avatar"><?php echo htmlspecialchars(channel_initial($user_name)); ?></span>
                        </button>
                    </div>
                </div>

                <nav class="chip-bar" id="chipBar" aria-label="Filter"></nav>

                <div class="feed-progress" id="feedProgress" hidden>
                    <span class="feed-progress-bar" id="feedProgressBar"></span>
                </div>
            </header>

            <div class="feed-wrapper">
                <div id="feedViews">
                <?php if (empty($yt_abos)): ?>
                    <div class="empty-state" id="noChannels">
                        <div class="empty-state-icon"><?php echo icon("subscriptions", 32); ?></div>
                        <h2>Noch keine Kanäle</h2>
                        <p>Füge deinen ersten YouTube-Kanal hinzu. Neue Videos erscheinen dann hier, ohne Werbung und ohne Algorithmus.</p>
                        <button type="button" class="button button-primary clickable" data-action="add-channel"><?php echo icon("add"); ?>Kanal hinzufügen</button>
                    </div>
                <?php endif; ?>
                    <ul class="feed-grid" id="feedGrid">
                        <?php foreach ($feed_page["videos"] as $item): ?>
                            <?php echo render_video_card($item, $avatar_urls[$item->channel_id] ?? null); ?>
                        <?php endforeach; ?>
                        <?php if (empty($feed) && !empty($stale_channel_ids)): ?>
                            <?php for ($i = 0; $i < 6; $i++): ?>
                                <li class="feed-skeleton" aria-hidden="true">
                                    <span class="skeleton-thumbnail"></span>
                                    <span class="skeleton-info">
                                        <span class="skeleton-avatar"></span>
                                        <span class="skeleton-lines">
                                            <span class="skeleton-line"></span>
                                            <span class="skeleton-line skeleton-line-short"></span>
                                        </span>
                                    </span>
                                </li>
                            <?php endfor; ?>
                        <?php endif; ?>
                    </ul>
                    <div class="feed-more" id="feedMore" aria-label="Weitere Videos werden geladen" hidden>
                        <span class="feed-status-spinner" aria-hidden="true"></span>
                    </div>
                    <div class="empty-state" id="feedEmpty" <?php echo !empty($yt_abos) && empty($feed) && empty($stale_channel_ids) ? "" : "hidden"; ?>>
                        <div class="empty-state-icon"><?php echo icon("subscriptions", 32); ?></div>
                        <h2>Keine neuen Videos</h2>
                        <p>Hier erscheinen neue Videos deiner Kanäle.</p>
                    </div>
                    <p id="channelFeedEmpty" class="feed-empty" role="status" hidden>Keine Videos für diesen Kanal.</p>

                    <ul class="feed-grid" id="watchLaterGrid" data-title="Autoplay" hidden>
                        <?php foreach ($watch_later as $item): ?>
                            <?php echo render_video_card((object) array_merge($item, ["img" => "/img/youtube.php?id=" . $item["id"]]), $avatar_urls[$item["channel_id"]] ?? null); ?>
                        <?php endforeach; ?>
                    </ul>
                    <div class="empty-state" id="watchLaterEmpty" hidden>
                        <div class="empty-state-icon"><?php echo icon("playlist_play", 32); ?></div>
                        <h2>Autoplay ist leer</h2>
                        <p>Tippe bei einem Video auf das Listen-Symbol, um es hier einzureihen. Endet ein Video, startet automatisch das nächste aus dieser Liste.</p>
                    </div>

                    <!-- Starred videos stay here independent of the feed, also after the channel is removed -->
                    <ul class="feed-grid" id="starredGrid" data-title="Favoriten" hidden>
                        <?php foreach ($starred as $item): ?>
                            <?php echo render_video_card((object) array_merge($item, ["img" => "/img/youtube.php?id=" . $item["id"]]), $avatar_urls[$item["channel_id"]] ?? (!empty($item["youtube_id"]) ? "/img/avatar.php?id=" . $item["youtube_id"] : null)); ?>
                        <?php endforeach; ?>
                    </ul>
                    <div class="empty-state" id="starredEmpty" hidden>
                        <div class="empty-state-icon"><?php echo icon("star", 32); ?></div>
                        <h2>Noch keine Favoriten</h2>
                        <p>Tippe bei einem Video auf den Stern, um es hier aufzuheben. Favoriten bleiben auch dann, wenn das Video längst aus dem Feed verschwunden ist.</p>
                    </div>
                </div>

                <!-- Explore: public subscriptions of other accounts, rendered by main.js -->
                <section class="explore" id="exploreView" hidden>
                    <div class="explore-modes" role="group" aria-label="Ansicht">
                        <button type="button" class="button button-secondary clickable" id="exploreFeedButton" aria-pressed="true"><?php echo icon("play", 18); ?>Videos</button>
                        <button type="button" class="button button-secondary clickable" id="exploreProfilesButton" aria-pressed="false"><?php echo icon("people", 18); ?>Profile</button>
                    </div>
                    <div id="exploreFeed">
                        <ul class="feed-grid" id="exploreFeedGrid" data-title="Entdecken"></ul>
                        <div class="feed-more" id="exploreMore" hidden>
                            <button type="button" class="button button-secondary clickable">Mehr laden</button>
                        </div>
                        <p class="feed-empty" id="exploreFeedEmpty" hidden>Keine neuen Videos aus öffentlichen Abos.</p>
                    </div>
                    <ul class="explore-grid" id="exploreProfiles" hidden></ul>

                    <div id="exploreProfile" hidden>
                        <button type="button" class="explore-back clickable" id="exploreBack"><?php echo icon("arrow_back", 18); ?>Alle Profile</button>
                        <header class="explore-profile-header">
                            <span class="channel-avatar" id="exploreProfileAvatar" aria-hidden="true"></span>
                            <div>
                                <h2 id="exploreProfileName"></h2>
                                <p class="explore-profile-meta" id="exploreProfileMeta"></p>
                            </div>
                        </header>
                        <div id="exploreChannels"></div>
                    </div>

                    <!-- A channel from a profile with its recent videos -->
                    <div id="exploreChannel" hidden>
                        <button type="button" class="explore-back clickable" id="exploreChannelBack"><?php echo icon("arrow_back", 18); ?><span id="exploreChannelBackLabel"></span></button>
                        <header class="explore-profile-header">
                            <span class="channel-avatar" id="exploreChannelAvatar" aria-hidden="true"></span>
                            <div class="explore-profile-text">
                                <h2 id="exploreChannelName"></h2>
                                <p class="explore-profile-meta" id="exploreChannelMeta"></p>
                            </div>
                            <span id="exploreChannelSubscribe"></span>
                        </header>
                        <ul class="feed-grid" id="exploreVideos"></ul>
                        <div class="explore-loading" id="exploreVideosLoading" hidden>
                            <div class="spinner"></div>
                        </div>
                        <p class="feed-empty" id="exploreVideosEmpty" hidden>Keine Videos gefunden.</p>
                    </div>

                    <div class="explore-loading" id="exploreLoading" hidden>
                        <div class="spinner"></div>
                    </div>

                    <div class="empty-state" id="exploreEmpty" hidden>
                        <div class="empty-state-icon"><?php echo icon("people", 32); ?></div>
                        <h2>Noch keine öffentlichen Abos</h2>
                        <p>Sobald jemand seine Abos in den Einstellungen öffentlich macht, erscheint er hier.</p>
                        <button type="button" class="button button-secondary clickable" data-action="open-settings"><?php echo icon("settings"); ?>Einstellungen</button>
                    </div>
                </section>

                <!-- CCC: conferences and talks from media.ccc.de, rendered by ccc.js -->
                <section id="cccView" hidden>
                    <div id="cccHome">
                        <div class="explore-modes" role="group" aria-label="Ansicht">
                            <button type="button" class="button button-secondary clickable" id="cccCongressButton" aria-pressed="true">Congress</button>
                            <button type="button" class="button button-secondary clickable" id="cccAllButton" aria-pressed="false">Alle Veranstaltungen</button>
                        </div>
                        <ul class="explore-grid ccc-grid" id="cccConferences"></ul>
                    </div>
                    <div id="cccConference" hidden>
                        <button type="button" class="explore-back clickable" id="cccBack"><?php echo icon("arrow_back", 18); ?>Alle Konferenzen</button>
                        <ul class="feed-grid" id="cccTalks"></ul>
                    </div>
                    <div class="explore-loading" id="cccLoading" hidden>
                        <div class="spinner"></div>
                    </div>
                    <div class="empty-state" id="cccError" role="alert" hidden>
                        <p id="cccErrorText"></p>
                        <button type="button" class="button button-secondary clickable" id="cccRetry">Erneut versuchen</button>
                    </div>
                </section>
            </div>
        </main>

    </div>

    <!-- Video Player (standard, cinema and mini mode) -->
    <div class="player" id="player" data-mode="closed" data-cinema="false" hidden>
        <div class="player-backdrop" data-player-action="close"></div>
        <section class="player-window" role="dialog" aria-modal="true" aria-labelledby="playerTitle" tabindex="-1">
            <div class="player-topbar">
                <button type="button" class="icon-btn clickable" data-player-action="minimize" aria-label="Minimieren">
                    <?php echo icon("chevron_down", 28); ?>
                </button>
                <button type="button" class="icon-btn clickable" data-player-action="close" aria-label="Schließen">
                    <?php echo icon("close", 24); ?>
                </button>
            </div>

            <div class="player-video" id="playerVideo"></div>

            <div class="player-scroll">
                <div class="player-details">
                    <div class="player-meta">
                        <h2 class="player-title" id="playerTitle"></h2>
                        <p class="player-subtitle">
                            <button type="button" class="player-channel clickable" id="playerChannelButton" data-player-action="channel" title="Videos des Kanals anzeigen">
                                <span class="channel-avatar" id="playerChannelAvatar" aria-hidden="true"></span>
                                <span class="player-channel-name" id="playerChannel"></span>
                            </button>
                            <span class="meta-dot" aria-hidden="true">&bull;</span>
                            <span id="playerTime"></span>
                        </p>
                    </div>
                    <div class="player-actions">
                        <button type="button" class="player-btn clickable" data-player-action="minimize" title="Mini-Player (i)">
                            <?php echo icon("mini_player"); ?><span class="player-btn-label">Mini-Player</span>
                        </button>
                        <button type="button" class="player-btn clickable" data-player-action="cinema" aria-pressed="false" title="Kinomodus (t)">
                            <?php echo icon("cinema"); ?><span class="player-btn-label">Kinomodus</span>
                        </button>
                        <button type="button" class="player-btn clickable" data-player-action="pip" title="Bild-im-Bild" hidden>
                            <?php echo icon("pip"); ?><span class="player-btn-label">Bild-im-Bild</span>
                        </button>
                        <button type="button" class="player-btn clickable" data-player-action="watch-later" aria-pressed="false" title="Zu Autoplay hinzufügen">
                            <?php echo icon("playlist_add"); ?><span class="player-btn-label">Autoplay</span>
                        </button>
                        <button type="button" class="player-btn player-star-btn clickable" data-player-action="star" aria-pressed="false" title="Zu Favoriten hinzufügen">
                            <?php echo icon("star"); ?><?php echo icon("star_filled"); ?><span class="player-btn-label">Favorit</span>
                        </button>
                        <button type="button" class="player-btn player-btn-icon clickable" data-mark-watched="" aria-label="Als gesehen markieren" title="Als gesehen markieren">
                            <?php echo icon("watched"); ?>
                        </button>
                        <a class="player-btn clickable" id="playerYoutubeLink" href="https://www.youtube.com/" target="_blank" rel="noopener noreferrer" title="Auf YouTube öffnen">
                            <?php echo icon("open_external"); ?><span class="player-btn-label">YouTube</span>
                        </a>
                        <button type="button" class="player-btn player-btn-icon clickable" data-player-action="close" aria-label="Schließen" title="Schließen (Esc)">
                            <?php echo icon("close"); ?>
                        </button>
                    </div>
                </div>

                <section class="player-description" id="playerDescription" hidden>
                    <p class="player-description-meta" id="playerDescriptionMeta"></p>
                    <p class="talk-tags" id="playerTags" hidden></p>
                    <div class="player-description-text" id="playerDescriptionText"></div>
                    <button type="button" class="player-description-toggle clickable" id="playerDescriptionToggle" aria-expanded="false" aria-controls="playerDescriptionText">Mehr anzeigen</button>
                </section>

                <section class="player-more" id="playerMore" hidden>
                    <h3 id="playerMoreTitle"></h3>
                    <div class="player-more-list" id="playerMoreList"></div>
                </section>
            </div>

            <div class="player-mini-bar">
                <span class="player-mini-title" id="playerMiniTitle"></span>
                <button type="button" class="icon-btn icon-btn-sm clickable" data-player-action="expand" aria-label="Vergrößern" title="Vergrößern (i)">
                    <?php echo icon("expand", 18); ?>
                </button>
                <button type="button" class="icon-btn icon-btn-sm clickable" data-player-action="close" aria-label="Schließen" title="Schließen">
                    <?php echo icon("close", 18); ?>
                </button>
            </div>
        </section>
    </div>

    <!-- Feed loading status and results -->
    <div class="feed-status" id="feedStatus" role="status" aria-live="polite" hidden>
        <span class="feed-status-spinner" id="feedStatusSpinner" aria-hidden="true"></span>
        <span id="feedStatusText"></span>
    </div>

    <!-- Add Channel Modal -->
    <div id="addChannelModal" class="modal-backdrop">
        <div class="modal-card" role="dialog" aria-modal="true" aria-labelledby="addChannelTitle">
            <div class="modal-header">
                <h3 id="addChannelTitle">Kanal hinzufügen</h3>
                <button type="button" class="icon-btn clickable" id="closeAddChannelModal" aria-label="Schließen"><?php echo icon("close"); ?></button>
            </div>
            <div class="modal-body">
                <form id="addChannelForm">
                    <p class="modal-instructions">Füg die URL eines YouTube-Kanals (z.B. <code>youtube.com/@Kanalname</code>) oder eines Videos ein. Der Kanal wird automatisch ermittelt.</p>
                    <div class="input-group">
                        <input type="text" id="channelUrlInput" placeholder="https://www.youtube.com/watch?v=..." inputmode="url" enterkeyhint="go" autocapitalize="off" autocorrect="off" spellcheck="false" required autocomplete="off">
                    </div>
                    <div id="addChannelError" class="modal-error-message" style="display: none;"></div>
                    <div class="modal-actions">
                        <button type="button" class="button button-secondary clickable" id="cancelAddChannel">Abbrechen</button>
                        <button type="submit" class="button button-primary clickable" id="submitAddChannel">Hinzufügen</button>
                    </div>
                </form>
                <div id="addChannelLoading" class="modal-loading" style="display: none;">
                    <div class="spinner"></div>
                    <p>Kanaldaten werden geladen...</p>
                </div>
            </div>
        </div>
    </div>

    <!-- Create / Rename Group Modal -->
    <div id="groupModal" class="modal-backdrop">
        <div class="modal-card" role="dialog" aria-modal="true" aria-labelledby="groupModalTitle">
            <div class="modal-header">
                <h3 id="groupModalTitle">Neue Gruppe</h3>
                <button type="button" class="icon-btn clickable" data-action="close-modal" aria-label="Schließen"><?php echo icon("close"); ?></button>
            </div>
            <div class="modal-body">
                <form id="groupForm">
                    <p class="modal-instructions">Ziehe Kanäle in der Seitenleiste auf eine Gruppe, um sie einzusortieren.</p>
                    <div class="input-group">
                        <input type="text" id="groupNameInput" placeholder="Name der Gruppe" maxlength="40" enterkeyhint="done" required autocomplete="off">
                    </div>
                    <div class="modal-actions">
                        <button type="button" class="button button-secondary clickable" data-action="close-modal">Abbrechen</button>
                        <button type="submit" class="button button-primary clickable" id="groupSubmit">Erstellen</button>
                    </div>
                </form>
            </div>
        </div>
    </div>

    <!-- Account settings, opened from the account in the sidebar -->
    <div id="settingsModal" class="modal-backdrop">
        <div class="modal-card" role="dialog" aria-modal="true" aria-labelledby="settingsTitle">
            <div class="modal-header">
                <h3 id="settingsTitle">Einstellungen</h3>
                <button type="button" class="icon-btn clickable" data-action="close-modal" aria-label="Schließen"><?php echo icon("close"); ?></button>
            </div>
            <div class="modal-body">
                <div class="settings-account">
                    <span class="user-avatar"><?php echo htmlspecialchars(channel_initial($user_name)); ?></span>
                    <div>
                        <p class="settings-label"><?php echo htmlspecialchars($user_name); ?></p>
                        <p class="settings-hint"><?php echo count($yt_abos) === 1 ? "1 Kanal abonniert" : count($yt_abos) . " Kanäle abonniert"; ?></p>
                    </div>
                </div>
                <div class="settings-options">
                    <a class="settings-row settings-link clickable" href="pair.php">
                        <span class="settings-option-icon" aria-hidden="true"><?php echo icon("tv"); ?></span>
                        <span class="settings-copy">
                            <span class="settings-label">TV verbinden</span>
                            <span class="settings-hint">Code vom TV eingeben oder QR-Code scannen.</span>
                        </span>
                        <span class="settings-link-arrow" aria-hidden="true"><?php echo icon("chevron_down"); ?></span>
                    </a>
                    <label class="settings-row">
                        <span class="settings-copy">
                            <span class="settings-label" id="sponsorBlockLabel">SponsorBlock</span>
                            <span class="settings-hint" id="sponsorBlockHint">Sponsorensegmente in diesem Browser automatisch überspringen.</span>
                        </span>
                        <input type="checkbox" class="switch" id="sponsorBlockToggle" role="switch" aria-labelledby="sponsorBlockLabel" aria-describedby="sponsorBlockHint" checked>
                    </label>
                    <label class="settings-row">
                        <span class="settings-copy">
                            <span class="settings-label" id="publicSubscriptionsLabel">Abos öffentlich</span>
                            <span class="settings-hint" id="publicSubscriptionsHint">Deine Kanäle und Gruppen sind unter „Entdecken“ sichtbar. Verlauf, Autoplay und Favoriten bleiben privat.</span>
                        </span>
                        <input type="checkbox" class="switch" id="publicSubscriptionsToggle" role="switch" aria-labelledby="publicSubscriptionsLabel" aria-describedby="publicSubscriptionsHint" <?php echo $settings["public_subscriptions"] ? "checked" : ""; ?>>
                    </label>
                </div>
                <div id="settingsError" class="modal-error-message" hidden>Speichern fehlgeschlagen. Bitte versuche es erneut.</div>

                <section class="settings-section">
                    <h4 class="settings-section-title">Sicherheit</h4>

                    <details class="settings-details" id="passwordDetails">
                        <summary class="settings-row clickable">
                            <span>
                                <span class="settings-label">Passwort ändern</span>
                                <span class="settings-hint">Andere Geräte werden danach abgemeldet.</span>
                            </span>
                            <span class="settings-details-icon"><?php echo icon("chevron_down"); ?></span>
                        </summary>
                        <form id="passwordForm" class="settings-form">
                            <input type="text" name="username" value="<?php echo htmlspecialchars($user_name); ?>" autocomplete="username" hidden>
                            <div class="input-group">
                                <input type="password" name="current_password" placeholder="Aktuelles Passwort" autocomplete="current-password" required>
                            </div>
                            <div class="input-group">
                                <input type="password" name="password" placeholder="Neues Passwort" autocomplete="new-password" required>
                            </div>
                            <div class="input-group">
                                <input type="password" name="confirm_password" placeholder="Neues Passwort wiederholen" autocomplete="new-password" required>
                            </div>
                            <div id="passwordError" class="modal-error-message" hidden></div>
                            <p id="passwordSuccess" class="settings-success" role="status" hidden>Passwort geändert.</p>
                            <div class="settings-form-actions">
                                <button type="submit" class="button button-primary clickable">Passwort speichern</button>
                            </div>
                        </form>
                    </details>

                    <div class="settings-block">
                        <span class="settings-label">Passkeys</span>
                        <span class="settings-hint">Melde dich ohne Passwort mit Fingerabdruck, Gesicht oder der Geräte-PIN an.</span>
                        <ul class="passkey-list" id="passkeyList"></ul>
                        <div id="passkeyError" class="modal-error-message" hidden></div>
                        <button type="button" class="button button-secondary clickable" id="addPasskey"><?php echo icon("add"); ?>Passkey hinzufügen</button>
                    </div>
                </section>

                <?php if ($is_admin): ?>
                    <section class="settings-section">
                        <h4 class="settings-section-title">Verwaltung</h4>
                        <form id="resetLinkForm" class="settings-block">
                            <label class="settings-label" for="resetUserSelect">Passwort zurücksetzen</label>
                            <span class="settings-hint">Erstellt einen Link, mit dem ein neues Passwort festgelegt wird. Er ist 24 Stunden gültig und nur einmal nutzbar.</span>
                            <div class="settings-inline">
                                <div class="input-group">
                                    <select id="resetUserSelect" name="user_id" required>
                                        <option value="" disabled selected>Benutzer wählen</option>
                                        <?php foreach ($user_names as $id => $name): ?>
                                            <option value="<?php echo htmlspecialchars($id); ?>"><?php echo htmlspecialchars($name); ?></option>
                                        <?php endforeach; ?>
                                    </select>
                                </div>
                                <button type="submit" class="button button-secondary clickable">Link erstellen</button>
                            </div>
                            <div class="settings-inline" id="resetLinkResult" hidden>
                                <div class="input-group">
                                    <input type="text" id="resetLinkOutput" readonly aria-label="Link zum Zurücksetzen">
                                </div>
                                <button type="button" class="button button-primary clickable" id="copyResetLink"><?php echo icon("copy", 18); ?><span id="copyResetLabel">Kopieren</span></button>
                            </div>
                            <div id="resetLinkError" class="modal-error-message" hidden></div>
                        </form>
                    </section>
                <?php endif; ?>
            </div>
        </div>
    </div>

    <!-- Confirmation before removing a channel or group -->
    <div id="confirmModal" class="modal-backdrop">
        <div class="modal-card" role="alertdialog" aria-modal="true" aria-labelledby="confirmTitle" aria-describedby="confirmText">
            <div class="modal-header">
                <h3 id="confirmTitle"></h3>
                <button type="button" class="icon-btn clickable" data-action="close-modal" aria-label="Schließen"><?php echo icon("close"); ?></button>
            </div>
            <div class="modal-body">
                <p class="modal-instructions" id="confirmText"></p>
                <div class="modal-actions">
                    <button type="button" class="button button-secondary clickable" data-action="close-modal">Abbrechen</button>
                    <button type="button" class="button button-danger clickable" id="confirmSubmit"></button>
                </div>
            </div>
        </div>
    </div>

<?php endif; ?>

    <?php if (!$show_auth): ?>
        <script>
            window.serverUserId = <?php echo json_encode($odmin->session->user_id); ?>;
            window.serverWatchProgress = <?php echo json_encode($db->get_watch_progress()); ?>;
            window.serverWatched = <?php echo json_encode(array_map("strval", array_keys($watched))); ?>;
            window.staleChannelIds = <?php echo json_encode($stale_channel_ids); ?>;
            window.feedPage = <?php echo json_encode([
                "cursor" => $feed_page["cursor"],
                "counts" => feed_channel_counts($feed),
            ]); ?>;
            window.subscriptions = <?php echo json_encode(array_map("channel_info", $yt_abos)); ?>;
            window.channelGroups = <?php echo json_encode($db->get_groups()); ?>;
            window.passkeys = <?php echo json_encode($odmin->get_passkeys()); ?>;
            window.appIcons = <?php echo json_encode([
                "add" => icon("add", 18),
                "check" => icon("check", 18),
                "chevron" => icon("chevron_down", 18),
                "delete" => icon("delete", 18),
                "edit" => icon("edit", 16),
                "folder" => icon("folder", 16),
                "passkey" => icon("passkey", 18),
                "play" => icon("play", 32),
                "star" => icon("star", 18),
                "star_filled" => icon("star_filled", 18),
                "play_small" => icon("play", 14),
            ]); ?>;
        </script>
    <?php endif; ?>
    <script src="sponsorblock.js?v=2.13.0" defer></script>
    <script src="ccc.js?v=1.1.0" defer></script>
    <script src="main.js?v=2.16.0" defer></script>
    <script src="own-apps.js?v=1.0.0" defer></script>

</body>
</html>
