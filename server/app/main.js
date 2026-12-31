const PLAYER_ORIGIN = 'https://www.youtube-nocookie.com';

// Global player and watch progress variables
let activeVideoID = null;
let activeElement = null;
let activeCurrentTime = 0;
let activeDuration = 0;
let activePlayerState = -1;
// Set while the player switches to the next video, until that one plays
let playerSwitching = false;
let activeIframe = null;
let activeMessageTarget = null;
let activeMessageListener = null;
let activePipWindow = null;
let activePipBody = null;
let playerMode = 'closed'; // 'closed' | 'expanded' | 'mini' | 'pip'
let playerModeBeforePip = 'expanded';
let cinemaMode = false;
let controlsIdleTimer = null;

// Feed and navigation state
let currentFilter = 'all'; // 'all' | 'watch-later' | 'explore' | 'ccc' | 'channel:<id>' | 'group:<id>'
let feedLoading = false;
let feedStatusTimer = null;
let openModalElement = null;
const subscriptions = window.subscriptions || [];
let channelGroups = window.channelGroups || [];
let collapsedGroups = new Set();
const appIcons = window.appIcons || {};

// Talks from media.ccc.de have other ids. The server only knows YouTube videos.
function isYouTubeID(videoID) {
    return /^[A-Za-z0-9_-]{11}$/.test(videoID || "");
}

function getWatchProgress(videoID) {
    try {
        const progress = JSON.parse(localStorage.getItem('yt_watch_progress') || '{}');
        return progress[videoID] || null;
    } catch (e) {
        return null;
    }
}

function saveWatchProgress(videoID, time, duration) {
    try {
        const progress = JSON.parse(localStorage.getItem('yt_watch_progress') || '{}');
        const percentage = duration > 0 ? (time / duration) * 100 : 0;
        progress[videoID] = {
            time: time,
            duration: duration,
            percentage: percentage,
            timestamp: Math.floor(Date.now() / 1000)
        };
        localStorage.setItem('yt_watch_progress', JSON.stringify(progress));
    } catch (e) {
        console.error("Error saving watch progress", e);
    }
}

function createProgressBar(percentage) {
    const container = document.createElement("span");
    container.classList.add("watch-progress-container");
    const fill = document.createElement("span");
    fill.classList.add("watch-progress-fill");
    fill.style.width = `${Math.min(100, Math.max(0, percentage))}%`;
    container.appendChild(fill);
    return container;
}

function updateCardProgress(card, percentage) {
    const fill = card.querySelector(".watch-progress-fill");
    if (fill) {
        fill.style.width = `${Math.min(100, Math.max(0, percentage))}%`;
    } else {
        card.querySelector(".thumbnail-wrapper")?.appendChild(createProgressBar(percentage));
    }
}

function renderWatchProgress() {
    let progress = {};
    try {
        progress = JSON.parse(localStorage.getItem('yt_watch_progress') || '{}');
    } catch (e) {
        return;
    }

    document.querySelectorAll(".video-card[data-video-id]").forEach(card => {
        const data = progress[card.dataset.videoId];
        card.querySelector(".watch-progress-container")?.remove();

        if (data && data.percentage > 0) {
            card.querySelector(".thumbnail-wrapper")?.appendChild(createProgressBar(data.percentage));
        }
    });
}

function syncProgressToServer(videoID, time, duration, percentage) {
    if (!isYouTubeID(videoID)) return;
    const formData = new FormData();
    formData.append('type', 'save_progress');
    formData.append('video_id', videoID);
    formData.append('time', time);
    formData.append('duration', duration);
    formData.append('percentage', percentage);

    fetch('/api/public.php', {
        method: 'POST',
        body: formData,
        keepalive: true
    }).catch(e => console.error("Error syncing progress to server", e));
}

function postApi(type, fields) {
    const formData = new FormData();
    formData.append('type', type);
    for (const [key, value] of Object.entries(fields)) {
        formData.append(key, value);
    }
    return fetch('/api/public.php', {
        method: 'POST',
        body: formData
    });
}

// WebAuthn works with binary data, the server with base64url strings
function base64urlToBuffer(value) {
    const binary = atob(value.replace(/-/g, '+').replace(/_/g, '/'));
    return Uint8Array.from(binary, char => char.charCodeAt(0)).buffer;
}

