const assert=require('node:assert/strict');
const {readFileSync}=require('node:fs');
const vm=require('node:vm');
const {webcrypto,createHash}=require('node:crypto');
const adapter=readFileSync('app/src/main/assets/conversation-source.js','utf8');
const id='00000000-0000-4000-8000-000000000088',account='00000000-0000-4000-8000-000000000089';
const operation='00000000-0000-4000-8000-000000000090';
const hash=s=>createHash('sha256').update(s).digest('hex');
const scope=hash(JSON.stringify(['synthetic',account]));
const original=':::writing{id="doc"}\nOriginal document\n:::',preview='Saved preview';
const sourceDigest=hash('chud-writing-source-v1\n'+hash(original)+'\n'+hash('doc')+':3:'+hash('doc')+':'+hash(preview)+'\n');
const current='Current document',historical='Earlier document 🛠';

async function run(mode='ok',alter=()=>{}) {
 const target={id,head:'reply',node:'reply',message:'message',key:'doc',index:3,recordId:'doc',recordPresent:true,
  library:'library-doc',sourceDigest,title:'Synthetic document',variant:'document'};
 const intent={scope,generation:1,operation,target:{...target},base:{digest:hash(current),version:{file:'file-before',number:2}},
  submittedDigest:hash(historical),restoreVersion:{file:'file-old',number:1}};
 const request={nonce:'fixture',kind:'restoreWriting',scope,operation,...target,intent};alter(request);
 let listener,cookie='',wire='',packet,code,permission=0,writes=0,graphs=0,historyReads=0,currentReads=0,bytes=0,sent,backendVersion=2;
 let close;const closed=new Promise(resolve=>{close=resolve});
 const port={close,onmessage:null,postMessage(frame){
  if(frame.startsWith('R')){permission++;assert.deepEqual(JSON.parse(frame.slice(1)),{scope,operation});
   if(mode==='scope-after-permission')cookie='_account=other';
   queueMicrotask(()=>port.onmessage({data:mode==='deny-permission'?'X':'P'}));
  }else if(frame.startsWith('C'))wire+=frame.slice(1);
  else if(frame==='D')packet=JSON.parse(wire).payload;
  else{assert.match(frame,/^E-?\d+$/);code=Number(frame.slice(1));}
 }};
 const json=value=>new Response(JSON.stringify(value),{headers:{'Content-Type':'application/json'}});
 const fetch=async(url,options)=>{
  url=String(url);assert.equal(options.redirect,'error');assert.equal(options.referrerPolicy,'no-referrer');
  if(url==='/api/auth/session')return json({user:{id:'synthetic'},account:{id:account},accessToken:'synthetic'});
  if(url.startsWith('https://files.oaiusercontent.com/synthetic/')){
   assert.equal(options.credentials,'omit');assert.deepEqual(Object.keys(options.headers),[]);bytes++;
   const old=url.endsWith('/file-old');
   if(old&&mode==='race-at-dispatch'&&permission)backendVersion=3;
   if(mode==='scope-during-bytes')cookie='_account=other';
   return new Response(old?(mode==='historical-changed'&&permission?'Changed historical bytes':historical):current);
  }
  assert.equal(options.credentials,'same-origin');assert.equal(options.headers['Chatgpt-Account-Id'],account);
  if(url==='/backend-api/conversation/'+id){
   graphs++;if(mode==='graph-denied')return new Response(null,{status:403});
   const record={id:'doc',index:3,content:preview,library_file_id:mode==='binding'?'other-library':'library-doc'};
   if(mode==='page')record.page_id='synthetic-page';
   const message={id:'message',author:{role:mode==='user'?'user':'assistant'},status:mode==='streaming'?'in_progress':'finished_successfully',
    channel:mode==='hidden'?'analysis':'final',content:{content_type:'text',parts:[mode==='source-changed'&&permission?'Different source':original]},metadata:{writing_blocks:{doc:record}}};
   return json({conversation_id:id,current_node:'reply',mapping:{reply:{parent:null,message}}});
  }
  if(url==='/backend-api/files/library/files/library-doc/versions?limit=1'){
   currentReads++;return json({items:[{file_id:mode==='current-changed'&&permission?'file-newer':'file-before',
    version_number:mode==='current-changed'&&permission?3:2,is_current:true}]});
  }
  if(url.startsWith('/backend-api/files/library/files/library-doc/versions?limit=20')){
   historyReads++;
   const cursor=new URL(url,'https://chatgpt.com').searchParams.get('cursor');assert.ok(cursor===null||cursor==='older');
   const old={file_id:'file-old',version_number:1,is_current:false};
   const removed=mode==='removed-during-read'&&historyReads>2||mode==='removed-after-permission'&&permission;
   return json({items:removed?[]:[old],cursor:null});
  }
  if(url.startsWith('/backend-api/files/download/')){
   const route=new URL(url,'https://chatgpt.com');assert.equal(route.searchParams.get('check_context_scopes_for_conversation_id'),id);
   assert.equal(route.searchParams.get('download_intent'),'false');
   return json({download_url:'https://files.oaiusercontent.com/synthetic/'+route.pathname.split('/').pop()});
  }
  if(url==='/backend-api/files/library/files/library-doc/versions/1/restore'){
   writes++;assert.equal(options.method,'POST');sent=JSON.parse(options.body);assert.deepEqual(sent,{expected_current_version:2});
   if(mode==='lost-response')throw Error('Synthetic response loss');
   if(mode==='race-at-dispatch')assert.equal(backendVersion,3);
   if(mode==='backend-conflict'||sent.expected_current_version!==backendVersion)return new Response(null,{status:409});
   if(mode==='backend-denied')return new Response(null,{status:403});
   if(mode==='server-failed')return new Response(null,{status:503});
   if(mode==='scope-after-write')cookie='_account=other';
   if(mode==='no-json')return new Response('not JSON');
   return json(mode==='missing-number'?{}:{current_version_number:mode==='string-number'?'3':mode==='fractional-number'?3.5:mode==='negative-number'?-1:3,file_id:'ignored-file'});
  }
  throw Error('Unexpected synthetic restore route');
 };
 vm.runInNewContext('('+adapter+')('+JSON.stringify(request)+')',{location:{origin:'https://chatgpt.com'},document:{get cookie(){return cookie}},fetch,
  window:{addEventListener(_,fn){listener=fn},removeEventListener(){}},crypto:webcrypto,TextEncoder,TextDecoder,URL,URLSearchParams,
  Headers,Response,AbortController,AbortSignal,setTimeout,clearTimeout,queueMicrotask,Uint8Array});
 listener({data:'fixture',ports:[port]});
 await Promise.race([closed,new Promise((_,reject)=>{const timer=setTimeout(()=>reject(Error('Restore fixture timed out')),3000);timer.unref()})]);
 return{packet,code,permission,writes,graphs,historyReads,currentReads,bytes,sent};
}
(async()=>{
 let count=0;
 for(const mode of ['ok','no-json','missing-number','string-number','fractional-number','negative-number','scope-after-write']){
  const r=await run(mode);count++;assert.ok(r.packet,mode+JSON.stringify(r));assert.equal(r.packet.acknowledged,true);assert.equal(r.packet.receipt,null);
  assert.equal(r.packet.restoredNumber,['ok','scope-after-write'].includes(mode)?3:null);
  assert.equal(r.writes,1);assert.equal(r.permission,1);assert.equal(r.graphs,2);assert.equal(r.historyReads,3);assert.equal(r.currentReads,2);assert.equal(r.bytes,1);
 }
 for(const mode of ['binding','page','user','hidden','streaming','graph-denied']){
  const r=await run(mode);count++;assert.equal(r.writes,0,mode);assert.equal(r.permission,0,mode);assert.equal(typeof r.code,'number',mode);
 }
 for(const mode of ['source-changed','current-changed','removed-after-permission','historical-changed','scope-after-permission','deny-permission','scope-during-bytes','removed-during-read']){
  const r=await run(mode);count++;assert.equal(r.writes,0,mode);assert.equal(r.permission,1,mode);
  assert.ok(r.code!==undefined||r.packet?.refused===true,mode);
  if(mode==='removed-during-read')assert.equal(r.bytes,1);
 }
 for(const mode of ['backend-conflict','race-at-dispatch','backend-denied','lost-response','server-failed']){
  const r=await run(mode);count++;assert.equal(r.writes,1);assert.equal(r.packet.acknowledged,false);assert.equal(r.packet.dispatched,true);
  assert.equal(r.packet.refused,['backend-conflict','race-at-dispatch','backend-denied'].includes(mode));
 }
 for(const alter of [r=>r.kind='saveWriting',r=>delete r.intent.restoreVersion,r=>r.intent.restoreVersion={file:'file-before',number:2},
  r=>r.intent.restoreVersion.file='unlisted-file',r=>r.intent.restoreVersion.number=7,r=>r.intent.restoreVersion.number=1.5,
  r=>r.intent.base.version.number=3,r=>r.intent.base.version.file='another-file',r=>r.content='Must not become inline_content',r=>r.cursor='x'.repeat(4097),r=>r.shared=true,r=>r.post='synthetic',
  r=>r.intent.target.message='other-message',r=>r.library=r.intent.target.library=null]){
  const r=await run('ok',alter);count++;assert.equal(r.writes,0);assert.equal(r.permission,0);assert.equal(typeof r.code,'number');
 }
 const mismatch=await run('ok',r=>r.intent.submittedDigest=hash('Changed expected body'));count++;assert.equal(mismatch.writes,0);assert.equal(mismatch.permission,1);assert.equal(mismatch.packet.refused,true);
 const paged=await run('ok',r=>r.cursor='older');count++;assert.equal(paged.packet.acknowledged,true);assert.equal(paged.writes,1);
 console.log('Writing Restore adapter: '+count+' cases passed');
})().catch(error=>{console.error(error);process.exitCode=1});
