(function () {
    'use strict';
    var state = {trendDays: 7, page: 1, total: 0, request: 0};
    var $id = function (id) { return document.getElementById(id); };
    var number = function (value, decimals) { return Number(value).toLocaleString('zh-CN', {minimumFractionDigits: decimals, maximumFractionDigits: decimals}); };
    function text(id, value) { $id(id).textContent = value; }
    function linkRoutes() {
        document.querySelectorAll('[data-route]').forEach(function (a) {
            a.href = ctx + a.dataset.route;
            a.addEventListener('click', function (event) {
                // Preserve ordinary links when opened outside the management shell.
                if (event.ctrlKey || event.metaKey || event.shiftKey || event.altKey) return;
                if (window.parent !== window && typeof window.parent.createMenuItem === 'function') {
                    event.preventDefault(); window.parent.createMenuItem(a.href, a.dataset.title);
                }
            });
        });
    }
    function render(data) {
        var allowed = data.allowed;
        document.querySelectorAll('[data-module]').forEach(function (el) { el.hidden = !allowed[el.dataset.module]; });
        $id('todos-panel').hidden = !allowed.orders && !allowed.batch;
        $id('quick-panel').hidden = !['orders','batch','receipt','inventory','shift'].some(function (key) { return allowed[key]; });
        $id('no-permissions').hidden = Object.keys(allowed).some(function (key) { return allowed[key]; });
        var selected = $id('station-filter').value;
        $id('station-filter').replaceChildren(new Option('全部授权站点', ''));
        data.stations.forEach(function (station) { $id('station-filter').add(new Option(station.name, station.id)); });
        $id('station-filter').value = selected;
        text('date-label', data.begin === data.end ? data.begin : data.begin + ' 至 ' + data.end);
        if (allowed.orders) {
            text('received', number(data.orders.received, 2));
            text('refunded', number(data.orders.refunded, 2));
            text('completed', number(data.orders.completed, 0));
            text('pending-redeem', number(data.orders.todos.redeem, 0));
            text('pending-refunds', number(data.orders.todos.refunds, 0));
            chart(data.orders.trend, data.orders.hasActivity);
        }
        if (allowed.payment) text('purchase-paid', number(data.purchasePaid, 2));
        if (allowed.batch) text('pending-receipts', number(data.pendingReceipts, 0));
        if (allowed.inventory) inventory(data.inventory);
        text('update-time', '更新于 ' + data.updatedAt.replace('T', ' ').slice(0, 19));
    }
    function inventory(data) {
        state.page = data.page; state.total = data.total;
        var body = $id('inventory-rows'); body.replaceChildren();
        data.rows.forEach(function (row) {
            var tr = document.createElement('tr');
            [row.stationName, row.gasType + ' / ' + row.unit, number(row.stock, 2), number(row.reserved, 2), number(row.available, 2)].forEach(function (value, i) {
                var td = document.createElement('td'); td.textContent = value;
                if (i >= 2) td.className = 'numeric' + (i === 4 ? ' available' : '');
                tr.appendChild(td);
            });
            var td = document.createElement('td'), badge = document.createElement('span');
            badge.className = 'stock-badge' + (Number(row.low) === 1 ? ' stock-low' : '');
            badge.textContent = Number(row.low) === 1 ? '库存预警' : (row.threshold == null ? '未设预警' : '正常');
            td.appendChild(badge); tr.appendChild(td); body.appendChild(tr);
        });
        if (!data.rows.length) { var tr = document.createElement('tr'), td = document.createElement('td'); td.colSpan = 6; td.className = 'empty-cell'; td.textContent = '暂无库存记录'; tr.appendChild(td); body.appendChild(tr); }
        text('inventory-count', '共 ' + data.total + ' 条 · CNG / LNG 分别计量');
        text('inventory-page', data.page + ' / ' + Math.max(1, Math.ceil(data.total / 10)));
        $id('inventory-prev').disabled = data.page <= 1;
        $id('inventory-next').disabled = data.page * 10 >= data.total;
    }
    function chart(rows, hasActivity) {
        state.chartRows = rows; state.chartActivity = hasActivity;
        var container = $id('sales-chart'); container.replaceChildren();
        if (!hasActivity) { container.textContent = '近' + state.trendDays + '天暂无收退款记录'; container.setAttribute('aria-label', container.textContent); return; }
        var ns = 'http://www.w3.org/2000/svg';
        function node(tag, attrs, label) { var el = document.createElementNS(ns, tag); Object.keys(attrs).forEach(function (key) { el.setAttribute(key, attrs[key]); }); if (label != null) el.textContent = label; return el; }
        var width = Math.max(300, container.clientWidth - 32);
        var svg = node('svg', {viewBox: '0 0 ' + width + ' 224', preserveAspectRatio: 'xMidYMid meet'});
        var max = Math.max.apply(null, rows.flatMap(function (r) { return [Number(r.received), Number(r.refunded)]; }));
        var ceiling = max > 0 ? max * 1.2 : 1;
        var x = function (i) { return 60 + i * (width - 78) / (rows.length - 1); };
        var y = function (value) { return 186 - Number(value) / ceiling * 161; };
        for (var i = 0; i < 5; i++) {
            var value = ceiling * i / 4, pos = y(value);
            svg.appendChild(node('line', {x1:60, x2:width-18, y1:pos, y2:pos, stroke:'#edf1f6', 'stroke-dasharray':'3 4'}));
            svg.appendChild(node('text', {x:50, y:pos + 4, fill:'#929eae', 'font-size':11, 'text-anchor':'end'}, value >= 10000 ? number(value / 10000, 1) + '万' : number(value, value < 10 ? 2 : 0)));
        }
        rows.forEach(function (row, index) {
            var step = rows.length <= 7 ? (width < 450 ? 2 : 1) : (width < 450 ? 10 : 5);
            if (index % step === 0 || index === rows.length - 1)
                svg.appendChild(node('text', {x:x(index), y:211, fill:'#929eae', 'font-size':11, 'text-anchor':'middle'}, row.day.slice(5)));
        });
        [['received','#4387e6','收款'],['refunded','#e5aa53','退款']].forEach(function (series) {
            var points = rows.map(function (r, index) { return x(index) + ',' + y(r[series[0]]); }).join(' ');
            svg.appendChild(node('polyline', {points:points, fill:'none', stroke:series[1], 'stroke-width':2.5, 'stroke-linejoin':'round'}));
            rows.forEach(function (r, index) {
                var dot = node('circle', {cx:x(index), cy:y(r[series[0]]), r:4, fill:'#fff', stroke:series[1], 'stroke-width':2, tabindex:0, 'aria-label':r.day + ' ' + series[2] + ' ' + number(r[series[0]], 2) + '元'});
                dot.appendChild(node('title', {}, r.day + ' ' + series[2] + ' ¥' + number(r[series[0]], 2))); svg.appendChild(dot);
            });
        });
        container.setAttribute('aria-label', '近' + state.trendDays + '天收款与退款金额趋势，单位元'); container.appendChild(svg);
    }
    function resetInventoryPending() {
        document.querySelector('.inventory-panel').classList.remove('inventory-pending');
        document.querySelector('.inventory-panel').setAttribute('aria-busy', 'false');
        $id('inventory-status').hidden = true;
        $id('inventory-retry').hidden = true;
    }
    async function load(inventoryOnly) {
        inventoryOnly = inventoryOnly === true && !$id('dashboard-content').hidden && !document.querySelector('.inventory-panel').hidden;
        var request = ++state.request;
        $id('dashboard').setAttribute('aria-busy', 'true');
        $id('dashboard-error').hidden = true;
        state.inventoryLoading = inventoryOnly;
        if (inventoryOnly) {
            // Keep the table footprint, including the last short page; hiding the dashboard collapses scrollY.
            var scroll = document.querySelector('.inventory-scroll');
            scroll.style.minHeight = scroll.getBoundingClientRect().height + 'px';
            document.querySelector('.inventory-panel').classList.add('inventory-pending');
            document.querySelector('.inventory-panel').setAttribute('aria-busy', 'true');
            text('inventory-status-text', '正在加载库存…');
            $id('inventory-status').hidden = false;
            $id('inventory-retry').hidden = true;
        } else {
            resetInventoryPending();
            $id('dashboard-content').hidden = true;
            $id('dashboard-loading').hidden = false;
        }
        var params = new URLSearchParams({period:$id('period-filter').value, trendDays:state.trendDays, inventoryPage:state.page});
        if ($id('station-filter').value) params.set('stationId', $id('station-filter').value);
        try {
            var response = await fetch(ctx + 'gas/dashboard?' + params, {credentials:'same-origin', cache:'no-store', headers:{'Accept':'application/json','X-Requested-With':'XMLHttpRequest'}});
            if (!response.ok || response.redirected) throw new Error('response');
            var result = await response.json();
            if (result.code !== 0 || !result.data || !result.data.allowed) throw new Error('data');
            if (request !== state.request) return;
            $id('dashboard-content').hidden = false; render(result.data);
            resetInventoryPending();
            if (!inventoryOnly) document.querySelector('.inventory-scroll').style.minHeight = '';
        } catch (error) {
            if (request !== state.request) return;
            if (inventoryOnly) {
                // The previous rows stay invisible; retry keeps the requested page and the layout.
                text('inventory-status-text', '库存加载失败，请重试。');
                $id('inventory-retry').hidden = false;
                document.querySelector('.inventory-panel').setAttribute('aria-busy', 'false');
            } else {
                $id('dashboard-content').hidden = true;
                $id('dashboard-error').hidden = false;
                text('date-label', '数据暂不可用');
            }
        } finally {
            if (request === state.request) { state.inventoryLoading = false; $id('dashboard-loading').hidden = true; $id('dashboard').setAttribute('aria-busy','false'); }
        }
    }
    linkRoutes();
    ['station-filter','period-filter'].forEach(function (id) { $id(id).addEventListener('change', function () { state.page = 1; load(); }); });
    $id('refresh-dashboard').addEventListener('click', load);
    document.querySelectorAll('[data-days]').forEach(function (button) { button.addEventListener('click', function () { state.trendDays = Number(button.dataset.days); document.querySelectorAll('[data-days]').forEach(function (b) { b.setAttribute('aria-pressed', b === button ? 'true' : 'false'); }); load(); }); });
    $id('inventory-prev').addEventListener('click', function () { if (!state.inventoryLoading && state.page > 1) { state.page--; load(true); } });
    $id('inventory-next').addEventListener('click', function () { if (!state.inventoryLoading && state.page * 10 < state.total) { state.page++; load(true); } });
    $id('inventory-retry').addEventListener('click', function () { if (!state.inventoryLoading) load(true); });
    var chartWidth = 0;
    new ResizeObserver(function (entries) {
        var width = entries[0].contentRect.width;
        if (width > 0 && width !== chartWidth) {
            chartWidth = width;
            if (state.chartRows) chart(state.chartRows, state.chartActivity);
        }
    }).observe($id('sales-chart'));
    load();
}());