function bufferToBase64url(buffer) {
    const binary = String.fromCharCode(...new Uint8Array(buffer));
    return btoa(binary).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

// Closing the browser's passkey dialog is not an error worth showing
function isPasskeyCancel(e) {
    return e.name === 'NotAllowedError' || e.name === 'AbortError';
}

// Saves the latest state one request at a time, so a slow earlier request
// cannot overwrite a newer one; changes made meanwhile are sent afterwards.
function createSaver(type, field, getState) {
    let saving = false;
    let pending = false;
    return async function save() {
        if (saving) {
            pending = true;
            return;
        }
        saving = true;
        do {
            pending = false;
            try {
                await postApi(type, { [field]: JSON.stringify(getState()) });
            } catch (e) {
                console.error(`Error saving (${type})`, e);
            }
        } while (pending);
        saving = false;
    };
}

const $ = s => document.querySelector(s);

// Overlays (player, channel sheet, dialog) each own a history entry, so the
// back button/gesture closes them like in a native app instead of leaving the page.
const overlays = [];
let skipPopstate = 0;

function openOverlay(close) {
    overlays.push(close);
    history.pushState({ oabosOverlay: overlays.length, oabosView: currentView() }, '');
}

function closeOverlay(close) {
    const index = overlays.lastIndexOf(close);
    if (index === -1) return;
    overlays.splice(index, 1);
    skipPopstate++;
    history.back();
}

// Hands an overlay's history entry to the overlay that replaces it
function replaceOverlay(oldClose, newClose) {
    const index = overlays.lastIndexOf(oldClose);
    if (index === -1) {
        openOverlay(newClose);
    } else {
        overlays[index] = newClose;
    }
}

window.addEventListener("popstate", event => {
    if (skipPopstate > 0) {
        skipPopstate--;
        // A view opened while an overlay was closing gets its entry once the overlay's is gone
        if (skipPopstate === 0 && viewPending) {
            viewPending = false;
            pushViewState(currentView());
        }
        return;
    }
    overlays.pop()?.();
    if (event.state?.oabosView) restoreView(event.state.oabosView);
});

// Views (filters, explore profile and channel) own history entries too, so back returns to the previous view
let viewPending = false;

function currentView() {
    const exploring = currentFilter === "explore";
    return {
        filter: currentFilter,
        directory: exploring && exploreDirectory,
        profile: exploring ? exploreProfiles[exploreSelected]?.name ?? null : null,
        channel: exploring ? exploreChannel?.youtube_id ?? null : null,
        conference: currentFilter === "ccc" ? cccConference : null,
    };
}

function sameView(a, b) {
    return !!a && !!b && a.filter === b.filter && !!a.directory === !!b.directory && a.profile === b.profile && a.channel === b.channel &&
        (a.conference ?? null) === (b.conference ?? null);
}

// The view below is kept, so the explore back buttons can tell whether stepping back leads there
function pushViewState(view) {
    const below = history.state?.oabosView ?? null;
    if (sameView(below, view)) return;
    history.pushState({ oabosView: view, oabosParent: below }, '');
}

function pushView() {
    if (skipPopstate > 0) viewPending = true;
    else pushViewState(currentView());
}

// Channels and groups can be gone by the time their history entry is opened again
function knownFilter(filter) {
    if (filter.startsWith("channel:")) return subscriptions.some(channel => channel.id === filter.slice(8)) ? filter : "all";
    if (filter.startsWith("group:")) return channelGroups.some(group => group.id === filter.slice(6)) ? filter : "all";
    return ["watch-later", "starred", "explore", "ccc"].includes(filter) ? filter : "all";
}

function restoreView(view) {
    // Closing an overlay lands on the view that is already shown
    if (sameView(view, currentView())) return;
    const filter = knownFilter(view.filter);
    if (filter === "explore") exploreRestore = view;
    if (filter === "ccc") cccConference = view.conference ?? null;
    if (filter !== currentFilter) filterFeed(filter, false);
    else if (filter === "ccc") renderCcc();
    else if (filter === "explore" && !exploreLoading) showExploreView();
}

const sidebar = document.getElementById("sidebar");
const addChannelModal = document.getElementById("addChannelModal");
const settingsModal = document.getElementById("settingsModal");
const groupModal = document.getElementById("groupModal");

function isSidebarOpen() {
    return !!sidebar?.classList.contains("sidebar-open");
}

function isModalOpen() {
    return openModalElement !== null;
}

function updateScrollLock() {
    document.documentElement.classList.toggle("scroll-locked", playerMode === "expanded" || isSidebarOpen() || isModalOpen());
}

function openModal(modal) {
    if (!modal || isModalOpen()) return;

    if (isSidebarOpen()) {
        setSidebarOpen(false);
        replaceOverlay(closeSidebar, closeModal);
    } else {
        openOverlay(closeModal);
    }

    openModalElement = modal;
    modal.classList.add("modal-open");
    updateScrollLock();
}

function closeModal() {
    if (!openModalElement) return;
    openModalElement.classList.remove("modal-open");
    openModalElement = null;
    updateScrollLock();
    closeOverlay(closeModal);
}

// Close a dialog when clicking outside its card
document.querySelectorAll(".modal-backdrop").forEach(modal => {
    modal.addEventListener("click", event => {
        if (event.target === modal) closeModal();
    });
});

// Video Player
const playerEl = document.getElementById("player");
const playerVideo = document.getElementById("playerVideo");
const feedGrid = document.getElementById("feedGrid");
const watchLaterGrid = document.getElementById("watchLaterGrid");
const starredGrid = document.getElementById("starredGrid");

// Lazy loading: the page renders the newest videos, older ones come in pages while scrolling.
// Per subscription the page knows how far its videos are loaded: a cursor (date and id of the
// oldest loaded video) or null when all are there. A view only shows cards down to the cursor of
// its channels, so there are never gaps; cards loaded further for another view stay hidden.
const feedMore = document.getElementById("feedMore");
const channelCursors = new Map(subscriptions.map(channel => [channel.id, window.feedPage?.cursor ?? null]));
const channelCounts = { ...(window.feedPage?.counts || {}) };
const watchedVideos = new Set(window.serverWatched || []);
const pendingWatched = new Set();
let feedPageLoading = false;
let feedPageRetryAt = 0;

function syncWatchedButtons() {
    document.querySelectorAll("[data-mark-watched]").forEach(button => {
        const id = button.dataset.markWatched || activeVideoID;
        button.hidden = !isYouTubeID(id) || watchedVideos.has(id);
        button.disabled = pendingWatched.has(id);
    });
}

function hideWatchedVideos(ids) {
    for (const id of ids) {
        if (watchedVideos.has(id)) continue;
        watchedVideos.add(id);
        const channel = feedGrid && findCard(id, feedGrid)?.closest(".feed-item")?.dataset.channelId;
        if (channelCounts[channel] > 0) channelCounts[channel]--;
    }
    syncWatchedButtons();
    applyFilter();
    if (currentFilter === "explore") updateExploreVideoCount();
}

async function syncWatchedVideos() {
    if (!window.serverUserId || document.hidden) return;
    try {
        const response = await postApi("get_watched", {});
        if (!response.ok) return;
        const data = await response.json();
        if (Array.isArray(data.ids)) hideWatchedVideos(data.ids);
    } catch (error) {
        console.error("Error syncing watched videos", error);
    }
}

document.addEventListener("visibilitychange", syncWatchedVideos);

async function markWatched(videoID) {
    if (!isYouTubeID(videoID) || watchedVideos.has(videoID) || pendingWatched.has(videoID)) return;
    pendingWatched.add(videoID);
    syncWatchedButtons();
    try {
        const response = await fetch('/api/public.php', {
            method: 'POST',
            body: new URLSearchParams({ type: 'mark_watched', ids: videoID }),
            keepalive: true
        });
        if (!response.ok || (await response.json()).ok !== true) throw new Error("Watched status was not saved");
        hideWatchedVideos([videoID]);
    } catch (error) {
        console.error("Error saving watched video", error);
        showFeedStatus("Video konnte nicht als gesehen markiert werden.", false, 4000);
    } finally {
        pendingWatched.delete(videoID);
        syncWatchedButtons();
    }
}

// Feed order is newest first, videos with the same date by id descending (sort_feed on the server)
function isOlder(a, b) {
    return a.date < b.date || (a.date === b.date && a.id < b.id);
}

// Of two cursors the one with less loaded; null (everything loaded) counts as the oldest
function newerCursor(a, b) {
    if (a === null) return b;
    if (b === null) return a;
    return isOlder(a, b) ? b : a;
}

function feedChannelIDs(channels) {
    return channels ? [...channels] : subscriptions.map(channel => channel.id);
}

function feedCursor(channels) {
    return feedChannelIDs(channels).reduce((cursor, id) => newerCursor(cursor, channelCursors.get(id) ?? null), null);
}

function feedItemPosition(item) {
    return { date: Number(item.dataset.date), id: item.querySelector(".video-card").dataset.videoId };
}

function feedVideoCount(channels) {
    return feedChannelIDs(channels).reduce((sum, id) => sum + (channelCounts[id] || 0), 0);
}

async function loadMoreFeed() {
    if (feedPageLoading || !feedGrid || currentFilter === "explore" || listGrid(currentFilter)) return;
    if (Date.now() < feedPageRetryAt) return;
    const ids = feedChannelIDs(channelsForFilter(currentFilter));
    const cursor = feedCursor(new Set(ids));
    if (cursor === null) return;

    feedPageLoading = true;
    try {
        const data = await (await postApi("feed_page", {
            channels: ids.join(","),
            before_date: cursor.date,
            before_id: cursor.id,
        })).json();
        mergeChannelVideos(data.videos || [], false);
        // A cursor only moves down: a channel loaded further for another view keeps that
        ids.forEach(id => {
            const current = channelCursors.get(id) ?? null;
            if (current !== null) channelCursors.set(id, data.cursor === null || isOlder(data.cursor, current) ? data.cursor : current);
        });
    } catch (e) {
        console.error("Error loading more videos", e);
        feedPageRetryAt = Date.now() + 5000;
        setTimeout(maybeLoadMore, 5000);
    }
    feedPageLoading = false;
    renderWatchProgress();
    syncWatchLater();
    syncStarred();
    observeDurations();
}

// Loads the next page when the end of the view is less than about two screens away
function maybeLoadMore() {
    if (!feedMore || feedMore.hidden || feedPageLoading) return;
    if (feedMore.getBoundingClientRect().top < window.innerHeight * 2) loadMoreFeed();
}

if (feedMore && "IntersectionObserver" in window) {
    new IntersectionObserver(entries => {
        if (entries.some(entry => entry.isIntersecting)) maybeLoadMore();
    }, { rootMargin: "0px 0px 100% 0px" }).observe(feedMore);
} else if (feedMore) {
    window.addEventListener("scroll", maybeLoadMore, { passive: true });
}

// The grid of a view that is a saved list instead of a part of the feed
function listGrid(filter) {
    if (filter === "watch-later") return watchLaterGrid;
    if (filter === "starred") return starredGrid;
    return null;
}

function sendPlayerCommand(iframe, func, args = []) {
    iframe?.contentWindow?.postMessage(JSON.stringify({ event: 'command', func, args }), PLAYER_ORIGIN);
}

function findCard(videoID, scope = document) {
    return [...scope.querySelectorAll(".video-card[data-video-id]")].find(card => card.dataset.videoId === videoID) || null;
}

function saveActiveProgress() {
    if (!activeVideoID || activeDuration <= 0) return;
    try {
        saveWatchProgress(activeVideoID, activeCurrentTime, activeDuration);
        const pct = (activeCurrentTime / activeDuration) * 100;
        if (activeElement) updateCardProgress(activeElement, pct);
        syncProgressToServer(activeVideoID, activeCurrentTime, activeDuration, pct);
    } catch (e) {
        console.error("Error saving progress on cleanup", e);
    }
}

// Keep the player usable even if an extension blocks the optional script.
const sponsorBlock = typeof SponsorBlock === "function" ? new SponsorBlock() : null;
const sponsorBlockToggle = document.getElementById("sponsorBlockToggle");
if (sponsorBlockToggle && sponsorBlock && window.crypto?.subtle) {
    try { sponsorBlockToggle.checked = localStorage.getItem("sponsorBlock") !== "off"; } catch {}
    sponsorBlockToggle.addEventListener("change", () => {
        try { localStorage.setItem("sponsorBlock", sponsorBlockToggle.checked ? "on" : "off"); } catch {}
        sponsorBlock.load(sponsorBlockToggle.checked ? activeVideoID : null);
    });
} else if (sponsorBlockToggle) {
    sponsorBlockToggle.checked = false;
    sponsorBlockToggle.disabled = true;
}

// Follows activeVideoID, so the same iframe keeps working when autoplay loads the next video into it
function createPlayerMessageListener(iframe) {
    let lastSyncTime = Date.now();
    let playerEventsRegistered = false;
    let endHandledFor = null;

    function disableCaptions(unloadModule = true) {
        // The URL parameter alone still permits YouTube's saved caption preference.
        // These caption controls are undocumented and may change in YouTube's player.
        sendPlayerCommand(iframe, 'setOption', ['captions', 'track', {}]);
        if (unloadModule) sendPlayerCommand(iframe, 'unloadModule', ['captions']);
    }

    function handleEnded() {
        if (playerSwitching || endHandledFor === activeVideoID) return;
        const videoID = activeVideoID;
        endHandledFor = videoID;
        markWatched(videoID);
        // Leave the message handler before the next video gets loaded
        setTimeout(() => playNextFromWatchLater(videoID), 0);
    }

    // Until the next video plays, messages can still describe the one that ended
    function isStale(info) {
        const loadedID = info?.videoData?.video_id;
        if (loadedID && loadedID !== activeVideoID) return true;
        if (playerSwitching && info?.playerState === 1) playerSwitching = false;
        return playerSwitching;
    }

    return (event) => {
        if (event.origin !== PLAYER_ORIGIN || event.source !== iframe.contentWindow) {
            return;
        }

        try {
            const data = JSON.parse(event.data);

            if (data.event === 'initialDelivery' || data.event === 'onReady') {
                if (!playerEventsRegistered) {
                    sendPlayerCommand(iframe, 'addEventListener', ['onApiChange']);
                    sendPlayerCommand(iframe, 'addEventListener', ['onStateChange']);
                    playerEventsRegistered = true;
                }
                disableCaptions();
            }

            if (data.event === 'onApiChange') {
                // Unloading also emits onApiChange; avoid repeatedly unloading here.
                disableCaptions(false);
            }

            if (data.event === 'infoDelivery' && data.info) {
                if (isStale(data.info)) return;
                const videoID = activeVideoID;
                const card = activeElement;
                if (data.info.playerState !== undefined) {
                    activePlayerState = data.info.playerState;
                    if (activePlayerState === 1) endHandledFor = null; // replayed
                    if (activePlayerState === 0) handleEnded();
                }
                if (data.info.currentTime !== undefined) {
                    activeCurrentTime = data.info.currentTime;
                }
                if (data.info.duration !== undefined) {
                    activeDuration = data.info.duration;
                }

                if (sponsorBlock && activePlayerState === 1 && data.info.currentTime !== undefined) {
                    const target = sponsorBlock.skipTarget(activeCurrentTime, activeDuration);
                    if (target !== null) sendPlayerCommand(iframe, 'seekTo', [target, true]);
                }
                if (activeDuration > 0) {
                    saveWatchProgress(videoID, activeCurrentTime, activeDuration);
                    const pct = (activeCurrentTime / activeDuration) * 100;
                    if (card) updateCardProgress(card, pct);

                    const now = Date.now();
                    if (now - lastSyncTime >= 2000) {
                        lastSyncTime = now;
                        syncProgressToServer(videoID, activeCurrentTime, activeDuration, pct);
                    }
                }
            }

            if (data.event === 'onStateChange') {
                const state = data.info;
                if (isStale({ playerState: state })) return;
                const videoID = activeVideoID;
                activePlayerState = state;
                if (state === 1) endHandledFor = null;
                if (state === 1 || state === 5) {
                    disableCaptions();
                }
                if (state === 2 || state === 0) {
                    if (activeDuration > 0) {
                        const pct = (activeCurrentTime / activeDuration) * 100;
                        syncProgressToServer(videoID, activeCurrentTime, activeDuration, pct);
                    }
                }
                if (state === 0) handleEnded();
            }
        } catch (e) {
            // Ignore parse errors from non-JSON messages
        }
    };
}

function unmountPlayerIframe() {
    if (activeMessageListener) {
        activeMessageTarget?.removeEventListener("message", activeMessageListener);
    }
    activeMessageListener = null;
    activeMessageTarget = null;
    if (activeIframe?.tagName === "VIDEO") {
        // Removing the element alone would leave the download running
        const video = activeIframe;
        activeIframe = null;
        video.pause();
        video.removeAttribute("src");
        video.load();
        video.remove();
    }
    activeIframe?.remove();
    activeIframe = null;
}

// Creates the YouTube iframe in the page player or in the PiP window and resumes at activeCurrentTime.
function mountPlayerIframe(container, autoplay) {
    unmountPlayerIframe();
    playerSwitching = false;
    if (sponsorBlock) sponsorBlock.lastTarget = null;
    if (!isYouTubeID(activeVideoID)) {
        mountTalkVideo(container, autoplay);
        return;
    }

    const ownerWindow = container.ownerDocument.defaultView;
    const iframe = container.ownerDocument.createElement("iframe");
    iframe.title = $("#playerTitle")?.textContent || "YouTube";
    iframe.setAttribute("frameborder", "0");
    iframe.setAttribute("allowfullscreen", "true");
    iframe.setAttribute("allow", "autoplay; encrypted-media; fullscreen; picture-in-picture");
    iframe.setAttribute("referrerpolicy", "strict-origin-when-cross-origin");

    const params = new URLSearchParams({
        autoplay: autoplay ? 1 : 0,
        playsinline: 1,
        rel: 0,
        color: 'white',
        modestbranding: 1,
        enablejsapi: 1,
        cc_load_policy: 0,
        origin: window.location.origin
    });
    const startOffset = Math.floor(activeCurrentTime);
    if (startOffset > 0) {
        params.set("start", startOffset);
    }
    iframe.src = `${PLAYER_ORIGIN}/embed/${encodeURIComponent(activeVideoID)}?${params}`;
    container.appendChild(iframe);

    activeIframe = iframe;
    activeMessageTarget = ownerWindow;
    activeMessageListener = createPlayerMessageListener(iframe);
    ownerWindow.addEventListener("message", activeMessageListener);

    iframe.addEventListener("load", () => {
        let attempts = 0;
        const interval = setInterval(() => {
            if (attempts > 10 || !iframe.isConnected) {
                clearInterval(interval);
                return;
            }
            try {
                iframe.contentWindow.postMessage(JSON.stringify({ event: 'listening' }), PLAYER_ORIGIN);
                sendPlayerCommand(iframe, 'setOption', ['captions', 'track', {}]);
                sendPlayerCommand(iframe, 'unloadModule', ['captions']);
            } catch (e) { }
            attempts++;
        }, 250);
    });
}

function stopVideo() {
    sponsorBlock?.load(null);
    saveActiveProgress();
    unmountPlayerIframe();
    document.querySelectorAll(".video-card.is-playing").forEach(card => card.classList.remove("is-playing"));
    activeVideoID = null;
    activeElement = null;
    activeCurrentTime = 0;
    activeDuration = 0;
    activePlayerState = -1;
    playerSwitching = false;
}

function closePipWindow() {
    if (!activePipWindow) return;
    const pipWindow = activePipWindow;
    activePipWindow = null;
    activePipBody = null;
    pipWindow.close();
}

function cleanupActivePlayer() {
    stopVideo();
    closePipWindow();
}

function setPlayerMode(mode) {
    if (!playerEl) return;
    const wasExpanded = playerMode === "expanded";
    playerMode = mode;
    playerEl.hidden = mode === "closed" || mode === "pip";
    playerEl.dataset.mode = mode;
    document.documentElement.classList.toggle("mini-player-open", mode === "mini");

    if (mode === "expanded" && !wasExpanded) {
        openOverlay(minimizePlayer);
        playerEl.querySelector(".player-window").focus({ preventScroll: true });
        wakePlayerControls();
    }
    if (mode !== "expanded" && wasExpanded) {
        closeOverlay(minimizePlayer);
    }
    updateScrollLock();
}

function minimizePlayer() {
    if (playerMode === "expanded") setPlayerMode("mini");
}

function expandPlayer() {
    if (playerMode === "mini") setPlayerMode("expanded");
}

function closePlayer() {
    const card = activeElement;
    cleanupActivePlayer();
    setPlayerMode("closed");
    card?.focus({ preventScroll: true });
}

// Shows the channel's videos in the feed while the video keeps playing in the mini player
function showActiveChannel() {
    const item = activeElement?.closest(".feed-item");
    if (!item) return;
    const channel = subscriptions.find(other => other.id === item.dataset.channelId || other.youtube_id === item.dataset.youtubeId);
    if (channel) {
        minimizePlayer();
        filterFeed(`channel:${channel.id}`);
    } else if (currentFilter === "explore" && exploreFeedGrid.contains(item)) {
        minimizePlayer();
        exploreSelected = null;
        exploreDirectory = false;
        openExploreChannel(item.dataset.youtubeId);
    }
}

function setCinemaMode(enabled) {
    cinemaMode = enabled;
    if (!playerEl) return;
    playerEl.dataset.cinema = String(enabled);
    playerEl.querySelector('[data-player-action="cinema"]')?.setAttribute("aria-pressed", String(enabled));
    wakePlayerControls();
    try {
        localStorage.setItem('oabos_cinema_mode', enabled ? '1' : '0');
    } catch (e) { }
}

// In cinema mode the controls fade out when the mouse rests and come back when it moves.
// Movement over the video itself is not visible to the page (cross-origin iframe), so the
// controls reappear as soon as the cursor leaves the video or moves below it.
function wakePlayerControls() {
    playerEl?.classList.remove("controls-idle");
    clearTimeout(controlsIdleTimer);
    controlsIdleTimer = setTimeout(() => playerEl?.classList.add("controls-idle"), 2500);
}

playerEl?.addEventListener("mousemove", wakePlayerControls);
playerEl?.addEventListener("focusin", wakePlayerControls);

// The list under the video on phones: every video of the list it was opened from
function renderUpNext(card) {
    const grid = card.closest(".feed-grid") || feedGrid;
    const cards = grid ? [...grid.querySelectorAll(".feed-item:not([hidden]) .video-card")] : [];

    $("#playerMoreList").replaceChildren(...cards.map(other => {
        const row = document.createElement("div");
        row.className = "more-row";
        row.classList.toggle("is-current", other.dataset.videoId === card.dataset.videoId);

        const button = document.createElement("button");
        button.type = "button";
        button.className = "more-item clickable";
        button.dataset.videoId = other.dataset.videoId;

        const thumbnailWrapper = document.createElement("span");
        thumbnailWrapper.className = "more-thumbnail-wrapper";
        const thumbnail = document.createElement("img");
        thumbnail.className = "more-thumbnail";
        thumbnail.src = other.querySelector(".video-thumbnail").getAttribute("src");
        thumbnail.alt = "";
        thumbnail.loading = "lazy";
        thumbnailWrapper.append(thumbnail);
        const duration = other.querySelector(".video-duration");
        if (duration) thumbnailWrapper.append(duration.cloneNode(true));

        const text = document.createElement("span");
        text.className = "more-text";
        const title = document.createElement("span");
        title.className = "more-title";
        title.textContent = other.querySelector(".video-title").textContent.trim();
        const meta = document.createElement("span");
        meta.className = "more-time";
        meta.textContent = [...other.querySelectorAll(".channel-name, .views, .time")].map(part => part.textContent.trim()).join(" · ");
        text.append(title, meta);

        button.append(thumbnailWrapper, text);
        // The card's own toggle, so syncWatchLater keeps both in the same state
        row.append(button);
        const watchLater = other.closest(".feed-item").querySelector(".watch-later-btn");
        if (watchLater) row.append(watchLater.cloneNode(true));
        return row;
    }));
    $("#playerMoreTitle").textContent = grid?.dataset.title || filterTitle(currentFilter);
    $("#playerMore").hidden = cards.length < 2;
}

// Views, upload date and description come from the feed cache and load after the player opens
const videoDetails = new Map();
const playerDescription = $("#playerDescription");
const playerDescriptionText = $("#playerDescriptionText");
const playerDescriptionToggle = $("#playerDescriptionToggle");

function linkifyText(text) {
    return text.split(/(https?:\/\/[^\s]+)/g).map((part, index) => {
        if (index % 2 === 0) return document.createTextNode(part);
        const link = document.createElement("a");
        link.href = part;
        link.textContent = part;
        link.target = "_blank";
        link.rel = "noopener noreferrer";
        return link;
    });
}

// The toggle only shows when the clamped text is cut off
function updateDescriptionToggle() {
    const expanded = playerDescription.classList.contains("is-expanded");
    playerDescriptionToggle.hidden = !expanded && playerDescriptionText.scrollHeight <= playerDescriptionText.clientHeight + 1;
}

function setDescriptionExpanded(expanded) {
    playerDescription.classList.toggle("is-expanded", expanded);
    playerDescriptionToggle.setAttribute("aria-expanded", String(expanded));
    playerDescriptionToggle.textContent = expanded ? "Weniger anzeigen" : "Mehr anzeigen";
    updateDescriptionToggle();
}

// Shows the card's view count until the details have loaded
function renderVideoDetails(card, details) {
    const feedItem = card.closest(".feed-item");
    const views = details?.views ?? (feedItem?.dataset.views ? Number(feedItem.dataset.views) : null);
    const description = (details?.description || "").trim();
    const date = new Date(Number(feedItem?.dataset.date) * 1000);

    const meta = [];
    if (views !== null) meta.push(views === 1 ? "1 Aufruf" : `${views.toLocaleString("de-DE")} Aufrufe`);
    if (!isNaN(date)) meta.push(date.toLocaleDateString("de-DE", { day: "numeric", month: "long", year: "numeric" }));
    $("#playerDescriptionMeta").textContent = meta.join(" · ");

    playerDescriptionText.replaceChildren(...linkifyText(description));
    playerDescriptionText.hidden = !description;
    const tags = feedItem?.querySelector(".talk-tags")?.textContent || "";
    $("#playerTags").textContent = tags;
    $("#playerTags").hidden = !tags;
    playerDescription.hidden = views === null && !description;
    setDescriptionExpanded(false);
}

async function loadVideoDetails(card) {
    const videoID = card.dataset.videoId;
    const feedItem = card.closest(".feed-item");
    const channelID = feedItem?.dataset.channelId;
    const youtubeID = feedItem?.dataset.youtubeId; // videos from the explore view
    renderVideoDetails(card, videoDetails.get(videoID));
    const isTalk = !isYouTubeID(videoID);
    if (videoDetails.has(videoID) || (!isTalk && !channelID && !youtubeID)) return;

    try {
        if (isTalk) {
            const talk = await loadCccEvent(videoID);
            const details = { description: talk.description, views: talk.view_count ?? null };
            videoDetails.set(videoID, details);
            if (activeVideoID === videoID) renderVideoDetails(card, details);
            return;
        }
        const res = await postApi("video_details", { id: videoID, channel_id: channelID || "", youtube_id: youtubeID || "" });
        const data = await res.json();
        if (data.error) return;
        // Not remembered while the channel is still being downloaded, so the next open asks again
        if (data.description !== null || data.views !== null) videoDetails.set(videoID, data);
        if (activeVideoID === videoID) renderVideoDetails(card, data);
    } catch (e) {
        console.error("Error loading video details", e);
    }
}

playerDescriptionToggle?.addEventListener("click", () => {
    setDescriptionExpanded(!playerDescription.classList.contains("is-expanded"));
});

// Measured again when the hidden player becomes visible or changes size
if (playerDescriptionText) new ResizeObserver(updateDescriptionToggle).observe(playerDescriptionText);

function fillPlayerDetails(card) {
    const title = card.querySelector(".video-title").textContent.trim();
    const avatar = card.querySelector(".channel-avatar");
    const playerAvatar = $("#playerChannelAvatar");

    $("#playerTitle").textContent = title;
    $("#playerMiniTitle").textContent = title;
    $("#playerChannel").textContent = card.querySelector(".channel-name").textContent.trim();
    const item = card.closest(".feed-item");
    $("#playerChannelButton").disabled = !exploreFeedGrid.contains(card) &&
        !subscriptions.some(channel => channel.id === item?.dataset.channelId || channel.youtube_id === item?.dataset.youtubeId);
    $("#playerTime").textContent = card.querySelector(".time").textContent.trim();
    playerAvatar.style.cssText = avatar.style.cssText;
    playerAvatar.replaceChildren(...[...avatar.childNodes].map(node => node.cloneNode(true)));
    const isTalk = !isYouTubeID(card.dataset.videoId);
    playerEl.dataset.talk = String(isTalk);
    const website = $("#playerYoutubeLink");
    website.href = isTalk ? JSON.parse(item.dataset.talk || "{}").link || "https://media.ccc.de/" : `https://www.youtube.com/watch?v=${encodeURIComponent(card.dataset.videoId)}`;
    website.title = isTalk ? "Auf media.ccc.de öffnen" : "Auf YouTube öffnen";
    website.querySelector(".player-btn-label").textContent = isTalk ? "media.ccc.de" : "YouTube";
    renderUpNext(card);
    loadVideoDetails(card);
}

// keepMode: used by autoplay, so the next video stays in the mini player or PiP window.
// It loads the next video into the player that is already there: browsers (Safari, iOS, the
// PiP window) block a new player that starts with sound when no tap or click came before.
function openVideo(videoID, { card = null, keepMode = false } = {}) {
    if (!playerEl) return;

    if (videoID === activeVideoID && activeIframe) {
        expandPlayer();
        return;
    }

    card = card || findCard(videoID, listGrid(currentFilter) || feedGrid) || findCard(videoID);
    if (!card) return;

    // Only the YouTube player can load another video
    const reusePlayer = keepMode && activeIframe?.tagName === "IFRAME" && isYouTubeID(videoID);
    if (reusePlayer) {
        saveActiveProgress();
        document.querySelectorAll(".video-card.is-playing").forEach(other => other.classList.remove("is-playing"));
        activeCurrentTime = 0;
        activeDuration = 0;
        activePlayerState = -1;
    } else {
        stopVideo();
    }

    activeVideoID = videoID;
    sponsorBlock?.load(sponsorBlockToggle?.checked ? videoID : null);
    syncWatchedButtons();
    activeElement = card;
    card.classList.add("is-playing");

    const saved = getWatchProgress(videoID);
    if (saved && saved.time > 5) {
        const pct = saved.percentage || (saved.time / saved.duration) * 100;
        if (pct < 95) {
            activeCurrentTime = Math.floor(saved.time);
        }
    }

    fillPlayerDetails(card);
    syncWatchLater();
    syncStarred();

    if (reusePlayer) {
        playerSwitching = true;
        activeIframe.title = $("#playerTitle").textContent;
        if (activePipWindow) activePipWindow.document.title = $("#playerTitle").textContent;
        sendPlayerCommand(activeIframe, 'loadVideoById', [{ videoId: videoID, startSeconds: activeCurrentTime }]);
        playerEl.querySelector(".player-scroll").scrollTop = 0;
        return;
    }

    // While the picture-in-picture window is open, new videos play there
    if (activePipWindow) {
        activePipWindow.document.title = $("#playerTitle").textContent;
        mountPlayerIframe(activePipBody, true);
        return;
    }

    mountPlayerIframe(playerVideo, true);
    if (!keepMode || playerMode === "closed") setPlayerMode("expanded");
    playerEl.scrollTop = 0;
    playerEl.querySelector(".player-scroll").scrollTop = 0;
}

// Document Picture-in-Picture moves the player into an always-on-top window.
// The PiP window is an about:blank document that sends no Referer, which YouTube rejects
// (error 153), so the player is mounted inside pip.html loaded from this site.
// The iframe reloads when it changes documents, so it resumes at the current time.
async function enterPictureInPicture() {
    if (!activeVideoID || activePipWindow || !("documentPictureInPicture" in window)) return;

    let pipWindow;
    try {
        pipWindow = await window.documentPictureInPicture.requestWindow({ width: 640, height: 360 });
    } catch (e) {
        console.error("Error opening picture-in-picture window", e);
        return;
    }

    const style = pipWindow.document.createElement("style");
    style.textContent = "html, body { margin: 0; height: 100%; background: #000; overflow: hidden; } iframe, video { display: block; width: 100%; height: 100%; border: 0; }";
    pipWindow.document.head.appendChild(style);
    pipWindow.document.title = $("#playerTitle").textContent;

    const host = pipWindow.document.createElement("iframe");
    host.src = "/pip.html";
    host.setAttribute("allow", "autoplay; encrypted-media; fullscreen; picture-in-picture");
    pipWindow.document.body.appendChild(host);
    await new Promise(resolve => host.addEventListener("load", resolve, { once: true }));
    if (pipWindow.closed || !activeVideoID) {
        pipWindow.close();
        return;
    }

    activePipWindow = pipWindow;
    activePipBody = host.contentDocument.body;
    playerModeBeforePip = playerMode;
    mountPlayerIframe(activePipBody, activePlayerState !== 2);
    setPlayerMode("pip");

    // Closing the window (or "back to tab") returns the video to the page
    pipWindow.addEventListener("pagehide", () => {
        if (activePipWindow !== pipWindow) return;
        activePipWindow = null;
        activePipBody = null;
        if (!activeVideoID) return;
        mountPlayerIframe(playerVideo, false);
        setPlayerMode(playerModeBeforePip);
    });
}

playerEl?.addEventListener("click", event => {
    const action = event.target.closest("[data-player-action]")?.dataset.playerAction;
    if (action === "close") closePlayer();
    if (action === "minimize") minimizePlayer();
    if (action === "expand") expandPlayer();
    if (action === "cinema") setCinemaMode(!cinemaMode);
    if (action === "pip") enterPictureInPicture();
    if (action === "watch-later") toggleWatchLater(activeVideoID);
    if (action === "star") toggleStarred(activeVideoID);
    if (action === "channel") showActiveChannel();
});

// Open YouTube at the current position and pause the embedded player
$("#playerYoutubeLink")?.addEventListener("click", event => {
    if (activeIframe?.tagName === "VIDEO") {
        activeIframe.pause();
        return;
    }
    const time = Math.floor(activeCurrentTime);
    event.currentTarget.href = `https://www.youtube.com/watch?v=${encodeURIComponent(activeVideoID)}${time > 0 ? `&t=${time}s` : ''}`;
    sendPlayerCommand(activeIframe, 'pauseVideo');
});

document.addEventListener("click", event => {
    const target = event.target.closest("[data-video-id]");
    if (target) {
        openVideo(target.dataset.videoId, { card: target.classList.contains("video-card") ? target : null });
    }
});

// Keyboard shortcuts like on YouTube: t = cinema mode, i = mini player
document.addEventListener("keydown", event => {
    if (event.key === "Escape") {
        if (channelDrag) cancelChannelDrag();
        else if (isModalOpen()) closeModal();
        else if (isSidebarOpen()) closeSidebar();
        else if (playerMode === "expanded") closePlayer();
        return;
    }
    if (isModalOpen() || event.ctrlKey || event.metaKey || event.altKey || event.target.closest?.("input, textarea")) return;
    if (event.key === "t" && playerMode === "expanded") setCinemaMode(!cinemaMode);
    if (event.key === "i" && playerMode === "expanded") minimizePlayer();
    else if (event.key === "i" && playerMode === "mini") expandPlayer();
});

// Autoplay (called watch later in the code and on the server): a queue stored on the server.
// When a video ends, a finished queue entry leaves the list and the next one starts in the same player mode.
function watchLaterIDs() {
    return [...(watchLaterGrid?.querySelectorAll(".video-card") || [])].map(card => card.dataset.videoId);
}

function syncWatchLater() {
    const ids = new Set(watchLaterIDs());
    document.querySelectorAll("[data-watch-later]").forEach(button => {
        const saved = ids.has(button.dataset.watchLater);
        const label = saved ? "Aus Autoplay entfernen" : "Zu Autoplay hinzufügen";
        button.setAttribute("aria-pressed", String(saved));
        button.setAttribute("aria-label", label);
        button.title = label;
    });
    const playerButton = playerEl?.querySelector('[data-player-action="watch-later"]');
    playerButton?.setAttribute("aria-pressed", String(ids.has(activeVideoID)));
    if (playerButton) playerButton.title = ids.has(activeVideoID) ? "Aus Autoplay entfernen" : "Zu Autoplay hinzufügen";
    const count = document.getElementById("watchLaterCount");
    if (count) count.textContent = ids.size || "";
    applyFilter();
}

const saveWatchLater = createSaver("save_watch_later", "items", () => [...watchLaterGrid.querySelectorAll(".feed-item")].map(item => ({
    id: item.querySelector(".video-card").dataset.videoId,
    title: item.querySelector(".video-title").textContent.trim(),
    channel: item.querySelector(".channel-name").textContent.trim(),
    channel_id: item.dataset.channelId,
    date: Number(item.dataset.date),
    views: item.dataset.views ? Number(item.dataset.views) : null,
    duration: item.dataset.duration ? Number(item.dataset.duration) : null,
    youtube_id: item.dataset.youtubeId || null,
})));

function removeFromWatchLater(videoID) {
    const card = findCard(videoID, watchLaterGrid);
    if (!card) return;
    // Keep updating the progress of the playing video on its feed card
    if (card === activeElement) {
        activeElement = findCard(videoID, feedGrid);
        activeElement?.classList.add("is-playing");
    }
    card.closest(".feed-item").remove();
    syncWatchLater();
    saveWatchLater();
}

function toggleWatchLater(videoID) {
    if (!videoID || !watchLaterGrid) return;

    if (findCard(videoID, watchLaterGrid)) {
        removeFromWatchLater(videoID);
        showFeedStatus("Aus Autoplay entfernt", false, 2000);
        return;
    }

    const item = cloneFeedItem(videoID);
    if (!item) return;
    watchLaterGrid.appendChild(item);
    renderWatchProgress();
    syncWatchLater();
    saveWatchLater();
    showFeedStatus("Zu Autoplay hinzugefügt", false, 2000);
}

// A copy of a video's card for one of the lists
function cloneFeedItem(videoID) {
    const source = findCard(videoID);
    if (!source) return null;
    const item = source.closest(".feed-item").cloneNode(true);
    item.hidden = false;
    item.classList.remove("is-new");
    item.querySelector(".video-card").classList.remove("is-playing");
    return item;
}

// The video after the one that ended; a video from elsewhere continues with the first of the list
function playNextFromWatchLater(endedVideoID) {
    if (endedVideoID !== activeVideoID) return;
    const queue = watchLaterIDs();
    const position = queue.indexOf(endedVideoID);
    removeFromWatchLater(endedVideoID);

    const nextID = position === -1 ? queue[0] : queue[position + 1];
    if (!nextID) {
        if (position !== -1) showFeedStatus("Ende der Autoplay-Liste", false, 3000);
        return;
    }
    const next = findCard(nextID, watchLaterGrid);
    showFeedStatus(`Als Nächstes: ${next.querySelector(".video-title").textContent.trim()}`, false, 3500);
    openVideo(nextID, { card: next, keepMode: true });
}

document.addEventListener("click", event => {
    const watched = event.target.closest("[data-mark-watched]");
    if (watched) markWatched(watched.dataset.markWatched || activeVideoID);
    const button = event.target.closest("[data-watch-later]");
    if (button) toggleWatchLater(button.dataset.watchLater);
    const starButton = event.target.closest("[data-star]");
    if (starButton) toggleStarred(starButton.dataset.star);
    const tvButton = event.target.closest("[data-tv-queue]");
    if (tvButton) sendToTv(tvButton);
});

async function sendToTv(button) {
    const item = button.closest('.feed-item');
    if (!item || button.disabled) return;
    button.disabled = true;
    const fields = new URLSearchParams({
        type: 'tv_queue_add', id: button.dataset.tvQueue,
        title: item.querySelector('.video-title')?.textContent.trim() || '',
        channel: item.querySelector('.channel-name')?.textContent.trim() || '',
        channel_id: item.dataset.channelId || '', youtube_id: item.dataset.youtubeId || '',
        date: item.dataset.date || '', duration: item.dataset.duration || '', views: item.dataset.views || '',
    });
    try {
        const response = await fetch('api/app.php', { method: 'POST', body: fields, credentials: 'same-origin' });
        const result = await response.json();
        if (!response.ok || result.error) throw new Error(result.error || 'Speichern fehlgeschlagen.');
        showFeedStatus('Zur TV-Watchlist hinzugefügt', false, 3000);
    } catch (error) {
        showFeedStatus(error.message || 'Die TV-Watchlist konnte nicht gespeichert werden.', false, 4000);
    } finally { button.disabled = false; }
}

// Favorites: starred videos are kept on the server with everything the card shows,
// so they stay for years, long after they left the feed. Saved one change at a time.
function starredIDs() {
    return new Set([...(starredGrid?.querySelectorAll(".video-card") || [])].map(card => card.dataset.videoId));
}

function syncStarred() {
    const ids = starredIDs();
    document.querySelectorAll("[data-star]").forEach(button => {
        const starred = ids.has(button.dataset.star);
        const label = starred ? "Aus Favoriten entfernen" : "Zu Favoriten hinzufügen";
        button.setAttribute("aria-pressed", String(starred));
        button.setAttribute("aria-label", label);
        button.title = label;
    });
    const playerButton = playerEl?.querySelector('[data-player-action="star"]');
    if (playerButton) {
        playerButton.setAttribute("aria-pressed", String(ids.has(activeVideoID)));
        playerButton.title = ids.has(activeVideoID) ? "Aus Favoriten entfernen" : "Zu Favoriten hinzufügen";
    }
    const count = document.getElementById("starredCount");
    if (count) count.textContent = ids.size || "";
    applyFilter();
}

function removeStarredCard(videoID) {
    const card = findCard(videoID, starredGrid);
    if (!card) return null;
    const item = card.closest(".feed-item");
    const next = item.nextElementSibling;
    // Keep updating the progress of the playing video on another card
    if (card === activeElement) {
        item.remove();
        activeElement = findCard(videoID);
        activeElement?.classList.add("is-playing");
    } else {
        item.remove();
    }
    return { item, next };
}

// One request at a time, so starring and unstarring quickly cannot reach the server in the wrong order
let starredRequests = Promise.resolve();

function postStarred(type, fields) {
    const request = starredRequests.then(async () => {
        const data = await (await postApi(type, fields)).json();
        if (data.error) throw new Error(data.error);
    });
    starredRequests = request.catch(() => { });
    return request;
}

async function toggleStarred(videoID) {
    if (!videoID || !starredGrid) return;

    if (findCard(videoID, starredGrid)) {
        const removed = removeStarredCard(videoID);
        syncStarred();
        showFeedStatus("Aus Favoriten entfernt", false, 2000);
        try {
            await postStarred("unstar", { id: videoID });
        } catch (e) {
            console.error("Error removing favorite", e);
            if (!findCard(videoID, starredGrid)) starredGrid.insertBefore(removed.item, removed.next?.isConnected ? removed.next : starredGrid.firstChild);
            syncStarred();
            showFeedStatus("Favorit konnte nicht entfernt werden", false, 4000);
        }
        return;
    }

    const item = cloneFeedItem(videoID);
    if (!item) return;
    starredGrid.prepend(item);
    renderWatchProgress();
    syncStarred();
    showFeedStatus("Zu Favoriten hinzugefügt", false, 2000);
    try {
        await postStarred("star", {
            id: videoID,
            title: item.querySelector(".video-title").textContent.trim(),
            channel: item.querySelector(".channel-name").textContent.trim(),
            channel_id: item.dataset.channelId || "",
            youtube_id: item.dataset.youtubeId || "",
            date: item.dataset.date || "",
            views: item.dataset.views || "",
            duration: item.dataset.duration || "",
            ...(item.dataset.talk ? { talk: item.dataset.talk, thumbnail: item.querySelector(".video-thumbnail").getAttribute("src") } : {}),
        });
    } catch (e) {
        console.error("Error saving favorite", e);
        removeStarredCard(videoID);
        syncStarred();
        showFeedStatus("Favorit konnte nicht gespeichert werden", false, 4000);
    }
}

// In-page replacement for confirm(), styled like the other dialogs
const confirmModal = document.getElementById("confirmModal");
let confirmCallback = null;

function confirmAction(title, text, label, onConfirm) {
    if (!confirmModal || isModalOpen()) return;
    $("#confirmTitle").textContent = title;
    $("#confirmText").textContent = text;
    $("#confirmSubmit").textContent = label;
    confirmCallback = onConfirm;
    openModal(confirmModal);
    $("#confirmSubmit").focus();
}

document.getElementById("confirmSubmit")?.addEventListener("click", () => {
    const callback = confirmCallback;
    confirmCallback = null;
    closeModal();
    callback?.();
});

function removeFromFeed(id, name) {
    confirmAction("Kanal entfernen?", `„${name}“ und seine Videos verschwinden aus deinem Feed.`, "Entfernen", () => {
        showFeedStatus("Kanal wird entfernt", true);
        postApi("remove", { id }).then(() => location.reload());
    });
}

// Navigation: views, groups and channels in the sidebar, chips on mobile
const feedTitle = document.getElementById("feedTitle");
const feedCount = document.getElementById("feedCount");
const chipBar = document.getElementById("chipBar");
const channelNav = document.getElementById("channelNav");
const byName = (a, b) => a.name.localeCompare(b.name, 'de', { sensitivity: 'base' });

try {
    collapsedGroups = new Set(JSON.parse(localStorage.getItem('oabos_collapsed_groups') || '[]'));
} catch (e) { }

// Channel ids a filter shows; null means all of them
function channelsForFilter(filter) {
    if (filter.startsWith("channel:")) return new Set([filter.slice(8)]);
    if (filter.startsWith("group:")) return new Set(channelGroups.find(group => group.id === filter.slice(6))?.channels || []);
    return null;
}

function filterTitle(filter) {
    if (filter === "watch-later") return "Autoplay";
    if (filter === "starred") return "Favoriten";
    if (filter === "explore") return "Entdecken";
    if (filter === "ccc") return "CCC";
    if (filter.startsWith("channel:")) return subscriptions.find(channel => channel.id === filter.slice(8))?.name || "Alle Videos";
    if (filter.startsWith("group:")) return channelGroups.find(group => group.id === filter.slice(6))?.name || "Alle Videos";
    return "Alle Videos";
}

// Shows the grid of the current view and filters its cards, also the ones loaded later
function applyFilter() {
    const exploring = currentFilter === "explore";
    if (exploreView) exploreView.hidden = !exploring;
    const ccc = currentFilter === "ccc";
    if (cccView) cccView.hidden = !ccc;
    if (feedViews) feedViews.hidden = exploring || ccc;
    if (exploring || ccc || !feedGrid) return;

    const list = listGrid(currentFilter);
    const channels = channelsForFilter(currentFilter);
    const cursor = feedCursor(channels);

    let visibleCount = 0;
    feedGrid.querySelectorAll(".feed-item").forEach(item => {
        const position = feedItemPosition(item);
        item.hidden = watchedVideos.has(position.id) || (channels !== null && !channels.has(item.dataset.channelId))
            || (cursor !== null && isOlder(position, cursor));
        if (!item.hidden) visibleCount++;
    });
    if (list) visibleCount = list.querySelectorAll(".feed-item").length;
    // The feed views count all videos, also the ones not loaded yet
    const totalCount = list ? visibleCount : Math.max(visibleCount, feedVideoCount(channels));

    feedGrid.hidden = !!list;
    watchLaterGrid.hidden = list !== watchLaterGrid;
    starredGrid.hidden = list !== starredGrid;
    document.getElementById("watchLaterEmpty").hidden = list !== watchLaterGrid || visibleCount > 0;
    document.getElementById("starredEmpty").hidden = list !== starredGrid || visibleCount > 0;
    const noChannels = document.getElementById("noChannels");
    if (noChannels) noChannels.hidden = !!list || subscriptions.length > 0;
    document.getElementById("feedEmpty").hidden = !subscriptions.length || !!list || channels !== null || visibleCount > 0 ||
        cursor !== null || !!feedGrid.querySelector(".feed-skeleton");
    document.getElementById("channelFeedEmpty").hidden = !!list || channels === null || visibleCount > 0 || feedLoading || cursor !== null;
    if (feedCount) feedCount.textContent = totalCount === 1 ? "1 Video" : `${totalCount.toLocaleString("de-DE")} Videos`;
    if (feedMore) feedMore.hidden = !!list || cursor === null;
    maybeLoadMore();
}

function syncFilterButtons() {
    document.querySelectorAll("[data-filter]").forEach(button => {
        const selected = button.dataset.filter === currentFilter;
        button.setAttribute("aria-pressed", String(selected));
        button.closest(".sub-item, .group-header")?.classList.toggle("is-active", selected);
    });
}

function filterFeed(filter, record = true) {
    if (filter === "ccc" && record) cccConference = null;
    currentFilter = filter;
    applyFilter();
    syncFilterButtons();
    if (feedTitle) feedTitle.textContent = filterTitle(filter);

    const selectedChip = chipBar?.querySelector('[aria-pressed="true"]');
    if (selectedChip) {
        chipBar.scrollTo({ left: selectedChip.offsetLeft - (chipBar.clientWidth - selectedChip.offsetWidth) / 2, behavior: 'smooth' });
    }

    window.scrollTo({ top: 0 });
    closeSidebar();
    if (filter === "explore") loadExplore();
    if (filter === "ccc") renderCcc();
    if (record) pushView();
}

function createButton(className, label, attributes = {}) {
    const button = document.createElement("button");
    button.type = "button";
    button.className = className;
    if (label) {
        button.setAttribute("aria-label", label);
        button.title = label;
    }
    for (const [key, value] of Object.entries(attributes)) {
        button.dataset[key] = value;
    }
    return button;
}

function createChannelAvatar(channel) {
    const avatar = document.createElement("span");
    avatar.className = "channel-avatar";
    avatar.style.setProperty("--avatar-hue", channel.hue);
    avatar.setAttribute("aria-hidden", "true");
    avatar.textContent = channel.initial;
    if (channel.avatar) {
        const image = document.createElement("img");
        image.src = channel.avatar;
        image.alt = "";
        image.loading = "lazy";
        image.decoding = "async";
        image.addEventListener("error", () => image.remove());
        avatar.appendChild(image);
    }
    return avatar;
}

function createChannelItem(channel) {
    const item = document.createElement("li");
    item.className = "sub-item channel-item";
    item.dataset.channelId = channel.id;

    const filter = createButton("sub-filter clickable", null, { filter: `channel:${channel.id}` });
    const name = document.createElement("span");
    name.className = "sub-name";
    name.textContent = channel.name;
    filter.append(createChannelAvatar(channel), name);

    const remove = createButton("trash-icon clickable", `Kanal ${channel.name} entfernen`, { removeChannel: channel.id, channelName: channel.name });
    remove.innerHTML = appIcons.delete;

    item.append(filter, remove);
    return item;
}

function createNavSection(groupID, header, channels) {
    const section = document.createElement("section");
    section.className = "nav-group";
    section.classList.toggle("is-empty", !channels.length);
    section.dataset.dropGroup = groupID;

    const list = document.createElement("ul");
    list.className = "sub-list channel-list";
    channels.forEach(channel => list.appendChild(createChannelItem(channel)));
    if (!channels.length) {
        const hint = document.createElement("li");
        hint.className = "channel-drop-hint";
        hint.textContent = "Kanäle hierher ziehen";
        list.appendChild(hint);
    }

    if (header) section.appendChild(header);
    section.appendChild(list);
    return section;
}

function createGroupHeader(group, count, collapsed) {
    const header = document.createElement("div");
    header.className = "group-header";

    const toggle = createButton("group-toggle icon-btn icon-btn-sm clickable", collapsed ? `${group.name} aufklappen` : `${group.name} zuklappen`, { toggleGroup: group.id });
    toggle.setAttribute("aria-expanded", String(!collapsed));
    toggle.innerHTML = appIcons.chevron;

    const filter = createButton("sub-filter group-filter clickable", null, { filter: `group:${group.id}` });
    const icon = document.createElement("span");
    icon.className = "group-icon";
    icon.innerHTML = appIcons.folder;
    const name = document.createElement("span");
    name.className = "sub-name";
    name.textContent = group.name;
    const countLabel = document.createElement("span");
    countLabel.className = "sub-count";
    countLabel.textContent = count;
    filter.append(icon, name, countLabel);

    const rename = createButton("group-action clickable", "Gruppe umbenennen", { renameGroup: group.id });
    rename.innerHTML = appIcons.edit;
    const remove = createButton("group-action clickable", "Gruppe löschen", { deleteGroup: group.id });
    remove.innerHTML = appIcons.delete;

    header.append(toggle, filter, rename, remove);
    return header;
}

function renderChips() {
    if (!chipBar) return;
    const chips = [
        ["all", "Alle"],
        ["watch-later", "Autoplay"],
        ["starred", "Favoriten"],
        ["explore", "Entdecken"],
        ["ccc", "CCC"],
        ...channelGroups.map(group => [`group:${group.id}`, group.name, true]),
        ...[...subscriptions].sort(byName).map(channel => [`channel:${channel.id}`, channel.name]),
    ];
    chipBar.replaceChildren(...chips.map(([filter, label, isGroup]) => {
        const chip = createButton("chip clickable", null, { filter });
        if (isGroup) chip.innerHTML = appIcons.folder;
        chip.append(label);
        return chip;
    }));
}

// Channels are sorted by name inside each group; channels without a group come last
function renderNav() {
    if (!channelNav) return;
    const channelByID = new Map(subscriptions.map(channel => [channel.id, channel]));
    const grouped = new Set();

    const sections = channelGroups.map(group => {
        const channels = group.channels.map(id => channelByID.get(id)).filter(Boolean).sort(byName);
        channels.forEach(channel => grouped.add(channel.id));
        const collapsed = collapsedGroups.has(group.id);
        const section = createNavSection(group.id, createGroupHeader(group, channels.length, collapsed), channels);
        section.classList.toggle("is-collapsed", collapsed);
        return section;
    });

    const ungrouped = subscriptions.filter(channel => !grouped.has(channel.id)).sort(byName);
    let label = null;
    if (channelGroups.length) {
        label = document.createElement("div");
        label.className = "nav-group-label";
        label.textContent = "Ohne Gruppe";
    }
    if (ungrouped.length || channelGroups.length) sections.push(createNavSection("", label, ungrouped));

    channelNav.replaceChildren(...sections);
    renderChips();
    syncFilterButtons();
}

const saveGroups = createSaver("save_groups", "groups", () => channelGroups);

function moveChannelToGroup(channelID, groupID) {
    channelGroups.forEach(group => {
        group.channels = group.channels.filter(id => id !== channelID);
    });
    channelGroups.find(group => group.id === groupID)?.channels.push(channelID);
    saveGroups();
    renderNav();
    applyFilter();
}

function setGroupCollapsed(groupID, collapsed) {
    if (collapsed) collapsedGroups.add(groupID);
    else collapsedGroups.delete(groupID);
    try {
        localStorage.setItem('oabos_collapsed_groups', JSON.stringify([...collapsedGroups]));
    } catch (e) { }
    renderNav();
}

let editingGroupID = null;
const groupNameInput = document.getElementById("groupNameInput");

function openGroupModal(group = null) {
    editingGroupID = group?.id || null;
    $("#groupModalTitle").textContent = group ? "Gruppe umbenennen" : "Neue Gruppe";
    $("#groupSubmit").textContent = group ? "Speichern" : "Erstellen";
    groupNameInput.value = group?.name || "";
    openModal(groupModal);
    groupNameInput.focus();
    groupNameInput.select();
}

document.getElementById("groupForm")?.addEventListener("submit", event => {
    event.preventDefault();
    const name = groupNameInput.value.trim();
    if (!name) return;

    const group = channelGroups.find(group => group.id === editingGroupID);
    if (group) {
        group.name = name;
    } else {
        channelGroups.push({ id: `g${Date.now().toString(36)}${Math.random().toString(36).slice(2, 6)}`, name, channels: [] });
    }
    closeModal();
    saveGroups();
    renderNav();
    if (feedTitle && currentFilter.startsWith("group:")) feedTitle.textContent = filterTitle(currentFilter);
});

function deleteGroup(groupID) {
    const group = channelGroups.find(group => group.id === groupID);
    if (!group) return;
    confirmAction("Gruppe löschen?", `„${group.name}“ wird gelöscht. Die Kanäle bleiben abonniert.`, "Löschen", () => {
        channelGroups = channelGroups.filter(other => other.id !== groupID);
        saveGroups();
        renderNav();
        if (currentFilter === `group:${groupID}`) filterFeed("all");
    });
}

// Channels are dragged onto a group with the mouse, or after a long press on touch screens
let channelDrag = null;
let suppressNextClick = false;
const sidebarScroller = document.querySelector(".sidebar-scrollable");

function startChannelDrag(x, y) {
    clearTimeout(channelDrag.longPressTimer);
    channelDrag.active = true;

    const rect = channelDrag.item.getBoundingClientRect();
    channelDrag.offsetX = x - rect.left;
    channelDrag.offsetY = y - rect.top;
    const ghost = channelDrag.item.cloneNode(true);
    ghost.classList.add("drag-ghost");
    ghost.style.width = `${rect.width}px`;
    document.body.appendChild(ghost);
    channelDrag.ghost = ghost;

    channelDrag.item.classList.add("is-dragging");
    document.documentElement.classList.add("is-dragging-channel");
    if (channelDrag.touch) navigator.vibrate?.(10);
    moveChannelDrag(x, y);
}

function moveChannelDrag(x, y) {
    channelDrag.ghost.style.transform = `translate(${x - channelDrag.offsetX}px, ${y - channelDrag.offsetY}px)`;

    const target = document.elementFromPoint(x, y)?.closest(".nav-group");
    if (target !== channelDrag.target) {
        channelDrag.target?.classList.remove("is-drop-target");
        target?.classList.add("is-drop-target");
        channelDrag.target = target;
    }

    // Scroll the channel list when dragging near its edges
    const bounds = sidebarScroller.getBoundingClientRect();
    if (y < bounds.top + 40) sidebarScroller.scrollTop -= 12;
    else if (y > bounds.bottom - 40) sidebarScroller.scrollTop += 12;
}

function cancelChannelDrag() {
    if (!channelDrag) return;
    clearTimeout(channelDrag.longPressTimer);
    channelDrag.ghost?.remove();
    channelDrag.item.classList.remove("is-dragging");
    channelDrag.target?.classList.remove("is-drop-target");
    document.documentElement.classList.remove("is-dragging-channel");
    channelDrag = null;
}

function finishChannelDrag() {
    const { active, target, channelID } = channelDrag;
    cancelChannelDrag();
    if (!active) return;

    // The release would otherwise click (and filter) the channel that was dragged
    suppressNextClick = true;
    setTimeout(() => { suppressNextClick = false; }, 50);
    if (target) moveChannelToGroup(channelID, target.dataset.dropGroup);
}

channelNav?.addEventListener("pointerdown", event => {
    const item = event.target.closest(".channel-item");
    if (!item || event.button !== 0 || event.target.closest(".trash-icon")) return;

    channelDrag = {
        item,
        channelID: item.dataset.channelId,
        pointerId: event.pointerId,
        startX: event.clientX,
        startY: event.clientY,
        touch: event.pointerType !== "mouse",
        active: false,
    };
    if (channelDrag.touch) {
        const { clientX, clientY } = event;
        channelDrag.longPressTimer = setTimeout(() => startChannelDrag(clientX, clientY), 400);
    }
});

window.addEventListener("pointermove", event => {
    if (!channelDrag || event.pointerId !== channelDrag.pointerId) return;
    if (channelDrag.active) {
        moveChannelDrag(event.clientX, event.clientY);
        return;
    }
    const distance = Math.hypot(event.clientX - channelDrag.startX, event.clientY - channelDrag.startY);
    if (channelDrag.touch && distance > 10) cancelChannelDrag(); // the finger is scrolling
    else if (!channelDrag.touch && distance > 6) startChannelDrag(event.clientX, event.clientY);
});

window.addEventListener("pointerup", event => {
    if (channelDrag && event.pointerId === channelDrag.pointerId) finishChannelDrag();
});
window.addEventListener("pointercancel", cancelChannelDrag);

// Keeps the sheet from scrolling while a channel is dragged by touch
document.addEventListener("touchmove", event => {
    if (channelDrag?.active) event.preventDefault();
}, { passive: false });

channelNav?.addEventListener("contextmenu", event => {
    if (channelDrag) event.preventDefault();
});

document.addEventListener("click", event => {
    if (!suppressNextClick) return;
    suppressNextClick = false;
    event.preventDefault();
    event.stopPropagation();
}, true);

document.addEventListener('click', event => {
    const filterButton = event.target.closest('[data-filter]');
    if (filterButton) filterFeed(filterButton.dataset.filter);

    const removeButton = event.target.closest('[data-remove-channel]');
    if (removeButton) removeFromFeed(removeButton.dataset.removeChannel, removeButton.dataset.channelName);

    const toggleButton = event.target.closest('[data-toggle-group]');
    if (toggleButton) setGroupCollapsed(toggleButton.dataset.toggleGroup, !collapsedGroups.has(toggleButton.dataset.toggleGroup));

    const renameButton = event.target.closest('[data-rename-group]');
    if (renameButton) openGroupModal(channelGroups.find(group => group.id === renameButton.dataset.renameGroup));

    const deleteButton = event.target.closest('[data-delete-group]');
    if (deleteButton) deleteGroup(deleteButton.dataset.deleteGroup);

    const profileButton = event.target.closest('[data-explore-profile]');
    if (profileButton) openExploreProfile(Number(profileButton.dataset.exploreProfile));

    const channelButton = event.target.closest('[data-explore-channel]');
    if (channelButton) openExploreChannel(channelButton.dataset.exploreChannel);

    const subscribeButton = event.target.closest('[data-subscribe]');
    if (subscribeButton) subscribeFromExplore(subscribeButton);

    if (event.target.closest('[data-action="add-channel"]')) addToFeed();
    if (event.target.closest('[data-action="open-settings"]')) openSettings();
    if (event.target.closest('[data-action="add-group"]')) openGroupModal();
    if (event.target.closest('[data-action="close-modal"]')) closeModal();
});

// Explore: other accounts' public subscriptions, loaded each time the view opens
const exploreView = document.getElementById("exploreView");
const feedViews = document.getElementById("feedViews");
const exploreFeedGrid = document.getElementById("exploreFeedGrid");
const exploreMore = document.getElementById("exploreMore");
let exploreDirectory = false;
let exploreCursor = null;
let exploreTotal = 0;
let exploreRequest = 0;
let exploreProfiles = [];
let exploreSelected = null; // index of the open profile
let exploreChannel = null; // channel of that profile whose videos are shown
let exploreLoading = false;
let exploreVideosLoading = false;
// View of a history entry to open once the profiles are loaded
let exploreRestore = null;
const exploreVideos = document.getElementById("exploreVideos");

function countText(count, one, many) {
    return count === 1 ? `1 ${one}` : `${count} ${many}`;
}

function createProfileCard(profile, index, subscribed) {
    const item = document.createElement("li");
    const card = createButton("profile-card clickable", null, { exploreProfile: index });

    const head = document.createElement("span");
    head.className = "profile-head";
    const text = document.createElement("span");
    text.className = "profile-text";
    const name = document.createElement("span");
    name.className = "profile-name";
    name.textContent = profile.name;
    const meta = document.createElement("span");
    meta.className = "profile-meta";
    const shared = profile.channels.filter(channel => subscribed.has(channel.youtube_id)).length;
    meta.textContent = countText(profile.channels.length, "Kanal", "Kanäle") + (shared ? ` · ${shared} gemeinsam` : "");
    text.append(name, meta);
    head.append(createChannelAvatar(profile), text);
    card.append(head);

    if (profile.channels.length) {
        const preview = document.createElement("span");
        preview.className = "profile-preview";
        preview.append(...profile.channels.slice(0, 8).map(createChannelAvatar));
        card.append(preview);
    }

    item.append(card);
    return item;
}

function createSubscribeButton(channel, subscribed) {
    const isSubscribed = subscribed.has(channel.youtube_id);
    const button = createButton("subscribe-btn clickable", isSubscribed ? "Abonniert" : `${channel.name} abonnieren`, { subscribe: channel.youtube_id });
    button.disabled = isSubscribed;
    button.innerHTML = isSubscribed ? appIcons.check : appIcons.add;
    return button;
}

function createExploreChannel(channel, subscribed) {
    const item = document.createElement("li");
    item.className = "explore-channel";

    const open = createButton("explore-channel-open clickable", null, { exploreChannel: channel.youtube_id });
    const name = document.createElement("span");
    name.className = "explore-channel-name";
    name.textContent = channel.name;
    open.append(createChannelAvatar(channel), name);

    item.append(open, createSubscribeButton(channel, subscribed));
    return item;
}

function createExploreGroup(name, channels, subscribed, isGroup) {
    const section = document.createElement("section");
    section.className = "explore-group";

    if (name) {
        const title = document.createElement("h3");
        title.className = "explore-group-title";
        if (isGroup) {
            const icon = document.createElement("span");
            icon.className = "group-icon";
            icon.innerHTML = appIcons.folder;
            title.append(icon);
        }
        const count = document.createElement("span");
        count.className = "sub-count";
        count.textContent = channels.length;
        title.append(name, count);
        section.append(title);
    }

    const list = document.createElement("ul");
    list.className = "explore-grid explore-channels";
    list.append(...[...channels].sort(byName).map(channel => createExploreChannel(channel, subscribed)));
    section.append(list);
    return section;
}

// The profile's channels in its own groups, like its sidebar; channels without a group come last
function createExploreGroups(profile, subscribed) {
    const channelByID = new Map(profile.channels.map(channel => [channel.youtube_id, channel]));
    const grouped = new Set();
    const groups = (profile.groups || []).map(group => {
        const channels = group.channels.map(id => channelByID.get(id)).filter(channel => channel && !grouped.has(channel.youtube_id));
        channels.forEach(channel => grouped.add(channel.youtube_id));
        return [group.name, channels];
    }).filter(([, channels]) => channels.length);

    const sections = groups.map(([name, channels]) => createExploreGroup(name, channels, subscribed, true));
    const ungrouped = profile.channels.filter(channel => !grouped.has(channel.youtube_id));
    if (ungrouped.length) sections.push(createExploreGroup(groups.length ? "Ohne Gruppe" : null, ungrouped, subscribed, false));
    return sections;
}

function updateExploreVideoCount() {
    let videoCount = 0;
    const grid = exploreChannel ? exploreVideos : exploreFeedGrid;
    let hidden = 0;
    for (const item of grid.querySelectorAll(".feed-item")) {
        item.hidden = watchedVideos.has(item.querySelector(".video-card").dataset.videoId);
        if (item.hidden) hidden++;
        else videoCount++;
    }
    if (!exploreDirectory && !exploreChannel) {
        $("#exploreFeedEmpty").hidden = exploreLoading || videoCount > 0 || !!exploreCursor;
        if (currentFilter === "explore" && feedCount) {
            const count = exploreCursor ? Math.max(videoCount, exploreTotal - hidden) : videoCount;
            feedCount.textContent = exploreLoading ? "" : countText(count, "Video", "Videos");
        }
    } else if (exploreChannel) {
        $("#exploreChannelMeta").textContent = exploreVideosLoading ? "" : countText(videoCount, "Video", "Videos");
        $("#exploreVideosLoading").hidden = !exploreVideosLoading;
        $("#exploreVideosEmpty").hidden = exploreVideosLoading || videoCount > 0;
        if (currentFilter === "explore" && feedCount) {
            feedCount.textContent = exploreVideosLoading ? "" : countText(videoCount, "Video", "Videos");
        }
    }
}

function renderExplore() {
    if (!exploreView) return;
    const subscribed = new Set(subscriptions.map(channel => channel.youtube_id));
    const profile = exploreProfiles[exploreSelected] || null;
    const channel = exploreChannel;

    $("#exploreFeedButton").setAttribute("aria-pressed", String(!exploreDirectory));
    $("#exploreProfilesButton").setAttribute("aria-pressed", String(exploreDirectory));
    $("#exploreFeed").hidden = exploreLoading || exploreDirectory || !!channel;
    $("#exploreLoading").hidden = !exploreLoading;
    $("#exploreEmpty").hidden = !exploreDirectory || exploreLoading || exploreProfiles.length > 0;
    $("#exploreProfiles").hidden = !exploreDirectory || exploreLoading || !!profile;
    $("#exploreProfile").hidden = exploreLoading || !profile || !!channel;
    $("#exploreChannel").hidden = exploreLoading || !channel;
    $("#exploreProfiles").replaceChildren(...exploreProfiles.map((other, index) => createProfileCard(other, index, subscribed)));

    if (profile) {
        const avatar = createChannelAvatar(profile);
        avatar.id = "exploreProfileAvatar";
        $("#exploreProfileAvatar").replaceWith(avatar);
        $("#exploreProfileName").textContent = profile.name;
        const shared = profile.channels.filter(channel => subscribed.has(channel.youtube_id)).length;
        $("#exploreProfileMeta").textContent = countText(profile.channels.length, "Kanal", "Kanäle") + (shared ? ` · ${shared} davon hast du auch` : "");
        $("#exploreChannels").replaceChildren(...createExploreGroups(profile, subscribed));
    }

    if (channel) {
        const avatar = createChannelAvatar(channel);
        avatar.id = "exploreChannelAvatar";
        $("#exploreChannelAvatar").replaceWith(avatar);
        const subscribe = createSubscribeButton(channel, subscribed);
        subscribe.id = "exploreChannelSubscribe";
        $("#exploreChannelSubscribe").replaceWith(subscribe);
        $("#exploreChannelBackLabel").textContent = profile?.name ?? "Entdecken";
        $("#exploreChannelName").textContent = channel.name;
    }

    if (currentFilter === "explore") {
        if (feedTitle) feedTitle.textContent = channel ? channel.name : profile ? profile.name : "Entdecken";
        if (feedCount && !channel) feedCount.textContent = exploreLoading ? ""
            : profile ? countText(profile.channels.length, "Kanal", "Kanäle")
            : countText(exploreProfiles.length, "Profil", "Profile");
    }
    if (channel || !exploreDirectory) updateExploreVideoCount();
}

async function loadExplore(more = false) {
    if (!exploreView || (more && (!exploreCursor || exploreMore.hidden))) return;
    const request = ++exploreRequest;
    const fields = { feed: "1" };
    if (more) {
        fields.before_date = exploreCursor.date;
        fields.before_id = exploreCursor.id;
    } else {
        exploreDirectory = !!exploreRestore?.directory;
        exploreSelected = null;
        exploreChannel = null;
        exploreLoading = true;
        exploreCursor = null;
        delete exploreMore.dataset.retry;
        exploreProfiles = [];
        exploreFeedGrid.replaceChildren();
        renderExplore();
    }
    exploreMore.hidden = true;
    try {
        const response = await postApi("explore", fields);
        const data = await response.json();
        if (request !== exploreRequest) return;
        if (!response.ok || data.error || typeof data.html !== "string") throw new Error(data.error);
        if (!more) exploreProfiles = data.profiles || [];
        exploreCursor = data.cursor;
        if (!more) exploreTotal = data.total;
        exploreFeedGrid.insertAdjacentHTML("beforeend", data.html);
        renderWatchProgress();
        syncWatchedButtons();
        syncWatchLater();
        syncStarred();
        observeDurations();
    } catch (e) {
        if (request !== exploreRequest) return;
        console.error("Error loading explore", e);
        showFeedStatus("Entdecken konnte nicht geladen werden", false, 4000);
        // Keep a manual retry available without automatically retrying a failed request.
        if (more) exploreMore.dataset.retry = "true";
    }
    exploreMore.hidden = !exploreCursor;
    exploreLoading = false;
    renderExplore();
    if (currentFilter === "explore" && !more) showExploreView();
}

if (exploreMore) {
    exploreMore.querySelector("button").addEventListener("click", () => {
        delete exploreMore.dataset.retry;
        loadExplore(true);
    });
    if ("IntersectionObserver" in window) {
        new IntersectionObserver(entries => {
            if (!exploreMore.dataset.retry && entries.some(entry => entry.isIntersecting)) loadExplore(true);
        }, { rootMargin: "0px 0px 100% 0px" }).observe(exploreMore);
    }
}

function switchExploreMode(directory) {
    exploreRestore = null;
    exploreDirectory = directory;
    openExploreProfile(null);
}

$("#exploreFeedButton")?.addEventListener("click", () => switchExploreMode(false));
$("#exploreProfilesButton")?.addEventListener("click", () => switchExploreMode(true));

// Opens the profile and channel of a history entry; profiles are found by name, the list can change
function showExploreView() {
    const view = exploreRestore;
    exploreRestore = null;
    if (!view) return;
    exploreDirectory = !!view.directory || !!view.profile;
    const index = exploreProfiles.findIndex(profile => profile.name === view.profile);
    openExploreProfile(index === -1 ? null : index, false);
    if (view.channel && (index !== -1 || !exploreDirectory)) openExploreChannel(view.channel, false);
}

function openExploreProfile(index, record = true) {
    exploreSelected = index;
    exploreChannel = null;
    renderExplore();
    window.scrollTo({ top: 0 });
    if (record) pushView();
}

// Shows the channel's recent videos as cards, so they play like the ones in the feed
async function openExploreChannel(youtubeID, record = true) {
    const profiles = exploreDirectory ? [exploreProfiles[exploreSelected]] : exploreProfiles;
    const channel = profiles.find(profile => profile?.channels.some(other => other.youtube_id === youtubeID))
        ?.channels.find(other => other.youtube_id === youtubeID);
    if (!channel) return;
    exploreChannel = channel;
    exploreVideosLoading = true;
    exploreVideos.dataset.title = channel.name;
    exploreVideos.replaceChildren();
    renderExplore();
    window.scrollTo({ top: 0 });
    if (record) pushView();

    try {
        const data = await (await postApi("channel_videos", { youtube_id: youtubeID, name: channel.name })).json();
        if (exploreChannel !== channel) return;
        if (data.error) throw new Error(data.error);
        exploreVideos.innerHTML = data.html;
        if (data.failed) showFeedStatus("Der Kanal ist gerade nicht erreichbar", false, 4000);
        renderWatchProgress();
        syncWatchLater();
        syncStarred();
        observeDurations();
    } catch (e) {
        console.error("Error loading channel videos", e);
        if (exploreChannel !== channel) return;
        showFeedStatus("Videos konnten nicht geladen werden", false, 4000);
    }
    exploreVideosLoading = false;
    renderExplore();
}

// The back buttons step back in the history when the entry below is where they lead,
// otherwise back would return to the view they just left
function exploreBackTo(index) {
    const target = { filter: "explore", directory: exploreDirectory, profile: exploreProfiles[index]?.name ?? null, channel: null };
    if (sameView(history.state?.oabosParent, target)) history.back();
    else openExploreProfile(index);
}

document.getElementById("exploreBack")?.addEventListener("click", () => exploreBackTo(null));
document.getElementById("exploreChannelBack")?.addEventListener("click", () => exploreBackTo(exploreSelected));

async function subscribeFromExplore(button) {
    button.disabled = true;
    try {
        const data = await (await postApi("add", { url: button.dataset.subscribe })).json();
        if (data.error || !data.subscription) throw new Error(data.error);
        subscriptions.push(data.subscription);
        exploreRestore = currentView();
        loadExplore();
        renderNav();
        showFeedStatus(`„${data.subscription.name}“ abonniert`, false, 2500);
        loadChannelFeeds([data.subscription.id]);
    } catch (e) {
        console.error("Error subscribing", e);
        showFeedStatus(e.message || "Kanal konnte nicht abonniert werden", false, 4000);
    }
    renderExplore();
}

// Settings: saved as soon as a switch changes
const publicSubscriptionsToggle = document.getElementById("publicSubscriptionsToggle");

function openSettings() {
    if (!settingsModal) return;
    settingsModal.querySelectorAll(".modal-error-message, .settings-success").forEach(message => { message.hidden = true; });
    openModal(settingsModal);
}

publicSubscriptionsToggle?.addEventListener("change", async () => {
    const enabled = publicSubscriptionsToggle.checked;
    $("#settingsError").hidden = true;
    try {
        const res = await postApi("save_settings", { public_subscriptions: enabled ? "1" : "0" });
        if (!res.ok) throw new Error(res.statusText);
    } catch (e) {
        console.error("Error saving settings", e);
        publicSubscriptionsToggle.checked = !enabled;
        $("#settingsError").hidden = false;
    }
});

// Password change; the server signs out the account's other sessions
const passwordForm = document.getElementById("passwordForm");

passwordForm?.addEventListener("submit", async (e) => {
    e.preventDefault();
    const error = $("#passwordError");
    const button = passwordForm.querySelector('[type="submit"]');
    error.hidden = true;
    $("#passwordSuccess").hidden = true;
    button.disabled = true;
    try {
        const { current_password, password, confirm_password } = passwordForm.elements;
        const data = await (await postApi("change_password", {
            current_password: current_password.value,
            password: password.value,
            confirm_password: confirm_password.value,
        })).json();
        if (data.error) {
            error.textContent = data.error;
            error.hidden = false;
            const field = data.field && passwordForm.elements[data.field];
            field?.focus();
            field?.select();
        } else {
            passwordForm.reset();
            $("#passwordSuccess").hidden = false;
        }
    } catch (e) {
        console.error("Error changing password", e);
        error.textContent = "Keine Verbindung. Bitte versuche es erneut.";
        error.hidden = false;
    }
    button.disabled = false;
});

// Passkeys of the account, listed in the settings
let passkeys = window.passkeys || [];
const passkeyList = document.getElementById("passkeyList");
const addPasskeyButton = document.getElementById("addPasskey");
const passkeyError = document.getElementById("passkeyError");

function showPasskeyError(message) {
    passkeyError.textContent = message;
    passkeyError.hidden = !message;
}

function formatDay(seconds) {
    return new Date(seconds * 1000).toLocaleDateString("de-DE");
}

function renderPasskeys() {
    if (!passkeyList) return;
    passkeyList.replaceChildren(...passkeys.map(passkey => {
        const item = document.createElement("li");
        item.className = "passkey-item";

        const icon = document.createElement("span");
        icon.className = "passkey-icon";
        icon.innerHTML = appIcons.passkey;

        const text = document.createElement("span");
        text.className = "passkey-text";
        const name = document.createElement("span");
        name.className = "passkey-name";
        name.textContent = passkey.name;
        const meta = document.createElement("span");
        meta.className = "settings-hint";
        meta.textContent = `Hinzugefügt am ${formatDay(passkey.created_at)}` + (passkey.last_used ? ` · Zuletzt verwendet am ${formatDay(passkey.last_used)}` : "");
        text.append(name, meta);

        const remove = createButton("icon-btn icon-btn-sm clickable", `${passkey.name} entfernen`, { deletePasskey: passkey.id });
        remove.innerHTML = appIcons.delete;

        item.append(icon, text, remove);
        return item;
    }));
    passkeyList.hidden = passkeys.length === 0;
}

// Names the passkey after the device it was created on
function passkeyDeviceName() {
    const ua = navigator.userAgent;
    const device = [["iPhone", /iPhone/], ["iPad", /iPad/], ["Android", /Android/], ["Mac", /Macintosh/], ["Windows", /Windows/], ["Linux", /Linux/]]
        .find(([, pattern]) => pattern.test(ua));
    return device ? `Passkey (${device[0]})` : "Passkey";
}

async function addPasskey() {
    showPasskeyError("");
    addPasskeyButton.disabled = true;
    try {
        const options = await (await postApi("passkey_options", {})).json();
        const credential = await navigator.credentials.create({
            publicKey: {
                ...options,
                challenge: base64urlToBuffer(options.challenge),
                user: { ...options.user, id: base64urlToBuffer(options.user.id) },
                excludeCredentials: options.excludeCredentials.map(item => ({ ...item, id: base64urlToBuffer(item.id) })),
            }
        });
        const response = credential.response;
        const publicKey = response.getPublicKey?.();
        if (!publicKey) throw new Error("Dein Browser kann hier keinen Passkey speichern.");

        const data = await (await postApi("add_passkey", {
            credential: JSON.stringify({
                id: bufferToBase64url(credential.rawId),
                clientDataJSON: bufferToBase64url(response.clientDataJSON),
                authenticatorData: bufferToBase64url(response.getAuthenticatorData()),
                publicKey: bufferToBase64url(publicKey),
                publicKeyAlgorithm: response.getPublicKeyAlgorithm(),
                name: passkeyDeviceName(),
            })
        })).json();
        if (data.error) throw new Error(data.error);
        passkeys = data.passkeys;
        renderPasskeys();
    } catch (e) {
        if (e.name === "InvalidStateError") {
            showPasskeyError("Auf diesem Gerät ist bereits ein Passkey für dein Konto gespeichert.");
        } else if (!isPasskeyCancel(e)) {
            console.error("Error adding passkey", e);
            showPasskeyError(e.message || "Passkey konnte nicht gespeichert werden.");
        }
    }
    addPasskeyButton.disabled = false;
}

if (addPasskeyButton) {
    if (window.PublicKeyCredential) addPasskeyButton.addEventListener("click", addPasskey);
    else addPasskeyButton.hidden = true;
}

passkeyList?.addEventListener("click", async (e) => {
    const button = e.target.closest("[data-delete-passkey]");
    if (!button) return;
    showPasskeyError("");
    button.disabled = true;
    try {
        const data = await (await postApi("delete_passkey", { id: button.dataset.deletePasskey })).json();
        passkeys = data.passkeys;
        renderPasskeys();
    } catch (e) {
        console.error("Error deleting passkey", e);
        showPasskeyError("Passkey konnte nicht entfernt werden.");
        button.disabled = false;
    }
});

renderPasskeys();

// Admins: link for a new password, for any account
const resetLinkForm = document.getElementById("resetLinkForm");
const resetLinkOutput = document.getElementById("resetLinkOutput");

resetLinkForm?.addEventListener("submit", async (e) => {
    e.preventDefault();
    const error = $("#resetLinkError");
    error.hidden = true;
    $("#resetLinkResult").hidden = true;
    try {
        const data = await (await postApi("create_reset_link", { user_id: resetLinkForm.elements.user_id.value })).json();
        if (!data.token) throw new Error(data.error);
        resetLinkOutput.value = new URL(`index.php?reset=${data.token}`, location.href).href;
        $("#copyResetLabel").textContent = "Kopieren";
        $("#resetLinkResult").hidden = false;
        resetLinkOutput.select();
    } catch (e) {
        console.error("Error creating reset link", e);
        error.textContent = e.message || "Link konnte nicht erstellt werden.";
        error.hidden = false;
    }
});

document.getElementById("copyResetLink")?.addEventListener("click", async () => {
    try {
        await navigator.clipboard.writeText(resetLinkOutput.value);
        $("#copyResetLabel").textContent = "Kopiert";
    } catch (e) {
        resetLinkOutput.select();
    }
});

// Feed loading: the page shows the cached feed right away, then stale channels are
// downloaded in parallel and their new videos are merged into the grid.
const refreshButton = document.getElementById("refreshButton");
const feedStatus = document.getElementById("feedStatus");
const feedProgress = document.getElementById("feedProgress");

function showFeedStatus(text, loading, duration = 0) {
    if (!feedStatus) return;
    clearTimeout(feedStatusTimer);
    document.getElementById("feedStatusText").textContent = text;
    document.getElementById("feedStatusSpinner").hidden = !loading;
    feedStatus.hidden = false;
    if (duration) {
        feedStatusTimer = setTimeout(() => { feedStatus.hidden = true; }, duration);
    }
}

function setFeedProgress(done, total) {
    if (feedProgress) feedProgress.hidden = false;
    const bar = document.getElementById("feedProgressBar");
    if (bar) bar.style.width = `${(done / total) * 100}%`;
    showFeedStatus(`Feeds werden aktualisiert · ${done}/${total}`, true);
}

// Inserts videos at their date position; videos already shown are never removed.
// New ones from a refresh are highlighted, older pages from scrolling are not.
function mergeChannelVideos(videos, markNew = true) {
    if (videos.length) {
        feedGrid.querySelectorAll(".feed-skeleton").forEach(skeleton => skeleton.remove());
    }

    const existing = new Set([...feedGrid.querySelectorAll(".video-card")].map(card => card.dataset.videoId));
    const template = document.createElement("template");
    let added = 0;
    for (const video of videos) {
        if (watchedVideos.has(video.id)) continue;
        template.innerHTML = video.html.trim();
        const item = template.content.firstElementChild;
        // Cards already shown only take the new view count
        if (existing.has(video.id)) {
            const current = findCard(video.id, feedGrid).closest(".feed-item");
            current.querySelector(".video-meta").replaceWith(item.querySelector(".video-meta"));
            if (item.dataset.views) current.dataset.views = item.dataset.views;
            if (item.dataset.duration && !current.dataset.duration) setCardDuration(current, Number(item.dataset.duration));
            continue;
        }
        if (markNew) item.classList.add("is-new");
        const next = [...feedGrid.querySelectorAll(".feed-item")].find(other => Number(other.dataset.date) < video.date);
        feedGrid.insertBefore(item, next || null);
        added++;
    }
    return added;
}

// Video lengths: the RSS feeds have none, so the server reads them from YouTube once and keeps them.
// Cards without one ask for it when they come near the screen, a few videos per request.
const durationQueue = [];
const durationRequested = new Set();
let durationWorkers = 0;

function formatDuration(seconds) {
    const hours = Math.floor(seconds / 3600);
    const minutes = Math.floor((seconds % 3600) / 60);
    const rest = String(seconds % 60).padStart(2, "0");
    return hours ? `${hours}:${String(minutes).padStart(2, "0")}:${rest}` : `${minutes}:${rest}`;
}

function setCardDuration(item, seconds) {
    item.dataset.duration = seconds;
    const wrapper = item.querySelector(".thumbnail-wrapper");
    let badge = wrapper?.querySelector(".video-duration");
    if (wrapper && !badge) {
        badge = document.createElement("span");
        badge.className = "video-duration";
        wrapper.appendChild(badge);
    }
    if (badge) badge.textContent = formatDuration(seconds);
}

async function durationWorker() {
    durationWorkers++;
    while (durationQueue.length) {
        const ids = durationQueue.splice(0, 4);
        try {
            const data = await (await postApi("video_durations", { ids: ids.join(",") })).json();
            for (const [id, seconds] of Object.entries(data.durations || {})) {
                if (!seconds) continue;
                document.querySelectorAll(".video-card[data-video-id]").forEach(card => {
                    if (card.dataset.videoId === id) setCardDuration(card.closest(".feed-item"), seconds);
                });
            }
        } catch (e) {
            console.error("Error loading video durations", e);
        }
    }
    durationWorkers--;
}

function requestDuration(videoID) {
    if (durationRequested.has(videoID)) return;
    durationRequested.add(videoID);
    durationQueue.push(videoID);
    if (durationWorkers < 3) durationWorker();
}

const durationObserver = "IntersectionObserver" in window ? new IntersectionObserver(entries => {
    entries.forEach(entry => {
        if (!entry.isIntersecting) return;
        durationObserver.unobserve(entry.target);
        if (!entry.target.dataset.duration) requestDuration(entry.target.querySelector(".video-card").dataset.videoId);
    });
}, { rootMargin: "400px 0px" }) : null;

function observeDurations() {
    if (!durationObserver) return;
    document.querySelectorAll(".feed-item:not([data-duration]):not([data-talk])").forEach(item => {
        const card = item.querySelector(".video-card[data-video-id]");
        if (card && !durationRequested.has(card.dataset.videoId)) durationObserver.observe(item);
    });
}

async function loadChannelFeeds(channelIDs, force = false) {
    if (feedLoading || !feedGrid || channelIDs.length === 0) return;
    feedLoading = true;
    refreshButton?.classList.add("is-loading");
    refreshButton?.setAttribute("aria-busy", "true");

    const hadVideos = !!feedGrid.querySelector(".feed-item");
    const queue = [...channelIDs];
    const total = channelIDs.length;
    let done = 0;
    let failed = 0;
    let added = 0;
    setFeedProgress(done, total);

    // A few requests at a time, so many subscriptions do not flood the server
    const worker = async () => {
        while (queue.length) {
            const channelID = queue.shift();
            const fields = { id: channelID };
            if (force) fields.force = "1";

            try {
                const res = await postApi("channel_feed", fields);
                const data = await res.json();
                if (data.error || data.failed) failed++;
                if (typeof data.count === "number") channelCounts[channelID] = data.count;
                // A channel subscribed after the page was built has only its newest videos here
                if (data.videos && !channelCursors.has(channelID)) {
                    const last = data.videos[data.videos.length - 1];
                    channelCursors.set(channelID, data.count > data.videos.length ? { date: last.date, id: last.id } : null);
                }
                if (data.videos) {
                    const channelAdded = mergeChannelVideos(data.videos);
                    if (channelAdded) {
                        added += channelAdded;
                        renderWatchProgress();
                        syncWatchLater();
                        syncStarred();
                    }
                    observeDurations();
                }
            } catch (e) {
                console.error("Error loading channel feed", e);
                failed++;
            }
            setFeedProgress(++done, total);
        }
    };
    await Promise.all(Array.from({ length: Math.min(4, total) }, worker));

    feedLoading = false;
    refreshButton?.classList.remove("is-loading");
    refreshButton?.removeAttribute("aria-busy");
    feedGrid.querySelectorAll(".feed-skeleton").forEach(skeleton => skeleton.remove());
    applyFilter();
    setTimeout(() => {
        if (!feedLoading && feedProgress) feedProgress.hidden = true;
    }, 400);

    if (failed) {
        showFeedStatus(failed === 1 ? "1 Kanal ist nicht erreichbar" : `${failed} Kanäle sind nicht erreichbar`, false, 4000);
    } else if (added && (hadVideos || force)) {
        showFeedStatus(added === 1 ? "1 neues Video" : `${added} neue Videos`, false, 3000);
    } else if (force) {
        showFeedStatus("Dein Feed ist aktuell", false, 2500);
    } else if (feedStatus) {
        feedStatus.hidden = true;
    }
}

refreshButton?.addEventListener("click", () => {
    // The open profile or channel stays open, it matches the history entry
    if (currentFilter === "explore") {
        exploreRestore = currentView();
        loadExplore();
    } else if (currentFilter === "ccc") refreshCcc();
    else loadChannelFeeds(subscriptions.map(channel => channel.id), true);
});

document.addEventListener("DOMContentLoaded", () => {
    if (window.serverUserId) {
        try {
            const localUserId = localStorage.getItem('yt_user_id');
            if (localUserId !== window.serverUserId) {
                localStorage.removeItem('yt_watch_progress');
                localStorage.setItem('yt_user_id', window.serverUserId);
            }
        } catch (e) {
            console.error("Error managing user ID in localStorage", e);
        }
    } else {
        localStorage.removeItem('yt_user_id');
        localStorage.removeItem('yt_watch_progress');
    }

    if (window.serverWatchProgress) {
        try {
            const localProgress = JSON.parse(localStorage.getItem('yt_watch_progress') || '{}');
            const serverProgress = window.serverWatchProgress;
            const merged = { ...localProgress };

            for (const id in serverProgress) {
                const serverItem = serverProgress[id];
                const localItem = localProgress[id];

                if (!localItem) {
                    merged[id] = serverItem;
                } else {
                    const localTime = localItem.timestamp || 0;
                    const serverTime = serverItem.timestamp || 0;
                    if (serverTime >= localTime) {
                        merged[id] = serverItem;
                    }
                }
            }
            localStorage.setItem('yt_watch_progress', JSON.stringify(merged));
        } catch (e) {
            console.error("Error setting server watch progress in localStorage", e);
        }
    }
    renderWatchProgress();
    loadChannelFeeds(window.staleChannelIds || []);
});

// Login / Register Form Toggling
const authContainer = document.getElementById('authContainer');
if (authContainer) {
    const authError = document.getElementById('authError');
    const authLoadingText = document.getElementById('authLoadingText');

    function showAuthError(message) {
        document.getElementById('authErrorText').textContent = message;
        authError.hidden = !message;
    }

    document.getElementById('switchToRegister')?.addEventListener('click', (e) => {
        e.preventDefault();
        authContainer.setAttribute('data-mode', 'register');
        showAuthError('');
    });
    document.getElementById('switchToLogin')?.addEventListener('click', (e) => {
        e.preventDefault();
        authContainer.setAttribute('data-mode', 'login');
        showAuthError('');
    });

    // Forms are sent in the background, so after an error everything typed stays in place
    async function submitAuthForm(form, loadingText) {
        authContainer.classList.add('auth-loading');
        if (authLoadingText) authLoadingText.textContent = loadingText;

        const formData = new FormData(form);
        formData.append('ajax', '1');
        try {
            const res = await fetch('index.php', { method: 'POST', body: formData });
            const data = await res.json();
            if (data.ok) {
                location.href = 'index.php';
                return;
            }
            showAuthError(data.error || 'Ein Fehler ist aufgetreten.');
            const field = data.field && form.elements[data.field];
            field?.focus();
            field?.select();
        } catch (e) {
            console.error('Error submitting form', e);
            showAuthError('Keine Verbindung. Bitte versuche es erneut.');
        }
        authContainer.classList.remove('auth-loading');
    }

    document.querySelector('.login-form')?.addEventListener('submit', (e) => {
        e.preventDefault();
        submitAuthForm(e.currentTarget, 'Anmeldung läuft...');
    });

    document.querySelector('.register-form')?.addEventListener('submit', (e) => {
        e.preventDefault();
        submitAuthForm(e.currentTarget, 'Konto wird erstellt...');
    });

    document.querySelector('.reset-form')?.addEventListener('submit', (e) => {
        e.preventDefault();
        submitAuthForm(e.currentTarget, 'Passwort wird gespeichert...');
    });

    async function postAuth(fields) {
        const formData = new FormData();
        formData.append('ajax', '1');
        for (const [key, value] of Object.entries(fields)) {
            formData.append(key, value);
        }
        return (await fetch('index.php', { method: 'POST', body: formData })).json();
    }

    // Without a username: the browser offers the passkeys it has for this site
    async function loginWithPasskey() {
        showAuthError('');
        try {
            const options = await postAuth({ auth_action: 'passkey_options' });
            const credential = await navigator.credentials.get({
                publicKey: { ...options, challenge: base64urlToBuffer(options.challenge) }
            });
            authContainer.classList.add('auth-loading');
            if (authLoadingText) authLoadingText.textContent = 'Anmeldung läuft...';

            const response = credential.response;
            const data = await postAuth({
                auth_action: 'passkey_login',
                credential: JSON.stringify({
                    id: bufferToBase64url(credential.rawId),
                    clientDataJSON: bufferToBase64url(response.clientDataJSON),
                    authenticatorData: bufferToBase64url(response.authenticatorData),
                    signature: bufferToBase64url(response.signature),
                    userHandle: response.userHandle ? bufferToBase64url(response.userHandle) : '',
                })
            });
            if (data.ok) {
                location.href = 'index.php';
                return;
            }
            showAuthError(data.error || 'Anmeldung mit Passkey fehlgeschlagen.');
        } catch (e) {
            if (!isPasskeyCancel(e)) {
                console.error('Error logging in with passkey', e);
                showAuthError('Anmeldung mit Passkey fehlgeschlagen.');
            }
        }
        authContainer.classList.remove('auth-loading');
    }

    const passkeyLoginButton = document.getElementById('passkeyLogin');
    if (passkeyLoginButton && window.PublicKeyCredential) {
        passkeyLoginButton.hidden = false;
        passkeyLoginButton.addEventListener('click', loginWithPasskey);
    }
}

// Add Channel Modal event listeners
const channelUrlInput = document.getElementById("channelUrlInput");
const addChannelForm = document.getElementById("addChannelForm");
const addChannelLoading = document.getElementById("addChannelLoading");
const addChannelError = document.getElementById("addChannelError");

function addToFeed() {
    if (!addChannelModal || isModalOpen()) return;
    openModal(addChannelModal);
    if (channelUrlInput) {
        channelUrlInput.value = "";
        channelUrlInput.focus();
    }
    if (addChannelError) addChannelError.style.display = "none";
    if (addChannelForm) addChannelForm.style.display = "block";
    if (addChannelLoading) addChannelLoading.style.display = "none";
}

document.getElementById("closeAddChannelModal")?.addEventListener("click", closeModal);
document.getElementById("cancelAddChannel")?.addEventListener("click", closeModal);

addChannelForm?.addEventListener("submit", (e) => {
    e.preventDefault();
    const url = channelUrlInput.value.trim();
    if (!url) return;

    addChannelForm.style.display = "none";
    addChannelLoading.style.display = "flex";
    addChannelError.style.display = "none";

    const formData = new FormData();
    formData.append('type', 'add');
    formData.append("url", url);

    fetch("/api/public.php", {
        method: "POST",
        body: formData
    })
        .then(res => res.json())
        .then(data => {
            if (data && data.error) {
                addChannelError.innerText = data.error;
                addChannelError.style.display = "block";
                addChannelForm.style.display = "block";
                addChannelLoading.style.display = "none";
            } else {
                location.reload();
            }
        })
        .catch(err => {
            console.error(err);
            addChannelError.innerText = "Ein Fehler ist aufgetreten.";
            addChannelError.style.display = "block";
            addChannelForm.style.display = "block";
            addChannelLoading.style.display = "none";
        });
});

// Mobile channel sheet
function setSidebarOpen(open) {
    sidebar?.classList.toggle("sidebar-open", open);
    document.getElementById("sidebarOverlay")?.classList.toggle("active", open);
    updateScrollLock();
}

function openSidebar() {
    if (isSidebarOpen()) return;
    setSidebarOpen(true);
    openOverlay(closeSidebar);
}

function closeSidebar() {
    setSidebarOpen(false);
    closeOverlay(closeSidebar);
}

document.getElementById("mobileSidebarToggle")?.addEventListener("click", openSidebar);
document.getElementById("sidebarOverlay")?.addEventListener("click", closeSidebar);

// The sidebar can be resized on desktop by dragging its edge; double click restores the default
const sidebarResizer = document.getElementById("sidebarResizer");
const SIDEBAR_MIN_WIDTH = 200;
const SIDEBAR_MAX_WIDTH = 480;
const SIDEBAR_DEFAULT_WIDTH = 272;

function setSidebarWidth(width, persist) {
    const clamped = Math.round(Math.min(SIDEBAR_MAX_WIDTH, Math.max(SIDEBAR_MIN_WIDTH, width)));
    document.documentElement.style.setProperty("--sidebar-width", `${clamped}px`);
    sidebarResizer?.setAttribute("aria-valuenow", clamped);
    if (persist) {
        try {
            localStorage.setItem('oabos_sidebar_width', clamped);
        } catch (e) { }
    }
}

if (sidebarResizer) {
    sidebarResizer.setAttribute("aria-valuemin", SIDEBAR_MIN_WIDTH);
    sidebarResizer.setAttribute("aria-valuemax", SIDEBAR_MAX_WIDTH);
    sidebarResizer.setAttribute("aria-valuenow", Math.round(sidebar.getBoundingClientRect().width));

    sidebarResizer.addEventListener("pointerdown", event => {
        event.preventDefault();
        sidebarResizer.setPointerCapture(event.pointerId);
        document.documentElement.classList.add("is-resizing-sidebar");
        const left = sidebar.getBoundingClientRect().left;
        const resize = moveEvent => setSidebarWidth(moveEvent.clientX - left, false);
        const finish = upEvent => {
            sidebarResizer.removeEventListener("pointermove", resize);
            document.documentElement.classList.remove("is-resizing-sidebar");
            setSidebarWidth(upEvent.clientX - left, true);
        };
        sidebarResizer.addEventListener("pointermove", resize);
        sidebarResizer.addEventListener("pointerup", finish, { once: true });
        sidebarResizer.addEventListener("pointercancel", finish, { once: true });
    });

    sidebarResizer.addEventListener("dblclick", () => setSidebarWidth(SIDEBAR_DEFAULT_WIDTH, true));
    sidebarResizer.addEventListener("keydown", event => {
        const step = event.key === "ArrowRight" ? 16 : event.key === "ArrowLeft" ? -16 : 0;
        if (!step) return;
        event.preventDefault();
        setSidebarWidth(sidebar.getBoundingClientRect().width + step, true);
    });
}

// Clear local data on logout/signout
document.querySelector(".logout-btn")?.addEventListener("click", () => {
    localStorage.removeItem('yt_watch_progress');
    localStorage.removeItem('yt_user_id');
});

// Keep bottom sheets above the on-screen keyboard
if (window.visualViewport) {
    const updateKeyboardInset = () => {
        const inset = Math.max(0, window.innerHeight - window.visualViewport.height - window.visualViewport.offsetTop);
        document.documentElement.style.setProperty("--keyboard-inset", `${inset}px`);
    };
    window.visualViewport.addEventListener("resize", updateKeyboardInset);
    window.visualViewport.addEventListener("scroll", updateKeyboardInset);
}

// Lets iOS Safari show :active press states on tap
document.addEventListener("touchstart", () => { }, { passive: true });

// Save and sync progress if the user closes/leaves the page
window.addEventListener("pagehide", () => {
    cleanupActivePlayer();
});

// Initial render
if (playerEl) {
    try {
        setCinemaMode(localStorage.getItem('oabos_cinema_mode') === '1');
    } catch (e) { }
    const pipButton = playerEl.querySelector('[data-player-action="pip"]');
    if (pipButton) pipButton.hidden = !("documentPictureInPicture" in window);
}
renderNav();
syncWatchedButtons();
syncWatchLater();
syncStarred();
observeDurations();

// A reload stays on the view of its history entry
if (window.serverUserId) {
    if (history.state?.oabosView) restoreView(history.state.oabosView);
    else history.replaceState({ ...history.state, oabosView: currentView() }, '');
}

// Service worker makes the app installable (PWA) and shows an offline page
if ("serviceWorker" in navigator) {
    window.addEventListener("load", () => {
        navigator.serviceWorker.register("/sw.js").catch(e => console.error("Service worker registration failed", e));
    });
}
