const assert = require('node:assert/strict');
const vm = require('node:vm');
const {readFileSync} = require('node:fs');
const {webcrypto, createHash} = require('node:crypto');
const source = readFileSync('app/src/main/assets/conversation-source.js', 'utf8');
const account = '00000000-0000-4000-8000-a00000001021', user = 'synthetic-user';
const scope = createHash('sha256').update(JSON.stringify([user, account])).digest('hex');
const operation = '00000000-0000-4000-8000-000000000081', id = '00000000-0000-4000-8000-000000000001';
const saved = '00000000-0000-4000-8000-000000000002';
async function run(mode = 'ok', override = {}) {
    let receive, cookie = '', permitted = false, mutations = 0, reads = 0;
    const frames = [], calls = [];
    class Failure extends Error {constructor(status, errorKind = 'http') {super('Synthetic failure'); Object.assign(this, {status, errorKind});}}
    const token = {id: 'scope'}; const chain = new Map([[token.id, {token}]]);
    const atoms = {f: 'account', k: 'user', e: 'structure', h: 'sender'};
    const providerScope = {get: key => ({account: mode === 'runtime-account-change' && permitted ? 'foreign' : account,
        user, structure: {status: 'loaded', structure: 'personal'}, sender: user})[key]};
    const check = options => {
        assert.equal(options.retry, false);
        assert.deepEqual(JSON.parse(JSON.stringify(options.expectedIdentity)), {accountId: account, userId: user});
        assert.equal(options.parameters.path.conversation_id, id); options.assertRequestCurrent();
    };
    const graph = () => ({conversation_id: id, is_temporary_chat: mode !== 'regular' && !(mode === 'saved-after-permission' && permitted),
        is_archived: mode === 'archived', current_node: mode === 'other-current-head' ? 'other' : 'reply', mapping: {
            prompt: {id: 'prompt', parent: null, message: {id: 'prompt', author: {role: 'user'}, content: {parts: ['Synthetic question']}}},
            reply: {id: 'reply', parent: mode === 'cycle' ? 'reply' : mode === 'missing-parent' ? 'missing' : 'prompt', message: {
                id: 'reply', author: {role: 'assistant'}, content: {parts: [mode === 'changed-after-permission' && permitted ? 'Changed' : 'Synthetic answer']}, end_turn: true}},
        }});
    const runtime = key => ({OWtl: {a: token}, kCjN: {a: () => providerScope}, SPnB: atoms, GDNt: {a: Failure}, Kwur: {e: () => false, Request: {
        safeGet: async (path, options) => {
            check(options); reads++;
            if (mode === 'denied' || mode === 'denied-after-permission' && permitted) throw new Failure(403);
            if (path.endsWith('/stream_status')) return {status: mode === 'active' || mode === 'active-after-permission' && permitted ? 'IS_STREAMING' : mode === 'failed-turn' ? 'FAILURE' : 'COMPLETE'};
            assert.equal(path, '/conversation/{conversation_id}');
            const result = graph(); if (mode === 'conflicting-id') result.id = saved;
            if (mode === 'reordered-source' && permitted)
                result.mapping.reply.message = Object.fromEntries(Object.entries(result.mapping.reply.message).reverse());
            return result;
        },
        safePost: async (path, options) => {
            check(options); assert.equal(path, '/conversation/{conversation_id}/save'); assert.equal(permitted, true);
            assert.deepEqual(JSON.parse(JSON.stringify(options.requestBody)), {selected_leaf_id: 'reply'});
            mutations++; calls.push(path);
            if (mode.startsWith('http-')) throw new Failure(Number(mode.slice(5)));
            if (mode === 'network') throw new Failure(400, 'network');
            if (mode === 'late-account-change') cookie = '_account=foreign';
            return {conversation_id: mode === 'malformed-receipt' ? 'invalid' : mode === 'same-id' ? id : saved};
        },
    }}})[key];
    runtime.e = async chunk => assert.equal(chunk, 405789);
    const context = vm.createContext({Map, location: {origin: 'https://chatgpt.com'}, document: {get cookie(){return cookie;},
        querySelectorAll: selector => selector === 'link[href]' ? [{getAttribute: () => '/cdn/633146.abcdef.js'}] : [{'__reactFiber$fixture': {memoizedProps: {value: chain}}}]},
        fetch: async url => {assert.equal(String(url), '/api/auth/session'); return new Response(JSON.stringify({user: {id: user}, account: {id: account}, accessToken: 'synthetic'}), {headers: {'Content-Type': 'application/json'}});},
        crypto: webcrypto, AbortController, AbortSignal, TextEncoder, URL, Headers, URLSearchParams, Intl, clearTimeout,
        setTimeout: (fn, ms) => {const timer = setTimeout(fn, ms); return timer.unref();},
        window: {addEventListener: (_, fn) => {receive = fn;}, removeEventListener(){}}});
    const module = new vm.SyntheticModule(['__webpack_require__'], function(){this.setExport('__webpack_require__', runtime);}, {context});
    await module.link(() => {}); await module.evaluate();
    const script = new vm.Script('(' + source + ')', {importModuleDynamically: async () => module});
    const port = {postMessage: frame => {frames.push(frame); if (String(frame).startsWith('R')) queueMicrotask(() => {
        permitted = mode !== 'cancel'; if (mode === 'account-change') cookie = '_account=foreign';
        port.onmessage({data: mode === 'cancel' ? 'X' : 'P'});
    });}, close(){}};
    script.runInContext(context)({kind: 'saveTemporaryChat', scope, operation, nonce: 'fixture', intent: {
        scope, operation, target: {conversation: id, head: 'reply', prefix: 'a'.repeat(64), count: 2}}, ...override});
    await receive({data: 'fixture', ports: [port]});
    const wire = frames.filter(f => String(f).startsWith('C')).map(f => f.slice(1)).join('');
    assert.equal(frames.filter(f => String(f).startsWith('R')).length <= 1, true);
    assert.ok(!frames.filter(f => typeof f === 'string').join('').includes('Synthetic answer'));
    return {frames, mutations, reads, calls, payload: wire ? JSON.parse(wire).payload : null};
}
(async () => {
    let cases = 0;
    for (const mode of ['ok','same-id','other-current-head','failed-turn','reordered-source']) {
        const r = await run(mode); assert.equal(r.payload.conversation, mode === 'same-id' ? id : saved); assert.equal(r.mutations, 1); assert.equal(r.reads, 4); assert.equal(r.calls.length, 1); cases++;
    }
    for (const mode of ['regular','archived','cycle','missing-parent','active','denied','conflicting-id','cancel','account-change','runtime-account-change']) {
        const r = await run(mode); assert.equal(r.mutations, 0, mode); assert.equal(r.payload, null, mode); cases++;
    }
    for (const mode of ['saved-after-permission','changed-after-permission','active-after-permission','denied-after-permission']) {
        const r = await run(mode); assert.equal(r.mutations, 0, mode); assert.equal(r.payload.refused, true, mode); cases++;
    }
    for (const code of [400,401,403,404,409,412,422,429,500,503]) {
        const r = await run('http-'+code); assert.equal(r.mutations, 1); assert.equal(r.payload.refused, code < 500); assert.equal(r.payload.conversation, null); cases++;
    }
    for (const mode of ['network','malformed-receipt','late-account-change']) {
        const r = await run(mode); assert.equal(r.mutations, 1);
        if (mode === 'late-account-change') assert.equal(r.payload, null); else {assert.equal(r.payload.refused, false); assert.equal(r.payload.conversation, null);} cases++;
    }
    console.log(`Temporary Save adapter: ${cases} cases passed; no live requests.`);
})().catch(error => {console.error(error);process.exitCode=1;});
