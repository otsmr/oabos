// CCC: conferences and talks from media.ccc.de. The browser loads them from its public API.
// Loaded before main.js; everything from there is only used once the page runs.
const CCC_API = "https://api.media.ccc.de/public";
const cccView = document.getElementById("cccView");
const cccTalks = document.getElementById("cccTalks");
let cccConferences = null;
let cccConference = null; // acronym of the open conference
let cccAllEvents = false;
let cccRequest = 0;
const cccEvents = new Map();

async function fetchCcc(path) {
    const response = await fetch(`${CCC_API}/${path}`);
    if (!response.ok) throw new Error(`media.ccc.de: HTTP ${response.status}`);
    return response.json();
}

function cccElement(tag, className, text) {
    const element = document.createElement(tag);
    element.className = className;
    if (text !== undefined) element.textContent = text;
    return element;
}

// Old congresses were published years later, so they are ordered by their number instead of the date
function sortCongresses(conferences) {
    const number = conference => Number(/(\d+)c3/i.exec(conference.acronym)?.[1] || 0);
    const side = conference => /^\d+c3$/i.test(conference.acronym) ? 0 : 1;
    return [...conferences].sort((a, b) => number(b) - number(a) || side(a) - side(b) || a.title.localeCompare(b.title, "de"));
}

// Leaves out the scheduling codes, years and language markers among the tags
function talkTags(tags, acronym) {
    const own = acronym.toLowerCase();
    return [...new Set(tags.filter((tag, index) => tag.trim() && tag !== "import" && !/^\d+$/.test(tag) &&
        tag.toLowerCase() !== own && !tag.toLowerCase().startsWith(`${own}-`) && !(index === 0 && /^[A-Z0-9]{6}$/.test(tag))))];
}

