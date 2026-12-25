'use strict';
// Synthetic browser data: manual-entry layout regression (no device data is read).
// Verifies: AI import card removed, keypad visible by default, calculator grid,
// category swipe hiding the keypad, keypad restore, income mode and reopen reset.
const assert=require('node:assert/strict'),path=require('node:path'),{pathToFileURL}=require('node:url');
const {chromium}=require(process.env.PLAYWRIGHT_MODULE||'playwright');

const appRoot=process.env.APP_ROOT?path.resolve(process.env.APP_ROOT):path.resolve(__dirname,'..');
const webRoot=path.join(appRoot,'app/src/main/assets/web');
const VIEWPORTS=[393,320],VIEWPORT_HEIGHT=852;
// Mirror of BillCategories.builtIn so the real category grid renders without a device.
const EXPENSE_CATEGORIES=[['餐饮','utensils'],['交通','bus'],['购物','bag-shopping'],['娱乐','gamepad'],['居住','house'],['医疗','plus'],['教育','graduation-cap'],['服饰','shirt'],['日用','basket-shopping'],['通讯','phone'],['人情','gift'],['其他','ellipsis']];
const INCOME_CATEGORIES=[['工资','briefcase'],['奖金','trophy'],['礼物','gift'],['退款','rotate-left'],['理财收益','chart-line'],['报销入账','file-invoice'],['兼职外快','laptop'],['其他收入','ellipsis']];

// Runs inside the page and returns every measurement the assertions below need.
function measure(){
 const box=element=>{if(!element)return null;const r=element.getBoundingClientRect();return {left:r.left,top:r.top,right:r.right,bottom:r.bottom,width:r.width,height:r.height}};
 const visible=element=>!!element&&element.getClientRects().length>0&&getComputedStyle(element).visibility!=='hidden'&&getComputedStyle(element).display!=='none';
 const manual=document.querySelector('#manual'),keyboard=document.querySelector('#manual-keyboard');
 const form=document.querySelector('#manual-form'),grid=document.querySelector('#category-grid');
 const save=document.querySelector('#manual .entry-save'),equals=document.querySelector('#manual-keyboard .calc-equals');
 const toggle=document.querySelector('#manual-keyboard-toggle');
 const gridBox=box(grid);
 const choices=grid?[...grid.querySelectorAll('.category-choice')].map(element=>({category:element.dataset.category||'',text:element.textContent.trim(),box:box(element)})):[];
 const rows=new Map();
 for(const choice of choices){const key=Math.round(choice.box.top);if(!rows.has(key))rows.set(key,[]);rows.get(key).push(choice.box)}
 const fullRows=[...rows.values()].filter(row=>row.every(rect=>rect.top>=gridBox.top-0.5&&rect.bottom<=gridBox.bottom+0.5&&rect.left>=gridBox.left-0.5&&rect.right<=gridBox.right+0.5)).length;
 const saveBox=box(save),hit=saveBox?document.elementFromPoint((saveBox.left+saveBox.right)/2,(saveBox.top+saveBox.bottom)/2):null;
 return {
  entryImport:!!document.querySelector('#manual .entry-import'),
  manualText:manual?.textContent||'',
  manualClassHidden:!!manual?.classList.contains('keyboard-hidden'),
  manualIncome:!!manual?.classList.contains('income-entry'),
  keyboardExists:!!keyboard,keyboardHiddenAttr:!!keyboard?.hasAttribute('hidden'),keyboardVisible:visible(keyboard),keyboardBox:box(keyboard),
  formBox:box(form),gridBox,gridScroll:{top:grid?.scrollTop||0,client:grid?.clientHeight||0,height:grid?.scrollHeight||0},
  saveBox,saveVisible:visible(save),saveType:save?.type||'',saveInKeyboard:!!(keyboard&&save&&keyboard.contains(save)),
  saveInForm:!!(form&&save&&form.contains(save)),saveForm:!!(save&&save.form&&save.form===form),
  saveDisabled:!!save?.disabled,saveHit:!!(hit&&save&&(hit===save||save.contains(hit))),
  equalsBox:box(equals),equalsVisible:visible(equals),
  toggleExists:!!toggle,toggleVisible:visible(toggle),
  keys:keyboard?[...keyboard.querySelectorAll('button')].map(button=>({calc:button.dataset.calc||'',box:box(button)})):[],
  choices,fullRows,choiceCount:choices.length,namedChoiceCount:choices.filter(choice=>choice.category).length,
  viewport:{width:innerWidth,height:innerHeight},
 };
}

