const assert = require('node:assert/strict');
const {createHash,webcrypto} = require('node:crypto');
const {readFileSync} = require('node:fs');
const vm = require('node:vm');
const {IDBFactory} = require('fake-indexeddb');
const databases = new WeakMap();
const src = readFileSync('app/src/main/assets/conversation-source.js','utf8');
const account = '00000000-0000-4000-8000-a00000001006';
const conversation = '00000000-0000-4000-8000-a00000001039';
const parent = '00000000-0000-4000-8000-a00000001019';
const user = 'synthetic';
const bytes = new TextEncoder().encode('The fixture that Chud uploads.');
const scope = createHash('sha256').update(JSON.stringify([user,account])).digest('hex');
const fileId = 'file-fixture', libraryId = 'libfile_fixture';
const signed = 'https://synthfixture.blob.core.windows.net/fixture/object?sig=synthetic';
const regional = 'https://sdmntfixture.oaiusercontent.com/fixture/object?sig=synthetic';
const processing = '/backend-api/files/process_upload_stream';
const json = payload => new Response(JSON.stringify(payload), {headers:{'Content-Type':'application/json'}});
async function run(kind, mode, override = {}, storage = new Map()) {
    if (!databases.has(storage)) databases.set(storage,new IDBFactory());
    let listener;
    let body;
    const outbound = [];
    const calls = [];
    const port = {
        onmessage: null,
        postMessage(frame) {
            outbound.push(frame);
            if (frame === 'R'+scope) queueMicrotask(() => this.onmessage({data: mode === 'no-permission' ? 'X' : 'P'}));
            if (frame === 'F'+fileId) queueMicrotask(() => this.onmessage({data: mode === 'no-checkpoint' ? 'X' : 'Q'}));
            if (frame === 'B'+scope) queueMicrotask(() => {
                this.onmessage({data: bytes.slice(0,11).buffer});
                this.onmessage({data: bytes.slice(11).buffer});
                this.onmessage({data: 'D'});
            });
        },
        close(){}
    };
    const fetch = async (url, options) => {
        const path = String(url);
        calls.push(path);
        if (path === '/api/auth/session') return json({accessToken:'synthetic-account-session',user:{id:user},account:{id:account}});
        if (path === signed || path === regional || path === '/backend-api/estuary/upload_content_bytes') {
            assert.ok(outbound.includes('F'+fileId));
            assert.deepEqual(outbound.filter(frame=>frame==='A'),['A','A']);
            if (path === signed || path === regional) {
                assert.equal(options.method,'PUT');
                assert.equal(options.credentials,'omit');
                assert.equal(options.redirect,'error');
                assert.equal(options.headers.get('x-ms-blob-type'),'BlockBlob');
                assert.equal(options.headers.has('authorization'),false);
                body = await options.body.arrayBuffer();
            } else {
                assert.equal(options.method,'POST');
                assert.equal(options.body.get('upload_url'),signed);
                body = await options.body.get('file').arrayBuffer();
            }
            if (mode === 'transfer-lost') throw Error('Synthetic lost byte-transfer result');
            return new Response(null, {status: 201});
        }
        assert.equal(options.headers['Chatgpt-Account-Id'],account);
        if (path === '/backend-api/conversation/'+conversation)
            return json({id:conversation, mapping: mode==='wrong-parent'?{}:{[parent]:{}}});
        if (path === '/backend-api/files') {
            assert.ok(outbound.includes('R'+scope));
            const input = JSON.parse(options.body);
            assert.equal(input.file_size, bytes.length);
            assert.equal(input.entry_surface,'codex_library_upload');
            assert.equal(input.library_persistence_mode,'required');
            assert.equal(input.store_in_library,true);
            if (mode === 'allocation-refused') return json({status:'error',error_code:'file_type_not_supported'});
            if (mode === 'allocation-error-with-id') return json({status:'error',error_code:'unavailable',file_id:fileId,upload_url:signed});
            if (mode === 'allocation-lost') throw Error('Synthetic lost allocation response');
            return json({file_id:fileId,upload_url:
                mode==='foreign-storage'?'https://bad.invalid/file?sig=synthetic':
                mode==='regional'?regional:
                mode==='estuary'?'https://chatgpt.com/backend-api/estuary/upload_content_bytes?upload_url='+encodeURIComponent(signed):signed});
        }
        if (path === processing) {
            const input = JSON.parse(options.body);
            assert.equal(input.file_id,fileId);
            assert.equal(input.index_for_retrieval,true);
            assert.equal(input.metadata.store_in_library,true);
            const lifecycle = [{event:'file.processing.file_ready',file_id:fileId,extra:{metadata_object_id:libraryId}},
                {event:'file.processing.completed',file_id:mode==='wrong-receipt'?'file-unrelated':fileId}];
            if (mode==='interrupted') lifecycle.pop();
            const encoded = new TextEncoder().encode(lifecycle.map(data=>JSON.stringify(data)).join('\n')+'\n');
            const stream = new ReadableStream({start(controller){
                controller.enqueue(encoded.slice(0,13));
                controller.enqueue(encoded.slice(13,100));
                controller.enqueue(encoded.slice(100));
                controller.close();
            }});
            return new Response(stream);
        }
        if (path === '/backend-api/files/library/files/'+libraryId+'/node') {
            return json({id:libraryId, file_id:fileId, name:'Fixture document.txt', mime_type:'text/plain', privacy:'discard'});
        }
        throw Error('Unexpected route');
    };
    const install = vm.runInNewContext(src,{
        location:{origin:'https://chatgpt.com'},document:{cookie:''},
        window:{addEventListener:(_,cb)=>{listener=cb;},removeEventListener:()=>{}},
        fetch,crypto:webcrypto,TextEncoder,TextDecoder,AbortController,AbortSignal,ArrayBuffer,Blob,FormData,Headers,URL,URLSearchParams,
        indexedDB:databases.get(storage),
        setTimeout:()=>1, clearTimeout:()=>{}
    });
    install({kind,nonce:'synthetic',scope,id:conversation,parent,name:'Fixture document.txt',mime:'text/plain',length:bytes.length,
        uploadId:'00000000-0000-4000-8000-a00000001005',digest:createHash('sha256').update(bytes).digest('hex'),resume:false,...override});
    await listener({data:'synthetic',ports:[port]});
    const last = outbound.at(-1);
    const result = last==='D'? JSON.parse(outbound.filter(frame=>frame.startsWith('C')).map(frame=>frame.slice(1)).join('')).payload : null;
    return {calls, outbound, last, result, body};
}
(async()=>{
    for (const mode of ['azure','estuary','regional']) {
        const outcome = await run('libraryUpload',mode);
        assert.deepEqual(outcome.result,{file_id:fileId,library_id:libraryId});
        assert.deepEqual(new Uint8Array(outcome.body),bytes);
    }
    const interrupted = await run('libraryUpload','interrupted');
    assert.ok(interrupted.outbound.includes('L'+libraryId));
    assert.equal(JSON.parse(interrupted.last.slice(1)).stage,'processing');
    assert.equal(JSON.parse(interrupted.last.slice(1)).code,-4);
    const swapped = await run('libraryUpload','wrong-receipt');
    assert.equal(JSON.parse(swapped.last.slice(1)).code,-2);
    const foreignStorage = await run('libraryUpload','foreign-storage');
    assert.equal(JSON.parse(foreignStorage.last.slice(1)).stage,'destination');
    assert.equal(JSON.parse(foreignStorage.last.slice(1)).refused,false);
    assert.ok(foreignStorage.outbound.includes('F'+fileId));
    assert.ok(!foreignStorage.calls.some(path=>path.includes('bad.invalid')));
    const badBranch = await run('libraryUpload','wrong-parent');
    assert.equal(JSON.parse(badBranch.last.slice(1)).code,409);
    assert.ok(!badBranch.calls.includes('/backend-api/files'));
    const foreign = await run('libraryUpload','azure',{scope:'0'.repeat(64)});
    assert.equal(foreign.last,'E409');
    assert.equal(foreign.calls.length,1);
    for (const mode of ['no-permission','no-checkpoint']) {
        const stopped = await run('libraryUpload',mode);
        assert.ok(!stopped.calls.includes(signed));
        assert.ok(!stopped.calls.includes(processing));
        if(mode === 'no-permission') assert.ok(!stopped.calls.includes('/backend-api/files'));
    }
    const refused = JSON.parse((await run('libraryUpload','allocation-refused')).last.slice(1));
    assert.equal(refused.refused,true);
    assert.equal(refused.reason,'file_type_not_supported');
    const lost = await run('libraryUpload','allocation-lost');
    assert.equal(JSON.parse(lost.last.slice(1)).refused,false);
    assert.equal(lost.calls.filter(p=>p==='/backend-api/files').length,1);
    const memory = new Map();
    const lostTransfer = await run('libraryUpload','transfer-lost',{},memory);
    assert.equal(JSON.parse(lostTransfer.last.slice(1)).stage,'transfer');
    const resumed = await run('libraryUpload','azure',{resume:true,fileId},memory);
    assert.deepEqual(resumed.result,{file_id:fileId,library_id:libraryId});
    assert.ok(!resumed.calls.includes('/backend-api/files'));
    assert.deepEqual(new Uint8Array(resumed.body),bytes);
    const pendingMemory = new Map();
    await run('libraryUpload','interrupted',{},pendingMemory);
    const pending = await run('libraryUpload','azure',{resume:true,fileId},pendingMemory);
    assert.equal(JSON.parse(pending.last.slice(1)).reason,'processing_receipt_pending');
    assert.ok(!pending.calls.includes(processing));
    assert.ok(!pending.calls.includes('/backend-api/files'));
    const noReceipt = await run('libraryUpload','azure',{resume:true,fileId});
    assert.equal(JSON.parse(noReceipt.last.slice(1)).reason,'upload_resume_unavailable');
    assert.equal(JSON.parse(noReceipt.last.slice(1)).refused,false);
    assert.ok(!noReceipt.calls.includes('/backend-api/files'));
    const otherSource = new Map();
    await run('libraryUpload','transfer-lost',{},otherSource);
    const changed = await run('libraryUpload','azure',{resume:true,fileId,digest:'0'.repeat(64)},otherSource);
    assert.ok(!changed.calls.includes('/backend-api/files'));
    assert.ok(!changed.calls.includes(signed));
    const rejectedMemory = new Map();
    const rejectedSlot = await run('libraryUpload','allocation-error-with-id',{},rejectedMemory);
    assert.ok(rejectedSlot.outbound.includes('F'+fileId));
    assert.equal(JSON.parse(rejectedSlot.last.slice(1)).refused,false);
    const rejectedRetry = await run('libraryUpload','azure',{resume:true,fileId},rejectedMemory);
    assert.ok(!rejectedRetry.calls.includes('/backend-api/files'));
    assert.ok(!rejectedRetry.calls.includes(signed));
    const receipt = await run('libraryNode','azure',{libraryId,fileId});
    assert.deepEqual(receipt.result.items,[{id:libraryId,file_id:fileId,name:'Fixture document.txt',mime_type:'text/plain'}]);
    const wrongReceipt = await run('libraryNode','azure',{libraryId,fileId:'not_fixture'});
    assert.equal(wrongReceipt.last,'E409');
    console.log('Direct and Estuary byte transfers, segmented processing, incomplete and wrong-file result handling, exact node lookup and scope guards passed.');
})().catch(error=>{console.error(error);process.exitCode=1;});
