const assert = require('node:assert/strict');
const {readFileSync} = require('node:fs');
const vm = require('node:vm');
const {webcrypto, createHash} = require('node:crypto');
const adapter = readFileSync('app/src/main/assets/conversation-source.js', 'utf8');
const hash = text => createHash('sha256').update(text).digest('hex');
const origin = 'https://chatgpt.com';
const id = '00000000-0000-4000-8000-000000000086';
const account = '00000000-0000-4000-8000-000000000087';
const scope = hash(JSON.stringify(['synthetic', account]));
const original = ':::writing{id="doc"}\nOriginal preview\n:::';
const old = 'Old Library preview';
const sourceDigest = hash('chud-writing-source-v1\n' + hash(original) + '\n' + hash('doc') + ':0:' + hash('doc') + ':' + hash(old) + '\n');
const href = 'sandbox:/mnt/data/diagram.svg', path = '/mnt/data/diagram.svg';
const body = '# Current document\n\n![Current diagram](' + href + ')';
const documentUrl = 'https://files.oaiusercontent.com/synthetic/current.md';
const assetUrl = 'https://files.oaiusercontent.com/synthetic/current.svg';
const bytes = Uint8Array.from({length: 140031}, (_, i) => i * 31);

async function run(mode = 'ok', overrides = {}) {
    let receive, port, cookie = '', assetRead = false, versionReads = 0, resolutions = 0;
    const frames = [], calls = [];
    const request = {kind:'writingLibraryFile',nonce:'fixture',scope,id,head:'reply',node:'reply',message:'message',
        key:'doc',library:'library-doc',sourceDigest,documentDigest:hash(body),version:{file:'file-current',number:2},
        href,path,maximum:1000000,shared:false,...overrides};
    const json = value => new Response(JSON.stringify(value),{headers:{'Content-Type':'application/json'}});
    const fetch = async (url, options) => {
        const address = String(url); calls.push(address);
        if (address === '/api/auth/session') return json({user:{id:'synthetic'},account:{id:account},accessToken:'synthetic'});
        if (address === documentUrl || address === assetUrl) {
            assert.equal(options.credentials,'omit'); assert.equal(options.redirect,'error'); assert.deepEqual(Object.keys(options.headers),[]);
            if (address === documentUrl) return new Response(mode === 'body-changed' ? body+' changed' : body);
            assetRead = true;
            const value = mode === 'empty' ? new Uint8Array() : bytes;
            return new Response(value,{headers:{'Content-Type':'image/svg+xml',
                ...(mode==='unknown-length'?{}:{'Content-Length':String(value.length+(mode==='truncated'?1:0))})}});
        }
        assert.equal(options.headers['Chatgpt-Account-Id'],account);
        assert.equal(options.credentials,'same-origin');
        if (address === '/backend-api/conversation/'+id) {
            if (mode==='graph-denied') return new Response(null,{status:403});
            const metadata = {writing_blocks:{doc:{id:'doc',index:0,content:old,library_file_id:mode==='binding'?'other-library':'library-doc'}},
                code_interpreter_file_links:{[path]:'file_OBSOLETE'}};
            if (mode==='preamble') metadata.is_thinking_preamble_message=true;
            return json({conversation_id:id,current_node:'reply',mapping:{root:{parent:null},prompt:{parent:'root'},alternate:{parent:'root'},
                reply:{parent:'prompt',message:{id:'message',author:{role:mode==='user'?'user':'assistant'},channel:mode==='hidden'?'analysis':'final',
                    content:{content_type:'text',parts:[mode==='source-changed' && assetRead?'Changed source':original]},metadata}}}});
        }
        if (address === '/backend-api/files/library/files/library-doc/versions?limit=1') {
            versionReads++;
            if (mode==='version-denied') return new Response(null,{status:403});
            const changed = mode==='final-version-changed' && assetRead;
            return json({items:[{file_id:changed?'file-new':'file-current',version_number:changed?3:2,is_current:true}]});
        }
        if (address.startsWith('/backend-api/files/download/file-current?')) {
            const query=new URL(address,origin).searchParams;
            assert.equal(query.get('check_context_scopes_for_conversation_id'),id); assert.equal(query.get('download_intent'),'false');
            return json({status:'success',download_url:documentUrl});
        }
        assert.ok(address.startsWith('/backend-api/conversation/'+id+'/interpreter/download?'),'Must not borrow file_OBSOLETE');
        const query=new URL(address,origin).searchParams;
        assert.equal(query.get('message_id'),'message'); assert.equal(query.get('sandbox_path'),path);
        assert.equal(query.get('download_intent'),request.preview===true?'false':'true');
        resolutions++;
        if (mode==='warming' && resolutions<3) return json({status:'retry'});
        if (mode==='missing') return json({status:'error',error_code:'file_not_found'});
        return json({status:'success',download_url:mode==='foreign'?'https://example.invalid/never-fetch':assetUrl});
    };
    const context=vm.createContext({location:{origin},document:{get cookie(){return cookie;}},crypto:webcrypto,TextEncoder,TextDecoder,
        Uint8Array,URL,URLSearchParams,Headers,AbortController,fetch,setTimeout:fn=>setTimeout(fn,0),clearTimeout,
        window:{addEventListener:(_,fn)=>{receive=fn;},removeEventListener:()=>{}}});
    port={postMessage(frame){
        frames.push(frame);
        if(typeof frame!=='string')queueMicrotask(()=>{
            if(mode==='account-changed')cookie='_account=other';
            port.onmessage({data:mode==='cancel'?'X':'A'});
        });
    },close(){}};
    vm.runInContext('('+adapter+')',context)(request);
    await receive({data:'fixture',ports:[port]});
    return {frames,calls,versionReads,resolutions};
}

