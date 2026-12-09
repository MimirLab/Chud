const assert = require('node:assert/strict');
const {readFileSync} = require('node:fs');
const {createHash, webcrypto} = require('node:crypto');
const vm = require('node:vm');
const script = readFileSync('app/src/main/assets/conversation-source.js', 'utf8');
const account='00000000-0000-0000-0000-000000000001', project='g-p-'+'1'.repeat(32);
const scope=createHash('sha256').update(JSON.stringify(['synthetic-user',account])).digest('hex');
const reply={id:'reply-source',author:{role:'assistant'},content:{content_type:'text',parts:['Synthetic reply 🦀']},channel:'final',status:'finished_successfully',end_turn:true,metadata:{can_save:true}};
const snapshot={...Object.fromEntries(['author','content','channel','recipient','status','end_turn'].map(k=>[k,reply[k]??null])),metadata:{can_save:true,is_message_fragment:null,is_merged_message:null}};
const target={conversation:account,head:'reply',node:'reply',message:reply.id,project,snapshot:JSON.stringify(snapshot),canSave:true};
const record={id:'source-1',conversation_id:account,message_id:reply.id,title:'Synthetic source'};
async function run(mode='ok',remove=false,kind='changeProjectSource') {
    let listener,cookie='',reads=0,writes=0,permission=0;
    const frames=[],calls=[];
    let rows=remove||mode==='already-added'?[record]:[];
    const port={onmessage:null,postMessage(frame){frames.push(frame);if(frame.startsWith('R'))queueMicrotask(()=>{permission++;if(mode==='account-after-permit')cookie='_account=other';port.onmessage({data:mode==='cancel'?'X':'P'});});},close(){}};
    const context=vm.createContext({location:{origin:'https://chatgpt.com'},document:{get cookie(){return cookie;}},crypto:webcrypto,TextEncoder,URL, Headers, URLSearchParams,AbortController,AbortSignal,clearTimeout,
        setTimeout:(fn,ms)=>setTimeout(fn,ms).unref(),window:{addEventListener:(_,fn)=>listener=fn,removeEventListener(){}},
        fetch:async (raw,options)=>{
            if(raw==='/api/auth/session')return Response.json({accessToken:'PRIVATE_BEARER',user:{id:'synthetic-user'},account:{id:account}});
            if(raw==='/backend-api/accounts/check/v4-2023-04-27')return Response.json({accounts:{}});
            const url=new URL(raw,'https://chatgpt.com');calls.push(url.pathname);
            assert.equal(options.credentials,'same-origin');assert.equal(options.redirect,'error');assert.equal(options.headers['Chatgpt-Account-Id'],account);
            if(url.pathname===`/backend-api/conversation/${account}`){
                reads++;
                const message=structuredClone(reply);
                if(mode==='changed'||mode==='changed-after-permit'&&reads>1)message.content.parts=['Changed reply'];
                if(mode==='hidden')message.metadata.is_visually_hidden_from_conversation=true;
                if(mode==='not-saveable')message.metadata.can_save=false;
                if(mode==='fragment')message.metadata.is_message_fragment=true;
                return Response.json({conversation_id:account,gizmo_id:mode==='wrong-project'?'g-p-'+'2'.repeat(32):project,mapping:{root:{parent:null},reply:{parent:mode==='broken-ancestry'?'missing':'root',message}}});
            }
            if(url.pathname===`/backend-api/gizmos/${project}`)return Response.json({gizmo:{id:project,current_user_permission:{can_write:mode!=='read-only'},gizmo_snorlax_type:mode==='potion'?'potion':null}});
            if(!options.method){
                assert.equal(url.searchParams.get('limit'),'100');
                return Response.json({items:mode==='limit'?Array.from({length:100},(_,i)=>({...record,id:`other-${i}`,message_id:`other-${i}`})):mode==='already-removed'?[]:rows,cursor:mode==='cursor-cycle'?'again':null});
            }
            writes++;
            if(remove){assert.equal(options.method,'DELETE');assert.equal(url.pathname,`/backend-api/projects/${project}/saves/${record.id}`);rows=[];return new Response(null,{status:204});}
            assert.equal(options.method,'POST');assert.deepEqual(JSON.parse(options.body),{conversation_id:account,message_id:reply.id});
            if(mode==='lost')throw new Error('Synthetic lost response');
            if(mode==='refused')return new Response(null,{status:429});
            if(mode==='server-error')return new Response(null,{status:503});
            rows=[record];return Response.json(mode==='receipt-mismatch'?{...record,message_id:'another-reply'}:record);
        }});
    new vm.Script(`(${script})`).runInContext(context)({kind,nonce:'fixture',scope,operation:account,target,remove:remove?record:null,id:project});
    await listener({data:'fixture',ports:[port]});
    assert.ok(!frames.join('').includes('PRIVATE_BEARER'));
    const chunks=frames.filter(f=>f.startsWith('C')).map(f=>f.slice(1)).join('');
    return {frames,writes,permission,rows,payload:chunks?JSON.parse(chunks).payload:null};
}
(async()=>{
    let cases=0;
    const added=await run();cases++;assert.equal(added.writes,1);assert.equal(added.payload.receipt.id,record.id);assert.equal(added.payload.dispatched,true);
    const removed=await run('ok',true);cases++;assert.equal(removed.writes,1);assert.equal(removed.rows.length,0);
    for(const [mode,remove] of [['already-added',false],['already-removed',true]]){const r=await run(mode,remove);cases++;assert.equal(r.writes,0);assert.equal(r.payload.dispatched,false);assert.equal(r.payload.refused,false);}
    for(const mode of ['changed','hidden','not-saveable','fragment','wrong-project','broken-ancestry','read-only','potion']){
        const r=await run(mode);cases++;assert.equal(r.writes,0,mode);assert.equal(r.permission,0,mode);assert.ok(r.frames.at(-1).startsWith('E'),mode);
    }
    for(const mode of ['changed-after-permit','account-after-permit','cursor-cycle','limit']){
        const r=await run(mode);cases++;assert.equal(r.writes,0,mode);assert.equal(r.permission,1,mode);assert.equal(r.payload.refused,true,mode);assert.equal(r.payload.dispatched,false,mode);
    }
    for(const mode of ['lost','server-error','receipt-mismatch','refused']){
        const r=await run(mode);cases++;assert.equal(r.writes,1,mode);assert.equal(r.payload.refused,mode==='refused',mode);assert.equal(r.payload.dispatched,true,mode);
    }
    const cancel=await run('cancel');cases++;assert.equal(cancel.writes,0);
    const page=await run('ok',true,'projectSources');cases++;assert.deepEqual(page.payload.items,[record]);
    console.log(`Project-source adapter: ${cases} cases passed`);
})().catch(e=>{console.error(e);process.exitCode=1;});
