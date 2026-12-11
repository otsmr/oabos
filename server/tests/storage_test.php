<?php

// Run with: php tests/storage_test.php
// Set OABOS_FULL_DISK_DIR to a small, disposable filesystem to test real ENOSPC.

namespace OAbos {
    final class StorageTestFault {
        public static ?string $operation = null;
        public static int $writes = 0;
    }

    // Faults stay in this CLI test process; production uses PHP's native functions.
    function tempnam($directory, $prefix) {
        if (StorageTestFault::$operation === 'temp') return false;
        if (StorageTestFault::$operation === 'fallback') $directory = sys_get_temp_dir();
        return \tempnam($directory, $prefix);
    }
    function fopen($file, $mode) {
        if (StorageTestFault::$operation === 'open') return false;
        return \fopen($file, $mode);
    }
    function fwrite($handle, $data) {
        if (StorageTestFault::$operation === 'write') return false;
        if (StorageTestFault::$operation === 'zero') return 0;
        if (StorageTestFault::$operation === 'partial' && StorageTestFault::$writes++ > 0) return false;
        if (in_array(StorageTestFault::$operation, ['short', 'partial'], true)) $data = substr($data, 0, 7);
        return \fwrite($handle, $data);
    }
    function fflush($handle) {
        return StorageTestFault::$operation === 'flush' ? false : \fflush($handle);
    }
    function fsync($handle) {
        return StorageTestFault::$operation === 'sync' ? false : \fsync($handle);
    }
    function fclose($handle) {
        $closed = \fclose($handle);
        return StorageTestFault::$operation === 'close' ? false : $closed;
    }
    function rename($source, $destination) {
        return StorageTestFault::$operation === 'rename' ? false : \rename($source, $destination);
    }
}

namespace ODMIN {
    function fopen($file, $mode) {
        if (\OAbos\StorageTestFault::$operation === 'lock-open') return false;
        return \fopen($file, $mode);
    }
    function flock($handle, $operation) {
        if (\OAbos\StorageTestFault::$operation === 'lock' && $operation === LOCK_EX) return false;
        return \flock($handle, $operation);
    }
}

namespace {
    if (PHP_SAPI !== 'cli') exit(1);

    require_once __DIR__ . '/../app/api/auth.php';
    require_once __DIR__ . '/../app/api/db.php';

    use OAbos\JsonStorage;
    use OAbos\StorageException;
    use OAbos\StorageTestFault;

    function check(bool $condition, string $message): void {
        if (!$condition) throw new RuntimeException($message);
    }
    function fails(callable $action): void {
        try {
            $action();
        } catch (StorageException $error) {
            return;
        }
        throw new RuntimeException('Expected a storage failure.');
    }
    function call_private(object $object, string $method, mixed ...$arguments): mixed {
        return (new ReflectionMethod($object, $method))->invoke($object, ...$arguments);
    }
    function auth_fixture(string $directory): ODMIN\OAuth {
        $auth = (new ReflectionClass(ODMIN\OAuth::class))->newInstanceWithoutConstructor();
        foreach (['users_file' => 'users.json', 'sessions_file' => 'sessions.json', 'resets_file' => 'password_resets.json'] as $property => $filename) {
            (new ReflectionProperty($auth, $property))->setValue($auth, "$directory/$filename");
        }
        $auth->session = (object) ['token' => '', 'user_id' => '', 'user_name' => ''];
        return $auth;
    }
    function db_fixture(string $directory): DB {
        $db = (new ReflectionClass(DB::class))->newInstanceWithoutConstructor();
        (new ReflectionProperty($db, 'root'))->setValue($db, $directory);
        return $db;
    }
    function remove_fixture(string $directory): void {
        if (!is_dir($directory)) return;
        foreach (new FilesystemIterator($directory) as $entry) {
            if ($entry->isDir()) remove_fixture($entry->getPathname());
            else unlink($entry->getPathname());
        }
        rmdir($directory);
    }

    $root = sys_get_temp_dir() . '/oabos-storage-test-' . bin2hex(random_bytes(8));
    mkdir($root, 0700);
    $passed = [];
    $tests = [];

