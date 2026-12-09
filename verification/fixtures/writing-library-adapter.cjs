const assert = require('node:assert/strict');
const {readFileSync} = require('node:fs');
const vm = require('node:vm');
const {webcrypto, createHash} = require('node:crypto');
const http = require('node:http');
const {gzipSync} = require('node:zlib');
const adapter = readFileSync('app/src/main/assets/conversation-source.js', 'utf8');
const origin = 'https://chatgpt.com';
const id = '00000000-0000-4000-8000-000000000086';
const account = '00000000-0000-4000-8000-000000000087';
const hash = value => createHash('sha256').update(value).digest('hex');
const scope = hash(JSON.stringify(['synthetic', account]));
const original = ':::writing{id="doc"}\nOriginal preview\n:::';
const preview = 'Saved preview';
const sourceDigest = hash('chud-writing-source-v1\n' + hash(original) + '\n' + hash('doc') + ':0:' + hash('doc') + ':' + hash(preview) + '\n');
const body = '# Current document\n\nA versioned synthetic document. 🛠';
const asset = 'https://files.oaiusercontent.com/synthetic/version.md?signature=synthetic';

async function run(mode = 'ok', overrides = {}) {
    const request = {nonce:'fixture', kind:'writingLibrary', scope, id, head:'reply', node:'reply', message:'message',
        key:'doc', library:'library-doc', sourceDigest, ...overrides};
    let listener, cookie = '', wire = '', versions = 0, resolutions = 0, downloads = 0, code, packet, pulledBytes=0, bodyCancelled=false;
    const calls = [];
    let gzipServer, gzipUrl;
    if (mode === 'gzip') {
        const encoded = gzipSync(Buffer.from(body));
        gzipServer = http.createServer((request, response) => {
            response.writeHead(200, {'Content-Type':'text/markdown','Content-Encoding':'gzip','Content-Length':String(encoded.length)});
            response.end(encoded);
        });
        await new Promise(resolve=>gzipServer.listen(0,'127.0.0.1',resolve));
        gzipUrl = 'http://127.0.0.1:'+gzipServer.address().port+'/synthetic';
    }
    let close;
    const closed = new Promise(resolve => { close = resolve; });
    const port = {onmessage:null, close, postMessage(frame) {
        if (frame.startsWith('C')) wire += frame.slice(1);
        else if (frame === 'D') packet = JSON.parse(wire);
        else { assert.match(frame, /^E-?\d+$/); code = Number(frame.slice(1)); }
    }};
    const json = value => new Response(JSON.stringify(value), {headers:{'Content-Type':'application/json'}});
    const localUrls = {
        'local-api':'/api/library/files/library-doc/content',
        'local-redirect':'/files/library/files/library-doc/content_redirect',
        'local-backend':'/backend-api/files/library/files/library-doc/download_redirect',
        'local-estuary':'/backend-api/estuary/content?id=synthetic',
        'local-download':'/backend-api/files/library/content_download?id=synthetic',
    };
    const refusedUrls = {
        'foreign':'https://example.invalid/body', 'http':'http://files.oaiusercontent.com/body',
        'userinfo':'https://synthetic@files.oaiusercontent.com/body', 'fragment':asset+'#fragment',
        'wrong-local-id':'/api/library/files/another-library/content', 'wrong-local-route':'/backend-api/settings/user',
        'backslash':'https://chatgpt.com\\@example.invalid/body',
    };
    const advertised = localUrls[mode] || refusedUrls[mode] || asset;
    const downloaded = mode === 'local-redirect' ? origin+'/backend-api/files/library/files/library-doc/content_redirect' : new URL(advertised, origin).href;
    const fetch = async (url, options) => {
        const address = String(url); calls.push(address);
        assert.equal(options.redirect,'error'); assert.equal(options.referrerPolicy,'no-referrer');
        if (address === '/api/auth/session') return json({user:{id:'synthetic'},account:{id:account},accessToken:'synthetic'});
        if (address === downloaded) {
            downloads++;
            if (downloaded.startsWith(origin+'/')) { assert.equal(options.credentials,'same-origin'); assert.equal(options.headers['Chatgpt-Account-Id'],account); }
            else { assert.equal(options.credentials,'omit'); assert.deepEqual(Object.keys(options.headers),[]); }
            if (mode === 'gzip') return globalThis.fetch(gzipUrl,{signal:options.signal,redirect:'error'});
            if (mode === 'redirect-response') return new Response(null,{status:302,headers:{Location:'https://example.invalid/never-follow'}});
            if (mode === 'empty') return new Response(null,{headers:{'Content-Length':'0'}});
            if (mode === 'scope-body') cookie = '_account=other';
            if (mode === 'cancel') port.onmessage({data:'X'});
            const text = mode==='preview-long'?'x'.repeat(65535)+'🛠'+'z'.repeat(1024*1024):mode==='preview-exact'?'x'.repeat(65536):
                body+(mode === 'changed' && versions >= 3 ? '\n\nA newer version.' : '');
            const data = mode === 'invalid-utf8' ? new Uint8Array([255,255]) : ['stream-too-large','decoded-too-large'].includes(mode)
                ? new Uint8Array(16*1024*1024+1) : new TextEncoder().encode(text);
            const length = mode === 'declared-too-large' ? 16*1024*1024+1 : data.length+(mode === 'truncated' ? 1 : 0);
            let offset=0;
            return new Response(new ReadableStream({pull(controller) {
                if (offset === data.length) { controller.close(); return; }
                const end=Math.min(data.length,offset+(['stream-too-large','decoded-too-large'].includes(mode)?1024*1024:17));
                pulledBytes+=end-offset;controller.enqueue(data.slice(offset,end));offset=end;
            },cancel(){bodyCancelled=true;}}),{headers:{'Content-Type':'text/markdown',...(mode==='decoded-too-large'?{'Content-Encoding':'gzip','Content-Length':'1'}:
                mode==='stream-too-large'?{}:{'Content-Length':String(length)})}});
        }
        assert.equal(options.credentials,'same-origin'); assert.equal(options.headers['Chatgpt-Account-Id'],account);
        if (address === '/backend-api/conversation/'+id) {
            if (mode === 'graph-denied') return new Response(null,{status:403});
            const metadata = {writing_blocks:{doc:{id:'doc',index:0,content:preview,library_file_id:mode==='binding'?'other-library':'library-doc'}}};
            if (mode === 'malformed-record') metadata.writing_blocks.doc.content=7;
            if (mode === 'preamble') metadata.is_thinking_preamble_message=true;
            if (mode === 'optimistic') metadata.codex_optimistic_steering_assistant=true;
            const message = {id:mode==='message'?'other-message':'message',author:{role:mode==='user'?'user':'assistant'},
                channel:mode==='hidden'?'analysis':'final',content:{content_type:'text',parts:[mode==='source'?'Changed preview':original]},metadata};
            return json({conversation_id:mode==='conversation'?'other-conversation':id,current_node:'reply',mapping:{
                root:{parent:null},prompt:{parent:'root'},alternate:{parent:'root'},reply:{parent:'prompt',message}}});
        }
        if (address.startsWith('/backend-api/files/library/files/library-doc/versions?limit=20')) {
            versions++;
            if (mode === 'scope-version') cookie='_account=other';
            if (mode === 'version-denied') return new Response(null,{status:403});
            const next = new URL(address,origin).searchParams.get('cursor');
            if (next != null) assert.equal(next,'older');
            let items=next?[{file_id:'file-0',version_number:0,is_current:false}]:[
                {file_id:'file-2',version_number:2,is_current:true},{file_id:'file-1',version_number:1,is_current:false}];
            if (mode === 'history-removed' && versions>1) items=items.slice(0,1);
            if (mode === 'history-empty') items=[];
            if (mode === 'history-duplicate') items.push({...items[1]});
            if (mode === 'history-reused-file') items[1].file_id=items[0].file_id;
            if (mode === 'history-no-current') items.forEach(row=>delete row.is_current);
            if (mode === 'history-fractional') items[1].version_number=1.5;
            if (mode === 'history-current') items[1].is_current='false';
            if (mode === 'history-file') items[1].file_id='invalid/file';
            if (mode === 'history-large') items=Array.from({length:21},(_,i)=>({file_id:'file-'+i,version_number:i,is_current:false}));
            const cursor=mode==='history-cursor'?42:mode==='history-self'?'older':mode==='history-empty'?'older':next?null:'older';
            return json({items,cursor});
        }
        if (address === '/backend-api/files/library/files/library-doc/versions?limit=1') {
            versions++;
            if (mode === 'scope-version') cookie='_account=other';
            if (mode === 'version-denied') return new Response(null,{status:403});
            const number = mode==='changed' && versions>=2 ? 2 : mode==='unstable' ? versions : 1;
            const row={is_current:true,file_id:'file-'+number,version_number:number};
            if (mode==='fractional-version') row.version_number=1.5;
            if (mode==='invalid-file') row.file_id='invalid/file';
            return json({items:mode==='missing-version'?[]:mode==='ambiguous-version'?[row,{...row,file_id:'other-file'}]:[row]});
        }
        if (address.startsWith('/backend-api/files/download/file-')) {
            resolutions++;
            const parsed=new URL(address,origin);
            assert.equal(parsed.searchParams.get('check_context_scopes_for_conversation_id'),id);
            assert.equal(parsed.searchParams.get('download_intent'),'false'); assert.equal(parsed.searchParams.has('conversation_id'),false);
            if (mode==='scope-resolver') cookie='_account=other';
            return json(mode==='preparing'?{status:'retry'}:mode==='missing-file'?{status:'error',error_code:'file_not_found'}:{status:'success',download_url:advertised});
        }
        throw Error('Unexpected fixture request');
    };
    const context=vm.createContext({location:{origin},document:{get cookie(){return cookie;}},crypto:webcrypto,TextEncoder,TextDecoder,
        Uint8Array,URL,URLSearchParams,Headers,AbortController,fetch,setTimeout:fn=>setTimeout(fn,0),clearTimeout,
        window:{addEventListener:(_,fn)=>{listener=fn;},removeEventListener:()=>{}}});
    vm.runInContext('('+adapter+')',context)(request);
    listener({data:request.nonce,ports:[port]});
    try { await closed; } finally {
        if (gzipServer) await new Promise(resolve=>{gzipServer.close(resolve);gzipServer.closeAllConnections();});
    }
    return {packet,code,calls,versions,resolutions,downloads,pulledBytes,bodyCancelled};
}

