// Use the same hash-prefix lookup and sponsor-only policy as Android.
class SponsorBlock {
    segments = [];
    request = null;
    lastTarget = null;

    async load(videoID) {
        this.request?.abort();
        this.segments = [];
        this.lastTarget = null;
        if (!videoID || !/^[A-Za-z0-9_-]{11}$/.test(videoID) || !window.crypto?.subtle) return;

        const request = this.request = new AbortController();
        const timeout = setTimeout(() => request.abort(), 8000);
        try {
            const hash = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(videoID));
            const prefix = Array.from(new Uint8Array(hash, 0, 2), byte => byte.toString(16).padStart(2, '0')).join('');
            const params = new URLSearchParams({ categories: '["sponsor"]', actionTypes: '["skip"]' });
            const response = await fetch(`https://sponsor.ajay.app/api/skipSegments/${prefix}?${params}`, {
                credentials: 'omit', referrerPolicy: 'no-referrer', signal: request.signal
            });
            if (!response.ok) return;
            const videos = await response.json();
            if (request.signal.aborted || !Array.isArray(videos)) return;
            const segments = videos.find(video => video?.videoID === videoID)?.segments;
            if (!Array.isArray(segments)) return;
            this.segments = segments.filter(row => {
                if (row?.category !== 'sponsor' || row.actionType !== 'skip' || !Array.isArray(row.segment)) return false;
                const [start, end] = row.segment;
                return Number.isFinite(start) && Number.isFinite(end) && start >= 0 && end > start;
            }).sort((a, b) => a.segment[0] - b.segment[0]);
        } catch {
            // Playback continues if SponsorBlock is unreachable.
        } finally {
            clearTimeout(timeout);
        }
    }

    skipTarget(position, duration) {
        if (!Number.isFinite(position) || !Number.isFinite(duration) || duration <= 0) return null;
        let target = position;
        for (const { segment: [start, end], videoDuration } of this.segments) {
            if (start > target) break;
            if (videoDuration > 0 && Math.abs(videoDuration - duration) > 2) continue;
            target = Math.min(duration, Math.max(target, end));
        }
        // The iframe can keep reporting pre-seek positions while buffering.
        if (target <= position) {
            this.lastTarget = null;
            return null;
        }
        if (target === this.lastTarget) return null;
        this.lastTarget = target;
        return target;
    }
}
