<?php

namespace ODMIN {

    // Minimal WebAuthn (passkey) verification without external libraries.
    // The browser hands over the public key as SPKI (getPublicKey()), so no CBOR parsing is needed.
    // Only ES256 (-7) and RS256 (-257) are accepted, both verify with openssl_verify.
    class WebAuthn {

        const ALGORITHMS = [-7, -257];

        public static function b64url_encode(string $data): string {
            return rtrim(strtr(base64_encode($data), '+/', '-_'), '=');
        }

        public static function b64url_decode(string $data): string {
            return (string) base64_decode(strtr($data, '-_', '+/'), true);
        }

        // Passkeys belong to the host name the app runs on (without port)
        public static function rp_id(): string {
            $host = strtolower((string) ($_SERVER['HTTP_HOST'] ?? 'localhost'));
            return preg_replace('/:\d+$/', '', $host);
        }

        // The challenge lives in the PHP session until the browser answers
        public static function new_challenge(string $purpose): string {
            self::start_session();
            $challenge = self::b64url_encode(random_bytes(32));
            $_SESSION['webauthn'] = ["purpose" => $purpose, "challenge" => $challenge, "expires" => time() + 300];
            return $challenge;
        }

        private static function take_challenge(string $purpose): ?string {
            self::start_session();
            $stored = $_SESSION['webauthn'] ?? null;
            unset($_SESSION['webauthn']);
            if (!is_array($stored) || $stored['purpose'] !== $purpose || $stored['expires'] < time()) return null;
            return $stored['challenge'];
        }

        private static function start_session(): void {
            if (session_status() === PHP_SESSION_ACTIVE) return;
            session_start([
                "cookie_httponly" => true,
                "cookie_samesite" => "Strict",
                "cookie_secure" => isset($_SERVER['HTTPS']) && $_SERVER['HTTPS'] === 'on',
            ]);
        }

        // Checks clientDataJSON and the authenticator data shared by registration and login.
        // Returns an error message, or null when everything matches.
        private static function verify_common(string $type, string $purpose, string $client_data_json, string $auth_data): ?string {
            $client = json_decode($client_data_json, true);
            if (!is_array($client) || ($client['type'] ?? '') !== $type) return "Ungültige Antwort des Browsers.";

            $challenge = self::take_challenge($purpose);
            if ($challenge === null || !hash_equals($challenge, (string) ($client['challenge'] ?? ''))) {
                return "Die Anfrage ist abgelaufen. Bitte versuche es erneut.";
            }

            $origin = parse_url((string) ($client['origin'] ?? ''));
            $origin_host = strtolower((string) ($origin['host'] ?? ''));
            $origin_scheme = (string) ($origin['scheme'] ?? '');
            if ($origin_host !== self::rp_id() || ($origin_scheme !== 'https' && $origin_host !== 'localhost')) {
                return "Ungültige Herkunft der Anfrage.";
            }

            // rpIdHash (32) | flags (1) | signCount (4) | ...
            if (strlen($auth_data) < 37 || !hash_equals(hash('sha256', self::rp_id(), true), substr($auth_data, 0, 32))) {
                return "Der Passkey gehört nicht zu dieser Seite.";
            }
            $flags = ord($auth_data[32]);
            // User present and user verified (PIN, fingerprint, face)
            if (($flags & 0x01) === 0 || ($flags & 0x04) === 0) {
                return "Der Passkey wurde nicht bestätigt.";
            }

            return null;
        }

        public static function sign_count(string $auth_data): int {
            return unpack('N', substr($auth_data, 33, 4))[1];
        }

        // Returns the new passkey [id, public_key, alg, sign_count] or an error message
        public static function verify_registration(array $data) {
            $credential_id = self::b64url_decode((string) ($data['id'] ?? ''));
            $client_data_json = self::b64url_decode((string) ($data['clientDataJSON'] ?? ''));
            $auth_data = self::b64url_decode((string) ($data['authenticatorData'] ?? ''));
            $public_key = self::b64url_decode((string) ($data['publicKey'] ?? ''));
            $alg = (int) ($data['publicKeyAlgorithm'] ?? 0);

            if ($credential_id === '' || $public_key === '' || !in_array($alg, self::ALGORITHMS, true)) {
                return "Dieser Passkey wird nicht unterstützt.";
            }

            $error = self::verify_common("webauthn.create", "register", $client_data_json, $auth_data);
            if ($error !== null) return $error;

            // Attested credential data: aaguid (16) | id length (2) | id
            if ((ord($auth_data[32]) & 0x40) === 0 || strlen($auth_data) < 55) return "Ungültige Antwort des Browsers.";
            $id_length = unpack('n', substr($auth_data, 53, 2))[1];
            if (!hash_equals(substr($auth_data, 55, $id_length), $credential_id)) return "Ungültige Antwort des Browsers.";

            $pem = "-----BEGIN PUBLIC KEY-----\n" . chunk_split(base64_encode($public_key), 64, "\n") . "-----END PUBLIC KEY-----\n";
            if (openssl_pkey_get_public($pem) === false) return "Dieser Passkey wird nicht unterstützt.";

            return [
                "id" => self::b64url_encode($credential_id),
                "public_key" => $pem,
                "alg" => $alg,
                "sign_count" => self::sign_count($auth_data),
            ];
        }

        // Checks a login answer against the stored passkey; returns true or an error message
        public static function verify_login(array $data, array $passkey) {
            $client_data_json = self::b64url_decode((string) ($data['clientDataJSON'] ?? ''));
            $auth_data = self::b64url_decode((string) ($data['authenticatorData'] ?? ''));
            $signature = self::b64url_decode((string) ($data['signature'] ?? ''));

            $error = self::verify_common("webauthn.get", "login", $client_data_json, $auth_data);
            if ($error !== null) return $error;

            $signed = $auth_data . hash('sha256', $client_data_json, true);
            if (openssl_verify($signed, $signature, $passkey['public_key'], OPENSSL_ALGO_SHA256) !== 1) {
                return "Der Passkey konnte nicht überprüft werden.";
            }

            // A counter that does not go up points to a cloned authenticator (synced passkeys always send 0)
            $count = self::sign_count($auth_data);
            if (($count > 0 || $passkey['sign_count'] > 0) && $count <= $passkey['sign_count']) {
                return "Der Passkey konnte nicht überprüft werden.";
            }

            return true;
        }
    }
}