// The speaker's own language in full resolution; H.264 because every browser plays it
function pickRecording(recordings, language) {
    const languageRank = item => item.language === language ? 0 : (item.language || "").split("-").includes(language) ? 1 : 2;
    const rank = item => [
        item.mime_type.startsWith("video/") ? 0 : 1, (item.folder || "").includes("slides") ? 1 : 0,
        item.mime_type === "video/mp4" ? 0 : 1, -(item.height || 0), languageRank(item),
    ];
    return recordings.filter(item => /^(video|audio)\//.test(item.mime_type || "") && /^https:/.test(item.recording_url || ""))
        .map(item => [rank(item), item])
        .sort(([a], [b]) => a.map((value, index) => value - b[index]).find(Boolean) || 0)[0]?.[1] || null;
}

function loadCccEvent(id) {
    if (!cccEvents.has(id)) {
        const request = fetchCcc(`events/${encodeURIComponent(id)}`);
        request.catch(() => cccEvents.delete(id));
        cccEvents.set(id, request);
    }
    return cccEvents.get(id);
}

function createConferenceCard(conference) {
    const item = document.createElement("li");
    const card = createButton("ccc-conference clickable", null, { conference: conference.acronym });
    const logo = cccElement("span", "ccc-logo");
    if (conference.logo_url && !conference.logo_url.endsWith("/unknown.png")) {
        const image = document.createElement("img");
        image.src = conference.logo_url;
        image.alt = "";
        image.loading = "lazy";
        image.addEventListener("error", () => { logo.textContent = conference.acronym; });
        logo.append(image);
    } else logo.textContent = conference.acronym;
    card.append(logo, cccElement("span", "profile-name", conference.title));
    item.append(card);
    return item;
}

// Same structure as render_video_card, so the player and the watch progress treat it like the other cards
function createTalkCard(talk, conference) {
    const seconds = talk.duration || talk.length || 0;
    const persons = (talk.persons || []).join(", ");
    const item = cccElement("li", "feed-item");
    item.dataset.date = Math.floor(new Date(talk.date || talk.release_date).getTime() / 1000);
    item.dataset.views = talk.view_count ?? "";
    item.dataset.duration = seconds;
    const tags = talkTags(talk.tags || [], conference.acronym);
    // Saved with a favorite, see read_talk on the server
    item.dataset.talk = JSON.stringify({
        event: conference.title, tags, language: talk.original_language || "", link: talk.frontend_link || "",
    });

    const card = createButton("video-card clickable", null, { videoId: talk.guid });
    const thumbnail = cccElement("span", "thumbnail-wrapper");
    const image = cccElement("img", "video-thumbnail");
    image.src = talk.poster_url || talk.thumb_url || "";
    image.alt = "";
    image.loading = "lazy";
    const overlay = cccElement("span", "play-overlay");
    const overlayIcon = cccElement("span", "play-overlay-icon");
    overlayIcon.innerHTML = appIcons.play;
    overlay.append(overlayIcon);
    const badge = cccElement("span", "playing-badge");
    badge.innerHTML = appIcons.play_small;
    badge.append("Läuft");
    thumbnail.append(image, overlay, badge);
    if (seconds) thumbnail.append(cccElement("span", "video-duration", formatDuration(seconds)));

    const name = persons || conference.title;
    const row = cccElement("span", "video-meta-row");
    row.append(cccElement("span", "channel-name", name));
    const stats = cccElement("span", "video-stats");
    const views = talk.view_count ?? 0;
    const dot = cccElement("span", "meta-dot", "•");
    dot.setAttribute("aria-hidden", "true");
    const date = new Date(talk.date || talk.release_date);
    stats.append(cccElement("span", "views", views === 1 ? "1 Aufruf" : `${views.toLocaleString("de-DE")} Aufrufe`), dot,
        cccElement("span", "time", isNaN(date) ? "" : date.toLocaleDateString("de-DE")));
    row.append(stats);
    const meta = cccElement("span", "video-meta");
    meta.append(row);
    if (tags.length) meta.append(cccElement("span", "talk-tags", tags.join(" · ")));
    const text = cccElement("span", "video-text");
    text.append(cccElement("span", "video-title", talk.title), meta);
    const info = cccElement("span", "video-info");
    info.append(createChannelAvatar({ hue: [...name].reduce((sum, char) => (sum * 31 + char.codePointAt(0)) % 360, 0), initial: name.slice(0, 1).toUpperCase() }), text);
    card.append(thumbnail, info);
    const actions = cccElement("span", "card-actions");
    const star = createButton("card-action-btn star-btn clickable", "Zu Favoriten hinzufügen", { star: talk.guid });
    star.innerHTML = appIcons.star + appIcons.star_filled;
    actions.append(star);
    item.append(card, actions);
    return item;
}

function cccTitle() {
    return cccConferences?.find(conference => conference.acronym === cccConference)?.title || cccConference || "CCC";
}

function setCccState(loading, error = "") {
    document.getElementById("cccLoading").hidden = !loading;
    document.getElementById("cccError").hidden = !error;
    document.getElementById("cccErrorText").textContent = error;
    const count = cccConference ? cccTalks.childElementCount : document.getElementById("cccConferences").childElementCount;
    if (feedTitle) feedTitle.textContent = cccConference ? cccTitle() : "CCC";
    if (feedCount) feedCount.textContent = loading || error ? "" : cccConference
        ? countText(count, "Video", "Videos") : countText(count, "Veranstaltung", "Veranstaltungen");
}

async function renderCcc() {
    if (!cccView) return;
    const request = ++cccRequest;
    const acronym = cccConference;
    document.getElementById("cccHome").hidden = !!acronym;
    document.getElementById("cccConference").hidden = !acronym;
    document.getElementById("cccCongressButton").setAttribute("aria-pressed", String(!cccAllEvents));
    document.getElementById("cccAllButton").setAttribute("aria-pressed", String(cccAllEvents));
    // The open conference stays while a video from it plays and the view is opened again
    if (acronym && cccTalks.dataset.conference === acronym) return setCccState(false);
    if (acronym) {
        cccTalks.replaceChildren();
        delete cccTalks.dataset.conference;
    }
    setCccState(true);
    try {
        if (!cccConferences) {
            const { conferences } = await fetchCcc("conferences");
            cccConferences = conferences.filter(conference => conference.event_last_released_at);
        }
        if (request !== cccRequest) return;
        if (!acronym) {
            const shown = cccAllEvents
                ? [...cccConferences].sort((a, b) => new Date(b.event_last_released_at) - new Date(a.event_last_released_at))
                : sortCongresses(cccConferences.filter(conference => conference.slug.startsWith("congress/")));
            document.getElementById("cccConferences").replaceChildren(...shown.map(createConferenceCard));
        } else {
            const conference = await fetchCcc(`conferences/${encodeURIComponent(acronym)}`);
            if (request !== cccRequest) return;
            const talks = (conference.events || []).sort((a, b) => (b.view_count || 0) - (a.view_count || 0));
            cccTalks.replaceChildren(...talks.map(talk => createTalkCard(talk, conference)));
            cccTalks.dataset.title = conference.title;
            cccTalks.dataset.conference = acronym;
            renderWatchProgress();
            syncStarred();
            const playing = activeVideoID && findCard(activeVideoID, cccTalks);
            if (playing) {
                playing.classList.add("is-playing");
                activeElement = playing;
            }
        }
        setCccState(false);
    } catch (e) {
        if (request !== cccRequest) return;
        console.error("Error loading media.ccc.de", e);
        setCccState(false, "media.ccc.de ist gerade nicht erreichbar.");
    }
}

function openConference(acronym, record = true) {
    cccConference = acronym;
    renderCcc();
    window.scrollTo({ top: 0 });
    if (record) pushView();
}

function refreshCcc() {
    if (cccConference) delete cccTalks.dataset.conference;
    else cccConferences = null;
    renderCcc();
}

// Plays the active talk where the YouTube iframe would be; main.js keeps the player around it
function mountTalkVideo(container, autoplay) {
    const video = container.ownerDocument.createElement("video");
    const talkID = activeVideoID;
    const isActive = () => activeIframe === video && activeVideoID === talkID;
    video.controls = true;
    video.playsInline = true;
    video.autoplay = autoplay;
    container.append(video);
    activeIframe = video;

    const start = activeCurrentTime;
    video.addEventListener("loadedmetadata", () => {
        if (start > 0) video.currentTime = start;
        activeDuration = video.duration;
    }, { once: true });
    let lastSave = 0;
    video.addEventListener("timeupdate", () => {
        // Before the start position is reached, the time would overwrite the saved progress
        if (!isActive() || !(video.duration > 0) || video.readyState < 2) return;
        activeCurrentTime = video.currentTime;
        activeDuration = video.duration;
        if (Date.now() - lastSave < 1000) return;
        lastSave = Date.now();
        saveActiveProgress();
    });
    video.addEventListener("play", () => { if (isActive()) activePlayerState = 1; });
    video.addEventListener("pause", () => { if (isActive()) { activePlayerState = 2; saveActiveProgress(); } });
    video.addEventListener("ended", () => {
        if (!isActive()) return;
        activePlayerState = 0;
        setTimeout(() => playNextFromWatchLater(talkID), 0);
    });
    video.addEventListener("error", () => { if (isActive()) showFeedStatus("Das Video konnte nicht abgespielt werden", false, 4000); });

    loadCccEvent(talkID).then(event => {
        if (!isActive()) return;
        const recording = pickRecording(event.recordings || [], event.original_language);
        if (recording) video.src = recording.recording_url;
        else showFeedStatus("Für diesen Vortrag gibt es keine Aufnahme", false, 4000);
    }).catch(e => {
        console.error("Error loading talk", e);
        if (isActive()) showFeedStatus("media.ccc.de ist gerade nicht erreichbar", false, 4000);
    });
}

cccView?.addEventListener("click", event => {
    const conference = event.target.closest("[data-conference]");
    if (conference && conference !== cccTalks) openConference(conference.dataset.conference);
});
document.getElementById("cccCongressButton")?.addEventListener("click", () => { cccAllEvents = false; renderCcc(); });
document.getElementById("cccAllButton")?.addEventListener("click", () => { cccAllEvents = true; renderCcc(); });
document.getElementById("cccRetry")?.addEventListener("click", () => renderCcc());
document.getElementById("cccBack")?.addEventListener("click", () => {
    if (sameView(history.state?.oabosParent, { filter: "ccc", profile: null, channel: null, conference: null })) history.back();
    else openConference(null);
});
