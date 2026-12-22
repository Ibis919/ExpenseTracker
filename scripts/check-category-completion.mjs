// Run with ego-browser nodejs -e "await import('file:///absolute/path/scripts/check-category-completion.mjs')".
// Uses the real packaged page and a synthetic native bridge, without a device or external services.
import assert from 'node:assert/strict';
import {fileURLToPath} from 'node:url';

const existing=(await listTaskSpaces()).find(space=>space.name==='category-completion-regression');
const task=existing?await useTaskSpace('category-completion-regression'):await createTaskSpace('category-completion-regression');
// A user's New Tab extension may own p1; start this synthetic fixture on about:blank.
const page=await task.newPage();
function fixture(){
 const now=Date.now(),date=new Date(now),at=new Date(date.getFullYear(),date.getMonth(),15,13,24).getTime();
 const previous=new Date(date.getFullYear(),date.getMonth()-1,15,9,12).getTime();
 const monthOf=time=>{const d=new Date(time);return `${d.getFullYear()}-${String(d.getMonth()+1).padStart(2,'0')}`};
 const row=(id,category='',direction='EXPENSE',occurredAt=at)=>({id,uid:`fixture-${id}`,merchant:`合成项目${id}`,category,direction,occurredAt,amountCents:1234,state:'POSTED',source:'MANUAL',note:'原备注',tags:[]});
 window.testRows=[...Array.from({length:205},(_,i)=>row(205-i)),row(500,'其他'),row(501,'','INCOME'),row(600,'','EXPENSE',previous)];
 window.testRevision='1';window.testTick=0;window.testUndo=null;window.testFailRead=false;window.testFailSave=false;
 window.testDraftReceipts={};window.testNextId=800;window.testLoseSaveResponse=false;window.testSaveResults=[];window.testRemembered=null;
 window.testCalls={normal:0,pending:0,normalPage:0,pendingPage:0,saves:[]};window.testConfirmations=[];window.testConfirm=false;
 window.testErrors=[];addEventListener('error',e=>testErrors.push(e.message));
 window.confirm=message=>{testConfirmations.push(message);return testConfirm};
 const selected=(month,search,direction,pending)=>testRows.filter(r=>r.direction===direction&&(!pending||r.category==='')&&(search?r.merchant.includes(search):monthOf(r.occurredAt)===month)).sort((a,b)=>b.occurredAt-a.occurredAt||b.id-a.id);
 const totals=month=>{const all=testRows.filter(r=>monthOf(r.occurredAt)===month);return {expense:all.filter(r=>r.direction==='EXPENSE').reduce((s,r)=>s+r.amountCents,0),income:all.filter(r=>r.direction==='INCOME').reduce((s,r)=>s+r.amountCents,0),expenseCount:all.filter(r=>r.direction==='EXPENSE').length,incomeCount:all.filter(r=>r.direction==='INCOME').length}};
 const base=(month,rows,hasMore)=>({ok:true,records:rows,channels:{ocr:{enabled:false,permitted:false}},accounts:[],customCategories:{expense:[],income:[]},builtInCategories:{expense:[['餐饮','utensils'],['其他','tag']],income:[['工资','wallet']]},recognitionTasks:[{id:9999,createdAt:at,status:'FAILED',source:'OCR',message:'synthetic task'}],automatic:{enabled:false,applications:[]},categoryUndo:testUndo,dataRevision:testRevision,ledgerView:{summary:{totals:totals(month),previous:{},categories:[],days:[]},hasMore,nextCursor:hasMore?{id:rows.at(-1).id,occurredAt:rows.at(-1).occurredAt}:null}});
 const snapshot=(month,search,direction,known,pending)=>{
  testCalls[pending?'pending':'normal']++;
  if(testFailRead)return JSON.stringify({ok:false,error:'合成读取失败'});
  const key=JSON.stringify([month,search,direction,pending,testRevision,testTick]);
  if(key===known)return JSON.stringify({ok:true,unchanged:true});
  const all=selected(month,search,direction,pending);
  return JSON.stringify({...base(month,all.slice(0,200),all.length>200),viewKey:key});
 };
 const nextPage=(month,search,direction,beforeAt,beforeId,revision,pending)=>{
  testCalls[pending?'pendingPage':'normalPage']++;
  if(revision!==testRevision)return JSON.stringify({ok:true,reset:true});
  const all=selected(month,search,direction,pending).filter(r=>r.occurredAt<beforeAt||r.occurredAt===beforeAt&&r.id<beforeId);
  return JSON.stringify(base(month,all.slice(0,200),all.length>200));
 };
 window.LedgerNative={
  snapshotFirst:(m,q,d,k)=>snapshot(m,q,d,k,false),
  snapshotUncategorizedFirst:(m,d,k)=>snapshot(m,'',d,k,true),
  recordPage:(m,q,d,at,id,r)=>nextPage(m,q,d,at,id,r,false),
  uncategorizedPage:(m,d,at,id,r)=>nextPage(m,'',d,at,id,r,true),
  uncategorizedCount:(m,d)=>JSON.stringify({ok:true,count:selected(m,'',d,true).length}),
  recordDetails:id=>JSON.stringify({ok:true,record:testRows.find(r=>r.id===id),rawText:'',history:[]}),
  remember(json){testRemembered=JSON.parse(json)},
  save(json){
   const values=JSON.parse(json);testCalls.saves.push(values);
   if(testFailSave)return JSON.stringify({ok:false,error:'合成保存失败'});
   if(!values.id){
    if(!/^[0-9a-f-]{36}$/.test(values.draftUid))throw Error('Missing stable draft UUID');
    const receipt=testDraftReceipts[values.draftUid];
    if(receipt){
     const result=testRows.some(r=>r.id===receipt)?{ok:true,id:receipt,categoryUndo:null}:{ok:false,error:'该草稿的账单已删除'};
     testSaveResults.push(result);return JSON.stringify(result);
    }
   }
   const current=testRows.find(r=>r.id===values.id),wasEmpty=current?.category==='';
   const id=values.id||testNextId++;
   if(current)Object.assign(current,values,{amountCents:Math.round(Number(values.amount)*100)});
   else {testRows.push({...row(id),...values,id,uid:values.draftUid,amountCents:Math.round(Number(values.amount)*100)});testDraftReceipts[values.draftUid]=id}
   testRevision=String(Number(testRevision)+1);
   testUndo=wasEmpty&&values.category?{token:'fixture-undo-1',expiresAt:Date.now()+60_000,id:values.id}:null;
   const result={ok:true,id,categoryUndo:testUndo};testSaveResults.push(result);
   // Fault injection happens after the synthetic native write, never instead of it.
   if(testLoseSaveResponse){testLoseSaveResponse=false;throw Error('Synthetic response lost after commit')}
   return JSON.stringify(result);
  },
  undoCategory(token){
   if(!testUndo||token!==testUndo.token)return JSON.stringify({ok:false,error:'撤销凭据无效'});
   testRows.find(r=>r.id===testUndo.id).category='';testUndo=null;testRevision=String(Number(testRevision)+1);
   return JSON.stringify({ok:true});
  }
 };
}
await page.cdp('Page.addScriptToEvaluateOnNewDocument',{source:`(${fixture.toString()})()`});
await page.goto(new URL('../app/src/main/assets/web/index.html',import.meta.url).href);
console.log(await page.snapshot());
const state=()=>page.evaluate(()=>({ids:[...document.querySelectorAll('#entries [data-record]')].map(e=>Number(e.dataset.record)),pressed:$('uncategorized-toggle').getAttribute('aria-pressed'),count:$('uncategorized-toggle').textContent,mode:uncategorizedMode,month,filter,hasMore:ledgerView?.hasMore,tasks:$('entries').querySelectorAll('[data-task]').length}));

