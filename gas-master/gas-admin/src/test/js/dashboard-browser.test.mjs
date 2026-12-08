import {test,before,after} from 'node:test';
import assert from 'node:assert/strict';
import {readFile,mkdir} from 'node:fs/promises';
import {createServer} from 'node:http';
import {fileURLToPath,pathToFileURL} from 'node:url';
import {resolve,sep} from 'node:path';
import {createHash} from 'node:crypto';

// Real Thymeleaf output and shipped assets, fixture API responses. No login, SQL or live app writes.
const resources=fileURLToPath(new URL('../../main/resources/',import.meta.url));
const evidence=process.env.GAS_DASHBOARD_RENDER_DIR;
let server,browser,origin;
before(async()=>{
    assert.ok(evidence,'Run GasDashboardTemplateTest with GAS_DASHBOARD_RENDER_DIR first');
    assert.ok(process.env.PLAYWRIGHT_MODULE,'PLAYWRIGHT_MODULE is required');
    assert.equal(createHash('sha256').update(await readFile(resolve(resources,'templates/main.html'))).digest('hex'),await readFile(resolve(evidence,'source.sha256'),'utf8'));
    const {chromium}=await import(pathToFileURL(process.env.PLAYWRIGHT_MODULE).href);
    browser=await chromium.launch({headless:true});
    server=createServer(async(req,res)=>{
        let pathname=new URL(req.url,'http://localhost').pathname;
        if(pathname.startsWith('/test-app/'))pathname=pathname.slice('/test-app'.length);
        const file=['/main.html','/context.html'].includes(pathname)?resolve(evidence,'.'+pathname):resolve(resources,'static','.'+decodeURIComponent(pathname));
        if(!file.startsWith(resolve(evidence)+sep)&&!file.startsWith(resolve(resources,'static')+sep)){res.writeHead(403);return res.end();}
        try{res.setHeader('Content-Type',file.endsWith('.html')?'text/html; charset=utf-8':file.endsWith('.css')?'text/css':file.endsWith('.js')?'text/javascript':'application/octet-stream');res.end(await readFile(file));}
        catch{res.writeHead(404);res.end();}
    });
    await new Promise(r=>server.listen(0,'127.0.0.1',r));origin='http://127.0.0.1:'+server.address().port;
});
after(async()=>{await browser?.close();if(server)await new Promise(r=>server.close(r));});
function data(){return {
    allowed:{orders:true,payment:true,batch:true,inventory:true,receipt:true,shift:true},
    stations:[{id:'40',name:'东城加气站'},{id:'99',name:'西城加气站'}],begin:'2026-12-08',end:'2026-12-08',updatedAt:'2026-12-08T14:30:00',
    orders:{received:28650.5,refunded:360,completed:126,hasActivity:true,todos:{redeem:8,refunds:2},trend:Array.from({length:7},(_,i)=>({day:'2026-12-0'+(i+2),received:[18000,22500,19400,31000,24600,27000,28650.5][i],refunded:i*60}))},
    purchasePaid:18000,pendingReceipts:3,inventory:{page:1,total:2,rows:[
        {stationId:'40',stationName:'东城加气站',gasType:'CNG',unit:'m³',stock:8250,reserved:320,available:7930,threshold:1000,low:0},
        {stationId:'99',stationName:'西城加气站',gasType:'LNG',unit:'kg',stock:580,reserved:100,available:480,threshold:500,low:1}
    ]}
};}
async function open(t,handler,context=false){
    const page=await browser.newPage({viewport:{width:1366,height:900}});page.setDefaultTimeout(7000);t.after(()=>page.close());
    const errors=[];page.on('pageerror',e=>errors.push(e.message));t.after(()=>assert.deepEqual(errors,[]));
    const calls=[];
    await page.route('**/gas/dashboard?*',async route=>{
        assert.equal(route.request().method(),'GET');calls.push(new URL(route.request().url()));
        if(handler)return handler(route,calls);
        return route.fulfill({json:{code:0,data:data()}});
    });
    await page.goto(origin+(context?'/test-app/context.html':'/main.html'));
    await page.waitForFunction(()=>document.querySelector('#dashboard').getAttribute('aria-busy')==='false');
    return {page,calls};
}
test('metrics, graph, stock units and desktop/mobile layout',async t=>{
    const {page}=await open(t);
    assert.equal(await page.locator('#received').innerText(),'28,650.50');
    assert.equal(await page.locator('#sales-chart polyline').count(),2);
    assert.match(await page.locator('#inventory-rows').innerText(),/CNG \/ m³/);
    assert.match(await page.locator('#inventory-rows').innerText(),/LNG \/ kg/);
    assert.equal(await page.locator('.stock-low').innerText(),'库存预警');
    for(const [width,height,name] of [[1366,900,'desktop'],[1280,720,'compact'],[390,844,'mobile']]){
        await page.setViewportSize({width,height});
        assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth),name+' no horizontal page overflow');
        await page.screenshot({path:resolve(evidence,name+'.png'),fullPage:true});
    }
});
test('filters, trend switching and inventory pagination send bounded query parameters',async t=>{
    const {page,calls}=await open(t,async(route,calls)=>{const d=data();const pageNum=Number(calls.at(-1).searchParams.get('inventoryPage'));d.inventory.total=11;d.inventory.page=pageNum;return route.fulfill({json:{code:0,data:d}});});
    async function change(action){const response=page.waitForResponse(r=>r.url().includes('/gas/dashboard?'));await action();await (await response).finished();await page.waitForFunction(()=>document.querySelector('#dashboard').getAttribute('aria-busy')==='false');}
    await change(()=>page.selectOption('#station-filter','40'));assert.equal(calls.at(-1).searchParams.get('stationId'),'40');
    await change(()=>page.selectOption('#period-filter','MONTH'));assert.equal(calls.at(-1).searchParams.get('period'),'MONTH');
    await change(()=>page.click('[data-days="30"]'));assert.equal(calls.at(-1).searchParams.get('trendDays'),'30');
    await change(()=>page.click('#inventory-next'));assert.equal(calls.at(-1).searchParams.get('inventoryPage'),'2');
    await change(()=>page.selectOption('#station-filter','99'));assert.equal(calls.at(-1).searchParams.get('inventoryPage'),'1');
});
test('unauthorized modules disappear and server names are text, not markup',async t=>{
    const {page}=await open(t,route=>{const d=data();d.allowed={inventory:true};d.inventory.rows[0].stationName='<img src=x onerror=alert(1)>';return route.fulfill({json:{code:0,data:d}});});
    assert.equal(await page.locator('[data-module="orders"]:visible').count(),0);
    assert.equal(await page.locator('#inventory-rows img').count(),0);
    assert.match(await page.locator('#inventory-rows').innerText(),/<img/);
    assert.equal(await page.locator('.quick-links a:visible').count(),1);
});
test('empty states do not fabricate activity',async t=>{
    const {page}=await open(t,route=>{const d=data();d.orders.hasActivity=false;d.inventory={rows:[],total:0,page:1};return route.fulfill({json:{code:0,data:d}});});
    assert.equal(await page.locator('#sales-chart svg').count(),0);assert.match(await page.locator('#sales-chart').innerText(),/暂无收退款/);
    assert.equal(await page.locator('#inventory-rows').innerText(),'暂无库存记录');assert.ok(await page.locator('#inventory-next').isDisabled());
});
test('failure clears old figures and retry recovers; login HTML is not treated as zero',async t=>{
    let mode='ok';const {page}=await open(t,route=>mode==='ok'?route.fulfill({json:{code:0,data:data()}}):route.fulfill({status:200,contentType:'text/html',body:'<html>login</html>'}));
    mode='error';await page.click('#refresh-dashboard');await page.locator('#dashboard-error').waitFor();
    assert.ok(await page.locator('#dashboard-content').isHidden());
    mode='ok';await page.click('#refresh-dashboard');await page.locator('#dashboard-content').waitFor();assert.ok(await page.locator('#dashboard-error').isHidden());
});
test('late responses cannot overwrite a newer filter selection',async t=>{
    let release;const {page}=await open(t,async(route,calls)=>{const d=data();if(calls.length===2){await new Promise(r=>release=r);d.orders.received=1;}else if(calls.length>=3)d.orders.received=99;return route.fulfill({json:{code:0,data:d}});});
    await page.selectOption('#period-filter','WEEK');await page.waitForTimeout(60);await page.selectOption('#period-filter','MONTH');
    await page.waitForFunction(()=>document.querySelector('#received').textContent==='99.00');
    release();await page.waitForTimeout(150);assert.equal(await page.locator('#received').innerText(),'99.00');
});
test('context-prefixed URLs and management tab navigation',async t=>{
    const {page,calls}=await open(t,null,true);assert.equal(calls[0].pathname,'/test-app/gas/dashboard');
    assert.match(await page.locator('.quick-links [data-route="gas/order"]').getAttribute('href'),/^\/test-app\/gas\/order$/);
    // A real iframe provides the parent-tab API used by the management shell.
    await page.goto(origin+'/main.html');
    await page.evaluate(()=>{window.opened=[];window.createMenuItem=(url,title)=>window.opened.push({url,title});const frame=document.createElement('iframe');frame.src='/main.html';document.body.appendChild(frame);});
    const frame=page.frameLocator('iframe');await frame.locator('.quick-links [data-route="gas/order"]').click();
    assert.equal((await page.evaluate(()=>window.opened))[0].title,'销售订单');
});
test('no business grants show a concise empty state',async t=>{
    const {page}=await open(t,route=>route.fulfill({json:{code:0,data:{...data(),allowed:{},stations:[]}}}));
    assert.ok(await page.locator('#no-permissions').isVisible());assert.equal(await page.locator('[data-module]:visible').count(),0);
});

