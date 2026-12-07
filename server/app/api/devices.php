<?php

namespace OAbos;

require_once __DIR__ . '/storage.php';

class DeviceException extends \RuntimeException {
    public function __construct(string $message, public int $status = 400) { parent::__construct($message); }
}

final class DevicePairing {
    public function __construct(private string $directory) {}

    public static function normalize(string $code): string {
        $code = strtoupper(str_replace(['-', ' '], '', trim($code)));
        if (!preg_match('/^[A-HJ-NP-Z2-9]{8}$/', $code)) throw new DeviceException('Enter the eight-character code shown on the TV.');
        return $code;
    }

    private function locked(callable $change): mixed {
        $lock = @fopen($this->directory . '/.devices.lock', 'c');
        if ($lock === false) throw new StorageException('Cannot open device pairing lock.');
        try {
            if (!@flock($lock, LOCK_EX)) throw new StorageException('Cannot lock device pairing storage.');
            $file = $this->directory . '/device_pairings.json';
            $requests = file_exists($file) ? JsonStorage::read($file) : [];
            $requests = array_filter($requests, fn($entry) => $entry['expires_at'] > time());
            return $change($requests, $file);
        } finally {
            flock($lock, LOCK_UN);
            fclose($lock);
        }
    }

    public function start(string $address): array {
        return $this->locked(function ($requests, $file) use ($address) {
            $client = hash('sha256', $address);
            $own = array_filter($requests, fn($entry) => $entry['client'] === $client);
            if (count($requests) >= 128 || count($own) >= 5) throw new DeviceException('Too many pending TV requests. Wait a few minutes.', 429);
            $alphabet = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789';
            do {
                $code = '';
                for ($i = 0; $i < 8; $i++) $code .= $alphabet[random_int(0, strlen($alphabet) - 1)];
                $id = hash('sha256', $code);
            } while (isset($requests[$id]));
            $secret = bin2hex(random_bytes(32));
            $requests[$id] = ['secret' => hash('sha256', $secret), 'expires_at' => time() + 600,
                'user_id' => null, 'client' => $client, 'last_poll' => 0];
            JsonStorage::write($file, $requests);
            return ['user_code' => substr($code, 0, 4) . '-' . substr($code, 4), 'device_code' => $secret,
                'expires_in' => 600, 'interval' => 5];
        });
    }

    public function approve(string $code, string $user_id): void {
        $id = hash('sha256', self::normalize($code));
        $this->locked(function ($requests, $file) use ($id, $user_id) {
            if (!isset($requests[$id])) throw new DeviceException('This TV code is invalid or has expired.', 404);
            if ($requests[$id]['user_id'] !== null) throw new DeviceException('This TV code has already been approved.', 409);
            $requests[$id]['user_id'] = $user_id;
            JsonStorage::write($file, $requests);
        });
    }

    public function poll(string $code, string $secret, callable $sign_in): array {
        $id = hash('sha256', self::normalize($code));
        return $this->locked(function ($requests, $file) use ($id, $secret, $sign_in) {
            if (!isset($requests[$id]) || !hash_equals($requests[$id]['secret'], hash('sha256', $secret))) {
                throw new DeviceException('This TV request is invalid or has expired.', 404);
            }
            $request = $requests[$id];
            if ($request['last_poll'] > time() - 5) throw new DeviceException('Wait five seconds before polling again.', 429);
            if ($request['user_id'] === null) {
                $requests[$id]['last_poll'] = time();
                JsonStorage::write($file, $requests);
                return ['status' => 'pending'];
            }
            $user = $sign_in($request['user_id']);
            unset($requests[$id]);
            JsonStorage::write($file, $requests);
            return ['status' => 'approved', 'user' => $user];
        });
    }
}
