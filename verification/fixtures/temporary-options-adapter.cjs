const assert = require('node:assert/strict');
const vm = require('node:vm');
const {readFileSync} = require('node:fs');
const {webcrypto, createHash} = require('node:crypto');
const source = readFileSync('app/src/main/assets/conversation-source.js', 'utf8').replace('/*CHUD_TEMPORARY_CHAT*/', 'return ('+readFileSync('app/src/main/assets/temporary-chat.js', 'utf8')+')(input);');
const account = '00000000-0000-4000-8000-a00000001021', user = 'synthetic-user';
const scope = createHash('sha256').update(JSON.stringify([user, account])).digest('hex');
const accountKey = JSON.stringify([user, account]);
async function run(mode = 'offered') {
    let receive, cookie = '', waits = 0, identityReads = 0, readyReads = 0, storageReads = 0;
    const frames = []; const token = {id: 'scope'}; const chain = new Map([[token.id, {token}]]);
    const atoms = {f: 'account', k: 'user', e: 'structure', h: 'sender', n: 'identity'};
    const engine = {
        getFeatureGate: key => {assert.equal(key, '2958953032'); return {value: mode !== 'gate-off'};},
        getLayer: key => {assert.equal(key, '2590740961'); return mode === 'bad-layer' ? null : {get: (field, fallback) => {
            assert.ok(['enabled','default_personalized'].includes(field)); assert.equal(fallback, false);
            return field === 'enabled' ? mode !== 'layer-off' : mode !== 'default-off';
        }};},
    };
    const providerScope = {get: key => {
        if (key === 'account') {identityReads++; return mode === 'identity-delayed' && waits < 2 || mode === 'identity-missing' ? null : mode === 'identity-foreign' ? 'foreign' : account;}
        if (key === 'user') return user;
        if (key === 'identity') return {accountStructure: mode === 'other-structure' ? 'other' : mode === 'workspace' ? 'workspace' : 'personal'};
        if (key === 'structure') return {status: 'loaded', structure: 'personal'};
        if (key === 'sender') return user;
        if (key === 'ready-key') {readyReads++; return mode === 'key-foreign' ? 'foreign-account-key' : mode === 'key-missing' || mode === 'key-delayed' && waits < 2 ? null : accountKey;}
        if (key === 'flags-loading') return mode === 'loading' || mode === 'loading-delayed' && waits < 2;
        if (key === 'flags-engine') return mode === 'engine-missing' ? null : engine;
        throw new Error('No mounted web atom may supply the native default: '+key);
    }};
    const runtime = key => ({OWtl: {a: token}, kCjN: {a: () => providerScope}, SPnB: atoms, PP3M: {f: 'ready-key'}, OMIV: {i: 'flags-loading', g: 'flags-engine'},
        kpIY: {k: (key, fallback) => {
            assert.equal(key, 'chatgpt-temporary-chat-personalization-v1'); assert.deepEqual(Object.keys(fallback), []); storageReads++;
            if (mode === 'cookie-change') cookie = '_account=foreign';
            if (mode === 'storage-malformed') return [];
            if (mode === 'stored-false') return {[accountKey]: false};
            if (mode === 'stored-true') return {[accountKey]: true};
            if (mode === 'stored-malformed') return {[accountKey]: 'true'};
            return {'foreign-key': true};
        }},
        Kwur: {e: () => false, Request: new Proxy({}, {get(){throw new Error('Options must not invoke a provider operation.');}})},
    })[key];
    runtime.e = async chunk => assert.equal(chunk, 405789);
    const context = vm.createContext({Map, location: {origin: 'https://chatgpt.com'}, document: {get cookie(){return cookie;},
        querySelectorAll: s => s === 'link[href]' ? [{getAttribute: () => '/cdn/633146.abcdef.js'}] : [{'__reactFiber$fixture': {memoizedProps: {value: chain}}}]},
        fetch: async url => {assert.equal(String(url), '/api/auth/session'); return new Response(JSON.stringify({user: {id: user}, account: {id: account}, accessToken: 'synthetic'}), {headers: {'Content-Type': 'application/json'}});},
        crypto: webcrypto, AbortController, AbortSignal, TextEncoder, URL, Headers, URLSearchParams, Intl, clearTimeout,
        setTimeout: (fn, ms) => {if (ms === 500) {waits++; queueMicrotask(fn); return 0;} const t = setTimeout(fn, ms); return t.unref();},
        window: {addEventListener: (_, fn) => {receive = fn;}, removeEventListener(){}}});
    const module = new vm.SyntheticModule(['__webpack_require__'], function(){this.setExport('__webpack_require__', runtime);}, {context});
    await module.link(() => {}); await module.evaluate();
    const script = new vm.Script('('+source+')', {importModuleDynamically: async () => module});
    const port = {postMessage: f => frames.push(f), close(){}};
    script.runInContext(context)({kind: 'temporaryChatPersonalization', scope, nonce: 'fixture'});
    await receive({data: 'fixture', ports: [port]});
    const wire = frames.filter(f => String(f).startsWith('C')).map(f => f.slice(1)).join('');
    assert.ok(!frames.join('').includes(account)); assert.ok(!frames.join('').includes(user));
    assert.ok(!frames.some(f => String(f).startsWith('R')));
    return {frames, waits, identityReads, readyReads, storageReads, payload: wire ? JSON.parse(wire).payload : null};
}
(async () => {
    let count = 0;
    for (const mode of ['offered','workspace','stored-true','key-delayed','loading-delayed','identity-delayed']) {
        const r = await run(mode); assert.deepEqual(r.payload, {personalization_available: true, default_personalized: true}, mode); count++;
    }
    for (const mode of ['stored-false','default-off']) {const r = await run(mode); assert.deepEqual(r.payload, {personalization_available: true, default_personalized: false}, mode); count++;}
    for (const mode of ['gate-off','layer-off','other-structure']) {
        const r = await run(mode); assert.deepEqual(r.payload, {personalization_available: false, default_personalized: false}, mode); assert.equal(r.storageReads, 0); count++;
    }
    for (const [mode, error] of [['identity-foreign',409],['key-foreign',409],['cookie-change',409],['key-missing',503],['loading',503],['engine-missing',503],
        ['identity-missing',503],['storage-malformed',415],['stored-malformed',415],['bad-layer',415]]) {
        const r = await run(mode); assert.equal(r.frames.at(-1), 'E'+error, mode); assert.equal(r.payload, null); count++;
    }
    console.log(`Temporary personalization options: ${count} cases passed; no provider mutations.`);
})().catch(e => {console.error(e);process.exitCode=1;});
