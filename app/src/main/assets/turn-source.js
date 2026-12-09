(request) => {
    if (location.origin !== "https://chatgpt.com" || !request?.nonce || !request.scope) return false;
    const uuid = /^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/i;
    const composerToolOffers = input => { /*CHUD_COMPOSER_TOOLS*/ throw {code: 415}; };
    const temporaryChatOptions = input => { /*CHUD_TEMPORARY_CHAT*/ throw {code: 415}; };
    const receive = async event => {
        if (event.data !== request.nonce || event.ports.length !== 1) return;
        window.removeEventListener("message", receive);
        const port = event.ports[0];
        const startup = new AbortController();
        const pending = new Map();
        let wake;
        let acknowledged;
        let stopped = false;
        let dispatched = false;
        const watching = request.mode === "watch";
        const following = request.mode === "follow" || watching;
        const steering = request.configuration?.steering != null;
        const regenerating = request.mode === "regenerate";
        let conversation = following ? request.conversation : request.configuration?.conversationId;
        const accountChoice = () => (document.cookie || "").split(";").map(value => value.trim()).find(value => value.startsWith("_account=")) || "";
        const initialChoice = accountChoice();
        let streamId;
        let service;
        let identity;
        let clientScope;
        let require;
        let sending = false;
        let ended = false;
        let permit;
        const permission = new Promise(resolve => { permit = resolve; });
        const emit = (key, payload) => {
            if (stopped) return;
            pending.set(key, payload);
            wake?.();
        };
        const drain = async () => {
            if (sending) return;
            sending = true;
            try {
                while (!stopped) {
                    if (!pending.size) {
                        if (ended) break;
                        await new Promise(resolve => { wake = resolve; });
                        wake = null;
                        continue;
                    }
                    const [key, payload] = pending.entries().next().value;
                    pending.delete(key);
                    const value = JSON.stringify({scope: request.scope, ...payload});
                    if (value.length > 32 * 1024 * 1024) throw new Error("Response too large");
                    const ack = new Promise(resolve => { acknowledged = resolve; });
                    for (let offset = 0; offset < value.length; offset += 65536) port.postMessage("C" + value.slice(offset, offset + 65536));
                    port.postMessage("D");
                    await ack;
                    acknowledged = null;
                }
            } finally {
                port.close();
            }
        };
        const assertCurrent = () => {
            startup.signal.throwIfAborted();
            if (accountChoice() !== initialChoice || !identity || clientScope.get(require("SPnB").f) !== identity.accountId ||
                clientScope.get(require("SPnB").k) !== identity.userId) throw new Error("Scope changed");
        };
        port.onmessage = event => {
            if (event.data === "A") acknowledged?.();
            if (event.data === "P") permit();
            if (event.data === "X") {
                stopped = true;
                startup.abort();
                if (streamId) service?.cancelStream(streamId);
                acknowledged?.();
                wake?.();
            }
            if (event.data === "S" && !following && !steering) {
                if (!dispatched) startup.abort();
                else if (conversation && service) {
                    Promise.resolve().then(async () => {
                        assertCurrent();
                        await service.stopCompletion({conversation_id: conversation, exclude_async_types: []});
                        if (streamId) service.cancelStream(streamId);
                    }).catch(() => emit("stop_error", {type: "stop_error"}));
                }
            }
        };
        const draining = drain();
        const consume = start => new Promise(resolve => {
            let completed = false;
            const end = payload => {
                if (completed) return;
                completed = true;
                emit("end", {type: "end", dispatched, ...payload});
                ended = true;
                wake?.();
                resolve();
            };
            const callbacks = {
                onStreamData: () => emit("heartbeat", {type: "heartbeat"}),
                onResponse: response => {
                    if (following && response?.status === 200) emit("following", {type: "following"});
                },
                onUpdate: update => {
                    try { assertCurrent(); } catch { end({reason: "scope_changed", status: 409}); return; }
                    if (following && update.conversationId && update.conversationId !== conversation) {
                        end({reason: "scope_changed", status: 409}); return;
                    }
                    if (update.conversationId && uuid.test(update.conversationId)) conversation = update.conversationId;
                    if (!conversation) return;
                    if (["async-status", "main-stream-complete", "response-terminated", "complete"].includes(update.type)) {
                        emit("activity:" + update.type, {type: "activity", conversation, update: {type: update.type,
                            ...(typeof update.asyncStatus === "string" ? {status: update.asyncStatus} : {})}});
                        return;
                    }
                    if (update.type === "writing-blocks-metadata-patch") {
                        const patch = update.patch;
                        if (patch?.type !== "writing_blocks_metadata_patch" || typeof patch.message_id !== "string" || !patch.message_id) return;
                        const previous = pending.get(patch.message_id);
                        // Keep patches after their latest full snapshot. Another full snapshot replaces
                        // this batch; patches must never leap past it or overwrite one another by key.
                        const base = previous?.type === "message" || previous?.type === "writing" ? previous : {type: "writing", conversation};
                        emit(patch.message_id, {...base, writingPatches: [...(base.writingPatches || []), patch]});
                        return;
                    }
                    if (update.type !== "message" || !update.message?.id) return;
                    if (!following && update.message.id === request.operationId) emit("input", {type: "input", conversation, input: request.operationId});
                    emit(update.message.id, {type: "message", conversation, message: update.message});
                },
                onError: error => end({reason: following && error?.responseStatus === 404 &&
                    ["tokenless_resume_unavailable", "conduit_miss"].includes(error?.errorCode) ? "resume_unavailable" : "error",
                    status: Number.isInteger(error?.status ?? error?.responseStatus) ? (error.status ?? error.responseStatus) : 0}),
                onComplete: result => end({reason: ["done", "aborted", "eof"].includes(result?.reason) ? result.reason : "closed"}),
                onTransportClose: () => end({reason: "closed"}),
            };
            Promise.resolve().then(() => start(callbacks)).then(stream => { streamId = typeof stream === "string" ? stream : stream.streamRequestId; })
                .catch(error => end({reason: "error", status: Number.isInteger(error?.status ?? error?.responseStatus) ? (error.status ?? error.responseStatus) : 0}));
        });
        try {
            if (following ? !uuid.test(conversation) || !watching && (!uuid.test(request.head) || !uuid.test(request.prompt)) :
                !uuid.test(request.operationId) || !uuid.test(request.parentMessageId) || typeof request.text !== "string" ||
                (regenerating ? request.text !== "" : !request.text.trim()))
                throw new Error("Invalid request");
            const runtimePath = () => [...document.querySelectorAll("link[href]")].map(link => link.getAttribute("href"))
                .concat(typeof performance === "undefined" ? [] : performance.getEntriesByType("resource").map(entry => entry.name))
                .find(value => {try {const url = new URL(value, location.origin); return url.origin === location.origin && !url.search && !url.hash &&
                    /^\/cdn\/(?:assets\/startup-v2\/optimized\/assets\/)?633146\.[a-f0-9]+\.js$/.test(url.pathname);} catch {return false;}});
            let runtime;
            for (let attempt = 0; attempt < 25 && !runtime; attempt++) {
                startup.signal.throwIfAborted();
                if (accountChoice() !== initialChoice) throw new Error("Scope changed");
                runtime = runtimePath();
                if (!runtime) await new Promise(resolve => setTimeout(resolve, 500));
            }
            if (!runtime) throw new Error("Provider runtime changed");
            ({__webpack_require__: require} = await import(new URL(runtime, location.origin).href));
            await require.e(405789);
            const token = require("OWtl").a;
            let chain;
            for (let attempt = 0; attempt < 25 && !chain; attempt++) {
                startup.signal.throwIfAborted();
                for (const element of document.querySelectorAll("*")) {
                    const key = Object.keys(element).find(key => key.startsWith("__reactFiber$"));
                    let fiber = key ? element[key] : null;
                    for (let depth = 0; fiber && depth < 150; depth++, fiber = fiber.return) {
                        const value = fiber.memoizedProps?.value;
                        if (value instanceof Map && value.get(token.id)?.token === token) { chain = value; break; }
                    }
                    if (chain) break;
                }
                if (!chain) await new Promise(resolve => setTimeout(resolve, 500));
            }
            if (!chain) throw new Error("Provider scope unavailable");
            clientScope = require("kCjN").a(token, chain, chain.get(token.id));
            // A mounted scope can precede account hydration on a fresh provider page.
            // Wait for its identity before constructing the service or comparing scope.
            for (let attempt = 0; attempt < 25 && !identity; attempt++) {
                startup.signal.throwIfAborted();
                if (accountChoice() !== initialChoice) throw new Error("Scope changed");
                const value = {accountId: clientScope.get(require("SPnB").f), userId: clientScope.get(require("SPnB").k)};
                if ([value.accountId, value.userId].every(id => typeof id === "string" && id.length > 0)) identity = value;
                else await new Promise(resolve => setTimeout(resolve, 500));
            }
            if (!identity) throw new Error("Provider identity unavailable");
            const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(JSON.stringify([identity.userId, identity.accountId])));
            const scopeHash = [...new Uint8Array(digest)].map(byte => byte.toString(16).padStart(2, "0")).join("");
            if (scopeHash !== request.scope) throw new Error("Scope changed");
            assertCurrent();
            service = clientScope.get(require("r3oB").a);
            if (typeof service.startCompletionStream !== "function" || typeof service.stopCompletion !== "function")
                throw new Error("Provider client changed");
            const Request = require("Kwur").Request;
            const options = {expectedIdentity: identity, assertRequestCurrent: assertCurrent, signal: startup.signal};
            const verifySteering = async thread => {
                const target = request.configuration?.steering;
                const fail = issue => { throw Object.assign(new Error("Steering target changed"), {steeringChanged: true, preparationIssue: issue}); };
                if (!target || target.conversation !== conversation || target.anchor !== request.parentMessageId ||
                    !request.configuration.workMode || request.configuration.promptEdit != null ||
                    !["tpp", "flora"].includes(thread.conversation_origin) || thread.is_archived === true ||
                    typeof service.steerCompletion !== "function") fail("steer_scope");
                const seen = new Set();
                let cursor = thread.current_node;
                let latestUser;
                let terminal = false;
                while (cursor && !seen.has(cursor)) {
                    seen.add(cursor);
                    const node = thread.mapping?.[cursor];
                    if (!node) fail("steer_target");
                    const message = node.message;
                    if (latestUser == null && message?.author?.role === "assistant" && message.channel !== "analysis" &&
                        message.channel !== "commentary" && message.metadata?.is_visually_hidden_from_conversation !== true && message.end_turn === true) terminal = true;
                    if (latestUser == null && message?.author?.role === "user") latestUser = {node: cursor, message};
                    cursor = node.parent;
                }
                const source = thread.mapping?.[target.sourceNode]?.message;
                const metadata = source?.metadata || {};
                const expected = target.identity || {};
                const proof = target.streamProof;
                const snapshot = proof?.promptIdentity ?? expected;
                const equalIdentity = (a, b) => ["working", "exchange", "turn", "chime"].every(key => (a?.[key] ?? null) === (b?.[key] ?? null));
                const validProof = proof != null && expected.chime === 3 && typeof proof.sourceMessage === "string" && uuid.test(proof.sourceMessage) &&
                    proof.sourceMessage !== target.promptMessage && equalIdentity(proof.identity, expected) &&
                    [null, undefined, 3].includes(snapshot.chime) && (snapshot.chime !== 3 || snapshot.turn === expected.turn) &&
                    expected.exchange != null && snapshot.exchange === expected.exchange &&
                    (snapshot.working == null || expected.working == null || snapshot.working === expected.working) &&
                    target.sourceNode === target.promptNode && target.sourceMessage === target.promptMessage;
                if (proof != null && !validProof) fail("steer_target");
                if (cursor || terminal || !seen.has(target.anchor) || !seen.has(target.sourceNode) ||
                    latestUser?.node !== (target.promptNode ?? target.sourceNode) || latestUser?.message?.id !== (target.promptMessage ?? target.sourceMessage) ||
                    latestUser?.message?.metadata?.is_visually_hidden_from_conversation === true || source?.id !== target.sourceMessage ||
                    source?.id === request.operationId || metadata.codex_optimistic_steering_user === true || metadata.codex_optimistic_steering_assistant === true ||
                    ![1, 2, 3].includes(expected.chime) ||
                    (expected.chime === 3 && (typeof expected.turn !== "string" || !expected.turn.trim())) ||
                    (metadata.chime_version ?? null) !== (snapshot.chime ?? null) || (metadata.turn_id ?? null) !== (snapshot.turn ?? null) ||
                    (metadata.turn_exchange_id ?? null) !== (snapshot.exchange ?? null) || (metadata.working_turn_id ?? null) !== (snapshot.working ?? null)) fail("steer_target");
                const derived = require("hx97").b(thread, false);
                if ((!derived && !validProof) || derived && (derived.chimeVersion !== expected.chime || derived.asyncTaskId !== (expected.chime === 2 ? "pro" : "thinking") ||
                    (derived.targetTurnId ?? null) !== (expected.chime === 3 ? expected.turn : null) ||
                    (derived.turnExchangeId ?? null) !== (expected.exchange ?? null))) fail("steer_target");
                const status = await Request.safeGet("/conversation/{conversation_id}/stream_status", {...options,
                    parameters: {path: {conversation_id: conversation}}});
                assertCurrent();
                if (status.status !== "IS_STREAMING") fail("steer_inactive");
            };
            const verifyQuestion = thread => {
                const config = request.configuration;
                if (config.questionReply == null) return;
                    const reply = config.questionReply;
                    const target = reply.request;
                    const path = [];
                    const seen = new Set();
                    let node = request.parentMessageId;
                    while (node && !seen.has(node)) {
                        seen.add(node);
                        const current = thread.mapping[node];
                        if (!current) throw new Error("Question ancestry unavailable");
                        if (current.message) path.push(current.message);
                        node = current.parent;
                    }
                    const source = path.find(message => message.id === target.sourceMessageId);
                    const metadata = source?.metadata;
                    const question = metadata?.codex_request_user_input_async;
                    const identity = target.identity || {};
                    const fail = () => { throw Object.assign(new Error("Question changed"), {questionChanged: true}); };
                    if (!source || source.author?.role !== "assistant" || question?.item_id !== target.itemId ||
                        !Array.isArray(question.questions) || question.questions.length !== target.questions?.length ||
                        config.files?.length || (metadata.working_turn_id ?? null) !== (identity.working ?? null) ||
                        (metadata.turn_exchange_id ?? null) !== (identity.exchange ?? null) ||
                        (metadata.turn_id ?? null) !== (identity.turn ?? null) ||
                        ([1, 2, 3].includes(metadata.chime_version) ? metadata.chime_version : null) !== (identity.chime ?? null) ||
                        (metadata.requested_model_slug ?? metadata.model_slug ?? null) !== (target.model ?? null) ||
                        (metadata.thinking_effort ?? null) !== (target.effort ?? null)) fail();
                    for (let index = 0; index < question.questions.length; index++) {
                        const current = question.questions[index];
                        const expected = target.questions[index];
                        if (expected.id !== JSON.stringify(["request_user_input_async", target.itemId, index]) ||
                            current.title !== expected.title || JSON.stringify(current.options || []) !== JSON.stringify(expected.options)) fail();
                    }
                    const latest = require("hFUr").a(path.reverse());
                    const encoded = require("uHDr").d(request.text);
                    if (!Array.isArray(reply.answers) || !reply.answers.length || !Array.isArray(encoded) ||
                        encoded.length !== reply.answers.length || new Set(reply.answers.map(answer => answer.questionItemId)).size !== reply.answers.length) fail();
                    for (let index = 0; index < reply.answers.length; index++) {
                        const answer = reply.answers[index];
                        const expected = target.questions.find(question => question.id === answer.questionItemId);
                        if (!expected || answer.question !== expected.title || typeof answer.answer !== "string" || !answer.answer.trim() ||
                            encoded[index].questionItemId !== answer.questionItemId || encoded[index].question !== answer.question ||
                            encoded[index].answer !== answer.answer || !latest.questions.some(question => question.id === answer.questionItemId) ||
                            Object.prototype.hasOwnProperty.call(latest.answers, answer.questionItemId)) fail();
                    }
            };
            if (watching) {
                const subscriptions = [];
                const open = new Set();
                const notify = () => emit("changed", {type: "changed", conversation});
                const handle = event => {
                    try { assertCurrent(); } catch {
                        emit("end", {type: "end", dispatched: false, reason: "scope_changed", status: 409});
                        ended = true;
                        wake?.();
                        startup.abort();
                        return;
                    }
                    const updates = event?.type === "conversation-updates" && Array.isArray(event.payload?.updates) ? event.payload.updates : [event];
                    for (const update of updates) {
                        const value = update?.payload;
                        if (value?.conversation_id !== conversation) continue;
                        if (update.type === "conversation-update" && value.update_type === "stream-handoff") {
                            const topic = require("ahSm").a(value.update_content);
                            const exchange = value.update_content?.turn_exchange_id;
                            if (topic && typeof exchange === "string" && exchange.length <= 256)
                                emit("handoff", {type: "handoff", conversation, topic, exchange});
                        }
                        if (["conversation-update", "conversation-created", "conversation-history-update", "conversation-turn-complete"].includes(update.type)) notify();
                    }
                };
                const topics = ["conversations", "alder-conversations"];
                try {
                    for (const name of topics) {
                        const topic = require("BCjz").d(name, () => Request.safeGet("/celsius/ws/user", options).then(result => result.websocket_url));
                        subscriptions.push(topic.onMessage(handle), topic.onPotentialMissedMessages(notify),
                            topic.onSubscribed(() => { open.add(name); emit("feed_state", {type: "feed_state", connected: open.size === topics.length}); }),
                            topic.onDisconnect(() => { open.delete(name); emit("feed_state", {type: "feed_state", connected: false}); }),
                            topic.retainSubscription({beforeSubscribe: async () => assertCurrent()}));
                    }
                    emit("ready", {type: "ready"});
                    await permission;
                    const heartbeat = setInterval(() => emit("heartbeat", {type: "heartbeat"}), 25_000);
                    try { await new Promise(resolve => {
                        if (startup.signal.aborted) resolve();
                        else startup.signal.addEventListener("abort", resolve, {once: true});
                    }); } finally { clearInterval(heartbeat); }
                } finally { for (const release of subscriptions) release(); }
                ended = true;
                wake?.();
            } else             if (following) {
                const thread = await Request.safeGet("/conversation/{conversation_id}", {...options,
                    parameters: {path: {conversation_id: conversation}}});
                const seen = new Set();
                let node = thread.current_node;
                let prompt;
                let exchange;
                while (node && !seen.has(node)) {
                    seen.add(node);
                    const current = thread.mapping?.[node];
                    if (!current) throw new Error("Conversation ancestry unavailable");
                    if (prompt == null && exchange == null && typeof current.message?.metadata?.turn_exchange_id === "string") exchange = current.message.metadata.turn_exchange_id;
                    if (prompt == null && current.message?.author?.role === "user") prompt = current.message.id;
                    node = current.parent;
                }
                if (node || !seen.has(request.head) || prompt !== request.prompt || thread.is_archived === true ||
                    request.topic != null && (typeof request.topic !== "string" || request.topic.length > 512 ||
                    !/^(?:conversation-|conv-turn-low-ttl-)[^\s]+$/.test(request.topic) || request.exchange !== exchange))
                    throw new Error("Conversation changed");
                const status = await Request.safeGet("/conversation/{conversation_id}/stream_status", {...options,
                    parameters: {path: {conversation_id: conversation}}});
                assertCurrent();
                if (status.status !== "IS_STREAMING") {
                    emit("end", {type: "end", dispatched: false, reason: "inactive"});
                    ended = true;
                    wake?.();
                } else {
                    if (typeof service.resumeCompletionStream !== "function" || typeof service.getStreamOptions !== "function")
                        throw new Error("Provider resume client changed");
                    // Keep the SDK's transport/recovery, adding the same identity guard before each request/retry.
                    const reader = Object.create(service);
                    reader.getStreamOptions = () => {
                        const base = service.getStreamOptions();
                        return {...base, onBeforeRequestStart: attempt => { assertCurrent(); return base.onBeforeRequestStart?.(attempt); },
                            refreshHeadersBeforeAuthRetry: attempt => { assertCurrent(); return base.refreshHeadersBeforeAuthRetry?.(attempt); }};
                    };
                    emit("ready", {type: "ready"});
                    await permission;
                    assertCurrent();
                    const retained = require("PHCh").c(clientScope, conversation, request.prompt, thread.is_temporary_chat === true);
                    const remember = require("PHCh").b(clientScope, request.prompt, thread.is_temporary_chat === true);
                    await consume(callbacks => reader.resumeCompletionStream({request: {conversation_id: conversation, offset: 0},
                        topicId: request.topic ?? retained?.voiceContinuation?.topicId, conduitToken: retained?.token,
                        onResumeToken: token => { assertCurrent(); remember?.(token); }, ...callbacks}));
                }
            } else {
            const config = request.configuration;
            const newTemporary = config.temporaryChat != null;
            const creationFailure = () => { throw Object.assign(new Error("Temporary Chat options changed"), {preparationIssue: "temporary_options_changed"}); };
            if (newTemporary && (typeof config.temporaryChat !== "object" || Array.isArray(config.temporaryChat) ||
                config.temporaryChat.personalized != null && typeof config.temporaryChat.personalized !== "boolean" ||
                conversation != null || config.branchTarget != null || regenerating || config.promptEdit != null || config.questionReply != null || steering || config.queued === true)) creationFailure();
            const verifyTemporaryCreation = async () => {
                if (!newTemporary) return;
                const offered = await temporaryChatOptions({runtime: require, scope: clientScope, workspace: identity.accountId,
                    user: identity.userId, assertCurrent, readDefault: false});
                if (offered.personalization_available !== (typeof config.temporaryChat.personalized === "boolean")) creationFailure();
            };
            if (regenerating !== (config.regeneration != null)) throw new Error("Regeneration mode changed");
            let regenerationHints = [], regenerationSearch;
            const verifyRegeneration = async () => {
                if (!regenerating) return;
                const target = config.regeneration, reply = target?.source?.reply;
                const fail = () => { throw Object.assign(new Error("Retry source changed"), {preparationIssue: "regeneration_changed"}); };
                if (!reply || reply.conversation !== conversation || request.parentMessageId !== target.promptMessage || target.promptNode !== target.promptMessage ||
                    !uuid.test(target.promptMessage) || !Array.isArray(target.existingMessages) || target.existingMessages.includes(request.operationId) ||
                    config.files?.length || config.promptEdit || config.questionReply || steering || config.branchTarget || config.queued || config.disabledPluginIds != null ||
                    (config.projectId ?? null) !== (reply.project ?? null)) fail();
                const graph = await Request.safeGet("/conversation/{conversation_id}", {...options, parameters: {path: {conversation_id: conversation}}});
                assertCurrent();
                if ((graph.conversation_id ?? graph.id) !== conversation || (graph.gizmo_id ?? null) !== (reply.project ?? null) ||
                    graph.is_archived === true || ["tpp", "flora"].includes(graph.conversation_origin) !== config.workMode) fail();
                const existing = Object.entries(graph.mapping ?? {}).map(([id, node]) => node.message?.id || id);
                const sorted = values => JSON.stringify([...new Set(values)].sort());
                if (sorted(existing) !== sorted(target.existingMessages) || Object.values(graph.mapping).some(node => node.message?.author?.name?.startsWith("canmore."))) fail();
                let cursor = reply.head; const seen = new Set();
                while (cursor != null && !seen.has(cursor)) { seen.add(cursor); const node = graph.mapping[cursor]; if (!node) fail(); cursor = node.parent; }
                if (cursor != null || !seen.has(reply.node) || !seen.has(target.promptNode)) fail();
                cursor = reply.node;
                const between = new Set();
                while (cursor != null && cursor !== target.promptNode && !between.has(cursor)) {
                    between.add(cursor); const node = graph.mapping[cursor]; if (!node || node.message?.author?.role === "user") fail(); cursor = node.parent;
                }
                if (cursor !== target.promptNode) fail();
                const source = graph.mapping[reply.node]?.message, prompt = graph.mapping[target.promptNode]?.message;
                const meta = source?.metadata ?? {}, pm = prompt?.metadata ?? {};
                if (source?.id !== reply.message || source.author?.role !== "assistant" || source.author.name != null ||
                    source.channel != null && source.channel !== "final" || source.recipient != null && source.recipient !== "all" ||
                    source.status === "in_progress" || source.end_turn !== true && source.status !== "finished_successfully" ||
                    meta.is_message_fragment === true || meta.is_visually_hidden_from_conversation === true || meta.is_visually_hidden_reasoning_group === true ||
                    meta.is_thinking_preamble_message === true || meta.reasoning_status != null || meta.summary_type === "raw_cot" ||
                    meta.codex_optimistic_steering_assistant === true || meta.codex_sub_agent_activity != null || meta.codex_collab_agent_tool_call != null || meta.dil_v2_reasoning != null ||
                    ["b1de6e2_s", "b1de6e2_rm", "n7jupd_message", "image_gen_async"].some(key => meta[key]) ||
                    prompt?.id !== target.promptMessage || prompt.author?.role !== "user" || pm.is_user_system_message === true || pm.is_contextual_retry_user_message === true ||
                    pm.codex_optimistic_steering_user === true || pm.is_visually_hidden_from_conversation === true) fail();
                const stable = value => JSON.stringify(value, (_, item) => item && !Array.isArray(item) && typeof item === "object" ? Object.fromEntries(Object.keys(item).sort().map(key => [key, item[key]])) : item);
                const actual = Object.fromEntries(["author", "content", "channel", "recipient", "status", "end_turn"].map(key => [key, source[key] ?? null]));
                actual.metadata = Object.fromEntries(["is_message_fragment", "is_merged_message"].map(key => [key, meta[key] ?? null]));
                const expected = JSON.parse(reply.snapshot); if (expected.metadata) delete expected.metadata.can_save;
                if (stable(actual) !== stable(expected)) fail();
                const actualPrompt = Object.fromEntries(["author", "content", "channel", "recipient"].map(key => [key, prompt[key] ?? null]));
                actualPrompt.metadata = Object.fromEntries(["system_hints", "attachments", "content_references", "is_user_system_message", "is_contextual_retry_user_message"].map(key => [key, pm[key] ?? null]));
                if (stable(actualPrompt) !== stable(JSON.parse(target.promptSource))) fail();
                const children = graph.mapping[target.promptNode].children;
                if (children != null && !Array.isArray(children)) fail();
                const count = children?.length ?? Object.values(graph.mapping).filter(node => node.parent === target.promptNode).length;
                if (count !== target.variantCount) fail();
                const status = await Request.safeGet("/conversation/{conversation_id}/stream_status", {...options, parameters: {path: {conversation_id: conversation}}});
                if (status.status !== "COMPLETE") fail();
                const hints = Array.isArray(pm.system_hints) ? pm.system_hints.filter(hint => typeof hint === "string") : [];
                regenerationHints = require("rxj0").f(hints.filter(hint => hint !== "search"), require("rxj0").j(clientScope, conversation));
                regenerationSearch = hints.includes("search") ? true : undefined;
                assertCurrent();
            };
            const verifyBranch = async () => {
                const branch = config.branchTarget;
                if (branch == null) return;
                const target = branch.reply;
                const fail = () => { throw Object.assign(new Error("Branch source changed"), {preparationIssue: "branch_changed"}); };
                if (conversation || steering || config.promptEdit || config.questionReply || config.queued || config.disabledPluginIds != null ||
                    !target || !uuid.test(target.conversation) || !uuid.test(target.node) || request.parentMessageId !== target.node ||
                    typeof target.head !== "string" || typeof target.message !== "string" || (target.project ?? null) !== (config.projectId ?? null) ||
                    typeof target.snapshot !== "string" || target.snapshot.length > 1000000) fail();
                const graph = await Request.safeGet("/conversation/{conversation_id}", {...options,
                    parameters: {path: {conversation_id: target.conversation}}});
                assertCurrent();
                if ((graph.conversation_id ?? graph.id) !== target.conversation || (graph.gizmo_id ?? null) !== (target.project ?? null)) fail();
                const seen = new Set(); let cursor = target.head;
                while (cursor != null && !seen.has(cursor)) {
                    seen.add(cursor); const node = graph.mapping?.[cursor]; if (!node) fail(); cursor = node.parent;
                }
                if (cursor != null || !seen.has(target.node)) fail();
                const message = graph.mapping[target.node]?.message, metadata = message?.metadata ?? {};
                if (message?.id !== target.message || message.author?.role !== "assistant" || message.author.name != null ||
                    message.channel != null && message.channel !== "final" || message.recipient != null && message.recipient !== "all" ||
                    message.status === "in_progress" || message.end_turn !== true && message.status !== "finished_successfully" ||
                    metadata.is_message_fragment === true || metadata.is_thinking_preamble_message === true ||
                    metadata.is_visually_hidden_from_conversation === true || metadata.is_visually_hidden_reasoning_group === true ||
                    metadata.codex_optimistic_steering_assistant === true || metadata.codex_optimistic_steering_user === true ||
                    metadata.summary_type === "raw_cot" || metadata.reasoning_status != null || metadata.dil_v2_reasoning != null ||
                    Object.hasOwn(metadata, "codex_sub_agent_activity") || Object.hasOwn(metadata, "codex_collab_agent_tool_call") ||
                    ["thoughts", "reasoning_recap", "hidden_reasoning"].includes(message.content?.content_type)) fail();
                const expected = JSON.parse(target.snapshot);
                const snapshot = Object.fromEntries(["author", "content", "channel", "recipient", "status", "end_turn"].map(key => [key, message[key] ?? null]));
                snapshot.metadata = Object.fromEntries(["is_message_fragment", "is_merged_message"].map(key => [key, metadata[key] ?? null]));
                if (expected.metadata) delete expected.metadata.can_save;
                const stable = value => JSON.stringify(value, (_, item) => item && !Array.isArray(item) && typeof item === "object" ?
                    Object.fromEntries(Object.keys(item).sort().map(key => [key, item[key]])) : item);
                if (stable(snapshot) !== stable(expected)) fail();
            };
            const verifyQueued = async thread => {
                if (config.queued !== true) return;
                const fail = issue => { throw Object.assign(new Error("Queued reply changed"), {queueChanged: true, preparationIssue: issue}); };
                if (!conversation || steering || config.promptEdit != null || config.questionReply != null ||
                    (thread.conversation_id || thread.id) !== conversation) fail("queue_scope");
                if (thread.current_node !== request.parentMessageId || !thread.mapping?.[request.parentMessageId] || thread.is_archived === true)
                    fail("queue_head");
                const status = await Request.safeGet("/conversation/{conversation_id}/stream_status", {...options,
                    parameters: {path: {conversation_id: conversation}}});
                assertCurrent();
                if (status.status !== "COMPLETE") fail("queue_active");
            };
            const catalogue = await Request.safeGet("/models", {...options,
                parameters: {query: {iim: false, include_icons: false, is_gizmo: false, merged: true}}});
            const offeredModel = current => {
                const model = current.models?.find(row => row.slug === config.model);
                const eligible = current.versions?.some(version => version.enabled !== false && version.disabled !== true &&
                    version.is_model_range !== true && version.slugs?.includes(config.model));
                return model && (eligible || current.default_model_slug === config.model) &&
                    (model.is_work_mode_model === true) === config.workMode ? model : null;
            };
            const model = offeredModel(catalogue);
            if (!model) throw new Error("Model unavailable");
            if (config.effort != null) {
                if (!model.thinking_efforts?.some(option => option.thinking_effort === config.effort && option.enabled !== false && option.disabled !== true))
                    throw new Error("Effort unavailable");
                if (config.workMode) {
                    const preferences = await Request.safeGet("/settings/user", options);
                    const visibility = preferences.settings?.model_picker_reasoning_effort_visibility;
                    const enabled = Array.isArray(visibility?.enabled) ? visibility.enabled : visibility && typeof visibility === "object"
                        ? Object.keys(visibility).filter(key => visibility[key] === true) : null;
                    const key = {min: "low", standard: "medium", extended: "high", xhigh: "xhigh", max: "max", ultra: "ultra", zero: "none"}[config.effort];
                    if (enabled && key && !enabled.includes(key)) throw new Error("Effort unavailable");
                } else {
                    const presets = (catalogue.versions || []).filter(version => version.enabled !== false && version.disabled !== true)
                        .flatMap(version => version.intelligence_presets || [])
                        .filter(option => option.model_slug === config.model && option.thinking_effort === config.effort && option.preset_type != null);
                    if (presets.length && !presets.some(option => option.preset_type === "available")) throw new Error("Effort unavailable");
                }
            }
            let origin = config.workMode ? "tpp" : undefined;
            let temporary = newTemporary;
            await verifyTemporaryCreation();
            let editedMessage = null;
            const verifyTemporary = async () => {
                if (!temporary || !conversation) return;
                const fresh = await Request.safeGet("/conversation/{conversation_id}", {...options,
                    parameters: {path: {conversation_id: conversation}}});
                assertCurrent();
                if ((fresh.conversation_id ?? fresh.id) !== conversation || fresh.is_temporary_chat !== true ||
                    fresh.is_archived === true || !fresh.mapping?.[request.parentMessageId])
                    throw Object.assign(new Error("Temporary chat changed"), {preparationIssue: "temporary_changed"});
            };
            const verifyComposerTool = async (knownCatalogue = null) => {
                if (config.tool == null) return;
                const fail = () => { throw Object.assign(new Error("Tool unavailable"), {preparationIssue: "tool_unavailable"}); };
                if (typeof config.tool !== "string" || !/^[a-z][a-z0-9_]{0,63}$/.test(config.tool) ||
                    steering || regenerating || config.promptEdit != null || config.questionReply != null) fail();
                const parameters = {exclude_logo: true, mode: "basic", gizmo_id: config.projectId ?? undefined};
                const [hints, freshModels] = await Promise.all([
                    Request.safeGet("/system_hints", {...options, parameters: {query: parameters}}),
                    knownCatalogue ?? Request.safeGet("/models", {...options,
                        parameters: {query: {iim: false, include_icons: false, is_gizmo: false, merged: true}}}),
                ]);
                assertCurrent();
                const freshModel = offeredModel(freshModels);
                if (!freshModel) fail();
                let currentTemporary = temporary;
                if (conversation) {
                    const fresh = await Request.safeGet("/conversation/{conversation_id}", {...options, parameters: {path: {conversation_id: conversation}}});
                    if ((fresh.conversation_id || fresh.id) !== conversation || (fresh.gizmo_id ?? null) !== (config.projectId ?? null)) fail();
                    currentTemporary = fresh.is_temporary_chat === true;
                }
                const capabilities = {};
                for (const name of ["chatgpt.image-generation", "chatgpt.cme"]) {
                    const value = clientScope.get(require("StMt").a, {name})?.isCapable;
                    if (typeof value !== "boolean") fail();
                    capabilities[name] = value;
                }
                const tools = composerToolOffers({hints: hints.system_hints, model: freshModel, project: config.projectId,
                    workMode: config.workMode, temporary: currentTemporary, capabilities});
                if (!tools.some(tool => tool.id === config.tool && tool.available)) fail();
                assertCurrent();
            };
            const contextFailure = issue => { throw Object.assign(new Error("New-chat context unavailable"), {preparationIssue: issue}); };
            const verifyNewChatContext = async () => {
            if (config.projectId != null && !conversation) {
                if (!/^g-p-[0-9a-f]{32}$/i.test(config.projectId)) contextFailure("project_invalid");
                let project;
                try {
                    project = await Request.safeGet("/gizmos/{gizmo_id_or_short_url}", {...options,
                        parameters: {path: {gizmo_id_or_short_url: config.projectId}, query: {include_file_limits: true}}});
                } catch (failure) { contextFailure(failure?.status === 423 ? "project_locked" : "project_unavailable"); }
                assertCurrent();
                if (project?.gizmo?.id !== config.projectId) contextFailure("project_changed");
                if (require("wVX4").f(project) !== true) contextFailure("project_chat_unavailable");
                if (config.workMode && require("wVX4").e(project) !== true) contextFailure("project_work_unavailable");
            }
            if (config.disabledPluginIds != null) {
                const ids = config.disabledPluginIds;
                if (!config.workMode || conversation || steering || config.promptEdit || config.questionReply ||
                    !Array.isArray(ids) || ids.length > 4096 || new Set(ids).size !== ids.length ||
                    ids.some(id => typeof id !== "string" || !/^[A-Za-z0-9][A-Za-z0-9_.-]{0,255}$/.test(id))) contextFailure("plugin_configuration");
                if (ids.length) {
                    await require.e(878089);
                    const installed = new Set(), seen = new Set();
                    let cursor;
                    do {
                        const page = await require("kK7d").CodexRequest.safeGet("/ps/plugins/installed", {...options,
                            additionalHeaders: {"OAI-Product-Sku": "PROMPT_TEXT_AREA"},
                            parameters: {query: {limit: 1000, includeExtensions: true, pageToken: cursor}}});
                        assertCurrent();
                        if (!Array.isArray(page.plugins) || !page.pagination) contextFailure("plugin_unavailable");
                        page.plugins.forEach(plugin => { if (typeof plugin.id === "string") installed.add(plugin.id); });
                        cursor = page.pagination.next_page_token;
                        if (cursor != null && (typeof cursor !== "string" || !cursor || cursor.length > 4096 || seen.has(cursor))) contextFailure("plugin_unavailable");
                        if (cursor != null) seen.add(cursor);
                    } while (cursor != null);
                    if (ids.some(id => !installed.has(id))) contextFailure("plugin_unavailable");
                }
            }
            };
            await verifyNewChatContext();
            await verifyBranch();
            await verifyRegeneration();
            if (config.questionReply != null) await Promise.all([require.e(505159), require.e(425075)]);
            if (conversation) {
                if (!uuid.test(conversation)) throw new Error("Invalid conversation");
                const thread = await Request.safeGet("/conversation/{conversation_id}", {...options,
                    parameters: {path: {conversation_id: conversation}}});
                await verifyQueued(thread);
                if (!thread.mapping?.[request.parentMessageId] || thread.is_archived === true) throw new Error("Reply point unavailable");
                origin = thread.conversation_origin ?? origin;
                temporary = thread.is_temporary_chat === true;
                if (config.projectId != null && thread.gizmo_id !== config.projectId) throw new Error("Project changed");
                if (steering) await verifySteering(thread);
                if (config.promptEdit != null) {
                    const edit = config.promptEdit;
                    const fail = issue => { throw Object.assign(new Error("Edited prompt changed"), {editChanged: true, preparationIssue: issue}); };
                    const mode = edit.mode ?? "CHAT_BRANCH";
                    const workEdit = mode === "WORK_FOLLOWUP";
                    if (!["CHAT_BRANCH", "WORK_FOLLOWUP"].includes(mode) || (origin === "tpp") !== workEdit || config.workMode !== workEdit ||
                        config.questionReply != null || config.files?.length || edit.conversation !== conversation ||
                        (workEdit ? edit.node : edit.parent) !== request.parentMessageId || edit.message === request.operationId ||
                        typeof edit.source !== "string" || edit.source.length > 512 * 1024 || request.text !== request.text.trim()) fail("edit_scope");
                    if (workEdit && (edit.node !== edit.message || thread.current_node !== edit.head)) fail("edit_head");
                    const visited = new Set();
                    let cursor = edit.head;
                    while (cursor && cursor !== edit.node && !visited.has(cursor)) {
                        visited.add(cursor);
                        cursor = thread.mapping[cursor]?.parent;
                    }
                    const node = thread.mapping[edit.node];
                    const original = node?.message;
                    if (cursor !== edit.node || node?.parent !== edit.parent || original?.id !== edit.message ||
                        original?.author?.role !== "user" || Object.values(thread.mapping).filter(row => row.message?.id === edit.message).length !== 1) fail("edit_source");
                    const stable = value => value == null ? "null" : Array.isArray(value) ? "[" + value.map(stable).join(",") + "]"
                        : typeof value === "object" ? "{" + Object.keys(value).sort().map(key => JSON.stringify(key) + ":" + stable(value[key])).join(",") + "}"
                        : JSON.stringify(value);
                    const snapshot = Object.fromEntries(["author", "content", "metadata", "channel", "recipient"].map(key => [key, original[key] ?? null]));
                    if (stable(snapshot) !== stable(JSON.parse(edit.source))) fail("edit_revision");
                    await require.e(505159);
                    if (require("AuIy").o(original) || original.metadata?.codex_optimistic_steering_user === true ||
                        require("iqEK").e(original.metadata).some(file => file.isBigPaste === true) ||
                        typeof original.metadata?.targeted_reply === "string" || typeof original.metadata?.targeted_reply_label === "string" ||
                        !["text", "multimodal_text"].includes(original.content?.content_type)) fail("edit_kind");
                    // Work's own edit controller does not pass Chat system hints to the constructor.
                    const hints = workEdit ? [] : original.metadata?.system_hints ?? [];
                    if (!Array.isArray(hints) || hints.some(hint => typeof hint !== "string")) fail("edit_hints");
                    const result = require("a1Qm").a({message: original, prompt: request.text, systemHints: hints});
                    if (result.extraDeveloperInstructionMessages?.length || result.message?.author?.role !== "user") fail("edit_constructor");
                    const files = metadata => require("iqEK").e(metadata).map(file =>
                        [file.fileId ?? null, file.libraryFileId ?? null, file.name ?? null, file.mimeType ?? null]);
                    const media = content => (content.parts || []).filter(part => typeof part !== "string");
                    if (stable(files(original.metadata)) !== stable(files(result.message.metadata)) ||
                        stable(media(original.content)) !== stable(media(result.message.content))) fail("edit_attachments");
                    editedMessage = {...result.message, id: request.operationId,
                        ...(workEdit ? {metadata: {...result.message.metadata, requested_model_slug: config.model}} : {})};
                    const status = await Request.safeGet("/conversation/{conversation_id}/stream_status", {...options,
                        parameters: {path: {conversation_id: conversation}}});
                    if (status.status === "IS_STREAMING") fail("edit_active");
                }
                verifyQuestion(thread);
            }
            else if (config.questionReply != null || config.promptEdit != null || steering || config.queued === true) throw new Error("A source requires its conversation");
            const parts = [];
            const attachments = [];
            for (const file of config.files || []) {
                const node = await Request.safeGet("/files/library/files/{id}/node", {...options, parameters: {path: {id: file.libraryId}}});
                if (node.id !== file.libraryId || node.file_id !== file.fileId) throw new Error("Attachment changed");
                attachments.push({id: file.fileId, library_file_id: file.libraryId, name: file.name, mime_type: file.mime});
                if (file.mime.startsWith("image/")) {
                    const width = node.width ?? node.metadata?.width;
                    const height = node.height ?? node.metadata?.height;
                    if (!Number.isSafeInteger(width) || !Number.isSafeInteger(height)) throw new Error("Image dimensions unavailable");
                    parts.push({content_type: "image_asset_pointer", asset_pointer: file.fileId.startsWith("file_")
                        ? "sediment://" + file.fileId : "file-service://" + file.fileId, width, height});
                }
            }
            parts.push(request.text);
            await verifyComposerTool(catalogue);
            emit("ready", {type: "ready"});
            await permission;
            assertCurrent();
            await verifyComposerTool();
            await verifyNewChatContext();
            await verifyBranch();
            await verifyRegeneration();
            await verifyTemporary();
            await verifyTemporaryCreation();
            if (config.queued === true) {
                const current = await Request.safeGet("/conversation/{conversation_id}", {...options,
                    parameters: {path: {conversation_id: conversation}}});
                await verifyQueued(current);
                assertCurrent();
            }
            const message = editedMessage ?? {id: request.operationId, author: {role: "user"},
                content: {content_type: parts.length > 1 ? "multimodal_text" : "text", parts},
                metadata: {attachments, ...(config.tool != null ? {system_hints: [config.tool]} : {}), ...(config.workMode ? {requested_model_slug: config.model} : {})}};
            if (steering) {
                const target = config.steering;
                // Recheck after the journal grants permission; the first preflight may have become stale.
                const current = await Request.safeGet("/conversation/{conversation_id}", {...options,
                    parameters: {path: {conversation_id: conversation}}});
                await verifySteering(current);
                verifyQuestion(current);
                message.metadata = {...message.metadata, chime_version: target.identity.chime,
                    ...(target.identity.chime === 3 ? {turn_id: target.identity.turn} : {}),
                    ...(target.identity.exchange != null ? {turn_exchange_id: target.identity.exchange} : {})};
                await service.steerCompletion({action: "next", model: config.model, thinking_effort: config.effort ?? undefined,
                    history_and_training_disabled: temporary || undefined,
                    parent_message_id: request.parentMessageId, messages: [message], conversation_id: conversation,
                    conversation_origin: origin, async_task_id: target.identity.chime === 2 ? "pro" : "thinking",
                    conversation_mode: config.projectId ? {kind: "gizmo_interaction", gizmo_id: config.projectId} : {kind: "primary_assistant"},
                    gizmo_id: config.projectId ?? undefined, timezone_offset_min: new Date().getTimezoneOffset(),
                    timezone: Intl.DateTimeFormat().resolvedOptions().timeZone}, request.operationId,
                    {expectedIdentity: identity, expectedAccountId: identity.accountId, assertRequestCurrent: assertCurrent,
                        onRequestStart: () => { assertCurrent(); dispatched = true; emit("dispatch", {type: "dispatch"}); }});
                emit("end", {type: "end", dispatched, reason: "steer_acknowledged"});
                ended = true;
                wake?.();
            } else {
            const remember = require("PHCh").b(clientScope, regenerating ? config.regeneration.promptMessage : request.operationId, temporary);
            await consume(callbacks => service.startCompletionStream({
                request: {action: regenerating ? "variant" : "next", model: config.model, thinking_effort: config.effort ?? undefined,
                    history_and_training_disabled: temporary || undefined,
                    ...(newTemporary && config.temporaryChat.personalized != null ? {temporary_chat_requests_personalization: config.temporaryChat.personalized} : {}),
                    parent_message_id: request.parentMessageId, messages: regenerating ? [] : [message],
                    ...(config.tool != null ? {system_hints: [config.tool]} : {}),
                    ...(regenerating ? {regeneration_source: "try_again", variant_purpose: config.regeneration.variantCount === 1 ? "comparison_implicit" : "none",
                        enable_message_followups: true, system_hints: regenerationHints.length ? regenerationHints : undefined, force_use_search: regenerationSearch} : {}),
                    conversation_id: conversation ?? undefined, conversation_origin: origin,
                    branching_from_conversation_id: config.branchTarget?.reply.conversation,
                    branching_from_message_id: config.branchTarget?.reply.message,
                    conversation_mode: config.projectId ? {kind: "gizmo_interaction", gizmo_id: config.projectId} : {kind: "primary_assistant"},
                    gizmo_id: config.projectId ?? undefined, timezone_offset_min: new Date().getTimezoneOffset(),
                    disabled_plugin_ids: config.disabledPluginIds ?? undefined,
                    timezone: Intl.DateTimeFormat().resolvedOptions().timeZone},
                expectedIdentity: identity, expectedAccountId: identity.accountId, assertRequestCurrent: assertCurrent,
                startupSignal: startup.signal,
                onResumeToken: token => { assertCurrent(); remember?.(token); },
                onRequestStart: () => { dispatched = true; emit("dispatch", {type: "dispatch"}); },
                ...callbacks,
            }));
            }
            }
        } catch (failure) {
            emit("end", {type: "end", dispatched, issue: failure?.preparationIssue, reason: failure?.questionChanged ? "question_changed" : failure?.editChanged ? "edit_changed" : failure?.steeringChanged ? "steer_changed" : failure?.queueChanged ? "queue_changed" : "unavailable"});
            ended = true;
            wake?.();
        }
        await draining;
    };
    window.addEventListener("message", receive);
    setTimeout(() => window.removeEventListener("message", receive), 10000);
    return true;
}
