const assert=require('node:assert/strict');
const {readFileSync}=require('node:fs');
const {createHash,webcrypto}=require('node:crypto');
const vm=require('node:vm');
const script=readFileSync('app/src/main/assets/conversation-source.js','utf8');
const account='00000000-0000-0000-0000-000000000001',conversation='00000000-0000-0000-0000-000000000002',share='00000000-0000-0000-0000-000000000003';
const scope=createHash('sha256').update(JSON.stringify(['fixture-user',account])).digest('hex');
const part={id:'part-provider',author:{role:'assistant'},channel:'final',content:{content_type:'text',parts:['First reply part']},status:'finished_successfully'};
const reply={id:'final-provider',author:{role:'assistant'},content:{content_type:'text',parts:['Synthetic final 🛠']},status:'finished_successfully',end_turn:true};
const body=m=>JSON.stringify(Object.fromEntries(['author','content','channel','recipient'].map(k=>[k,m[k]??null])));
const source={conversation,head:'final-node',node:'final-node',message:reply.id,project:null,canSave:false,
 snapshot:JSON.stringify({...Object.fromEntries(['author','content','channel','recipient','status','end_turn'].map(k=>[k,reply[k]??null])),metadata:{can_save:null,is_message_fragment:null,is_merged_message:null}})};
