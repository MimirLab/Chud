const assert = require('node:assert/strict');
const {readFileSync} = require('node:fs');
const vm = require('node:vm');
const {createHash, webcrypto} = require('node:crypto');
const script = readFileSync('app/src/main/assets/conversation-source.js', 'utf8');
const origin = 'https://chatgpt.com';
const id = '00000000-0000-4000-8000-a00000001010';
const account = '00000000-0000-4000-8000-a00000001021';
const scope = createHash('sha256').update(JSON.stringify(['synthetic', account])).digest('hex');
const bytes = Uint8Array.from({length:140031}, (_, i) => i * 31);
const snapshot = {fileId:'file-one', libraryId:'node-one', name:'Notes.txt', mime:'text/plain', byteCount:bytes.length};
let cases = 0;

async function run(mode = 'ok', overrides = {}) {
    cases++;
    let receive, cookie = '', resolutions = 0;
    const frames = [], calls = [];
    const attachment = mode === 'optional' ? {fileId:'file-one',libraryId:null,name:null,mime:null,byteCount:null} : snapshot;
    const asset = mode === 'regional' ? 'https://sdmntfixture.oaiusercontent.com/original?sig=synthetic' :
        mode === 'local' ? origin+'/backend-api/estuary/content?token=synthetic' :
        'https://files.oaiusercontent.com/original?signature=synthetic';
    const json = value => new Response(JSON.stringify(value), {headers:{'Content-Type':'application/json'}});
    const fetch = async (raw, options) => {
        const url = String(raw); calls.push(url);
        if (url === '/api/auth/session') return json({accessToken:'synthetic',user:{id:'synthetic'},account:{id:account}});
        if (url === asset) {
            const local = mode === 'local';
            assert.equal(options.credentials,local?'same-origin':'omit');
            assert.equal(options.redirect,'error');
            if (!local) assert.deepEqual(Object.keys(options.headers),[]);
            else assert.equal(options.headers['Chatgpt-Account-Id'],account);
            return new Response(mode === 'empty' ? new Uint8Array() : bytes, {headers:{'Content-Type':'text/plain',
                ...(mode === 'unknown-length' ? {} : {'Content-Length':mode === 'empty'?'0':String(bytes.length+(mode === 'truncated'?1:0))})}});
        }
        assert.equal(options.headers['Chatgpt-Account-Id'],account);
        if (url === '/backend-api/conversation/'+id || url === '/backend-api/share/'+id) {
            const file = {id:'file-one',library_file_id:'node-one',name:'Notes.txt',mime_type:'text/plain',size:bytes.length};
            if (mode === 'alias') {delete file.id;file.file_id='file-one';}
            if (mode === 'optional') for (const key of Object.keys(file)) if(key!=='id') delete file[key];
            if (mode === 'name-changed') file.name='Changed.txt';
            if (mode === 'mime-changed') file.mime_type='application/pdf';
            if (mode === 'size-changed') file.size++;
            if (mode === 'library-changed') file.library_file_id='node-other';
            if (mode === 'conflicting') file.file_id='file-other';
            if (mode === 'bad-library') file.library_file_id=42;
            const metadata = {attachments:[file]};
            if (mode === 'metadata-object') metadata.attachments=file;
            if (mode === 'hidden') metadata.is_visually_hidden_from_conversation=true;
            if (mode === 'agent-null') metadata.codex_sub_agent_activity=null;
            return json({conversation_id:id,current_node:'reply',mapping:{
                root:{parent:null},
                input:{parent:'root',message:{id:'source',author:{role:mode==='tool'?'tool':mode.startsWith('assistant')||mode==='agent-null'?'assistant':'user'},
                    ...(mode==='assistant-analysis'?{channel:'analysis'}:mode==='assistant-empty'?{channel:''}:{}),
                    metadata}},
                reply:{parent:'input',message:{author:{role:'assistant'},content:'Done'}},
                alternate:{parent:'root',message:{id:'foreign',author:{role:'user'},metadata:{attachments:[{...file,id:'file-other'}]}}},
            }});
        }
        const shared = overrides.shared === true;
        const parsed = new URL(url,origin);
        assert.equal(parsed.pathname,shared?`/backend-api/share/${id}/file/${attachment.fileId}`:`/backend-api/files/download/${attachment.fileId}`);
        if (!shared) {
            assert.equal(parsed.searchParams.get('conversation_id'),id);
            assert.equal(parsed.searchParams.get('check_context_scopes_for_conversation_id'),id);
            assert.equal(parsed.searchParams.get('download_intent'),'true');
            assert.equal(parsed.searchParams.get('include_library_file_state'),'true');
        }
        resolutions++;
        if (mode==='warming' && resolutions<3 || mode==='preparing') return json({status:'retry'});
        if (mode==='not-found') return json({status:'error',error_code:'file_not_found'});
        if (mode==='expired') return json({status:'error'});
        if (mode==='resolution-scope-change') cookie='_account=foreign';
        return json({download_url:mode==='foreign-host'?'https://example.invalid/file':asset});
    };
    const context = vm.createContext({location:{origin},document:{get cookie(){return cookie;}},fetch,crypto:webcrypto,
        TextEncoder,URL,Headers,URLSearchParams,AbortController,AbortSignal,clearTimeout,
        setTimeout:(fn,delay)=>setTimeout(fn,delay).unref(),
        window:{addEventListener:(_,handler)=>{receive=handler;},removeEventListener(){}}});
    const port = {postMessage(frame) {
        frames.push(frame);
        if(typeof frame!=='string') queueMicrotask(()=>{
            if(mode==='stream-scope-change')cookie='_account=foreign';
            port.onmessage({data:mode==='cancel'?'X':'A'});
        });
    },close(){}};
    new vm.Script(`(${script})`).runInContext(context)({kind:'messageAttachment',nonce:'fixture',scope,id,head:'reply',node:'input',
        message:'source',attachment:{...attachment},shared:false,maximum:1_000_000,...overrides});
    await receive({data:'fixture',ports:[port]});
    return {frames,calls,asset};
}

