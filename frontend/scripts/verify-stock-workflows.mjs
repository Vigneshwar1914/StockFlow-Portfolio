// Run after npm run build. All API requests terminate at this synthetic loopback server.
import assert from 'node:assert/strict';
import http from 'node:http';
import { spawn } from 'node:child_process';
import { mkdtemp, readFile, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { setTimeout as delay } from 'node:timers/promises';

const dist = fileURLToPath(new URL('../dist/frontend/browser/', import.meta.url));
const profile = await mkdtemp(path.join(tmpdir(), 'stockflow-browser-'));
const product = {id:'p', name:'Test cable', sku:'TEST-CABLE', baseUnitCode:'EA'};
const line = {id:'line-a', productId:'p', requestedQuantity:'8', dispatchedQuantity:'6', receivedQuantity:'2', cancelledQuantity:'0'};
const transfer = {id:'transfer-a',transferNumber:'TR-101',sourceWarehouseId:'a',destinationWarehouseId:'b',status:'IN_TRANSIT',makerId:'maker',lines:[line]};
const page = content => ({content,totalElements:content.length,totalPages:1,page:0,size:25});
const warehouses = ['a','b'].map(id=>({id,name:'Warehouse '+id,warehouseCode:id.toUpperCase(),type:'DISTRIBUTION_CENTER',lifecycleStatus:'ACTIVE',allowOutgoingTransfers:true,allowIncomingTransfers:true}));
const fixtures = {
  '/api/auth/csrf':{headerName:'X-XSRF-TOKEN',token:'fixture'}, '/api/auth/refresh':{accessToken:'fixture'},
  '/api/employees/me':{id:'manager',firstName:'Test',lastName:'Manager',email:'test@example.invalid',roles:[{role:'SUPER_ADMIN',warehouseId:null}],globalCapabilities:['CATEGORY_MANAGE','PRODUCT_MANAGE','BARCODE_CONVERSION_MANAGE','SELLING_PRICE_READ','SELLING_PRICE_MANAGE','PURCHASE_COST_READ','PURCHASE_COST_MANAGE','SUPPLIER_MANAGE','CATALOGUE_READ','COMMERCIAL_READ','CUSTOMER_MANAGE']},
  '/api/warehouses':page(warehouses), '/api/warehouse-transfers/transfer-a':transfer,
  '/api/products/p':product, '/api/warehouse-transfers':page([transfer]),
  '/api/inventory/adjustments':page([]), '/api/inventory/opening-stock':page([])
};
fixtures['/api/settings/organization']={organizationName:'Synthetic distributor',timeZone:'UTC',version:1};
fixtures['/api/settings/preferences/me']={colorScheme:'LIGHT',localeCode:'en-IN',version:1};
fixtures['/api/dashboard']={activeProducts:14,inventoryValuation:'125000.00',lowStockProducts:2,outOfStockProducts:1,pendingPurchaseOrders:3,pendingSalesOrders:2,pendingApprovals:1,pendingTransfers:1,
  monthlyPurchases:[{month:'2026-07',total:'12000.00'},{month:'2026-08',total:'18000.00'},{month:'2026-09',total:'9000.00'},{month:'2026-10',total:'21000.00'},{month:'2026-11',total:'16000.00'},{month:'2026-12',total:'24000.00'}],
  monthlySales:[{month:'2026-07',total:'15000.00'},{month:'2026-08',total:'19000.00'},{month:'2026-09',total:'11000.00'},{month:'2026-10',total:'23000.00'},{month:'2026-11',total:'17000.00'},{month:'2026-12',total:'27000.00'}],
  warehouseValuations:[{warehouseId:'a',warehouseName:'Pune Distribution Centre',inventoryValuation:'125000.00'}],recentActivity:[]};
fixtures['/api/alerts']={content:[],page:0,size:6,totalElements:0,totalPages:0};
const events=['STOCK_RECEIVED','ORDER_SUBMITTED'].map((action,i)=>({action,id:'evt'+i,resourceType:'INVENTORY',actorId:null,occurredAt:'2026-12-09T00:00:00Z',authorizationContext:'SYSTEM',reason:'SUCCESS'}));
const balance={mappingId:'m',productId:'p',warehouseId:'a',mappingStatus:'ENABLED',productName:product.name,productSku:product.sku,baseUnitCode:'EA',
  sellableQuantity:'0',physicalQuantity:'0',availableQuantity:'0',damagedQuantity:'0',quarantinedQuantity:'0',valuationStatus:'UNVALUED',balanceVersion:9};
fixtures['/api/product-warehouse-mappings/m']={id:'m',productId:'p'};
fixtures['/api/inventory/balances']=page([balance]);
const po={id:'po',orderNumber:'PO-1',warehouseId:'a',supplierName:'Fixture supplier',createdBy:'other',status:'DRAFT',version:2,lines:[{id:'pol',productName:'Test cable',sku:'TEST-CABLE',quantity:'3',outstandingQuantity:'3'}]};
const sale={id:'sale',orderNumber:'SO-1',warehouseId:'a',customerId:'cust',status:'CONFIRMED',lines:[{id:'sol',quantity:'3',dispatchedQuantity:'0',unitCode:'EA',productName:'Test cable',sku:'TEST-CABLE'}]};
Object.assign(fixtures,{'/api/purchase-orders/po':po,'/api/sales-orders/sale':sale,'/api/warehouses/a':warehouses[0]});
const requests=new Map();
let posted;
let guest=false;
const server = http.createServer(async(req,res)=>{
  const url = new URL(req.url,'http://localhost').pathname;
  if(url.startsWith('/api/')){
    const params=new URL(req.url,origin).searchParams;
    if(url==='/api/inventory/adjustments'&&req.method==='GET')requests.set('adjustment-filter',Object.fromEntries(params.entries()));
    if(['/api/purchase-orders/po/submit','/api/purchase-orders/po/decision','/api/goods-receipts','/api/sales-orders/sale/dispatches'].includes(url)&&req.method==='POST'){
      let data='';for await(const chunk of req)data+=chunk;const body=JSON.parse(data);requests.set(url,body);
      if(url.endsWith('/submit'))po.status='PENDING_APPROVAL';
      if(url.endsWith('/decision'))po.status=body.outcome;
      const record=url==='/api/goods-receipts'?{...body,id:'receipt',receiptNumber:'GR-1'}:url.endsWith('dispatches')?{id:'dispatch',dispatchNumber:'DIS-1'}:po;
      if(url==='/api/goods-receipts')fixtures[url+'/receipt']=record;
      res.writeHead(200,{'Content-Type':'application/json'});res.end(JSON.stringify(record));return;
    }
    if(['/api/inventory/opening-stock','/api/inventory/adjustments','/api/warehouse-transfers/transfer-a/dispatches'].includes(url)&&req.method==='POST'){
      let data='';for await(const chunk of req)data+=chunk;
      const body=JSON.parse(data);requests.set(url,body);
      const record={...body,id:'fixture-request',makerId:'manager',status:'PENDING',version:0};
      fixtures[url+'/fixture-request']=record;
      res.writeHead(201,{'Content-Type':'application/json'});res.end(JSON.stringify(record));return;
    }
    if(url==='/api/settings/organization' && req.method==='PUT'){
      let data='';for await(const chunk of req)data+=chunk;
      const update=JSON.parse(data);assert.equal(update.expectedVersion,fixtures[url].version);assert.ok(update.reason.trim());
      fixtures[url]={organizationName:update.organizationName,timeZone:update.timeZone,version:update.expectedVersion+1};
    }
    if(url==='/api/audit')fixtures[url]=page(events.filter(e=>e.action.includes(params.get('action')??'')));
    if(url.startsWith('/api/reports/')){
      if(url.endsWith('/export')){
        const format=params.get('format');
        res.writeHead(200,{'Content-Type':format==='pdf'?'application/pdf':'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet','Content-Disposition':'attachment; filename="fixture.'+format+'"'});
        res.end('Synthetic download transport');return;
      }
      fixtures[url]={...page([{sku:'TEST-CABLE'}]),report:url.split('/').pop(),headers:['sku']};
    }
    if(url==='/api/warehouse-transfers/transfer-a/receipts' && req.method==='POST'){
      let data='';for await(const chunk of req)data+=chunk;posted=JSON.parse(data);
    }
    const receipt=url==='/api/warehouse-transfers/transfer-a/receipts';
    const status=guest&&url==='/api/auth/refresh'?401:fixtures[url]||receipt?200:503;
    res.writeHead(status,{'Content-Type':'application/json'});res.end(JSON.stringify(fixtures[url]??(receipt?transfer:{detail:'Synthetic unavailable response'})));return;
  }
  const file=path.extname(url)?path.basename(url):'index.html';
  try{
    const body=await readFile(path.join(dist,file));
    res.writeHead(200,{'Content-Type':({'.js':'text/javascript','.css':'text/css','.html':'text/html'})[path.extname(file)]??'application/octet-stream'});res.end(body);
  }catch{res.writeHead(404);res.end();}
});
await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));
const origin='http://127.0.0.1:'+server.address().port;
const edge=spawn(process.env.STOCKFLOW_BROWSER??'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',[
  '--headless','--disable-gpu','--disable-background-networking','--no-first-run','--no-default-browser-check',
  '--remote-debugging-port=0','--user-data-dir='+profile,'about:blank'
],{windowsHide:true,stdio:'ignore'});
const waitFor=async(fn,label)=>{
  for(let i=0;i<120;i++){const result=await fn();if(result)return result;await delay(100);}
  throw Error('Timed out waiting for '+label);
};
let socket;
try{
  const port=await waitFor(async()=>{try{return (await readFile(path.join(profile,'DevToolsActivePort'),'utf8')).split(/\r?\n/)[0];}catch{return null;}},'Edge');
  const targets=await (await fetch('http://127.0.0.1:'+port+'/json/list')).json();
  socket=new WebSocket(targets.find(t=>t.type==='page').webSocketDebuggerUrl);
  await new Promise(resolve=>socket.addEventListener('open',resolve,{once:true}));
  const pending=new Map(),browserErrors=[],failedNetwork=[],fixtureHttpErrors=[];let id=0;
  socket.onmessage=event=>{const msg=JSON.parse(event.data);const reply=pending.get(msg.id);if(reply){pending.delete(msg.id);msg.error?reply.reject(Error(msg.error.message)):reply.resolve(msg.result);return;}if(msg.method==='Runtime.exceptionThrown')browserErrors.push(msg.params.exceptionDetails.exception?.description??msg.params.exceptionDetails.text);if(msg.method==='Runtime.consoleAPICalled'&&msg.params.type==='error')browserErrors.push(msg.params.args.map(arg=>arg.value??arg.description??'').join(' '));if(msg.method==='Network.loadingFailed'&&msg.params.errorText!=='net::ERR_ABORTED')failedNetwork.push(msg.params.errorText);if(msg.method==='Network.responseReceived'&&msg.params.response.status>=400)fixtureHttpErrors.push({status:msg.params.response.status,url:msg.params.response.url});};
  function command(method,params={}){return new Promise((resolve,reject)=>{pending.set(++id,{resolve,reject});socket.send(JSON.stringify({id,method,params}));});}
  async function evaluate(expression){const r=await command('Runtime.evaluate',{expression,returnByValue:true});if(r.exceptionDetails)throw Error(r.exceptionDetails.exception?.description??r.exceptionDetails.text);return r.result.value;}
  await command('Runtime.enable');await command('Network.enable');
  const click=text=>evaluate(`[...document.querySelectorAll('button')].find(b=>b.textContent.trim()===${JSON.stringify(text)})?.click()`);
  const until=expression=>waitFor(()=>evaluate(expression),expression);
  async function verifyHeaderGeometry(route,headerSelector,actionSelector,readyExpression,label){
    await command('Page.navigate',{url:origin+route});
    await until(readyExpression);
    for(const width of [320,390,768,1024,1440]){
      await command('Emulation.setDeviceMetricsOverride',{width,height:900,deviceScaleFactor:1,mobile:false});
      await delay(80);
      const geometry=await evaluate(`(()=>{const h=document.querySelector(${JSON.stringify(headerSelector)}),title=h?.firstElementChild?.getBoundingClientRect(),b=h?.querySelector(':scope > app-context-back-button .context-back-button'),br=b?.getBoundingClientRect(),actions=h?.querySelector(${JSON.stringify(actionSelector)}),ar=actions?.getBoundingClientRect(),hr=h?.getBoundingClientRect();return {titleTop:title?.top,backTop:br?.top,backBottom:br?.bottom,backRight:br?.right,headerRight:hr?.right,actionTop:ar?.top,hasActions:!!actions,actionsContainsBack:!!actions?.contains(b),overflow:document.documentElement.scrollWidth>innerWidth}})()`);
      assert.ok(geometry.titleTop!==undefined&&geometry.backTop!==undefined,label+' missing title or Back at '+width+'px: '+JSON.stringify(geometry));
      assert.ok(Math.abs(geometry.titleTop-geometry.backTop)<=2,label+' Back is not top-aligned with heading at '+width+'px: '+JSON.stringify(geometry));
      assert.ok(Math.abs(geometry.headerRight-geometry.backRight)<=2,label+' Back is not at header top-right at '+width+'px: '+JSON.stringify(geometry));
      assert.equal(geometry.hasActions,true,label+' missing operational action row at '+width+'px');
      assert.equal(geometry.actionsContainsBack,false,label+' groups Back with operational actions at '+width+'px');
      assert.ok(geometry.actionTop>=geometry.backBottom+8,label+' action row is not below Back at '+width+'px: '+JSON.stringify(geometry));
      assert.equal(geometry.overflow,false,label+' horizontal overflow at '+width+'px');
      console.log(label+' '+width+'px header geometry '+JSON.stringify(geometry));
    }
  }
  if(!process.env.STOCKFLOW_BACK_FOCUS){
  await command('Page.navigate',{url:origin+'/dashboard'});
  await until('document.querySelector(".chart-area canvas")');
  for(const width of [320,390,768,1024,1440]){
    await command('Emulation.setDeviceMetricsOverride',{width,height:900,deviceScaleFactor:1,mobile:false});
    await waitFor(()=>evaluate('document.documentElement.scrollWidth<=innerWidth'),'dashboard layout at '+width+'px');
    const overflow=await evaluate('document.documentElement.scrollWidth>innerWidth');
    const offenders=overflow?await evaluate("[...document.querySelectorAll('body *')].filter(e=>e.getBoundingClientRect().right>innerWidth+1 && getComputedStyle(e).position!=='fixed').slice(-12).map(e=>e.tagName+'.'+String(e.className)+' '+Math.round(e.getBoundingClientRect().left)+'..'+Math.round(e.getBoundingClientRect().right)+' '+getComputedStyle(e).display).join(' | ')"):'';
    assert.equal(overflow,false,'dashboard overflow '+width+'px '+offenders);
    assert.ok(await evaluate('(()=>{const r=document.querySelector(".chart-area canvas").getBoundingClientRect();return r.width>0&&r.height>0})()'),'monthly chart has no rendered size at '+width+'px');
    assert.equal(await evaluate('/\\{\\{[^}]+\\}\\}/.test(document.body.innerText)'),false,'raw template expression on dashboard at '+width+'px');
    console.log(width+'px: dashboard chart canvas rendered without page overflow.');
  }
  await command('Page.navigate',{url:origin+'/stock-adjustments?warehouseId=a&status=PENDING'});
  await until('document.querySelector(".filters label:nth-of-type(2) select option[value=PENDING]")');
  await waitFor(()=>requests.has('adjustment-filter'),'stock adjustment status filter');
  assert.equal(await evaluate('document.querySelector(".filters label:nth-of-type(2) select").value'),'PENDING');
  assert.equal(await evaluate('document.querySelector(".filters label:nth-of-type(2) select option:checked").textContent'),'Pending Approval');
  assert.deepEqual(requests.get('adjustment-filter'),{warehouseId:'a',status:'PENDING',page:'0',size:'25'});
  console.log('Stock adjustments map Pending Approval to the backend PENDING status and selected warehouse.');
  await verifyHeaderGeometry('/warehouses/a','app-warehouse-page .sf-contextual-page-header','.sf-page-header-actions','document.querySelector("app-warehouse-page .sf-page-header-actions button")','Warehouse details');
  await verifyHeaderGeometry('/inventory/m?warehouseId=a','app-inventory-page .sf-contextual-page-header','.sf-page-header-actions','document.querySelector("app-inventory-page .summary")','Stock details');
  assert.equal(await evaluate('!!document.querySelector("app-inventory-page .overview-link")'),false,'Stock overview duplicates Back to inventory');
  await verifyHeaderGeometry('/purchase-orders/po','app-procurement-page .sf-contextual-page-header','.sf-page-header-actions','document.querySelector("app-procurement-page .sf-page-header-actions button")','Purchase order details');
  for(const width of [320,390,768,1024,1440]){
    await command('Emulation.setDeviceMetricsOverride',{width,height:900,deviceScaleFactor:1,mobile:false});
    for(const [route,title] of [['/stock-adjustments/new','Create stock adjustment'],['/stock-adjustments/opening/new','Create opening stock request'],['/warehouse-transfers/transfer-a','Transfer details']]){
      await command('Page.navigate',{url:origin+route});
      await until('document.querySelector("h1")?.textContent.trim()==='+JSON.stringify(title));
      assert.equal(await evaluate('document.documentElement.scrollWidth<=innerWidth'),true,route+' overflows at '+width);
      assert.ok(await evaluate('document.querySelector(".context-back-button")?.href'),route+' return link');
      if(route.endsWith('new')){
        assert.equal(await evaluate('document.querySelectorAll(".form-panel form").length'),1);
        await evaluate('document.querySelector(".form-panel form button.primary").click()');
        await until('document.querySelector("[role=alert]")?.textContent.includes("warehouse")');
      }
    }
    await until('document.body.textContent.includes("Record receipt")');
    await click('Record receipt');
    await until('document.querySelector("[role=dialog] input")');
    assert.equal(await evaluate('document.documentElement.scrollWidth<=innerWidth'),true,'receipt overflow '+width);
    assert.match(await evaluate('document.querySelector("[role=dialog]").textContent'),/In transit 4/);
    await click('Cancel');
    await until('!document.querySelector("[role=dialog]")');
    console.log(width+'px: two independent request forms, empty submission feedback, transfer details and receipt cancellation');
  }
  await click('Record receipt');
  await until('document.querySelector("[role=dialog] input")');
  const fill=(selector,value)=>evaluate(`(()=>{const field=document.querySelector(${JSON.stringify(selector)});field.value=${JSON.stringify(value)};field.dispatchEvent(new Event('input',{bubbles:true}));})()`);
  await fill('[role=dialog] textarea','Synthetic receipt');
  await fill('[role=dialog] input','5');await click('Receive');
  await until('document.querySelector("[role=dialog] [role=alert]")?.textContent.includes("up to 4")');
  assert.equal(posted,undefined);
  await fill('[role=dialog] input','1.5');await click('Receive');
  await waitFor(()=>posted,'synthetic receipt');
  assert.deepEqual(posted.lines,[{transferLineId:'line-a',quantity:'1.5'}]);
  console.log('Receipt rejects excess quantity and posts the selected line and partial quantity.');
  await until('document.body.textContent.includes("Receive TR-101 completed.")');
  await click('Record dispatch');await until('document.querySelector("[role=dialog] input")');
  await fill('[role=dialog] input','2');await fill('[role=dialog] textarea','Fixture dispatch');await click('Dispatch');
  await waitFor(()=>requests.has('/api/warehouse-transfers/transfer-a/dispatches'),'dispatch');
  assert.deepEqual(requests.get('/api/warehouse-transfers/transfer-a/dispatches').lines,[{transferLineId:'line-a',quantity:'2'}]);
  for(const opening of [false,true]){
    const route=opening?'/stock-adjustments/opening/new':'/stock-adjustments/new';
    const api=opening?'/api/inventory/opening-stock':'/api/inventory/adjustments';
    await command('Page.navigate',{url:origin+route+'?warehouseId=a'});
    const mapping='select[formcontrolname=mappingId]';
    await until('document.querySelector("select[formcontrolname=mappingId] option[value=m]")');
    const search='input[aria-label="Search eligible products by name or SKU"]';
    if(opening){
      assert.equal(await evaluate('Boolean(document.querySelector('+JSON.stringify(search)+'))'),true,'opening stock eligible-product search');
      await fill(search,'not eligible');
      await until('!document.querySelector("select[formcontrolname=mappingId] option[value=m]")');
      await fill(search,'Test cable');
      await until('document.querySelector("select[formcontrolname=mappingId] option[value=m]")');
    }
    await evaluate('(()=>{const el=document.querySelector("'+mapping+'");el.value="m";el.dispatchEvent(new Event("change",{bubbles:true}));})()');
    if(opening){
      assert.ok((await evaluate('document.querySelector("input[formcontrolname=quantity]").closest("label").textContent')).includes('Quantity (EA) *'));
      assert.ok((await evaluate('document.querySelector("input[formcontrolname=unitCost]").closest("label").textContent')).includes('Initial unit cost (INR)'));
      for(const width of [320,390,768,1024,1440]){
        await command('Emulation.setDeviceMetricsOverride',{width,height:900,deviceScaleFactor:1,mobile:false});
        await waitFor(()=>evaluate('document.documentElement.scrollWidth<=innerWidth'),'populated opening stock form at '+width+'px');
        assert.ok(await evaluate('document.querySelector('+JSON.stringify(search)+').getBoundingClientRect().width>0'),'opening stock search is not visible at '+width+'px');
      }
    }
    await fill(opening?'input[formcontrolname=quantity]':'input[formcontrolname=sellableDelta]','3');
    await until('document.querySelector("input[formcontrolname=unitCost]")');
    await fill('input[formcontrolname=unitCost]','12.50');await fill('textarea[formcontrolname=reason]','Fixture request');
    await click(opening?'Submit opening stock for approval':'Submit for approval');
    await waitFor(()=>requests.has(api),'stock request');
    assert.equal(requests.get(api).mappingId,'m');assert.equal(requests.get(api).expectedBalanceVersion,9);
    await until('location.pathname.endsWith("/fixture-request")');
  }
  console.log('Verified synthetic dispatch and both stock request submissions with their selected mapping and balance version.');
  await command('Page.navigate',{url:origin+'/purchase-orders/po'});
  await until('document.body.textContent.includes("Submit for approval")');
  for(const [trigger,confirm,endpoint] of [['Submit for approval','Submit','submit'],['Approve','Approve','decision']]){
    await click(trigger);await until('document.querySelector("[role=dialog] textarea")');
    await fill('[role=dialog] textarea','Fixture '+confirm);
    await evaluate('document.querySelector("[role=dialog] button[type=submit]").click()');
    await waitFor(()=>requests.has('/api/purchase-orders/po/'+endpoint),confirm+' purchase order');
    await until('!document.querySelector("[role=dialog]")');
  }
  await command('Page.navigate',{url:origin+'/goods-receipts/new?purchaseOrderId=po'});
  await until('document.querySelector("[formcontrolname=deliveredQuantity]")');
  await fill('[formcontrolname=deliveredQuantity]','1');await fill('[formcontrolname=acceptedQuantity]','1');
  await fill('[formcontrolname=reason]','Fixture delivery');
  await evaluate('document.querySelector("form.form-layout").requestSubmit()');
  await waitFor(()=>requests.has('/api/goods-receipts'),'goods receipt');
  assert.equal(requests.get('/api/goods-receipts').lines[0].purchaseOrderLineId,'pol');
  await command('Page.navigate',{url:origin+'/sales-orders/sale/dispatch'});
  await until('document.querySelector(".dispatch-row input")');
  await fill('.dispatch-row input','1');await fill('.action-box input[formcontrolname=reason]','Fixture dispatch');
  await click('Confirm dispatch');await waitFor(()=>requests.has('/api/sales-orders/sale/dispatches'),'sales dispatch');
  assert.equal(requests.get('/api/sales-orders/sale/dispatches').lines[0].orderLineId,'sol');
  console.log('Verified purchase order submission and independent approval controls, goods receipt creation and partial sales dispatch.');
  await command('Page.navigate',{url:origin+'/settings'});
  await until('document.querySelector("input[name=orgName]")');
  await fill('input[name=orgName]','Fixture distribution');
  await fill('input[name=timeZone]','Asia/Kolkata');
  await fill('textarea[name=reason]','Browser verification');
  await click('Review update');await until('document.body.textContent.includes("Current organization: Synthetic distributor")');
  await click('Confirm update');await until('document.body.textContent.includes("Organization settings saved.")');
  await command('Page.reload');await until('document.querySelector("input[name=orgName]")?.value==="Fixture distribution"');
  await command('Page.navigate',{url:origin+'/audit'});await until('document.querySelectorAll("tbody tr").length===2');
  await fill('input[name=action]','STOCK');await click('Apply filters');await until('document.querySelectorAll("tbody tr").length===1');
  await click('View details');await until('document.querySelector(".technical-details")');await evaluate('document.querySelector(".technical-details summary").click()');
  assert.ok(await evaluate('document.querySelector(".technical-details").open'));
  await command('Page.navigate',{url:origin+'/reports'});
  for(let i=0;i<8;i++){
    await until('document.querySelectorAll(".report-card button").length===8');
    await evaluate('document.querySelectorAll(".report-card button")['+i+'].click()');
    await click('Preview report');await until('document.querySelector(".preview-toolbar")');
    for(const format of ['PDF','XLSX']){
      await click('Export '+format);await click('Confirm export');
      await until('document.body.textContent.includes("Download initiated: fixture.'+format.toLowerCase()+'")');
    }
    await evaluate('document.querySelector(".context-back-button").click()');
  }
  console.log('Verified synthetic settings persistence, audit filtering and disclosure, and first preview and both download actions for eight reports.');
  }
  const source=await readFile(new URL('../src/app/app.routes.ts',import.meta.url),'utf8');
  const routes=[...source.matchAll(/path: '([^']+)'.*?loadComponent:.*?data: /g)].map(match=>'/'+match[1].replace(':id','fixture-id'));
  const issues=[];
  for(const route of routes){
    guest=route.startsWith('/auth/');
    await command('Page.navigate',{url:origin+route+(route==='/auth/reset-password'?'?token=synthetic':'')});
    try{
      await until('document.querySelector("app-root router-outlet + :not(app-shell), app-shell router-outlet + *")');
      const current=await evaluate('location.pathname');
      if(current!==route)throw Error('redirected to '+current);
      const leaked=await evaluate('document.body.innerText.match(/\\{\\{[^}]+\\}\\}/g)?.slice(0,5).join(" | ")??""');
      if(leaked)issues.push(route+' displays braces: '+leaked);
      const nested=route==='/supplier-offers'||/^\/(products|categories|suppliers|purchase-orders|goods-receipts|customers|sales-orders|warehouses|inventory|warehouse-transfers|stock-adjustments|employees)\/.+/.test(route);
      for(const width of [320,390,768,1024,1440]){
        await command('Emulation.setDeviceMetricsOverride',{width,height:900,deviceScaleFactor:1,mobile:false});
        await delay(100);
        const layout=await evaluate('({width:innerWidth,scroll:document.documentElement.scrollWidth,offenders:[...document.querySelectorAll("body *")].filter(e=>e.getBoundingClientRect().right>innerWidth+1&&getComputedStyle(e).position!=="fixed").slice(-8).map(e=>e.tagName+"."+String(e.className)+" "+Math.round(e.getBoundingClientRect().left)+".."+Math.round(e.getBoundingClientRect().right))})');
        if(layout.scroll>layout.width)issues.push(route+' at '+width+'px overflow '+JSON.stringify(layout.offenders));
        const extra=await evaluate('document.documentElement.scrollWidth-innerWidth');
        if(extra>1)issues.push(route+' at '+width+'px overflows by '+extra+'px '+await evaluate("[...document.querySelectorAll('body *')].filter(e=>e.getBoundingClientRect().right>innerWidth+1 && getComputedStyle(e).position!=='fixed').slice(-8).map(e=>e.tagName+'.'+e.className).join(' ')"));
        const controlState=await evaluate(`(()=>{const buttons=[...document.querySelectorAll('.context-back-button')];if(!${nested})return {count:buttons.length};if(buttons.length!==1)return {count:buttons.length};const b=buttons[0],h=b.closest('header,.heading,.page-heading,.page-head,.detail-heading'),r=b.getBoundingClientRect(),hr=h?.getBoundingClientRect();return {count:buttons.length,heading:!!h,icon:!!b.querySelector('.material-symbols-outlined,svg'),text:b.textContent.trim(),href:new URL(b.href).pathname,right:!!hr&&r.right>=hr.right-190,visible:r.width>0&&r.height>0&&r.left>=0&&r.right<=innerWidth};})()`);
        if(controlState.count!==(nested?1:0)|| (nested&&(!controlState.heading||controlState.icon||!controlState.right||!controlState.visible)))issues.push(route+' at '+width+'px Back control '+JSON.stringify(controlState));
        if(nested){const segments=route.split('/').filter(Boolean);const expected=segments[0]==='employees'&&segments[2]==='access'?'/employees/'+segments[1]:(segments[0]==='supplier-offers'?'/suppliers':'/'+segments[0]);if(controlState.href!==expected||!controlState.text.startsWith('Back to '))issues.push(route+' Back target/label '+JSON.stringify(controlState));}
      }
    }catch(error){issues.push(route+' '+error.message);}
  }
  await command('Page.navigate',{url:origin+'/reports'});
  await until('document.querySelector(".report-card button")');
  await evaluate('document.querySelector(".report-card button").click()');
  await until('document.querySelector(".workspace-grid")');
  for(const width of [320,390,768,1024,1440]){
    await command('Emulation.setDeviceMetricsOverride',{width,height:900,deviceScaleFactor:1,mobile:false});
    const reportBack=await evaluate('(()=>{const b=document.querySelectorAll(".context-back-button"),x=b[0],h=x?.closest("header"),r=x?.getBoundingClientRect(),hr=h?.getBoundingClientRect();return {count:b.length,text:x?.textContent.trim(),icon:!!x?.querySelector(".material-symbols-outlined,svg"),right:!!hr&&r.right>=hr.right-190,overflow:document.documentElement.scrollWidth>innerWidth};})()');
    if(reportBack.count!==1||reportBack.text!=='Back to reports'||reportBack.icon||!reportBack.right||reportBack.overflow)issues.push('/reports configuration at '+width+'px Back control '+JSON.stringify(reportBack));
  }
  await evaluate('document.querySelector(".context-back-button").click()');
  await until('document.querySelector(".report-card")');
  console.log(routes.length+' route entries exercised at five widths with synthetic session and unavailable-data responses.');
  console.log(`Browser diagnostics: ${browserErrors.length} console/runtime errors, ${failedNetwork.length} failed requests, ${fixtureHttpErrors.length} fixture HTTP responses >=400.`);
  if(browserErrors.length||failedNetwork.length)throw Error('Browser diagnostics failed: '+JSON.stringify({browserErrors,failedNetwork,fixtureHttpErrors}));
  if(issues.length)throw Error(issues.join('\n'));
} finally {
  socket?.close(); edge.kill();
  server.closeAllConnections();server.close();
  await rm(profile,{recursive:true,force:true,maxRetries:5,retryDelay:300}).catch(()=>{});
}
