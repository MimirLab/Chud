(request) => {
    const origin = "https://chatgpt.com";
    if (location.origin !== origin || !request || typeof request.nonce !== "string") return false;

    const sessionRequest = { credentials: "same-origin", cache: "no-store", redirect: "error", referrerPolicy: "no-referrer" };
    // Account authority is confined here even if a future resolver returns an absolute URL.
    // Keep signed-storage requests on a separate path with neither cookies nor account headers.
    const accountFetch = (path, options = {}) => {
        const target = new URL(path, origin);
        if (target.origin !== origin || target.username || target.password || target.hash) throw { code: -2 };
        return fetch(path, { ...options, ...sessionRequest });
    };
    const storageFetch = (path, options = {}) => {
        const target = new URL(path, origin);
        if (target.origin === origin || target.protocol !== "https:" || target.username || target.password || target.port || target.hash) throw { code: -2 };
        for (const name of new Headers(options.headers).keys()) {
            if (!/^(accept|content-type|content-md5|x-ms-(blob-type|version|blob-content-type|content-crc64)|x-amz-(content-sha256|checksum-[a-z0-9]+))$/i.test(name)) throw { code: -2 };
        }
        return fetch(path, { ...options, credentials: "omit", cache: "no-store", redirect: "error", referrerPolicy: "no-referrer" });
    };
    const uuid = /^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/i;
    const projectId = /^g-p-[0-9a-f]{32}$/i;
    const voiceId = /^[a-z0-9_-]{1,128}$/i;
    const cookie = name => {
        const prefix = name + "=";
        const entry = document.cookie.split(";").map(value => value.trim()).find(value => value.startsWith(prefix));
        return entry ? decodeURIComponent(entry.slice(prefix.length)) : "";
    };
    const json = async (path, headers, signal) => {
        const response = await accountFetch(path, { headers, signal });
        if (!response.ok) throw { code: response.status };
        if (!(response.headers.get("Content-Type") || "").includes("application/json")) throw { code: -1 };
        return response.json();
    };
    const scopeId = async (user, account) => {
        const text = new TextEncoder().encode(JSON.stringify([user, account]));
        const digest = await crypto.subtle.digest("SHA-256", text);
        return Array.from(new Uint8Array(digest), byte => byte.toString(16).padStart(2, "0")).join("");
    };

    const authenticate = async signal => {
        const choice = cookie("_account");
        const session = await json("/api/auth/session", undefined, signal);
        const bearer = session.accessToken;
        if (typeof bearer !== "string" || !bearer) throw { code: 401 };
        if (typeof session.user?.id !== "string" || !session.user.id) throw { code: -1 };
        const headers = { Authorization: "Bearer " + bearer, Accept: "application/json" };
        let workspace = session.account?.id;
        let catalogue;
        if (choice && choice !== workspace) {
            catalogue = await json("/backend-api/accounts/check/v4-2023-04-27", headers, signal);
            if (choice === "personal") {
                const personal = new Set(Object.values(catalogue.accounts || {})
                    .map(entry => entry?.account)
                    .filter(account => account?.structure === "personal")
                    .map(account => account.account_id));
                workspace = personal.size === 1 ? personal.values().next().value : null;
            } else {
                workspace = catalogue.accounts?.[choice]?.account?.account_id;
            }
        }
        if (typeof workspace !== "string" || !uuid.test(workspace)) throw { code: 409 };
        headers["Chatgpt-Account-Id"] = workspace;
        const scope = await scopeId(session.user.id, workspace);
        if (request.scope && request.scope !== scope) throw { code: 409 };
        if (cookie("_account") !== choice) throw { code: 409 };
        const defaultWorkspace = workspace === session.account?.id && (!choice || choice === "personal");
        return { scope, headers, choice, defaultWorkspace, workspace, catalogue, userId: session.user.id };
    };

    const sharePostId = value => typeof value === "string" && /^[A-Za-z0-9_-]{1,128}$/.test(value) && !value.startsWith("cx_");
    const readShareAudience = async session => {
        const catalogue = session.catalogue || await json("/backend-api/accounts/check/v4-2023-04-27", session.headers);
        if (cookie("_account") !== session.choice) throw {code: 409};
        const structure = catalogue.accounts?.[session.workspace]?.account?.structure;
        if (!["personal", "workspace"].includes(structure)) throw {code: 415};
        return {audience: structure === "workspace" ? "workspace" : "public"};
    };
    const readPostSnapshot = async (session, id, signal) => {
        if (!sharePostId(id)) throw {code: -1};
        const data = await json("/backend-api/share/post/resolve/" + encodeURIComponent(id), session.headers, signal);
        const post = data.post;
        if (post?.id !== id || !["public", "workspace"].includes(post.permissions?.share_setting) ||
            !Array.isArray(post.attachments) || !post.attachments.length || post.attachments.length > 128) throw {code: 409};
        const messages = [];
        for (const attachment of post.attachments) {
            if (!["message_slice", "deep_research", "media_generation"].includes(attachment.kind) ||
                !Array.isArray(attachment.messages) || !attachment.messages.length || attachment.output_blocked === true) throw {code: 415};
            messages.push(...attachment.messages);
        }
        if (!messages.length || messages.length > 100_000 || cookie("_account") !== session.choice) throw {code: 409};
        const mapping = Object.create(null), root = "chud-shared-post-root", seen = new Set([root]);
        mapping[root] = {parent: null, message: null}; let parent = root;
        for (const message of messages) {
            if (typeof message?.id !== "string" || !/^[A-Za-z0-9_-]{1,192}$/.test(message.id) || seen.has(message.id)) throw {code: -2};
            seen.add(message.id); mapping[message.id] = {parent, message}; parent = message.id;
        }
        return {conversation_id: id, shared_post: id, post_audience: post.permissions.share_setting,
            current_node: parent, mapping, title: typeof post.text === "string" ? post.text : null};
    };
    const validSnapshotRequest = (id, shared) => request.post == null ? uuid.test(id)
        : shared === true && request.post === id && sharePostId(request.post);
    const snapshotForRequest = (session, id, shared, signal) => request.post != null
        ? readPostSnapshot(session, request.post, signal)
        : json((shared ? "/backend-api/share/" : "/backend-api/conversation/") + id, session.headers, signal);
    const threadPrivacy = async (session, thread, signal) => {
        let restricted = null;
        if (Object.hasOwn(thread, "gizmo_id") && thread.gizmo_id === null) restricted = false;
        else if (typeof thread.gizmo_id === "string" && projectId.test(thread.gizmo_id)) {
            try {
                const resource = await json("/backend-api/gizmos/" + encodeURIComponent(thread.gizmo_id) + "?include_file_limits=true", session.headers, signal);
                const project = resource?.gizmo;
                if (project?.id === thread.gizmo_id && Object.hasOwn(project, "gizmo_snorlax_type") &&
                    (project.gizmo_snorlax_type === null || typeof project.gizmo_snorlax_type === "string")) {
                    restricted = project.gizmo_snorlax_type === "locked_chats";
                }
            } catch (failure) {
                if (signal?.aborted || failure?.code === 401 || failure?.code === 409) throw failure;
                // A graph may remain readable when its policy resource is unavailable.
                // Unknown policy permits session use, never automatic durable retention.
            }
        }
        if (cookie("_account") !== session.choice) throw {code: 409};
        return {restricted};
    };
    const readDataControls = async session => {
        const [reply, catalogue] = await Promise.all([
            json("/backend-api/settings/user", session.headers),
            session.catalogue || json("/backend-api/accounts/check/v4-2023-04-27", session.headers),
        ]);
        if (cookie("_account") !== session.choice) throw { code: 409 };
        const settings = reply.settings;
        const structure = catalogue.accounts?.[session.workspace]?.account?.structure;
        const training = typeof settings?.training_allowed === "boolean" ? settings.training_allowed : null;
        return {
            training, personal: structure === "personal",
            codex_training: typeof settings?.codex_training_allowed === "boolean" ? settings.codex_training_allowed : null,
            training_editable: structure === "personal" && training !== null && settings?.amphora_locks?.training_allowed !== true,
        };
    };

    const patchAccountSetting = async (session, feature, value) => {
        const query = new URLSearchParams({ feature, value: String(value) });
        let status;
        try {
            const response = await accountFetch("/backend-api/settings/account_user_setting?" + query, {
                ...sessionRequest, headers: session.headers, method: "PATCH", signal: AbortSignal.timeout(8000),
            });
            status = response.status;
            await response.body?.cancel();
        } catch (_) {
            // A lost response is resolved by a fresh scoped read.
        }
        if (status === 401 || cookie("_account") !== session.choice) throw { code: status === 401 ? 401 : 409 };
        return status >= 400 && status < 500 && status !== 408;
    };

    const changeTrainingPreference = async session => {
        if (!request.scope || typeof request.allowed !== "boolean") throw { code: -1 };
        const before = await readDataControls(session);
        if (before.training === request.allowed) return { outcome: "confirmed", observation: before };
        if (!before.training_editable) return { outcome: "declined", observation: before };
        const declined = await patchAccountSetting(session, "training_allowed", request.allowed);
        try {
            const observation = await readDataControls(session);
            const outcome = observation.training === request.allowed ? "confirmed" : declined ? "declined" : "unconfirmed";
            return { outcome, observation };
        } catch (failure) {
            if (failure.code === 401 || failure.code === 409) throw failure;
            return { outcome: declined ? "declined" : "unconfirmed" };
        }
    };

    const instructionsPath = "/backend-api/user_system_messages";
    const instructionFields = {
        traits_model_message: 5000,
        name_user_message: 1500,
        role_user_message: 1500,
        other_user_message: 1500,
    };

    const readInstructions = async (session, signal) => {
        const reply = await json(instructionsPath, session.headers, signal);
        if (cookie("_account") !== session.choice) throw { code: 409 };
        if (typeof reply.enabled !== "boolean") throw { code: -2 };
        return Object.fromEntries([["enabled", reply.enabled], ...Object.keys(instructionFields)
            .map(field => [field, typeof reply[field] === "string" ? reply[field] : ""])]);
    };

    const changeInstructions = async session => {
        const { expected, changes } = request;
        if (!changes || !expected) throw { code: -1 };
        const fields = Object.keys(changes);
        if (fields.length === 0 || fields.some(field => field === "enabled"
            ? typeof changes[field] !== "boolean" || typeof expected[field] !== "boolean"
            : !Object.hasOwn(instructionFields, field) || typeof changes[field] !== "string" ||
                changes[field].length > instructionFields[field] || typeof expected[field] !== "string")) throw { code: -1 };
        const matches = data => fields.every(field => data[field] === changes[field]);
        const before = await readInstructions(session);
        if (matches(before)) return { outcome: "confirmed", observed: before };
        if (fields.some(field => before[field] !== expected[field] && before[field] !== changes[field])) {
            return { outcome: "conflict", observed: before };
        }
        let status;
        try {
            const response = await accountFetch(instructionsPath, {
                ...sessionRequest, method: "PATCH", headers: { ...session.headers, "Content-Type": "application/json" },
                body: JSON.stringify(changes), signal: AbortSignal.timeout(8000),
            });
            status = response.status;
            await response.body?.cancel();
        } catch (_) {
            // A response may be lost after the provider applies the edit.
        }
        if (status === 401 || cookie("_account") !== session.choice) throw { code: status === 401 ? 401 : 409 };
        const declined = status >= 400 && status < 500 && status !== 408;
        try {
            const observed = await readInstructions(session);
            return { outcome: matches(observed) ? "confirmed" : declined ? "declined" : "unconfirmed", observed };
        } catch (failure) {
            if (failure.code === 401 || failure.code === 409) throw failure;
            return declined ? { outcome: "declined", observed: before } : { outcome: "unconfirmed" };
        }
    };

    const readVoices = async session => {
        const catalogue = await json("/backend-api/settings/voices", session.headers);
        if (cookie("_account") !== session.choice) throw { code: 409 };
        if (!Array.isArray(catalogue.voices)) throw { code: -2 };
        return {
            selected: typeof catalogue.selected === "string" && voiceId.test(catalogue.selected) ? catalogue.selected : null,
            voices: catalogue.voices.filter(item => typeof item?.voice === "string" && voiceId.test(item.voice))
                .map(item => ({
                    id: item.voice, name: item.name, description: item.description, preview_url: item.preview_url,
                })),
        };
    };

    const changeVoice = async session => {
        if (!request.scope || typeof request.voice !== "string" || !voiceId.test(request.voice)) throw { code: -1 };
        const before = await readVoices(session);
        if (before.selected === request.voice) return { outcome: "confirmed", catalogue: before };
        if (!before.voices.some(voice => voice.id === request.voice)) return { outcome: "declined", catalogue: before };
        const declined = await patchAccountSetting(session, "voice_name", request.voice);
        try {
            const catalogue = await readVoices(session);
            const outcome = catalogue.selected === request.voice ? "confirmed" : declined ? "declined" : "unconfirmed";
            return { outcome, catalogue };
        } catch (failure) {
            if (failure.code === 401 || failure.code === 409) throw failure;
            return { outcome: declined ? "declined" : "unconfirmed" };
        }
    };

    const conversationDetails = async (path, id, session) => {
        const thread = await json(path, session.headers);
        if ((thread.conversation_id || thread.id) !== id) throw { code: -2 };
        if (cookie("_account") !== session.choice) throw { code: 409 };
        return thread;
    };

    const patchConversation = async (path, session, fields) => {
        let status;
        try {
            const response = await accountFetch(path, {
                ...sessionRequest, method: "PATCH",
                headers: { ...session.headers, "Content-Type": "application/json" },
                body: JSON.stringify(fields),
                signal: AbortSignal.timeout(8000),
            });
            status = response.status;
            await response.body?.cancel();
        } catch (_) {
            // A lost response leaves the effect uncertain until the same thread is read again.
        }
        if (status === 401 || cookie("_account") !== session.choice) throw { code: status === 401 ? 401 : 409 };
        return status >= 400 && status < 500 && status !== 408;
    };

    const renameConversation = async session => {
        if (!request.scope || !uuid.test(request.id) || typeof request.title !== "string" || !request.title.trim() ||
            (request.previous !== null && typeof request.previous !== "string")) throw { code: -1 };
        const path = "/backend-api/conversation/" + encodeURIComponent(request.id);
        const observed = (outcome, title) => ({ id: request.id, outcome, observed: true, title });
        const title = async () => {
            const thread = await conversationDetails(path, request.id, session);
            return typeof thread.title === "string" ? thread.title : null;
        };
        const previous = await title();
        if (previous === request.title) return observed("confirmed", previous);
        if (previous !== request.previous) return observed("changed", previous);
        const declined = await patchConversation(path, session, { title: request.title });
        try {
            const current = await title();
            if (current === request.title) return observed("confirmed", current);
            return observed(declined ? "declined" : "unconfirmed", current);
        } catch (failure) {
            if (failure.code === 401 || failure.code === 409) throw failure;
            return { id: request.id, outcome: declined ? "declined" : "unconfirmed", observed: false };
        }
    };

    const archiveConversation = async session => {
        if (!request.scope || typeof request.id !== "string" || !uuid.test(request.id) ||
            typeof request.archived !== "boolean") throw { code: -1 };
        const path = "/backend-api/conversation/" + encodeURIComponent(request.id);
        const readArchive = async () => {
            const thread = await conversationDetails(path, request.id, session);
            if (typeof thread.is_archived !== "boolean") throw { code: -2 };
            return thread.is_archived;
        };
        const result = (outcome, archived = null) => ({ id: request.id, outcome, archived });
        if (await readArchive() === request.archived) return result("confirmed", request.archived);
        const declined = await patchConversation(path, session, { is_archived: request.archived });
        const unresolved = declined ? "declined" : "unconfirmed";
        try {
            const archived = await readArchive();
            return result(archived === request.archived ? "confirmed" : unresolved, archived);
        } catch (failure) {
            if (failure.code === 401 || failure.code === 409) throw failure;
            return result(unresolved);
        }
    };

    const streamingPort = port => {
        const end = new AbortController();
        let grant = null;
        port.onmessage = event => {
            if (event.data === "X") end.abort();
            if (event.data === "A") grant?.();
        };
        const send = bytes => new Promise((resolve, reject) => {
            if (end.signal.aborted) return reject({ code: 0 });
            const cancel = () => {
                clearTimeout(timer);
                grant = null;
                reject({ code: 0 });
            };
            const timer = setTimeout(() => end.abort(), 18_000);
            end.signal.addEventListener("abort", cancel, { once: true });
            grant = () => {
                clearTimeout(timer);
                end.signal.removeEventListener("abort", cancel);
                grant = null;
                resolve();
            };
            port.postMessage(bytes, [bytes]);
        });
        return { end, send };
    };

    const streamMedia = async (port, session, stream, response, mime, maximum, allowEmpty = false, completeCheck) => {
        if (!response.body) throw { code: -2 };
        const length = response.headers.get("Content-Encoding") ? null : response.headers.get("Content-Length");
        if (length !== null && (!/^\d+$/.test(length) || Number(length) < (allowEmpty ? 0 : 1) || Number(length) > maximum)) throw { code: -2 };
        port.postMessage("M" + JSON.stringify({ scope: session.scope, mime, length }));
        const reader = response.body.getReader();
        let total = 0;
        try {
            while (cookie("_account") === session.choice) {
                const deadline = setTimeout(() => stream.end.abort(), 25_000);
                const block = await reader.read().finally(() => clearTimeout(deadline));
                if (cookie("_account") !== session.choice) throw { code: 409 };
                if (block.done) {
                    if (total < (allowEmpty ? 0 : 1) || length !== null && total !== Number(length)) throw { code: -2 };
                    if (completeCheck) await completeCheck();
                    if (cookie("_account") !== session.choice) throw {code: 409};
                    port.postMessage("D");
                    return;
                }
                total += block.value.length;
                if (total > maximum) throw { code: -2 };
                for (let index = 0; index < block.value.length; index += 65536) {
                    if (cookie("_account") !== session.choice) throw { code: 409 };
                    await stream.send(block.value.slice(index, index + 65536).buffer);
                }
            }
            throw { code: 409 };
        } finally {
            await reader.cancel().catch(() => {});
        }
    };

    const readAloud = async (port, session) => {
        if (!request.scope || !uuid.test(request.id) || !uuid.test(request.message)) throw { code: -1 };
        const stream = streamingPort(port);
        const { end } = stream;
        const voice = await json("/backend-api/settings/voices", session.headers)
            .then(catalogue => typeof catalogue.selected === "string" ? catalogue.selected : "")
            .catch(() => "");
        const fetchAudio = async ({ headers, defaultWorkspace }) => {
            if (end.signal.aborted) throw { code: 0 };
            if (cookie("_account") !== session.choice) throw { code: 409 };
            const query = new URLSearchParams({ conversation_id: request.id, message_id: request.message, format: "aac" });
            if (voice) query.set("voice", voice);
            const device = cookie("oai-did");
            const audioHeaders = { ...headers, Accept: "audio/aac, audio/mp4" };
            if (defaultWorkspace) delete audioHeaders["Chatgpt-Account-Id"];
            if (device) audioHeaders["oai-device-id"] = device;
            const deadline = setTimeout(() => end.abort(), 25_000);
            try {
                return await accountFetch("/backend-api/synthesize?" + query, {
                    ...sessionRequest, headers: audioHeaders, signal: end.signal,
                });
            } finally {
                clearTimeout(deadline);
            }
        };
        try {
            let response = await fetchAudio(session);
            if (response.status === 401) {
                await response.body?.cancel();
                const refreshed = await authenticate();
                if (refreshed.scope !== session.scope) throw { code: 409 };
                response = await fetchAudio(refreshed);
            }
            if (!response.ok) throw { code: response.status };
            const mime = response.headers.get("Content-Type")?.split(";")[0].trim().toLowerCase() || "";
            if (!["audio/aac", "audio/aacp", "audio/mp4", "audio/x-aac", "application/octet-stream"].includes(mime) || !response.body) throw { code: -2 };
            await streamMedia(port, session, stream, response, mime, 128 * 1024 * 1024);
        } finally {
            end.abort();
        }
    };

    const embeddedImage = async (port, session) => {
        const { id, head, node, message, pointer, shared } = request;
        const fileId = typeof pointer === "string"
            ? /^(?:sediment:\/\/(file_[A-Za-z0-9_-]{1,180})|file-service:\/\/(file-[A-Za-z0-9_-]{1,180}))$/.exec(pointer)
            : null;
        const nodeId = value => typeof value === "string" && /^[A-Za-z0-9_-]{1,192}$/.test(value);
        if (!request.scope || !validSnapshotRequest(id, shared) || !nodeId(head) || !nodeId(node) || !nodeId(message) || !fileId) throw { code: -1 };

        const stream = streamingPort(port);
        const { end } = stream;
        const timeout = setTimeout(() => end.abort(), 80_000);
        try {
            const thread = await snapshotForRequest(session, id, shared, end.signal);
            if ((thread.conversation_id || thread.id) !== id || (shared && thread.current_node !== head)) throw { code: 409 };
            const graph = thread.mapping || {};
            const path = new Set();
            let active = head;
            while (active !== node) {
                if (!nodeId(active) || path.has(active) || !Object.hasOwn(graph, active)) throw { code: 409 };
                path.add(active);
                active = graph[active]?.parent;
            }
            const target = Object.hasOwn(graph, node) ? graph[node]?.message : null;
            const content = target?.content;
            const parts = Array.isArray(content?.parts) ? content.parts : [content];
            if (!target || (target.id || node) !== message || target.metadata?.is_visually_hidden_from_conversation ||
                target.channel === "analysis" || !["assistant", "user", "tool"].includes(target.author?.role ?? target.role) ||
                (target.recipient && target.recipient !== "all" && (target.author?.role ?? target.role) !== "tool") ||
                target.metadata?.is_visually_hidden_reasoning_group || target.metadata?.summary_type === "raw_cot" ||
                ((target.author?.role ?? target.role) === "assistant" && (target.metadata?.reasoning_status ||
                    target.metadata?.codex_sub_agent_activity || target.metadata?.codex_collab_agent_tool_call || target.metadata?.dil_v2_reasoning)) ||
                ((target.author?.role ?? target.role) === "assistant" && target.channel && target.channel !== "final") || !parts.some(part =>
                    (part?.content_type || part?.type) === "image_asset_pointer" && part.asset_pointer === pointer
                ) || cookie("_account") !== session.choice) throw { code: 409 };

            const file = encodeURIComponent(fileId[1] || fileId[2]);
            const route = request.post != null ? "/backend-api/files/download/" + file + "?" + new URLSearchParams({post_id: request.post, inline: "true"})
                : shared ? "/backend-api/share/" + id + "/file/" + file
                : "/backend-api/files/download/" + file + "?" + new URLSearchParams({ conversation_id: id, inline: "true" });
            const asset = await json(route, session.headers, end.signal);
            if (typeof asset.download_url !== "string" || !asset.download_url || cookie("_account") !== session.choice) throw { code: -2 };
            const url = new URL(asset.download_url, origin);
            const local = url.origin === origin && ["/backend-api/estuary/content", "/backend-api/estuary/public_content/enc"].includes(url.pathname);
            const external = url.protocol === "https:" && (url.hostname === "files.oaiusercontent.com" ||
                url.hostname.endsWith(".blob.core.windows.net"));
            if ((!local && !external) || url.username || url.password || url.port || url.hash) throw { code: -2 };
            const headers = { ...(local ? session.headers : {}), Accept: "image/*" };
            const response = await (local ? accountFetch : storageFetch)(url, { headers, signal: end.signal });
            if (!response.ok) throw { code: response.status };
            const mime = response.headers.get("Content-Type")?.split(";")[0].trim().toLowerCase() || "";
            if (!["image/png", "image/jpeg", "image/webp", "image/gif", "image/avif", "image/svg+xml", "application/xml", "text/xml", "text/plain", "application/octet-stream"].includes(mime)) {
                throw { code: -2 };
            }
            await streamMedia(port, session, stream, response, mime, 20 * 1024 * 1024);
        } finally {
            clearTimeout(timeout);
            end.abort();
        }
    };

    const fileNodeId = value => typeof value === "string" && /^[A-Za-z0-9_-]{1,192}$/.test(value);
    const selectedFileSource = async (session, signal) => {
        const { id, head, node, message, shared } = request;
        const thread = await snapshotForRequest(session, id, shared, signal);
        if ((thread.conversation_id || thread.id) !== id || shared && thread.current_node !== head) throw { code: 409 };
        const graph = thread.mapping || {}, seen = new Set(), messages = [];
        let active = head, target;
        while (active != null) {
            if (!fileNodeId(active) || seen.has(active) || !Object.hasOwn(graph, active)) throw { code: 409 };
            seen.add(active);
            const current = graph[active]?.message;
            if (current) messages.unshift(current);
            if (active === node) target = current;
            active = graph[active]?.parent;
        }
        const role = target?.author?.role ?? target?.role;
        const metadata = target?.metadata || {};
        const kind = target?.content?.content_type || target?.content?.type;
        if (!target || (target.id || node) !== message || !["user", "assistant"].includes(role) ||
            target.recipient && target.recipient !== "all" || metadata.is_visually_hidden_from_conversation ||
            metadata.is_thinking_preamble_message || metadata.codex_optimistic_steering_user || metadata.codex_optimistic_steering_assistant ||
            metadata.is_visually_hidden_reasoning_group || metadata.summary_type === "raw_cot" ||
            ["thoughts", "reasoning_recap", "hidden_reasoning"].includes(kind) ||
            role === "assistant" && (typeof target.channel === "string" && target.channel !== "final" || typeof metadata.reasoning_status === "string" ||
                Object.hasOwn(metadata, "codex_sub_agent_activity") || Object.hasOwn(metadata, "codex_collab_agent_tool_call") || metadata.dil_v2_reasoning) ||
            cookie("_account") !== session.choice) throw { code: 409 };
        return { target, messages };
    };

    const transferOriginalFile = async (port, session, stream, route, maximum, completeCheck) => {
        const { end } = stream;
        let asset;
        for (let attempt = 0; attempt < 5; attempt++) {
            end.signal.throwIfAborted();
            if (cookie("_account") !== session.choice) throw { code: 409 };
            asset = await json(route, session.headers, end.signal);
            if (asset.status !== "retry") break;
            if (attempt === 4) throw { code: 425 };
            await new Promise(resolve => setTimeout(resolve, 400 * 2 ** attempt));
        }
        if (asset.status === "error" || typeof asset.download_url !== "string")
            throw { code: asset.error_code === "file_not_found" ? 404 : 410 };
        const url = new URL(asset.download_url, origin);
        const local = url.origin === origin && ["/backend-api/estuary/content", "/backend-api/estuary/public_content/enc"].includes(url.pathname);
        const external = url.protocol === "https:" && (url.hostname === "files.oaiusercontent.com" ||
            /^[a-z0-9]+\.blob\.core\.windows\.net$/.test(url.hostname) || /^sdmnt[a-z0-9-]+\.oaiusercontent\.com$/.test(url.hostname));
        if (cookie("_account") !== session.choice) throw { code: 409 };
        if ((!local && !external) || url.username || url.password || url.port || url.hash) throw { code: -2 };
        const response = await (local ? accountFetch : storageFetch)(url, {
            headers: local ? session.headers : {}, signal: end.signal });
        if (!response.ok) throw { code: response.status };
        const mime = response.headers.get("Content-Type")?.split(";")[0].trim().toLowerCase() || "application/octet-stream";
        await streamMedia(port, session, stream, response, mime, maximum, true, completeCheck);
    };

    const attachmentMime = /^[a-zA-Z0-9][a-zA-Z0-9!#$&^_.+-]{0,62}\/[a-zA-Z0-9][a-zA-Z0-9!#$&^_.+-]{0,126}$/;
    const attachmentName = value => typeof value === "string" && value.length > 0 && value.length <= 4096 && !/[\u0000-\u001f\u007f-\u009f]/.test(value) ? value : null;
    const attachmentProjection = value => {
        if (!value || typeof value !== "object" || Array.isArray(value)) return null;
        const ids = [value.id, value.file_id].filter(id => id != null);
        if (!ids.length || !ids.every(fileNodeId) || new Set(ids).size !== 1 ||
            value.library_file_id != null && !fileNodeId(value.library_file_id)) return null;
        const sizes = [...new Set([value.size, value.file_size].filter(size => Number.isSafeInteger(size) && size >= 0))];
        return [ids[0], value.library_file_id ?? null, attachmentName(value.name),
            typeof value.mime_type === "string" && attachmentMime.test(value.mime_type) ? value.mime_type : null,
            sizes.length === 1 ? sizes[0] : null];
    };

    const messageAttachment = async (port, session) => {
        const { id, head, node, message, shared, attachment, maximum } = request;
        if (!request.scope || !validSnapshotRequest(id, shared) || !fileNodeId(head) || !fileNodeId(node) || !fileNodeId(message) ||
            !attachment || !fileNodeId(attachment.fileId) || attachment.libraryId !== null && !fileNodeId(attachment.libraryId) ||
            attachment.name !== null && attachmentName(attachment.name) !== attachment.name ||
            attachment.mime !== null && (typeof attachment.mime !== "string" || !attachmentMime.test(attachment.mime)) ||
            attachment.byteCount !== null && (!Number.isSafeInteger(attachment.byteCount) || attachment.byteCount < 0) ||
            !Number.isSafeInteger(maximum) || maximum < 1) throw { code: -1 };
        const stream = streamingPort(port);
        try {
            const { target } = await selectedFileSource(session, stream.end.signal);
            const expected = [attachment.fileId, attachment.libraryId, attachment.name, attachment.mime, attachment.byteCount];
            const files = Array.isArray(target.metadata?.attachments) ? target.metadata.attachments : [];
            if (!files.some(file => attachmentProjection(file)?.every((value, index) => value === expected[index]))) throw { code: 409 };
            const file = encodeURIComponent(attachment.fileId);
            const route = request.post != null ? "/backend-api/files/download/" + file + "?" + new URLSearchParams({post_id: request.post, download_intent: "true", include_library_file_state: "true"})
                : shared ? "/backend-api/share/" + id + "/file/" + file : "/backend-api/files/download/" + file + "?" +
                new URLSearchParams({ conversation_id: id, check_context_scopes_for_conversation_id: id, download_intent: "true", include_library_file_state: "true" });
            await transferOriginalFile(port, session, stream, route, maximum);
        } finally { stream.end.abort(); }
    };

    const writingHash = async value => Array.from(new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(value))),
        byte => byte.toString(16).padStart(2, "0")).join("");
    const composerToolOffers = input => { /*CHUD_COMPOSER_TOOLS*/ throw {code: 415}; };
    const composerTools = async (session, signal) => {
        const target = request.target;
        if (!request.scope || !target || typeof target.model !== "string" || !target.model || target.model.length > 256 ||
            target.project != null && !projectId.test(target.project) || typeof target.workMode !== "boolean" || typeof target.temporary !== "boolean") throw {code: -1};
        const client = await providerRuntime(session);
        const query = new URLSearchParams({exclude_logo: "true", mode: "basic"});
        if (target.project != null) query.set("gizmo_id", target.project);
        const [catalogue, models] = await Promise.all([
            json("/backend-api/system_hints?" + query, session.headers, signal),
            json("/backend-api/models?iim=false&include_icons=false&is_gizmo=false&merged=true", session.headers, signal),
        ]);
        client.assertCurrent();
        const selected = Array.isArray(models.models) ? models.models.find(model => model?.slug === target.model) : null;
        if (!selected || (selected.is_work_mode_model === true) !== target.workMode) throw {code: 409};
        const capabilities = {};
        for (const name of ["chatgpt.image-generation", "chatgpt.cme"]) {
            const value = client.scope.get(client.runtime("StMt").a, {name})?.isCapable;
            if (typeof value !== "boolean") throw {code: 415};
            capabilities[name] = value;
        }
        const tools = composerToolOffers({...target, hints: catalogue.system_hints, model: selected, capabilities});
        client.assertCurrent();
        return {target, tools};
    };
    const writingSource = async (text, metadata) => {
        const hash = writingHash;
        const object = value => value != null && typeof value === "object" && !Array.isArray(value);
        const raw = metadata?.writing_blocks;
        const original = await hash(text);
        if (raw == null) return {digest: original, bodies: []};
        if (!object(raw)) throw {code: 409};
        const keys = Object.keys(raw).sort();
        if (!keys.length) return {digest: original, bodies: []};
        let source = "chud-writing-source-v1\n" + original + "\n";
        const bodies = [];
        for (const key of keys) {
            const record = raw[key];
            if (!object(record) || typeof record.content !== "string") throw {code: 409};
            const ordinal = typeof record.index === "number" ? record.index : typeof record.index === "string" && /^\d+$/.test(record.index) ? Number(record.index) : NaN;
            if (!Number.isSafeInteger(ordinal)) throw {code: 409};
            for (const field of ["id", "variant", "title", "subject", "recipient", "cc", "bcc", "library_file_id"])
                if (record[field] != null && typeof record[field] !== "string") throw {code: 409};
            if (record.metadata != null && !object(record.metadata)) throw {code: 409};
            source += await hash(key) + ":" + ordinal + ":" + (record.id == null ? "-" : await hash(record.id)) + ":" + await hash(record.content) + "\n";
            bodies.push(record.content);
        }
        return {digest: await hash(source), bodies};
    };

    const readableSourceParts = target => {
        const content = target.content, kind = content?.content_type || content?.type;
        const widget = content?.content_type === "text" && target.metadata?.model_dil_v2 &&
            typeof target.metadata.model_dil_v2 === "object" && !Array.isArray(target.metadata.model_dil_v2)
            ? target.metadata.model_dil_v2 : null;
        const readable = widget?.fallbackMarkdown;
        const parts = widget ? typeof readable === "string" && readable.trim()
            ? [readable.replace(/<escape>([\s\S]*?)<\/escape>/g, "$1")] : [] : typeof content === "string" ? [content] :
            ["text", "multimodal_text"].includes(kind) ? (Array.isArray(content.parts) ? content.parts :
                typeof content.text === "string" ? [content.text] : []) : [];
        const texts = parts.map(part => typeof part === "string" ? part : typeof part?.text === "string" ? part.text : null).filter(text => text !== null);
        if (!texts.length && target.metadata?.writing_blocks != null) texts.push("");
        return texts;
    };

    // A Canvas receipt identifies its resource; hidden call bodies never become ordinary reply text.
    const qualifyCanvas = async (session, signal) => {
        const {id, head, node, message, callNode, callMessage, document, sourceDigest, known} = request;
        if (!request.scope || request.shared === true || request.post != null || !uuid.test(id) ||
            ![head, node, message, callNode, callMessage, document].every(fileNodeId) || !/^[a-f0-9]{64}$/.test(sourceDigest) ||
            known != null && (typeof known !== "string" || !/^[a-f0-9]{64}$/.test(known))) throw {code: -1};
        const thread = await json("/backend-api/conversation/" + id, session.headers, signal);
        if ((thread.conversation_id ?? thread.id) !== id) throw {code: 409};
        const graph = thread.mapping ?? {}, seen = new Set();
        let active = head, receipt, call;
        while (active != null) {
            if (!fileNodeId(active) || seen.has(active) || !Object.hasOwn(graph, active)) throw {code: 409};
            seen.add(active);
            if (active === node) {
                receipt = graph[active]?.message;
                if (graph[active]?.parent !== callNode) throw {code: 409};
            }
            if (active === callNode) call = graph[active]?.message;
            active = graph[active]?.parent;
        }
        const command = receipt?.author?.name, value = receipt?.metadata?.canvas;
        if (!receipt || !call || receipt.id !== message || call.id !== callMessage || receipt.author?.role !== "tool" ||
            !["canmore.create_textdoc", "canmore.update_textdoc", "canmore.comment_textdoc"].includes(command) ||
            call.author?.role !== "assistant" || call.recipient !== command || !value || typeof value !== "object" || Array.isArray(value) ||
            value.textdoc_id !== document || value.is_failure != null && value.is_failure !== false ||
            value.version != null && (!Number.isSafeInteger(value.version) || value.version < 0)) throw {code: 409};
        for (const item of [call, receipt]) if (item.metadata?.summary_type === "raw_cot" ||
            item.metadata?.codex_optimistic_steering_user || item.metadata?.codex_optimistic_steering_assistant ||
            ["failed", "error", "finished_error"].includes(item.status)) throw {code: 409};
        for (const [key, maximum] of [["title", 8192], ["textdoc_type", 128]])
            if (value[key] != null && (typeof value[key] !== "string" || value[key].length > maximum)) throw {code: 409};
        const fields = [command, document, value.title ?? null, value.textdoc_type ?? null, value.version == null ? null : String(value.version)];
        const digest = await writingHash("chud-canvas-source-v1\n" + (await Promise.all(fields.map(v => v == null ? "-" : writingHash(v)))).join("\n"));
        if (digest !== sourceDigest || cookie("_account") !== session.choice) throw {code: 409};
    };
    const canvasDocument = async (session, signal) => {
        await qualifyCanvas(session, signal);
        const response = await accountFetch("/backend-api/conversation/" + request.id + "/textdocs", {headers: session.headers, signal});
        if (!response.ok) { await response.body?.cancel(); throw {code: response.status}; }
        if (!(response.headers.get("Content-Type") || "").includes("application/json")) throw {code: -1};
        const reader = response.body?.getReader();
        if (!reader) throw {code: -1};
        const decoder = new TextDecoder("utf-8", {fatal: true});
        let text = "", bytes = 0;
        try {
            for (;;) {
                const {value, done} = await reader.read();
                if (done) break;
                bytes += value.length;
                if (bytes > 32 * 1024 * 1024) throw {code: 413};
                text += decoder.decode(value, {stream: true});
            }
            text += decoder.decode();
        } finally { await reader.cancel().catch(() => {}); }
        const rows = JSON.parse(text);
        if (!Array.isArray(rows)) throw {code: -2};
        const matches = rows.filter(row => row?.id === request.document);
        if (matches.length !== 1) throw {code: matches.length ? 409 : 404};
        const row = matches[0];
        if (typeof row.content !== "string") throw {code: -2};
        if (new TextEncoder().encode(row.content).length > 16 * 1024 * 1024) throw {code: 413};
        for (const [key, maximum] of [["title", 8192], ["type", 128]])
            if (row[key] != null && (typeof row[key] !== "string" || row[key].length > maximum)) throw {code: -2};
        const digest = await writingHash(row.content);
        await qualifyCanvas(session, signal);
        const current = await authenticate(signal);
        if (current.scope !== session.scope || current.choice !== session.choice) throw {code: 409};
        return {document: request.document, source_digest: request.sourceDigest, digest, title: row.title ?? null, type: row.type ?? null,
            ...(digest === request.known ? {unchanged: true} : {content: row.content})};
    };

    const qualifyWritingLibrary = async (session, signal) => {
        const {id, head, node, message, key, library, sourceDigest, known} = request;
        if (!request.scope || request.shared === true || request.post != null || !uuid.test(id) ||
            ![head, node, message, library].every(fileNodeId) || typeof key !== "string" || key.length > 8192 ||
            !/^[a-f0-9]{64}$/.test(sourceDigest) || known != null &&
                (!fileNodeId(known.file) || !Number.isSafeInteger(known.number) || known.number < 0)) throw {code: -1};
        const {target} = await selectedFileSource(session, signal);
        if ((target.author?.role ?? target.role) !== "assistant") throw {code: 409};
        const records = target.metadata?.writing_blocks;
        if (!records || !Object.hasOwn(records, key) || records[key]?.library_file_id !== library) throw {code: 409};
        let qualified = false;
        for (const text of readableSourceParts(target)) {
            if ((await writingSource(text, target.metadata)).digest === sourceDigest) qualified = true;
        }
        if (!qualified) throw {code: 409};
        return {id, library, sourceDigest, known};
    };
    const writingLibrary = async (session, signal) => {
        const {id, library, sourceDigest, known} = await qualifyWritingLibrary(session, signal);
        if (request.kind === "writingLibraryHistory") return {library, source_digest: sourceDigest,
            ...await readLibraryHistory(session, library, request.cursor ?? null, signal)};
        if (request.kind === "writingLibraryHistorical") return {library, source_digest: sourceDigest,
            ...await readHistoricalLibrary(session, {id, library, version: request.version, cursor: request.cursor ?? null}, signal)};
        return readCurrentLibrary(session, {id, library, sourceDigest, known, preview: request.kind === "writingLibraryPreview"}, signal);
    };

    const writingLibraryFile = async (port, session) => {
        const {href, path, maximum, version, documentDigest} = request;
        if (typeof href !== "string" || !href.startsWith("sandbox:/") || href.startsWith("sandbox://") || href.length > 8192 ||
            typeof path !== "string" || decodeURIComponent(href.slice(8)) !== path ||
            /[\u0000-\u001f\u007f-\u009f\\]/.test(path) || path.split("/").includes("..") || path.endsWith("/") ||
            !fileNodeId(version?.file) || !Number.isSafeInteger(version.number) || version.number < 0 ||
            typeof documentDigest !== "string" || !/^[a-f0-9]{64}$/.test(documentDigest) ||
            !Number.isSafeInteger(maximum) || maximum < 1 || request.known != null) throw {code: -1};
        const stream = streamingPort(port), {end} = stream;
        const same = value => value?.file === version.file && (value.number ?? value.version) === version.number;
        try {
            const binding = await qualifyWritingLibrary(session, end.signal);
            const current = await readCurrentLibrary(session, binding, end.signal);
            const destinations = [href, href.replace(/[()]/g, value => "\\" + value)];
            if (!same(current) || await writingHash(current.content) !== documentDigest ||
                !destinations.some(value => current.content.includes(value))) throw {code: 409};
            // Reuse the message-scoped resolver. Original-preview receipts cannot
            // choose a file ID for a link in a different Library version.
            const route = "/backend-api/conversation/" + binding.id + "/interpreter/download?" + new URLSearchParams({
                message_id: request.message, sandbox_path: path, download_intent: request.preview === true ? "false" : "true"});
            await transferOriginalFile(port, session, stream, route, maximum, async () => {
                await qualifyWritingLibrary(session, end.signal);
                if (!same(await readLibraryCurrentVersion(session, binding.library, end.signal))) throw {code: 409};
            });
        } finally { end.abort(); }
    };

    const writingSaveSource = async (session, signal, exact = true) => {
        const {id, head, node, message, key, index, recordId, library, sourceDigest} = request;
        if (!request.scope || request.shared === true || request.post != null || !uuid.test(id) ||
            ![head, node, message].every(fileNodeId) || typeof key !== "string" || !key || key.length > 8192 ||
            !Number.isSafeInteger(index) || recordId != null && typeof recordId !== "string" ||
            typeof request.recordPresent !== "boolean" ||
            library != null && !fileNodeId(library) || !/^[a-f0-9]{64}$/.test(sourceDigest)) throw {code: -1};
        const {target} = await selectedFileSource(session, signal);
        if ((target.author?.role ?? target.role) !== "assistant" || target.status === "in_progress") throw {code: 409};
        const raw = target.metadata?.writing_blocks;
        // Validate the whole catalogue even for recovery. Unknown extensions never leave this context.
        let qualified = false;
        for (const text of readableSourceParts(target)) {
            if ((await writingSource(text, target.metadata)).digest === sourceDigest) qualified = true;
        }
        if (exact && !qualified) throw {code: 409};
        const record = raw != null && Object.hasOwn(raw, key) ? raw[key] : null;
        if (exact && (record != null) !== request.recordPresent) throw {code: 409};
        if (record && (Number(record.index) !== index || (exact ? (record.id ?? null) !== recordId : (record.id ?? key) !== (recordId ?? key))) ||
            (record?.library_file_id ?? null) !== library || typeof record?.page_id === "string" && record.page_id.length) throw {code: 409};
        if (library != null && record == null) throw {code: 409};
        return {target, record};
    };

    const writingEmailFields = ["subject", "recipient", "cc", "bcc"];
    const emailHeadersValid = value => value && typeof value === "object" && !Array.isArray(value) &&
        Object.keys(value).length === 4 && writingEmailFields.every(key => Object.hasOwn(value, key) && (value[key] === null || typeof value[key] === "string"));
    const writingEmailHash = async headers => writingHash("chud-writing-email-headers-v1\n" +
        (await Promise.all(writingEmailFields.map(key => headers[key] == null ? "-" : writingHash(headers[key])))).join("\n"));
    const recordEmailHeaders = record => {
        const metadata = record.metadata ?? {};
        const headers = Object.fromEntries(writingEmailFields.map(key => [key, Object.hasOwn(metadata, key) ? metadata[key] : record[key] ?? null]));
        const contacts = metadata.contacts;
        if (contacts && typeof contacts === "object" && !Array.isArray(contacts)) for (const key of ["recipient", "cc", "bcc"])
            headers[key] = (Array.isArray(contacts[key]) ? contacts[key] : []).flatMap(row => typeof row?.email === "string" ? [row.email] : []).join(", ");
        if (!emailHeadersValid(headers)) throw {code: 409};
        return headers;
    };

    // Recovery is read-only and stays tied to the same document/branch, even after its content changes.
    const writingSaveObservation = async (session, signal) => {
        const {record} = await writingSaveSource(session, signal, false);
        if (request.library != null) {
            const value = await readCurrentLibrary(session, {id: request.id, library: request.library, sourceDigest: request.sourceDigest}, signal);
            return {digest: await writingHash(value.content), version: {file: value.file, number: value.version}};
        }
        return {digest: record == null ? null : await writingHash(record.content), version: null,
            ...(request.checkEmailHeaders === true ? {emailHeadersDigest: record?.variant === "email" ? await writingEmailHash(recordEmailHeaders(record)) : null} : {})};
    };

    const matchingWritingIntent = session => uuid.test(request.operation) && request.intent?.operation === request.operation &&
        request.intent.scope === session.scope &&
        ["id", "head", "node", "message", "key", "index", "recordId", "recordPresent", "library", "sourceDigest", "title", "variant"]
            .every(name => request.intent.target?.[name] === request[name]);

    const saveWriting = async (port, session) => {
        const {intent, content} = request;
        if (!matchingWritingIntent(session) || intent.restoreVersion != null ||
            typeof content !== "string" || new TextEncoder().encode(content).length > 16 * 1024 * 1024 ||
            !/^[a-f0-9]{64}$/.test(intent.base?.digest) || await writingHash(content) !== intent.submittedDigest) throw {code: -1};
        const seed = intent.emailHeadersDigest != null;
        if (seed ? request.library != null || request.recordPresent || request.variant !== "email" ||
            !/^[a-f0-9]{64}$/.test(intent.emailHeadersDigest) || !emailHeadersValid(request.firstEmailHeaders) ||
            await writingEmailHash(request.firstEmailHeaders) !== intent.emailHeadersDigest : request.firstEmailHeaders != null ||
            request.recordPresent === false && request.variant === "email") throw {code: -1};
        const source = async current => {
            const value = await writingSaveSource(current);
            if (request.library != null) {
                const loaded = await readCurrentLibrary(current, {id: request.id, library: request.library, sourceDigest: request.sourceDigest});
                if (loaded.file !== intent.base.version?.file || loaded.version !== intent.base.version?.number ||
                    await writingHash(loaded.content) !== intent.base.digest) throw {code: 409};
            } else if (intent.base.version != null || value.record != null && await writingHash(value.record.content) !== intent.base.digest) throw {code: 409};
            // With no saved record the native CommonMark admission and exact original-source proof bind the initial body.
            return value;
        };
        await source(session);
        await actionPermission(port, session);
        let dispatched = false;
        try {
            const current = await authenticate();
            if (current.scope !== session.scope || current.choice !== session.choice) throw {code: 409};
            const {record} = await source(current);
            const library = request.library != null;
            const path = library ? "/backend-api/files/library/files/" + encodeURIComponent(request.library) : "/backend-api/conversation/message/writing-blocks";
            const body = library ? {inline_content: content} : {
                conversation_id: request.id, message_id: request.message, id: request.key, index: String(request.index), updated_at: new Date().toISOString(),
                writing_block: {content, id: record?.id ?? request.key, index: String(request.index),
                    metadata: record ? record.metadata : seed ? {...request.firstEmailHeaders} : {},
                    title: record ? record.title : request.title ?? null, variant: record?.variant ?? request.variant ?? "unknown"},
            };
            if (cookie("_account") !== current.choice) throw {code: 409};
            dispatched = true;
            const response = await accountFetch(path, {method: library ? "PATCH" : "POST", headers: {...current.headers, "Content-Type": "application/json"},
                body: JSON.stringify(body), signal: AbortSignal.timeout(25000)});
            if (!response.ok) {
                await response.body?.cancel();
                return {acknowledged: false, refused: [400,401,403,404,409,410,412,413,422,429].includes(response.status), dispatched, code: response.status};
            }
            // A successful response is a receipt even if the body is absent/malformed or another device edits next.
            let receipt = null;
            if (library) try {
                const result = await response.json();
                if (fileNodeId(result?.file_id) && Number.isSafeInteger(result.current_version_number) && result.current_version_number >= 0)
                    receipt = {file: result.file_id, number: result.current_version_number};
            } catch (_) {} else await response.body?.cancel();
            return {acknowledged: true, refused: false, dispatched, receipt};
        } catch (failure) { return {acknowledged: false, refused: !dispatched, dispatched, code: Number.isInteger(failure?.code) ? failure.code : 0}; }
    };

    const restoreWriting = async (port, session) => {
        const {intent} = request;
        const selected = intent?.restoreVersion, base = intent?.base;
        if (!matchingWritingIntent(session) || intent.emailHeadersDigest != null || request.firstEmailHeaders != null ||
            request.library == null || request.recordPresent !== true || request.content != null ||
            !fileNodeId(selected?.file) || !Number.isSafeInteger(selected.number) || selected.number < 0 ||
            !fileNodeId(base?.version?.file) || !Number.isSafeInteger(base.version.number) || base.version.number < 0 ||
            selected.number === base.version.number || !/^[a-f0-9]{64}$/.test(base.digest) || !/^[a-f0-9]{64}$/.test(intent.submittedDigest)) throw {code: -1};
        const source = async (current, content) => {
            await writingSaveSource(current);
            const loaded = await readLibraryCurrentVersion(current, request.library);
            if (loaded.file !== base.version.file || loaded.number !== base.version.number) throw {code: 409};
            if (content) {
                const historical = await readHistoricalLibrary(current, {id: request.id, library: request.library, version: selected, cursor: request.cursor ?? null});
                if (await writingHash(historical.content) !== intent.submittedDigest) throw {code: 409};
            } else if (!historyContainsVersion(await readLibraryHistory(current, request.library, request.cursor ?? null), selected)) throw {code: 409};
        };
        await source(session, false);
        await actionPermission(port, session);
        let dispatched = false;
        try {
            const current = await authenticate();
            if (current.scope !== session.scope || current.choice !== session.choice) throw {code: 409};
            await source(current, true);
            if (cookie("_account") !== current.choice) throw {code: 409};
            dispatched = true;
            const response = await accountFetch("/backend-api/files/library/files/" + encodeURIComponent(request.library) +
                "/versions/" + encodeURIComponent(String(selected.number)) + "/restore", {method: "POST",
                headers: {...current.headers, "Content-Type": "application/json"},
                body: JSON.stringify({expected_current_version: base.version.number}), signal: AbortSignal.timeout(25000)});
            if (!response.ok) {
                await response.body?.cancel();
                return {acknowledged: false, refused: [400,401,403,404,409,410,412,413,422,429].includes(response.status), dispatched, code: response.status};
            }
            // The version number is a partial receipt, never an invented current content-file identity.
            let restoredNumber = null;
            try {
                const result = await response.json();
                if (Number.isSafeInteger(result?.current_version_number) && result.current_version_number >= 0) restoredNumber = result.current_version_number;
            } catch (_) {}
            return {acknowledged: true, refused: false, dispatched, receipt: null, restoredNumber};
        } catch (failure) { return {acknowledged: false, refused: !dispatched, dispatched, code: Number.isInteger(failure?.code) ? failure.code : 0}; }
    };

    const historyContainsVersion = (page, selected) => page.items.some(row => row.file === selected.file && row.version === selected.number);

    const readHistoricalLibrary = async (session, {id, library, version: selected, cursor}, signal) => {
        if (!fileNodeId(selected?.file) || !Number.isSafeInteger(selected.number) || selected.number < 0) throw {code: -1};
        if (!historyContainsVersion(await readLibraryHistory(session, library, cursor, signal), selected)) throw {code: 409};
        const {content} = await readLibraryFile(session, {id, library, file: selected.file}, signal);
        if (!historyContainsVersion(await readLibraryHistory(session, library, cursor, signal), selected)) throw {code: 409};
        return {historical: true, file: selected.file, version: selected.number, content};
    };

    const readLibraryHistory = async (session, library, cursor, signal) => {
        const current = () => { signal?.throwIfAborted(); if (cookie("_account") !== session.choice) throw {code: 409}; };
        if (cursor != null && (typeof cursor !== "string" || !cursor || cursor.length > 4096)) throw {code: -1};
        current();
        const query = new URLSearchParams({limit: "20"});
        if (cursor != null) query.set("cursor", cursor);
        const page = await json("/backend-api/files/library/files/" + encodeURIComponent(library) + "/versions?" + query, session.headers, signal);
        current();
        if (!Array.isArray(page.items) || page.items.length > 20) throw {code: -2};
        const items = page.items.map(row => {
            if (!fileNodeId(row?.file_id) || !Number.isSafeInteger(row.version_number) || row.version_number < 0 ||
                row.is_current != null && typeof row.is_current !== "boolean") throw {code: -2};
            return {file: row.file_id, version: row.version_number, current: row.is_current === true};
        });
        const next = page.cursor ?? null;
        if (next != null && (typeof next !== "string" || !next || next.length > 4096 || next === cursor || !items.length) ||
            new Set(items.map(row => row.version)).size !== items.length ||
            items.filter(row => row.current).length > 1) throw {code: -2};
        return {items, cursor: next};
    };

    // Current and historical text share the exact same bounded resolver and credential boundaries.
    const readLibraryFile = async (session, {id, library, file, preview = false}, signal) => {
        const current = () => { signal?.throwIfAborted(); if (cookie("_account") !== session.choice) throw {code: 409}; };
        const route = "/backend-api/files/download/" + encodeURIComponent(file) + "?" +
            new URLSearchParams({check_context_scopes_for_conversation_id: id, download_intent: "false"});
        let asset;
        for (let prepare = 0; prepare < 5; prepare++) {
            current(); asset = await json(route, session.headers, signal);
            if (asset.status !== "retry") break;
            if (prepare === 4) throw {code: 425};
            await new Promise(resolve => setTimeout(resolve, 400 * 2 ** prepare));
        }
        if (asset.status === "error" || typeof asset.download_url !== "string") throw {code: asset.error_code === "file_not_found" ? 404 : 410};
        const url = new URL(asset.download_url, origin);
        const match = /^\/(?:api\/library|(?:backend-api\/)?files\/library)\/files\/([^/]+)\/(content|download|content_redirect|download_redirect)$/.exec(url.pathname);
        const libraryPath = match && [library, file].includes(decodeURIComponent(match[1]));
        const local = url.origin === origin && (libraryPath || ["/backend-api/estuary/content", "/backend-api/estuary/public_content/enc",
            "/backend-api/files/library/content_download"].includes(url.pathname));
        const external = url.protocol === "https:" && (url.hostname === "files.oaiusercontent.com" ||
            /^[a-z0-9]+\.blob\.core\.windows\.net$/.test(url.hostname) || /^sdmnt[a-z0-9-]+\.oaiusercontent\.com$/.test(url.hostname));
        if ((!local && !external) || url.username || url.password || url.port || url.hash || asset.download_url.includes("\\")) throw {code: -2};
        if (local && libraryPath && url.pathname.startsWith("/files/")) url.pathname = "/backend-api" + url.pathname;
        current();
        const response = await (local ? accountFetch : storageFetch)(url, {headers: local ? {...session.headers, Accept: "*/*"} : {}, signal});
        if (!response.ok) throw {code: response.status};
        const maximum = preview ? 64 * 1024 : 16 * 1024 * 1024;
        // Fetch decodes content codings before exposing the body; its wire length is not a decoded length.
        const length = response.headers.get("Content-Encoding") ? null : response.headers.get("Content-Length");
        if (length != null && !/^\d+$/.test(length)) throw {code: -2};
        if (!preview && length != null && Number(length) > maximum) throw {code: 413};
        const reader = response.body?.getReader();
        const decoder = new TextDecoder("utf-8", {fatal: true}), chunks = [];
        let bytes = 0, truncated = false;
        if (reader) try {
            while (true) {
                current(); const {done, value} = await reader.read();
                if (done) break;
                const count = Math.min(value.length, maximum - bytes);
                if (!preview && count !== value.length) throw {code: 413};
                bytes += count;
                chunks.push(decoder.decode(value.subarray(0, count), {stream: true}));
                if (count !== value.length) { truncated = true; break; }
            }
            // A bounded preview may end inside a UTF-8 scalar. Keep its valid prefix;
            // only a real EOF must flush/validate the complete decoder state.
            if (!truncated) chunks.push(decoder.decode());
        } finally { await reader.cancel().catch(() => {}); reader.releaseLock(); }
        if (length != null && (truncated ? Number(length) <= bytes : Number(length) !== bytes)) throw {code: -2};
        const content = chunks.join("");
        if (JSON.stringify(content).length > 32 * 1024 * 1024 - 2048) throw {code: 413};
        return {content, truncated};
    };

    const readLibraryCurrentVersion = async (session, library, signal) => {
        const current = () => { signal?.throwIfAborted(); if (cookie("_account") !== session.choice) throw {code: 409}; };
        current();
        const page = await json("/backend-api/files/library/files/" + encodeURIComponent(library) + "/versions?limit=1", session.headers, signal);
        current();
        const rows = Array.isArray(page.items) ? page.items.filter(row => row?.is_current === true) : [];
        if (rows.length !== 1 || !fileNodeId(rows[0].file_id) || !Number.isSafeInteger(rows[0].version_number) || rows[0].version_number < 0) throw {code: -2};
        return {file: rows[0].file_id, number: rows[0].version_number};
    };

    // Called only after the feature-specific message/Library binding has been qualified.
    const readCurrentLibrary = async (session, {id, library, sourceDigest, known, preview = false}, signal) => {
        const version = () => readLibraryCurrentVersion(session, library, signal);
        const same = (a, b) => a?.file === b?.file && a?.number === b?.number;
        const packet = value => ({library, source_digest: sourceDigest, file: value.file, version: value.number, ...(preview ? {preview: true} : {})});
        for (let attempt = 0; attempt < 2; attempt++) {
            const before = await version();
            if (known != null && same(before, known)) return {...packet(before), unchanged: true};
            const {content, truncated} = await readLibraryFile(session, {id, library, file: before.file, preview}, signal);
            const after = await version();
            if (same(before, after)) return {...packet(after), content, ...(preview ? {truncated} : {})};
        }
        throw {code: 409};
    };

    // Native CommonMark qualifies the link; fresh original text + saved overrides bind that decision.
    const generatedFile = async (port, session) => {
        const { id, head, node, message, shared, href, path, sourceDigest, maximum } = request;
        const nodeId = value => typeof value === "string" && /^[A-Za-z0-9_-]{1,192}$/.test(value);
        if (!request.scope || !validSnapshotRequest(id, shared) || !nodeId(head) || !nodeId(node) || !nodeId(message) ||
            typeof href !== "string" || !href.startsWith("sandbox:/") || href.startsWith("sandbox://") || href.length > 8192 ||
            typeof path !== "string" || !/^[a-f0-9]{64}$/.test(sourceDigest) || !Number.isSafeInteger(maximum) || maximum < 1 ||
            decodeURIComponent(href.slice(8)) !== path) throw { code: -1 };
        const stream = streamingPort(port);
        const { end } = stream;
        try {
            const preflight = async () => {
                const { target, messages } = await selectedFileSource(session, end.signal);
                if ((target.author?.role ?? target.role) !== "assistant") throw { code: 409 };
                const candidates = readableSourceParts(target);
                let qualified = false;
                for (const part of candidates) {
                    const text = typeof part === "string" ? part : typeof part?.text === "string" ? part.text : null;
                    if (text === null) continue;
                    const source = await writingSource(text, target.metadata);
                    const destinations = [href, href.replace(/[()]/g, value => "\\" + value)];
                    // Native AST validation is authoritative, including reference-style Markdown links.
                    const mentionsLink = destinations.some(link => [text, ...source.bodies].some(body => body.includes(link)));
                    if (source.digest === sourceDigest && mentionsLink) qualified = true;
                }
                if (!qualified) throw { code: 409 };
                // Only this originating turn, through the source message, can supply path-to-file receipts.
                let reference = {};
                const sourceIndex = messages.indexOf(target);
                let promptIndex = sourceIndex;
                while (promptIndex >= 0 && (messages[promptIndex].author?.role ?? messages[promptIndex].role) !== "user") promptIndex--;
                for (const current of messages.slice(promptIndex + 1, sourceIndex + 1)) {
                    const metadata = current.metadata || {};
                    const receipts = metadata.code_interpreter_file_links || metadata.__internal?.code_interpreter_file_links ||
                        metadata._internal?.code_interpreter_file_links || {};
                    const library = metadata.code_interpreter_library_file_links || metadata.__internal?.code_interpreter_library_file_links || {};
                    for (const [key, value] of Object.entries(receipts)) {
                        let decoded;
                        try { decoded = decodeURIComponent(key); } catch (_) { continue; }
                        if (decoded === path && typeof value === "string" && /^[A-Za-z0-9_-]{1,192}$/.test(value))
                            reference = { file_id: value, ...(key !== path && typeof library[key] === "string" ? {codex_library_receipt_path: key} : {}) };
                    }
                    const references = Array.isArray(metadata.content_references) ? metadata.content_references : [];
                    for (const file of references) if (file?.type === "file" && file.sandbox_path === path &&
                        typeof file.file_id === "string" && /^[A-Za-z0-9_-]{1,192}$/.test(file.file_id)) reference = {file_id: file.file_id};
                }
                if (cookie("_account") !== session.choice) throw { code: 409 };
                return reference;
            };
            const reference = await preflight();
            let route;
            if (typeof reference.file_id === "string" && /^[A-Za-z0-9_-]{1,192}$/.test(reference.file_id)) {
                const file = encodeURIComponent(reference.file_id);
                route = request.post != null ? "/backend-api/files/download/" + file + "?" + new URLSearchParams({post_id: request.post, download_intent: request.preview === true ? "false" : "true"})
                    : shared ? "/backend-api/share/" + id + "/file/" + file : "/backend-api/files/download/" + file + "?" +
                    new URLSearchParams({ conversation_id: id, download_intent: request.preview === true ? "false" : "true" });
            } else {
                if (request.post != null) throw {code: 415}; // No qualified post-scoped sandbox-path contract.
                route = shared ? "/backend-api/share/" + id + "/file_from_message/" + encodeURIComponent(message) + "?" +
                    new URLSearchParams({ file_path: path }) : "/backend-api/conversation/" + id + "/interpreter/download?" +
                    new URLSearchParams({ message_id: message, sandbox_path: reference.codex_library_receipt_path || path, download_intent: request.preview === true ? "false" : "true" });
            }
            await transferOriginalFile(port, session, stream, route, maximum);
        } finally { end.abort(); }
    };

    const receiveFileParts = (port, session, end) => new Promise((resolve, reject) => {
        const received = [];
        let total = 0;
        const cancel = () => reject({ code: 0 });
        if (end.signal.aborted) return cancel();
        end.signal.addEventListener("abort", cancel, { once: true });
        port.onmessage = event => {
            if (event.data === "X") {
                end.abort();
            } else if (cookie("_account") !== session.choice) {
                reject({ code: 409 });
            } else if (event.data === "D" && total === request.length) {
                end.signal.removeEventListener("abort", cancel);
                port.onmessage = event => { if (event.data === "X") end.abort(); };
                resolve(received);
            } else if (event.data instanceof ArrayBuffer && event.data.byteLength > 0 &&
                event.data.byteLength <= 65536 && total + event.data.byteLength <= request.length) {
                received.push(event.data);
                total += event.data.byteLength;
                port.postMessage("A");
            } else {
                reject({ code: -2 });
            }
        };
        port.postMessage("B" + session.scope);
    });

    const transcribe = async (port, session) => {
        if (!request.scope || !Number.isSafeInteger(request.length) || request.length < 1 || request.length > 2_000_000 ||
            !Number.isSafeInteger(request.duration) || request.duration < 250 || request.duration > 300_000 ||
            !uuid.test(request.sessionId) || !uuid.test(request.attemptId) ||
            (request.id ? !uuid.test(request.id) || !uuid.test(request.parent) : request.parent)) throw { code: -1 };
        const end = new AbortController();
        const timeout = setTimeout(() => end.abort(), 45_000);
        try {
            const parts = await receiveFileParts(port, session, end);
            if (cookie("_account") !== session.choice) throw { code: 409 };
            const body = new FormData();
            body.append("file", new Blob(parts, { type: "audio/mp4" }), "dictation.m4a");
            body.append("dictation_session_id", request.sessionId);
            body.append("attempt_id", request.attemptId);
            body.append("duration_ms", String(request.duration));
            if (request.id) {
                body.append("conversation_id", request.id);
                body.append("parent_message_id", request.parent);
            }
            const response = await accountFetch("/backend-api/transcribe", {
                ...sessionRequest, headers: session.headers, method: "POST", body, signal: end.signal,
            });
            if (!response.ok) {
                await response.body?.cancel();
                throw { code: response.status };
            }
            if (!(response.headers.get("Content-Type") || "").includes("application/json")) throw { code: -2 };
            const payload = await response.json();
            if (cookie("_account") !== session.choice) throw { code: 409 };
            if (typeof payload.text !== "string" || payload.text.length > 64_000) throw { code: -2 };
            return { text: payload.text };
        } finally {
            clearTimeout(timeout);
            end.abort();
        }
    };

    const libraryIdPattern = /^[a-z0-9_-]{1,192}$/i;
    const uploadLimit = 20 * 1024 * 1024;
    const libraryUploadType = "codex_library_upload";
    const storageDestination = raw => {
        const url = new URL(raw, origin);
        if (url.protocol !== "https:" || url.username || url.password || url.port || url.hash) throw { code: -2 };
        const keys = new Set([...url.searchParams.keys()].map(key => key.toLowerCase()));
        const azureHost = /^[a-z0-9]+\.blob\.core\.windows\.net$/.test(url.hostname) ||
            /^sdmnt[a-z0-9-]+\.oaiusercontent\.com$/.test(url.hostname);
        const azure = azureHost && keys.has("sig");
        const aws = /(?:^|\.)s3(?:[.-][a-z0-9-]+)?\.amazonaws\.com$/.test(url.hostname) &&
            keys.has("x-amz-signature");
        if (!azure && !aws) throw { code: -2, reason: "storage_host_" + url.hostname.split(".").slice(-3).join("_").slice(0,70) };
        return { url, azure };
    };

    const libraryDestination = raw => {
        const target = new URL(raw, origin);
        if (target.origin === origin &&
            ["/backend-api/estuary/upload_content_bytes", "/estuary/upload_content_bytes"].includes(target.pathname)) {
            const signed = target.searchParams.get("upload_url");
            storageDestination(signed);
            return { signed, proxy: "/backend-api/estuary/upload_content_bytes" };
        }
        return storageDestination(raw);
    };

    const putLibraryBytes = async (session, destination, requiredHeaders, blob, signal) => {
        let response;
        if (destination.proxy) {
            const form = new FormData();
            form.append("file", blob, request.name);
            form.append("upload_url", destination.signed);
            response = await accountFetch(destination.proxy, {
                ...sessionRequest, method: "POST", headers: session.headers, body: form, signal,
            });
        } else {
            const { url, azure } = destination;
            const headers = new Headers({ "Content-Type": request.mime });
            if (azure) {
                headers.set("x-ms-blob-type", "BlockBlob");
                headers.set("x-ms-version", "2020-04-08");
                headers.set("x-ms-blob-content-type", request.mime);
            }
            for (const [name, value] of Object.entries(requiredHeaders ?? {})) {
                if (!/^(content-type|content-md5|x-ms-(blob-type|version|blob-content-type|content-crc64)|x-amz-(content-sha256|checksum-[a-z0-9]+))$/i.test(name) ||
                    typeof value !== "string") throw { code: -2 };
                headers.set(name, value);
            }
            response = await storageFetch(url, {
                method: "PUT", credentials: "omit", cache: "no-store", redirect: "error", headers, body: blob, signal,
            });
        }
        await response.body?.cancel();
        if (!response.ok) throw { code: response.status };
        if (cookie("_account") !== session.choice) throw { code: 409 };
    };

    const readLibraryProcessing = async (session, fields, fileId, signal, reportNode) => {
        if (cookie("_account") !== session.choice) throw { code: 409 };
        const response = await accountFetch("/backend-api/files/process_upload_stream", {
            ...sessionRequest, method: "POST", headers: { ...session.headers, "Content-Type": "application/json" },
            body: JSON.stringify({ ...fields, file_id: fileId, index_for_retrieval: true, metadata: { store_in_library: true } }),
            signal,
        });
        if (!response.ok || !response.body) throw { code: response.ok ? -2 : response.status };
        const reader = response.body.getReader();
        const decoder = new TextDecoder();
        let buffer = "";
        let node;
        const consume = line => {
            if (!line.trim()) return false;
            if (line.length > 65_536 || cookie("_account") !== session.choice) throw { code: -2 };
            const event = JSON.parse(line);
            if (!event || typeof event.event !== "string") throw { code: -2 };
            if (event.file_id && event.file_id !== fileId) throw { code: -2 };
            if (/\.(error|cancelled|failed)$/.test(event.event) || event.extra?.library_persistence_result === "temporary") {
                throw { code: -4 };
            }
            if (event.file_id !== fileId) return false;
            const observed = event.extra?.metadata_object_id;
            if (typeof observed === "string" && libraryIdPattern.test(observed) && node !== observed) {
                if (node) throw { code: -2 };
                node = observed;
                reportNode(node);
            }
            return event.event === "file.processing.completed";
        };
        try {
            while (true) {
                const chunk = await reader.read();
                buffer += decoder.decode(chunk.value, { stream: !chunk.done });
                for (let lineEnd; (lineEnd = buffer.indexOf("\n")) >= 0;) {
                    if (consume(buffer.slice(0, lineEnd))) return node;
                    buffer = buffer.slice(lineEnd + 1);
                }
                if (buffer.length > 65_536) throw { code: -2 };
                if (chunk.done) {
                    if (consume(buffer)) return node;
                    throw { code: -4 };
                }
            }
        } finally {
            await reader.cancel().catch(() => {});
        }
    };

    const libraryPermission = (port, end, announced, expected) => new Promise((resolve, reject) => {
        const signal = end.signal;
        const abort = () => { cleanup(); reject({ code: 0 }); };
        const cleanup = () => {
            signal.removeEventListener("abort", abort);
            port.onmessage = event => { if (event.data === "X") end.abort(); };
        };
        port.onmessage = event => {
            cleanup();
            if (event.data === expected && !signal.aborted) resolve();
            else reject({ code: event.data === "X" ? 0 : -2 });
        };
        signal.addEventListener("abort", abort, { once: true });
        if (signal.aborted) abort(); else port.postMessage(announced);
    });

    // Signed locations stay in first-party, app-private browser storage. No bytes are stored here.
    const libraryCheckpoint = async session => {
        const key = session.scope + ":" + request.uploadId;
        const identity = JSON.stringify([session.scope, request.id ?? null, request.parent ?? null,
            request.uploadId, request.digest, request.name, request.mime, request.length]);
        let db;
        try {
            db = await new Promise((resolve, reject) => {
                const open = indexedDB.open("chud-upload-recovery-v1", 1);
                open.onupgradeneeded = () => open.result.createObjectStore("uploads", { keyPath: "key" }).createIndex("scope", "scope");
                open.onsuccess = () => resolve(open.result);
                open.onerror = open.onblocked = () => reject({ code: -9 });
            });
            const transaction = action => new Promise((resolve, reject) => {
                let result, failure;
                const tx = db.transaction("uploads", "readwrite", { durability: "strict" });
                tx.oncomplete = () => resolve(result);
                tx.onabort = () => reject(failure || { code: -9 });
                const apply = fn => { try { fn(); } catch (error) { failure = error; tx.abort(); } };
                apply(() => action(tx.objectStore("uploads"), value => { result = value; }, apply));
            });
            let entry = await transaction((store, result, apply) => {
                const read = store.index("scope").getAll(session.scope);
                read.onsuccess = () => apply(() => {
                    const current = read.result.filter(row => {
                        const expired = !Number.isFinite(row.created) || Date.now() - row.created > 86_400_000 || row.created > Date.now() + 60_000;
                        if (expired) store.delete(row.key);
                        return !expired;
                    });
                    let row = current.find(row => row.key === key);
                    if (row && (row.identity !== identity || !Number.isSafeInteger(row.revision) ||
                        !["preflight", "refused", "allocation_unknown", "allocated", "bytes_written", "processing_unknown"].includes(row.phase) ||
                        row.slot && !libraryIdPattern.test(row.slot.file_id) || request.fileId && row.slot?.file_id !== request.fileId)) throw { code: 409 };
                    if (!row && !request.resume) {
                        if (current.length >= 16) throw { code: -9 };
                        row = { key, scope: session.scope, identity, created: Date.now(), revision: 0, phase: "preflight" };
                        store.put(row);
                    }
                    result(row ?? null);
                });
            });
            return {
                get entry() { return entry; },
                async save(slot, phase) {
                    entry = await transaction((store, result, apply) => {
                        const read = store.get(key);
                        read.onsuccess = () => apply(() => {
                            if (!entry || read.result?.revision !== entry.revision) throw { code: 409 };
                            const next = { ...entry, phase, revision: entry.revision + 1,
                                slot: slot ? {file_id: slot.file_id, upload_url: slot.upload_url, upload_headers: slot.upload_headers} : null };
                            if (JSON.stringify(next).length > 98304) throw { code: -9 };
                            store.put(next); result(next);
                        });
                    });
                },
                async remove() {
                    await transaction((store, result, apply) => {
                        const read = store.get(key);
                        read.onsuccess = () => apply(() => {
                            if (read.result?.revision !== entry?.revision) throw { code: 409 };
                            store.delete(key); result(null);
                        });
                    });
                },
                close() { db.close(); },
            };
        } catch (error) {
            db?.close();
            throw { code: error?.code ?? -9, reason: "upload_checkpoint_unavailable" };
        }
    };

    const libraryUpload = async (port, session) => {
        const { name, mime, length, id, parent } = request;
        if (!request.scope || typeof name !== "string" || !name.trim() || name.length > 255 ||
            /[\u0000-\u001f\u007f/\\]/.test(name) || typeof mime !== "string" ||
            !/^[a-z0-9][a-z0-9!#$&^_.+-]{0,62}\/[a-z0-9][a-z0-9!#$&^_.+-]{0,126}$/i.test(mime) ||
            !Number.isSafeInteger(length) || length < 1 || length > uploadLimit ||
            !uuid.test(request.uploadId) || !/^[a-f0-9]{64}$/.test(request.digest) || typeof request.resume !== "boolean" ||
            request.fileId != null && (!request.resume || !libraryIdPattern.test(request.fileId)) ||
            (id ? !uuid.test(id) || !uuid.test(parent) : parent)) throw { code: -1 };
        const end = new AbortController();
        const timeout = setTimeout(() => end.abort(), 150_000);
        let stage = "preflight";
        let allocationIssued = false;
        let allocatedSlot = false;
        let recovery;
        port.onmessage = event => { if (event.data === "X") end.abort(); };
        try {
            if (id) {
                const thread = await json("/backend-api/conversation/" + encodeURIComponent(id), session.headers, end.signal);
                if ((thread.conversation_id || thread.id) !== id || !Object.hasOwn(thread.mapping || {}, parent)) throw { code: 409 };
            }
            if (cookie("_account") !== session.choice) throw { code: 409 };
            recovery = await libraryCheckpoint(session);
            let slot = recovery.entry?.slot;
            allocatedSlot = !!slot;
            if (!slot && (request.resume || recovery.entry?.phase === "allocation_unknown")) throw { code: -9, reason: "upload_resume_unavailable" };
            if (recovery.entry?.phase === "processing_unknown") throw { code: -9, reason: "processing_receipt_pending" };
            await libraryPermission(port, end, "R" + session.scope, "P");
            if (cookie("_account") !== session.choice) throw { code: 409 };
            const fields = {
                file_name: name, mime_type: mime, use_case: "my_files", entry_surface: libraryUploadType,
                upload_source: libraryUploadType, library_persistence_mode: "required",
            };
            stage = "allocation";
            if (!slot) {
                await recovery.save(null, "allocation_unknown");
                allocationIssued = true;
                const response = await accountFetch("/backend-api/files", {
                    ...sessionRequest, method: "POST", headers: { ...session.headers, "Content-Type": "application/json" },
                    body: JSON.stringify({ ...fields, file_size: length, store_in_library: true, reset_rate_limits: false,
                        supports_direct_azure_multipart: false, timezone_offset_min: new Date().getTimezoneOffset() }),
                    signal: end.signal,
                });
                if (!response.ok) throw { code: response.status,
                    refused: [400, 401, 403, 404, 413, 415, 422, 429].includes(response.status) };
                slot = await response.json();
                if (cookie("_account") !== session.choice) throw { code: 409 };
                if (!slot || typeof slot !== "object") throw { code: -2, reason: "invalid_allocation_response" };
                const allocated = typeof slot.file_id === "string" && libraryIdPattern.test(slot.file_id);
                allocatedSlot = allocated;
                let checkpointFailed = false;
                if (allocated && slot.status !== "error") {
                    try { await recovery.save(slot, "allocated"); } catch { checkpointFailed = true; }
                }
                if (allocated) await libraryPermission(port, end, "F" + slot.file_id, "Q");
                if (slot.status === "error") throw { code: -8, refused: !allocated, reason: slot.error_code };
                if (!allocated) throw { code: -2, reason: "missing_or_invalid_file_id" };
                if (checkpointFailed) throw { code: -9, reason: "upload_checkpoint_unavailable" };
            } else {
                await libraryPermission(port, end, "F" + slot.file_id, "Q");
            }
            stage = "destination";
            if (typeof slot.upload_url !== "string" || !slot.upload_url) throw { code: -2, reason: "missing_upload_url" };
            if (recovery.entry?.phase !== "bytes_written") {
                const destination = libraryDestination(slot.upload_url);
                const parts = await receiveFileParts(port, session, end);
                if (cookie("_account") !== session.choice) throw { code: 409 };
                stage = "transfer";
                await putLibraryBytes(session, destination, slot.upload_headers, new Blob(parts, { type: mime }), end.signal);
                await recovery.save(slot, "bytes_written");
            } else {
                // Drain the authenticated staged body before processing; no second storage PUT.
                await receiveFileParts(port, session, end);
            }
            stage = "processing";
            await recovery.save(slot, "processing_unknown");
            const node = await readLibraryProcessing(session, fields, slot.file_id, end.signal, id => port.postMessage("L" + id));
            await recovery.remove();
            return { file_id: slot.file_id, library_id: node ?? null };
        } catch (error) {
            if (error?.refused === true && !allocatedSlot) {
                try { await recovery?.save(null, "refused"); } catch { }
            }
            const reason = typeof error?.reason === "string" && /^[a-z0-9_]{1,96}$/.test(error.reason) ? error.reason : null;
            throw { uploadProblem: { stage, code: Number.isInteger(error?.code) ? error.code : 0, reason,
                refused: !allocatedSlot && !request.resume && (!allocationIssued || error?.refused === true) } };
        } finally {
            clearTimeout(timeout);
            end.abort();
            recovery?.close();
        }
    };

    const sendPacket = (port, scope, payload) => {
        const wire = JSON.stringify({ scope, payload });
        for (let index = 0; index < wire.length;) {
            let end = Math.min(index + 24576, wire.length);
            if (end < wire.length && /[\uD800-\uDBFF]/.test(wire[end - 1])) end--;
            port.postMessage("C" + wire.slice(index, end));
            index = end;
        }
        port.postMessage("D");
    };

    const actionPermission = async (port, session) => {
        await new Promise((resolve, reject) => {
            const timer = setTimeout(() => reject({code: 0}), 30000);
            port.onmessage = message => {
                if (message.data !== "P" && message.data !== "X") return;
                clearTimeout(timer); port.onmessage = null;
                if (message.data === "P") resolve(); else reject({code: 0});
            };
            port.postMessage("R" + JSON.stringify({scope: session.scope, operation: request.operation}));
        });
    };

    const readDot = async (session, signal) => {
        const read = async path => {
            if (cookie("_account") !== session.choice) throw {code: 409};
            const value = await json(path, session.headers, signal);
            if (cookie("_account") !== session.choice) throw {code: 409};
            return value;
        };
        const profile = (await read("/backend-api/tbo/primary"))?.profile;
        if (!profile || typeof profile.id !== "string" || !/^[A-Za-z0-9][A-Za-z0-9_-]{0,63}~[A-Za-z0-9][A-Za-z0-9_-]{0,63}$/.test(profile.id) ||
            typeof profile.active_root_thread_id !== "string" || !/^[0-9A-Fa-f-]{8,64}$/.test(profile.active_root_thread_id)) throw {code: -2};
        if (profile.id.split("~")[0].toLowerCase() !== session.workspace.toLowerCase()) throw {code: 412};
        const record = await read("/backend-api/tbo/by-thread/" + encodeURIComponent(profile.active_root_thread_id));
        if (record?.id !== profile.id || typeof record.is_paused !== "boolean" || typeof record.messaging_room_id !== "string" ||
            !/^[A-Za-z0-9][A-Za-z0-9_-]{0,127}$/.test(record.messaging_room_id)) throw {code: -2};
        const room = await read("/backend-api/messaging/rooms/" + encodeURIComponent(record.messaging_room_id));
        if (typeof room?.creator_account_user_id !== "string" || !room.creator_account_user_id || room.creator_account_user_id.length > 512 ||
            (room.id != null && room.id !== record.messaging_room_id)) throw {code: -2};
        return {profile, record, room};
    };
    const dotMessageSource = async (session, target, signal, writing = false) => {
        if (!request.scope || !target || typeof target.dot !== "string" || typeof target.room !== "string" || typeof target.owner !== "string") throw {code: -1};
        const data = await readDot(session, signal);
        if (data.profile.id !== target.dot || data.record.messaging_room_id !== target.room || data.room.creator_account_user_id !== target.owner) throw {code: 412};
        if (writing && (data.record.is_paused || data.room.type !== "DM" || data.room.app_source !== "chatgpt:messaging" || data.room.aeon_id !== target.dot)) throw {code: 403};
        return data;
    };
    const providerRuntime = async session => {
        const runtimePath = () => [...document.querySelectorAll("link[href]")].map(link => link.getAttribute("href"))
            .concat(typeof performance === "undefined" ? [] : performance.getEntriesByType("resource").map(entry => entry.name))
            .find(value => {try {const url = new URL(value, origin); return url.origin === origin && !url.search && !url.hash &&
                /^\/cdn\/(?:assets\/startup-v2\/optimized\/assets\/)?633146\.[a-f0-9]+\.js$/.test(url.pathname);} catch {return false;}});
        let path;
        for (let attempt = 0; attempt < 25 && !path; attempt++) {
            if (cookie("_account") !== session.choice) throw {code: 409};
            path = runtimePath();
            if (!path) await new Promise(resolve => setTimeout(resolve, 500));
        }
        if (!path) throw {code: 415};
        const {__webpack_require__: runtime} = await import(new URL(path, origin).href);
        await runtime.e(405789);
        const token = runtime("OWtl").a;
        let chain;
        for (let attempt = 0; attempt < 25 && !chain; attempt++) {
            if (cookie("_account") !== session.choice) throw {code: 409};
            for (const element of document.querySelectorAll("*")) {
                const key = Object.keys(element).find(key => key.startsWith("__reactFiber$"));
                for (let fiber = key ? element[key] : null, depth = 0; fiber && depth < 150; fiber = fiber.return, depth++) {
                    const value = fiber.memoizedProps?.value;
                    if (value instanceof Map && value.get(token.id)?.token === token) {chain = value; break;}
                }
                if (chain) break;
            }
            if (!chain) await new Promise(resolve => setTimeout(resolve, 500));
        }
        if (!chain) throw {code: 415};
        const scope = runtime("kCjN").a(token, chain, chain.get(token.id)), atoms = runtime("SPnB");
        let hydrated = false;
        for (let attempt = 0; attempt < 25 && !hydrated; attempt++) {
            if (cookie("_account") !== session.choice) throw {code: 409};
            hydrated = [scope.get(atoms.f), scope.get(atoms.k)].every(value => typeof value === "string" && value.length > 0);
            if (!hydrated) await new Promise(resolve => setTimeout(resolve, 500));
        }
        if (!hydrated) throw {code: 503};
        const assertCurrent = () => {
            if (cookie("_account") !== session.choice || scope.get(atoms.f) !== session.workspace || scope.get(atoms.k) !== session.userId) throw {code: 409};
        };
        assertCurrent();
        const account = scope.get(atoms.e);
        const sender = account?.status === "loaded" && account.structure === "personal" ? session.userId : scope.get(atoms.h);
        const Request = runtime("Kwur").Request;
        // The observed browser path obtains integrity through the provider's own helper.
        if (runtime("Kwur").e()) throw {code: 415};
        return {runtime, Request, sender, scope, assertCurrent};
    };
    const temporaryChatPersonalization = async session => {
        if (!request.scope) throw {code: -1};
        const client = await providerRuntime(session);
        const offered = client.runtime("PP3M"), flags = client.runtime("OMIV");
        const expected = JSON.stringify([session.userId, session.workspace]);
        for (let attempt = 0; attempt < 25; attempt++) {
            client.assertCurrent();
            const key = client.scope.get(offered.f), loading = client.scope.get(flags.i), engine = client.scope.get(flags.g);
            if (key != null && key !== expected) throw {code: 409};
            if (key === expected && loading === false && engine != null) {
                if (typeof engine.getLayer !== "function" || typeof engine.getFeatureGate !== "function") throw {code: 415};
                const layer = engine.getLayer("2590740961");
                if (typeof layer?.get !== "function") throw {code: 415};
                const structure = client.scope.get(client.runtime("SPnB").n)?.accountStructure;
                const available = ["personal", "workspace"].includes(structure) &&
                    engine.getFeatureGate("2958953032")?.value === true && layer.get("enabled", false) === true;
                let personalized = false;
                if (available) {
                    // Rebuild the provider's account-scoped persisted default without relying on
                    // a web component having mounted its reactive personalization controls.
                    const saved = client.runtime("kpIY").k("chatgpt-temporary-chat-personalization-v1", {});
                    if (!saved || typeof saved !== "object" || Array.isArray(saved)) throw {code: 415};
                    const preference = Object.hasOwn(saved, expected) ? saved[expected] : undefined;
                    if (preference != null && typeof preference !== "boolean") throw {code: 415};
                    personalized = preference ?? (layer.get("default_personalized", false) === true);
                }
                client.assertCurrent();
                return {personalization_available: available, default_personalized: personalized};
            }
            await new Promise(resolve => setTimeout(resolve, 500));
        }
        throw {code: 503};
    };
    const saveTemporaryChat = async (port, session) => {
        const intent = request.intent, target = intent?.target;
        if (!request.scope || intent?.scope !== session.scope || !uuid.test(request.operation) || intent.operation !== request.operation ||
            !target || !uuid.test(target.conversation) || typeof target.head !== "string" || !target.head || target.head.length > 256 ||
            !/^[a-f0-9]{64}$/.test(target.prefix) || !Number.isSafeInteger(target.count) || target.count < 1) throw {code: -1};
        const client = await providerRuntime(session);
        const options = {expectedIdentity: {accountId: session.workspace, userId: session.userId}, assertRequestCurrent: client.assertCurrent,
            parameters: {path: {conversation_id: target.conversation}}, retry: false};
        const snapshot = async () => {
            client.assertCurrent();
            const graph = await client.Request.safeGet("/conversation/{conversation_id}", {...options, signal: AbortSignal.timeout(25000)});
            client.assertCurrent();
            if (!graph || graph.conversation_id != null && graph.conversation_id !== target.conversation ||
                graph.id != null && graph.id !== target.conversation || (graph.conversation_id ?? graph.id) !== target.conversation ||
                graph.is_temporary_chat !== true || graph.is_archived === true || !graph.mapping) throw {code: 412};
            let cursor = target.head, digest = "temporary-save-v1", total = 0;
            const seen = new Set();
            while (cursor != null) {
                if (typeof cursor !== "string" || seen.has(cursor) || seen.size >= 10000) throw {code: 412};
                seen.add(cursor);
                const node = graph.mapping[cursor];
                if (!node || node.id != null && node.id !== cursor) throw {code: 412};
                const text = JSON.stringify([cursor, node.parent ?? null, node.message ?? null], (_, value) =>
                    value && !Array.isArray(value) && typeof value === "object" ?
                        Object.fromEntries(Object.keys(value).sort().map(key => [key, value[key]])) : value);
                total += text.length;
                if (total > 32 * 1024 * 1024) throw {code: 413};
                digest = await writingHash(digest + "\u0000" + text);
                cursor = node.parent;
            }
            const status = await client.Request.safeGet("/conversation/{conversation_id}/stream_status", {...options, signal: AbortSignal.timeout(25000)});
            client.assertCurrent();
            if (!["COMPLETE", "FAILURE"].includes(status?.status)) throw {code: 412};
            return digest;
        };
        const original = await snapshot();
        await actionPermission(port, session);
        let dispatched = false;
        try {
            if (await snapshot() !== original) throw {code: 412};
            client.assertCurrent();
            dispatched = true;
            const value = await client.Request.safePost("/conversation/{conversation_id}/save", {...options,
                signal: AbortSignal.timeout(25000), requestBody: {selected_leaf_id: target.head}});
            client.assertCurrent();
            return {conversation: typeof value?.conversation_id === "string" && uuid.test(value.conversation_id) ? value.conversation_id : null,
                refused: false, dispatched};
        } catch (failure) {
            client.assertCurrent();
            const rejected = failure instanceof client.runtime("GDNt").a && failure.errorKind !== "network" &&
                [400,401,403,404,409,412,422,429].includes(failure.status);
            return {conversation: null, refused: !dispatched || rejected, dispatched};
        }
    };
    const conversationDeleteOptions = async session => {
        if (!request.scope) throw {code: -1};
        const client = await providerRuntime(session);
        const available = client.scope.get(client.runtime("OMIV").e, client.runtime("xT9G").a);
        client.assertCurrent();
        if (typeof available !== "boolean") throw {code: 415};
        return {delete_files_available: available};
    };
    const deleteConversation = async (port, session) => {
        const intent = request.intent;
        if (!request.scope || intent?.scope !== session.scope || !uuid.test(request.operation) || intent.operation !== request.operation ||
            !uuid.test(intent.id) || typeof intent.deleteFiles !== "boolean") throw {code: -1};
        const client = await providerRuntime(session);
        const check = () => {
            client.assertCurrent();
            if (intent.deleteFiles && client.scope.get(client.runtime("OMIV").e, client.runtime("xT9G").a) !== true) throw {code: 412};
        };
        check();
        await actionPermission(port, session);
        let dispatched = false;
        try {
            check();
            dispatched = true;
            await client.Request.safeDelete("/conversation/id/{conversation_id}", {
                expectedIdentity: {accountId: session.workspace, userId: session.userId}, assertRequestCurrent: check,
                parameters: {path: {conversation_id: intent.id}, ...(intent.deleteFiles ?
                    {query: {delete_generated_artifacts: true, delete_uploaded_artifacts: true}} : {})},
                retry: false, signal: AbortSignal.timeout(25000), isExpectedError: client.runtime("AOHi").k,
            });
            client.assertCurrent();
            return {id: intent.id, outcome: "deleted", dispatched};
        } catch (failure) {
            client.assertCurrent();
            if (dispatched && client.runtime("AOHi").k(failure)) return {id: intent.id, outcome: "deleted", dispatched};
            const rejected = failure instanceof client.runtime("GDNt").a && failure.errorKind !== "network" &&
                [400,401,403,404,412,422,429].includes(failure.status);
            return {id: intent.id, outcome: !dispatched || rejected ? "refused" : "unknown", dispatched};
        }
    };
    const conversationDeletion = async session => {
        if (!request.scope || !uuid.test(request.id)) throw {code: -1};
        const client = await providerRuntime(session);
        try {
            const graph = await client.Request.safeGet("/conversation/{conversation_id}", {
                expectedIdentity: {accountId: session.workspace, userId: session.userId}, assertRequestCurrent: client.assertCurrent,
                parameters: {path: {conversation_id: request.id}}, retry: false, signal: AbortSignal.timeout(25000),
                isExpectedError: client.runtime("AOHi").k,
            });
            client.assertCurrent();
            if (!graph || graph.conversation_id == null && graph.id == null ||
                graph.conversation_id != null && graph.conversation_id !== request.id || graph.id != null && graph.id !== request.id) throw {code: -2};
            return {id: request.id, state: "present"};
        } catch (failure) {
            client.assertCurrent();
            if (client.runtime("AOHi").k(failure)) return {id: request.id, state: "deleted"};
            // A generic missing/denied graph does not prove deletion or file cleanup.
            throw {code: Number.isInteger(failure?.status) ? failure.status : Number.isInteger(failure?.code) ? failure.code : 0};
        }
    };
    const sendDotMessage = async (port, session) => {
        if (!uuid.test(request.operation) || typeof request.text !== "string" || !request.text.trim() || request.text.length > 512 * 1024) throw {code: -1};
        await dotMessageSource(session, request.target, undefined, true);
        const client = await providerRuntime(session);
        if (client.sender !== request.target.owner) throw {code: 403};
        const integrity = await client.runtime("T5JX").a("calpico_send_message", {timeoutMs: 5000});
        client.assertCurrent();
        await actionPermission(port, session);
        try {
            await dotMessageSource(session, request.target, undefined, true);
            client.assertCurrent();
            const reply = await client.Request.safePost("/messaging/rooms/{room_id}/messages", {
                expectedIdentity: {accountId: session.workspace, userId: session.userId}, assertRequestCurrent: client.assertCurrent,
                additionalHeaders: {...integrity, "Chatgpt-Account-Id": session.workspace, "x-openai-client-time-zone": Intl.DateTimeFormat().resolvedOptions().timeZone},
                parameters: {path: {room_id: request.target.room}}, retry: false, signal: AbortSignal.timeout(25000),
                requestBody: {content: {text: request.text}, request_id: request.operation, idempotency_token: request.operation, timezone_offset_min: new Date().getTimezoneOffset()},
            });
            client.assertCurrent();
            const id = reply?.id;
            return {refused: false, message: typeof id === "string" && id && id.length <= 512 ? id : null};
        } catch (failure) {
            // After permission any unqualified failure is uncertain. Never infer backend deduplication from its parameter name.
            const status = failure?.status ?? failure?.responseStatus;
            const FetchError = client.runtime("GDNt").a;
            const refused = typeof FetchError === "function" && failure instanceof FetchError && failure.errorKind !== "network" &&
                Number.isInteger(status) && status >= 400 && status < 500 && status !== 408;
            return {refused, code: Number.isInteger(status) ? status : 0};
        }
    };
    const readDotDelivery = async (session, signal) => {
        if (!uuid.test(request.operation) || typeof request.text !== "string" || request.text.length > 512 * 1024 ||
            request.receipt != null && (typeof request.receipt !== "string" || !request.receipt || request.receipt.length > 512)) throw {code: -1};
        await dotMessageSource(session, request.target, signal);
        let before;
        const cursors = new Set(), base = "/backend-api/messaging/rooms/" + encodeURIComponent(request.target.room) + "/messages?";
        for (let page = 0; page < (request.receipt ? 1 : 4); page++) {
            const result = await json(base + new URLSearchParams({limit: "32", ...(request.receipt ? {around: request.receipt} : before ? {before} : {})}), session.headers, signal);
            if (cookie("_account") !== session.choice) throw {code: 409};
            if (!Array.isArray(result.items) || result.items.length > 32) throw {code: -2};
            const found = result.items.filter(row => row?.request_id === request.operation);
            if (found.length > 1) throw {code: -2};
            if (found.length) return {target: request.target, message: found[0]};
            if (request.receipt || !result.items.length) break;
            before = result.prev_cursor ?? result.items[0]?.id;
            if (typeof before !== "string" || !before || before.length > 512 || cursors.has(before)) break;
            cursors.add(before);
        }
        return {target: request.target, message: null};
    };

    const sourceRecord = value => {
        if (!value || typeof value.id !== "string" || !/^[A-Za-z0-9_-]{1,256}$/.test(value.id) ||
            typeof value.conversation_id !== "string" || !uuid.test(value.conversation_id) ||
            typeof value.message_id !== "string" || !value.message_id || value.message_id.length > 256 ||
            typeof value.title !== "string") throw {code: -2};
        return {id: value.id, conversation_id: value.conversation_id, message_id: value.message_id, title: value.title};
    };
    const sourcePage = payload => {
        if (!Array.isArray(payload?.items)) throw {code: -2};
        const cursor = payload.cursor;
        if (cursor != null && (typeof cursor !== "string" || !cursor || cursor.length > 4096)) throw {code: -2};
        return {items: payload.items.map(sourceRecord), cursor};
    };
    const readProjectSources = async (session, project, signal) => {
        const all = new Map(), cursors = new Set();
        let cursor;
        do {
            const query = new URLSearchParams({limit: "100"});
            if (cursor != null) query.set("cursor", cursor);
            const page = sourcePage(await json("/backend-api/projects/" + encodeURIComponent(project) + "/saves?" + query, session.headers, signal));
            if (cookie("_account") !== session.choice) throw {code: 409};
            for (const item of page.items) {
                const old = all.get(item.id);
                if (old && (old.conversation_id !== item.conversation_id || old.message_id !== item.message_id)) throw {code: 409};
                all.set(item.id, item);
            }
            cursor = page.cursor;
            if (cursor != null && cursors.has(cursor)) throw {code: -2};
            if (cursor != null) cursors.add(cursor);
        } while (cursor != null);
        return [...all.values()];
    };
    const stableActionValue = value => JSON.stringify((function sort(v) {
        if (Array.isArray(v)) return v.map(sort);
        if (v && typeof v === "object") return Object.fromEntries(Object.keys(v).sort().map(key => [key, sort(v[key])]));
        return v;
    })(value));
    const verifyReplyTarget = async (session, target, signal, saving) => {
        const graph = await conversationDetails("/backend-api/conversation/" + encodeURIComponent(target.conversation), target.conversation, session);
        if ((graph.gizmo_id ?? null) !== (target.project ?? null)) throw {code: 409};
        const seen = new Set(); let cursor = target.head;
        while (cursor != null && !seen.has(cursor)) {
            seen.add(cursor); const node = graph.mapping?.[cursor];
            if (!node) throw {code: 409};
            cursor = node.parent;
        }
        if (cursor != null || !seen.has(target.node)) throw {code: 409};
        const message = graph.mapping?.[target.node]?.message, meta = message?.metadata || {};
        if (!message || message.id !== target.message || message.author?.role !== "assistant" || message.author.name != null ||
            message.channel != null && message.channel !== "final" || message.recipient != null && message.recipient !== "all" ||
            message.status === "in_progress" || message.end_turn !== true && message.status !== "finished_successfully" ||
            saving && meta.can_save !== true || meta.is_message_fragment === true || meta.codex_optimistic_steering_assistant === true || meta.codex_optimistic_steering_user === true ||
            meta.is_thinking_preamble_message === true || meta.is_visually_hidden_from_conversation === true || meta.is_visually_hidden_reasoning_group === true ||
            meta.summary_type === "raw_cot" || meta.reasoning_status != null || Object.hasOwn(meta, "codex_sub_agent_activity") ||
            Object.hasOwn(meta, "codex_collab_agent_tool_call") || meta.dil_v2_reasoning != null ||
            ["thoughts", "reasoning_recap", "hidden_reasoning"].includes(message.content?.content_type)) throw {code: 409};
        const snapshot = Object.fromEntries(["author", "content", "channel", "recipient", "status", "end_turn"].map(key => [key, message[key] ?? null]));
        snapshot.metadata = Object.fromEntries(["can_save", "is_message_fragment", "is_merged_message"].map(key => [key, meta[key] ?? null]));
        const expected = JSON.parse(target.snapshot);
        if (!saving) { delete snapshot.metadata.can_save; if (expected.metadata) delete expected.metadata.can_save; }
        if (stableActionValue(snapshot) !== stableActionValue(expected)) throw {code: 409};
        return graph;
    };
    const verifyProjectSourceTarget = async (session, target, signal) => {
        await verifyReplyTarget(session, target, signal, true);
        const project = await json("/backend-api/gizmos/" + encodeURIComponent(target.project) + "?include_file_limits=true", session.headers, signal);
        if (cookie("_account") !== session.choice) throw {code: 409};
        if (project.gizmo?.id !== target.project || project.gizmo.current_user_permission?.can_write !== true ||
            ["potion", "locked_chats"].includes(project.gizmo.gizmo_snorlax_type)) throw {code: 403};
    };
    const readOwnedShareIds = async (session, kind, needle, workspaceLink) => {
        const ids = new Set();
        const receive = page => {
            if (!Array.isArray(page.items) || cookie("_account") !== session.choice) throw {code: 409};
            for (const item of page.items) {
                if (!sharePostId(item?.id) || kind === "CONVERSATION" && !uuid.test(item.id)) throw {code: -2};
                if (kind === "CONVERSATION" && item.id === needle && workspaceLink !== undefined &&
                    (item.workspace_id != null && item.workspace_id !== session.workspace ||
                        (item.workspace_id === session.workspace) !== workspaceLink)) throw {code: 409};
                ids.add(item.id);
            }
            if (ids.size > 100_000) throw {code: -2};
        };
        if (kind === "REPLY") {
            let cursor; const seen = new Set();
            do {
                const query = new URLSearchParams({limit: "10"}); if (cursor != null) query.set("cursor", cursor);
                const page = await json("/backend-api/share/posts/mine?" + query, session.headers); receive(page);
                if (needle != null && ids.has(needle)) break;
                cursor = page.cursor;
                if (cursor != null && (typeof cursor !== "string" || !cursor || cursor.length > 4096 || seen.has(cursor))) throw {code: -2};
                if (cursor != null) seen.add(cursor);
            } while (cursor != null);
        } else {
            let offset = 0, total;
            while (true) {
                if (offset >= 100_000) throw {code: -2};
                const before = ids.size;
                const page = await json("/backend-api/shared_conversations?order=created&limit=25&offset=" + offset, session.headers); receive(page);
                if (page.total != null) {
                    if (!Number.isSafeInteger(page.total) || page.total < 0) throw {code: -2};
                    total = page.total;
                }
                if (needle != null && ids.has(needle)) break;
                if (page.items.length > 0 && ids.size === before) throw {code: -2};
                offset += page.items.length;
                if (total != null) {
                    if (offset >= total) break;
                    if (!page.items.length) throw {code: -2};
                } else if (page.items.length < 25) break;
            }
        }
        return [...ids];
    };
    const ownedShare = async (session, receipt, workspaceLink) => (await readOwnedShareIds(session, receipt.kind, receipt.id, workspaceLink)).includes(receipt.id);
    const deleteOwnedShare = async (port, session, receipt, workspaceLink) => {
        if (!await ownedShare(session, receipt, workspaceLink)) throw {code: 404};
        await actionPermission(port, session); let dispatched = false;
        try {
            const current = await authenticate(); if (current.scope !== session.scope || current.choice !== session.choice) throw {code: 409};
            if (!await ownedShare(current, receipt, workspaceLink)) return {refused: false, dispatched};
            const route = receipt.kind === "REPLY" ? "/backend-api/share/post/" : "/backend-api/share/";
            dispatched = true;
            const response = await accountFetch(route + encodeURIComponent(receipt.id), {...sessionRequest, method: "DELETE", headers: current.headers, signal: AbortSignal.timeout(20000)});
            if (cookie("_account") !== current.choice) throw {code: 409};
            await response.body?.cancel();
            return {refused: !response.ok && [400,401,403,404,422,429].includes(response.status), dispatched, code: response.status};
        } catch (failure) { return {refused: !dispatched, dispatched, code: Number.isInteger(failure?.code) ? failure.code : 0}; }
    };
    const deleteReplyShare = async (port, session) => {
        const intent = request.intent, receipt = intent?.receipt;
        if (!request.scope || intent?.scope !== session.scope || !uuid.test(request.operation) || intent?.operation !== request.operation ||
            !uuid.test(intent.creation) || intent.creation === request.operation || !["REPLY", "CONVERSATION"].includes(receipt?.kind) ||
            !sharePostId(receipt.id) || receipt.kind === "CONVERSATION" && !uuid.test(receipt.id)) throw {code: -1};
        return deleteOwnedShare(port, session, receipt);
    };
    const removeSharedLink = async (port, session) => {
        const intent = request.intent;
        if (!request.scope || intent?.scope !== session.scope || !uuid.test(request.operation) || intent?.operation !== request.operation ||
            !uuid.test(intent.id) || typeof intent.workspaceLink !== "boolean") throw {code: -1};
        return deleteOwnedShare(port, session, {id: intent.id, kind: "CONVERSATION"}, intent.workspaceLink);
    };
    const sharedLinkRemoval = async session => {
        const {id, workspaceLink} = request;
        if (!request.scope || !uuid.test(id) || typeof workspaceLink !== "boolean") throw {code: -1};
        let state = "shared";
        if (!await ownedShare(session, {id, kind: "CONVERSATION"}, workspaceLink)) {
            const response = await accountFetch("/backend-api/share/" + encodeURIComponent(id), {headers: session.headers});
            await response.body?.cancel();
            if (cookie("_account") !== session.choice) throw {code: 409};
            if ([401,403].includes(response.status)) throw {code: response.status};
            state = [404,410].includes(response.status) ? "removed" : "unconfirmed";
        }
        return {id, workspace_link: workspaceLink, state};
    };
    const createReplyShare = async (port, session) => {
        const intent = request.intent, target = intent?.target, source = target?.source?.reply;
        if (!request.scope || intent?.scope !== session.scope || !uuid.test(request.operation) || intent.operation !== request.operation ||
            !["REPLY", "CONVERSATION"].includes(intent.kind) || !["PUBLIC", "WORKSPACE"].includes(intent.audience) ||
            !source || !uuid.test(source.conversation) || [source.head, source.node, source.message].some(v => typeof v !== "string" || !v || v.length > 256) ||
            !Array.isArray(target.messages) || !target.messages.length || target.messages.length > 1024 ||
            target.messages.at(-1)?.message !== source.message || target.messages.at(-1)?.node !== source.node) throw {code: -1};
        const verify = async current => {
            const graph = await verifyReplyTarget(current, source, undefined, false);
            if ((graph.title ?? null) !== (target.title ?? null)) throw {code: 409};
            const audience = await readShareAudience(current);
            if (audience.audience.toUpperCase() !== intent.audience) throw {code: 409};
            const path = [], seen = new Set(); let cursor = source.node;
            while (cursor != null && !seen.has(cursor)) {
                seen.add(cursor); const node = graph.mapping?.[cursor]; if (!node) throw {code: 409};
                const message = node.message;
                if (message?.author?.role === "user" && message.metadata?.is_visually_hidden_from_conversation !== true) break;
                path.unshift(cursor); cursor = node.parent;
            }
            const visible = path.filter(id => {
                const m = graph.mapping[id].message, meta = m?.metadata ?? {};
                return m?.author?.role === "assistant" && (m.channel == null || m.channel === "final") && (m.recipient == null || m.recipient === "all") &&
                    !meta.is_thinking_preamble_message && !meta.is_visually_hidden_from_conversation && !meta.is_visually_hidden_reasoning_group && meta.summary_type !== "raw_cot" &&
                    meta.reasoning_status == null && !Object.hasOwn(meta, "codex_sub_agent_activity") && !Object.hasOwn(meta, "codex_collab_agent_tool_call") && meta.dil_v2_reasoning == null &&
                    !["thoughts", "reasoning_recap", "hidden_reasoning"].includes(m.content?.content_type);
            });
            if (JSON.stringify(visible) !== JSON.stringify(target.messages.map(m => m.node))) throw {code: 409};
            const ids = new Set();
            for (const frozen of target.messages) {
                const m = graph.mapping[frozen.node]?.message;
                if (!m || m.id !== frozen.message || ids.has(m.id) || m.status === "in_progress" || m.metadata?.codex_optimistic_steering_assistant ||
                    typeof frozen.snapshot !== "string" || frozen.snapshot.length > 1000000) throw {code: 409};
                ids.add(m.id);
                const body = Object.fromEntries(["author", "content", "channel", "recipient"].map(key => [key, m[key] ?? null]));
                if (stableActionValue(body) !== stableActionValue(JSON.parse(frozen.snapshot))) throw {code: 409};
            }
            if (cookie("_account") !== current.choice) throw {code: 409};
        };
        await verify(session); await actionPermission(port, session);
        let dispatched = false;
        try {
            const current = await authenticate(); if (current.scope !== session.scope || current.choice !== session.choice) throw {code: 409};
            await verify(current);
            const reply = intent.kind === "REPLY";
            const body = reply ? {attachments_to_create: [{conversation_id: source.conversation, kind: "message_slice", message_ids: target.messages.map(m => m.message)}]}
                : {conversation_id: source.conversation, current_node_id: source.message, is_anonymous: true};
            dispatched = true;
            const response = await accountFetch(reply ? "/backend-api/share/post" : "/backend-api/share/v2/create", {...sessionRequest,
                method: "POST", headers: {...current.headers, "Content-Type": "application/json"}, body: JSON.stringify(body), signal: AbortSignal.timeout(25000)});
            if (cookie("_account") !== current.choice) throw {code: 409};
            if (!response.ok) { await response.body?.cancel(); return {refused: [400,401,403,404,422,429].includes(response.status), dispatched, code: response.status}; }
            if (!(response.headers.get("Content-Type") || "").includes("application/json")) return {refused: false, dispatched};
            const data = await response.json(), id = reply ? data.post?.id : data.share_id;
            // Checkpoint the returned identity before URL, audience, content or other independent qualification.
            if (!sharePostId(id) || !reply && !uuid.test(id)) return {refused: false, dispatched};
            return {refused: false, dispatched, receipt: {id, kind: intent.kind}};
        } catch (failure) { return {refused: !dispatched, dispatched, code: Number.isInteger(failure?.code) ? failure.code : 0}; }
    };
    const changeProjectSource = async (port, session) => {
        const target = request.target;
        if (!request.scope || !uuid.test(request.operation) || !target || !uuid.test(target.conversation) || !projectId.test(target.project) ||
            [target.head, target.node, target.message].some(id => typeof id !== "string" || !id || id.length > 256) ||
            typeof target.snapshot !== "string" || target.snapshot.length > 1000000 || target.canSave !== true) throw {code: -1};
        const remove = request.remove == null ? null : sourceRecord(request.remove);
        if (remove && (remove.conversation_id !== target.conversation || remove.message_id !== target.message)) throw {code: -1};
        await verifyProjectSourceTarget(session, target);
        await actionPermission(port, session);
        let dispatched = false;
        try {
            const current = await authenticate();
            if (current.scope !== session.scope || current.choice !== session.choice) throw {code: 409};
            await verifyProjectSourceTarget(current, target);
            const before = await readProjectSources(current, target.project);
            const matches = item => item.conversation_id === target.conversation && item.message_id === target.message;
            if (remove) {
                const old = before.find(item => item.id === remove.id);
                if (!old) return {refused: false, dispatched: false};
                if (!matches(old)) throw {code: 409};
            } else {
                const existing = before.filter(matches);
                if (existing.length > 1) throw {code: 409};
                if (existing.length) return {receipt: existing[0], refused: false, dispatched: false};
                if (before.length >= 100) throw {code: 429};
            }
            const path = "/backend-api/projects/" + encodeURIComponent(target.project) + "/saves" + (remove ? "/" + encodeURIComponent(remove.id) : "");
            if (cookie("_account") !== current.choice) throw {code: 409};
            dispatched = true;
            const response = await accountFetch(path, {...sessionRequest, method: remove ? "DELETE" : "POST", signal: AbortSignal.timeout(15000),
                headers: {...current.headers, "Content-Type": "application/json"},
                ...(remove ? {} : {body: JSON.stringify({conversation_id: target.conversation, message_id: target.message})})});
            if (cookie("_account") !== current.choice) throw {code: 409};
            if (!response.ok) {
                await response.body?.cancel();
                return {refused: [400, 401, 403, 404, 422, 429].includes(response.status), dispatched, code: response.status};
            }
            if (remove) { await response.body?.cancel(); return {refused: false, dispatched}; }
            const receipt = sourceRecord(await response.json());
            if (!matches(receipt)) throw {code: 409};
            return {receipt, refused: false, dispatched};
        } catch (failure) {
            return {refused: !dispatched, dispatched, code: Number.isInteger(failure?.code) ? failure.code : 0};
        }
    };

    const createProject = async (port, session) => {
        if (!request.scope || !uuid.test(request.operation) || typeof request.name !== "string" ||
            request.name !== request.name.trim() || request.name.length < 1 || request.name.length > 50 ||
            typeof request.workMode !== "boolean") throw { code: -1 };
        // Native commits UNKNOWN before P. No automatic retries or invented provider idempotency key.
        await actionPermission(port, session);
        const current = await authenticate();
        if (current.scope !== session.scope || current.choice !== session.choice) throw {code: 409};
        let response;
        try {
            response = await accountFetch("/backend-api/projects", {...sessionRequest, method: "POST",
                headers: {...current.headers, "Content-Type": "application/json"}, signal: AbortSignal.timeout(15000),
                body: JSON.stringify({emoji: null, instructions: "", memory_scope: request.workMode ? "global" : "unset", name: request.name, theme: null})});
        } catch (_) { return {refused: false}; }
        if (cookie("_account") !== current.choice) throw {code: 409};
        if (!response.ok) {
            await response.body?.cancel();
            return {refused: [400, 401, 403, 404, 422].includes(response.status)};
        }
        if (!(response.headers.get("Content-Type") || "").includes("application/json")) return {refused: false};
        let payload;
        try { payload = await response.json(); } catch (_) { return {refused: false}; }
        const gizmo = payload?.error == null ? payload?.resource?.gizmo : null;
        if (typeof gizmo?.id !== "string" || !projectId.test(gizmo.id) || typeof gizmo.display?.name !== "string") return {refused: false};
        return {refused: false, project: {id: gizmo.id, title: gizmo.display.name}};
    };

    const receive = async event => {
        if (event.data !== request.nonce || event.ports.length !== 1) return;
        window.removeEventListener("message", receive);
        const port = event.ports[0];
        const readController = ["search", "instructions", "memorySettings", "savedMemories", "dot", "subagentTurns", "dotDelivery", "writingLibrary", "writingLibraryPreview", "writingLibraryHistory", "writingLibraryHistorical", "writingSaveObservation", "composerTools", "canvasDocument"].includes(request.kind)
            ? new AbortController() : null;
        if (readController) port.onmessage = message => { if (message.data === "X") readController.abort(); };
        try {
            const signal = readController?.signal;
            const session = await authenticate(signal);
            if (request.kind === "canvasDocument") { sendPacket(port, session.scope, await canvasDocument(session, signal)); return; }
            if (request.kind === "composerTools") { sendPacket(port, session.scope, await composerTools(session, signal)); return; }
            if (["writingLibrary", "writingLibraryPreview", "writingLibraryHistory", "writingLibraryHistorical"].includes(request.kind)) { sendPacket(port, session.scope, await writingLibrary(session, signal)); return; }
            if (request.kind === "writingSaveObservation") { sendPacket(port, session.scope, await writingSaveObservation(session, signal)); return; }
            if (request.kind === "saveWriting") { sendPacket(port, session.scope, await saveWriting(port, session)); return; }
            if (request.kind === "restoreWriting") { sendPacket(port, session.scope, await restoreWriting(port, session)); return; }
            if (request.kind === "subagentTurns") {
                const source = request.source;
                const identifier = value => typeof value === "string" && /^[A-Za-z0-9_-]{1,192}$/.test(value);
                if (!request.scope || !source || !uuid.test(source.conversation) ||
                    ![source.head, source.node, source.message, source.thread, source.event].every(identifier)) throw {code: -1};
                // The native facade first qualifies this exact source using the shared
                // graph/activity parser. This adapter owns only the scoped query contract.
                const query = new URLSearchParams({conversationId: source.conversation, threadId: source.thread, limit: "1"});
                const result = await json("/backend-api/flora/subagent/thread/turns?" + query, session.headers, signal);
                if (cookie("_account") !== session.choice) throw {code: 409};
                sendPacket(port, session.scope, {source, result});
                return;
            }
            if (request.kind === "dot") {
                if (!request.scope) throw {code: -1};
                const {profile, record, room} = await readDot(session, signal);
                const base = "/backend-api/messaging/rooms/" + encodeURIComponent(record.messaging_room_id);
                const page = await json(base + "/messages?limit=32", session.headers, signal);
                if (cookie("_account") !== session.choice) throw {code: 409};
                if (!Array.isArray(page?.items) || page.items.length > 32) throw {code: -2};
                // Preserve original records. No donor truncation or attachment-count projection.
                sendPacket(port, session.scope, {profile, record, room, page});
                return;
            }
            if (request.kind === "conversationDeleteOptions") { sendPacket(port, session.scope, await conversationDeleteOptions(session)); return; }
            if (request.kind === "saveTemporaryChat") { sendPacket(port, session.scope, await saveTemporaryChat(port, session)); return; }
            if (request.kind === "temporaryChatPersonalization") { sendPacket(port, session.scope, await temporaryChatPersonalization(session)); return; }
            if (request.kind === "deleteConversation") { sendPacket(port, session.scope, await deleteConversation(port, session)); return; }
            if (request.kind === "conversationDeletion") { sendPacket(port, session.scope, await conversationDeletion(session)); return; }
            if (request.kind === "sendDotMessage") { sendPacket(port, session.scope, await sendDotMessage(port, session)); return; }
            if (request.kind === "dotDelivery") { sendPacket(port, session.scope, await readDotDelivery(session, signal)); return; }
            if (request.kind === "ownedShareIds" && request.scope && ["REPLY", "CONVERSATION"].includes(request.shareKind)) {
                sendPacket(port, session.scope, {ids: await readOwnedShareIds(session, request.shareKind)});
                return;
            }
            if (request.kind === "deleteReplyShare") {
                sendPacket(port, session.scope, await deleteReplyShare(port, session));
                return;
            }
            if (request.kind === "removeSharedLink") {
                sendPacket(port, session.scope, await removeSharedLink(port, session));
                return;
            }
            if (request.kind === "sharedLinkRemoval") {
                sendPacket(port, session.scope, await sharedLinkRemoval(session));
                return;
            }
            if (request.kind === "createReplyShare") {
                sendPacket(port, session.scope, await createReplyShare(port, session));
                return;
            }
            if (request.kind === "sharedPost" && request.scope) {
                sendPacket(port, session.scope, await readPostSnapshot(session, request.id, signal));
                return;
            }
            if (request.kind === "shareAudience" && request.scope) {
                sendPacket(port, session.scope, await readShareAudience(session));
                return;
            }
            if (request.kind === "createProject") {
                sendPacket(port, session.scope, await createProject(port, session));
                return;
            }
            if (request.kind === "changeProjectSource") {
                sendPacket(port, session.scope, await changeProjectSource(port, session));
                return;
            }
            if (request.scope && (request.kind === "instructions" || request.kind === "updateInstructions")) {
                const payload = request.kind === "instructions"
                    ? await readInstructions(session, signal) : await changeInstructions(session);
                sendPacket(port, session.scope, payload);
                return;
            }
            if (request.kind === "audio") {
                await readAloud(port, session);
                return;
            }
            if (request.kind === "generatedFile") {
                await generatedFile(port, session);
                return;
            }
            if (request.kind === "writingLibraryFile") {
                await writingLibraryFile(port, session);
                return;
            }
            if (request.kind === "messageAttachment") {
                await messageAttachment(port, session);
                return;
            }
            if (request.kind === "embeddedImage") {
                await embeddedImage(port, session);
                return;
            }
            if (request.kind === "dictation") {
                sendPacket(port, session.scope, await transcribe(port, session));
                return;
            }
            if (request.kind === "libraryUpload") {
                sendPacket(port, session.scope, await libraryUpload(port, session));
                return;
            }
            if (request.kind === "renameConversation") {
                sendPacket(port, session.scope, await renameConversation(session));
                return;
            }
            if (request.kind === "archiveConversation") {
                sendPacket(port, session.scope, await archiveConversation(session));
                return;
            }
            if (request.kind === "dataControls" || request.kind === "trainingPreference") {
                if (!request.scope) throw { code: -1 };
                const payload = request.kind === "dataControls" ? await readDataControls(session) : await changeTrainingPreference(session);
                sendPacket(port, session.scope, payload);
                return;
            }
            if (request.kind === "voices" || request.kind === "voicePreference") {
                if (!request.scope) throw { code: -1 };
                const payload = request.kind === "voices" ? await readVoices(session) : await changeVoice(session);
                sendPacket(port, session.scope, payload);
                return;
            }
            const { scope, headers, choice } = session;

            let path;
            if (request.kind === "list" && Number.isSafeInteger(request.offset) && request.offset >= 0) {
                path = "/backend-api/conversations?offset=" + request.offset + "&limit=25&order=updated";
                if (request.archived === true) {
                    if (!request.scope) throw { code: -1 };
                    path += "&is_archived=true";
                }
            } else if (request.kind === "search" && request.scope && typeof request.query === "string" &&
                request.query.trim() && request.query.length <= 512) {
                const query = new URLSearchParams({ query: request.query });
                if (typeof request.cursor === "string" && request.cursor.length <= 4096) query.set("cursor", request.cursor);
                path = "/backend-api/conversations/search?" + query;
            } else if (request.kind === "thread" && typeof request.id === "string" && uuid.test(request.id)) {
                path = "/backend-api/conversation/" + encodeURIComponent(request.id);
            } else if (request.kind === "streamStatus" && request.scope && typeof request.id === "string" && uuid.test(request.id)) {
                path = "/backend-api/conversation/" + encodeURIComponent(request.id) + "/stream_status";
            } else if (request.kind === "models" && request.scope) {
                path = "/backend-api/models?iim=false&include_icons=false&is_gizmo=false&merged=true";
            } else if (request.kind === "usage" && request.scope) {
                path = "/backend-api/wham/usage";
            } else if (request.kind === "memorySettings" && request.scope) {
                path = "/backend-api/settings/user";
            } else if (request.kind === "savedMemories" && request.scope) {
                path = "/backend-api/memories?include_memory_entries=true";
            } else if (request.kind === "shared" && request.scope && uuid.test(request.id)) {
                path = "/backend-api/share/" + encodeURIComponent(request.id);
            } else if (request.kind === "sharedLinks" && request.scope &&
                Number.isSafeInteger(request.offset) && request.offset >= 0) {
                path = "/backend-api/shared_conversations?order=created&limit=25&offset=" + request.offset;
            } else if (request.kind === "libraryNode" && request.scope &&
                typeof request.libraryId === "string" && libraryIdPattern.test(request.libraryId)) {
                path = "/backend-api/files/library/files/" + encodeURIComponent(request.libraryId) + "/node";
            } else if (request.kind === "library" && request.scope) {
                const query = new URLSearchParams({ limit: "25" });
                if (typeof request.cursor === "string" && request.cursor.length <= 4096) query.set("cursor", request.cursor);
                path = "/backend-api/files/library/nodes?" + query;
            } else if (request.kind === "projectSources") {
                if (!request.scope || !projectId.test(request.id)) throw {code: -1};
                const query = new URLSearchParams({limit: "100"});
                if (request.cursor != null) {
                    if (typeof request.cursor !== "string" || !request.cursor || request.cursor.length > 4096) throw {code: -1};
                    query.set("cursor", request.cursor);
                }
                path = "/backend-api/projects/" + encodeURIComponent(request.id) + "/saves?" + query;
            } else if (request.kind === "projectDetails") {
                if (!request.scope || !projectId.test(request.id)) throw { code: -1 };
                path = "/backend-api/gizmos/" + encodeURIComponent(request.id) + "?include_file_limits=true";
            } else if (request.kind === "plugins") {
                if (!request.scope) throw { code: -1 };
                const query = new URLSearchParams({ limit: "1000", includeExtensions: "true" });
                if (request.cursor != null) {
                    if (typeof request.cursor !== "string" || !request.cursor || request.cursor.length > 4096) throw { code: -1 };
                    query.set("pageToken", request.cursor);
                }
                headers["OAI-Product-Sku"] = "PROMPT_TEXT_AREA";
                path = "/backend-api/ps/plugins/installed?" + query;
            } else if (request.kind === "projects" || request.kind === "projectThreads") {
                if (!request.scope || (request.kind === "projectThreads" && !projectId.test(request.id))) throw { code: -1 };
                const query = new URLSearchParams({ limit: "25", owned_only: "false" });
                if (typeof request.cursor === "string" && request.cursor.length <= 4096) query.set("cursor", request.cursor);
                if (request.kind === "projects") {
                    query.set("conversations_per_gizmo", "0");
                    path = "/backend-api/gizmos/snorlax/sidebar?" + query;
                } else {
                    path = "/backend-api/gizmos/" + encodeURIComponent(request.id) + "/conversations?" + query;
                }
            } else if (request.kind !== "session") {
                throw { code: -1 };
            }
            let payload = path ? await json(path, headers, signal) : {};
            if (cookie("_account") !== choice) throw { code: 409 };
            if (request.kind === "thread") {
                const returned = payload?.conversation_id ?? payload?.id;
                if (returned != null && (typeof returned !== "string" || !uuid.test(returned) || returned.toLowerCase() !== request.id.toLowerCase())) throw {code: 409};
                payload.chud_privacy = await threadPrivacy(session, payload, signal);
            } else if (request.kind === "search") {
                if (!Array.isArray(payload.items)) throw { code: -2 };
                payload = {
                    items: payload.items.map(item => ({
                        id: item.conversation_id, title: item.title, archived: item.is_archived,
                        message: item.payload?.message_id,
                        snippet: typeof item.payload?.snippet === "string" ? item.payload.snippet.slice(0, 700) : undefined,
                    })),
                    cursor: payload.cursor,
                };
            } else if (request.kind === "memorySettings") {
                if (!payload.settings || typeof payload.settings !== "object") throw { code: -2 };
                const { m3m, sunshine, moonshine } = payload.settings;
                payload = { m3m, sunshine, moonshine };
            } else if (request.kind === "savedMemories") {
                if (!Array.isArray(payload.memories)) throw { code: -2 };
                payload = {
                    items: payload.memories.map(item => ({ id: item.id, text: item.content })),
                    used: payload.memory_num_tokens,
                    capacity: payload.memory_max_tokens,
                };
            } else if (request.kind === "sharedLinks") {
                if (!Array.isArray(payload.items)) throw { code: -2 };
                payload = {
                    items: payload.items.map(item => ({
                        id: item.id, title: item.title, created_at: item.create_time,
                        workspace_link: item.workspace_id === session.workspace,
                        mismatched_workspace: item.workspace_id != null && item.workspace_id !== session.workspace,
                    })),
                    total: payload.total,
                };
            } else if (request.kind === "usage") {
                const window = value => value && typeof value === "object" ? {
                    used_percent: value.used_percent, limit_window_seconds: value.limit_window_seconds, reset_at: value.reset_at,
                } : null;
                const credits = payload.credits;
                payload = {
                    plan_type: payload.plan_type,
                    rate_limit: payload.rate_limit ? {
                        primary_window: window(payload.rate_limit.primary_window),
                        secondary_window: window(payload.rate_limit.secondary_window),
                    } : null,
                    credits: credits ? { balance: credits.balance, unlimited: credits.unlimited } : null,
                };
            } else if (request.kind === "libraryNode") {
                if (payload.id !== request.libraryId || payload.file_id !== request.fileId) throw { code: 409 };
                payload = { items: [{ id: payload.id, file_id: payload.file_id, name: payload.name, mime_type: payload.mime_type }] };
            } else if (request.kind === "library" && Array.isArray(payload.items)) {
                payload = {
                    items: payload.items.filter(item => item && typeof item.file_id === "string").map(item => ({
                        id: item.id, file_id: item.file_id, name: item.name, mime_type: item.mime_type,
                    })),
                    cursor: payload.cursor,
                };
            } else if (request.kind === "list" && Array.isArray(payload.items)) {
                payload = {
                    items: payload.items.map(item => ({
                        id: item.id, title: item.title, archived: item.is_archived,
                    })),
                    total: payload.total,
                };
            } else if (request.kind === "models" && Array.isArray(payload.models)) {
                const models = payload.models.filter(model => model && typeof model.slug === "string");
                const versions = Array.isArray(payload.versions)
                    ? payload.versions.filter(version => version && typeof version.id === "string") : [];
                let workEfforts;
                if (models.some(model => model.is_work_mode_model === true)) {
                    const preferences = await json("/backend-api/settings/user", headers, signal);
                    if (cookie("_account") !== choice) throw { code: 409 };
                    const visibility = preferences.settings?.model_picker_reasoning_effort_visibility;
                    if (Array.isArray(visibility?.enabled) && visibility.enabled.every(id => typeof id === "string")) {
                        workEfforts = visibility.enabled;
                    } else if (visibility && typeof visibility === "object" && !Array.isArray(visibility) &&
                        Object.keys(visibility).length && Object.values(visibility).every(value => typeof value === "boolean")) {
                        workEfforts = Object.keys(visibility).filter(id => visibility[id]);
                    }
                }
                const chatPresets = new Map();
                for (const version of versions) {
                    if (version.enabled === false || version.disabled === true || !Array.isArray(version.intelligence_presets)) continue;
                    for (const preset of version.intelligence_presets) {
                        if (typeof preset?.model_slug !== "string" || typeof preset.thinking_effort !== "string" ||
                            typeof preset.preset_type !== "string") continue;
                        const key = JSON.stringify([preset.model_slug, preset.thinking_effort]);
                        chatPresets.set(key, chatPresets.get(key) === true || preset.preset_type === "available");
                    }
                }
                payload = {
                    default_model_slug: payload.default_model_slug,
                    work_efforts: workEfforts,
                    versions: versions.map(version => ({
                        label: version.display_text || version.id,
                        enabled: version.enabled, disabled: version.disabled, range: version.is_model_range,
                        slugs: version.slugs,
                    })),
                    models: models.map(model => {
                        const work = model.is_work_mode_model === true;
                        return {
                            slug: model.slug, title: model.title, description: model.description, work_mode: work,
                            default_effort: model.default_thinking_effort,
                            efforts: (work || model.configurable_thinking_effort === true) && Array.isArray(model.thinking_efforts)
                                ? model.thinking_efforts.filter(effort => effort && typeof effort === "object").map(effort => ({
                                    id: effort.thinking_effort,
                                    label: effort.short_label || effort.mobile_full_label || effort.full_label,
                                    description: effort.description,
                                    available: effort.enabled !== false && effort.disabled !== true && (work ||
                                        chatPresets.get(JSON.stringify([model.slug, effort.thinking_effort])) !== false),
                                })) : [],
                        };
                    }),
                };
            } else if (request.kind === "shared") {
                payload = { conversation_id: payload.conversation_id, title: payload.title,
                    current_node: payload.current_node, mapping: payload.mapping, is_public: payload.is_public, is_visible: payload.is_visible };
            } else if (request.kind === "projectSources") {
                payload = sourcePage(payload);
            } else if (request.kind === "projectDetails") {
                const project = payload?.gizmo;
                if (project?.id !== request.id || typeof project.display?.name !== "string" ||
                    project.sharing != null && !Array.isArray(project.sharing.subjects)) throw { code: -2 };
                payload = { id: project.id, title: project.display.name,
                    memoryScope: project.memory_scope,
                    memoryReported: Object.hasOwn(project, "memory_scope") && (project.memory_scope == null || typeof project.memory_scope === "string"),
                    privateProject: project.share_recipient === "private" && (payload.hasSharingSubjects == null || typeof payload.hasSharingSubjects === "boolean") &&
                        payload.hasSharingSubjects !== true && (project.sharing?.subjects?.length ?? 0) === 0,
                    ordinaryType: project.first_party_project_type == null && project.gizmo_snorlax_type == null,
                    chatCompatible: project.first_party_project_type == null && (project.gizmo_snorlax_type == null || project.gizmo_snorlax_type === "potion"),
                    canWrite: project.current_user_permission?.can_write,
                    sourcesCompatible: project.gizmo_snorlax_type !== "potion" && project.gizmo_snorlax_type !== "locked_chats",
                };
            } else if (request.kind === "plugins") {
                if (!Array.isArray(payload.plugins) || !payload.pagination || typeof payload.pagination !== "object") throw { code: -2 };
                payload = { items: payload.plugins.map(plugin => ({
                    id: plugin.id, title: plugin.release?.display_name ?? plugin.name,
                    description: plugin.release?.interface?.short_description ?? plugin.release?.description,
                    enabled: plugin.enabled, status: plugin.status,
                    requiresLocalExecutor: plugin.release?.requires_local_executor ?? false,
                })), cursor: payload.pagination.next_page_token };
            } else if (request.kind === "projects" && Array.isArray(payload.items)) {
                payload = {
                    items: payload.items.map(item => ({ id: item.gizmo?.gizmo?.id, title: item.gizmo?.gizmo?.display?.name })),
                    cursor: payload.cursor,
                };
            } else if (request.kind === "projectThreads" && Array.isArray(payload.items)) {
                payload = {
                    items: payload.items.map(item => ({
                        id: item.id, title: item.title, project: item.gizmo_id, archived: item.is_archived,
                    })),
                    cursor: payload.cursor,
                };
            }
            sendPacket(port, scope, payload);
        } catch (error) {
            const code = Number.isInteger(error?.code) ? error.code : 0;
            port.postMessage(error?.uploadProblem ? "U" + JSON.stringify(error.uploadProblem) : "E" + code);
        } finally {
            if (["writingLibrary", "writingLibraryPreview", "writingLibraryHistory", "writingLibraryHistorical", "writingSaveObservation", "composerTools", "canvasDocument"].includes(request.kind)) readController?.abort();
            port.close();
        }
    };
    window.addEventListener("message", receive);
    setTimeout(() => window.removeEventListener("message", receive), 10000);
    return true;
}