// Swipe/scroll the category grid the way a finger does in the WebView. Real touch
// input through CDP fires touchstart/touchmove and scrolls the grid; wheel and
// direct scroll cover a scroll-only listener, synthetic touch a touchmove-only one.
async function hideKeyboard(page,cdp){
 const state=()=>page.evaluate(()=>{const manual=document.querySelector('#manual'),keyboard=document.querySelector('#manual-keyboard');return !!(manual&&manual.classList.contains('keyboard-hidden')&&keyboard&&keyboard.hasAttribute('hidden')&&keyboard.getClientRects().length===0)});
 const gridBox=await page.evaluate(()=>{const grid=document.querySelector('#category-grid');if(!grid)return null;const r=grid.getBoundingClientRect();return {x:r.left,y:r.top,width:r.width,height:r.height}});
 if(!gridBox||gridBox.width<=0||gridBox.height<=0)return null;
 await page.evaluate(()=>{const grid=document.querySelector('#category-grid');if(grid)grid.scrollTop=0});
 if(cdp){
  const x=Math.round(gridBox.x+gridBox.width/2),startY=Math.round(gridBox.y+gridBox.height-6),endY=Math.round(gridBox.y+6);
  try{
   await cdp.send('Input.dispatchTouchEvent',{type:'touchStart',touchPoints:[{x,y:startY}]});
   for(let step=1;step<=6;step++){
    await cdp.send('Input.dispatchTouchEvent',{type:'touchMove',touchPoints:[{x,y:Math.round(startY+(endY-startY)*step/6)}]});
    await page.waitForTimeout(16);
   }
   await cdp.send('Input.dispatchTouchEvent',{type:'touchEnd',touchPoints:[]});
  }catch(_){}
  await page.waitForTimeout(250);
  if(await state())return 'touch swipe';
 }
 try{
  await page.mouse.move(gridBox.x+gridBox.width/2,gridBox.y+gridBox.height/2);
  await page.mouse.wheel(0,180);
  await page.waitForTimeout(250);
 }catch(_){}
 if(await state())return 'wheel scroll';
 try{
  await page.evaluate(()=>{const grid=document.querySelector('#category-grid');if(grid){grid.scrollTop=Math.min(grid.scrollHeight,grid.scrollTop+160);grid.dispatchEvent(new Event('scroll',{bubbles:true}))}});
  await page.waitForTimeout(200);
 }catch(_){}
 if(await state())return 'scroll event';
 try{
  await page.evaluate(()=>{
   const grid=document.querySelector('#category-grid');if(!grid||typeof Touch!=='function')return;
   const r=grid.getBoundingClientRect(),x=r.left+r.width/2,start=r.top+r.height*0.85;
   const touch=(type,y)=>{const point=new Touch({identifier:1,target:grid,clientX:x,clientY:y,pageX:x,pageY:y});grid.dispatchEvent(new TouchEvent(type,{bubbles:true,cancelable:true,touches:type==='touchend'?[]:[point],targetTouches:type==='touchend'?[]:[point],changedTouches:[point]}))};
   touch('touchstart',start);for(let step=1;step<=6;step++)touch('touchmove',start-step*16);touch('touchend',start-96);
  });
  await page.waitForTimeout(200);
 }catch(_){}
 return await state()?'touchmove event':null;
}

