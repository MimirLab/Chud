const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
assert.equal(typeof vm.SyntheticModule, 'function', 'Run node --experimental-vm-modules verification/fixtures/turn-adapter.cjs');
const {webcrypto, createHash} = require('node:crypto');
const toolsSource = fs.readFileSync('app/src/main/assets/composer-tools.js', 'utf8');
const source = fs.readFileSync('app/src/main/assets/turn-source.js', 'utf8').replace('/*CHUD_COMPOSER_TOOLS*/','return ('+toolsSource+')(input);').replace('/*CHUD_TEMPORARY_CHAT*/', 'return ('+fs.readFileSync('app/src/main/assets/temporary-chat.js', 'utf8')+')(input);');
const scopeHash = createHash('sha256').update(JSON.stringify(['fixture-user', 'fixture-account'])).digest('hex');
const input = '00000000-0000-4000-8000-a00000001004';
const parent = '00000000-0000-4000-8000-a00000001020';
const conversation = '00000000-0000-4000-8000-a00000001042';
const workNode = '00000000-0000-4000-8000-a00000001023';
const editOriginal = {id: 'edit-original-source', author: {role: 'user'}, content: {content_type: 'multimodal_text',
    parts: [{content_type: 'image_asset_pointer', asset_pointer: 'sediment://file_old', width: 32, height: 16}, 'Original prompt']},
    metadata: {attachments: [{id: 'file_old', name: 'Original.png', mime_type: 'image/png'}], system_hints: ['search']}};
const editSource = JSON.stringify(Object.fromEntries(['author', 'content', 'metadata', 'channel', 'recipient'].map(key => [key, editOriginal[key] ?? null])));
const editTarget = {conversation, head: 'old-reply', node: 'original', message: editOriginal.id, parent, source: editSource};

