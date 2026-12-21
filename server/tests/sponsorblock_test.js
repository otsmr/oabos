// Run with node --test tests/sponsorblock_test.js
const { test } = require("node:test");
const assert = require("node:assert/strict");
const { readFileSync } = require("node:fs");
const { createHash, webcrypto } = require("node:crypto");
const { runInNewContext } = require("node:vm");

const source = readFileSync(require.resolve("../app/sponsorblock.js"), "utf8");
const videoID = "abcdefghijk";
const sponsor = (start, end) => ({ segment: [start, end], category: "sponsor", actionType: "skip" });

function player(fetch) {
    return runInNewContext(source + "\nnew SponsorBlock()", {
        window: { crypto: webcrypto }, crypto: webcrypto, fetch, TextEncoder, URLSearchParams,
        AbortController, setTimeout, clearTimeout
    });
}

test("only sends the hash prefix and skips matching, overlapping sponsor segments once", async () => {
    let request;
    const block = player(async (url, options) => {
        request = { url: new URL(url), options };
        return { ok: true, json: async () => [
            { videoID: "differentID", segments: [sponsor(0, 100)] },
            { videoID, segments: [
                sponsor(18, 30), sponsor(10, 20), sponsor(-1, 120), sponsor(3, 1),
                { ...sponsor(1, 60), category: "intro" }, { ...sponsor(1, 70), actionType: "mute" },
                { ...sponsor(1, 80), videoDuration: 125 }, sponsor(95, 105)
            ] }
        ] };
    });
    await block.load(videoID);
    const prefix = createHash("sha256").update(videoID).digest("hex").slice(0, 4);
    assert.equal(request.url.pathname, "/api/skipSegments/" + prefix);
    assert.equal(request.url.href.includes(videoID), false);
    assert.equal(request.options.referrerPolicy, "no-referrer");
    assert.equal(request.options.credentials, "omit");
    assert.equal(block.skipTarget(2, 100), null);
    assert.equal(block.skipTarget(10, 100), 30);
    assert.equal(block.skipTarget(11, 100), null);
    assert.equal(block.skipTarget(30, 100), null);
    assert.equal(block.skipTarget(12, 100), 30);
    assert.equal(block.skipTarget(96, 100), 100);
    await block.load(null);
    assert.equal(block.skipTarget(10, 100), null);
});

test("late replies cannot skip the next video and lookup errors leave playback alone", async () => {
    let release;
    let resolveStarted;
    const started = new Promise(resolve => { resolveStarted = resolve; });
    const block = player(async () => {
        if (release) throw new Error("offline");
        return { ok: true, json: () => new Promise(resolve => {
            release = resolve;
            resolveStarted();
        }) };
    });
    const first = block.load(videoID);
    await started;
    await block.load("ABCDEFGHIJK");
    release([{ videoID, segments: [sponsor(0, 30)] }]);
    await first;
    assert.equal(block.skipTarget(10, 100), null);
});
