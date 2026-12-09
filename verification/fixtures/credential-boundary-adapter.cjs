// Only synthetic canaries. Never load an account profile or real provider response here.
const assert = require('node:assert/strict');
const {readFileSync} = require('node:fs');
const {webcrypto, createHash} = require('node:crypto');
const vm = require('node:vm');
const source = readFileSync('app/src/main/assets/conversation-source.js', 'utf8');
const origin = 'https://chatgpt.com';
const secret = 'CHUD_SYNTHETIC_CREDENTIAL_CANARY';
const calls = [];
const context = {
    location: {origin}, URL, Headers,
    fetch: (path, options) => { calls.push({path: String(path), options}); return Promise.resolve('ok'); },
};
// Exercise the production authority gateways directly, in addition to whole-operation fixtures.
const boundary = vm.runInNewContext('(' + source.slice(0, source.indexOf('    const uuid =')) +
    'return {accountFetch, storageFetch}; })', context)({nonce: 'synthetic'});
const accountHeaders = {Authorization: 'Bearer ' + secret, 'Chatgpt-Account-Id': 'fixture'};
(async () => {
    await boundary.accountFetch('/backend-api/models', {headers: accountHeaders,
        credentials: 'include', redirect: 'follow', cache: 'default', referrerPolicy: 'unsafe-url'});
    assert.equal(calls.length, 1);
    assert.equal(calls[0].options.headers.Authorization, accountHeaders.Authorization);
    assert.equal(calls[0].options.credentials, 'same-origin');
    assert.equal(calls[0].options.redirect, 'error');
    assert.equal(calls[0].options.cache, 'no-store');
    assert.equal(calls[0].options.referrerPolicy, 'no-referrer');
    const bad = ['https://evil.invalid/', '//evil.invalid/backend-api/models',
        'https://chatgpt.com.evil.invalid/', 'https://chatgpt.com@evil.invalid/',
        'https://user:password@chatgpt.com/', 'http://chatgpt.com/', 'https://chatgpt.com:444/',
        'https://chatgpt.com/backend-api/models#credential', 'file:///tmp/credential', 'data:text/plain,credential'];
    for (const path of bad) {
        const before = calls.length;
        assert.throws(() => boundary.accountFetch(path, {headers: accountHeaders}));
        assert.equal(calls.length, before, 'deny before a network dispatch');
    }
    const signed = 'https://synthetic.blob.core.windows.net/fixture?sig=synthetic';
    for (const header of ['Authorization', 'Cookie', 'Chatgpt-Account-Id', 'OAI-Device-Id', 'X-Api-Key']) {
        const before = calls.length;
        assert.throws(() => boundary.storageFetch(signed, {headers: {[header]: secret}}));
        assert.equal(calls.length, before);
    }
    for (const path of [origin + '/backend-api/estuary/content', 'http://evil.invalid/',
        'https://user:password@synthetic.blob.core.windows.net/', signed + '#secret']) {
        assert.throws(() => boundary.storageFetch(path));
    }
    await boundary.storageFetch(signed, {method: 'PUT', headers: new Headers({
        'Content-Type': 'text/plain', 'x-ms-blob-type': 'BlockBlob', 'x-ms-version': '2020-04-08',
    }), body: 'synthetic file', credentials: 'include', redirect: 'follow', referrerPolicy: 'unsafe-url'});
    const transfer = calls.at(-1);
    assert.equal(transfer.options.credentials, 'omit');
    assert.equal(transfer.options.redirect, 'error');
    assert.equal(transfer.options.referrerPolicy, 'no-referrer');
    assert.equal(transfer.options.headers.has('Authorization'), false);

    // The complete production session operation must not export even unexpected credential fields.
    const account = '00000000-0000-4000-8000-a00000001043';
    const scope = createHash('sha256').update(JSON.stringify(['synthetic-user', account])).digest('hex');
    async function session(fail) {
        let receive;
        const frames = [];
        const port = {postMessage: value => frames.push(value), close() {}};
        const run = vm.runInNewContext('(' + source + ')', {
            ...context, crypto: webcrypto, TextEncoder, AbortController, AbortSignal,
            document: {cookie: ''}, setTimeout: () => 0,
            window: {addEventListener: (_, listener) => {receive = listener;}, removeEventListener() {}},
            fetch: async (_, options) => {
                assert.equal(options.redirect, 'error');
                assert.equal(options.referrerPolicy, 'no-referrer');
                if (fail) throw new Error(secret);
                return new Response(JSON.stringify({accessToken: secret, refresh_token: secret,
                    user: {id: 'synthetic-user', email: secret}, account: {id: account}, extra: {secret}}),
                    {headers: {'Content-Type': 'application/json'}});
            },
        });
        assert.equal(run({kind: 'session', nonce: 'synthetic'}), true);
        await receive({origin, data: 'synthetic', ports: [port]});
        assert.equal(frames.join('').includes(secret), false);
        return frames;
    }
    assert.deepEqual(await session(false), ['C' + JSON.stringify({scope, payload: {}}), 'D']);
    assert.deepEqual(await session(true), ['E0']);
    console.log('Credential gateways: pre-dispatch origin/header denials, credential-free storage, no referrer/redirect authority, and native session/error canaries passed.');
})().catch(error => { console.error(error); process.exitCode = 1; });
