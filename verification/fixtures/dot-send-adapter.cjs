const assert=require('node:assert/strict');
const vm=require('node:vm');
const {readFileSync}=require('node:fs');
const {webcrypto,createHash}=require('node:crypto');
const source=readFileSync('app/src/main/assets/conversation-source.js','utf8');
const account='00000000-0000-4000-8000-a00000001021',user='synthetic-user';
const scope=createHash('sha256').update(JSON.stringify([user,account])).digest('hex');
const operation='00000000-0000-4000-8000-000000000064',text='Synthetic Dot message';
const target={dot:account+'~fixture',room:'room-fixture',owner:user};
const root='00000000-0000-4000-8000-000000000061',nextRoot='00000000-0000-4000-8000-000000000062';

async function run(mode='ok',kind='sendDotMessage',overrides={}) {
    let receive,port,cookie='',primaryReads=0,historyReads=0,posts=0,prepared=0,permitted=false,scans=0,resources=0;
    const frames=[],calls=[];
    const row={id:'message-fixture',request_id:operation,account_user_id:user,created_at:'2026-12-07T12:00:00Z',content:{text}};
    const json=v=>new Response(JSON.stringify(v),{headers:{'Content-Type':'application/json'}});
    const fetch=async url=>{
        const address=String(url);calls.push(address);
        if(address==='/api/auth/session')return json({user:{id:user},account:{id:account},accessToken:'synthetic'});
        if(address==='/backend-api/tbo/primary'){
            primaryReads++;return json({profile:{id:mode==='wrong-account'?'foreign~fixture':target.dot,
                active_root_thread_id:mode==='root-advance'&&primaryReads>1?nextRoot:root}});
        }
        if(address.startsWith('/backend-api/tbo/by-thread/'))return json({id:target.dot,is_paused:mode==='paused',
            messaging_room_id:mode==='room-change'&&permitted?'room-other':target.room});
        if(address==='/backend-api/messaging/rooms/'+target.room||address==='/backend-api/messaging/rooms/room-other')return json({id:address.endsWith('room-other')?'room-other':target.room,
            type:mode==='wrong-type'?'GROUP':'DM',app_source:'chatgpt:messaging',aeon_id:target.dot,creator_account_user_id:mode==='wrong-owner'?'foreign':user});
        if(address.startsWith('/backend-api/messaging/rooms/'+target.room+'/messages?')) {
            historyReads++;const query=new URL(address,'https://chatgpt.com').searchParams;assert.equal(query.get('limit'),'32');
            if(mode==='around')assert.equal(query.get('around'),'message-fixture');
            if(mode==='duplicate')return json({items:[row,{...row,id:'message-duplicate'}]});
            if(mode==='oversized')return json({items:Array.from({length:33},(_,i)=>({...row,id:'row-'+i}))});
            if(mode==='missing')return json({items:[]});
            if(mode==='history'&&historyReads<3||mode==='bounded-missing'||mode==='cycle')return json({items:[{id:'earlier-'+historyReads,request_id:'different'}],prev_cursor:mode==='cycle'?'same-cursor':'earlier-'+historyReads});
            return json({items:[row]});
        }
        throw Error('Unexpected fixture read '+address);
    };
    const token={id:'fixture-scope'};const chain=new Map([[token.id,{token}]]);
    class FetchError extends Error{constructor(status,errorKind='http'){super('Synthetic request failure');this.status=status;this.errorKind=errorKind;}}
    const identity={f:'account',k:'user',e:'structure',h:'account-user'};
    const providerScope={get:key=>({account,user,structure:{status:'loaded',structure:'personal'},'account-user':user})[key]};
    const runtime=id=>({
        OWtl:{a:token},kCjN:{a:()=>providerScope},SPnB:identity,GDNt:{a:FetchError},
        T5JX:{a:async flow=>{assert.equal(flow,'calpico_send_message');prepared++;return {'synthetic-integrity':'prepared'};}},
        Kwur:{e:()=>mode==='native-runtime',Request:{safePost:async(path,options)=>{
            assert.equal(path,'/messaging/rooms/{room_id}/messages');assert.equal(permitted,true);assert.equal(options.retry,false);
            options.assertRequestCurrent();assert.deepEqual(JSON.parse(JSON.stringify(options.expectedIdentity)),{accountId:account,userId:user});
            assert.equal(options.parameters.path.room_id,target.room);assert.equal(options.additionalHeaders['synthetic-integrity'],'prepared');
            assert.deepEqual(JSON.parse(JSON.stringify(options.requestBody.content)),{text});
            assert.equal(options.requestBody.request_id,operation);assert.equal(options.requestBody.idempotency_token,operation);
            assert.equal(Object.hasOwn(options.requestBody,'app_attest_challenge'),false);
            posts++;
            if(mode==='lost-ack')throw new Error('Lost synthetic acknowledgement');
            if(mode==='forbidden')throw new FetchError(403);
            if(mode==='network-403')throw new FetchError(403,'network');
            if(mode==='timeout')throw new FetchError(408);
            if(mode==='server-failure')throw new FetchError(500);
            if(mode==='late-account')cookie='_account=foreign';
            return mode==='missing-receipt'?{}:row;
        }}},
    })[id];
    runtime.e=async id=>assert.equal(id,405789);
    const context=vm.createContext({Map,location:{origin:'https://chatgpt.com'},document:{get cookie(){return cookie;},querySelectorAll:selector=>
        selector==='link[href]'?(['no-runtime','resource-runtime','startup-runtime'].includes(mode)?[]:[{getAttribute:()=>'/cdn/633146.abcdef.js'}]):mode==='delayed-runtime'&&++scans<3?[]:[{'__reactFiber$fixture':{memoizedProps:{value:chain}}}]},
        performance:{getEntriesByType:()=>mode==='no-runtime'||mode==='startup-runtime'&&++resources<3?[]:[{name:'https://foreign.example/cdn/633146.abcdef.js'},{name:'https://chatgpt.com/cdn/assets/startup-v2/optimized/assets/633146.abcdef.js'}]},
        fetch,crypto:webcrypto,AbortController,AbortSignal,TextEncoder,URL,Headers,URLSearchParams,Intl,clearTimeout,
        setTimeout:(fn,ms)=>{const timer=setTimeout(fn,ms);return ms<=500?timer:timer.unref();},window:{addEventListener:(_,fn)=>{receive=fn;},removeEventListener(){}}});
    const module=new vm.SyntheticModule(['__webpack_require__'],function(){this.setExport('__webpack_require__',runtime);},{context});
    await module.link(()=>{});await module.evaluate();
    const script=new vm.Script('('+source+')',{importModuleDynamically:async specifier=>{assert.equal(new URL(specifier).origin,'https://chatgpt.com');return module;}});
    port={postMessage:frame=>{
        frames.push(frame);
        if(typeof frame==='string'&&frame.startsWith('R'))queueMicrotask(()=>{
            permitted=mode!=='cancel';if(mode==='account-change')cookie='_account=foreign';
            port.onmessage({data:mode==='cancel'?'X':'P'});
        });
    },close(){}};
    script.runInContext(context)({kind,scope,nonce:'fixture',operation,text,target,...overrides});
    await receive({data:'fixture',ports:[port]});
    const wire=frames.filter(f=>typeof f==='string'&&f.startsWith('C')).map(f=>f.slice(1)).join('');
    return {frames,payload:wire?JSON.parse(wire).payload:null,posts,prepared,historyReads,calls};
}