    $tests['successful writes preserve JSON shape and private permissions'] = function ($directory) {
        $file = "$directory/data.json";
        JsonStorage::write($file, ['channels' => ['a', 'b']], JSON_PRETTY_PRINT);
        check(JsonStorage::read($file) === ['channels' => ['a', 'b']], 'JSON round-trip failed.');
        check((fileperms($file) & 0777) === 0600, 'JSON file must be private.');
        JsonStorage::write($file, (object) []);
        check(file_get_contents($file) === '{}', 'Object was changed into an array.');
        check(is_object(JsonStorage::read($file, false)), 'Object read failed.');
    };
    $tests['short successful writes are completed'] = function ($directory) {
        StorageTestFault::$operation = 'short';
        $data = ['content' => str_repeat('complete', 100)];
        JsonStorage::write("$directory/data.json", $data);
        check(JsonStorage::read("$directory/data.json") === $data, 'Short writes lost data.');
    };
    foreach (['temp', 'fallback', 'open', 'write', 'zero', 'partial', 'flush', 'sync', 'close', 'rename'] as $operation) {
        $tests["$operation failure preserves the original and cleans up"] = function ($directory) use ($operation) {
            $file = "$directory/users.json";
            $original = '[{"user_id":"1","username":"original"}]';
            file_put_contents($file, $original);
            StorageTestFault::$operation = $operation;
            fails(fn() => JsonStorage::write($file, ['replacement' => str_repeat('x', 64)]));
            check(file_get_contents($file) === $original, 'Original was replaced after a failure.');
            check(glob("$directory/.tmp-*") === [], 'Temporary file was not removed.');
        };
    }
    foreach (["\xFF", INF, NAN] as $index => $invalid) {
        $tests["encoding error $index preserves the original"] = function ($directory) use ($invalid) {
            $file = "$directory/users.json";
            file_put_contents($file, '["original"]');
            fails(fn() => JsonStorage::write($file, [$invalid]));
            check(file_get_contents($file) === '["original"]', 'Encoding error replaced the original.');
            check(glob("$directory/.tmp-*") === [], 'Encoding error created a temporary file.');
        };
    }
    $tests['invalid or unreadable JSON never becomes an empty account list'] = function ($directory) {
        $auth = auth_fixture($directory);
        foreach (['', '[', 'null', 'false', '1', '"text"'] as $invalid) {
            foreach (['users' => 'get_users', 'sessions' => 'get_sessions', 'password_resets' => 'get_resets'] as $filename => $method) {
                $file = "$directory/$filename.json";
                file_put_contents($file, $invalid);
                fails(fn() => call_private($auth, $method));
                check(file_get_contents($file) === $invalid, 'Corrupt file was overwritten.');
            }
        }
        unlink("$directory/users.json");
        fails(fn() => call_private($auth, 'get_users'));
    };
    $tests['fresh installation creates valid account files under the lock'] = function ($directory) {
        $auth = auth_fixture($directory);
        call_private($auth, 'ensure_data_files');
        check(JsonStorage::read("$directory/users.json") === [], 'Users initialization failed.');
        check(JsonStorage::read("$directory/sessions.json") === [], 'Sessions initialization failed.');
    };
    $tests['missing or empty accounts cannot reuse surviving user folders'] = function ($directory) {
        mkdir("$directory/user/1", 0700, true);
        $auth = auth_fixture($directory);
        fails(fn() => call_private($auth, 'ensure_data_files'));
        check(!file_exists("$directory/users.json"), 'Missing users.json was silently recreated.');
        file_put_contents("$directory/users.json", '[]');
        fails(fn() => call_private($auth, 'ensure_data_files'));
        check(file_get_contents("$directory/users.json") === '[]', 'Empty account file was changed.');
    };
    foreach (['lock-open', 'lock'] as $operation) {
        $tests["$operation failure prevents account changes and can be retried"] = function ($directory) use ($operation) {
            $auth = auth_fixture($directory);
            StorageTestFault::$operation = $operation;
            $called = false;
            fails(function () use ($auth, &$called) {
                call_private($auth, 'locked', function () use (&$called) { $called = true; });
            });
            check(!$called, 'Change ran without a lock.');
            StorageTestFault::$operation = null;
            call_private($auth, 'ensure_data_files');
            check(JsonStorage::read("$directory/users.json") === [], 'Lock could not be retried.');
        };
    }
    $tests['failed initialization releases the lock and preserves the missing file'] = function ($directory) {
        $auth = auth_fixture($directory);
        StorageTestFault::$operation = 'write';
        fails(fn() => call_private($auth, 'ensure_data_files'));
        check(!file_exists("$directory/users.json"), 'Failed initialization installed an empty file.');
        StorageTestFault::$operation = null;
        call_private($auth, 'ensure_data_files');
    };
    $tests['legacy account migration and password login still work'] = function ($directory) {
        $auth = auth_fixture($directory);
        JsonStorage::write("$directory/users.json", [[
            'user_id' => '5', 'username' => 'tester', 'password' => password_hash('test-password', PASSWORD_DEFAULT),
        ]]);
        call_private($auth, 'ensure_data_files');
        check(JsonStorage::read("$directory/users.json")[0]['admin'] === false, 'Admin migration failed.');
        check($auth->login('tester', 'test-password'), 'Password login failed.');
        check($auth->session->user_id === '5', 'Login changed the user ID.');
        $sessions = JsonStorage::read("$directory/sessions.json");
        check($sessions[$auth->session->token]['user_id'] === '5', 'Session was not persisted.');
    };
    $tests['account saves share the checked writer'] = function ($directory) {
        $auth = auth_fixture($directory);
        foreach (['users' => 'save_users', 'sessions' => 'save_sessions', 'password_resets' => 'save_resets'] as $filename => $method) {
            $file = "$directory/$filename.json";
            file_put_contents($file, '["original"]');
            StorageTestFault::$operation = 'partial';
            StorageTestFault::$writes = 0;
            fails(fn() => call_private($auth, $method, ['new account data']));
            check(file_get_contents($file) === '["original"]', 'Account data was replaced.');
        }
    };
    $tests['saved subscriptions and preferences survive a failed write'] = function ($directory) {
        $db = db_fixture($directory);
        foreach (['feed.json' => 'update_content', 'settings.json' => 'update_settings', 'groups.json' => 'update_groups',
                  'starred.json' => 'update_starred', 'watch_later.json' => 'update_watch_later'] as $filename => $method) {
            file_put_contents("$directory/$filename", '["original"]');
            StorageTestFault::$operation = 'partial';
            StorageTestFault::$writes = 0;
            fails(fn() => $db->$method(['replacement data']));
            check(file_get_contents("$directory/$filename") === '["original"]', 'Saved user data was replaced.');
        }
    };
    $tests['corrupt saved user data is rejected'] = function ($directory) {
        $db = db_fixture($directory);
        foreach (['feed.json' => 'get_content', 'settings.json' => 'get_settings', 'watch_progress.json' => 'get_watch_progress'] as $filename => $method) {
            file_put_contents("$directory/$filename", '');
            fails(fn() => $db->$method());
        }
    };
    $tests['watch progress is retained for 30 days and saves with its object shape'] = function ($directory) {
        $db = db_fixture($directory);
        $now = time();
        JsonStorage::write("$directory/watch_progress.json", [
            'expired' => ['timestamp' => $now - 31 * 86400],
            'recent' => ['timestamp' => $now - 29 * 86400],
        ]);
        $progress = $db->get_watch_progress();
        check(!isset($progress->expired), 'Playback progress older than 30 days was not removed.');
        check(isset($progress->recent), 'Playback progress within 30 days was removed.');
        $db->save_watch_progress('video', 10, 100, 10);
        check($db->get_watch_progress()->video['time'] === 10, 'Playback progress was not saved.');
    };

