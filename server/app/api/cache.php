<?php


class Cache{

    public function load($requestID){

        $path = __DIR__ . "/../data/cache/$requestID.cache";

        if(is_file($path)){

            $content = file_get_contents($path);
            $content = json_decode($content);

            return $content;

        }else{
            return false;
        }

    }

    public function is_expired($requestID){

        $path = __DIR__ . "/../data/cache/$requestID.cache";

        if(is_file($path)){
            // Der Cache ist 30 Minuten gültig
            return filemtime($path) < time() - 60 * 30;
        }

        return true;

    }

    public function touch($requestID){

        $path = __DIR__ . "/../data/cache/$requestID.cache";

        if(is_file($path)){
            return touch($path);
        }

        return false;

    }

    public function update($requestID, $data){

        $path = __DIR__ . "/../data/cache/$requestID.cache";

        $data = json_encode($data);

        if ($data === false) {
            return false;
        }

        // Replace the cache only after the complete new file has been written.
        $temporary_path = @tempnam(dirname($path), '.cache-');
        if ($temporary_path === false) {
            return false;
        }

        $written = @file_put_contents($temporary_path, $data);
        if ($written !== strlen($data) || !@rename($temporary_path, $path)) {
            @unlink($temporary_path);
            return false;
        }

        return true;

    }

}
