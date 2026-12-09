const assert = require('node:assert/strict');
const {readFileSync} = require('node:fs');
const {createHash, webcrypto} = require('node:crypto');
const vm = require('node:vm');
const script = readFileSync('app/src/main/assets/conversation-source.js', 'utf8');
const account = '00000000-0000-0000-0000-000000000001';
const project = 'g-p-' + '1'.repeat(32);
const scope = createHash('sha256').update(JSON.stringify(['synthetic-user', account])).digest('hex');
async function run(kind, cursor = null, mode = 'ok') {
    const frames = [], calls = [];
    let receive, cookie = '';
    const context = vm.createContext({
        location: {origin:'https://chatgpt.com'}, document:{get cookie(){return cookie;}},
        crypto:webcrypto, TextEncoder, URL, Headers, URLSearchParams, AbortController, clearTimeout,
        setTimeout:(fn, ms)=>setTimeout(fn, ms).unref(),
        window:{addEventListener:(_, fn)=>{receive=fn;},removeEventListener(){}},
        fetch:async (raw, options)=>{
            if (raw === '/api/auth/session') return Response.json({accessToken:'synthetic',user:{id:'synthetic-user'},account:{id:account}});
            const url = new URL(raw, 'https://chatgpt.com'); calls.push(url);
            assert.equal(options.credentials, 'same-origin');
            assert.equal(options.redirect, 'error');
            assert.equal(options.headers['Chatgpt-Account-Id'], account);
            assert.equal(url.searchParams.get('owned_only'), 'false');
            assert.equal(url.searchParams.get('cursor'), cursor);
            if (mode === 'changed') cookie='_account=another';
            const payload = kind === 'projects' ? {
                items:[{gizmo:{gizmo:{id:project,display:{name:'Synthetic shared folder'}}}}], cursor:'opaque-next',
            } : {items:[{id:account,title:'Synthetic project chat',gizmo_id:project,is_archived:false}],cursor:'opaque-chat-next'};
            return Response.json(payload);
        },
    });
    const targetScope = mode === 'wrong-scope' ? '0'.repeat(64) : scope;
    new vm.Script(`(${script})`).runInContext(context)({kind,nonce:'fixture',scope:targetScope,id:project,cursor});
    await receive({data:'fixture',ports:[{postMessage:x=>frames.push(x),close(){}}]});
    return {frames,calls};
}
(async()=>{
    let count=0;
    for(const kind of ['projects','projectThreads']) {
        const first=await run(kind); count++;
        assert.equal(first.frames.at(-1),'D');
        const packet=JSON.parse(first.frames.filter(x=>x.startsWith('C')).map(x=>x.slice(1)).join(''));
        assert.equal(packet.scope,scope);
        assert.equal(packet.payload.items[0][kind==='projects'?'id':'project'],project);
        assert.equal(packet.payload.items[0].title,kind==='projects'?'Synthetic shared folder':'Synthetic project chat');
        assert.equal(first.calls[0].pathname,kind==='projects'?'/backend-api/gizmos/snorlax/sidebar':`/backend-api/gizmos/${project}/conversations`);
        if(kind==='projects')assert.equal(first.calls[0].searchParams.get('conversations_per_gizmo'),'0');
        assert.equal((await run(kind,'opaque-next')).frames.at(-1),'D'); count++;
        const wrong=await run(kind,null,'wrong-scope');count++;
        assert.deepEqual(wrong.frames,['E409']);assert.equal(wrong.calls.length,0);
        assert.deepEqual((await run(kind,null,'changed')).frames,['E409']); count++;
    }
    console.log(`Project adapter: ${count} cases passed`);
})().catch(error=>{console.error(error);process.exitCode=1;});
