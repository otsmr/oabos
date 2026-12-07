<?php

namespace ODMIN {

    require_once __DIR__ . "/webauthn.php";
    require_once __DIR__ . "/storage.php";

    use OAbos\JsonStorage;
    use OAbos\StorageException;

    class OAuth {

        private string $users_file;
        private string $sessions_file;
        private string $resets_file;
        // Handle of data/.lock while this request changes the JSON files
        private $lock = null;
        public object $session;
        public ?string $error_message = null;
        // Form field the error belongs to, so the form can focus it
        public ?string $error_field = null;

        public function __construct(?object $config = null) {
            $this->users_file = __DIR__ . "/../data/users.json";
            $this->sessions_file = __DIR__ . "/../data/sessions.json";
            $this->resets_file = __DIR__ . "/../data/password_resets.json";

            $this->session = (object) [
                "token" => "",
                "user_id" => "",
                "user_name" => ""
            ];

            $this->ensure_data_files();
        }

        private function ensure_data_files() {
            $dir = dirname($this->users_file);
            if (!is_dir($dir) && !@mkdir($dir, 0700, true) && !is_dir($dir)) {
                throw new StorageException("Cannot create account storage directory: $dir");
            }
            $this->locked(function () use ($dir) {
                if (!file_exists($this->users_file)) {
                    if (glob($dir . "/user/*", GLOB_ONLYDIR)) {
                        throw new StorageException("Account file is missing but user data exists; restore users.json before continuing.");
                    }
                    $this->save_users([]);
                }
                if ($this->get_users() === [] && glob($dir . "/user/*", GLOB_ONLYDIR)) {
                    throw new StorageException("Account list is empty but user data exists; restore users.json before continuing.");
                }
                if (!file_exists($this->sessions_file)) {
                    $this->save_sessions([]);
                }
            });
        }

        // Every account has an admin flag, false unless set to true by hand in users.json
        private function get_users(): array {
            $users = JsonStorage::read($this->users_file);

            $missing_flag = false;
            foreach ($users as &$user) {
                if (!isset($user['admin'])) {
                    $user['admin'] = false;
                    $missing_flag = true;
                }
            }
            unset($user);
            // Saved from a fresh copy under the lock, so an account added meanwhile is kept
            if ($missing_flag) $this->locked(function () {
                $users = JsonStorage::read($this->users_file);
                foreach ($users as &$user) $user['admin'] = $user['admin'] ?? false;
                unset($user);
                $this->save_users($users);
            });

            return $users;
        }

        private function find_user_index(array $users, string $user_id): ?int {
            foreach ($users as $index => $user) {
                if ((string) $user['user_id'] === $user_id) return $index;
            }
            return null;
        }

        public function is_admin(): bool {
            if (!$this->is_logged_in()) return false;
            $users = $this->get_users();
            $index = $this->find_user_index($users, (string) $this->session->user_id);
            return $index !== null && $users[$index]['admin'] === true;
        }

        // Ids and names of all accounts, for the public subscription lists
        public function get_user_names(): array {
            $names = [];
            foreach ($this->get_users() as $user) {
                $names[(string) $user['user_id']] = (string) $user['username'];
            }
            return $names;
        }

        private function save_users(array $users) {
            $this->write_json($this->users_file, $users);
        }

        private function get_sessions(): array {
            return JsonStorage::read($this->sessions_file);
        }

        private function save_sessions(array $sessions) {
            $this->write_json($this->sessions_file, $sessions);
        }

        private function write_json(string $file, array $data): void {
            JsonStorage::write($file, $data, JSON_PRETTY_PRINT);
        }

        // Read-modify-write of the JSON files runs one request at a time; nested calls share the lock
        private function locked(callable $change) {
            if ($this->lock !== null) return $change();
            $lock = @fopen(dirname($this->users_file) . "/.lock", "c");
            if ($lock === false) {
                throw new StorageException("Cannot open the account storage lock.");
            }
            if (!@flock($lock, LOCK_EX)) {
                fclose($lock);
                throw new StorageException("Cannot acquire the account storage lock.");
            }
            $this->lock = $lock;
            try {
                return $change();
            } finally {
                flock($this->lock, LOCK_UN);
                fclose($this->lock);
                $this->lock = null;
            }
        }

