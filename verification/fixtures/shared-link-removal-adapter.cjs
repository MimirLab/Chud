const assert = require('node:assert/strict');
const { readFileSync } = require('node:fs');
const { createHash, webcrypto } = require('node:crypto');
const vm = require('node:vm');
const script = readFileSync('app/src/main/assets/conversation-source.js', 'utf8');
const account = '00000000-0000-0000-0000-000000000001';
const id = '00000000-0000-0000-0000-000000000075';
const scope = createHash('sha256').update(JSON.stringify(['fixture-user', account])).digest('hex');
const page = Array.from({ length: 25 }, (_, i) => ({ id: '00000000-0000-0000-0000-' + String(i + 100).padStart(12, '0') }));

async function run(mode, kind = 'removeSharedLink', workspaceLink = false) {
    let listener, cookie = '', permission = 0, writes = 0, snapshots = 0;
    const frames = [], offsets = [];
    const intent = { scope, generation: 1, operation: account, id, workspaceLink };
    if (mode === 'bad-id') intent.id = '../foreign';
    if (mode === 'bad-scope') intent.scope = 'f'.repeat(64);
    const port = {
        onmessage: null,
        postMessage(frame) {
            frames.push(frame);
            if (frame.startsWith('R')) queueMicrotask(() => {
                permission++;
                if (mode === 'account-after-permit') cookie = '_account=other';
                port.onmessage({ data: mode === 'cancel' ? 'X' : 'P' });
            });
        }, close() {},
    };
    const context = vm.createContext({
        location: { origin: 'https://chatgpt.com' }, document: { get cookie() { return cookie; } },
        crypto: webcrypto, TextEncoder, URL, URLSearchParams, Headers, AbortSignal, AbortController, clearTimeout,
        setTimeout: (fn, ms) => setTimeout(fn, ms).unref(),
        window: { addEventListener: (_, fn) => listener = fn, removeEventListener() {} },
        fetch: async (raw, options) => {
            if (raw === '/api/auth/session') return Response.json({ accessToken: 'SYNTHETIC_NOT_FOR_NATIVE', user: { id: 'fixture-user' }, account: { id: account } });
            assert.equal(options.credentials, 'same-origin');
            assert.equal(options.redirect, 'error');
            assert.equal(options.headers['Chatgpt-Account-Id'], account);
            if (String(raw).startsWith('/backend-api/shared_conversations?')) {
                const offset = Number(new URL(raw, 'https://chatgpt.com').searchParams.get('offset'));
                offsets.push(offset);
                if (mode === 'malformed') return Response.json({ items: {} });
                if (mode === 'incomplete') return Response.json({ items: [], total: 1 });
                if (mode === 'partial-page' && offset === 0) return Response.json({ items: [page[0]], total: 2 });
                if (mode === 'cycle' || mode === 'second-page' && offset === 0) return Response.json({ items: page });
                const missing = mode.startsWith('absent-') || mode === 'removed-after-permit' && permission;
                return Response.json({ items: missing ? [] : [{ id, workspace_id: mode === 'wrong-workspace' ? 'other' : mode === 'changed-audience' && permission ? (workspaceLink ? null : account) : workspaceLink ? account : null }] });
            }
            if (options.method === 'DELETE') {
                writes++;
                assert.equal(raw, '/backend-api/share/' + id);
                assert.equal(options.body, undefined);
                if (mode === 'lost') throw Error('Synthetic response loss');
                return new Response(null, { status: mode === 'refused' ? 403 : mode === 'server-error' ? 503 : 204 });
            }
            snapshots++;
            assert.equal(raw, '/backend-api/share/' + id);
            return new Response(null, { status: Number(mode.slice('absent-'.length)) });
        },
    });
    new vm.Script('(' + script + ')').runInContext(context)({ kind, nonce: 'fixture', scope, operation: account, intent, id, workspaceLink });
    await listener({ data: 'fixture', ports: [port] });
    assert.ok(!frames.join('').includes('SYNTHETIC_NOT_FOR_NATIVE'));
    const wire = frames.filter(f => f.startsWith('C')).map(f => f.slice(1)).join('');
    return { frames, permission, writes, snapshots, offsets, payload: wire ? JSON.parse(wire).payload : null };
}

(async () => {
    let cases = 0;
    for (const workspace of [false, true]) {
        const r = await run('ok', 'removeSharedLink', workspace); cases++;
        assert.equal(r.writes, 1); assert.equal(r.permission, 1); assert.equal(r.payload.dispatched, true); assert.equal(r.payload.refused, false);
    }
    const paged = await run('second-page'); cases++;
    assert.equal(paged.writes, 1); assert.deepEqual(paged.offsets, [0, 25, 0, 25]);
    const partial = await run('partial-page'); cases++;
    assert.equal(partial.writes, 1); assert.deepEqual(partial.offsets, [0, 1, 0, 1]);
    for (const mode of ['bad-id', 'bad-scope', 'wrong-workspace', 'malformed', 'cycle', 'absent-404', 'cancel']) {
        const r = await run(mode); cases++;
        assert.equal(r.writes, 0, mode); assert.ok(r.frames.at(-1).startsWith('E'), mode);
    }
    for (const mode of ['account-after-permit', 'changed-audience', 'removed-after-permit']) {
        const r = await run(mode); cases++;
        assert.equal(r.writes, 0, mode); assert.equal(r.permission, 1, mode); assert.equal(r.payload.dispatched, false, mode);
    }
    for (const mode of ['lost', 'server-error', 'refused']) {
        const r = await run(mode); cases++;
        assert.equal(r.writes, 1, mode); assert.equal(r.payload.dispatched, true, mode);
        assert.equal(r.payload.refused, mode === 'refused', mode);
    }
    const still = await run('ok', 'sharedLinkRemoval'); cases++;
    assert.equal(still.payload.state, 'shared'); assert.equal(still.writes, 0); assert.equal(still.snapshots, 0);
    for (const code of [404, 410, 200, 503]) {
        const r = await run('absent-' + code, 'sharedLinkRemoval'); cases++;
        assert.equal(r.writes, 0); assert.equal(r.snapshots, 1);
        assert.deepEqual(r.payload, { id, workspace_link: false, state: [404, 410].includes(code) ? 'removed' : 'unconfirmed' });
    }
    for (const mode of ['absent-401', 'absent-403', 'malformed', 'cycle', 'wrong-workspace', 'incomplete']) {
        const r = await run(mode, 'sharedLinkRemoval'); cases++;
        assert.equal(r.writes, 0); assert.ok(r.frames.at(-1).startsWith('E'), mode);
    }
    console.log('Shared-link removal adapter: ' + cases + ' cases passed');
})().catch(error => { console.error(error); process.exitCode = 1; });