(async()=>{
    let count=0;
    for (const mode of ['ok','local-api','local-redirect','local-backend','local-estuary','local-download','changed','empty','gzip']) {
        const result=await run(mode); count++;
        assert.equal(result.code,undefined,mode); assert.equal(result.packet.scope,scope);
        assert.equal(result.packet.payload.library,'library-doc'); assert.equal(result.packet.payload.source_digest,sourceDigest);
        assert.equal(result.packet.payload.version,mode==='changed'?2:1);
        assert.equal(result.packet.payload.content,mode==='empty'?'':body+(mode==='changed'?'\n\nA newer version.':''));
        assert.equal(result.downloads,mode==='changed'?2:1);
    }
    const unchanged=await run('ok',{known:{file:'file-1',number:1}});count++;
    assert.equal(unchanged.packet.payload.unchanged,true); assert.equal(unchanged.packet.payload.content,undefined);
    assert.equal(unchanged.downloads,0); assert.equal(unchanged.resolutions,0); assert.equal(unchanged.versions,1);
    for (const mode of ['foreign','http','userinfo','fragment','wrong-local-id','wrong-local-route','backslash','binding','malformed-record',
        'preamble','optimistic','message','user','hidden','source','conversation','missing-version','ambiguous-version','fractional-version',
        'invalid-file','scope-version','scope-resolver','scope-body','graph-denied','version-denied','cancel','invalid-utf8','declared-too-large',
        'truncated','preparing','missing-file','unstable','redirect-response']) {
        const result=await run(mode); count++;
        assert.equal(result.packet,undefined,mode); assert.equal(typeof result.code,'number',mode);
        if (['binding','malformed-record','preamble','optimistic','message','user','hidden','source','conversation','graph-denied'].includes(mode)) assert.equal(result.versions,0,mode);
        if (['foreign','http','userinfo','fragment','wrong-local-id','wrong-local-route','backslash','scope-version','scope-resolver'].includes(mode)) assert.equal(result.downloads,0,mode);
        if (mode==='preparing') assert.equal(result.resolutions,5);
        if (mode==='unstable') assert.equal(result.downloads,2);
    }
    for (const override of [{head:'alternate'},{sourceDigest:'b'.repeat(64)},{key:'other'},{shared:true},{known:{file:'bad/file',number:1}},
        {known:{file:'file-1',number:1.5}}]) {
        const result=await run('ok',override);count++;assert.equal(result.packet,undefined);assert.equal(result.downloads,0);
    }
    // One big chunk proves the byte bound independently of declared lengths.
    for (const mode of ['stream-too-large','decoded-too-large']) {
        const oversized=await run(mode);count++;
        assert.equal(oversized.packet,undefined);assert.equal(oversized.code,413);
    }
    for(const mode of ['ok','empty','gzip','preview-long','preview-exact','changed','decoded-too-large','stream-too-large']){
        const r=await run(mode,{kind:'writingLibraryPreview'});count++;
        assert.equal(r.code,undefined,mode);assert.equal(r.packet.payload.preview,true,mode);
        const value=r.packet.payload.content;
        assert.ok(Buffer.byteLength(value)<=65536,mode);assert.equal(value.includes('\uFFFD'),false,mode);
        assert.equal(r.packet.payload.truncated,['preview-long','decoded-too-large','stream-too-large'].includes(mode),mode);
        if(mode==='preview-long'){assert.equal(value,'x'.repeat(65535));assert.ok(r.pulledBytes<=65536+3*17);assert.equal(r.bodyCancelled,true);}
        if(mode==='preview-exact'){assert.equal(value,'x'.repeat(65536));assert.equal(r.packet.payload.truncated,false);}
        if(mode==='decoded-too-large'){assert.equal(value.length,65536);assert.ok(r.pulledBytes<16*1024*1024);assert.equal(r.bodyCancelled,true);}
        if(mode==='changed')assert.equal(r.packet.payload.version,2);
    }
    const kept=await run('ok',{kind:'writingLibraryPreview',known:{file:'file-1',number:1}});count++;
    assert.equal(kept.packet.payload.preview,true);assert.equal(kept.packet.payload.unchanged,true);
    assert.equal(kept.packet.payload.content,undefined);assert.equal(kept.downloads,0);
    for(const mode of ['binding','source','hidden','graph-denied','foreign','scope-body','invalid-utf8','unstable','truncated','declared-too-large']){
        const r=await run(mode,{kind:'writingLibraryPreview'});count++;
        assert.equal(r.packet,undefined,mode);assert.equal(typeof r.code,'number',mode);
    }
    for (const cursor of [null,'older']) {
        const r=await run('ok',{kind:'writingLibraryHistory',cursor});count++;
        assert.equal(r.code,undefined);assert.equal(r.downloads,0);assert.equal(r.versions,1);
        assert.equal(r.packet.payload.items[0].version,cursor?0:2);
        assert.equal(r.packet.payload.cursor,cursor?null:'older');
        assert.equal(r.packet.payload.library,'library-doc');assert.equal(r.packet.payload.source_digest,sourceDigest);
    }
    for (const mode of ['history-reused-file','history-no-current']) {
        const r=await run(mode,{kind:'writingLibraryHistory'});count++;assert.equal(r.code,undefined);assert.equal(r.packet.payload.items.length,2);
        if(mode==='history-no-current')assert.ok(r.packet.payload.items.every(row=>row.current===false));
    }
    for (const mode of ['history-duplicate','history-fractional','history-current','history-file','history-large','history-cursor','history-empty',
        'scope-version','version-denied','binding','source','graph-denied']) {
        const r=await run(mode,{kind:'writingLibraryHistory'});count++;
        assert.equal(r.packet,undefined,mode);assert.equal(typeof r.code,'number',mode);assert.equal(r.downloads,0,mode);
    }
    for (const overrides of [{cursor:42},{cursor:''},{cursor:'x'.repeat(4097)},{cursor:'older',kind:'writingLibraryHistory'}]) {
        const r=await run(overrides.cursor==='older'?'history-self':'ok',{kind:'writingLibraryHistory',...overrides});count++;
        assert.equal(r.packet,undefined);assert.equal(r.downloads,0);
    }
    const historical={kind:'writingLibraryHistorical',version:{file:'file-1',number:1}};
    for (const [cursor,version] of [[null,historical.version],['older',{file:'file-0',number:0}]]) {
        const r=await run('ok',{...historical,cursor,version});count++;
        assert.equal(r.code,undefined);assert.equal(r.packet.payload.historical,true);
        assert.equal(r.packet.payload.file,version.file);assert.equal(r.packet.payload.version,version.number);
        assert.equal(r.packet.payload.content,body);assert.equal(r.versions,2);assert.equal(r.downloads,1);
        assert.equal(r.calls.some(url=>url.endsWith('/versions?limit=1')),false);
    }
    for (const mode of ['history-removed','binding','source','graph-denied','version-denied','scope-body','scope-resolver','foreign','cancel',
        'invalid-utf8','truncated','declared-too-large','stream-too-large','decoded-too-large']) {
        const r=await run(mode,historical);count++;
        assert.equal(r.packet,undefined,mode);assert.equal(typeof r.code,'number',mode);
        if(mode==='history-removed'){assert.equal(r.downloads,1);assert.equal(r.code,409);}
    }
    for (const version of [{file:'file-99',number:1},{file:'file-1',number:99},{file:'invalid/file',number:1},{file:'file-1',number:1.5},null]) {
        const r=await run('ok',{...historical,version});count++;assert.equal(r.packet,undefined);assert.equal(r.downloads,0);
    }
    process.stdout.write(`Writing Library adapter fixtures passed (${count} cases).\n`);
})().catch(error=>{process.stderr.write(error.stack+'\n');process.exitCode=1;});