await page.click('#uncategorized-toggle');
let result=await state();assert.equal(result.ids.length,200);assert.equal(result.pressed,'true');assert.equal(result.tasks,0);assert.equal(result.count,'待整理 205');
await page.evaluate(()=>loadMoreRecords());
result=await state();assert.equal(result.ids.length,205);assert.equal(new Set(result.ids).size,205);assert.equal(result.hasMore,false);
await page.evaluate(()=>{testTick++;LedgerUI.event('refresh')});
assert.equal((await state()).ids.length,205,'Status-only refresh retains loaded pages');
await page.evaluate(()=>LedgerUI.event('refresh'));
assert.equal((await state()).ids.length,205,'Unchanged refresh retains filter and rows');
await page.evaluate(()=>{testRevision='2';refresh()});
assert.equal((await state()).ids.length,200);
await page.evaluate(()=>{testRevision='3';loadMoreRecords()});
assert.equal((await state()).ids.length,200,'Mutation before paging resets the same filtered scope');
await page.evaluate(()=>loadMoreRecords());assert.equal((await state()).ids.length,205);

await page.evaluate(()=>switchMonth(-1));result=await state();assert.deepEqual(result.ids,[600]);assert.equal(result.pressed,'true');
await page.evaluate(()=>{go('settings');go('ledger');LedgerUI.event('refresh')});assert.deepEqual((await state()).ids,[600]);
await page.evaluate(()=>{const state=getState();uncategorizedMode=false;restoreState(state)});assert.equal((await state()).pressed,'true');assert.deepEqual((await state()).ids,[600]);
await page.evaluate(()=>switchMonth(1));assert.equal((await state()).ids.length,200);
await page.evaluate(()=>$('month').onclick());
console.log(await page.snapshot());
await page.evaluate(()=>{$('month-picker').value=shiftMonth(month,-1);$('month-apply').onclick()});
assert.deepEqual((await state()).ids,[600],'Month picker preserves the same filter as arrows');
await page.evaluate(()=>switchMonth(1));
await page.evaluate(()=>document.querySelector('[data-filter="income"]').onclick());result=await state();assert.deepEqual(result.ids,[501]);assert.equal(result.pressed,'true');
await page.evaluate(()=>document.querySelector('[data-filter="expense"]').onclick());

