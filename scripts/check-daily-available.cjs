'use strict';
// Synthetic browser data: daily allowance math and the per-day channel second line.
const assert=require('node:assert/strict'),path=require('node:path'),{pathToFileURL}=require('node:url');
const {chromium}=require(process.env.PLAYWRIGHT_MODULE||'playwright');
(async()=>{
 const browser=await chromium.launch({headless:true,...(process.env.CHROME_PATH?{executablePath:process.env.CHROME_PATH}:{})});
 try{for(const width of [320,393]){
  const page=await browser.newPage({viewport:{width,height:852},reducedMotion:'reduce'}),errors=[];
  page.on('pageerror',e=>errors.push(e.message));await page.route('https://**',r=>r.abort());
  await page.addInitScript(()=>{
   const now=new Date();
   const month=`${now.getFullYear()}-${String(now.getMonth()+1).padStart(2,'0')}`;
   const at=new Date(now.getFullYear(),now.getMonth(),now.getDate(),9,0,0).getTime();
   const yesterday=new Date(now.getFullYear(),now.getMonth(),now.getDate()-1,9,0,0).getTime();
   const rows=[
    {id:1,merchant:'微信咖啡',category:'餐饮',note:'',occurredAt:at,direction:'EXPENSE',source:'MANUAL',state:'POSTED',amountCents:1234},
    {id:2,merchant:'支付宝地铁',category:'交通',note:'',occurredAt:at,direction:'EXPENSE',source:'MANUAL',state:'POSTED',amountCents:500},
    {id:3,merchant:'昨日微信',category:'购物',note:'',occurredAt:yesterday,direction:'EXPENSE',source:'MANUAL',state:'POSTED',amountCents:7700},
   ];
   // Mirror of the native summary: month totals plus per-day direction and channel rows.
   const summary={totals:{expense:9434,income:0,expenseCount:3,incomeCount:0,wechatExpense:8934,alipayExpense:500},previous:{},categories:[],
    days:[{day:new Date(at).getDate(),direction:'EXPENSE',amount:1734},{day:new Date(yesterday).getDate(),direction:'EXPENSE',amount:7700}],
    dayChannels:[{day:new Date(at).getDate(),channel:'wechat',amount:1234},{day:new Date(at).getDate(),channel:'alipay',amount:500},{day:new Date(yesterday).getDate(),channel:'wechat',amount:7700}]};
   window.LedgerNative={snapshotView(m,query){return JSON.stringify({ok:true,records:rows,channels:{ocr:{enabled:false}},accounts:[],automatic:{applications:[]},monthlyBudgetCents:100000,ledgerView:{hasMore:false,summary,nextCursor:null,dataRevision:'1',viewKey:m+query}})},remember(){},setMonthlyBudget(){return JSON.stringify({ok:true,monthlyBudgetCents:100000})}};
  });
  const webRoot=process.env.LEDGER_WEB_ROOT||path.resolve(__dirname,'../app/src/main/assets/web');
  await page.goto(pathToFileURL(path.join(webRoot,'index.html')).href);
  await page.evaluate(()=>document.fonts.ready);
  await page.waitForFunction(()=>document.querySelector('.budget-daily').textContent.includes('日均可用'));
  const today=new Date(),daysLeft=new Date(today.getFullYear(),today.getMonth()+1,0).getDate()-today.getDate();
  const expectedText=`¥ ${Math.floor((100000-9434)/Math.max(1,daysLeft))/100}`;
  const dailyText=await page.locator('.budget-daily').textContent();
  assert.match(dailyText,/日均可用/,`daily label missing: ${dailyText}`);
  assert.ok(dailyText.includes(expectedText),`daily must be (1000-94.34)/${Math.max(1,daysLeft)} -> ${expectedText}, got: ${dailyText}`);
  assert.ok(!dailyText.includes('2748'),`daily must not repeat the old cents-as-yuan bug: ${dailyText}`);
  // Second line under each date header shows the per-channel split.
  const dayLines=await page.locator('.day-header .day-channels').allTextContents();
  assert.equal(dayLines.length,2,`each day with spending gets one channel line, got ${dayLines.length}: ${dayLines}`);
  assert.match(dayLines[0],/微信 ¥ 12\.34/);assert.match(dayLines[0],/支付宝 ¥ 5/);
  assert.match(dayLines[1],/微信 ¥ 77/);assert.match(dayLines[1],/支付宝 ¥ 0/);
  // The first line keeps date + total; nothing overlaps horizontally.
  assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth),true);
  const mainHeight=await page.locator('.day-header .date-line-main').first().evaluate(e=>e.getBoundingClientRect().height);
  const chanTop=await page.locator('.day-header .day-channels').first().evaluate(e=>e.getBoundingClientRect().top);
  assert.ok(chanTop>0,'channel line renders');
  assert.deepEqual(errors,[]);
  console.log(`PASS ${width}: daily allowance (1000-94.34)/${Math.max(1,daysLeft)} days and per-day channel lines`);
  await page.close();
 }}finally{await browser.close()}
})().catch(e=>{console.error(e);process.exitCode=1});
