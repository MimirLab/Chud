const assert = require('node:assert/strict');
const {readFileSync} = require('node:fs');
const {createHash, webcrypto} = require('node:crypto');
const vm = require('node:vm');
const script = readFileSync('app/src/main/assets/conversation-source.js', 'utf8');
const account = '00000000-0000-4000-8000-000000000001';
const thread = '00000000-0000-4000-8000-000000000061';
const scope = createHash('sha256').update(JSON.stringify(['fixture-user', account])).digest('hex');
const profile = {id:account+'~fixture-dot', active_root_thread_id:thread, display_name:'Fixture Dot'};
const record = {id:profile.id, messaging_room_id:'fixture-room', is_paused:false};
const room = {id:record.messaging_room_id, creator_account_user_id:'fixture-owner'};
const paths = ['/backend-api/tbo/primary', '/backend-api/tbo/by-thread/'+thread,
    '/backend-api/messaging/rooms/fixture-room', '/backend-api/messaging/rooms/fixture-room/messages?limit=32'];
async function observe(mode='normal') {
    const frames=[], calls=[]; let receive, cookie='', port;
    const context=vm.createContext({location:{origin:'https://chatgpt.com'}, document:{get cookie(){return cookie;}},
        crypto:webcrypto, TextEncoder, URL, Headers, URLSearchParams, AbortController, clearTimeout,
        setTimeout:(fn, ms)=>setTimeout(fn,ms).unref(),
        window:{addEventListener:(_,fn)=>{receive=fn;},removeEventListener(){}},
        fetch:async(path,options)=>{
            assert.ok(options.method===undefined || options.method==='GET');
            assert.equal(options.credentials,'same-origin'); assert.equal(options.redirect,'error');
            if(path==='/api/auth/session')return Response.json({accessToken:'fixture',user:{id:'fixture-user'},account:{id:account}});
            assert.equal(options.headers['Chatgpt-Account-Id'],account);
            assert.ok(options.signal); calls.push(path);
            if(mode==='cancel' && path===paths[1]) {port.onmessage({data:'X'}); options.signal.throwIfAborted();}
            if(mode==='changed' && path===paths[1])cookie='_account=another';
            if(['401','403','404','503'].includes(mode))return new Response('',{status:Number(mode)});
            if(path===paths[0])return Response.json({profile:{...profile,...(mode==='path-thread'?{active_root_thread_id:'../other'}:{}),...(mode==='bad-dot'?{id:'../dot'}:{}),...(mode==='other-workspace'?{id:thread+'~fixture-dot'}:{})}});
            if(path===paths[1])return Response.json({...record,...(mode==='other-dot'?{id:'other~dot'}:{}),...(mode==='path-room'?{messaging_room_id:'../other'}:{}),...(mode==='bad-pause'?{is_paused:'false'}:{})});
            if(path===paths[2])return Response.json({...room,...(mode==='other-room'?{id:'other'}:{}),...(mode==='no-owner'?{creator_account_user_id:''}:{})});
            assert.equal(path,paths[3]);
            return Response.json({items:mode==='large-page'?Array(33).fill({}):[{id:'message',created_at:'2026-12-07T12:00:00Z',account_user_id:'fixture-owner',content:{text:'Fixture',attachments:[{id:'original',future:{exact:true}}]}}]});
        }});
    new vm.Script(`(${script})`).runInContext(context)({kind:'dot',nonce:'fixture',scope:mode==='wrong-scope'?'b'.repeat(64):mode==='missing-scope'?undefined:scope});
    port={postMessage:value=>frames.push(value),close(){}};
    await receive({data:'fixture',ports:[port]});
    return {frames,calls,payload:frames.at(-1)==='D'?JSON.parse(frames.filter(x=>x.startsWith('C')).map(x=>x.slice(1)).join('')).payload:null};
}
(async()=>{
    let count=0;
    const result=await observe(); count++;
    assert.deepEqual(result.calls,paths);
    assert.equal(result.payload.profile.id,profile.id); assert.equal(result.payload.record.messaging_room_id,room.id);
    assert.equal(result.payload.page.items[0].content.attachments[0].future.exact,true);
    for(const mode of ['bad-dot','path-thread','other-dot','path-room','bad-pause','other-room','no-owner','large-page']) {
        const r=await observe(mode);count++; assert.deepEqual(r.frames,['E-2'],mode);
        assert.ok(r.calls.length <= (['bad-dot','path-thread'].includes(mode)?1:['other-dot','path-room','bad-pause'].includes(mode)?2:['other-room','no-owner'].includes(mode)?3:4));
    }
    for(const mode of ['401','403','404','503']) {const r=await observe(mode);count++;assert.deepEqual(r.frames,['E'+mode]);assert.equal(r.calls.length,1);}
    for(const mode of ['changed','wrong-scope','missing-scope']) {const r=await observe(mode);count++;assert.deepEqual(r.frames,[mode==='missing-scope'?'E-1':'E409']);assert.equal(r.calls.length,mode==='changed'?2:0);}
    const cancelled=await observe('cancel');count++;assert.deepEqual(cancelled.frames,['E20']);assert.equal(cancelled.calls.length,2);
    const other=await observe('other-workspace');count++;assert.deepEqual(other.frames,['E412']);assert.equal(other.calls.length,1);
    console.log(`Dot adapter: ${count} cases passed`);
})().catch(error=>{console.error(error);process.exitCode=1;});