async function run(overrides = {}, mode = 'success') {
    const request = {nonce: 'fixture-nonce', scope: scopeHash, operationId: input, parentMessageId: parent,
        text: 'Synthetic request', configuration: {model: 'fixture-model', effort: 'extended', workMode: true,
            conversationId: conversation, files: [{fileId: 'file_fixture', libraryId: 'node_fixture', name: 'Fixture.png', mime: 'image/png'}]},
        ...overrides};
    const events = [];
    let listener;
    let buffer = '';
    let calls = 0;
    let steers = 0;
    let graphReads = 0;
    let toolReads = 0;
    let projectReads = 0;
    let pluginReads = 0;
    let resumes = 0;
    let stops = 0;
    let releases = 0;
    let retained = false;
    let rememberedPrompt;
    let rememberedTemporary;
    let selectedTopic;
    const topicListeners = {};
    let sent;
    let resolveClosed;
    const closed = new Promise(resolve => { resolveClosed = resolve; });
    let activityReceived;
    const activityObserved = new Promise(resolve => { activityReceived = resolve; });
    let replyReceived;
    const replyDelivered = new Promise(resolve => { replyReceived = resolve; });
    const port = {onmessage: null, close: resolveClosed, postMessage(frame) {
        if (frame.startsWith('C')) { buffer += frame.slice(1); return; }
        assert.equal(frame, 'D');
        const event = JSON.parse(buffer);
        buffer = '';
        assert.equal(event.scope, request.scope);
        events.push(event);
        if (event.type === 'activity') activityReceived();
        if (event.type === 'message' && event.message.id === 'reply') replyReceived();
        queueMicrotask(() => {
            if (event.type === 'ready' && !['unpermitted', 'edit-unpermitted', 'edit-work-unpermitted', 'steer-unpermitted', 'queue-unpermitted', 'regen-unpermitted'].includes(mode)) port.onmessage({data: 'P'});
            if (event.type === 'ready' && ['unpermitted', 'edit-unpermitted', 'edit-work-unpermitted', 'steer-unpermitted', 'queue-unpermitted', 'regen-unpermitted'].includes(mode)) queueMicrotask(() => port.onmessage({data: 'X'}));
            port.onmessage({data: 'A'});
            if (mode === 'watch' && event.type === 'ready') {
                topicListeners.conversations({type: 'conversation-update', payload: {conversation_id: 'foreign', update_type: 'stream-handoff', update_content: {private: 'FOREIGN_FEED_VALUE'}}});
                topicListeners.conversations({type: 'conversation-update', payload: {conversation_id: conversation, update_type: 'stream-handoff', update_content: {type: 'stream_handoff', turn_exchange_id: 'exchange', options: [{type: 'subscribe_ws_topic', topic_id: 'conv-turn-low-ttl-fixture'}]}}});
            }
            if (mode === 'watch' && event.type === 'handoff') port.onmessage({data: 'X'});
            if (mode === 'stop' && event.type === 'input') port.onmessage({data: 'S'});
        });
    }};
    const token = {id: 'app-scope'};
    const chain = new Map([[token.id, {token}]]);
    let identityReads = 0;
    const scope = {get(key) {
        if (key === 'temporary-key') return mode === 'creation-key-missing' || mode === 'creation-cancel' ? null : JSON.stringify(['fixture-user','fixture-account']);
        if (key === 'flags-loading') return mode === 'creation-flags-loading';
        if (key === 'flags-engine') return {getLayer: () => ({get: (field, fallback) => field === 'enabled' ? true : fallback}),
            getFeatureGate: () => ({value: mode !== 'creation-unavailable' && !(mode === 'creation-withdrawn' && events.some(e => e.type === 'ready'))})};
        if (key === 'account-structure') return {accountStructure: 'personal'};
        if (mode === 'creation-account-after-permission' && events.some(e => e.type === 'ready') && key === 'account') return 'foreign-account';
        if (key === 'capability') return {isCapable: mode !== 'tool-account-denied' && !(mode === 'tool-capability-changed' && toolReads > 1)};
        if ((key === 'account' || key === 'user') && mode.startsWith('identity-')) {
            identityReads++;
            if (mode === 'identity-missing' || mode === 'identity-cancel' || identityReads <= 2) return undefined;
            if (mode === 'identity-foreign') return 'foreign-identity';
        }
        if (mode === 'temporary-account-after-permission' && graphReads > 1 && key === 'account') return 'foreign-account';
        return key === 'account' ? 'fixture-account' : key === 'user' ? 'fixture-user' : service;
    }};
    let streamOptions;
    const service = {
        async steerCompletion(body, traceId, options) {
            steers++;
            options.assertRequestCurrent();
            assert.equal(traceId, input);
            assert.equal(options.expectedAccountId, 'fixture-account');
            assert.deepEqual(JSON.parse(JSON.stringify(options.expectedIdentity)), {accountId: 'fixture-account', userId: 'fixture-user'});
            sent = body;
            options.onRequestStart();
            if (mode === 'steer-error') throw new Error('Synthetic uncertain reply');
        },
        getStreamOptions() { return {onBeforeRequestStart() {}}; },
        resumeCompletionStream(options) {
            resumes++;
            if (mode === 'follow-unavailable') { options.onError({responseStatus: 404, errorCode: 'tokenless_resume_unavailable'}); return 'resumed-stream'; }
            selectedTopic = options.topicId;
            if (mode === 'follow-token') assert.equal(options.conduitToken, 'SYNTHETIC_PRIVATE_RESUME_TOKEN');
            assert.deepEqual(JSON.parse(JSON.stringify(options.request)), {conversation_id: conversation, offset: 0});
            this.getStreamOptions().onBeforeRequestStart({});
            options.onUpdate({type: 'message', conversationId: conversation, message: {id: 'resumed', author: {role: 'assistant'}, content: {content_type: 'text', parts: ['Resumed reply']}}});
            options.onComplete({reason: 'done'});
            return 'resumed-stream';
        },
        async startCompletionStream(options) {
            calls++;
            options.assertRequestCurrent();
            assert.deepEqual(JSON.parse(JSON.stringify(options.expectedIdentity)), {accountId: 'fixture-account', userId: 'fixture-user'});
            sent = options.request;
            streamOptions = options;
            options.onRequestStart();
            options.onResumeToken({conversationId: conversation, resumeToken: 'SYNTHETIC_PRIVATE_RESUME_TOKEN'});
            if (mode === 'rejected') { options.onError({status: 403}); return {streamRequestId: 'fixture-stream'}; }
            options.onUpdate({type: 'async-status', conversationId: conversation, asyncStatus: 'STREAMING', internal: 'UNQUALIFIED_EVENT_BODY'});
            options.onUpdate({type: 'unknown-event', conversationId: conversation, internal: 'UNQUALIFIED_EVENT_BODY'});
            if (mode === 'live') await activityObserved;
            const writingPatch = (key, content) => ({type:'writing-blocks-metadata-patch',conversationId:conversation,
                patch:{type:'writing_blocks_metadata_patch',message_id:'reply',writing_blocks:{[key]:{index:0,content}}}});
            if (mode === 'writing-before-message') options.onUpdate(writingPatch('doc','Superseded hint'));
            if (!request.configuration.regeneration) options.onUpdate({type: 'message', conversationId: conversation, message: {id: input, author: {role: 'user'}, content: {content_type: 'text', parts: [request.text]}}});
            options.onUpdate({type: 'message', conversationId: conversation, message: {id: 'reply', author: {role: 'assistant'}, content: {content_type: 'text', parts: ['First']}}});
            options.onUpdate({type: 'message', conversationId: conversation, message: {id: 'reply', author: {role: 'assistant'}, content: {content_type: 'text', parts: ['Final']}}});
            if (mode.startsWith('writing-') && mode !== 'writing-before-message') {
                if (mode === 'writing-separate') await replyDelivered;
                options.onUpdate(writingPatch('first','First document'));
                options.onUpdate(writingPatch('second','Second document'));
                if (mode === 'writing-replaced') options.onUpdate({type:'message',conversationId:conversation,
                    message:{id:'reply',author:{role:'assistant'},content:{content_type:'text',parts:['Fresh full snapshot']},metadata:{writing_blocks:{}}}});
            }
            if (mode !== 'stop') options.onComplete({reason: 'done'});
            return {streamRequestId: 'fixture-stream'};
        },
        async stopCompletion(body) {
            stops++;
            assert.equal(body.conversation_id, conversation);
            streamOptions.onComplete({reason: 'aborted'});
        },
        cancelStream() {},
    };
    const Request = {async safeGet(path, options) {
        options.assertRequestCurrent();
        if (path === '/system_hints') {
            toolReads++;
            assert.equal(options.parameters.query.mode,'basic');assert.equal(options.parameters.query.exclude_logo,true);
            return {system_hints:mode==='tool-removed'||mode==='tool-removed-after-permission'&&toolReads>1?[]:
                [{system_hint:request.configuration.tool,name:'Synthetic tool',required_features:[],required_models:[],required_conversation_modes:[],allow_in_temporary_chat:mode!=='tool-temporary-denied'}]};
        }
        if (path === '/gizmos/{gizmo_id_or_short_url}') {
            projectReads++;
            assert.equal(options.parameters.path.gizmo_id_or_short_url, request.configuration.projectId);
            if(mode === 'context-locked' || mode === 'context-lock-after-permit' && projectReads > 1) throw {status:423};
            return {gizmo:{id:mode==='context-wrong-project'?'g-p-'+'2'.repeat(32):request.configuration.projectId}};
        }
        if (path === '/ps/plugins/installed') {
            pluginReads++;
            assert.equal(options.additionalHeaders['OAI-Product-Sku'],'PROMPT_TEXT_AREA');
            return {plugins:mode==='context-plugin-missing'||mode==='context-plugin-removed-after-permit'&&pluginReads>1?[]:[{id:'plugin-off'}],
                pagination:{next_page_token:mode==='context-plugin-cycle'?'again':null}};
        }
        if (path === '/models') return {default_model_slug: mode==='tool-model-withdrawn-after-permission'&&toolReads>1?'another-model':'fixture-model',
            versions: [{enabled: !(mode==='tool-model-withdrawn-after-permission'&&toolReads>1), slugs: ['fixture-model']}],
            models: [{slug: 'fixture-model', is_work_mode_model: mode.startsWith('tool') || mode.startsWith('temporary') || mode.startsWith('creation') ? request.configuration.workMode : mode.startsWith('edit-work-') || !mode.startsWith('edit') && mode !== 'regen-chat', thinking_efforts: [{thinking_effort: 'extended'}]}]};
        if (path === '/settings/user') return {settings: {model_picker_reasoning_effort_visibility: {enabled: ['high']}}};
        if (path === '/conversation/{conversation_id}') {
            graphReads++;
            if (mode.startsWith('temporary')) {
                if (mode === 'temporary-denied-after-permission' && graphReads > 1) throw {status:403};
                return {conversation_id:mode==='temporary-foreign-after-permission'&&graphReads>1?'foreign':conversation,
                    is_temporary_chat:!(mode==='temporary-saved-after-permission'&&graphReads>1),
                    is_archived:mode==='temporary-archived-after-permission'&&graphReads>1,
                    mapping:mode==='temporary-parent-removed-after-permission'&&graphReads>1?{}:{[parent]:{}},conversation_origin:request.configuration.workMode?'tpp':undefined};
            }
            if (mode.startsWith('tool')) return {conversation_id:conversation,gizmo_id:request.configuration.projectId??null,is_temporary_chat:mode==='tool-temporary-denied',mapping:{[parent]:{}}};
            if (mode.startsWith('regen')) {
                const target = request.configuration.regeneration, reply = target.source.reply;
                const prompt = {id: parent, author:{role:'user'}, content:{content_type:'multimodal_text',parts:['Original prompt']},metadata:{system_hints:['search','reason'],attachments:[{id:'original-file',name:'Original.txt'}]}};
                const source = {id:'selected-source',author:{role:'assistant'},content:{content_type:'text',parts:['Original answer']},channel:'final',status:'finished_successfully',end_turn:true,metadata:{can_save:false}};
                if (mode==='regen-source'||mode==='regen-stale-after-permit'&&graphReads>2) source.content.parts=['Changed source'];
                if (mode==='regen-file') prompt.metadata.attachments[0].id='changed-file';
                if (mode==='regen-hidden') source.metadata.is_visually_hidden_from_conversation=true;
                if (mode==='regen-system') prompt.metadata.is_user_system_message=true;
                return {conversation_id:mode==='regen-conversation'?'foreign':conversation,conversation_origin:mode==='regen-chat'?undefined:'tpp',gizmo_id:mode==='regen-project'?'g-p-'+'2'.repeat(32):null,
                    is_temporary_chat:mode==='regen-temporary',
                    mapping:{root:{parent:null},[parent]:{parent:'root',children:mode==='regen-count'?[workNode,'extra']:[workNode],message:prompt},[workNode]:{parent:mode==='regen-ancestry'?'missing':parent,message:source}}};
            }

            if (mode.startsWith('branch')) {
                const target=request.configuration.branchTarget.reply;
                const message={id:target.message,author:{role:'assistant'},content:{content_type:'text',parts:['Branch source']},channel:'final',status:'finished_successfully',end_turn:true,metadata:{}};
                if(mode==='branch-changed'||mode==='branch-stale-after-permit'&&graphReads>1) message.content.parts=['Changed'];
                if(mode==='branch-hidden') message.metadata.is_visually_hidden_from_conversation=true;
                return {conversation_id:conversation,gizmo_id:mode==='branch-project'?'g-p-'+'2'.repeat(32):null,mapping:{root:{parent:null},[parent]:{parent:mode==='branch-ancestry'?'missing':'root',message}}};
            }

            if (mode.startsWith('queue')) return {conversation_id: mode === 'queue-scope' ? 'foreign' : conversation,
                current_node: mode === 'queue-head' || mode === 'queue-stale-after-permit' && graphReads > 1 ? workNode : parent,
                conversation_origin: 'tpp', mapping: {[parent]: {}, [workNode]: {}}};
            if (mode.startsWith('steer')) {
                const identity = request.configuration.steering.identity;
                const metadata = {chime_version: identity.chime, turn_exchange_id: identity.exchange,
                    ...(identity.working != null ? {working_turn_id: identity.working} : {}),
                    ...(identity.chime === 3 ? {turn_id: mode === 'steer-target' ? 'changed-task' : identity.turn} : {})};
                if (mode === 'steer-optimistic') metadata.codex_optimistic_steering_user = true;
                const graph = {conversation_id:conversation,is_temporary_chat:mode==='steer-temporary',conversation_origin: 'tpp', current_node: parent, mapping: {
                    [workNode]: {parent: null, message: {id: workNode, author: {role: 'user'}, metadata}},
                    [parent]: {parent: workNode, message: {id: parent, author: {role: 'assistant'}, channel: 'analysis'}}}};
                if (mode === 'steer-assistant-source') {
                    delete graph.mapping[workNode].message.metadata.chime_version;
                    graph.mapping[parent].message.metadata = {...metadata, chime_version: 3};
                }
                if (mode.startsWith('steer-question')) {
                    delete graph.mapping[workNode].message.metadata.chime_version;
                    graph.mapping[parent].message.metadata = {...metadata, chime_version: 3, requested_model_slug: 'fixture-model', thinking_effort: 'extended',
                        codex_request_user_input_async: {item_id: 'question-item', questions: [{title:
                            mode === 'steer-question-changed-after-permit' && graphReads > 1 ? 'Changed color?' : 'Which color?', options: ['Indigo', 'Amber']}]}};
                }
                if (mode.startsWith('steer-stream')) {
                    const proof = request.configuration.steering.streamProof;
                    graph.mapping[workNode].message.metadata = {turn_id: mode === 'steer-stream-moved' && graphReads > 1 ? 'changed-task' : proof.promptIdentity.turn,
                        turn_exchange_id: proof.promptIdentity.exchange};
                }
                if (mode === 'steer-anchor') graph.mapping[parent].parent = null;
                if (mode === 'steer-terminal') graph.mapping[parent].message = {id: parent, author: {role: 'assistant'}, channel: 'final', end_turn: true};
                if (mode === 'steer-user' || mode === 'steer-stale-after-permit' && graphReads > 1) {
                    graph.mapping[input] = {parent, message: {id: input, author: {role: 'user'}, metadata}};
                    graph.current_node = input;
                }
                return graph;
            }
            if (mode.startsWith('edit')) {
                const original = {...structuredClone(editOriginal), ...(mode.startsWith('edit-work-') ? {id: workNode} : {})};
                if (mode === 'edit-changed') original.content.parts[1] = 'Different original';
                if (mode === 'edit-attachment') original.metadata.attachments[0].id = 'file_replaced';
                if (mode === 'edit-hidden') original.metadata.is_visually_hidden_from_conversation = true;
                if (mode === 'edit-work-optimistic') original.metadata.codex_optimistic_steering_user = true;
                if (mode === 'edit-paste') original.metadata.attachments[0].isBigPaste = true;
                return {current_node: mode === 'edit-work-stale-head' ? 'new-head' : 'old-reply',
                    conversation_origin: mode === 'edit-work' || mode.startsWith('edit-work-') ? 'tpp' : 'chat', mapping: {[parent]: {},
                    [mode.startsWith('edit-work-') ? workNode : 'original']: {parent, message: original},
                    'old-reply': {parent: mode === 'edit-branch' ? parent : mode.startsWith('edit-work-') ? workNode : 'original'}}};
            }
            if (mode.startsWith('follow')) return {current_node: parent, mapping: {
                [input]: {parent: null, message: {id: mode === 'follow-wrong-prompt' ? parent : input, author: {role: 'user'}}},
                [parent]: {parent: input, message: {id: parent, author: {role: 'assistant'}, metadata: {turn_exchange_id: 'exchange'}}}}};
            if (mode.startsWith('question')) return {mapping: {
                'question-source': {parent: null, message: {id: 'question-source', author: {role: 'assistant'}, metadata: {
                    working_turn_id: 'working', turn_exchange_id: 'exchange', turn_id: 'turn', chime_version: 3,
                    requested_model_slug: 'fixture-model', thinking_effort: 'extended', codex_request_user_input_async: {
                        item_id: 'question-item', questions: [{title: mode === 'question-changed' ? 'Changed color?' : 'Which color?', options: ['Indigo', 'Amber']}]}}}},
                [parent]: {parent: 'question-source', message: {id: parent, author: {role: 'assistant'}, content: 'Waiting'}}}, conversation_origin: 'tpp'};
            return {mapping: mode === 'wrong-parent' ? {} : {[parent]: {}}, conversation_origin: 'tpp'};
        }
        if (path === '/conversation/{conversation_id}/stream_status') {
            if (mode.startsWith('regen')) return {status: mode==='regen-active'?'IS_STREAMING':mode==='regen-unknown-status'?'UNRECOGNIZED':'COMPLETE'};
            if (mode.startsWith('queue')) return {status: mode === 'queue-unknown' ? 'UNRECOGNIZED' : mode === 'queue-active' ||
                mode === 'queue-became-active-after-permit' && graphReads > 1 ? 'IS_STREAMING' : 'COMPLETE'};
            return {status: mode === 'steer-inactive' || mode === 'follow-inactive' || (mode.startsWith('edit') && !['edit-active', 'edit-work-active'].includes(mode)) ? 'COMPLETE' : 'IS_STREAMING'};
        }
        if (path === '/files/library/files/{id}/node') return {id: 'node_fixture', file_id: 'file_fixture', width: 128, height: 96};
        throw new Error('Unexpected fixture route');
    }};
    const modules = {'rxj0': {j: () => false, f: (hints, locked) => {assert.equal(locked,false);return hints;}}, 'OWtl': {a: token}, 'kCjN': {a: () => scope}, 'r3oB': {a: 'service'},
        'StMt':{a:'capability'},
        'hx97': {b: thread => {
            let cursor = thread.current_node;
            let metadata;
            while (cursor) {
                const node = thread.mapping[cursor];
                if (!node) break;
                if (!metadata && [1, 2, 3].includes(node.message?.metadata?.chime_version)) metadata = node.message.metadata;
                if (node.message?.author?.role === 'user') break;
                cursor = node.parent;
            }
            if (!metadata) return null;
            return {chimeVersion: metadata.chime_version, asyncTaskId: mode === 'steer-helper' ? 'changed-kind' : metadata.chime_version === 2 ? 'pro' : 'thinking',
                targetTurnId: metadata.chime_version === 3 ? metadata.turn_id : undefined, turnExchangeId: metadata.turn_exchange_id ?? null};
        }},
        'PHCh': {b: (_, prompt, temporary) => { rememberedPrompt=prompt; rememberedTemporary=temporary; return temporary?undefined:value => { assert.equal(value.resumeToken, 'SYNTHETIC_PRIVATE_RESUME_TOKEN'); retained = true; }; }, c: () => mode === 'follow-token' ? {token: 'SYNTHETIC_PRIVATE_RESUME_TOKEN'} : undefined},
        'ahSm': {a: value => value.options?.find(option => option.type === 'subscribe_ws_topic')?.topic_id},
        'BCjz': {d: name => ({
            onMessage(callback) { topicListeners[name] = callback; return () => { releases++; }; },
            onPotentialMissedMessages() { return () => { releases++; }; },
            onSubscribed(callback) { callback(); return () => { releases++; }; },
            onDisconnect() { return () => { releases++; }; },
            retainSubscription() { return () => { releases++; }; },
        })},
        'hFUr': {a: messages => {
            assert.ok(messages.some(message => message.id === request.configuration.questionReply.request.sourceMessageId));
            const id = JSON.stringify(['request_user_input_async', 'question-item', 0]);
            return {questions: [{id}], answers: mode === 'question-answered' ? {[id]: 'Amber'} : {}};
        }},
        'uHDr': {d: text => JSON.parse(text.slice('<send_user_message_question_reply>'.length, -'</send_user_message_question_reply>'.length))},
        'AuIy': {o: message => message.metadata?.is_visually_hidden_from_conversation === true},
        'iqEK': {e: metadata => (metadata?.attachments || []).map(file => ({fileId: file.id, name: file.name, mimeType: file.mime_type, isBigPaste: file.isBigPaste}))},
        'a1Qm': {a: ({message, prompt, systemHints}) => {
            assert.deepEqual(message.content, editOriginal.content);
            assert.deepEqual(JSON.parse(JSON.stringify(systemHints)), mode.startsWith('edit-work-') ? [] : ['search']);
            return {extraDeveloperInstructionMessages: [], message: {...structuredClone(message), id: 'provider-generated-id',
                metadata: mode === 'edit-drop' ? {attachments: []} : message.metadata,
                content: {...message.content, parts: [...message.content.parts.filter(part => typeof part !== 'string'), prompt]}}};
        }},
        'wVX4': {e:()=>mode!=='context-work-unavailable',f:()=>mode!=='context-chat-unavailable'},
        'kK7d': {CodexRequest:Request}, 'SPnB': {f: 'account', k: 'user', n: 'account-structure'},
        'PP3M': {f:'temporary-key'}, 'OMIV': {i:'flags-loading',g:'flags-engine'},
        'kpIY': {k: () => { throw new Error('A frozen choice must not reread stored defaults'); }}, 'Kwur': {Request}};
    const requireModule = key => { assert.ok(key in modules); return modules[key]; };
    requireModule.e = async id => { assert.ok([405789, 505159, 425075, 878089].includes(id)); };
    let runtimeReads=0;
    const context = vm.createContext({Map, URL, AbortController, TextEncoder, crypto: webcrypto,
        performance:{getEntriesByType:()=>mode==='runtime-startup'&&++runtimeReads<3?[]:[{name:'https://foreign.example/cdn/633146.abcdef.js'},{name:'https://chatgpt.com/cdn/assets/startup-v2/optimized/assets/633146.abcdef.js'}]},
        setTimeout: (fn, ms) => {
            if ((mode === 'identity-cancel' || mode === 'creation-cancel') && ms === 500) queueMicrotask(() => port.onmessage({data:'X'}));
            const timer = setTimeout(fn, (mode.startsWith('identity-') || mode.startsWith('creation')) && ms === 500 ? 0 : ms); timer.unref(); return timer;
        },
        setInterval: (fn, ms) => { const timer = setInterval(fn, ms); timer.unref(); return timer; }, clearInterval,
        location: {origin: 'https://chatgpt.com'},
        window: {addEventListener(type, callback) { assert.equal(type, 'message'); listener = callback; }, removeEventListener() {}},
        document: {querySelectorAll(selector) {
            return selector === 'link[href]' ? (mode.startsWith('runtime-')?[]:[{getAttribute: () => '/cdn/assets/startup-v2/optimized/assets/633146.abcdef.js'}])
                : [{'__reactFiber$fixture': {memoizedProps: {value: chain}, return: null}}];
        }},
    });
    const script = new vm.Script(`(${source})`, {importModuleDynamically: async specifier => {
        assert.equal(new URL(specifier).origin,'https://chatgpt.com');
        const module = new vm.SyntheticModule(['__webpack_require__'], function () { this.setExport('__webpack_require__', requireModule); }, {context});
        await module.link(() => {});
        await module.evaluate();
        return module;
    }});
    assert.equal(script.runInContext(context)(request), true);
    listener({data: request.nonce, ports: [port], origin: ''});
    const timer = setTimeout(() => { throw new Error('Fixture bridge did not close'); }, 3000);
    await closed;
    clearTimeout(timer);
    return {events, calls, steers, resumes, stops, sent, retained, selectedTopic, releases, rememberedPrompt, rememberedTemporary};
}

