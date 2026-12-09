const assert = require("node:assert/strict");
const { createHash, webcrypto } = require("node:crypto");
const { readFileSync } = require("node:fs");
const { runInNewContext } = require("node:vm");

const adapter = readFileSync("app/src/main/assets/conversation-source.js", "utf8");
const account = "00000000-0000-4000-8000-a00000001021";
const id = "00000000-0000-4000-8000-a00000001010";
const user = "synthetic";
const scope = createHash("sha256").update(JSON.stringify([user, account])).digest("hex");
const pointer = "sediment://file_fixture_image";
const asset = "https://files.oaiusercontent.com/synthetic/fixture.png?signature=synthetic";
const vector = new TextEncoder().encode('<svg xmlns="http://www.w3.org/2000/svg" width="20" height="10"><rect width="20" height="10" fill="green"/></svg>');
const voice = "/backend-api/settings/voices";
const origin = "https://chatgpt.com";
const imageMagic = Uint8Array.of(137, 80, 78, 71, 13, 10, 26, 10);

async function observe(overrides = {}, mode = "ok") {
    let receive;
    let port;
    const frames = [];
    const calls = [];
    const json = value => new Response(JSON.stringify(value), { headers: { "Content-Type": "application/json" } });
    const fetch = async (url, options) => {
        const address = String(url);
        calls.push(address);
        if (address === "/api/auth/session") return json({ user: { id: user }, account: { id: account }, accessToken: "synthetic" });
        if (address === asset) {
            assert.equal(options.credentials, "omit");
            assert.equal(options.redirect, "error");
            assert.deepEqual(JSON.parse(JSON.stringify(options.headers)), { Accept: "image/*" });
            const bytes = ["svg", "plain-svg"].includes(mode) ? vector : imageMagic;
            return new Response(bytes, {
                headers: { "Content-Type": mode === "svg" ? "image/svg+xml" : mode === "plain-svg" ? "text/plain" : mode === "pdf" ? "application/pdf" : "image/png", "Content-Length": String(bytes.length) },
            });
        }
        if (address === voice) return json({ selected: "synthetic" });
        if (address.startsWith("/backend-api/synthesize?")) {
            assert.equal(new URL(address, origin).searchParams.get("message_id"), id);
            return new Response(Uint8Array.of(1, 2, 3), { headers: { "Content-Type": "audio/aac" } });
        }
        assert.equal(options.headers["Chatgpt-Account-Id"], account);
        if (address === "/backend-api/conversation/" + id || address === "/backend-api/share/" + id) {
            return json({
                conversation_id: id, current_node: "reply",
                mapping: {
                    start: {},
                    reply: {
                        parent: "start",
                        message: {
                            id: "provider_reply",
                            author: { role: mode === "tool" ? "tool" : "assistant" },
                            ...(mode === "tool" ? {recipient: "assistant"} : {}),
                            channel: mode === "private" ? "analysis" : "final",
                            content: { parts: [{ content_type: "image_asset_pointer", asset_pointer: pointer }] },
                        },
                    },
                    alternate: { parent: "start" },
                },
            });
        }
        if (address === "/backend-api/files/download/file_fixture_image?conversation_id=" + id + "&inline=true" ||
            address === "/backend-api/share/" + id + "/file/file_fixture_image") {
            return json({ download_url: mode === "foreign" ? "https://example.invalid/fixture" : asset });
        }
        throw new Error("Unexpected route in fixture");
    };
    const install = runInNewContext(adapter, {
        location: { origin }, document: { cookie: "" }, fetch, crypto: webcrypto,
        AbortController, AbortSignal, TextEncoder, URL, Headers, URLSearchParams, clearTimeout,
        setTimeout: (callback, delay) => setTimeout(callback, delay).unref(),
        window: { addEventListener: (_, handler) => { receive = handler; }, removeEventListener() {} },
    });
    port = {
        postMessage(frame) {
            frames.push(frame);
            if (ArrayBuffer.isView(frame) || typeof frame !== "string") {
                queueMicrotask(() => port.onmessage({ data: "A" }));
            }
        },
        close() {},
    };
    install({
        kind: "embeddedImage", nonce: "fixture", id, scope, head: "reply", node: "reply",
        message: "provider_reply", shared: false, pointer, ...overrides,
    });
    await receive({ data: "fixture", ports: [port] });
    return { frames, calls };
}

(async () => {
    for (const shared of [false, true]) {
        const { frames } = await observe({ shared });
        const descriptor = JSON.parse(frames[0].slice(1));
        assert.equal(descriptor.scope, scope);
        assert.equal(descriptor.mime, "image/png");
        assert.deepEqual(new Uint8Array(frames[1]), imageMagic);
        assert.equal(frames[2], "D");
    }
    for (const mode of ["svg", "plain-svg"]) for (const shared of [false, true]) {
        const {frames} = await observe({shared}, mode);
        assert.deepEqual(new Uint8Array(frames[1]), vector);
        assert.equal(frames.at(-1), "D");
    }
    assert.equal((await observe({}, "pdf")).frames.at(-1), "E-2");
    const toolImage = await observe({}, "tool");
    assert.equal(toolImage.frames.at(-1), "D");
    const wrongBranch = await observe({ head: "alternate" });
    assert.equal(wrongBranch.frames.at(-1), "E409");
    assert.equal(wrongBranch.calls.length, 2);
    const otherImage = await observe({ pointer: "sediment://file_unrelated" });
    assert.equal(otherImage.frames.at(-1), "E409");
    const hidden = await observe({}, "private");
    assert.equal(hidden.frames.at(-1), "E409");
    const foreign = await observe({}, "foreign");
    assert.equal(foreign.frames.at(-1), "E-2");
    assert.ok(!foreign.calls.includes("https://example.invalid/fixture"));
    const audio = await observe({ kind: "audio", message: id });
    assert.equal(JSON.parse(audio.frames[0].slice(1)).mime, "audio/aac");
    assert.deepEqual(new Uint8Array(audio.frames[1]), Uint8Array.of(1, 2, 3));
    assert.equal(audio.frames[2], "D");
    console.log("Passed scoped raster/SVG bytes, shared images, branch and visibility checks, and the original Read Aloud stream.");
})().catch(error => { console.error(error); process.exitCode = 1; });
