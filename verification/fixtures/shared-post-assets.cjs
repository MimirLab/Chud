const assert=require('node:assert/strict');
const {readFileSync}=require('node:fs');
const {webcrypto,createHash}=require('node:crypto');
const vm=require('node:vm');
const script=readFileSync('app/src/main/assets/conversation-source.js','utf8');
const account='00000000-0000-0000-0000-000000000001',post='post-assets-fixture';
const scope=createHash('sha256').update(JSON.stringify(['fixture-user',account])).digest('hex');
const href='sandbox:/mnt/data/fixture.bin',text=`[File](${href})`,path='/mnt/data/fixture.bin';
const bytes=Uint8Array.of(137,80,78,71,13,10,26,10),asset='https://files.oaiusercontent.com/synthetic/post-asset';
async function run(kind,mode='ok'){
 let listener,port;const frames=[],calls=[];
 const message={id:'reply-provider',author:{role:'assistant'},content:{content_type:'multimodal_text',parts:[text,{content_type:'image_asset_pointer',asset_pointer:'sediment://file_fixture'}]},
  channel:mode==='hidden'?'analysis':'final',metadata:{attachments:[{id:'file_fixture',name:'M.bin',mime_type:'application/octet-stream',size:8}],...(mode==='no-receipt'?{}:{code_interpreter_file_links:{[path]:'file_fixture'}})}};
 const context=vm.createContext({location:{origin:'https://chatgpt.com'},document:{cookie:''},crypto:webcrypto,TextEncoder,URL,Headers,URLSearchParams,AbortController,AbortSignal,clearTimeout,
 setTimeout:(fn,ms)=>setTimeout(fn,ms).unref(),window:{addEventListener:(_,fn)=>listener=fn,removeEventListener(){}},
 fetch:async(raw,options)=>{
  const address=String(raw);calls.push(address);
  if(address==='/api/auth/session')return Response.json({accessToken:'PRIVATE_BEARER',user:{id:'fixture-user'},account:{id:account}});
  if(address===asset){assert.equal(options.credentials,'omit');assert.ok(!options.headers.Authorization);assert.equal(options.redirect,'error');return new Response(bytes,{headers:{'Content-Type':kind==='embeddedImage'?'image/png':'application/octet-stream','Content-Length':'8'}});}
  assert.equal(options.headers['Chatgpt-Account-Id'],account);
  if(address===`/backend-api/share/post/resolve/${post}`)return Response.json({post:{id:post,permissions:{share_setting:'public'},attachments:[{kind:'message_slice',messages:[message]}]}});
  const url=new URL(address,'https://chatgpt.com');assert.equal(url.pathname,'/backend-api/files/download/file_fixture');assert.equal(url.searchParams.get('post_id'),post);
  assert.equal(url.searchParams.has('conversation_id'),false);return Response.json({download_url:asset});
 }});
 port={onmessage:null,postMessage(frame){frames.push(frame);if(typeof frame!=='string')queueMicrotask(()=>port.onmessage({data:'A'}));},close(){}};
 const request={kind,nonce:'fixture',scope,id:post,post:mode==='wrong-post'?'other-post':post,shared:mode!=='wrong-namespace',head:mode==='wrong-head'?'other-head':message.id,node:message.id,message:message.id,
  pointer:'sediment://file_fixture',maximum:1024,href,path,sourceDigest:createHash('sha256').update(text).digest('hex'),
  attachment:{fileId:'file_fixture',libraryId:null,name:'M.bin',mime:'application/octet-stream',byteCount:8}};
 new vm.Script(`(${script})`).runInContext(context)(request);await listener({data:'fixture',ports:[port]});
 assert.ok(!frames.filter(f=>typeof f==='string').join('').includes('PRIVATE_BEARER'));
 return {frames,calls};
}
(async()=>{
 let count=0;
 for(const kind of ['embeddedImage','messageAttachment','generatedFile']){
  const r=await run(kind);count++;assert.equal(r.frames.at(-1),'D');assert.equal(r.calls.filter(s=>s===asset).length,1);
  assert.deepEqual(new Uint8Array(r.frames.find(f=>typeof f!=='string')),bytes);
  for(const mode of ['wrong-post','wrong-namespace','wrong-head','hidden']){const bad=await run(kind,mode);count++;assert.ok(bad.frames.at(-1).startsWith('E'),`${kind} ${mode}`);assert.equal(bad.calls.includes(asset),false);}
 }
 const missing=await run('generatedFile','no-receipt');count++;assert.equal(missing.frames.at(-1),'E415');assert.equal(missing.calls.some(s=>s.includes('/files/download/')||s.includes('/file_from_message/')),false);
 console.log(`Shared-post asset adapter: ${count} cases passed`);
})().catch(e=>{console.error(e);process.exitCode=1});