        // Lax: cross-site POSTs (CSRF) come without the cookie, following a link to the app still works
        private function set_token_cookie(string $token, int $expires): void {
            setcookie("odmin_token", $token, [
                "expires" => $expires,
                "path" => "/",
                "secure" => isset($_SERVER['HTTPS']) && $_SERVER['HTTPS'] === 'on',
                "httponly" => true,
                "samesite" => "Lax",
            ]);
        }

        // Browsers send Origin with every POST; one from another site is rejected.
        // Requests without it (scripts, curl) pass, they carry no victim's cookie.
        public static function is_same_origin(): bool {
            if (!isset($_SERVER['HTTP_ORIGIN'])) return true;
            $origin = parse_url((string) $_SERVER['HTTP_ORIGIN']);
            $host = strtolower((string) ($origin['host'] ?? '')) . (isset($origin['port']) ? ":" . $origin['port'] : "");
            return $host !== "" && $host === strtolower((string) ($_SERVER['HTTP_HOST'] ?? ''));
        }

        public function login(string $username, string $password): bool {
            $username = trim($username);
            if (empty($username) || empty($password)) {
                $this->error_message = "Bitte Benutzername und Passwort eingeben.";
                $this->error_field = empty($username) ? "username" : "password";
                return false;
            }

            $users = $this->get_users();
            $lower_username = strtolower($username);

            $found_user = null;
            foreach ($users as $user) {
                if (strtolower($user['username']) === $lower_username) {
                    $found_user = $user;
                    break;
                }
            }

            if (!$found_user || !password_verify($password, $found_user['password'])) {
                $this->error_message = "Ungültiger Benutzername oder Passwort.";
                $this->error_field = "password";
                return false;
            }

            $this->start_session($found_user);
            return true;
        }

        private function start_session(array $found_user): void {
            $token = bin2hex(random_bytes(32));
            $this->locked(function () use ($token, $found_user) {
                $sessions = $this->get_sessions();
                $sessions[$token] = [
                    "user_id" => (string)$found_user['user_id'],
                    "user_name" => $found_user['username'],
                    "created_at" => time()
                ];
                $this->save_sessions($sessions);
            });

            // Set cookie (30 days)
            $this->set_token_cookie($token, time() + 3600 * 24 * 30);

            $this->session->token = $token;
            $this->session->user_id = (string)$found_user['user_id'];
            $this->session->user_name = $found_user['username'];
        }

        // Called only after DevicePairing validates the TV's private device secret
        // and consumes an approval made by an authenticated account owner.
        public function sign_in_paired_device(string $user_id): array {
            $users = $this->get_users();
            $index = $this->find_user_index($users, $user_id);
            if ($index === null) throw new \RuntimeException('The paired account no longer exists.');
            $this->start_session($users[$index]);
            return ['id' => $user_id, 'username' => $users[$index]['username']];
        }

        // Signs the account out everywhere, except for the given session
        private function remove_sessions(string $user_id, string $keep_token = ""): void {
            $this->locked(function () use ($user_id, $keep_token) {
                $sessions = $this->get_sessions();
                foreach ($sessions as $token => $session) {
                    if ((string) $session['user_id'] === $user_id && (string) $token !== $keep_token) {
                        unset($sessions[$token]);
                    }
                }
                $this->save_sessions($sessions);
            });
        }

        private function check_new_password(string $password, string $confirm_password): bool {
            if ($password !== $confirm_password) {
                $this->error_message = "Die Passwörter stimmen nicht überein.";
                $this->error_field = "confirm_password";
                return false;
            }

            if (strlen($password) < 6) {
                $this->error_message = "Das Passwort muss mindestens 6 Zeichen lang sein.";
                $this->error_field = "password";
                return false;
            }

            return true;
        }