(async () => {
    let creationCases = 0;
    const creationConfig = {model:'fixture-model',effort:'extended',workMode:true,conversationId:null,files:[]};
    for (const workMode of [false,true]) for (const personalized of [false,true]) {
        const r=await run({configuration:{...creationConfig,workMode,temporaryChat:{personalized}}},'creation');creationCases++;
        assert.equal(r.calls,1);assert.equal(r.sent.history_and_training_disabled,true);
        assert.equal(r.sent.temporary_chat_requests_personalization,personalized);
        assert.equal(r.rememberedTemporary,true);assert.equal(r.retained,false);
        assert.equal(r.sent.conversation_id,undefined);
    }
    const unavailableCreation=await run({configuration:{...creationConfig,temporaryChat:{}}},'creation-unavailable');creationCases++;
    assert.equal(unavailableCreation.calls,1);assert.equal(unavailableCreation.sent.history_and_training_disabled,true);
    assert.equal(Object.hasOwn(unavailableCreation.sent,'temporary_chat_requests_personalization'),false);
    for (const mode of ['creation-withdrawn','creation-account-after-permission','creation-key-missing','creation-flags-loading','creation-cancel']) {
        const r=await run({configuration:{...creationConfig,temporaryChat:{personalized:false}}},mode);creationCases++;
        assert.equal(r.calls,0,mode);assert.equal(r.events.some(e=>e.type==='dispatch'),false,mode);
        if(mode!=='creation-cancel') assert.equal(r.events.at(-1)?.dispatched,false,mode);
    }
    for (const changes of [{conversationId:conversation},{temporaryChat:{personalized:'false'}},{temporaryChat:[]},{temporaryChat:{}}]) {
        const r=await run({configuration:{...creationConfig,temporaryChat:{personalized:false},...changes}},'creation');creationCases++;
        assert.equal(r.calls,0);assert.equal(r.events.at(-1).issue,'temporary_options_changed');
    }
    const temporary=await run({},'temporary');
    assert.equal(temporary.calls,1);
    assert.equal(temporary.sent.history_and_training_disabled,true,'A temporary follow-up must retain the provider history/training policy');
    assert.equal(temporary.rememberedTemporary,true);assert.equal(temporary.retained,false);
    const temporaryChat=await run({configuration:{model:'fixture-model',effort:'extended',workMode:false,conversationId:conversation,files:[]}},'temporary');
    assert.equal(temporaryChat.calls,1);assert.equal(temporaryChat.sent.history_and_training_disabled,true);
    for(const mode of ['temporary-saved-after-permission','temporary-foreign-after-permission','temporary-parent-removed-after-permission','temporary-denied-after-permission','temporary-archived-after-permission','temporary-account-after-permission']){
        const r=await run({},mode);assert.equal(r.calls,0,mode);assert.equal(r.events.at(-1).dispatched,false,mode);
    }
    const hydrated = await run({}, 'identity-pending');
    assert.equal(hydrated.calls, 1, 'A mounted provider scope must finish hydrating before the first Send is rejected');
    assert.equal(hydrated.events.filter(e=>e.type==='ready').length,1);
    for (const mode of ['identity-missing','identity-foreign','identity-cancel']) {
        const r=await run({},mode);assert.equal(r.calls,0);assert.equal(r.events.some(e=>e.type==='ready'),false);
    }
    for(const mode of ['runtime-resource','runtime-startup']){const r=await run({},mode);assert.equal(r.calls,1);assert.equal(r.events.at(-1).reason,'done');}
    const successful = await run();
    assert.equal(successful.calls, 1);
    assert.equal(Object.hasOwn(JSON.parse(JSON.stringify(successful.sent)),'history_and_training_disabled'),false);
    assert.equal(successful.sent.model, 'fixture-model');
    assert.equal(successful.sent.thinking_effort, 'extended');
    assert.equal(successful.sent.parent_message_id, parent);
    assert.equal(successful.sent.messages[0].id, input);
    assert.equal(successful.sent.messages[0].content.parts[0].asset_pointer, 'sediment://file_fixture');
    assert.equal(successful.sent.messages[0].metadata.attachments[0].library_file_id, 'node_fixture');
    assert.equal(successful.events.filter(event => event.type === 'input').length, 1);
    assert.equal(successful.events.find(event => event.type === 'message' && event.message.id === 'reply').message.content.parts[0], 'Final');
    assert.equal(successful.events.at(-1).reason, 'done');
    const denied = await run({configuration: {model: 'fixture-model', effort: 'ultra', workMode: true, files: []}});
    assert.equal(denied.calls, 0);
    assert.equal(denied.events.at(-1).dispatched, false);
    const wrongScope = await run({scope: '0'.repeat(64)});
    assert.equal(wrongScope.calls, 0);
    const wrongParent = await run({}, 'wrong-parent');
    assert.equal(wrongParent.calls, 0);
    const rejected = await run({}, 'rejected');
    assert.equal(rejected.events.at(-1).dispatched, true);
    assert.equal(rejected.events.at(-1).status, 403);
    const unpermitted = await run({}, 'unpermitted');
    assert.equal(unpermitted.calls, 0);
    const stopped = await run({}, 'stop');
    assert.equal(stopped.calls, 1);
    assert.equal(stopped.events.at(-1).reason, 'aborted');
    const live = await run({}, 'live');
    const activityIndex = live.events.findIndex(event => event.type === 'activity');
    assert.ok(activityIndex >= 0 && activityIndex < live.events.findIndex(event => event.type === 'message'));
    assert.equal(live.events[activityIndex].update.status, 'STREAMING');
    assert.equal(JSON.stringify(live.events).includes('UNQUALIFIED_EVENT_BODY'), false);
    assert.ok(activityIndex < live.events.findIndex(event => event.type === 'end'));
    const questionId = JSON.stringify(['request_user_input_async', 'question-item', 0]);
    const questionReply = {request: {itemId: 'question-item', sourceMessageId: 'question-source',
        identity: {working: 'working', exchange: 'exchange', turn: 'turn', chime: 3},
        model: 'fixture-model', effort: 'extended', questions: [{id: questionId, title: 'Which color?', options: ['Indigo', 'Amber']}]},
        answers: [{questionItemId: questionId, question: 'Which color?', answer: 'Indigo'}]};
    const questionOverride = {text: `<send_user_message_question_reply>\n${JSON.stringify(questionReply.answers)}\n</send_user_message_question_reply>`,
        configuration: {model: 'fixture-model', effort: 'extended', workMode: true, conversationId: conversation, files: [], questionReply}};
    const question = await run(questionOverride, 'question-success');
    assert.equal(question.calls, 1);
    assert.equal(question.sent.messages[0].metadata.attachments.length, 0);
    for (const mode of ['question-changed', 'question-answered']) {
        const stale = await run(questionOverride, mode);
        assert.equal(stale.calls, 0);
        assert.equal(stale.events.at(-1).reason, 'question_changed');
    }
    const forged = await run({...questionOverride, text: questionOverride.text.replace('Indigo', 'Amber')}, 'question-success');
    assert.equal(forged.calls, 0);
    const editOverride = {text: 'Edited prompt', configuration: {model: 'fixture-model', effort: 'extended', workMode: true,
        conversationId: conversation, files: [], promptEdit: editTarget}};
    // A Chat source and Chat model are required; do not reinterpret Work follow-up edits as branch edits.
    editOverride.configuration.workMode = false;
    const edited = await run(editOverride, 'edit-success');
    assert.equal(edited.calls, 1);
    assert.equal(edited.sent.action, 'next');
    assert.equal(edited.sent.parent_message_id, parent);
    assert.equal(edited.sent.messages[0].id, input);
    assert.equal(edited.sent.messages[0].content.parts.at(-1), 'Edited prompt');
    assert.deepEqual(edited.sent.messages[0].metadata.attachments, editOriginal.metadata.attachments);
    assert.deepEqual(edited.sent.messages[0].content.parts[0], editOriginal.content.parts[0]);
    for (const mode of ['edit-changed', 'edit-attachment', 'edit-branch', 'edit-hidden', 'edit-paste', 'edit-work', 'edit-active', 'edit-drop']) {
        const stale = await run(editOverride, mode);
        assert.equal(stale.calls, 0, mode);
        assert.equal(stale.events.some(event => event.type === 'ready'), false, mode);
    }
    const editUnpermitted = await run(editOverride, 'edit-unpermitted');
    assert.equal(editUnpermitted.events.some(event => event.type === 'ready'), true);
    assert.equal(editUnpermitted.calls, 0);
    const workOverride = {...editOverride, parentMessageId: workNode, configuration: {...editOverride.configuration, workMode: true,
        promptEdit: {...editTarget, mode: 'WORK_FOLLOWUP', node: workNode, message: workNode}}};
    const workEdit = await run(workOverride, 'edit-work-success');
    assert.equal(workEdit.calls, 1);
    assert.equal(workEdit.sent.action, 'next');
    assert.equal(workEdit.sent.parent_message_id, workNode);
    assert.equal(workEdit.sent.messages[0].id, input);
    assert.equal(workEdit.sent.conversation_origin, 'tpp');
    assert.equal(workEdit.sent.messages[0].metadata.requested_model_slug, 'fixture-model');
    assert.deepEqual(workEdit.sent.messages[0].metadata.attachments, editOriginal.metadata.attachments);
    for (const mode of ['edit-work-stale-head', 'edit-work-optimistic', 'edit-work-active']) {
        const denied = await run(workOverride, mode);
        assert.equal(denied.calls, 0, mode);
        assert.equal(denied.events.some(event => event.type === 'ready'), false, mode);
        assert.equal(denied.events.at(-1).issue, {'edit-work-stale-head': 'edit_head', 'edit-work-optimistic': 'edit_revision', 'edit-work-active': 'edit_active'}[mode]);
    }
    const wrongWorkParent = await run({...workOverride, parentMessageId: parent}, 'edit-work-success');
    assert.equal(wrongWorkParent.calls, 0);
    const workUnpermitted = await run(workOverride, 'edit-work-unpermitted');
    assert.equal(workUnpermitted.events.some(event => event.type === 'ready'), true);
    assert.equal(workUnpermitted.calls, 0);
    const followRequest = {mode: 'follow', conversation, head: parent, prompt: input, configuration: undefined};
    const resumed = await run(followRequest, 'follow');
    assert.equal(resumed.resumes, 1);
    assert.equal(resumed.calls, 0);
    assert.equal(resumed.stops, 0);
    assert.equal(resumed.events.at(-1).dispatched, false);
    assert.equal(resumed.events.find(event => event.type === 'message').message.content.parts[0], 'Resumed reply');
    for (const mode of ['follow-wrong-prompt', 'follow-inactive']) {
        const deniedFollow = await run(followRequest, mode);
        assert.equal(deniedFollow.calls, 0);
        assert.equal(deniedFollow.resumes, 0);
        assert.equal(deniedFollow.stops, 0);
    }
    const foreignFollow = await run({...followRequest, scope: '0'.repeat(64)}, 'follow');
    assert.equal(foreignFollow.resumes, 0);
    const tokenResume = await run(followRequest, 'follow-token');
    assert.equal(tokenResume.resumes, 1);
    assert.equal(JSON.stringify(tokenResume.events).includes('SYNTHETIC_PRIVATE_RESUME_TOKEN'), false);
    assert.equal(successful.retained, true);
    assert.equal(JSON.stringify(successful.events).includes('SYNTHETIC_PRIVATE_RESUME_TOKEN'), false);
    const topicResume = await run({...followRequest, topic: 'conv-turn-low-ttl-fixture', exchange: 'exchange'}, 'follow');
    assert.equal(topicResume.selectedTopic, 'conv-turn-low-ttl-fixture');
    const wrongExchange = await run({...followRequest, topic: 'conv-turn-low-ttl-fixture', exchange: 'wrong'}, 'follow');
    assert.equal(wrongExchange.resumes, 0);
    const watched = await run({mode: 'watch', conversation, configuration: undefined}, 'watch');
    assert.equal(watched.calls, 0);
    assert.equal(watched.resumes, 0);
    assert.equal(watched.stops, 0);
    assert.equal(watched.releases, 10);
    assert.equal(watched.events.find(event => event.type === 'handoff').exchange, 'exchange');
    assert.equal(JSON.stringify(watched.events).includes('FOREIGN_FEED_VALUE'), false);
    const unavailable = await run(followRequest, 'follow-unavailable');
    assert.equal(unavailable.calls, 0);
    assert.equal(unavailable.events.at(-1).reason, 'resume_unavailable');
    const steeringOverride = {configuration: {...successful.sent, model: 'fixture-model', effort: 'extended', workMode: true,
        conversationId: conversation, files: [], steering: {conversation, anchor: parent, sourceNode: workNode, sourceMessage: workNode,
            identity: {chime: 3, turn: 'task', exchange: 'exchange'}}}};
    const temporarySteer=await run(steeringOverride,'steer-temporary');
    assert.equal(temporarySteer.steers,1);assert.equal(temporarySteer.calls,0);assert.equal(temporarySteer.sent.history_and_training_disabled,true);
    for (const chime of [1, 2, 3]) {
        const active = await run({configuration: {...steeringOverride.configuration, steering: {...steeringOverride.configuration.steering,
            identity: {chime, ...(chime === 3 ? {turn: 'task'} : {}), exchange: 'exchange'}}}}, 'steer-success');
        assert.equal(active.calls, 0);
        assert.equal(active.steers, 1);
        assert.equal(active.stops, 0);
        assert.equal(active.resumes, 0);
        assert.equal(active.sent.async_task_id, chime === 2 ? 'pro' : 'thinking');
        assert.equal(active.sent.messages[0].metadata.chime_version, chime);
        assert.equal(active.sent.messages[0].metadata.turn_id, chime === 3 ? 'task' : undefined);
        assert.equal(active.sent.messages[0].metadata.turn_exchange_id, 'exchange');
        assert.equal(active.events.at(-1).reason, 'steer_acknowledged');
        assert.equal(active.events.some(e => e.type === 'input'), false); // RPC ack is not saved-input proof.
    }
    for (const mode of ['steer-inactive', 'steer-target', 'steer-anchor', 'steer-user', 'steer-optimistic', 'steer-terminal', 'steer-helper']) {
        const refused = await run(steeringOverride, mode);
        assert.equal(refused.steers, 0, mode);
        assert.equal(refused.calls, 0, mode);
        assert.equal(refused.events.some(e => e.type === 'ready'), false, mode);
        assert.equal(refused.events.at(-1).reason, 'steer_changed', mode);
    }
    const unpermittedSteer = await run(steeringOverride, 'steer-unpermitted');
    assert.equal(unpermittedSteer.steers, 0);
    assert.equal(unpermittedSteer.events.some(e => e.type === 'ready'), true);
    const movedAfterPermission = await run(steeringOverride, 'steer-stale-after-permit');
    assert.equal(movedAfterPermission.steers, 0);
    assert.equal(movedAfterPermission.events.at(-1).dispatched, false);
    assert.equal(movedAfterPermission.events.at(-1).reason, 'steer_changed');
    const uncertainSteer = await run(steeringOverride, 'steer-error');
    assert.equal(uncertainSteer.steers, 1);
    assert.equal(uncertainSteer.calls, 0);
    assert.equal(uncertainSteer.events.at(-1).dispatched, true);
    const progressTarget = await run({configuration: {...steeringOverride.configuration,
        steering: {...steeringOverride.configuration.steering, sourceNode: parent, sourceMessage: parent, promptNode: workNode, promptMessage: workNode}}}, 'steer-assistant-source');
    assert.equal(progressTarget.steers, 1);
    assert.equal(progressTarget.calls, 0);
    assert.equal(progressTarget.events.at(-1).reason, 'steer_acknowledged');
    const liveProof = {sourceMessage: conversation, identity: {chime: 3, turn: 'task', exchange: 'exchange'}, promptIdentity: {turn: 'task', exchange: 'exchange'}};
    const streamOverride = {configuration: {...steeringOverride.configuration, steering: {...steeringOverride.configuration.steering,
        promptNode: workNode, promptMessage: workNode, streamProof: liveProof}}};
    const streamed = await run(streamOverride, 'steer-stream');
    assert.equal(streamed.steers, 1);
    assert.equal(streamed.calls, 0);
    const movedStream = await run(streamOverride, 'steer-stream-moved');
    assert.equal(movedStream.steers, 0);
    assert.equal(movedStream.events.at(-1).dispatched, false);
    const invalidStream = await run({configuration: {...streamOverride.configuration, steering: {...streamOverride.configuration.steering,
        streamProof: {...liveProof, identity: {...liveProof.identity, turn: 'another-task'}}}}}, 'steer-stream');
    assert.equal(invalidStream.steers, 0);
    assert.equal(invalidStream.events.some(e => e.type === 'ready'), false);
    const activeQuestion = {...questionOverride, configuration: {...questionOverride.configuration,
        questionReply: {...questionOverride.configuration.questionReply, request: {...questionOverride.configuration.questionReply.request, sourceMessageId: parent}},
        steering: {conversation, anchor: parent, sourceNode: parent, sourceMessage: parent, promptNode: workNode, promptMessage: workNode,
            identity: questionOverride.configuration.questionReply.request.identity}}};
    const answeredActive = await run(activeQuestion, 'steer-question');
    assert.equal(answeredActive.steers, 1);
    assert.equal(answeredActive.calls, 0);
    assert.equal(answeredActive.sent.messages[0].content.parts[0], activeQuestion.text);
    const changedActive = await run(activeQuestion, 'steer-question-changed-after-permit');
    assert.equal(changedActive.steers, 0);
    assert.equal(changedActive.events.at(-1).dispatched, false);
    assert.equal(changedActive.events.at(-1).reason, 'question_changed');
    const queuedOverride = {configuration: {...steeringOverride.configuration, steering: undefined, queued: true}};
    const queued = await run(queuedOverride, 'queue-success');
    assert.equal(queued.calls, 1);
    assert.equal(queued.steers, 0);
    assert.equal(queued.sent.parent_message_id, parent);
    assert.equal(queued.sent.queued, undefined); // Local queue provenance is not a provider request field.
    for (const mode of ['queue-head', 'queue-active', 'queue-unknown', 'queue-scope']) {
        const refused = await run(queuedOverride, mode);
        assert.equal(refused.calls, 0, mode);
        assert.equal(refused.events.some(e => e.type === 'ready'), false, mode);
        assert.equal(refused.events.at(-1).reason, 'queue_changed', mode);
    }
    const unpermittedQueue = await run(queuedOverride, 'queue-unpermitted');
    assert.equal(unpermittedQueue.calls, 0);
    assert.equal(unpermittedQueue.events.some(e => e.type === 'ready'), true);
    for (const mode of ['queue-stale-after-permit', 'queue-became-active-after-permit']) {
        const refused = await run(queuedOverride, mode);
        assert.equal(refused.calls, 0, mode);
        assert.equal(refused.events.some(e => e.type === 'ready'), true, mode);
        assert.equal(refused.events.at(-1).dispatched, false, mode);
        assert.equal(refused.events.at(-1).reason, 'queue_changed', mode);
    }
    const newContext = {configuration:{model:'fixture-model',effort:'extended',workMode:true,conversationId:null,files:[],projectId:'g-p-'+'1'.repeat(32),disabledPluginIds:['plugin-off']}};
    const contextual = await run(newContext,'context');
    assert.equal(contextual.calls,1);
    assert.equal(contextual.sent.gizmo_id,newContext.configuration.projectId);
    assert.deepEqual(JSON.parse(JSON.stringify(contextual.sent.disabled_plugin_ids)),['plugin-off']);
    assert.equal(contextual.sent.conversation_mode.kind,'gizmo_interaction');
    for(const mode of ['context-locked','context-wrong-project','context-work-unavailable','context-chat-unavailable','context-plugin-missing','context-plugin-cycle','context-lock-after-permit','context-plugin-removed-after-permit']) {
        const refused = await run(newContext,mode);
        assert.equal(refused.calls,0,mode);
        assert.equal(refused.events.at(-1).dispatched,false,mode);
        assert.ok(refused.events.at(-1).issue?.startsWith('project_') || refused.events.at(-1).issue?.startsWith('plugin_'),mode);
    }
    const existingPluginConfig=await run({configuration:{...newContext.configuration,conversationId:conversation}},'context');
    assert.equal(existingPluginConfig.calls,0);
    assert.equal(existingPluginConfig.events.at(-1).issue,'plugin_configuration');
    const allEnabled=await run({configuration:{...newContext.configuration,disabledPluginIds:[]}},'context');
    assert.equal(allEnabled.calls,1);
    assert.deepEqual(JSON.parse(JSON.stringify(allEnabled.sent.disabled_plugin_ids)),[]);

    const branchSource={author:{role:'assistant'},content:{content_type:'text',parts:['Branch source']},channel:'final',recipient:null,status:'finished_successfully',end_turn:true,metadata:{can_save:false,is_message_fragment:null,is_merged_message:null}};
    const branchOverride={configuration:{model:'fixture-model',effort:'extended',workMode:true,conversationId:null,files:[],branchTarget:{reply:{conversation,head:parent,node:parent,message:'source-provider-id',project:null,snapshot:JSON.stringify(branchSource)},prefix:'a'.repeat(64),count:1}}};
    const branch=await run(branchOverride,'branch-success');
    assert.equal(branch.calls,1);assert.equal(branch.sent.conversation_id,undefined);
    assert.equal(branch.sent.parent_message_id,parent);assert.equal(branch.sent.branching_from_conversation_id,conversation);assert.equal(branch.sent.branching_from_message_id,'source-provider-id');
    for(const mode of ['branch-changed','branch-stale-after-permit','branch-hidden','branch-project','branch-ancestry']) {
        const denied=await run(branchOverride,mode);assert.equal(denied.calls,0,mode);assert.equal(denied.events.at(-1).issue,'branch_changed',mode);
    }

    const regenPrompt={author:{role:'user'},content:{content_type:'multimodal_text',parts:['Original prompt']},channel:null,recipient:null,metadata:{system_hints:['search','reason'],attachments:[{id:'original-file',name:'Original.txt'}],content_references:null,is_user_system_message:null,is_contextual_retry_user_message:null}};
    const regenSource={author:{role:'assistant'},content:{content_type:'text',parts:['Original answer']},channel:'final',recipient:null,status:'finished_successfully',end_turn:true,metadata:{can_save:false,is_message_fragment:null,is_merged_message:null}};
    const regenTarget={source:{reply:{conversation,head:workNode,node:workNode,message:'selected-source',project:null,snapshot:JSON.stringify(regenSource)}},promptNode:parent,promptMessage:parent,promptSource:JSON.stringify(regenPrompt),existingMessages:['root',parent,'selected-source'],variantCount:1};
    const regenOverride={mode:'regenerate',text:'',configuration:{model:'fixture-model',effort:'extended',workMode:true,conversationId:conversation,files:[],regeneration:regenTarget}};
    let regenCases=0;
    const temporaryRegeneration=await run(regenOverride,'regen-temporary');regenCases++;
    assert.equal(temporaryRegeneration.calls,1);assert.equal(temporaryRegeneration.sent.history_and_training_disabled,true);
    assert.equal(temporaryRegeneration.rememberedTemporary,true);assert.equal(temporaryRegeneration.retained,false);
    for(const mode of ['regen-work','regen-chat']) {
        const r=await run({...regenOverride,configuration:{...regenOverride.configuration,workMode:mode!=='regen-chat'}},mode);regenCases++;
        assert.equal(r.calls,1,JSON.stringify(r.events));assert.equal(r.sent.action,'variant');assert.equal(r.sent.regeneration_source,'try_again');assert.equal(r.sent.parent_message_id,parent);
        assert.equal(r.sent.variant_purpose,'comparison_implicit');assert.equal(r.sent.messages.length,0);assert.equal(r.events.filter(e=>e.type==='input').length,0);
        assert.equal(r.rememberedPrompt,parent);assert.equal(r.sent.force_use_search,true);assert.deepEqual(JSON.parse(JSON.stringify(r.sent.system_hints)),['reason']);
    }
    for(const mode of ['regen-source','regen-stale-after-permit','regen-file','regen-hidden','regen-system','regen-conversation','regen-project','regen-count','regen-ancestry','regen-active','regen-unknown-status']) {
        const r=await run(regenOverride,mode);regenCases++;assert.equal(r.calls,0,mode);assert.equal(r.events.at(-1).issue,'regeneration_changed',mode);
    }
    const regenCancelled=await run(regenOverride,'regen-unpermitted');regenCases++;assert.equal(regenCancelled.calls,0);
    const regenText=await run({...regenOverride,text:'Never submit this as a prompt'},'regen-work');regenCases++;assert.equal(regenText.calls,0);
    const regenConflict=await run({...regenOverride,configuration:{...regenOverride.configuration,files:[{fileId:'never'}]}},'regen-work');regenCases++;assert.equal(regenConflict.calls,0);
    let writingCases=0;
    for (const mode of ['writing-batched','writing-separate']) {
        const result=await run({},mode);writingCases++;
        const reply=result.events.find(e=>e.type==='message'&&e.message.id==='reply');
        assert.equal(reply.message.content.parts[0],'Final');
        const frame=mode==='writing-batched'?reply:result.events.find(e=>e.type==='writing');
        assert.equal(frame.conversation,conversation);
        assert.deepEqual(frame.writingPatches.map(p=>Object.keys(p.writing_blocks)[0]),['first','second']);
        assert.ok(frame.writingPatches.every(p=>p.message_id==='reply'));
        assert.equal(mode==='writing-batched'?result.events.filter(e=>e.type==='writing').length:reply.writingPatches,mode==='writing-batched'?0:undefined);
    }
    for (const mode of ['writing-before-message','writing-replaced']) {
        const result=await run({},mode);writingCases++;
        const reply=result.events.find(e=>e.type==='message'&&e.message.id==='reply');
        assert.equal(reply.writingPatches,undefined,mode);
        assert.equal(result.events.filter(e=>e.type==='writing').length,0,mode);
        assert.equal(reply.message.content.parts[0],mode==='writing-replaced'?'Fresh full snapshot':'Final');
    }
    let toolCases=0;
    for(const hint of ['search','picture_v2','note','tatertot','tasks']){
        const r=await run({configuration:{model:'fixture-model',effort:'extended',workMode:true,conversationId:conversation,files:[],tool:hint}},'tool');
        assert.equal(r.calls,1,hint);assert.deepEqual(Array.from(r.sent.system_hints),[hint]);assert.deepEqual(Array.from(r.sent.messages[0].metadata.system_hints),[hint]);
        assert.equal(r.sent.messages[0].content.parts.at(-1),'Synthetic request');assert.equal(r.sent.model,'fixture-model');assert.equal(r.sent.thinking_effort,'extended');toolCases++;
    }
    for(const mode of ['tool-removed','tool-removed-after-permission','tool-account-denied','tool-capability-changed','tool-temporary-denied','tool-model-withdrawn-after-permission']){
        const r=await run({configuration:{model:'fixture-model',effort:'extended',workMode:true,conversationId:conversation,files:[],tool:'picture_v2'}},mode);
        assert.equal(r.calls,0,mode);assert.equal(r.events.at(-1).dispatched,false);toolCases++;
    }
    process.stdout.write(`Turn adapter fixtures passed (${96+regenCases+writingCases+toolCases+creationCases} cases).\n`);
})().catch(error => { process.stderr.write(error.stack + '\n'); process.exitCode = 1; });