await page.evaluate(()=>{testFailRead=true;switchMonth(-1)});assert.deepEqual((await state()).ids,[],'Failed scope changes never display the old ordinary list');assert.equal((await state()).pressed,'true');
assert.match(await page.evaluate(()=>$('entries').textContent),/账本读取失败/);
await page.evaluate(()=>{testFailRead=false;switchMonth(1)});assert.equal((await state()).ids.length,200,'Returning to the formerly loaded scope after a failure must not accept a stale unchanged key');
await page.evaluate(()=>switchMonth(-1));assert.deepEqual((await state()).ids,[600]);await page.evaluate(()=>switchMonth(1));
await page.evaluate(()=>switchMonth(1));assert.deepEqual((await state()).ids,[]);assert.match(await page.evaluate(()=>$('entries').textContent),/没有待整理的账单/);
await page.evaluate(()=>$('exit-uncategorized').onclick());assert.equal((await state()).pressed,'false');
await page.evaluate(()=>switchMonth(-1));assert.equal((await state()).ids.includes(500),true,'Exiting the filter must load the ordinary list, not retain a filtered cache hit');
await page.evaluate(()=>setUncategorizedMode(true));
await page.evaluate(()=>setSearchOpen(true));assert.equal((await state()).pressed,'false');assert.equal((await state()).mode,false);
await page.evaluate(()=>setSearchOpen(false));await page.evaluate(()=>setUncategorizedMode(true));

// Legacy drafts only persisted the display. Restore both empty and stale expression cases.
for(const stale of ['', '99.99']){
 await page.evaluate(stale=>{
  closeManual(false);calcExpression=stale;testConfirm=false;
  restoreState({...getState(),page:'ledger',manualPanel:true,manual:{amount:'12.34',project:'恢复草稿',note:'保留备注',type:'expense',category:''}});
 },stale);
 assert.deepEqual(await page.evaluate(()=>({shown:$('manual-amount').value,expression:calcExpression})),{shown:'12.34',expression:'12.34'});
 await page.evaluate(()=>$('manual-form').onsubmit({preventDefault(){}}));
 assert.match(await page.evaluate(()=>testConfirmations.at(-1)),/¥12\.34/);
 await page.evaluate(()=>{testConfirm=true;$('manual-form').onsubmit({preventDefault(){}})});
 assert.equal(await page.evaluate(()=>testCalls.saves.at(-1).amount),'12.34');
}
// A new form clears any old expression, but closing and reopening resumes the draft.
await page.evaluate(()=>{calcExpression='77';beginManual()});
assert.deepEqual(await page.evaluate(()=>[$('manual-amount').value,calcExpression]),['','']);
await page.evaluate(()=>{
 for(const key of ['1','2','+','3','*','2'])manualKey(key);
 $('manual-project').value='算式草稿';$('manual-note').value='不丢失';manualType='income';manualCategory='工资';
 RecordExperience.restore({occurredAt:new Date(2025,2,7,6,8).getTime()});closeManual(false);beginManual();
});
assert.deepEqual(await page.evaluate(()=>({shown:$('manual-amount').value,expression:calcExpression,project:$('manual-project').value,note:$('manual-note').value,type:manualType,category:manualCategory,time:localTime(RecordExperience.manualValues().occurredAt)})),{shown:'12+3×2',expression:'12+3*2',project:'算式草稿',note:'不丢失',type:'income',category:'工资',time:'2025-03-07T06:08'});
await page.evaluate(()=>{const saved=getState();closeManual(false);calcExpression='100';restoreState({...saved,manualPanel:false});beginManual()});
assert.deepEqual(await page.evaluate(()=>[$('manual-amount').value,calcExpression]),['12+3×2','12+3*2']);
await page.evaluate(()=>{testFailSave=true;$('manual-form').onsubmit({preventDefault(){}})});
assert.equal(await page.evaluate(()=>$('manual-project').value),'算式草稿');
assert.equal(await page.evaluate(()=>testCalls.saves.at(-1).amount),'18.00');
await page.evaluate(()=>{testFailSave=false;$('manual-form').onsubmit({preventDefault(){}});testCalls.saves=[];testConfirm=false});
// Even if an already-open draft has drifted internally, the visible amount wins at submit.
for(const stale of ['', '99']){
 await page.evaluate(stale=>{calcExpression=stale;$('manual-amount').value='12.34';$('manual-project').value='显示金额优先';$('manual-form').onsubmit({preventDefault(){}})},stale);
 assert.equal(await page.evaluate(()=>calcExpression),'12.34');
 assert.match(await page.evaluate(()=>testConfirmations.at(-1)),/¥12\.34/);
}

