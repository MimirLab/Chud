const assert = require('node:assert/strict');
const {readFileSync} = require('node:fs');
const vm = require('node:vm');
const {webcrypto, createHash} = require('node:crypto');
const adapter = readFileSync('app/src/main/assets/conversation-source.js', 'utf8');
const id='00000000-0000-4000-8000-000000000088', account='00000000-0000-4000-8000-000000000089';
const operation='00000000-0000-4000-8000-000000000090';
const hash = value => createHash('sha256').update(value).digest('hex');
const scope=hash(JSON.stringify(['synthetic',account]));
const original=':::writing{id="doc"}\nOriginal document\n:::';
const old='Saved document', content='Edited document 🛠';
const emailHeaders={subject:'Workshop 🛠',recipient:'reader@example.test',cc:null,bcc:''};
const emailHash=value=>hash('chud-writing-email-headers-v1\n'+['subject','recipient','cc','bcc'].map(k=>value[k]==null?'-':hash(value[k])).join('\n'));
const sourceDigest=hash('chud-writing-source-v1\n'+hash(original)+'\n'+hash('doc')+':3:'+hash('doc')+':'+hash(old)+'\n');

async function run(mode='message', overrides={}) {
    const library=mode.startsWith('library');
    const email=mode.startsWith('email-');
    const raw=mode==='first-save'||email&&!['email-saved','email-observe','email-observe-contacts','email-observe-variant','email-observe-malformed'].includes(mode);
    const target={id,head:'reply',node:'reply',message:'message',key:'doc',index:3,recordId:raw?null:'doc',recordPresent:!raw,
        library:library?'library-doc':null,sourceDigest:raw?hash(original):sourceDigest,title:'Synthetic title',variant:email?'email':'document',...overrides};
    const intent={scope,generation:1,operation,target:{...target},base:{digest:hash(library?'Library document':raw?'Original document':old),
        version:library?{file:'file-before',number:2}:null},submittedDigest:hash(content)};
    if(email&&raw)intent.emailHeadersDigest=emailHash(emailHeaders);
    const request={nonce:'fixture',kind:mode==='observe'||mode.startsWith('email-observe')?'writingSaveObservation':'saveWriting',scope,operation,...target,intent,content,
        ...(email&&raw?{firstEmailHeaders:{...emailHeaders}}:{}),...(mode.startsWith('email-observe')?{checkEmailHeaders:true}:{})};
    if(mode==='email-missing')delete request.firstEmailHeaders;
    if(mode==='email-hash')request.firstEmailHeaders.subject='Wrong subject';
    if(mode==='email-extra')request.firstEmailHeaders.extension='Do not merge';
    if(mode==='email-unbound')delete request.intent.emailHeadersDigest;
    if (mode==='intent-mismatch') request.intent.target.node='other';
    if (mode==='bad-body') request.content+='changed';
    let listener, cookie='', wire='', packet, code, graphs=0, versions=0, writes=0, permission=0, sent;
    let closed;
    const close=new Promise(resolve=>{closed=resolve});
    const port={onmessage:null,close:closed,postMessage(frame) {
        if (frame.startsWith('R')) {
            permission++; assert.deepEqual(JSON.parse(frame.slice(1)),{scope,operation});
            if (mode==='scope-after-permission') cookie='_account=other';
            queueMicrotask(()=>port.onmessage({data:mode==='deny'?'X':'P'}));
        } else if(frame.startsWith('C')) wire+=frame.slice(1);
        else if(frame==='D') packet=JSON.parse(wire).payload;
        else {assert.match(frame,/^E-?\d+$/);code=Number(frame.slice(1));}
    }};
    const json = data => new Response(JSON.stringify(data),{headers:{'Content-Type':'application/json'}});
    const fetch=async(url,options)=>{
        url=String(url);
        assert.equal(options.redirect,'error'); assert.equal(options.credentials,'same-origin');
        if(url==='/api/auth/session') return json({user:{id:'synthetic'},account:{id:account},accessToken:'synthetic'});
        assert.equal(options.headers['Chatgpt-Account-Id'],account);
        if(url==='/backend-api/conversation/'+id) {
            graphs++;
            if(mode==='denied') return new Response(null,{status:403});
            const record={id:'doc',index:3,content:old,title:'Provider title',variant:email?'email':'document',
                metadata:{preserved:{value:'synthetic'},unknown_flag:true,...(email?emailHeaders:{})},...(library?{library_file_id:'library-doc'}:{})};
            if(mode==='email-observe-contacts')record.metadata.contacts={recipient:[{email:'contact@example.test',id:'opaque-unused'}]};
            if(mode==='email-observe-variant')record.variant='document';
            if(mode==='email-observe-malformed')record.metadata.subject={bad:true};
            if(mode==='page')record.page_id='synthetic-page';
            if(mode==='promoted'&&graphs>1)record.library_file_id='library-doc';
            if(mode==='changed'&&graphs>1)record.content='Another device edit';
            if(mode==='record-index')record.index=4;
            if(mode==='record-id')record.id='another';
            if(mode==='null-metadata')record.metadata=null;
            if(mode==='malformed')record.content=8;
            const metadata={...(raw&&!(mode==='email-promoted'&&graphs>1)?{}:{writing_blocks:{doc:record}})};
            if(mode==='hidden')metadata.is_visually_hidden_from_conversation=true;
            if(mode==='optimistic')metadata.codex_optimistic_steering_assistant=true;
            const message={id:'message',author:{role:mode==='user'?'user':'assistant'},channel:'final',
                status:mode==='streaming'?'in_progress':'finished_successfully',content:{content_type:'text',parts:[original]},metadata};
            return json({conversation_id:id,current_node:'reply',mapping:{root:{parent:null},reply:{parent:'root',message}}});
        }
        if(url==='/backend-api/files/library/files/library-doc/versions?limit=1') {
            versions++;
            return json({items:[{is_current:true,file_id:mode==='library-changed'&&versions>2?'file-new':'file-before',version_number:mode==='library-changed'&&versions>2?3:2}]});
        }
        if(url.startsWith('/backend-api/files/download/'))return json({download_url:'/backend-api/estuary/content?id=synthetic'});
        if(url==='https://chatgpt.com/backend-api/estuary/content?id=synthetic')return new Response('Library document');
        if(url==='/backend-api/conversation/message/writing-blocks'||url==='/backend-api/files/library/files/library-doc') {
            writes++; sent=JSON.parse(options.body);
            assert.equal(options.method,library?'PATCH':'POST');
            if(mode==='lost-response')throw new Error('Synthetic response lost');
            if(mode==='refused')return new Response(null,{status:403});
            if(mode==='server-failed')return new Response(null,{status:500});
            if(mode==='library-no-json')return new Response('not JSON');
            return library?json({file_id:'file-saved',current_version_number:3}):new Response(null,{status:204});
        }
        throw Error('Unexpected fixture route: '+url);
    };
    const context={location:{origin:'https://chatgpt.com'},document:{get cookie(){return cookie}},fetch,
        window:{addEventListener(_,fn){listener=fn},removeEventListener(){}},crypto:webcrypto,TextEncoder,TextDecoder,URL,URLSearchParams,
        Headers,Response,AbortController,AbortSignal,setTimeout,clearTimeout,queueMicrotask,Uint8Array};
    vm.runInNewContext('('+adapter+')('+JSON.stringify(request)+')',context);
    listener({data:'fixture',ports:[port]});
    await Promise.race([close,new Promise((_,reject)=>{const timer=setTimeout(()=>reject(Error('Fixture timed out')),2000);timer.unref()})]);
    return {packet,code,writes,permission,sent,graphs,versions};
}
(async()=>{
    let count=0;
    for(const mode of ['message','null-metadata','first-save']) {
        const r=await run(mode); assert.ok(r.packet, mode+JSON.stringify(r)); assert.equal(r.packet.acknowledged,true); assert.equal(r.writes,1); assert.equal(r.graphs,2);
        assert.equal(r.sent.conversation_id,id);assert.equal(r.sent.message_id,'message');assert.equal(r.sent.id,'doc');assert.equal(r.sent.index,'3');
        assert.equal(r.sent.writing_block.content,content);assert.equal(r.sent.writing_block.id,'doc');
        assert.equal(r.sent.writing_block.title,mode==='first-save'?'Synthetic title':'Provider title');
        if(mode==='null-metadata')assert.equal(r.sent.writing_block.metadata,null);
        else if(mode==='message')assert.deepEqual(r.sent.writing_block.metadata,{preserved:{value:'synthetic'},unknown_flag:true});
        count++;
    }
    for(const mode of ['library','library-no-json']) {
        const r=await run(mode);assert.ok(r.packet, mode+JSON.stringify(r));assert.equal(r.packet.acknowledged,true);assert.deepEqual(r.sent,{inline_content:content});
        assert.equal(r.writes,1);assert.equal(r.versions,4);
        assert.deepEqual(r.packet.receipt,mode==='library'?{file:'file-saved',number:3}:null);count++;
    }
    for(const mode of ['page','record-index','record-id','hidden','optimistic','user','streaming','malformed','denied','bad-body','intent-mismatch']) {
        const r=await run(mode);assert.equal(r.writes,0,mode);assert.equal(r.permission,0,mode);assert.ok(r.code,mode);count++;
    }
    for(const mode of ['changed','promoted','library-changed','scope-after-permission','deny']) {
        const r=await run(mode);assert.equal(r.writes,0,mode);assert.equal(r.permission,1,mode);count++;
    }
    for(const mode of ['lost-response','server-failed','refused']) {
        const r=await run(mode);assert.equal(r.writes,1);assert.equal(r.packet.acknowledged,false);assert.equal(r.packet.dispatched,true);
        assert.equal(r.packet.refused,mode==='refused');count++;
    }
    for(const overrides of [{shared:true},{post:'synthetic'},{sourceDigest:'b'.repeat(64)},{library:'other-library'},{head:'missing'},{key:'other'}, {index:4},{recordId:'other'}]) {
        const r=await run('message',overrides);assert.equal(r.writes,0);assert.equal(r.permission,0);count++;
    }
    const observed=await run('observe');assert.equal(observed.packet.digest,hash(old));assert.equal(observed.writes,0);assert.equal(observed.permission,0);count++;
    for(const mode of ['email-first','email-saved']){
        const r=await run(mode);assert.equal(r.writes,1);assert.equal(r.packet.acknowledged,true);
        assert.equal(r.sent.writing_block.variant,'email');
        assert.deepEqual(r.sent.writing_block.metadata,mode==='email-first'?emailHeaders:{preserved:{value:'synthetic'},unknown_flag:true,...emailHeaders});count++;
    }
    for(const mode of ['email-missing','email-hash','email-extra','email-unbound']){
        const r=await run(mode);assert.equal(r.writes,0);assert.equal(r.permission,0);assert.equal(r.code,-1);count++;
    }
    const promotedEmail=await run('email-promoted');assert.equal(promotedEmail.writes,0);assert.equal(promotedEmail.permission,1);count++;
    for(const mode of ['email-observe','email-observe-contacts','email-observe-variant']){
        const r=await run(mode,{recordPresent:false,recordId:null,sourceDigest:hash(original)});
        assert.equal(r.writes,0);assert.equal(r.permission,0);assert.equal(r.packet.digest,hash(old));
        const expected=mode==='email-observe-variant'?null:emailHash(mode==='email-observe-contacts'?{...emailHeaders,recipient:'contact@example.test',cc:'',bcc:''}:emailHeaders);
        assert.equal(r.packet.emailHeadersDigest,expected);count++;
    }
    const malformedEmail=await run('email-observe-malformed');assert.equal(malformedEmail.code,409);assert.equal(malformedEmail.writes,0);count++;
    assert.equal(emailHash({subject:'🛠 e\u0301',recipient:null,cc:'',bcc:null}),'532ed7837bd48a03645581fa39f02c500d9ad88e444ac642a528b29a07f96aab');count++;
    console.log('Writing Save adapter: '+count+' cases passed');
})().catch(error=>{console.error(error);process.exitCode=1});
