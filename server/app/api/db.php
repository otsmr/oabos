<?php

require_once __DIR__ . "/storage.php";

use OAbos\JsonStorage;
use OAbos\StorageException;

class DB {

    private string $root;

    public function __construct (string $user_id) {

        $this->root = __DIR__ . "/../data/user/$user_id";

        if (!is_dir($this->root) && !@mkdir($this->root, 0700, true) && !is_dir($this->root)) {
            throw new StorageException("Cannot create user storage directory: " . $this->root);
        }

    }

    // Accounts that never saved anything have no folder yet
    public static function exists(string $user_id): bool {
      return is_dir(__DIR__ . "/../data/user/$user_id");
    }

    public function get_api_key() {
      if (!is_file($this->root . "/api_key")) {
        $api_key = bin2hex(random_bytes(32));
        $handle = fopen($this->root . "/api_key", "w");
        $write = @fwrite($handle, $api_key);
        fclose($handle);
      }
      return file_get_contents($this->root . "/api_key");
    }

    public function update_content ($data) {
      $this->write_json("feed.json", $data);
    }

    public function get_content () {
      if (!is_file($this->root . "/feed.json"))
        return [];
      return JsonStorage::read($this->root . "/feed.json", false);
    }

    // Channel groups: [{id, name, channels: [subscription ids]}]
    public function get_groups() {
      return $this->read_json("groups.json");
    }

    public function update_groups($groups) {
      $this->write_json("groups.json", $groups);
    }

    // Account settings; subscriptions are public until the user turns that off
    public function get_settings() {
      return array_merge(["public_subscriptions" => true], $this->read_json("settings.json"));
    }

    public function update_settings($settings) {
      $this->write_json("settings.json", $settings);
    }

    // Watch later queue, oldest first: [{id, title, channel, channel_id, date, views, youtube_id}]
    public function get_watch_later() {
      return $this->read_json("watch_later.json");
    }

    public function update_watch_later($items) {
      $this->write_json("watch_later.json", $items);
    }

    public function get_tv_queue(): array {
      return $this->read_json('tv_queue.json');
    }

    public function add_tv_video(array $video): void {
      $this->change_tv_queue(function ($queue) use ($video) {
        $queue = array_values(array_filter($queue, fn($item) => $item['id'] !== $video['id']));
        if (count($queue) >= 500) throw new \RuntimeException('The TV watch list is full.');
        $queue[] = $video;
        return $queue;
      });
    }

    public function remove_tv_video(string $id): void {
      $this->change_tv_queue(fn($queue) => array_values(array_filter($queue, fn($item) => $item['id'] !== $id)));
    }

    private function change_tv_queue(callable $change): void {
      $lock = @fopen($this->root . '/.tv.lock', 'c');
      if ($lock === false) throw new StorageException('Cannot open the TV watch list lock.');
      try {
        if (!@flock($lock, LOCK_EX)) throw new StorageException('Cannot lock the TV watch list.');
        $this->write_json('tv_queue.json', $change($this->get_tv_queue()));
      } finally {
        flock($lock, LOCK_UN);
        fclose($lock);
      }
    }

    // Starred videos, newest first. They keep everything the page shows (also the description),
    // because the feed only shows channels that are still subscribed.
    public function get_starred() {
      return $this->read_json("starred.json");
    }

    public function update_starred($items) {
      $this->write_json("starred.json", $items);
    }

    public function get_watched(): array {
        return $this->read_json('watched.json');
    }

    public function mark_watched(array $ids): void {
        $lock = @fopen($this->root . '/.watched.lock', 'c');
        if ($lock === false) throw new StorageException('Cannot open the watched videos lock.');
        try {
            if (!@flock($lock, LOCK_EX)) throw new StorageException('Cannot lock watched videos.');
            $watched = $this->get_watched();
            $updated = $watched + array_fill_keys($ids, true);
            if ($updated !== $watched) $this->write_json('watched.json', (object) $updated);
        } finally {
            flock($lock, LOCK_UN);
            fclose($lock);
        }
    }

    private function read_json($name) {
      $file = $this->root . "/" . $name;
      if (!is_file($file))
        return [];
      return JsonStorage::read($file);
    }

    private function write_json($name, $data) {
      JsonStorage::write($this->root . "/" . $name, $data);
    }

    public function get_watch_progress() {
        $file = $this->root . "/watch_progress.json";
        if (!is_file($file)) {
            return new stdClass();
        }
        $data = JsonStorage::read($file);
        
        $changed = false;
        $now = time();
        $retention_seconds = 30 * 24 * 60 * 60;
        
        foreach ($data as $id => $item) {
            if (!isset($item['timestamp']) || ($now - $item['timestamp']) > $retention_seconds) {
                unset($data[$id]);
                $changed = true;
            }
        }
        
        if ($changed) {
            $this->write_json("watch_progress.json", (object) $data);
        }
        
        return (object) $data;
    }

    public function save_watch_progress($video_id, $time, $duration, $percentage) {
        $progress = (array) $this->get_watch_progress();
        $progress[$video_id] = [
            'time' => (float) $time,
            'duration' => (float) $duration,
            'percentage' => (float) $percentage,
            'timestamp' => time()
        ];

        $this->write_json("watch_progress.json", (object) $progress);
    }

}

