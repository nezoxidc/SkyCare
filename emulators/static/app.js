(() => {
  let state = null;
  let activeTab = 'dcs';
  let openLogIds = new Set();

  const $ = (id) => document.getElementById(id);

  function esc(v) {
    if (v === null || v === undefined) return '';
    return String(v)
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;');
  }

  let toastTimer = null;
  function showToast(text, isError = false) {
    const el = $('toast');
    el.textContent = text;
    el.className = 'toast visible' + (isError ? ' error' : '');
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => el.classList.remove('visible'), 3200);
  }

  async function api(url, options = {}) {
    const res = await fetch(url, {
      headers: { 'Content-Type': 'application/json', ...(options.headers || {}) },
      ...options,
    });
    const data = await res.json().catch(() => null);
    if (!res.ok) {
      const msg = data?.error?.message || data?.detail || `HTTP ${res.status}`;
      throw new Error(msg);
    }
    return data;
  }

  function formatTime(iso) {
    if (!iso) return '—';
    return iso.replace('T', ' ').slice(0, 16);
  }

  function formatDelay(minutes) {
    if (!minutes) return '0 мин';
    const h = Math.floor(minutes / 60);
    const m = minutes % 60;
    if (h === 0) return `${m} мин`;
    if (m === 0) return `${h} ч`;
    return `${h} ч ${m} мин`;
  }

  function flightStatusBadge(status) {
    if (status === 'delayed') return '<span class="badge badge-warn">Задержан</span>';
    if (status === 'cancelled') return '<span class="badge badge-err">Отменён</span>';
    return '<span class="badge badge-ok">По расписанию</span>';
  }

  function transferStatusBadge(status) {
    const map = {
      accepted: ['badge-info', 'Принята'],
      dispatched: ['badge-warn', 'В пути к терминалу'],
      arrived: ['badge-ok', 'Подан к выходу'],
      completed: ['badge-muted', 'Завершена'],
      cancelled: ['badge-err', 'Отменена'],
    };
    const [cls, label] = map[status] || ['badge-muted', status];
    return `<span class="badge ${cls}">${esc(label)}</span>`;
  }

  function systemBadge(sys) {
    const map = {
      dcs: ['badge-info', 'DCS'],
      pms: ['badge-warn', 'PMS'],
      transfer: ['badge-ok', 'Трансфер'],
      notifications: ['badge-info', 'SMS/Push'],
    };
    const [cls, label] = map[sys] || ['badge-muted', sys];
    return `<span class="badge ${cls}">${label}</span>`;
  }

  function statusCodeBadge(code) {
    if (code >= 200 && code < 300) return `<span class="badge badge-ok">${code}</span>`;
    if (code >= 400 && code < 500) return `<span class="badge badge-warn">${code}</span>`;
    return `<span class="badge badge-err">${code}</span>`;
  }

  // ---- Navigation ----
  document.querySelectorAll('.nav-btn').forEach((btn) => {
    btn.addEventListener('click', () => {
      activeTab = btn.dataset.tab;
      document.querySelectorAll('.nav-btn').forEach((b) => b.classList.toggle('active', b === btn));
      document.querySelectorAll('.tab-panel').forEach((p) => p.classList.toggle('active', p.id === `tab-${activeTab}`));
    });
  });

  // ---- Renderers ----
  async function renderNotifications() {
    try {
      const data = await api('/api/notifications');
      if ($('count-notif')) $('count-notif').textContent = data.count || 0;
      if ($('toggle-notif-unavail')) $('toggle-notif-unavail').checked = !!data.simulate_unavailable;
      if ($('wrap-notif-unavail')) $('wrap-notif-unavail').classList.toggle('active-alert', !!data.simulate_unavailable);
      const tbody = $('notif-body');
      if (!tbody) return;
      if (!data.items || !data.items.length) {
        tbody.innerHTML = '<tr><td colspan="4" class="empty-state">Уведомлений пока нет</td></tr>';
        return;
      }
      tbody.innerHTML = data.items.map((n) => `
        <tr>
          <td><strong class="mono">${esc(n.id)}</strong> <span class="badge badge-info">${esc(n.channel.toUpperCase())}</span></td>
          <td class="mono">${esc(n.recipient)}</td>
          <td>${esc(n.message)}</td>
          <td class="mono" style="color:var(--muted)">${esc(formatTime(n.sent_at))}</td>
        </tr>`).join('');
    } catch {
      // silent
    }
  }

  function renderPms() {
    const { hotels, bookings, settings } = state.pms;
    const activeBookings = bookings.filter((b) => b.status === 'confirmed').length;
    $('count-pms').textContent = activeBookings;

    $('toggle-pms-noquota').checked = settings.force_no_quota;
    $('wrap-pms-noquota').classList.toggle('active-alert', settings.force_no_quota);
    $('toggle-pms-unavail').checked = settings.simulate_unavailable;
    $('wrap-pms-unavail').classList.toggle('active-alert', settings.simulate_unavailable);

    const grid = $('pms-hotels-grid');
    grid.innerHTML = hotels
      .map((h) => {
        const q = h.quotas[0] || { date: state.demo_date, total: 0, booked: 0, available: 0 };
        const pct = q.total > 0 ? Math.min(100, Math.round((q.booked / q.total) * 100)) : 100;
        const isFull = q.available === 0;
        return `
          <div class="card" style="margin-bottom:0">
            <div class="card-header">
              <div>
                <h3 class="card-title">${esc(h.name)} <span class="mono" style="color:var(--muted);font-weight:400">${esc(h.hotel_id)}</span></h3>
                <div style="font-size:12px;color:var(--muted)">${esc(h.address)} · ${esc(h.distance_km)} км от аэропорта</div>
              </div>
              <span class="badge ${isFull ? 'badge-err' : 'badge-ok'}">Свободно: ${q.available} из ${q.total}</span>
            </div>
            <div class="card-body">
              <div class="quota-row">
                <span class="mono" style="color:var(--muted)">Дата квоты: ${esc(q.date)}</span>
                <span class="mono">Занято: ${q.booked}</span>
              </div>
              <div class="quota-bar"><div class="quota-fill ${isFull ? 'full' : ''}" style="width:${pct}%"></div></div>
              <form class="quota-row" data-quota-form="${esc(h.hotel_id)}" data-quota-date="${esc(q.date)}" style="margin-top:12px">
                <label style="font-size:12px;color:var(--muted)">Изменить общую квоту:</label>
                <div style="display:flex;gap:6px">
                  <input type="number" min="${q.booked}" max="500" value="${q.total}" style="width:76px;padding:5px 8px;border:1px solid var(--border-strong);border-radius:7px">
                  <button class="btn btn-sm" type="submit">Сохранить</button>
                </div>
              </form>
            </div>
          </div>`;
      })
      .join('');

    const tbody = $('pms-bookings-body');
    if (!bookings.length) {
      tbody.innerHTML = '<tr><td colspan="6" class="empty-state">Бронирований пока нет. Когда бэкенд (или тестовый клиент) отправит POST /api/pms/bookings, запись появится здесь.</td></tr>';
      return;
    }

    tbody.innerHTML = bookings
      .map((b) => {
        const badge = b.status === 'confirmed'
          ? '<span class="badge badge-ok">Забронирован</span>'
          : '<span class="badge badge-muted">Отменён</span>';
        return `
          <tr>
            <td class="mono"><strong>${esc(b.booking_ref)}</strong><div style="color:var(--muted)">${esc(b.date)}</div></td>
            <td>${esc(b.hotel_name)}<div class="mono" style="color:var(--muted)">Комната №${esc(b.room_number)}</div></td>
            <td>
              <strong>${esc(b.passenger_name)}</strong>
              <div class="mono" style="color:var(--muted)">${esc(b.flight_number)}${b.pnr ? ' · PNR ' + esc(b.pnr) : ''}${b.case_id ? ' · ' + esc(b.case_id) : ''}</div>
            </td>
            <td>${badge}</td>
            <td style="font-size:12.5px;color:var(--muted)">${esc(b.message)}</td>
            <td>
              ${b.status === 'confirmed'
                ? `<button class="btn btn-sm btn-danger" data-act="cancel-booking" data-ref="${esc(b.booking_ref)}">Отменить</button>`
                : '—'}
            </td>
          </tr>`;
      })
      .join('');
  }

  function renderTransfer() {
    const { orders, settings } = state.transfer;
    const activeOrders = orders.filter((o) => !['completed', 'cancelled'].includes(o.status)).length;
    $('count-transfer').textContent = activeOrders;

    $('toggle-tr-noveh').checked = settings.simulate_no_vehicles;
    $('wrap-tr-noveh').classList.toggle('active-alert', settings.simulate_no_vehicles);
    $('toggle-tr-unavail').checked = settings.simulate_unavailable;
    $('wrap-tr-unavail').classList.toggle('active-alert', settings.simulate_unavailable);

    const container = $('transfer-orders-list');
    if (!orders.length) {
      container.innerHTML = '<div class="empty-state">Заявок на подачу транспорта пока нет. Отправьте список пассажиров на POST /api/transfer/dispatch.</div>';
      return;
    }

    container.innerHTML = orders
      .map((o) => {
        const chips = o.passengers
          .map((p) => `<span class="chip"><strong>${esc(p.full_name)}</strong>${p.pnr ? ` <span class="mono">(${esc(p.pnr)})</span>` : ''}${p.seat ? ` · ${esc(p.seat)}` : ''}</span>`)
          .join('');
        const isFinal = o.status === 'completed' || o.status === 'cancelled';
        return `
          <div class="order-card">
            <div class="order-head">
              <div>
                <strong class="mono">${esc(o.order_id)}</strong> · Рейс <strong>${esc(o.flight_number)}</strong>
                <span style="margin-left:8px">${transferStatusBadge(o.status)}</span>
              </div>
              <span class="badge badge-muted">${esc(o.vehicle_label)} · ${esc(o.plate_number)}</span>
            </div>
            <div class="order-meta">
              <span><strong>Откуда:</strong> ${esc(o.pickup_point)}</span>
              <span><strong>Куда:</strong> ${esc(o.dropoff_point)}</span>
              <span><strong>Водитель:</strong> ${esc(o.driver_name)} (${esc(o.driver_phone)})</span>
              <span><strong>Подача:</strong> ~${o.eta_minutes} мин</span>
            </div>
            <div style="font-size:12px;color:var(--muted)">Список пассажиров (${o.passengers_count}):</div>
            <div class="passenger-chips">${chips}</div>
            <div style="font-size:12.5px;color:var(--muted);margin-bottom:10px">${esc(o.message)}</div>
            ${!isFinal ? `
              <div class="order-actions">
                ${o.status === 'accepted' ? `<button class="btn btn-sm btn-primary" data-act="tr-status" data-id="${esc(o.order_id)}" data-status="dispatched">Выехал к терминалу</button>` : ''}
                ${o.status === 'dispatched' ? `<button class="btn btn-sm btn-primary" data-act="tr-status" data-id="${esc(o.order_id)}" data-status="arrived">Подан к выходу</button>` : ''}
                ${o.status === 'arrived' ? `<button class="btn btn-sm btn-primary" data-act="tr-status" data-id="${esc(o.order_id)}" data-status="completed">Завершить поездку</button>` : ''}
                <button class="btn btn-sm btn-danger" data-act="tr-status" data-id="${esc(o.order_id)}" data-status="cancelled">Отменить</button>
              </div>` : ''}
          </div>`;
      })
      .join('');
  }

  function renderLogs() {
    const filter = $('log-filter').value;
    const allLogs = state.logs || [];
    $('count-logs').textContent = allLogs.length;

    const logs = filter ? allLogs.filter((l) => l.system === filter) : allLogs;
    const container = $('logs-list');
    if (!logs.length) {
      container.innerHTML = '<div class="empty-state">Запросов пока не поступало</div>';
      return;
    }

    container.innerHTML = logs
      .map((l) => {
        const isOpen = openLogIds.has(l.id) ? 'open' : '';
        const reqJson = l.request_body !== null && l.request_body !== undefined
          ? `<pre class="code-box">${esc(JSON.stringify(l.request_body, null, 2))}</pre>`
          : '<pre class="code-box" style="color:#8B97A8">// без тела запроса</pre>';
        const respJson = `<pre class="code-box">${esc(JSON.stringify(l.response_body, null, 2))}</pre>`;
        return `
          <details class="log-item" data-log-id="${l.id}" ${isOpen}>
            <summary class="log-summary">
              <span class="mono" style="color:var(--muted)">#${l.id} · ${esc(l.timestamp.slice(11, 19))}</span>
              ${systemBadge(l.system)}
              <span class="log-method">${esc(l.method)}</span>
              <span class="mono">${esc(l.path)}</span>
              ${statusCodeBadge(l.status_code)}
              <span class="mono" style="margin-left:auto;color:var(--muted)">${l.duration_ms} мс</span>
            </summary>
            <div class="log-payloads">
              <div>
                <div style="font-size:11.5px;color:var(--muted);margin-bottom:4px">Request</div>
                ${reqJson}
              </div>
              <div>
                <div style="font-size:11.5px;color:var(--muted);margin-bottom:4px">Response</div>
                ${respJson}
              </div>
            </div>
          </details>`;
      })
      .join('');

    container.querySelectorAll('details[data-log-id]').forEach((det) => {
      det.addEventListener('toggle', () => {
        const id = Number(det.dataset.logId);
        if (det.open) openLogIds.add(id);
        else openLogIds.delete(id);
      });
    });
  }

  function renderAll() {
    if (!state) return;
    renderPms();
    renderTransfer();
    renderNotifications();
    renderLogs();
  }

  async function refresh() {
    try {
      state = await api('/api/admin/state');
      renderAll();
    } catch (e) {
      // silent during background poll
    }
  }

  // ---- Event Listeners ----
  $('form-notif')?.addEventListener('submit', async (e) => {
    e.preventDefault();
    try {
      await api('/api/notifications/send', {
        method: 'POST',
        body: JSON.stringify({
          channel: $('notif-channel').value,
          recipient: $('notif-recipient').value.trim(),
          message: $('notif-message').value.trim(),
        }),
      });
      showToast('Уведомление отправлено');
      await refresh();
    } catch (err) {
      showToast(err.message, true);
    }
  });

  $('toggle-notif-unavail')?.addEventListener('change', async (e) => {
    await api('/api/notifications/settings', {
      method: 'PUT',
      body: JSON.stringify({ simulate_unavailable: e.target.checked }),
    });
    await refresh();
  });

  // Delegated clicks for board, pms, transfer
  document.addEventListener('click', async (e) => {
    const btn = e.target.closest('button[data-act]');
    if (!btn) return;
    const act = btn.dataset.act;
    try {
      if (act === 'quick-delay') {
        const f = state.board.flights.find((x) => x.flight_id === btn.dataset.id);
        const nextMin = (f ? f.delay_minutes : 0) + 120;
        await api(`/api/board/flights/${encodeURIComponent(btn.dataset.id)}/delay`, {
          method: 'PATCH',
          body: JSON.stringify({ delay_minutes: nextMin, reason_code: f?.delay_reason_code || 'WEATHER' }),
        });
        showToast(`Задержка увеличена до ${formatDelay(nextMin)}`);
      } else if (act === 'reset-delay') {
        await api(`/api/board/flights/${encodeURIComponent(btn.dataset.id)}/reset`, { method: 'POST' });
        showToast('Рейс возвращён в расписание');
      } else if (act === 'cancel-flight') {
        await api(`/api/board/flights/${encodeURIComponent(btn.dataset.id)}/delay`, {
          method: 'PATCH',
          body: JSON.stringify({ status: 'cancelled', reason_code: 'OTHER', reason_text: 'Рейс отменён авиакомпанией' }),
        });
        showToast('Рейс помечен как отменённый');
      } else if (act === 'cancel-booking') {
        await api(`/api/pms/bookings/${encodeURIComponent(btn.dataset.ref)}`, { method: 'DELETE' });
        showToast('Бронь отменена, номер возвращён в квоту');
      } else if (act === 'tr-status') {
        await api(`/api/transfer/orders/${encodeURIComponent(btn.dataset.id)}/status`, {
          method: 'PATCH',
          body: JSON.stringify({ status: btn.dataset.status }),
        });
        showToast('Статус заявки трансфера обновлён');
      }
      await refresh();
    } catch (err) {
      showToast(err.message, true);
    }
  });

  document.addEventListener('submit', async (e) => {
    const form = e.target.closest('form[data-quota-form]');
    if (!form) return;
    e.preventDefault();
    const hotelId = form.dataset.quotaForm;
    const qDate = form.dataset.quotaDate;
    const total = parseInt(form.querySelector('input').value, 10);
    try {
      await api(`/api/pms/hotels/${encodeURIComponent(hotelId)}/quota`, {
        method: 'PUT',
        body: JSON.stringify({ date: qDate, total }),
      });
      showToast('Квота отеля обновлена');
      await refresh();
    } catch (err) {
      showToast(err.message, true);
    }
  });

  // Simulation toggles
  async function savePmsSettings() {
    await api('/api/pms/settings', {
      method: 'PUT',
      body: JSON.stringify({
        force_no_quota: $('toggle-pms-noquota').checked,
        simulate_unavailable: $('toggle-pms-unavail').checked,
      }),
    });
    await refresh();
  }
  $('toggle-pms-noquota').addEventListener('change', savePmsSettings);
  $('toggle-pms-unavail').addEventListener('change', savePmsSettings);

  async function saveTransferSettings() {
    await api('/api/transfer/settings', {
      method: 'PUT',
      body: JSON.stringify({
        simulate_no_vehicles: $('toggle-tr-noveh').checked,
        simulate_unavailable: $('toggle-tr-unavail').checked,
      }),
    });
    await refresh();
  }
  $('toggle-tr-noveh').addEventListener('change', saveTransferSettings);
  $('toggle-tr-unavail').addEventListener('change', saveTransferSettings);

  $('log-filter').addEventListener('change', renderLogs);

  $('btn-clear-logs').addEventListener('click', async () => {
    await api('/api/logs', { method: 'DELETE' });
    openLogIds.clear();
    showToast('Журнал очищен');
    await refresh();
  });

  $('btn-reset-all').addEventListener('click', async () => {
    await api('/api/reset', { method: 'POST' });
    openLogIds.clear();
    showToast('Все эмуляторы сброшены в исходное состояние');
    await refresh();
  });

  // Public hooks for optional extensions (such as demo-tester.js)
  window.skycareRefresh = refresh;
  window.skycareGetState = () => state;

  refresh();
  setInterval(() => {
    // Pause background re-render while user is editing an input inside a form
    const tag = document.activeElement?.tagName;
    if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT') return;
    refresh();
  }, 2500);
})();
