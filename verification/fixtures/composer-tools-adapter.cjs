const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const {webcrypto,createHash} = require('node:crypto');
assert.equal(typeof vm.SyntheticModule,'function','Run with node --experimental-vm-modules');
const helper=fs.readFileSync('app/src/main/assets/composer-tools.js','utf8');
const resolve=vm.runInNewContext('('+helper+')');
const source=fs.readFileSync('app/src/main/assets/conversation-source.js','utf8')
    .replace('/*CHUD_COMPOSER_TOOLS*/','return ('+helper+')(input);');
const offered=(id,extra={})=>({system_hint:id,name:{picture_v2:'Create image',search:'Web search',note:'Create document'}[id]||id,
    description:'Synthetic tool',required_features:[],required_models:[],required_conversation_modes:[],allow_in_temporary_chat:true,...extra});
const input=(extra={})=>({hints:[offered('picture_v2'),offered('search'),offered('note')],model:{slug:'synthetic-model',enabled_tools:['browser']},project:null,
    workMode:false,temporary:false,capabilities:{'chatgpt.image-generation':true,'chatgpt.cme':true},...extra});

async function read(mode='ok',override={}) {
    const user='synthetic-user',account='00000000-0000-4000-8000-000000000091';
    const scopeId=createHash('sha256').update(JSON.stringify([user,account])).digest('hex');
    const target={model:'synthetic-model',project:null,workMode:false,temporary:false,...override};
    let receive,cookie='',reads=0;const calls=[],frames=[];
    const token={id:'fixture'},chain=new Map([['fixture',{token}]]);
    const scope={get(atom,options){
        if(atom==='account-id')return account;if(atom==='user-id')return user;
        if(atom==='account')return{status:'loaded',structure:'personal'};
        if(atom==='capability')return{isCapable:mode!=='capability-denied'};
    }};
    const runtime=id=>({'OWtl':{a:token},'kCjN':{a:()=>scope},'SPnB':{f:'account-id',k:'user-id',e:'account'},
        'Kwur':{e:()=>false,Request:{}},'StMt':{a:'capability'}})[id];
    runtime.e=async id=>assert.equal(id,405789);
    const json=value=>new Response(JSON.stringify(value),{headers:{'Content-Type':'application/json'}});
    const fetch=async(url,options)=>{
        url=String(url);calls.push(url);assert.equal(options.redirect,'error');assert.equal(options.credentials,'same-origin');
        if(url==='/api/auth/session')return json({user:{id:user},account:{id:account},accessToken:'synthetic'});
        assert.equal(options.headers['Chatgpt-Account-Id'],account);reads++;
        if(mode==='denied')return new Response(null,{status:403});
        if(mode==='scope-change')cookie='_account=other';
        if(mode==='cancel')port.onmessage({data:'X'});
        if(url.startsWith('/backend-api/system_hints?')){
            const query=new URL(url,'https://chatgpt.com').searchParams;
            assert.equal(query.get('exclude_logo'),'true');assert.equal(query.get('mode'),'basic');
            assert.equal(query.get('gizmo_id'),target.project);
            return json({system_hints:mode==='malformed'?[offered('note',{required_features:7})]:[offered('picture_v2'),offered('search'),offered('note')]});
        }
        assert.equal(url,'/backend-api/models?iim=false&include_icons=false&is_gizmo=false&merged=true');
        return json({models:[{slug:mode==='wrong-model'?'another':'synthetic-model',is_work_mode_model:mode==='wrong-mode',enabled_tools:[]}]});
    };
    const context=vm.createContext({Map,location:{origin:'https://chatgpt.com'},document:{get cookie(){return cookie},
        querySelectorAll:selector=>selector==='link[href]'?[{getAttribute:()=>'/cdn/633146.abcdef.js'}]:[{'__reactFiber$fixture':{memoizedProps:{value:chain}}}]},
        fetch,crypto:webcrypto,TextEncoder,URL,URLSearchParams,Headers,AbortController,AbortSignal,clearTimeout,
        setTimeout:(fn,ms)=>setTimeout(fn,ms).unref(),window:{addEventListener:(_,fn)=>receive=fn,removeEventListener(){}}});
    const module=new vm.SyntheticModule(['__webpack_require__'],function(){this.setExport('__webpack_require__',runtime)},{context});
    await module.link(()=>{});await module.evaluate();
    const script=new vm.Script('('+source+')',{importModuleDynamically:async()=>module});
    const port={onmessage:null,postMessage:frame=>frames.push(frame),close(){}};
    script.runInContext(context)({kind:'composerTools',nonce:'fixture',scope:scopeId,target});
    await receive({data:'fixture',ports:[port]});
    const wire=frames.filter(f=>f.startsWith('C')).map(f=>f.slice(1)).join('');
    return{payload:wire?JSON.parse(wire).payload:null,frames,reads,calls};
}
(async()=>{
    let cases=0;
    const normal=JSON.parse(JSON.stringify(resolve(input())));assert.deepEqual(normal.map(t=>[t.id,t.available]),[['picture_v2',true],['search',true],['note',true]]);cases++;
    for(const [hint,changed,reason] of [
        ['picture_v2',{capabilities:{}},'account'],['search',{hints:[offered('search',{required_features:['missing']})]},'model'],
        ['note',{hints:[offered('note',{required_models:['other']})]},'model'],
        ['note',{project:'g-p-'+'0'.repeat(32),hints:[offered('note',{required_conversation_modes:['primary_assistant']})]},'mode'],
        ['note',{hints:[offered('note',{surfaces:['tpp']})]},'mode'],
        ['note',{temporary:true,hints:[offered('note',{allow_in_temporary_chat:false})]},'temporary'],
        ['note',{temporary:true,hints:[offered('note',{requires_personalization:true})]},'temporary'],
        ['note',{hints:[offered('note',{disabled:true})]},'account'],
    ]){const r=resolve(input(changed)).find(t=>t.id===hint);assert.equal(r.available,false);assert.equal(r.unavailable,reason);cases++;}
    assert.equal(resolve(input({workMode:true,hints:[offered('note',{required_models:['chat-only'],required_features:['not-present']})]}))[0].available,true);cases++;
    assert.equal(resolve(input({temporary:true,temporaryPersonalization:true,hints:[offered('note',{requires_personalization:true})]}))[0].available,true);cases++;
    for(const hints of [[offered('search'),offered('search')],[offered('search',{name:7})],[offered('note',{required_models:null})],[offered('note',{required_conversation_modes:[7]})],[offered('picture_v2',{surfaces:7})]]){
        assert.throws(()=>resolve(input({hints})));cases++;
    }
    assert.equal(resolve(input({hints:[offered('unconsumed'),offered('reason'),offered('sketch')]})).length,0);cases++;
    for(const mode of ['ok','capability-denied']){
        const r=await read(mode);assert.ok(r.payload);assert.equal(r.reads,2);assert.equal(r.payload.tools.find(t=>t.id==='picture_v2').available,mode==='ok');
        assert.equal(r.frames.some(f=>f.startsWith('R')),false);cases++;
    }
    for(const mode of ['denied','scope-change','wrong-model','wrong-mode','malformed']){
        const r=await read(mode);assert.equal(r.payload,null,mode);assert.match(r.frames.at(-1),/^E-?\d+$/);cases++;
    }
    const project=await read('ok',{project:'g-p-'+'0'.repeat(32)});assert.ok(project.payload);cases++;
    for(const target of [{model:''},{project:'foreign'},{workMode:'true'},{temporary:null}]){
        const r=await read('ok',target);assert.equal(r.payload,null);assert.equal(r.reads,0);cases++;
    }
    console.log('Composer tools adapter: '+cases+' cases passed');
})().catch(error=>{console.error(error);process.exitCode=1});
