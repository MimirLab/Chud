const assert=require('node:assert/strict');
const {readFileSync}=require('node:fs');
const {createHash,webcrypto}=require('node:crypto');
const vm=require('node:vm');
const script=readFileSync('app/src/main/assets/conversation-source.js','utf8');
const account='00000000-0000-4000-8000-000000000001';
const scope=createHash('sha256').update(JSON.stringify(['fixture-user',account])).digest('hex');
const source={conversation:'00000000-0000-4000-8000-000000000062',head:'final',node:'agent',message:'agent-message',thread:'agent-thread',event:'event-1'};
async function observe(mode='normal',fields={}) {
 const frames=[],calls=[];let receive,port,cookie='';
 const current={...source,...fields};
 const context=vm.createContext({location:{origin:'https://chatgpt.com'},document:{get cookie(){return cookie;}},
 crypto:webcrypto,TextEncoder,URL, Headers, URLSearchParams,AbortController,clearTimeout,setTimeout:(fn,ms)=>setTimeout(fn,ms).unref(),
 window:{addEventListener:(_,fn)=>{receive=fn;},removeEventListener(){}},
 fetch:async(path,options)=>{
  assert.ok(options.method===undefined||options.method==='GET');assert.equal(options.credentials,'same-origin');assert.equal(options.redirect,'error');
  if(path==='/api/auth/session')return Response.json({accessToken:'fixture',user:{id:'fixture-user'},account:{id:account}});
  calls.push(path);assert.equal(options.headers['Chatgpt-Account-Id'],account);assert.ok(options.signal);
  const url=new URL(path,'https://chatgpt.com');assert.equal(url.pathname,'/backend-api/flora/subagent/thread/turns');
  assert.deepEqual([...url.searchParams],[['conversationId',source.conversation],['threadId',source.thread],['limit','1']]);
  if(mode==='cancel'){port.onmessage({data:'X'});options.signal.throwIfAborted();}
  if(mode==='changed')cookie='_account=another';
  if(['401','403','404','503'].includes(mode))return new Response('',{status:Number(mode)});
  return Response.json({data:[{id:'turn',items:[{id:'answer',type:'agentMessage',phase:'final_answer',text:'Synthetic agent output'}]}],...(mode==='foreign-source'?{source:{thread:'foreign'}}:{})});
 }});
 new vm.Script(`(${script})`).runInContext(context)({kind:'subagentTurns',nonce:'fixture',scope:mode==='wrong-scope'?'b'.repeat(64):mode==='missing-scope'?undefined:scope,source:current});
 port={postMessage:value=>frames.push(value),close(){}};
 await receive({data:'fixture',ports:[port]});
 return{frames,calls,payload:frames.at(-1)==='D'?JSON.parse(frames.filter(x=>x.startsWith('C')).map(x=>x.slice(1)).join('')).payload:null};
}
(async()=>{
 let count=0;
 for(const mode of ['normal','foreign-source']){const r=await observe(mode);count++;assert.deepEqual(r.payload.source,source);assert.equal(r.payload.result.data[0].items[0].text,'Synthetic agent output');assert.equal(r.calls.length,1);}
 for(const [key,value] of [['conversation','../parent'],['head','../head'],['node','../node'],['message','message/other'],['thread','other&conversationId=foreign'],['event','x'.repeat(193)]]){
  const r=await observe('normal',{[key]:value});count++;assert.deepEqual(r.frames,['E-1']);assert.equal(r.calls.length,0);
 }
 for(const mode of ['401','403','404','503']){const r=await observe(mode);count++;assert.deepEqual(r.frames,['E'+mode]);}
 for(const mode of ['changed','wrong-scope','missing-scope']){const r=await observe(mode);count++;assert.deepEqual(r.frames,[mode==='missing-scope'?'E-1':'E409']);assert.equal(r.calls.length,mode==='changed'?1:0);}
 const cancelled=await observe('cancel');count++;assert.deepEqual(cancelled.frames,['E20']);
 console.log(`Subagent adapter: ${count} cases passed`);
})().catch(error=>{console.error(error);process.exitCode=1;});
