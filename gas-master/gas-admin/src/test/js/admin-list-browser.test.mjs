import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { createServer } from 'node:http';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { resolve, sep } from 'node:path';

// Real shipped jQuery/Bootstrap/RuoYi widgets with local response fixtures.
// Thymeleaf expressions are substituted only for this client regression;
// this is not a test of server-side rendering, permissions or MySQL.
const resources = fileURLToPath(new URL('../../main/resources/', import.meta.url));
const staticRoot = resolve(resources, 'static');
const pages = [
  ['buyer/buyer', 'buyerId'], ['station/station', 'stationId'],
  ['gun/gun', 'gunId'], ['price/price', 'priceId'],
  ['config/config', 'configKey'], ['coupon/coupon', 'templateId']
];
let server, browser, origin;
const rendered = new Map();
before(async () => {
  assert.ok(process.env.PLAYWRIGHT_MODULE, 'Set PLAYWRIGHT_MODULE to installed playwright-core/index.mjs');
  const { chromium } = await import(pathToFileURL(process.env.PLAYWRIGHT_MODULE).href);
  const include = await readFile(resolve(resources, 'templates/include.html'), 'utf8');
  const header = include.match(/<head th:fragment=header\(title\)>([\s\S]*?)<\/head>/)[1];
  const footer = include.match(/<div th:fragment="footer">([\s\S]*?)<\/div>/)[1];
  for (const [name] of pages) {
    let html = await readFile(resolve(resources, 'templates/gas', name + '.html'), 'utf8');
    html = html.replace(/<th:block th:include="include :: header\('[^']*'\)"\s*\/>/, header)
      .replace(/<th:block th:include="include :: footer"\s*\/>/, footer)
      .replace(/th:(src|href)="@\{([^}]+)\}"/g, '$1="$2"')
      .replace(/\[\[@\{\/\}\]\]/g, '"/"')
      .replace(/\[\[\$\{session.lockscreen\}\]\]/g, 'false')
      .replace(/\[\[([\s\S]*?)\]\]/g, (_, expression) => expression.includes('@dict') ? '[]' : '""');
    if (name === 'price/price') html = html.replace(/<option th:each="gun[^>]*>[\s\S]*?<\/option>/,
      '<option value="7">站点七</option><option value="7">站点七</option><option value="8">站点八</option>');
    rendered.set('/gas/' + name.split('/')[0], html);
  }
  server = createServer(async (req, res) => {
    const path = new URL(req.url, origin).pathname;
    if (rendered.has(path)) {res.setHeader('Content-Type','text/html; charset=utf-8');res.end(rendered.get(path));return;}
    const file = resolve(staticRoot, '.' + decodeURIComponent(path));
    if (!file.startsWith(staticRoot + sep)) {res.writeHead(403);res.end();return;}
    try {
      const data = await readFile(file);
      res.setHeader('Content-Type', file.endsWith('.js') ? 'text/javascript' : file.endsWith('.css') ? 'text/css' : 'application/octet-stream');
      res.end(data);
    } catch {res.writeHead(404);res.end();}
  });
  await new Promise(r=>server.listen(0,'127.0.0.1',r));
  origin='http://127.0.0.1:'+server.address().port;
  browser=await chromium.launch({headless:true});
});
after(async()=>{try {await browser?.close();} finally {if(server) await new Promise(r=>server.close(r));}});

for (const [name, key] of pages) test(name + ': rows, search, reset and selected primary key', async t => {
  const context=await browser.newContext();t.after(()=>context.close());
  const page=await context.newPage();page.setDefaultTimeout(8000);
  const errors=[],requests=[],unexpected=[];
  page.on('pageerror',e=>errors.push(e.message));
  const path='/gas/'+name.split('/')[0], value=key==='configKey'?'order.timeout.minutes':71;
  const row={
    [key]:value, buyerName:'采购商显示名称',stationName:'站点显示名称',stationCode:'STATION-CODE',
    configValue:'15',gunNo:2,gasType:'CNG',status:'0',price:'4.2500',name:'测试券',
    effectiveFrom:'2020-01-01 00:00:00',effectiveTo:null,validType:'DAYS',validDays:30
  };
  await context.route('**/*', async route => {
    const r=route.request(),url=new URL(r.url());
    if(url.origin!==origin){unexpected.push(r.url());return route.abort();}
    if(r.method()==='POST' && url.pathname===path+'/list') {
      requests.push(new URLSearchParams(r.postData()));
      return route.fulfill({json:{code:0,total:1,rows:[{...row}]}});
    }
    if(r.method()!=='GET'){unexpected.push(r.method()+' '+url.pathname);return route.abort();}
    return route.continue();
  });
  await page.goto(origin+path);
  await page.locator('#bootstrap-table tbody tr[data-index="0"]').waitFor();
  assert.equal(requests.length,1,'initialization sends exactly one list request');
  assert.equal(await page.evaluate(()=>table.options.id),'bootstrap-table');
  assert.equal(await page.evaluate(()=>table.options.uniqueId),key);
  if(name==='price/price') {
    assert.deepEqual(await page.locator('#stationId option').evaluateAll(es=>es.map(e=>e.value)),['','7','8']);
    assert.equal(requests[0].get('stationId'),'','initial load keeps all stations');
    assert.match(await page.locator('#bootstrap-table tbody').innerText(),/当前有效/);
    await page.selectOption('#stationId','8');
  }
  let response=page.waitForResponse(r=>r.url().endsWith('/list')&&r.request().method()==='POST');
  await page.locator('[onclick="$.table.search()"] i').click();await (await response).finished();
  assert.equal(requests.length,2);
  if(name==='price/price') assert.equal(requests[1].get('stationId'),'8');
  response=page.waitForResponse(r=>r.url().endsWith('/list')&&r.request().method()==='POST');
  await page.locator('[onclick="$.form.reset()"] i').click();await (await response).finished();
  assert.equal(requests.length,3);
  if(name==='price/price') assert.equal(requests[2].get('stationId'),'');
  await page.locator('#bootstrap-table tbody input[name="btSelectItem"]').check();
  const selected=await page.evaluate(()=>{
    const result={ids:$.table.selectColumns(table.options.uniqueId)};
    if(table.options.updateUrl) result.edit=$.operate.editUrl();
    // Capture destructive action arguments without sending any request.
    if(table.options.removeUrl) {
      $.modal.confirm=(_message,yes)=>yes();
      $.operate.submit=(url,method,type,data)=>{result.remove={url,data};};
      $.operate.removeAll();
    }
    return result;
  });
  assert.deepEqual(selected.ids,[value]);
  if(selected.edit) assert.equal(selected.edit,path+'/edit/'+value);
  if(selected.remove) assert.deepEqual(selected.remove,{url:path+'/remove',data:{ids:String(value)}});
  if(name==='config/config') {
    await page.locator('#bootstrap-table tbody input[name="btSelectItem"]').uncheck();
    await page.locator('#bootstrap-table tbody tr[data-index="0"] td').nth(1).click();
    assert.deepEqual(await page.evaluate(()=>$.table.selectColumns('configKey')),[value]);
  }
  assert.deepEqual(errors,[]);assert.deepEqual(unexpected,[]);
});
