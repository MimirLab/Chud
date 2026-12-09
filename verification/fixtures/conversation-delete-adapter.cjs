const assert = require('node:assert/strict');
const vm = require('node:vm');
const {readFileSync} = require('node:fs');
const {webcrypto, createHash} = require('node:crypto');
const source = readFileSync('app/src/main/assets/conversation-source.js', 'utf8');
const account = '00000000-0000-4000-8000-a00000001021', user = 'synthetic-user';
const scope = createHash('sha256').update(JSON.stringify([user, account])).digest('hex');
const operation = '00000000-0000-4000-8000-000000000076', id = '00000000-0000-4000-8000-000000000001';
async function run(mode = 'ok', kind = 'deleteConversation', override = {}) {
    let receive, cookie = '', permitted = false, mutations = 0, reads = 0;
    const frames = [], calls = [];
    class Failure extends Error {constructor(status, errorCode, errorKind = 'http') {super('Synthetic failure'); Object.assign(this, {status, errorCode, errorKind});}}
    const deleted = value => value instanceof Failure && value.status === 404 && value.errorCode === 'conversation_deleted';
    const token = {id: 'scope'}; const chain = new Map([[token.id, {token}]]);
    const atoms = {f: 'account', k: 'user', e: 'structure', h: 'sender'};
    const current = () => {if (mode === 'runtime-account-change' && permitted) return 'foreign'; return account;};
    const providerScope = {get: key => ({account: current(), user, structure: {status: 'loaded', structure: 'personal'}, sender: user,
        'file-cleanup': mode === 'gate-malformed' ? null : mode !== 'files-unavailable' && !(mode === 'gate-change' && permitted)})[key]};
    const optionsCheck = options => {
        assert.equal(options.retry, false);
        assert.deepEqual(JSON.parse(JSON.stringify(options.expectedIdentity)), {accountId: account, userId: user});
        assert.equal(options.parameters.path.conversation_id, id);
        options.assertRequestCurrent();
    };
    const runtime = key => ({OWtl: {a: token}, kCjN: {a: () => providerScope}, SPnB: atoms, OMIV: {e: 'file-cleanup'}, xT9G: {a: 'synthetic-gate'},
        AOHi: {k: deleted}, GDNt: {a: Failure}, Kwur: {e: () => false, Request: {
            safeDelete: async (path, options) => {
                optionsCheck(options); assert.equal(path, '/conversation/id/{conversation_id}'); assert.equal(permitted, true);
                mutations++; calls.push(options.parameters);
                if (mode === 'already-deleted') throw new Failure(404, 'conversation_deleted');
                if (mode === 'missing') throw new Failure(404, 'conversation_not_found');
                if (mode === 'forbidden') throw new Failure(403, 'access_denied');
                if (mode === 'network-403') throw new Failure(403, undefined, 'network');
                if (mode === 'lost-ack') throw new Error('Synthetic lost acknowledgement');
                if (mode === 'server-failure') throw new Failure(500);
                if (mode === 'late-account') cookie = '_account=foreign';
                return undefined; // The provider may acknowledge with no response body.
            },
            safeGet: async (path, options) => {
                optionsCheck(options); reads++; assert.equal(path, '/conversation/{conversation_id}');
                if (mode === 'already-deleted') throw new Failure(404, 'conversation_deleted');
                if (mode === 'missing') throw new Failure(404, 'conversation_not_found');
                if (mode === 'forbidden') throw new Failure(403, 'access_denied');
                if (mode === 'wrong-id') return {conversation_id: 'foreign'};
                if (mode === 'conflicting-id') return {conversation_id: id, id: 'foreign'};
                return {conversation_id: id};
            },
        }}})[key];
    runtime.e = async chunk => assert.equal(chunk, 405789);
    const context = vm.createContext({Map, location: {origin: 'https://chatgpt.com'}, document: {get cookie(){return cookie;},
        querySelectorAll: selector => selector === 'link[href]' ? [{getAttribute: () => '/cdn/633146.abcdef.js'}] :
            [{'__reactFiber$fixture': {memoizedProps: {value: chain}}}]},
        fetch: async url => {assert.equal(String(url), '/api/auth/session'); return new Response(JSON.stringify({user: {id: user}, account: {id: account}, accessToken: 'synthetic'}), {headers: {'Content-Type': 'application/json'}});},
        crypto: webcrypto, AbortController, AbortSignal, TextEncoder, URL, Headers, URLSearchParams, Intl, clearTimeout,
        setTimeout: (fn, ms) => {const timer = setTimeout(fn, ms); return timer.unref();},
        window: {addEventListener: (_, fn) => {receive = fn;}, removeEventListener(){}}});
    const module = new vm.SyntheticModule(['__webpack_require__'], function(){this.setExport('__webpack_require__', runtime);}, {context});
    await module.link(() => {}); await module.evaluate();
    const script = new vm.Script('(' + source + ')', {importModuleDynamically: async specifier => {
        assert.equal(new URL(specifier).origin, 'https://chatgpt.com'); return module;
    }});
    const port = {postMessage: frame => {frames.push(frame); if (String(frame).startsWith('R')) queueMicrotask(() => {
        permitted = mode !== 'cancel'; if (mode === 'account-change') cookie = '_account=foreign';
        port.onmessage({data: mode === 'cancel' ? 'X' : 'P'});
    });}, close(){}};
    script.runInContext(context)({kind, scope, operation, id, nonce: 'fixture', intent: {scope, operation, id, deleteFiles: true}, ...override});
    await receive({data: 'fixture', ports: [port]});
    const wire = frames.filter(frame => String(frame).startsWith('C')).map(frame => frame.slice(1)).join('');
    return {frames, mutations, reads, calls: JSON.parse(JSON.stringify(calls)), payload: wire ? JSON.parse(wire).payload : null};
}
(async () => {
    let cases = 0;
    let value = await run(); assert.ok(value.payload, JSON.stringify(value)); assert.equal(value.payload.outcome, 'deleted'); assert.equal(value.mutations, 1);
    assert.deepEqual(value.calls[0].query, {delete_generated_artifacts: true, delete_uploaded_artifacts: true}); cases++;
    value = await run('files-unavailable', 'deleteConversation', {intent: {scope, operation, id, deleteFiles: false}});
    assert.equal(value.payload.outcome, 'deleted'); assert.equal(Object.hasOwn(value.calls[0], 'query'), false); cases++;
    for (const [mode, available] of [['ok', true], ['files-unavailable', false]]) {
        value = await run(mode, 'conversationDeleteOptions'); assert.equal(value.payload.delete_files_available, available); assert.equal(value.mutations, 0); cases++;
    }
    value = await run('gate-malformed', 'conversationDeleteOptions'); assert.equal(value.frames.at(-1), 'E415'); cases++;
    for (const [mode, outcome] of [['already-deleted', 'deleted'], ['forbidden', 'refused'], ['missing', 'refused'], ['lost-ack', 'unknown'], ['network-403', 'unknown'], ['server-failure', 'unknown']]) {
        value = await run(mode); assert.equal(value.mutations, 1, mode); assert.equal(value.payload.outcome, outcome, mode); cases++;
    }
    for (const mode of ['cancel', 'account-change', 'runtime-account-change', 'files-unavailable', 'gate-change']) {
        value = await run(mode); assert.equal(value.mutations, 0, mode); assert.ok(!value.payload || value.payload.outcome === 'refused'); cases++;
    }
    value = await run('late-account'); assert.equal(value.mutations, 1); assert.equal(value.frames.at(-1), 'E409'); cases++;
    for (const [mode, state] of [['ok', 'present'], ['already-deleted', 'deleted']]) {
        value = await run(mode, 'conversationDeletion'); assert.equal(value.payload.state, state); assert.equal(value.reads, 1); assert.equal(value.mutations, 0); cases++;
    }
    for (const [mode, error] of [['missing', 'E404'], ['forbidden', 'E403'], ['wrong-id', 'E-2'], ['conflicting-id', 'E-2']]) {
        value = await run(mode, 'conversationDeletion'); assert.equal(value.frames.at(-1), error); assert.equal(value.mutations, 0); cases++;
    }
    for (const intent of [{scope, operation, id: 'bad', deleteFiles: true}, {scope, operation: id, id, deleteFiles: true}, {scope: 'foreign', operation, id, deleteFiles: true}, {scope, operation, id, deleteFiles: 'true'}]) {
        value = await run('ok', 'deleteConversation', {intent}); assert.equal(value.frames.at(-1), 'E-1'); assert.equal(value.mutations, 0); cases++;
    }
    console.log(JSON.stringify({cases, status: 'passed', liveRequests: 0}));
})().catch(error => {console.error(error); process.exitCode = 1;});
