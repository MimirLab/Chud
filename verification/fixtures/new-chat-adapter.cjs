const assert = require('node:assert/strict');
const {readFileSync} = require('node:fs');
const {createHash, webcrypto} = require('node:crypto');
const vm = require('node:vm');
const script = readFileSync('app/src/main/assets/conversation-source.js', 'utf8');
const account = '00000000-0000-0000-0000-000000000001';
const project = 'g-p-' + '1'.repeat(32);
const scope = createHash('sha256').update(JSON.stringify(['synthetic-user', account])).digest('hex');
async function run(kind, mode = 'ok', extra = {}) {
    const frames = [], calls = [];
    let receive, cookie = '';
    const port = {onmessage:null, postMessage(frame) {
        frames.push(frame);
        if (frame.startsWith('R')) queueMicrotask(() => {
            if (mode === 'changed') cookie = '_account=other';
            port.onmessage({data:mode === 'cancel' ? 'X' : 'P'});
        });
    }, close(){}};
    const context = vm.createContext({
        location:{origin:'https://chatgpt.com'}, document:{get cookie(){return cookie;}},
        crypto:webcrypto, TextEncoder, URL, Headers, URLSearchParams, AbortController, AbortSignal, clearTimeout,
        setTimeout:(fn,ms)=>setTimeout(fn,ms).unref(),
        window:{addEventListener:(_,fn)=>{receive=fn;},removeEventListener(){}},
        fetch:async (raw,options)=>{
            if(raw==='/api/auth/session') return Response.json({accessToken:'PRIVATE_SYNTHETIC_BEARER',user:{id:'synthetic-user'},account:{id:account}});
            if(raw==='/backend-api/accounts/check/v4-2023-04-27') return Response.json({accounts:{}});
            const url=new URL(raw,'https://chatgpt.com'); calls.push({url,options});
            assert.equal(options.credentials,'same-origin'); assert.equal(options.redirect,'error');
            assert.equal(options.headers['Chatgpt-Account-Id'],account);
            if(kind==='createProject') {
                assert.equal(options.method,'POST'); assert.equal(url.pathname,'/backend-api/projects');
                if(mode==='lost') throw new Error('Synthetic lost response');
                if(mode==='refused') return new Response('',{status:422});
                if(mode==='server-error') return new Response('',{status:500});
                if(mode==='malformed') return Response.json({resource:{gizmo:{id:'not-a-project'}}});
                return Response.json({resource:{gizmo:{id:project,display:{name:'Synthetic project'}}}});
            }
            if(kind==='plugins') {
                assert.equal(options.headers['OAI-Product-Sku'],'PROMPT_TEXT_AREA');
                return Response.json({plugins:[{id:'remote-1',name:'raw-name',enabled:true,status:'ENABLED',release:{display_name:'Synthetic plugin',interface:{short_description:'Synthetic description'},requires_local_executor:false}}],pagination:{next_page_token:mode==='cursor'?'next':null}});
            }
            if(mode==='locked') return new Response('',{status:423});
            return Response.json({gizmo:{id:mode==='mismatch'?'g-p-'+'2'.repeat(32):project,display:{name:'Synthetic project'},memory_scope:'global',share_recipient:'private',sharing:{subjects:[]},gizmo_snorlax_type:mode==='potion'?'potion':null}});
        },
    });
    new vm.Script(`(${script})`).runInContext(context)({kind,nonce:'fixture',scope,id:project,operation:account,name:'Synthetic project',workMode:true,...extra});
    await receive({data:'fixture',ports:[port]});
    assert.ok(!frames.join('').includes('PRIVATE_SYNTHETIC_BEARER'));
    const chunks=frames.filter(x=>x.startsWith('C')).map(x=>x.slice(1)).join('');
    return {frames,calls,payload:chunks?JSON.parse(chunks).payload:null};
}
(async()=>{
    let count=0;
    for(const workMode of [true,false]) {
        const result=await run('createProject','ok',{workMode});count++;
        assert.equal(result.payload.project.id,project); assert.equal(result.payload.refused,false);
        assert.deepEqual(JSON.parse(result.calls[0].options.body),{emoji:null,instructions:'',memory_scope:workMode?'global':'unset',name:'Synthetic project',theme:null});
    }
    for(const mode of ['cancel','changed']) { const result=await run('createProject',mode);count++;assert.equal(result.calls.length,0); }
    for(const mode of ['lost','server-error','malformed','refused']) {
        const result=await run('createProject',mode);count++;assert.equal(result.calls.length,1);
        assert.equal(result.payload.project,undefined);assert.equal(result.payload.refused,mode==='refused');
    }
    const invalid=await run('createProject','ok',{name:'x'.repeat(51)});count++;assert.equal(invalid.calls.length,0);assert.deepEqual(invalid.frames,['E-1']);
    const plugins=await run('plugins','cursor');count++;assert.equal(plugins.payload.items[0].id,'remote-1');assert.equal(plugins.payload.cursor,'next');
    const ordinary=await run('projectDetails');count++;assert.equal(ordinary.payload.ordinaryType,true);assert.equal(ordinary.payload.chatCompatible,true);assert.equal(ordinary.payload.memoryReported,true);
    const potion=await run('projectDetails','potion');count++;assert.equal(potion.payload.ordinaryType,false);assert.equal(potion.payload.chatCompatible,true);
    assert.deepEqual((await run('projectDetails','locked')).frames,['E423']);count++;
    assert.deepEqual((await run('projectDetails','mismatch')).frames,['E-2']);count++;
    console.log(`New-chat adapter: ${count} cases passed`);
})().catch(error=>{console.error(error);process.exitCode=1;});