        public function register(string $username, string $password, string $confirm_password, string $invite_token = ""): bool {
            $username = trim($username);
            if (empty($username) || empty($password) || empty($confirm_password)) {
                $this->error_message = "Bitte alle Felder ausfüllen.";
                $this->error_field = empty($username) ? "username" : (empty($password) ? "password" : "confirm_password");
                return false;
            }

            // Check invite token loaded from config.json
            $config_file = __DIR__ . "/../data/config.json";
            $config_data = $this->locked(function () use ($config_file) {
                if (!file_exists($config_file)) {
                    $this->write_json($config_file, ["invite_token" => "YT-ABOS-INVITE"]);
                }
                return JsonStorage::read($config_file);
            });
            $expected_token = isset($config_data['invite_token']) ? trim((string)$config_data['invite_token']) : "";

            if (!empty($expected_token) && trim($invite_token) !== $expected_token) {
                $this->error_message = "Ungültiges Einladungstoken.";
                $this->error_field = "invite_token";
                return false;
            }

            if (!$this->check_new_password($password, $confirm_password)) {
                return false;
            }

            // Simple username validation
            if (!preg_match('/^[a-zA-Z0-9_]{3,20}$/', $username)) {
                $this->error_message = "Der Benutzername darf nur Buchstaben, Zahlen und Unterstriche enthalten (3-20 Zeichen).";
                $this->error_field = "username";
                return false;
            }

            // Hash password
            $hashed_password = password_hash($password, PASSWORD_DEFAULT);

            // Name check, new id and save under one lock, so two registrations cannot get the same name or id
            $created = $this->locked(function () use ($username, $hashed_password) {
                $users = $this->get_users();
                $lower_username = strtolower($username);

                foreach ($users as $user) {
                    if (strtolower($user['username']) === $lower_username) {
                        $this->error_message = "Dieser Benutzername ist bereits vergeben.";
                        $this->error_field = "username";
                        return false;
                    }
                }

                // Generate unique sequential integer user ID (represented as string)
                $max_id = 0;
                foreach ($users as $user) {
                    if (isset($user['user_id']) && (int)$user['user_id'] > $max_id) {
                        $max_id = (int)$user['user_id'];
                    }
                }

                $users[] = [
                    "user_id" => (string)($max_id + 1),
                    "username" => $username,
                    "password" => $hashed_password,
                    "admin" => false,
                    "created_at" => time()
                ];

                $this->save_users($users);
                return true;
            });
            if (!$created) return false;

            // Automatically log in the registered user
            return $this->login($username, $password);
        }

        // Other sessions of the account are signed out, the current one stays
        public function change_password(string $current_password, string $password, string $confirm_password): bool {
            return $this->locked(function () use ($current_password, $password, $confirm_password) {
                $users = $this->get_users();
                $index = $this->find_user_index($users, (string) $this->session->user_id);
                if ($index === null) {
                    $this->error_message = "Konto nicht gefunden.";
                    return false;
                }

                if (!password_verify($current_password, $users[$index]['password'])) {
                    $this->error_message = "Das aktuelle Passwort ist falsch.";
                    $this->error_field = "current_password";
                    return false;
                }

                if (!$this->check_new_password($password, $confirm_password)) {
                    return false;
                }

                $users[$index]['password'] = password_hash($password, PASSWORD_DEFAULT);
                $this->save_users($users);
                $this->remove_sessions((string) $users[$index]['user_id'], $this->session->token);
                return true;
            });
        }

        // Password reset links: only a hash of the token is stored, links work for 24 hours
        private function get_resets(): array {
            $resets = file_exists($this->resets_file) ? JsonStorage::read($this->resets_file) : [];
            return array_filter($resets, function ($reset) {
                return $reset['expires'] > time();
            });
        }

        private function save_resets(array $resets) {
            $this->write_json($this->resets_file, $resets);
        }

