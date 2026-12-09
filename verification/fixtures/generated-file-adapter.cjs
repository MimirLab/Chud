const assert = require('node:assert/strict');
const {readFileSync} = require('node:fs');
const vm = require('node:vm');
const {webcrypto, createHash} = require('node:crypto');
const adapter = readFileSync('app/src/main/assets/conversation-source.js', 'utf8');
const origin = 'https://chatgpt.com';
const id = '00000000-0000-4000-8000-a00000001010';
const account = '00000000-0000-4000-8000-a00000001021';
const scope = createHash('sha256').update(JSON.stringify(['synthetic', account])).digest('hex');
const href = 'sandbox:/mnt/data/fixture.zip';
const sourceText = '[Packet](' + href + ')';
const widgetProgram = '<box>' + sourceText + 'DIL.render()</box>';
const writingText = ':::writing{id="doc"}\nOriginal document\n:::';
const writingRecords = mode => ({doc: {id: 'doc', index: '0', content: mode === 'writing-changed' ? 'Changed ' + sourceText : sourceText,
    ...(mode === 'writing-malformed' ? {title: false} : {})}});
const hash = value => createHash('sha256').update(value).digest('hex');
const textFor = mode => mode === 'writing-empty' ? '' : mode.startsWith('writing') ? writingText : mode === 'reference' ? '[Packet][file]\n\n[file]: ' + href : sourceText;
const digestFor = mode => mode.startsWith('writing') && mode !== 'writing-old-digest' ?
    hash('chud-writing-source-v1\n' + hash(textFor(mode)) + '\n' + hash('doc') + ':0:' + hash('doc') + ':' + hash(sourceText) + '\n') : hash(textFor(mode));
const path = '/mnt/data/fixture.zip';
const asset = 'https://files.oaiusercontent.com/synthetic/fixture.zip?signature=synthetic';
const body = Uint8Array.from({length: 140031}, (_, i) => i * 31);

async function run(mode = 'ok', overrides = {}) {
    let receive, port, cookie = '';
    const frames = [], calls = [];
    let resolutions = 0;
    const json = value => new Response(JSON.stringify(value), {headers: {'Content-Type': 'application/json'}});
    const fetch = async (url, options) => {
        const address = String(url); calls.push(address);
        if (address === '/api/auth/session') return json({user: {id: 'synthetic'}, account: {id: account}, accessToken: 'synthetic'});
        if (address === asset) {
            assert.equal(options.credentials, 'omit'); assert.equal(options.redirect, 'error');
            assert.deepEqual(Object.keys(options.headers), []);
            const data = mode === 'empty' ? new Uint8Array() : body;
            return new Response(data, {headers: {'Content-Type': 'application/zip',
                ...(mode === 'unknown' ? {} : {'Content-Length': String(data.length + (mode === 'truncated' ? 1 : 0))})}});
        }
        assert.equal(options.headers['Chatgpt-Account-Id'], account);
        if (address === '/backend-api/conversation/' + id || address === '/backend-api/share/' + id) return json({
            conversation_id: id, current_node: mode === 'later-receipt' ? 'later' : 'reply', mapping: {
                root: {parent: null}, alternate: {parent: 'root'},
                prior: {parent: 'root', message: {author: {role: 'assistant'}, metadata: {code_interpreter_file_links: {[path]: 'file_FOREIGN_PRIOR'}}}},
                prompt: {parent: 'prior', message: {author: {role: 'user'}}},
                later: {parent: 'reply', message: {author: {role: 'assistant'}, metadata: {code_interpreter_file_links: {[path]: 'file_FOREIGN_LATER'}}}},
                reply: {parent: 'prompt', message: {id: 'message', author: {role: 'assistant'},
                    channel: mode === 'hidden' ? 'analysis' : 'final', content: {content_type: 'text', ...(mode === 'inline-text' ? {text: sourceText} : {parts: mode === 'writing-empty' ? [] : [mode.startsWith('widget') ? widgetProgram : mode === 'missing' ? 'Changed reply' : textFor(mode)]})},
                    ...(mode.startsWith('widget') ? {metadata: {model_dil_v2: {
                        ...(mode === 'widget-missing' ? {} : {fallbackMarkdown: mode === 'widget-empty' ? '' : mode === 'widget-malformed' ? false :
                            mode === 'widget-changed' ? 'Changed ' + sourceText : mode === 'widget-escaped' ? '[Packet](<escape>' + href + '</escape>)' : sourceText})
                    }}} : mode === 'preamble' ? {metadata: {is_thinking_preamble_message: true}} :
                        mode === 'optimistic' ? {metadata: {codex_optimistic_steering_assistant: true}} :
                        mode.startsWith('writing') ? {metadata: {writing_blocks: writingRecords(mode)}} :
                        mode === 'file-id' ? {metadata: {code_interpreter_file_links: {[path]: 'file_fixture'}}} : {})}},
            },
        });
        if (address.includes('/interpreter/download?')) {
            const query = new URL(address, origin).searchParams;
            assert.equal(query.get('sandbox_path'), path); assert.equal(query.get('message_id'), 'message');
            assert.equal(query.get('download_intent'), mode === 'preview' || overrides.preview === true ? 'false' : 'true');
        } else assert.ok(address === '/backend-api/share/' + id + '/file_from_message/message?file_path=%2Fmnt%2Fdata%2Ffixture.zip' ||
            address === '/backend-api/files/download/file_fixture?conversation_id=' + id + '&download_intent=true' ||
            address === '/backend-api/files/download/file_fixture?conversation_id=' + id + '&download_intent=false' ||
            address === '/backend-api/share/' + id + '/file/file_fixture');
        resolutions++;
        if (mode === 'preparing' || mode === 'warming' && resolutions < 3) return json({status: 'retry'});
        if (mode === 'file-not-found') return json({status: 'error', error_code: 'file_not_found'});
        if (mode === 'prepare-scope-change') {cookie = '_account=foreign'; return json({status: 'retry'});}
        return json(mode === 'expired' ? {status: 'error'} : {download_url: mode === 'foreign' ? 'https://example.invalid/secret' : asset});
    };
    const context = vm.createContext({
        location: {origin}, document: {get cookie() {return cookie;}, querySelectorAll: () => [{getAttribute: () => '/cdn/633146.abcdef.js'}]},
        fetch, crypto: webcrypto, AbortController, AbortSignal, TextEncoder, URL, Headers, URLSearchParams, clearTimeout,
        setTimeout: (callback, delay) => setTimeout(callback, delay).unref(),
        window: {addEventListener: (_, handler) => {receive = handler;}, removeEventListener() {}},
    });
    const script = new vm.Script(`(${adapter})`);
    port = {postMessage(frame) {
        frames.push(frame);
        if (typeof frame !== 'string') queueMicrotask(() => {
            if (mode === 'scope-change') cookie = '_account=foreign';
            port.onmessage({data: mode === 'cancel' ? 'X' : 'A'});
        });
    }, close() {}};
    script.runInContext(context)({kind: 'generatedFile', nonce: 'fixture', id, scope,
        head: mode === 'later-receipt' ? 'later' : 'reply', node: 'reply', message: 'message', href, path, sourceDigest: digestFor(mode), preview: mode === 'preview', shared: false, maximum: 1_000_000, ...overrides});
    await receive({data: 'fixture', ports: [port]});
    return {frames, calls};
}

