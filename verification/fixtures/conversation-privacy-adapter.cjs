const assert = require('node:assert/strict');
const {readFileSync} = require('node:fs');
const {createHash, webcrypto} = require('node:crypto');
const vm = require('node:vm');
const script = readFileSync('app/src/main/assets/conversation-source.js', 'utf8');
const account = '00000000-0000-4000-8000-000000000001';
const conversation = '00000000-0000-4000-8000-000000000002';
const project = 'g-p-' + '1'.repeat(32);
const scope = createHash('sha256').update(JSON.stringify(['fixture-user', account])).digest('hex');

async function observe(fields, mode = 'normal') {
    const frames = [], calls = [];
    let receive, cookie = '';
    const context = vm.createContext({
        location: {origin: 'https://chatgpt.com'}, document: {get cookie() { return cookie; }},
        crypto: webcrypto, TextEncoder, URL, Headers, URLSearchParams, AbortController, clearTimeout,
        setTimeout: (fn, ms) => setTimeout(fn, ms).unref(),
        window: {addEventListener: (_, fn) => {receive = fn;}, removeEventListener() {}},
        fetch: async (url, options) => {
            if (url === '/api/auth/session') return Response.json({accessToken: 'fixture', user: {id: 'fixture-user'}, account: {id: account}});
            assert.equal(options.headers['Chatgpt-Account-Id'], account);
            assert.equal(options.credentials, 'same-origin');
            assert.equal(options.redirect, 'error');
            calls.push(url);
            if (url === '/backend-api/conversation/' + conversation) return Response.json({
                conversation_id: conversation, mapping: {root: {}}, current_node: 'root', ...fields,
            });
            assert.equal(url, '/backend-api/gizmos/' + project + '?include_file_limits=true');
            if (['401', '423', '503'].includes(mode)) return new Response('', {status: Number(mode)});
            if (mode === 'changed') cookie = '_account=another';
            return Response.json({gizmo: {
                id: mode === 'wrong-id' ? 'g-p-' + '2'.repeat(32) : project,
                ...(mode === 'absent-type' ? {} : {gizmo_snorlax_type: mode === 'locked' ? 'locked_chats' : null}),
            }});
        },
    });
    new vm.Script(`(${script})`).runInContext(context)({kind: 'thread', nonce: 'fixture', scope, id: conversation});
    await receive({data: 'fixture', ports: [{postMessage: value => frames.push(value), close() {}}]});
    return {frames, calls, payload: frames.at(-1) === 'D'
        ? JSON.parse(frames.filter(x => x.startsWith('C')).map(x => x.slice(1)).join('')).payload : null};
}

(async () => {
    let count = 0;
    for (const temporary of [true, false, null, 'false']) {
        const result = await observe({is_temporary_chat: temporary, gizmo_id: null}); count++;
        assert.equal(result.payload.chud_privacy.restricted, false);
        assert.equal(result.payload.is_temporary_chat, temporary);
        assert.equal(result.calls.length, 1);
    }
    const missing = await observe({}); count++;
    assert.equal(missing.payload.chud_privacy.restricted, null);
    assert.equal(Object.hasOwn(missing.payload, 'is_temporary_chat'), false);
    for (const [mode, expected] of [['normal', false], ['locked', true], ['wrong-id', null], ['absent-type', null], ['423', null], ['503', null]]) {
        const result = await observe({is_temporary_chat: false, gizmo_id: project, chud_privacy: {restricted: false}}, mode); count++;
        assert.ok(result.payload, `${mode}: ${JSON.stringify(result.frames)}`);
        assert.equal(result.payload.chud_privacy.restricted, expected);
        assert.equal(result.calls.length, 2);
    }
    for (const [mode, error] of [['401', 'E401'], ['changed', 'E409']]) {
        const result = await observe({is_temporary_chat: false, gizmo_id: project}, mode); count++;
        assert.deepEqual(result.frames, [error]);
    }
    const malformedProject = await observe({is_temporary_chat: false, gizmo_id: '../other'}); count++;
    assert.equal(malformedProject.payload.chud_privacy.restricted, null);
    assert.equal(malformedProject.calls.length, 1);
    const wrongConversation = await observe({conversation_id: account, is_temporary_chat: false, gizmo_id: project}); count++;
    assert.deepEqual(wrongConversation.frames, ['E409']);
    assert.equal(wrongConversation.calls.length, 1);
    console.log(`Conversation privacy adapter: ${count} cases passed`);
})().catch(error => {console.error(error); process.exitCode = 1;});