        // Admins only; replaces earlier links for the same account
        public function create_reset_token(string $user_id): ?string {
            if (!$this->is_admin() || $this->find_user_index($this->get_users(), $user_id) === null) return null;

            $token = bin2hex(random_bytes(32));
            $this->locked(function () use ($user_id, $token) {
                $resets = array_filter($this->get_resets(), function ($reset) use ($user_id) {
                    return (string) $reset['user_id'] !== $user_id;
                });
                $resets[hash('sha256', $token)] = [
                    "user_id" => $user_id,
                    "created_by" => (string) $this->session->user_id,
                    "expires" => time() + 3600 * 24
                ];
                $this->save_resets($resets);
            });
            return $token;
        }

        public function get_reset_user(string $token): ?array {
            $reset = $this->get_resets()[hash('sha256', $token)] ?? null;
            if ($reset === null) return null;
            $users = $this->get_users();
            $index = $this->find_user_index($users, (string) $reset['user_id']);
            return $index === null ? null : $users[$index];
        }

        // Sets the new password, signs the account out everywhere and logs in with it.
        // Under the lock, so a link cannot be used twice by parallel requests.
        public function reset_password(string $token, string $password, string $confirm_password): bool {
            return $this->locked(function () use ($token, $password, $confirm_password) {
                $user = $this->get_reset_user($token);
                if ($user === null) {
                    $this->error_message = "Dieser Link ist ungültig oder abgelaufen.";
                    return false;
                }

                if (!$this->check_new_password($password, $confirm_password)) {
                    return false;
                }

                $users = $this->get_users();
                $index = $this->find_user_index($users, (string) $user['user_id']);
                $users[$index]['password'] = password_hash($password, PASSWORD_DEFAULT);
                $this->save_users($users);

                $resets = $this->get_resets();
                unset($resets[hash('sha256', $token)]);
                $this->save_resets($resets);

                $this->handle_logout();
                $this->remove_sessions((string) $user['user_id']);
                $this->start_session($users[$index]);
                return true;
            });
        }

        // Passkeys are stored with the account: [{id, name, public_key, alg, sign_count, created_at, last_used}]
        public function get_passkeys(): array {
            $users = $this->get_users();
            $index = $this->find_user_index($users, (string) $this->session->user_id);
            if ($index === null) return [];
            return array_map(function ($passkey) {
                return [
                    "id" => $passkey['id'],
                    "name" => $passkey['name'],
                    "created_at" => $passkey['created_at'],
                    "last_used" => $passkey['last_used'] ?? null,
                ];
            }, $users[$index]['passkeys'] ?? []);
        }

        public function passkey_registration_options(): array {
            $users = $this->get_users();
            $index = $this->find_user_index($users, (string) $this->session->user_id);
            $user = $users[$index];

            return [
                "challenge" => WebAuthn::new_challenge("register"),
                "rp" => ["name" => "OwnAbo", "id" => WebAuthn::rp_id()],
                "user" => [
                    "id" => WebAuthn::b64url_encode((string) $user['user_id']),
                    "name" => $user['username'],
                    "displayName" => $user['username'],
                ],
                "pubKeyCredParams" => array_map(function ($alg) {
                    return ["type" => "public-key", "alg" => $alg];
                }, WebAuthn::ALGORITHMS),
                // Already registered authenticators are not offered a second time
                "excludeCredentials" => array_map(function ($passkey) {
                    return ["type" => "public-key", "id" => $passkey['id']];
                }, $user['passkeys'] ?? []),
                "authenticatorSelection" => ["residentKey" => "required", "userVerification" => "required"],
                "attestation" => "none",
                "timeout" => 120000,
            ];
        }

