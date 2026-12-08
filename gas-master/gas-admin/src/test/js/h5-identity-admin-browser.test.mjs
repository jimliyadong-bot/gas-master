import {test,before,after} from 'node:test';
import assert from 'node:assert/strict';
import {readFile,mkdir} from 'node:fs/promises';
import {createServer} from 'node:http';
import {resolve,sep} from 'node:path';
import {fileURLToPath,pathToFileURL} from 'node:url';
import {tmpdir} from 'node:os';
import {createHash} from 'node:crypto';
const resources=fileURLToPath(new URL('../../main/resources/',import.meta.url));
const evidence=resolve(tmpdir(),'gas-h5-identity-u2','rendered');
let browser,server,origin;
before(async()=>{
  assert.ok(process.env.PLAYWRIGHT_MODULE,'PLAYWRIGHT_MODULE is required');
  const source=await readFile(resolve(resources,'templates/gas/h5User/list.html'),'utf8');
  assert.equal(createHash('sha256').update(source).digest('hex'),await readFile(resolve(evidence,'source.sha256'),'utf8'),'rendered source drift');
  const {chromium}=await import(pathToFileURL(process.env.PLAYWRIGHT_MODULE).href);
  browser=await chromium.launch({headless:true});
  server=createServer(async(req,res)=>{
    let pathname=new URL(req.url,'http://127.0.0.1').pathname;
    if(pathname.startsWith('/u2/'))pathname=pathname.slice(3);
    let file;
    if(['/admin.html','/list-only.html','/no-token.html'].includes(pathname))file=resolve(evidence,'.'+pathname);
    else {
      file=resolve(resources,'static','.'+decodeURIComponent(pathname));
      if(!file.startsWith(resolve(resources,'static')+sep)){res.writeHead(403);res.end();return;}
    }
    try {
      res.setHeader('Content-Type',file.endsWith('.html')?'text/html; charset=utf-8':file.endsWith('.js')?'text/javascript; charset=utf-8':file.endsWith('.css')?'text/css':'application/octet-stream');
      res.end(await readFile(file));
    }catch{res.writeHead(404);res.end();}
  });
  await new Promise(r=>server.listen(0,'127.0.0.1',r));origin='http://127.0.0.1:'+server.address().port;
});
after(async()=>{await browser?.close();if(server)await new Promise(r=>server.close(r));});
const user={memberId:'9007199254740995',nickname:'<img src=x onerror=alert(1)>',phone:'139****0071',phoneVerified:true,status:'0',version:'2',bindingId:'7',stationId:'1',stationName:'站点A',role:'STAFF'};
async function open(t,html='admin.html',change){
  const page=await browser.newPage({viewport:{width:1280,height:900}});
  t.after(()=>page.close());
  const errors=[];page.on('pageerror',e=>errors.push(e.message));t.after(()=>assert.deepEqual(errors,[]));
  const calls=[];
  await page.route('**/gas/h5User/**',async route=>{
    const request=route.request();const path=new URL(request.url()).pathname;
    calls.push({path,body:request.postData(),headers:request.headers()});
    if(path.endsWith('/change') && change){await change(route,calls);return;}
    let data;
    if(path.endsWith('/list'))data={code:0,total:1,rows:[user]};
    else if(path.endsWith('/stations'))data={code:0,data:[{stationId:'1',stationName:'站点A'},{stationId:'2',stationName:'站点B'}]};
    else if(path.endsWith('/audit'))data={code:0,data:[]};
    else data={code:0,data:{user,activeShifts:0,orderCount:2,couponCount:1,openConsumerOrders:1}};
    await route.fulfill({json:data});
  });
  await page.goto(origin+'/'+html);
  return {page,calls};
}
async function selectDisable(page){
  await page.getByRole('button',{name:'详情',exact:true}).click();
  await page.locator('#action').selectOption('DISABLE');
  await page.locator('#reason').fill('离岗停用');
}
test('actual template renders safe rows, exact large IDs, search and detail',async t=>{
  const {page,calls}=await open(t);
  await page.waitForSelector('#users tr');
  assert.equal(await page.locator('#users img').count(),0);
  assert.match(await page.locator('#users').innerText(),/9007199254740995/);
  await page.locator('[name=phone]').fill('13900000071');await page.getByRole('button',{name:'查询',exact:true}).click();
  await page.getByRole('button',{name:'详情',exact:true}).click();
  await page.waitForSelector('#detail:not([hidden])');
  assert.match(await page.locator('#business').innerText(),/本人订单 2/);
  assert.match(await page.locator('#business').innerText(),/未结消费订单 1/);
  assert.ok(calls.some(c=>c.path.endsWith('/list') && c.body.includes('phone=13900000071')));
  await page.screenshot({path:resolve(evidence,'admin.png'),fullPage:true});
  const reset=page.waitForResponse(r=>r.url().endsWith('/gas/h5User/list') && new URLSearchParams(r.request().postData()).get('phone')==='');
  await page.getByRole('button',{name:'重置',exact:true}).click();await (await reset).finished();
  assert.equal(await page.locator('[name=phone]').inputValue(),'');
  await page.setViewportSize({width:390,height:844});
  assert.equal(await page.locator('#search').isVisible(),true);
  assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=window.innerWidth),'page must not overflow; table scrolls within its card');
  await page.screenshot({path:resolve(evidence,'admin-mobile.png'),fullPage:true});
});
test('list-only Shiro rendering loads without absent-detail JavaScript errors',async t=>{
  const {page,calls}=await open(t,'list-only.html');await page.waitForSelector('#users tr');
  assert.equal(await page.locator('#detail').count(),0);
  assert.equal(await page.getByRole('button',{name:'详情',exact:true}).count(),0);
  assert.equal(calls.filter(c=>c.path.endsWith('/change')).length,0);
});
test('missing CSRF blocks even initial load in non-root context',async t=>{
  const {page,calls}=await open(t,'no-token.html');
  await page.waitForFunction(()=>document.querySelector('#message').textContent.includes('安全令牌缺失'));
  assert.equal(calls.length,0);
  assert.equal(await page.locator('#change-fields button').isDisabled(),true);
});
test('cancel confirmation does not save or submit',async t=>{
  const {page,calls}=await open(t);await selectDisable(page);
  page.once('dialog',dialog=>dialog.dismiss());await page.getByRole('button',{name:'确认操作',exact:true}).click();
  assert.equal(calls.filter(c=>c.path.endsWith('/change')).length,0);
  assert.equal(await page.evaluate(()=>sessionStorage.length),0);
});
test('unknown submission survives reload and retries exact original command',async t=>{
  let changes=0;const payloads=[];
  const {page,calls}=await open(t,'admin.html',async route=>{
    changes++;payloads.push(route.request().postData());
    if(changes===1){await route.abort();return;}
    const command=JSON.parse(route.request().postData());
    await route.fulfill({json:{code:0,data:{memberId:command.memberId,action:command.action,version:'3',replayed:true}}});
  });
  await selectDisable(page);page.once('dialog',d=>d.accept());
  await page.getByRole('button',{name:'确认操作',exact:true}).click();
  await page.waitForFunction(()=>document.querySelector('#message').textContent.includes('原请求已保留'));
  assert.equal(await page.locator('#change-fields button').isDisabled(),true);
  await page.reload();await page.waitForSelector('#pending:not([hidden])');
  await page.getByRole('button',{name:'核对原请求',exact:true}).click();
  await page.waitForFunction(()=>document.querySelector('#message').textContent.includes('操作成功'));
  assert.equal(payloads.length,2);assert.equal(payloads[0],payloads[1]);
  assert.equal(JSON.parse(payloads[0]).memberId,user.memberId);
  assert.equal(calls.find(c=>c.path.endsWith('/change')).headers['x-h5-admin-id'],'9007199254740993');
  assert.equal(calls.find(c=>c.path.endsWith('/change')).headers['x-csrf-token'],'u2-browser-csrf');
  assert.equal(await page.evaluate(()=>sessionStorage.length),0);
});
test('correlated rejection clears command and requires fresh detail',async t=>{
  const {page}=await open(t,'admin.html',async route=>{
    const command=JSON.parse(route.request().postData());
    await route.fulfill({json:{code:500,msg:'先交班',identityRejected:true,requestId:command.requestId,memberId:command.memberId}});
  });
  await selectDisable(page);page.once('dialog',d=>d.accept());await page.getByRole('button',{name:'确认操作',exact:true}).click();
  await page.waitForFunction(()=>document.querySelector('#message').textContent.includes('本次变更未执行'));
  assert.equal(await page.locator('#detail').isHidden(),true);
  assert.equal(await page.evaluate(()=>sessionStorage.length),0);
});
test('corrupted pending storage fails closed without overwriting record',async t=>{
  const {page,calls}=await open(t);
  await page.evaluate(()=>sessionStorage.setItem('gas:h5-identity:pending:9007199254740993','{broken'));
  calls.length=0;await page.reload();
  await page.waitForFunction(()=>document.querySelector('#message').textContent.includes('不可读'));
  assert.equal(await page.evaluate(()=>sessionStorage.getItem('gas:h5-identity:pending:9007199254740993')),'{broken');
  assert.equal(calls.length,0);
});