    $full_disk_dir = getenv('OABOS_FULL_DISK_DIR');
    if ($full_disk_dir) {
        $tests['actual full filesystem preserves account and subscription files'] = function () use ($full_disk_dir) {
            // A 1 MiB tmpfs makes this fail partway through a real write, without
            // filling the host filesystem or touching any production account data.
            $large = ['content' => str_repeat('x', 2 * 1024 * 1024)];
            foreach (['users.json', 'sessions.json', 'feed.json'] as $filename) {
                $file = "$full_disk_dir/$filename";
                try {
                    file_put_contents($file, '["original"]');
                    fails(fn() => JsonStorage::write($file, $large));
                    check(file_get_contents($file) === '["original"]', 'Disk full destroyed the original.');
                    check(glob("$full_disk_dir/.tmp-*") === [], 'Disk-full temporary file was not cleaned up.');
                } finally {
                    if (is_file($file)) unlink($file);
                }
            }
        };
    }

    try {
        foreach ($tests as $name => $test) {
            StorageTestFault::$operation = null;
            StorageTestFault::$writes = 0;
            $directory = $root . '/' . count($passed);
            mkdir($directory, 0700);
            $test($directory);
            $passed[] = $name;
        }
        foreach ($passed as $name) echo "PASS $name\n";
        echo count($passed) . " storage regression tests passed.\n";
        if (!$full_disk_dir) echo "Real ENOSPC test skipped; set OABOS_FULL_DISK_DIR to a disposable filesystem smaller than 2 MiB.\n";
    } finally {
        StorageTestFault::$operation = null;
        remove_fixture($root);
    }
}
