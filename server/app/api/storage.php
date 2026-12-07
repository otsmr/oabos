<?php

namespace OAbos;

class StorageException extends \RuntimeException {}

final class JsonStorage {
    public static function read(string $file, bool $associative = true): array|object {
        $content = @file_get_contents($file);
        if ($content === false) {
            throw new StorageException("Cannot read JSON file: $file");
        }
        try {
            $data = json_decode($content, $associative, 512, JSON_THROW_ON_ERROR);
        } catch (\JsonException $error) {
            throw new StorageException("Invalid JSON in $file; restore the file before continuing.", 0, $error);
        }
        if (!is_array($data) && !is_object($data)) {
            throw new StorageException("Expected a JSON array or object in $file.");
        }
        return $data;
    }

    public static function write(string $file, mixed $data, int $flags = 0): void {
        // Encode first: invalid UTF-8 or non-finite numbers must not touch the old file.
        try {
            $json = json_encode($data, $flags | JSON_THROW_ON_ERROR);
        } catch (\JsonException $error) {
            throw new StorageException("Cannot encode JSON for $file.", 0, $error);
        }

        $directory = realpath(dirname($file));
        if ($directory === false) {
            throw new StorageException("JSON storage directory does not exist: " . dirname($file));
        }
        $temporary_file = @tempnam($directory, '.tmp-');
        if ($temporary_file === false) {
            throw new StorageException("Cannot create a temporary file for $file; check disk space and permissions.");
        }

        $handle = null;
        try {
            // tempnam can fall back to the system temp directory. Require the same
            // directory so the final rename remains an atomic replacement.
            if (dirname($temporary_file) !== $directory) {
                throw new StorageException("Cannot create a temporary file in $directory.");
            }
            $handle = @fopen($temporary_file, 'wb');
            if ($handle === false) {
                throw new StorageException("Cannot open the temporary file for $file.");
            }
            $length = strlen($json);
            $offset = 0;
            while ($offset < $length) {
                $written = @fwrite($handle, substr($json, $offset));
                if ($written === false || $written === 0) {
                    throw new StorageException("Cannot finish writing $file; check disk space and storage quotas.");
                }
                $offset += $written;
            }
            if (!@fflush($handle) || (function_exists('fsync') && !@fsync($handle))) {
                throw new StorageException("Cannot sync the temporary file for $file; the original was preserved.");
            }
            $closed = @fclose($handle);
            $handle = null;
            if (!$closed) {
                throw new StorageException("Cannot close the temporary file for $file.");
            }
            if (!@rename($temporary_file, $file)) {
                throw new StorageException("Cannot replace $file; the original was preserved.");
            }
        } finally {
            if (is_resource($handle)) @fclose($handle);
            if (is_file($temporary_file)) @unlink($temporary_file);
        }
    }
}