(async()=>{
    let cases=0;
    for(const mode of ['ok','root-advance','delayed-runtime','resource-runtime','startup-runtime']) {
        const result=await run(mode);assert.equal(result.posts,1);assert.equal(result.prepared,1);assert.equal(result.payload.message,'message-fixture');cases++;
    }
    for(const [mode,error] of [['paused','E403'],['wrong-type','E403'],['wrong-owner','E412'],['wrong-account','E412'],['no-runtime','E415'],['native-runtime','E415'],['cancel','E0']]){
        const r=await run(mode);assert.equal(r.posts,0);assert.equal(r.frames.at(-1),error,mode);cases++;
    }
    for(const mode of ['lost-ack','network-403','timeout','server-failure','missing-receipt','late-account']){
        const r=await run(mode);assert.equal(r.posts,1);assert.equal(r.payload.refused,false);assert.ok(!r.payload.message);cases++;
    }
    const rejected=await run('forbidden');assert.equal(rejected.payload.refused,true);assert.equal(rejected.posts,1);cases++;
    for(const mode of ['room-change','account-change']){const r=await run(mode);assert.equal(r.posts,0);assert.equal(r.payload.refused,false);cases++;}
    for(const mode of ['ok','around','history']){
        const r=await run(mode,'dotDelivery',mode==='around'?{receipt:'message-fixture'}:{});
        assert.equal(r.posts,0);assert.equal(r.payload.message.request_id,operation);if(mode==='history')assert.equal(r.historyReads,3);cases++;
    }
    for(const mode of ['missing','bounded-missing','cycle']){
        const r=await run(mode,'dotDelivery');assert.equal(r.payload.message,null);assert.equal(r.posts,0);assert.ok(r.historyReads<=4);cases++;
    }
    for(const mode of ['duplicate','oversized']){const r=await run(mode,'dotDelivery');assert.equal(r.frames.at(-1),'E-2');assert.equal(r.posts,0);cases++;}
    console.log('Dot Send adapter: '+cases+' cases passed; browser preparation, permission, scope, root drift, one transmission and read-only delivery checks.');
})().catch(error=>{console.error(error);process.exitCode=1;});