const keepAlive = setTimeout(()=>{throw Error('Attachment fixture timed out');},25000);
(async()=>{
    for(const mode of ['ok','regional','local','alias','optional','assistant-final','empty','unknown-length','warming']) {
        const {frames}=await run(mode);
        assert.equal(frames.at(-1),'D',mode);
        const actual=Buffer.concat(frames.filter(frame=>typeof frame!=='string').map(frame=>Buffer.from(frame)));
        assert.deepEqual(actual,Buffer.from(mode==='empty'?[]:bytes));
        assert.ok(!frames.some(frame=>typeof frame==='string' && /signature=|sig=|token=/.test(frame)));
    }
    assert.equal((await run('ok',{shared:true})).frames.at(-1),'D');
    for(const [mode,error,override] of [
        ['ok','E409',{head:'alternate'}],['ok','E409',{message:'wrong'}],['ok','E409',{scope:'0'.repeat(64)}],
        ['ok','E409',{attachment:{...snapshot,fileId:'file-other'}}],['ok','E409',{attachment:{...snapshot,libraryId:'node-other'}}],
        ['name-changed','E409'],['mime-changed','E409'],['size-changed','E409'],['library-changed','E409'],
        ['conflicting','E409'],['bad-library','E409'],['metadata-object','E409'],['hidden','E409'],['tool','E409'],['assistant-analysis','E409'],['assistant-empty','E409'],['agent-null','E409'],
        ['foreign-host','E-2'],['expired','E410'],['not-found','E404'],['preparing','E425'],['resolution-scope-change','E409'],
        ['truncated','E-2'],['ok','E-2',{maximum:10}],['stream-scope-change','E409'],['cancel','E0'],
    ]) {
        const {frames,calls,asset}=await run(mode,override);
        assert.equal(frames.at(-1),error,mode);
        if(error==='E409' && mode!=='stream-scope-change')assert.ok(!calls.includes(asset));
        assert.ok(!calls.includes('https://example.invalid/file'));
    }
    console.log(`Passed ${cases} posted-attachment cases with exact source metadata, original bytes and credential/scope isolation.`);
})().then(()=>clearTimeout(keepAlive),error=>{clearTimeout(keepAlive);console.error(error);process.exitCode=1;});