async function run(mode='ok',kind='REPLY',workspace=false,operation='createReplyShare'){
 let listener,cookie='',reads=0,writes=0,permission=0;
 const frames=[],calls=[];
 const intent={scope,generation:1,operation:account,kind,audience:workspace?'WORKSPACE':'PUBLIC',target:{source:{reply:source,prefix:'a'.repeat(64),count:3},messages:[{node:'part-node',message:part.id,snapshot:body(part)},{node:'final-node',message:reply.id,snapshot:body(reply)}]}};
 intent.creation='00000000-0000-0000-0000-000000000004';intent.receipt={id:kind==='REPLY'?'post-fixture':share,kind};
 if(mode==='wrong-conversation')intent.target.source.reply={...source,conversation:share};
 if(mode==='empty-slice')intent.target.messages=[];
 if(mode==='duplicate-slice')intent.target.messages.unshift({...intent.target.messages[0]});
 if(mode==='foreign-message')intent.target.messages[0].message='other-provider';
 const port={onmessage:null,postMessage(frame){frames.push(frame);if(frame.startsWith('R'))queueMicrotask(()=>{permission++;if(mode==='account-after-permit')cookie='_account=other';port.onmessage({data:mode==='cancel'?'X':'P'});});},close(){}};
 const context=vm.createContext({location:{origin:'https://chatgpt.com'},document:{get cookie(){return cookie;}},crypto:webcrypto,TextEncoder,URL,Headers,URLSearchParams,AbortController,AbortSignal,clearTimeout,
 setTimeout:(fn,ms)=>setTimeout(fn,ms).unref(),window:{addEventListener:(_,fn)=>listener=fn,removeEventListener(){}},
 fetch:async(raw,options)=>{
  calls.push(String(raw));
  if(raw==='/api/auth/session')return Response.json({accessToken:'DO_NOT_PROJECT_BEARER',user:{id:'fixture-user'},account:{id:account}});
  assert.equal(options.credentials,'same-origin');assert.equal(options.redirect,'error');assert.equal(options.headers['Chatgpt-Account-Id'],account);
  if(raw==='/backend-api/accounts/check/v4-2023-04-27')return Response.json({accounts:{[account]:{account:{structure:mode==='unknown-audience'?'unknown':mode==='policy-after-permit'&&permission?'workspace':workspace?'workspace':'personal'}}}});
  if(String(raw).startsWith('/backend-api/conversation/')){
   reads++;const final=structuredClone(reply),first=structuredClone(part);
   if(mode==='changed'||mode==='changed-after-permit'&&permission)final.content.parts=['Changed final'];
   if(mode==='earlier-part-changed')first.content.parts=['Changed earlier part'];
   if(mode==='hidden')final.metadata={is_visually_hidden_from_conversation:true};
   if(mode==='active')final.status='in_progress';
   const graph={conversation_id:conversation,current_node:'final-node',mapping:{root:{parent:null},question:{parent:'root',message:{id:'question-source',author:{role:'user'},content:'Question'}},
    hidden:{parent:'question',message:{id:'hidden-source',author:{role:'assistant'},channel:'analysis',content:'Hidden reasoning'}},
    'part-node':{parent:'hidden',message:first},'final-node':{parent:'part-node',message:final}}};
   if(mode==='broken')graph.mapping['part-node'].parent='missing';
   return Response.json(graph);
  }
  if(String(raw).startsWith('/backend-api/share/post/resolve/')){
   const id=mode==='wrong-post'?'different-post':'post-fixture';
   const messages=[structuredClone(part),structuredClone(reply)];
   if(mode==='duplicate-post')messages.push(messages[0]);
   if(mode==='private-post')messages[1].channel='analysis';
   return Response.json({post:{id,text:'Shared response',creator:{name:'DO_NOT_PROJECT_CREATOR'},permissions:{share_setting:mode==='unknown-setting'?'unknown':workspace?'workspace':'public'},
     attachments:[{kind:mode==='unsupported-post'?'widget':'message_slice',messages}]}});
  }
  if(String(raw).startsWith('/backend-api/share/posts/mine?')||String(raw).startsWith('/backend-api/shared_conversations?')){
   return Response.json({items:mode==='no-owned'||mode==='cursor-cycle'||mode==='removed-after-permit'&&permission?[]:[{id:intent.receipt.id}],...(mode==='cursor-cycle'?{cursor:'cycle'}:{})});
  }
  if(operation==='deleteReplyShare'){
   writes++;assert.equal(options.method,'DELETE');assert.equal(options.body,undefined);
   assert.equal(raw,kind==='REPLY'?'/backend-api/share/post/post-fixture':'/backend-api/share/'+share);
   if(mode==='lost')throw Error('Synthetic lost deletion');
   return new Response(null,{status:mode==='refused'?403:mode==='server-error'?503:204});
  }
  writes++;assert.equal(options.method,'POST');const data=JSON.parse(options.body);
  if(kind==='REPLY'){
   assert.equal(raw,'/backend-api/share/post');assert.deepEqual(data,{attachments_to_create:[{conversation_id:conversation,kind:'message_slice',message_ids:[part.id,reply.id]}]});
  }else{
   assert.equal(raw,'/backend-api/share/v2/create');assert.deepEqual(data,{conversation_id:conversation,current_node_id:reply.id,is_anonymous:true});assert.ok(!('messages'in data));
  }
  if(mode==='lost')throw Error('Synthetic lost result');
  if(mode==='refused')return new Response(null,{status:403});
  if(mode==='server-error')return new Response(null,{status:503});
  if(mode==='malformed')return Response.json({});
  return Response.json(kind==='REPLY'?{post:{id:mode==='bad-id'?'../bad':'post-fixture',permalink:'https://foreign.invalid/not-a-qualified-url'}}:{share_id:mode==='bad-id'?'post-fixture':share,share_url:'https://foreign.invalid/not-a-qualified-url'});
 }});
 new vm.Script(`(${script})`).runInContext(context)({kind:operation,nonce:'fixture',scope,shareKind:kind,operation:mode==='bad-operation'?'invalid':account,intent,id:'post-fixture'});
 await listener({data:'fixture',ports:[port]});
 assert.ok(!frames.join('').includes('DO_NOT_PROJECT_BEARER'));assert.ok(!frames.join('').includes('DO_NOT_PROJECT_CREATOR'));
 const wire=frames.filter(f=>f.startsWith('C')).map(f=>f.slice(1)).join('');
 return {frames,calls,reads,writes,permission,payload:wire?JSON.parse(wire).payload:null};
}
(async()=>{
 let cases=0;
 for(const kind of ['REPLY','CONVERSATION'])for(const workspace of [false,true]){
  const r=await run('ok',kind,workspace);cases++;assert.equal(r.writes,1);assert.equal(r.permission,1);assert.equal(r.payload.dispatched,true);
  assert.deepEqual(r.payload.receipt,{id:kind==='REPLY'?'post-fixture':share,kind});assert.ok(!('url'in r.payload.receipt));
 }
 for(const mode of ['wrong-conversation','empty-slice','duplicate-slice','foreign-message','changed','earlier-part-changed','hidden','active','broken','unknown-audience','bad-operation']){
  const r=await run(mode);cases++;assert.equal(r.writes,0,mode);assert.equal(r.permission,0,mode);assert.ok(r.frames.at(-1).startsWith('E'),mode);
 }
 for(const mode of ['changed-after-permit','account-after-permit','policy-after-permit']){
  const r=await run(mode);cases++;assert.equal(r.writes,0,mode);assert.equal(r.permission,1,mode);assert.equal(r.payload.dispatched,false);assert.equal(r.payload.refused,true);
 }
 for(const mode of ['lost','server-error','malformed','bad-id','refused']){
  const r=await run(mode);cases++;assert.equal(r.writes,1,mode);assert.equal(r.payload.dispatched,true);assert.equal(r.payload.refused,mode==='refused');assert.equal(r.payload.receipt,undefined);
 }
 const cancel=await run('cancel');cases++;assert.equal(cancel.writes,0);
 for(const workspace of [false,true]){
  const r=await run('ok','REPLY',workspace,'sharedPost');cases++;assert.equal(r.writes,0);assert.equal(r.payload.shared_post,'post-fixture');
  assert.equal(r.payload.post_audience,workspace?'workspace':'public');assert.equal(r.payload.current_node,reply.id);assert.equal(Object.values(r.payload.mapping).length,3);
 }
 for(const mode of ['wrong-post','duplicate-post','unknown-setting','unsupported-post']){
  const r=await run(mode,'REPLY',false,'sharedPost');cases++;assert.equal(r.writes,0);assert.ok(r.frames.at(-1).startsWith('E'),mode);
 }
 for(const kind of ['REPLY','CONVERSATION']){
  const r=await run('ok',kind,false,'deleteReplyShare');cases++;assert.equal(r.writes,1);assert.equal(r.payload.dispatched,true);assert.equal(r.payload.refused,false);
  for(const mode of ['no-owned','removed-after-permit','cancel','account-after-permit']){
   const bad=await run(mode,kind,false,'deleteReplyShare');cases++;assert.equal(bad.writes,0,mode);
   if(mode==='removed-after-permit'){assert.equal(bad.payload.dispatched,false);assert.equal(bad.payload.refused,false);}
  }
  for(const mode of ['lost','server-error','refused']){
   const bad=await run(mode,kind,false,'deleteReplyShare');cases++;assert.equal(bad.writes,1);assert.equal(bad.payload.refused,mode==='refused');
  }
 }
 const cyclic=await run('cursor-cycle','REPLY',false,'deleteReplyShare');cases++;assert.equal(cyclic.writes,0);assert.equal(cyclic.permission,0);
 for(const kind of ['REPLY','CONVERSATION']){const r=await run('ok',kind,false,'ownedShareIds');cases++;assert.equal(r.writes,0);assert.deepEqual(r.payload.ids,[kind==='REPLY'?'post-fixture':share]);}
 console.log(`Reply-share adapter: ${cases} cases passed`);
})().catch(e=>{console.error(e);process.exitCode=1});
