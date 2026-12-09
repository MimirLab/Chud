const assert = require('node:assert/strict');
const {readFileSync} = require('node:fs');
const vm = require('node:vm');
const {webcrypto,createHash} = require('node:crypto');
const adapter=readFileSync('app/src/main/assets/conversation-source.js','utf8');
const id='00000000-0000-4000-8000-000000000089',account='00000000-0000-4000-8000-000000000090';
const hash=s=>createHash('sha256').update(s).digest('hex');
const scope=hash(JSON.stringify(['synthetic',account]));
const command='canmore.create_textdoc',document='canvas-a',body='# Current Canvas\n\nHand-edited text, outside the original call. 🛠';
const sourceDigest='a7ea942c6a672a147a8cf8d3f3f514cc335a690028203d5362b9b57c28d48119';
async function run(mode='ok',override={}) {
 const request={nonce:'fixture',kind:'canvasDocument',scope,id,head:'answer',node:'receipt',message:'receipt-msg',callNode:'call',callMessage:'call-msg',document,sourceDigest,...override};
 const calls=[];let graphs=0,reads=0,sessions=0,wire='',packet,code,listener,closed,aggregateChunks=0,aggregateCancelled=false;
 const finished=new Promise(resolve=>{closed=resolve;});
 const port={onmessage:null,close:closed,postMessage(frame){if(frame.startsWith('C'))wire+=frame.slice(1);else if(frame==='D')packet=JSON.parse(wire);else{assert.match(frame,/^E-?\d+$/);code=Number(frame.slice(1));}}};
 const cookies={cookie:''};
 const json=x=>new Response(JSON.stringify(x),{headers:{'Content-Type':'application/json'}});
 const fetch=async(url,options={})=>{
  options.signal?.throwIfAborted();assert.equal(options.redirect,'error');assert.equal(options.referrerPolicy,'no-referrer');assert.equal(options.credentials,'same-origin');assert.ok(!options.method||options.method==='GET');
  calls.push(String(url));
  if(String(url)==='/api/auth/session'){sessions++;return json({user:{id:mode==='account-change'&&sessions>1?'different-user':'synthetic'},account:{id:account},accessToken:'fixture-only-bearer-canvas'});}
  assert.equal(options.headers.Authorization,'Bearer fixture-only-bearer-canvas');assert.equal(options.headers['Chatgpt-Account-Id'],account);
  if(String(url)==='/backend-api/conversation/'+id){
   graphs++;
   const canvas={textdoc_id:document,title:'Workshop 🛠',textdoc_type:'document',version:2,extension:{ignored:'not-native'}};
   const call={id:'call-msg',author:{role:'assistant'},recipient:command,channel:'analysis',content:{content_type:'code',text:'{"content":"Original call content is obsolete"}'}};
   const receipt={id:'receipt-msg',author:{role:'tool',name:command},metadata:{canvas},content:{content_type:'text',parts:['Created']}};
   const graph={root:{parent:null,message:null},prompt:{parent:'root',message:{id:'prompt',author:{role:'user'}}},call:{parent:'prompt',message:call},receipt:{parent:'call',message:receipt},answer:{parent:'receipt',message:{id:'answer',author:{role:'assistant'},content:{content_type:'text',parts:['Ready']}}}};
   if(mode==='wrong-returned-conversation')return json({conversation_id:'00000000-0000-4000-8000-000000000091',mapping:graph});
   if(mode==='cycle')graph.root.parent='answer';
   if(mode==='missing-parent')graph.prompt.parent='missing';
   if(mode==='not-selected')graph.answer.parent='prompt';
   if(mode==='wrong-parent')graph.receipt.parent='prompt';
   if(mode==='wrong-message')receipt.id='other-message';
   if(mode==='wrong-call')call.id='other-call';
   if(mode==='wrong-command')call.recipient='canmore.update_textdoc';
   if(mode==='user-call')call.author.role='user';
   if(mode==='assistant-receipt')receipt.author.role='assistant';
   if(mode==='failed')canvas.is_failure=true;
   if(mode==='malformed-failure')canvas.is_failure=0;
   if(mode==='malformed-version')canvas.version='2';
   if(mode==='malformed-title')canvas.title={not:'a string'};
   if(mode==='hidden-reasoning')receipt.metadata.summary_type='raw_cot';
   if(mode==='optimistic')call.metadata={codex_optimistic_steering_assistant:true};
   if(mode==='failed-call')call.status='finished_error';
   if(mode==='source-changed'&&graphs>1)canvas.version=3;
   if(mode==='account-cookie'&&graphs>1)cookies.cookie='_account=changed';
   return json({conversation_id:id,mapping:graph});
  }
  assert.equal(String(url),'/backend-api/conversation/'+id+'/textdocs');reads++;
  const row={id:document,title:'Current title',type:'document',content:body,comments:[{content:'Unused comment',opaque:'unused-contact'}],extra:{secret:'discard-this-extension'}};
  let rows=[{id:'other-canvas',title:row.title,content:'Wrong document'},row];
  if(mode==='http-denied')return new Response('',{status:403});
  if(mode==='missing')rows=rows.slice(0,1);
  if(mode==='duplicate')rows.push({...row});
  if(mode==='malformed-content')row.content={value:'not text'};
  if(mode==='malformed-type')row.type={invalid:true};
  if(mode==='empty')row.content='';
  if(mode==='large-body')row.content='x'.repeat(16*1024*1024+1);
  if(mode==='large-unicode-body')row.content='🛠'.repeat(4*1024*1024+1);
  if(mode==='aggregate-bound')return new Response(new ReadableStream({
   pull(controller){aggregateChunks++;controller.enqueue(new Uint8Array(1024*1024).fill(32));if(aggregateChunks===34)controller.close();},
   cancel(){aggregateCancelled=true;}
  },{highWaterMark:0}),{headers:{'Content-Type':'application/json'}});
  if(mode==='wrong-root')rows={textdocs:rows};
  if(mode==='truncated')return new Response('[{"id":',{headers:{'Content-Type':'application/json'}});
  if(mode==='wrong-mime')return new Response('[]',{headers:{'Content-Type':'text/plain'}});
  if(mode==='invalid-utf8')return new Response(Uint8Array.from([91,0xff,93]),{headers:{'Content-Type':'application/json'}});
  if(mode==='abort')port.onmessage({data:'X'});
  return json(rows);
 };
 const start=vm.runInNewContext('('+adapter+')',{fetch,crypto:webcrypto,TextEncoder,TextDecoder,Headers,Response,URL,URLSearchParams,AbortController,AbortSignal,
  location:{origin:'https://chatgpt.com'},document:cookies,
  window:{addEventListener:(name,f)=>{listener=f;},removeEventListener:()=>{}},
  setTimeout:(f,ms)=>ms===10000?0:setTimeout(f,ms),clearTimeout});
 assert.equal(start(request),true);listener({data:'fixture',ports:[port]});
 let timer;await Promise.race([finished,new Promise((_,reject)=>{timer=setTimeout(()=>reject(Error('Canvas adapter did not close')),5000);})]);clearTimeout(timer);
 assert.ok(!wire.includes('fixture-only-bearer-canvas'));assert.ok(!wire.includes('discard-this-extension'));assert.ok(!wire.includes('Unused comment'));assert.ok(!wire.includes('Original call content'));
 return {packet,code,calls,graphs,reads,sessions,aggregateChunks,aggregateCancelled};
}
(async()=>{
 let count=0;const good=await run();count++;assert.equal(good.packet.scope,scope);assert.equal(good.packet.payload.content,body);assert.equal(good.packet.payload.title,'Current title');assert.equal(good.packet.payload.digest,hash(body));assert.equal(good.graphs,2);assert.equal(good.reads,1);assert.equal(good.sessions,2);
 const unchanged=await run('ok',{known:hash(body)});count++;assert.equal(unchanged.packet.payload.unchanged,true);assert.ok(!Object.hasOwn(unchanged.packet.payload,'content'));assert.equal(unchanged.packet.payload.title,'Current title');
 const empty=await run('empty');count++;assert.equal(empty.packet.payload.content,'');assert.equal(empty.packet.payload.digest,hash(''));
 for(const mode of ['wrong-returned-conversation','cycle','missing-parent','not-selected','wrong-parent','wrong-message','wrong-call','wrong-command','user-call','assistant-receipt','failed','malformed-failure','malformed-version','malformed-title','hidden-reasoning','optimistic','failed-call']){
  const r=await run(mode);count++;assert.equal(r.code,409,mode);assert.equal(r.reads,0,mode);assert.equal(r.packet,undefined);
 }
 for(const [mode,code] of [['source-changed',409],['account-change',409],['account-cookie',409],['missing',404],['duplicate',409],['malformed-content',-2],['malformed-type',-2],['http-denied',403],['wrong-root',-2],['wrong-mime',-1],['large-body',413],['large-unicode-body',413],['truncated',0],['invalid-utf8',0],['abort',20]]){
  const r=await run(mode);count++;assert.equal(r.code,code,mode);assert.equal(r.packet,undefined,mode);
 }
 const aggregate=await run('aggregate-bound');count++;assert.equal(aggregate.code,413);assert.equal(aggregate.packet,undefined);assert.equal(aggregate.graphs,1);assert.equal(aggregate.aggregateChunks,33);assert.equal(aggregate.aggregateCancelled,true);
 for(const override of [{shared:true},{post:'public-post'},{id:'https://example.invalid'},{document:'https://example.invalid/canvas'},{sourceDigest:'0'.repeat(64)},{known:''},{callNode:'foreign'},{head:'missing'}]){
  const r=await run('ok',override);count++;assert.equal(r.packet,undefined);assert.equal(r.reads,0);
 }
 assert.equal(hash('chud-canvas-source-v1\n'+[command,document,'Workshop 🛠','document','2'].map(hash).join('\n')),sourceDigest);count++;
 console.log('Canvas adapter fixtures passed ('+count+' cases).');
})().catch(error=>{console.error(error);process.exitCode=1;});
