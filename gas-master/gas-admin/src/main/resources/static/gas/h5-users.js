const root = document.querySelector('#h5-users');
const $ = selector => document.querySelector(selector);
const base = root.dataset.base;
const adminId = root.dataset.adminId;
const csrf = document.querySelector('meta[name="csrf-token"]')?.content;
const labels = { MEMBER:'普通用户', STAFF:'加气员', STATION_ADMIN:'站管', BIND:'分配身份', REBIND:'更换身份', UNBIND:'解除身份', DISABLE:'停用', ENABLE:'启用' };
const key = 'gas:h5-identity:pending:' + adminId;
let page = 1, total = 0, selected = null, generation = 0, pending = null, busy = false, auditPage = 1;
let storageFailed = false;
function message(text) { $('#message').textContent = text; }
function updatePending() {
  $('#pending').hidden = !pending;
  $('#pending-summary').textContent = pending ? '用户 ' + pending.memberId + ' · ' + (labels[pending.action] || pending.action) : '';
  $('#change-fields') && ($('#change-fields').disabled = !!pending || busy || storageFailed);
  $('#retry').disabled = busy || storageFailed;
}
function loadPending() {
  try {
    const raw = sessionStorage.getItem(key);
    if (raw) {
      const value = JSON.parse(raw);
      if (!value || !/^[1-9][0-9]*$/.test(value.memberId) || !/^[1-9][0-9]*$/.test(value.expectedVersion)
          || !/^[a-zA-Z0-9_-]{16,64}$/.test(value.requestId) || !labels[value.action] || typeof value.reason !== 'string') throw new Error();
      pending = value;
    }
  } catch { storageFailed = true; message('本地原请求记录不可读，已禁止变更。请联系管理员核对，不要清空记录后重复操作。'); }
  updatePending();
}
async function request(path, options = {}) {
  const response = await fetch(base + path, { credentials:'same-origin', ...options,
    headers:{ 'X-Requested-With':'XMLHttpRequest', 'X-CSRF-Token':csrf || '', ...options.headers } });
  const data = await response.json();
  if (!response.ok || Number(data.code) !== 0) {
    const error=new Error(data.msg || '请求未完成，请刷新后核对权限与状态');
    if(response.ok && path==='/change' && data.identityRejected===true)error.rejection=data;
    throw error;
  }
  return data;
}
function cell(row, value) { const td=document.createElement('td'); td.textContent=value ?? '—'; row.append(td); return td; }
function badge(row, text, style) {
  const td=cell(row,'');const label=document.createElement('span');
  label.className='label '+style;label.textContent=text;td.append(label);
}
async function list() {
  const sequence=++generation;
  try {
    const form = new URLSearchParams(new FormData($('#search')));
    form.set('pageNum',String(page));form.set('pageSize','20');
    const result=await request('/list',{method:'POST',body:form});
    if(sequence!==generation)return;
    total=Number(result.total);
    $('#users').replaceChildren();
    for(const user of result.rows) {
      const tr=document.createElement('tr');
      [user.memberId,user.nickname,user.phone].forEach(v=>{const td=cell(tr,v);td.title=v??'—';});
      badge(tr,user.phoneVerified?'已验证':'未验证',user.phoneVerified?'label-success':'label-warning');
      badge(tr,labels[user.role] || '未知',user.role==='MEMBER'?'label-default':'label-primary');
      cell(tr,user.stationName).title=user.stationName || '未分配站点';
      badge(tr,user.status==='0'?'正常':'停用',user.status==='0'?'label-success':'label-danger');
      cell(tr,user.registeredAt);
      const action=cell(tr,'');action.className='text-center';
      if($('#detail')) {
        const button=document.createElement('button');button.type='button';button.className='btn btn-success btn-xs';
        const icon=document.createElement('i');icon.className='fa fa-search';icon.setAttribute('aria-hidden','true');button.append(icon,document.createTextNode(' 详情'));
        button.onclick=()=>detail(user.memberId);action.append(button);
      }
      $('#users').append(tr);
    }
    if(!result.rows.length){const row=document.createElement('tr');const td=cell(row,'暂无匹配的用户，请调整查询条件');td.colSpan=9;td.className='h5-empty';$('#users').append(row);}
    $('#pagination').textContent=' 第 '+page+' 页，共 '+total+' 人 ';
    $('#prev').disabled=page===1;$('#next').disabled=page*20>=total;
    message(total?'已加载用户列表':'当前范围没有匹配用户');
  } catch(error) { if(sequence===generation)message(error.message); }
}
async function detail(id) {
  if(pending || busy || storageFailed){message('请先核对原请求');return;}
  const sequence=++generation;selected=null;$('#detail').hidden=true;
  try {
    const {data}=await request('/'+encodeURIComponent(id));
    if(sequence!==generation)return;
    selected=data.user;$('#detail').hidden=false;
    $('#summary').textContent='用户 '+selected.memberId+' · '+(selected.nickname || '未设置昵称')+' · '+(selected.phone || '未验证手机号')+' · '+labels[selected.role]+' · '+(selected.stationName || '未分配站点');
    $('#business').textContent='未结束班次 '+data.activeShifts+'；本人订单 '+data.orderCount+'；优惠券 '+data.couponCount+'；未结消费订单 '+data.openConsumerOrders;
    $('#history tbody').replaceChildren();$('#audit-more').hidden=true;auditPage=1;
    $('#action').value='';$('#binding-fields').hidden=true;$('#reason').value='';
    for(const option of $('#action').options) {
      option.disabled=(option.value==='BIND' && !!selected.bindingId)
        || (['REBIND','UNBIND'].includes(option.value) && !selected.bindingId)
        || (option.value==='DISABLE' && selected.status!=='0') || (option.value==='ENABLE' && selected.status!=='1');
    }
    updatePending();message('请选择操作，提交前会再次确认');
  } catch(error) { if(sequence===generation)message(error.message); }
}
async function changeAction() {
  const action=$('#action').value;const wantsBinding=['BIND','REBIND'].includes(action);
  $('#binding-fields').hidden=!wantsBinding;
  if(!wantsBinding)return;
  const captured=selected;const sequence=generation;
  $('#station').replaceChildren(new Option('请选择站点',''));
  try {
    const {data}=await request('/stations');
    if(sequence!==generation || selected!==captured)return;
    for(const station of data)$('#station').append(new Option(station.stationName,station.stationId));
  } catch(error){message(error.message);}
}
async function submitPending() {
  if(!pending || busy || storageFailed)return;
  busy=true;updatePending();const captured=pending;
  try {
    const result=await request('/change',{method:'POST',headers:{'Content-Type':'application/json','X-H5-Admin-Id':adminId},body:JSON.stringify(captured)});
    if(result.data?.memberId!==captured.memberId || result.data?.action!==captured.action)throw new Error('结果不匹配，请保留原请求核对');
    // Only a correlated success clears the command. Errors/timeouts retain the original payload/key.
    sessionStorage.removeItem(key);
    if(sessionStorage.getItem(key)!==null)throw new Error('原请求清理失败，请联系管理员核对');
    pending=null;selected=null;$('#detail') && ($('#detail').hidden=true);
    await list();message('操作成功，旧H5会话已失效；用户重新登录后读取新身份');
  } catch(error) {
    if(error.rejection?.requestId===captured.requestId && error.rejection?.memberId===captured.memberId) {
      try {
        sessionStorage.removeItem(key);
        if(sessionStorage.getItem(key)!==null)throw new Error();
        pending=null;selected=null;$('#detail') && ($('#detail').hidden=true);
        message(error.message+'。本次变更未执行，请重新打开详情后确认。');
      } catch {storageFailed=true;message('拒绝结果已收到，但原请求记录无法清理，请联系管理员核对。');}
    } else message(error.message+'。原请求已保留；可点击“核对原请求”。');
  } finally {busy=false;updatePending();}
}
$('#change')?.addEventListener('submit', async event=>{
  event.preventDefault();
  if(!selected || pending || busy || storageFailed || !csrf)return;
  const action=$('#action').value, reason=$('#reason').value.trim(), binding=['BIND','REBIND'].includes(action);
  if(!['BIND','REBIND','UNBIND','DISABLE','ENABLE'].includes(action) || !reason || (binding && !$('#station').value)){message('请填写操作、站点和原因');return;}
  const command={memberId:selected.memberId,expectedVersion:selected.version,action,stationId:binding?$('#station').value:null,role:binding?$('#work-role').value:null,reason,requestId:crypto.randomUUID()};
  const copy='用户 '+selected.memberId+'（'+(selected.phone || '未验证手机号')+'）\n'+labels[action]+(binding?'：'+labels[command.role]+' / '+$('#station').selectedOptions[0].textContent:'')+'\n原因：'+reason;
  if(!window.confirm(copy))return;
  try {
    const raw=JSON.stringify(command);sessionStorage.setItem(key,raw);
    if(sessionStorage.getItem(key)!==raw)throw new Error();
    pending=command;
  } catch {storageFailed=true;message('无法可靠保存请求，未提交。');updatePending();return;}
  await submitPending();
});
async function history(reset) {
  if(!selected || pending || busy)return;
  const captured=selected,sequence=generation;
  if(reset){auditPage=1;$('#history tbody').replaceChildren();}
  try {
    const {data}=await request('/'+captured.memberId+'/audit?pageNum='+auditPage+'&pageSize=20');
    if(sequence!==generation || selected!==captured)return;
    for(const entry of data){
      const tr=document.createElement('tr');
      [entry.occurredAt,entry.adminName,labels[entry.action],entry.beforeState,entry.afterState,entry.reason].forEach(v=>cell(tr,v));
      $('#history tbody').append(tr);
    }
    $('#audit-more').hidden=data.length<20;auditPage++;
  }catch(error){message(error.message);}
}
$('#search').addEventListener('submit',event=>{event.preventDefault();page=1;list();});
$('#search').addEventListener('reset',()=>{setTimeout(()=>{page=1;list();},0);});
$('#prev').onclick=()=>{if(page>1){page--;list();}};
$('#next').onclick=()=>{if(page*20<total){page++;list();}};
$('#action')?.addEventListener('change',changeAction);
$('#audit')?.addEventListener('click',()=>history(true));
$('#audit-more')?.addEventListener('click',()=>history(false));
$('#retry').onclick=submitPending;
loadPending();
if(!csrf || !/^[1-9][0-9]*$/.test(adminId)){storageFailed=true;updatePending();message('后台页面身份或安全令牌缺失，请重新登录');}
else if(!storageFailed)list();