        public function add_passkey(array $data): bool {
            $passkey = WebAuthn::verify_registration($data);
            if (!is_array($passkey)) {
                $this->error_message = $passkey;
                return false;
            }

            return $this->locked(function () use ($data, $passkey) {
                $users = $this->get_users();
                $index = $this->find_user_index($users, (string) $this->session->user_id);
                foreach ($users as $user) {
                    foreach ($user['passkeys'] ?? [] as $existing) {
                        if ($existing['id'] === $passkey['id']) {
                            $this->error_message = "Dieser Passkey ist bereits gespeichert.";
                            return false;
                        }
                    }
                }

                $name = trim(mb_substr((string) ($data['name'] ?? ''), 0, 60));
                $users[$index]['passkeys'][] = array_merge($passkey, [
                    "name" => $name !== "" ? $name : "Passkey",
                    "created_at" => time(),
                    "last_used" => null,
                ]);
                $this->save_users($users);
                return true;
            });
        }

        public function delete_passkey(string $id): void {
            $this->locked(function () use ($id) {
                $users = $this->get_users();
                $index = $this->find_user_index($users, (string) $this->session->user_id);
                $users[$index]['passkeys'] = array_values(array_filter($users[$index]['passkeys'] ?? [], function ($passkey) use ($id) {
                    return $passkey['id'] !== $id;
                }));
                $this->save_users($users);
            });
        }

        // Login without a username: the browser offers the passkeys it has for this site
        public function passkey_login_options(): array {
            return [
                "challenge" => WebAuthn::new_challenge("login"),
                "rpId" => WebAuthn::rp_id(),
                "userVerification" => "required",
                "timeout" => 120000,
            ];
        }

        // Under the lock, so parallel logins compare against the latest sign counter
        public function login_with_passkey(array $data): bool {
            return $this->locked(function () use ($data) {
                $id = (string) ($data['id'] ?? '');
                $users = $this->get_users();
                foreach ($users as $index => $user) {
                    foreach ($user['passkeys'] ?? [] as $key => $passkey) {
                        if ($id === '' || $passkey['id'] !== $id) continue;

                        // The browser names the account the passkey was created for
                        $user_handle = WebAuthn::b64url_decode((string) ($data['userHandle'] ?? ''));
                        if ($user_handle !== '' && $user_handle !== (string) $user['user_id']) break 2;

                        $result = WebAuthn::verify_login($data, $passkey);
                        if ($result !== true) {
                            $this->error_message = $result;
                            return false;
                        }

                        $users[$index]['passkeys'][$key]['sign_count'] = WebAuthn::sign_count(WebAuthn::b64url_decode((string) $data['authenticatorData']));
                        $users[$index]['passkeys'][$key]['last_used'] = time();
                        $this->save_users($users);
                        $this->start_session($user);
                        return true;
                    }
                }

                $this->error_message = "Dieser Passkey ist keinem Konto zugeordnet.";
                return false;
            });
        }

        public function init_session_from_cookie(): bool {
            if (!isset($_COOKIE["odmin_token"])) return false;

            $token = (string) $_COOKIE["odmin_token"];
            $sessions = $this->get_sessions();

            if (!isset($sessions[$token])) {
                $this->handle_logout();
                return false;
            }

            $this->session->token = $token;
            $this->session->user_id = (string)$sessions[$token]["user_id"];
            $this->session->user_name = (string)$sessions[$token]["user_name"];

            return true;
        }

        public function handle_logout(int $status = 0): void {
            if (isset($_COOKIE["odmin_token"])) {
                $token = (string) $_COOKIE["odmin_token"];
                $this->locked(function () use ($token) {
                    $sessions = $this->get_sessions();
                    if (isset($sessions[$token])) {
                        unset($sessions[$token]);
                        $this->save_sessions($sessions);
                    }
                });
            }

            $this->set_token_cookie("", time() - 3600);
            $this->session->token = "";
            $this->session->user_id = "";
            $this->session->user_name = "";
        }

        public function is_logged_in(): bool {
            return !empty($this->session->token);
        }

        public function get_signin_url(string $continue = "/"): string {
            return "index.php?action=login";
        }

        public function get_signout_url(string $continue = "/"): string {
            return "index.php?action=logout";
        }

        public function handle_oauth_code(string $code): bool {
            return false;
        }

        public function handle_continue_location(string $default_location): void {
            header("Location: $default_location");
            die();
        }
    }
}