function pagedData(pageNum) {
    const d=data();d.inventory.page=pageNum;d.inventory.total=21;
    d.inventory.rows=Array.from({length:pageNum===3?1:10},(_,i)=>({...d.inventory.rows[0],stationName:'站点 '+((pageNum-1)*10+i+1)}));
    return d;
}
test('inventory paging preserves scroll while loading and on the final short page',async t=>{
    const {page}=await open(t,async(route,calls)=>{
        if(calls.length>1)await new Promise(r=>setTimeout(r,250));
        return route.fulfill({json:{code:0,data:pagedData(Number(new URL(route.request().url()).searchParams.get('inventoryPage')))}});
    });
    await page.setViewportSize({width:1280,height:720});await page.locator('#inventory-next').scrollIntoViewIfNeeded();
    const before=await page.evaluate(()=>scrollY);assert.ok(before>400);
    for(const target of [2,3]) {
        await page.click('#inventory-next');await page.locator('#inventory-status').waitFor();
        assert.ok(await page.locator('#dashboard-content').isVisible());
        assert.ok(Math.abs(await page.evaluate(()=>scrollY)-before)<20,'loading keeps scroll position');
        await page.waitForFunction(target=>document.querySelector('#inventory-page').textContent===target+' / 3'&&document.querySelector('#inventory-status').hidden,target);
        await page.waitForTimeout(60);
        assert.ok(Math.abs(await page.evaluate(()=>scrollY)-before)<20,'completed page keeps scroll position');
    }
    assert.equal(await page.locator('#inventory-rows tr').count(),1);
    assert.ok(await page.locator('#inventory-next').isDisabled());
});
test('inventory page failures hide stale rows and retry the same page without jumping',async t=>{
    let failed=true;
    const {page,calls}=await open(t,async(route,calls)=>{
        if(calls.length>1)await new Promise(r=>setTimeout(r,100));
        if(calls.length>1&&failed)return route.fulfill({status:503,json:{code:500}});
        return route.fulfill({json:{code:0,data:pagedData(Number(new URL(route.request().url()).searchParams.get('inventoryPage')))}});
    });
    await page.setViewportSize({width:1280,height:720});await page.locator('#inventory-next').scrollIntoViewIfNeeded();
    const before=await page.evaluate(()=>scrollY);
    await page.click('#inventory-next');await page.locator('#inventory-retry').waitFor();
    assert.ok(await page.locator('#dashboard-content').isVisible());assert.ok(await page.locator('#inventory-rows').isHidden());
    assert.ok(Math.abs(await page.evaluate(()=>scrollY)-before)<20);
    failed=false;
    // The retry is near the top of the table; scrolling to it is an intentional user action.
    await page.locator('#inventory-retry').scrollIntoViewIfNeeded();const retryScroll=await page.evaluate(()=>scrollY);
    await page.click('#inventory-retry');
    await page.waitForFunction(()=>document.querySelector('#inventory-page').textContent==='2 / 3'&&document.querySelector('#inventory-status').hidden);
    assert.equal(calls.at(-1).searchParams.get('inventoryPage'),'2');
    assert.ok(Math.abs(await page.evaluate(()=>scrollY)-retryScroll)<20);
    assert.ok(await page.locator('#inventory-rows').isVisible());
});
test('station filter wins over an older inventory page response and clears local loading',async t=>{
    let release;
    const {page}=await open(t,async(route,calls)=>{
        const params=new URL(route.request().url()).searchParams;
        if(params.get('inventoryPage')==='2')await new Promise(r=>release=r);
        const d=pagedData(Number(params.get('inventoryPage')));
        d.inventory.rows[0].stationName=params.get('stationId')==='99'?'新站点':'旧站点';
        return route.fulfill({json:{code:0,data:d}});
    });
    await page.click('#inventory-next');await page.locator('#inventory-status').waitFor();
    await page.selectOption('#station-filter','99');
    await page.waitForFunction(()=>document.querySelector('#inventory-rows').textContent.includes('新站点'));
    release();await page.waitForTimeout(100);
    assert.match(await page.locator('#inventory-rows').innerText(),/新站点/);
    assert.equal(await page.locator('#inventory-page').innerText(),'1 / 3');
    assert.ok(await page.locator('#inventory-status').isHidden());
    assert.equal(await page.locator('.inventory-scroll').evaluate(el=>el.style.minHeight),'');
});