await page.evaluate(()=>{testRows=testRows.filter(r=>r.id<800);testRevision=String(Number(testRevision)+1)});

// Save confirmation must reflect the exact manual time sent to the bridge, not the wall clock.
await page.evaluate(()=>{manualCategory='';$('manual-project').value='历史项目';$('manual-amount').value='12.34';calcExpression='99';RecordExperience.restore({occurredAt:new Date(2025,2,7,6,8).getTime()});$('manual-form').onsubmit({preventDefault(){}})});
let confirmation=await page.evaluate(()=>testConfirmations.at(-1));assert.match(confirmation,/2025-03-07 06:08/);assert.match(confirmation,/未分类/);assert.equal(await page.evaluate(()=>testCalls.saves.length),0);
await page.evaluate(()=>{testConfirm=true;$('manual-form').onsubmit({preventDefault(){}})});
assert.equal(await page.evaluate(()=>localTime(testCalls.saves.at(-1).occurredAt)),'2025-03-07T06:08');

await page.evaluate(()=>{month=localMonth(testRows.find(r=>r.id===205).occurredAt);filter='expense';viewKey='';refresh();openRecord(205)});
await page.waitForFunction(()=>!recordPanelClosing&&$('record-panel').open&&!$('record-panel')._morph);
console.log(await page.snapshot());
await page.evaluate(()=>{setEditorCategory('餐饮');$('merchant').value='补完时的新项目';$('amount').value='56.78';$('note').value='新备注';testFailSave=true;submitDraft()});
assert.equal(await page.evaluate(()=>testRows.find(r=>r.id===205).category),'','Failed completion leaves the original uncategorized row');
assert.equal(await page.evaluate(()=>$('record-panel').open),true);
await page.evaluate(()=>{testFailSave=false;submitDraft()});
await page.waitForFunction(()=>!$('record-panel').open);
result=await state();assert.equal(result.ids.includes(205),false);assert.equal(result.count,'待整理 204');
assert.equal(await page.evaluate(()=>$('category-undo')?.textContent),'分类已补上撤销');
await page.evaluate(()=>LedgerUI.event('refresh'));
assert.equal(await page.evaluate(()=>!!$('category-undo')),true,'Refresh must retain the original undo expiry');
await page.evaluate(()=>$('category-undo').querySelector('button').onclick());
const restored=await page.evaluate(()=>testRows.find(r=>r.id===205));assert.equal(restored.category,'');assert.equal(restored.amountCents,5678);assert.equal(restored.merchant,'补完时的新项目');assert.equal(restored.note,'新备注');assert.equal((await state()).count,'待整理 205');
await page.evaluate(()=>showUndoCategory({token:'expired',expiresAt:Date.now()-1}));assert.equal(await page.evaluate(()=>!!$('category-undo')),false);
const fallback=await page.evaluate(()=>categoryTotals([{category:'',amountCents:100},{category:'未分类',amountCents:200},{category:'__UNCATEGORIZED__',amountCents:300}]));
assert.equal(fallback.length,3);assert.equal(fallback.find(r=>r.category==='').name,'未分类');
// All three names coexist in one ledger; duplicate display names must not select the first bucket.
await page.evaluate(()=>{
 setUncategorizedMode(false);
 const base={...testRows.find(r=>r.id===205)};delete base.amount;
 testRows=[{...base,id:901,category:'',amountCents:111},{...base,id:902,category:'未分类',amountCents:222},{...base,id:903,category:'__UNCATEGORIZED__',amountCents:333},{...base,id:904,category:'["分类"] & < >',amountCents:444}];
 customCategories.expense=['未分类','__UNCATEGORIZED__','["分类"] & < >'];
 records=[...testRows];ledgerView=null;rankingType='expense';drawStats();
});
for(const [category,id,amount] of [['',901,111],['未分类',902,222],['__UNCATEGORIZED__',903,333],['["分类"] & < >',904,444]]){
 // Real editor round-trip, including RecordExperience's decorated label.
 await page.evaluate(id=>applyRecord(testRows.find(r=>r.id===id)),id);
 assert.equal(await page.evaluate(()=>readDraft().category),category);
 assert.equal(await page.evaluate(()=>getState().draft.category),category);
 await page.evaluate(()=>{testConfirm=true;submitDraft()});
 assert.equal(await page.evaluate(()=>testCalls.saves.at(-1).category),category);
 await page.evaluate(()=>{records=[...testRows];ledgerView=null;drawStats()});
 // Exercise the rendered button, not a display-name-to-key lookup.
 await page.evaluate(category=>[...$('ranking').querySelectorAll('[data-ranking-category]')].find(b=>b.dataset.rankingCategory===category).onclick(),category);
 assert.deepEqual(await page.evaluate(()=>[...$('sheet-content').querySelectorAll('[data-category-record]')].map(b=>Number(b.dataset.categoryRecord))),[id]);
 assert.match(await page.evaluate(()=>$('sheet-content').textContent),new RegExp(`合计 ¥ ${amount/100}`));
 await page.evaluate(()=>closeSheet(false));
}
// The picker must distinguish real 未分类 from an empty category even though their labels match.
await page.evaluate(()=>{
 applyRecord(testRows.find(r=>r.id===901));customCategories.expense=['未分类','__UNCATEGORIZED__'];$('category').onclick();
});
assert.equal(await page.evaluate(()=>document.querySelector('[data-category="未分类"] span').textContent),'');
await page.evaluate(()=>document.querySelector('[data-category="未分类"]').onclick());
assert.equal(await page.evaluate(()=>readDraft().category),'未分类');
// Verify bridge-bound queries too; the read-view JVM regression runs the production SQL.
await page.evaluate(()=>{testCategoryQueries=[];LedgerNative.statisticsRecords=(m,c,d,o)=>{testCategoryQueries.push(c);return JSON.stringify({ok:true,records:testRows.filter(r=>r.category===c),hasMore:false})};records=[...testRows];ledgerView=null;drawStats()});
for(const [category,id] of [['',901],['未分类',902],['__UNCATEGORIZED__',903],['["分类"] & < >',904]]){
 await page.evaluate(category=>[...$('ranking').querySelectorAll('[data-ranking-category]')].find(b=>b.dataset.rankingCategory===category).onclick(),category);
 assert.equal(await page.evaluate(()=>testCategoryQueries.at(-1)),category);
 assert.deepEqual(await page.evaluate(()=>[...$('sheet-content').querySelectorAll('[data-category-record]')].map(b=>Number(b.dataset.categoryRecord))),[id]);
 await page.evaluate(()=>closeSheet(false));
}
// Real manual-form submit: commit the first write, then throw from the native bridge.
await page.evaluate(()=>{
 closeSheet(false);closeManual(false);closeRecordPanel(false);draft=null;manualStarted=false;beginManual();
 $('manual-amount').value='12.34';$('manual-project').value='回包丢失草稿';$('manual-note').value='原始备注';
 manualCategory='';testConfirm=true;testLoseSaveResponse=true;
});
const beforeFault=await page.evaluate(()=>testRows.length);
const faultUid=await page.evaluate(()=>getState().manual.draftUid);
await page.evaluate(()=>$('manual-form').onsubmit({preventDefault(){}}));
const committed=await page.evaluate(()=>testRows.find(r=>r.id===testSaveResults.at(-1).id));
assert.equal(await page.evaluate(()=>testRows.length),beforeFault+1,'The first call must really write before its response throws');
assert.equal(await page.evaluate(()=>getState().manual.draftUid),faultUid);
assert.equal(await page.evaluate(()=>$('manual-project').value),'回包丢失草稿');
assert.equal(await page.evaluate(()=>testRemembered.manual.draftUid),faultUid,'The UUID is remembered before entering the bridge');
assert.match(await page.evaluate(()=>document.querySelector('.toast').textContent),/保存失败/);
// Recreate the entire JS realm. Only the native ledger and the remembered page state survive.
const reconstruction=await page.evaluate(()=>({rows:testRows,receipts:testDraftReceipts,nextId:testNextId,state:JSON.parse(JSON.stringify(testRemembered))}));
await page.cdp('Page.addScriptToEvaluateOnNewDocument',{source:`const rebuilt=${JSON.stringify(reconstruction)};window.testRows=rebuilt.rows;window.testDraftReceipts=rebuilt.receipts;window.testNextId=rebuilt.nextId;window.testRebuildState=rebuilt.state;`});
await page.goto(new URL('../app/src/main/assets/web/index.html',import.meta.url).href);
await page.evaluate(()=>{restoreState(testRebuildState);testConfirm=true});
assert.equal(await page.evaluate(()=>getState().manual.draftUid),faultUid,'Process-style reconstruction preserves the same logical draft');
await page.evaluate(()=>{
 $('manual-amount').value='99.99';$('manual-project').value='响应不明后已改字段';manualCategory='餐饮';
 $('manual-form').onsubmit({preventDefault(){}});
});
assert.equal(await page.evaluate(()=>testSaveResults.at(-1).id),committed.id,'Retry returns the original record ID');
assert.equal(await page.evaluate(()=>testRows.length),beforeFault+1);
assert.deepEqual(await page.evaluate(id=>testRows.find(r=>r.id===id),committed.id),committed,'Changed retry fields must not update the confirmed row');
assert.notEqual(await page.evaluate(()=>getState().manual.draftUid),faultUid,'Confirmed save rotates the UUID');
assert.equal(await page.evaluate(()=>$('manual-amount').value),'');
// Two explicitly new drafts may have exactly the same financial fields and time.
const independent=[];
for(let i=0;i<2;i++){
 await page.evaluate(committed=>{
  beginManual();$('manual-amount').value=committed.amount;$('manual-project').value=committed.merchant;
  $('manual-note').value=committed.note;manualCategory=committed.category;
  RecordExperience.restore({occurredAt:committed.occurredAt});
 },committed);
 const uid=await page.evaluate(()=>getState().manual.draftUid);
 assert.notEqual(uid,faultUid);
 await page.evaluate(()=>$('manual-form').onsubmit({preventDefault(){}}));
 independent.push({uid,id:await page.evaluate(()=>testSaveResults.at(-1).id)});
}
assert.notEqual(independent[0].uid,independent[1].uid);
assert.equal(new Set([committed.id,...independent.map(r=>r.id)]).size,3);
assert.equal(await page.evaluate(()=>testRows.length),beforeFault+3);
// Native deletion retains the creation receipt; a stale restored draft cannot revive it.
await page.evaluate(id=>{testRows=testRows.filter(r=>r.id!==id);restoreState(testRebuildState)},committed.id);
await page.evaluate(()=>$('manual-form').onsubmit({preventDefault(){}}));
assert.equal(await page.evaluate(()=>testSaveResults.at(-1).ok),false);
assert.equal(await page.evaluate(()=>testRows.length),beforeFault+2);
assert.equal(await page.evaluate(()=>getState().manual.draftUid),faultUid,'Rejected/deleted retries do not silently start another draft');
await page.evaluate(committed=>{testRows.push(committed);$('manual-form').onsubmit({preventDefault(){}})},committed);
assert.equal(await page.evaluate(()=>testSaveResults.at(-1).id),committed.id,'Explicit deletion undo makes the same original readable again');
assert.equal(await page.evaluate(()=>testRows.length),beforeFault+3);
assert.deepEqual(await page.evaluate(()=>testErrors),[]);
console.log('PASS: committed-write/lost-response retry, full JS reconstruction, immutable original ID/content, UUID rotation, identical independent drafts and deleted-draft replay.');
console.log('PASS: draft display/expression restore (empty/stale), new/reset/reopen, failed save retention, arithmetic; literal category editor/picker, fallback and native detail queries; filtered paging, refresh, actual save time and undo.');
console.log('Source:',fileURLToPath(new URL('../app/src/main/assets/web/app.js',import.meta.url)));
// Finish in a new ego-browser round after inspecting this successful result.