(async()=>{
 const browser=await chromium.launch({headless:true,...(process.env.CHROME_PATH?{executablePath:process.env.CHROME_PATH}:{})});
 const passed=[];
 try{
  for(const width of VIEWPORTS){
   const page=await browser.newPage({viewport:{width,height:VIEWPORT_HEIGHT},reducedMotion:'reduce',hasTouch:true});
   const errors=[];page.on('pageerror',error=>errors.push(error.message));
   let stage='boot',cdp=null;
   try{
    await page.route('https://**',route=>route.abort());
    await page.addInitScript(({expense,income})=>{
     // Minimal native bridge: the app boots, the ledger refreshes and categories render.
     window.LedgerNative={
      snapshotFirst(month,query,direction,key){
       return JSON.stringify({ok:true,records:[],channels:{ocr:{enabled:false,permitted:false}},accounts:[],
        builtInCategories:{expense,income},customCategories:{expense:[],income:[]},recognitionTasks:[],
        automatic:{enabled:false,applications:[]},screenshotStorage:{},captureHealth:{enabled:false,ready:false},
        monthlyBudgetCents:0,dataRevision:'1',viewKey:`${month}|${query}|${direction}|${key}`,
        ledgerView:{hasMore:false,nextCursor:null,summary:{totals:{expense:0,income:0,expenseCount:0,incomeCount:0},previous:{},categories:[],days:[],dayChannels:[]}}});
      },
      remember(){},setMonthlyBudget(){return JSON.stringify({ok:true,monthlyBudgetCents:0})},
     };
    },{expense:EXPENSE_CATEGORIES,income:INCOME_CATEGORIES});
    await page.goto(pathToFileURL(path.join(webRoot,'index.html')).href);
    await page.evaluate(()=>document.fonts.ready);
    await page.waitForFunction(()=>document.querySelector('#ledger.mobile-active'));
    const boot=await page.evaluate(()=>({ledger:!!document.querySelector('#ledger.mobile-active'),helpers:['beginManual','closeManual','manualKey','go'].every(name=>typeof window[name]==='function')}));
    assert.equal(boot.ledger,true,'ledger screen did not become active after boot');
    assert.equal(boot.helpers,true,'manual entry helpers (beginManual/closeManual/manualKey/go) are missing');
    try{cdp=await page.context().newCDPSession(page)}catch(_){cdp=null}

    stage='import screen remains reachable';
    await page.evaluate(()=>go('import'));
    await page.waitForFunction(()=>{const screen=document.querySelector('#import');return !!screen&&screen.getClientRects().length>0});
    assert.equal(await page.locator('#import').isVisible(),true,'the import screen must stay reachable after removing the manual AI card');
    await page.evaluate(()=>go('ledger'));

    stage='open manual entry';
    await page.evaluate(()=>beginManual());
    await page.waitForFunction(()=>{const panel=document.querySelector('#manual-panel');return !!panel&&!panel.hidden&&document.querySelector('#manual')?.getClientRects().length>0});
    let state=await page.evaluate(measure);

    stage='AI import card removed';
    assert.equal(state.entryImport,false,'#manual must not contain the AI import card (.entry-import)');
    assert.ok(!state.manualText.includes('AI 智能识别'),'#manual text must not contain AI 智能识别');

    stage='keyboard visible by default';
    assert.equal(state.keyboardExists,true,'#manual-keyboard must exist');
    assert.equal(state.manualClassHidden,false,'#manual must not start with keyboard-hidden');
    assert.equal(state.keyboardHiddenAttr,false,'#manual-keyboard must not be hidden by default');
    assert.equal(state.keyboardVisible,true,'#manual-keyboard must be visible after beginManual()');
    assert.equal(state.equalsVisible,true,'.calc-equals must be visible by default');
    assert.equal(state.saveVisible,true,'.entry-save must be visible by default');
    if(state.toggleExists)assert.equal(state.toggleVisible,false,'#manual-keyboard-toggle must be hidden while the keyboard is visible');

    stage='calculator layout';
    assert.ok(state.formBox,'#manual-form must exist');
    assert.ok(state.saveBox,'.entry-save must exist inside #manual');
    assert.ok(state.equalsBox,'.calc-equals must exist inside #manual-keyboard');
    assert.equal(state.saveInKeyboard,false,'the save button must live outside #manual-keyboard');
    assert.equal(state.saveInForm,true,'the save button must remain inside #manual-form');
    assert.equal(state.saveForm,true,'the save button must submit #manual-form');
    assert.equal(state.saveType,'submit','the save button must keep type="submit"');
    assert.ok(state.formBox.width>0,'#manual-form must have a width');
    assert.ok(state.saveBox.width+0.5>=state.formBox.width*0.8,`save width ${state.saveBox.width} must be at least 80% of form width ${state.formBox.width}`);
    assert.ok(state.saveBox.height>=43.5,`save height ${state.saveBox.height} must be at least 44`);
    assert.ok(Math.abs(state.equalsBox.right-state.keyboardBox.right)<=2,`equals right ${state.equalsBox.right} must align with keyboard right ${state.keyboardBox.right}`);
    assert.ok(Math.abs(state.equalsBox.bottom-state.keyboardBox.bottom)<=2,`equals bottom ${state.equalsBox.bottom} must align with keyboard bottom ${state.keyboardBox.bottom}`);
    assert.ok(state.saveBox.top+0.5>=state.keyboardBox.bottom,`save top ${state.saveBox.top} must sit at or below keyboard bottom ${state.keyboardBox.bottom}`);
    const columns=[...new Set(state.keys.map(key=>Math.round(key.box.left)))].sort((a,b)=>a-b);
    const rows=[...new Set(state.keys.map(key=>Math.round(key.box.top)))].sort((a,b)=>a-b);
    assert.equal(columns.length,5,`keyboard must use 5 columns, found ${columns.length}: ${columns}`);
    assert.equal(rows.length,4,`keyboard must use 4 rows, found ${rows.length}: ${rows}`);
    assert.equal(Math.round(state.equalsBox.top),rows[rows.length-1],'the equals key must sit on the last keyboard row');
    const outside=state.keys.filter(key=>key.box.left<state.keyboardBox.left-1||key.box.right>state.keyboardBox.right+1||key.box.top<state.keyboardBox.top-1||key.box.bottom>state.keyboardBox.bottom+1);
    assert.equal(outside.length,0,`keyboard keys must stay inside #manual-keyboard: ${JSON.stringify(outside)}`);

    stage='category swipe hides keyboard';
    const trigger=await hideKeyboard(page,cdp);
    assert.ok(trigger,'scrolling or swiping #category-grid did not hide the keyboard (expected #manual.keyboard-hidden and #manual-keyboard[hidden])');
    state=await page.evaluate(measure);
    assert.ok(state.saveBox,'the save button must still exist while the keyboard is hidden');
    assert.ok(state.gridBox,'#category-grid must still exist while the keyboard is hidden');
    assert.equal(state.manualClassHidden,true,'#manual must carry keyboard-hidden after swiping categories');
    assert.equal(state.keyboardHiddenAttr,true,'#manual-keyboard must carry the hidden attribute after swiping categories');
    assert.equal(state.keyboardVisible,false,'#manual-keyboard must not be visible after swiping categories');
    assert.equal(state.toggleExists,true,'#manual-keyboard-toggle must exist to restore the keyboard');
    assert.equal(state.toggleVisible,true,'#manual-keyboard-toggle must be visible while the keyboard is hidden');
    assert.ok(state.fullRows>=2,`at least 2 category rows must fit fully inside #category-grid, got ${state.fullRows} of ${state.choiceCount} choices`);
    assert.equal(state.saveVisible,true,'the save button must stay visible while the keyboard is hidden');
    assert.ok(state.saveBox.height>=43.5,`save height ${state.saveBox.height} must stay at least 44`);
    assert.ok(state.gridBox.bottom<=state.saveBox.top+1,`category grid bottom ${state.gridBox.bottom} must not overlap save top ${state.saveBox.top}`);
    assert.ok(state.saveBox.top>=-1&&state.saveBox.bottom<=state.viewport.height+1,`save button must stay inside the viewport: ${JSON.stringify(state.saveBox)} in ${state.viewport.height}`);
    assert.equal(state.saveHit,true,'the save button must not be covered while the keyboard is hidden');

    stage='category tap keeps hidden keyboard';
    const dining=page.locator('#category-grid .category-choice[data-category="餐饮"]');
    assert.ok(await dining.count()>0,'#category-grid must still render the 餐饮 category after the swipe');
    await dining.first().click();
    await page.waitForTimeout(80);
    state=await page.evaluate(measure);
    assert.equal(state.manualClassHidden,true,'tapping a category must not drop keyboard-hidden');
    assert.equal(state.keyboardHiddenAttr,true,'tapping a category must keep #manual-keyboard hidden');
    assert.equal(state.keyboardVisible,false,'tapping a category must not reopen the keyboard');
    assert.equal(state.saveVisible,true,'the save button must stay visible after tapping a category');
    const selected=await page.evaluate(()=>document.querySelector('#category-grid .category-choice.active')?.dataset.category??null);
    assert.equal(selected,'餐饮','tapping a category must still select it');

    stage='restore keyboard via toggle';
    await page.locator('#manual-keyboard-toggle').click();
    await page.waitForFunction(()=>{const manual=document.querySelector('#manual'),keyboard=document.querySelector('#manual-keyboard');return !!manual&&!manual.classList.contains('keyboard-hidden')&&!!keyboard&&!keyboard.hasAttribute('hidden')&&keyboard.getClientRects().length>0});
    state=await page.evaluate(measure);
    assert.equal(state.manualClassHidden,false,'#manual must drop keyboard-hidden after tapping the toggle');
    assert.equal(state.keyboardHiddenAttr,false,'#manual-keyboard must drop hidden after tapping the toggle');
    assert.equal(state.keyboardVisible,true,'the keyboard must be visible again after tapping the toggle');
    assert.equal(state.equalsVisible,true,'the calculator equals key must be visible again');
    assert.equal(state.saveVisible,true,'the save button must stay visible after restoring the keyboard');
    if(state.toggleExists)assert.equal(state.toggleVisible,false,'#manual-keyboard-toggle must be hidden once the keyboard is visible');

    stage='restore keyboard via amount card';
    const secondTrigger=await hideKeyboard(page,cdp);
    assert.ok(secondTrigger,'hiding the keyboard a second time must still work');
    state=await page.evaluate(measure);
    assert.equal(state.manualClassHidden,true,'#manual must carry keyboard-hidden before the amount tap');
    await page.locator('#manual-amount').click();
    await page.waitForFunction(()=>{const manual=document.querySelector('#manual'),keyboard=document.querySelector('#manual-keyboard');return !!manual&&!manual.classList.contains('keyboard-hidden')&&!!keyboard&&!keyboard.hasAttribute('hidden')&&keyboard.getClientRects().length>0});
    state=await page.evaluate(measure);
    assert.equal(state.manualClassHidden,false,'tapping #manual-amount must drop keyboard-hidden');
    assert.equal(state.keyboardVisible,true,'tapping #manual-amount must restore the keyboard');
    if(state.toggleExists)assert.equal(state.toggleVisible,false,'#manual-keyboard-toggle must hide after restoring from the amount card');

    stage='income mode';
    await page.locator('#manual-type [data-type="income"]').click();
    await page.waitForFunction(()=>document.querySelector('#manual').classList.contains('income-entry'));
    state=await page.evaluate(measure);
    assert.equal(state.manualIncome,true,'income mode must add income-entry to #manual');
    assert.equal(state.keyboardVisible,true,'the keyboard must stay usable in income mode');
    assert.equal(state.equalsVisible,true,'the calculator equals key must stay usable in income mode');
    assert.equal(state.saveVisible,true,'the save button must stay usable in income mode');
    assert.equal(state.saveHit,true,'the save button must not be covered in income mode');
    assert.equal(state.namedChoiceCount,8,`income mode must render 8 income categories, got ${state.namedChoiceCount}`);
    for(const [name] of INCOME_CATEGORIES)assert.ok(state.choices.some(choice=>choice.category===name),`income category missing: ${name}`);

    stage='income mode hide and restore';
    const incomeTrigger=await hideKeyboard(page,cdp);
    assert.ok(incomeTrigger,'income mode: swiping categories must hide the keyboard');
    state=await page.evaluate(measure);
    assert.ok(state.saveBox,'income mode: the save button must still exist while the keyboard is hidden');
    assert.ok(state.gridBox,'income mode: #category-grid must still exist while the keyboard is hidden');
    assert.equal(state.manualClassHidden,true,'income mode: #manual must carry keyboard-hidden');
    assert.equal(state.keyboardHiddenAttr,true,'income mode: #manual-keyboard must be hidden');
    assert.equal(state.keyboardVisible,false,'income mode: the keyboard must not be visible after swiping');
    assert.equal(state.toggleVisible,true,'income mode: #manual-keyboard-toggle must be visible while hidden');
    assert.equal(state.saveVisible,true,'income mode: the save button must stay visible while hidden');
    assert.equal(state.saveHit,true,'income mode: the save button must not be covered while hidden');
    assert.ok(state.gridBox.bottom<=state.saveBox.top+1,`income mode: grid bottom ${state.gridBox.bottom} must not overlap save top ${state.saveBox.top}`);
    await page.locator('#manual-keyboard-toggle').click();
    await page.waitForFunction(()=>{const manual=document.querySelector('#manual'),keyboard=document.querySelector('#manual-keyboard');return !!manual&&!manual.classList.contains('keyboard-hidden')&&!!keyboard&&!keyboard.hasAttribute('hidden')&&keyboard.getClientRects().length>0});
    state=await page.evaluate(measure);
    assert.equal(state.keyboardVisible,true,'income mode: the keyboard must restore');
    assert.equal(state.saveVisible,true,'income mode: the save button must remain visible after restore');

    stage='reopen resets keyboard';
    await page.locator('#manual-type [data-type="expense"]').click();
    const resetTrigger=await hideKeyboard(page,cdp);
    assert.ok(resetTrigger,'reopen check: hiding the keyboard before closing must work');
    await page.evaluate(()=>{closeManual(false);beginManual()});
    await page.waitForFunction(()=>{const panel=document.querySelector('#manual-panel'),keyboard=document.querySelector('#manual-keyboard');return !!panel&&!panel.hidden&&!!keyboard&&keyboard.getClientRects().length>0});
    state=await page.evaluate(measure);
    assert.equal(state.manualClassHidden,false,'closeManual(false)+beginManual() must reset keyboard-hidden');
    assert.equal(state.keyboardHiddenAttr,false,'#manual-keyboard must not stay hidden after reopening');
    assert.equal(state.keyboardVisible,true,'the keyboard must be visible after reopening manual entry');
    assert.equal(state.equalsVisible,true,'the calculator must be visible after reopening manual entry');
    assert.equal(state.saveVisible,true,'the save button must be visible after reopening manual entry');
    if(state.toggleExists)assert.equal(state.toggleVisible,false,'#manual-keyboard-toggle must be hidden after reopening');

    stage='page errors';
    assert.deepEqual(errors,[],`pageerror collected: ${errors.join(' | ')}`);
    passed.push(`${width}x${VIEWPORT_HEIGHT}`);
    console.log(`PASS ${width}x${VIEWPORT_HEIGHT}: AI card removed, default keypad, 5x4 calculator with separate save row, swipe hides keypad, toggle/amount restore, income mode, reopen reset`);
   }catch(error){
    error.message=`[${width}x${VIEWPORT_HEIGHT} · ${stage}] ${error.message}`;
    throw error;
   }finally{
    await page.close().catch(()=>{});
   }
  }
 }finally{
  await browser.close();
 }
 console.log(`PASS: manual-entry layout checks passed at ${passed.join(' and ')}`);
})().catch(error=>{console.error(error);process.exitCode=1});
