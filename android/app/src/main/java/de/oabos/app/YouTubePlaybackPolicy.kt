package de.oabos.app

import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

internal object YouTubePlaybackPolicy {
    fun install(view: WebView): Boolean {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return false
        WebViewCompat.addDocumentStartJavaScript(view, script,
            setOf("https://www.youtube-nocookie.com", "https://www.youtube.com"))
        return true
    }

    // Audio-track selection is an internal YouTube API, not part of YT.Player.
    // Run inside the embed's origin; the outer page cannot access these methods.
    internal val script = """
        (() => {
            if (!location.pathname.startsWith('/embed/')) return;
            const style = document.createElement('style');
            style.textContent = '.ytp-caption-window-container,.caption-window{display:none!important;visibility:hidden!important}';
            const attachStyle = () => {
                if (!document.documentElement) return false;
                if (!style.isConnected) document.documentElement.appendChild(style);
                return true;
            };
            if (!attachStyle()) {
                const observer = new MutationObserver(() => {
                    if (attachStyle()) observer.disconnect();
                });
                observer.observe(document, {childList: true});
            }
            const language = track => track?.getLanguageInfo?.() ?? track ?? {};
            const name = track => {
                const info = language(track);
                return typeof info.name === 'string' ? info.name : (typeof info.displayName === 'string' ? info.displayName : '');
            };
            const key = track => language(track).id ?? track?.id ?? name(track);
            let selected = '', video = '';
            const enforce = () => {
                attachStyle();
                const player = document.getElementById('movie_player');
                if (!player) return;
                try {
                    if (player.getOptions?.()?.includes('captions')) {
                        player.setOption?.('captions', 'track', {});
                        player.unloadModule?.('captions');
                    }
                } catch (_) {}
                try {
                    const id = player.getVideoData?.()?.video_id;
                    if (id !== video) { video = id; selected = ''; }
                    const tracks = Array.from(player.getAvailableAudioTracks?.() ?? []);
                    // Never guess a language, a track index, or the user's default dub.
                    const original = tracks.find(track => /\boriginal\b/i.test(name(track)));
                    if (!original || typeof player.setAudioTrack !== 'function') return;
                    const current = player.getAudioTrack?.();
                    const target = key(original);
                    if (current ? key(current) !== target : selected !== target) {
                        player.setAudioTrack(original);
                        selected = target;
                    }
                } catch (_) {}
            };
            document.addEventListener('DOMContentLoaded', enforce, {once: true});
            // Check promptly on startup and playback changes, then back off during steady playback.
            document.addEventListener('playing', enforce, true);
            let checks = 0, timer;
            const check = () => {
                enforce();
                timer = setTimeout(check, ++checks < 8 ? 500 : 5000);
            };
            timer = setTimeout(check, 500);
            window.addEventListener('pagehide', () => clearTimeout(timer), {once: true});
        })();
    """.trimIndent()
}