const suiteTimer = setTimeout(() => {throw new Error('File adapter fixture timed out');}, 25000);
(async () => {
    for (const mode of ['ok', 'unknown', 'empty', 'file-id', 'prior-receipt', 'later-receipt', 'reference', 'inline-text', 'preview', 'warming', 'widget', 'widget-escaped', 'writing', 'writing-empty']) for (const shared of [false, true]) {
        const {frames} = await run(mode, {shared});
        assert.equal(frames.at(-1), 'D');
        assert.equal(JSON.parse(frames[0].slice(1)).mime, 'application/zip');
        const data = Buffer.concat(frames.filter(f => typeof f !== 'string').map(f => Buffer.from(f)));
        assert.deepEqual(data, Buffer.from(mode === 'empty' ? [] : body));
        assert.ok(!frames.some(f => typeof f === 'string' && f.includes('signature=')));
    }
    for (const shared of [false, true]) assert.equal((await run('file-id', {preview: true, shared})).frames.at(-1), 'D');
    for (const [mode, expected, overrides] of [
        ['ok', 'E409', {head: 'alternate'}], ['ok', 'E409', {message: 'another'}],
        ['ok', 'E409', {href: 'sandbox:/mnt/data/unrelated.zip', path: '/mnt/data/unrelated.zip'}],
        ['ok', 'E409', {sourceDigest: 'b'.repeat(64)}], ['hidden', 'E409'], ['missing', 'E409'], ['foreign', 'E-2'], ['expired', 'E410'],
        ['preparing', 'E425'], ['file-not-found', 'E404'], ['prepare-scope-change', 'E409'], ['truncated', 'E-2'], ['ok', 'E-2', {maximum: 10}], ['scope-change', 'E409'], ['cancel', 'E0'],
        ['widget-empty','E409'],['widget-missing','E409'],['widget-malformed','E409'],['widget-changed','E409'],
        ['widget','E409',{sourceDigest:createHash('sha256').update(widgetProgram).digest('hex')}],
        ['writing-changed','E409'], ['writing-malformed','E409'], ['writing-old-digest','E409'],
        ['preamble','E409'], ['optimistic','E409'],
    ]) {
        const {frames, calls} = await run(mode, overrides);
        assert.equal(frames.at(-1), expected, mode);
        if (expected === 'E409' && mode !== 'scope-change') assert.ok(!calls.includes(asset));
        assert.ok(!calls.includes('https://example.invalid/secret'));
    }
    console.log('Passed 55 generated-file cases: owned/shared, saved and metadata-only writing overrides with changed/malformed/old-source rejection, hidden/preamble/optimistic source rejection, readable widget source, receipt/file routes, exact bytes, branch/message guards, expiry, bounds, cancellation and scope change.');
})().then(() => clearTimeout(suiteTimer), error => {clearTimeout(suiteTimer); console.error(error); process.exitCode = 1;});