(async()=>{
    let count=0;
    for (const [mode,overrides] of [['ok',{}],['ok',{preview:true}],['empty',{}],['unknown-length',{}],['warming',{}]]) {
        const r=await run(mode,overrides);count++;
        assert.equal(r.frames.at(-1),'D',mode);
        assert.deepEqual(Buffer.concat(r.frames.filter(f=>typeof f!=='string').map(f=>Buffer.from(f))),Buffer.from(mode==='empty'?[]:bytes));
        assert.equal(r.versionReads,3); assert.equal(r.resolutions,mode==='warming'?3:1);
        assert.ok(!r.calls.some(v=>v.includes('file_OBSOLETE')));
    }
    for (const mode of ['body-changed','binding','preamble','user','hidden','graph-denied','version-denied','missing','foreign',
        'truncated','final-version-changed','source-changed','account-changed','cancel']) {
        const r=await run(mode);count++;
        assert.notEqual(r.frames.at(-1),'D',mode); assert.match(r.frames.at(-1),/^E-?\d+$/,mode);
        if(['body-changed','binding','preamble','user','hidden','graph-denied','version-denied'].includes(mode))assert.equal(r.resolutions,0,mode);
        if(['final-version-changed','source-changed'].includes(mode))assert.ok(r.frames.some(f=>typeof f!=='string'),mode);
        assert.ok(!r.calls.some(v=>v.includes('example.invalid')));
    }
    for(const override of [{head:'alternate'},{message:'other'},{sourceDigest:'b'.repeat(64)},{documentDigest:'b'.repeat(64)},
        {version:{file:'file-current',number:1}},{version:{file:'file-other',number:2}},{version:{file:'file-current',number:2.5}},
        {href:'sandbox:/mnt/data/other.svg',path:'/mnt/data/other.svg'},{shared:true},{post:'post-other'},{known:{file:'file-current',number:2}},
        {path:'/mnt/data/../secret'},{maximum:0}]){
        const r=await run('ok',override);count++;
        assert.match(r.frames.at(-1),/^E-?\d+$/);assert.equal(r.resolutions,0);assert.ok(!r.calls.includes(assetUrl));
    }
    console.log('Writing media adapter fixtures passed ('+count+' cases).');
})().catch(error=>{console.error(error);process.exitCode=1;});
