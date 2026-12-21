(() => {
  const EMU_BASE = window.location.pathname.startsWith('/emulators-gate') ? '/emulators-gate' : '';
  let state = null;
  let activeTab = 'dcs';
  let activeLogFilter = '';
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
    if (!el) return;
    el.textContent = text;
    el.className = 'toast visible' + (isError ? ' error' : '');
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => el.classList.remove('visible'), 3000);
  }

  async function api(url, options = {}) {
    const res = await fetch(url, {
      headers: { 'Content-Type': 'application/json', ...(options.headers || {}) },
      ...options,
    });
    const data = await res.json().catch(() => null);
    if (!res.ok) {
      const msg = data?.error?.message || data?.detail || `Ошибка ${res.status}`;
      throw new Error(msg);
    }
    return data;
  }

  function formatTime(iso) {
    if (!iso) return '—';
    const str = String(iso);
    if (str.includes('T')) return str.replace('T', ' ').slice(0, 16);
    return str;
  }

  function systemBadge(sys) {
    const map = {
      dcs: ['badge-info', 'DCS'],
      hotels: ['badge-ok', 'Отели'],
      transfers: ['badge-warn', 'Трансферы'],
      baggage: ['badge-info', 'Багаж'],
      notifications: ['badge-ok', 'SMS/Push'],
    };
    const [cls, label] = map[sys] || ['badge-muted', esc(sys)];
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
      if (typeof window.skycareOnTabChange === 'function') {
        window.skycareOnTabChange(activeTab);
      }
    });
  });

  // ---- Renderers ----
  async function renderNotifications() {
    try {
      const data = await api(`${EMU_BASE}/api/notifications`);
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
          <td><strong class="mono">${esc(n.id)}</strong> <span class="badge badge-info">${esc(String(n.channel || '').toUpperCase())}</span></td>
          <td class="mono">${esc(n.recipient)}</td>
          <td>${esc(n.message)}</td>
          <td class="mono" style="color:var(--muted)">${esc(formatTime(n.sent_at))}</td>
        </tr>`).join('');
    } catch {
      // silent
    }
  }

  function renderLogs() {
    const allLogs = state?.logs || [];
    if ($('count-logs')) $('count-logs').textContent = allLogs.length;

    const logs = activeLogFilter ? allLogs.filter((l) => l.system === activeLogFilter) : allLogs;
    const container = $('logs-list');
    if (!container) return;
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
        const ts = String(l.timestamp || '');
        const timePart = ts.length >= 19 ? ts.slice(11, 19) : ts;
        return `
          <details class="log-item" data-log-id="${l.id}" ${isOpen}>
            <summary class="log-summary">
              <span class="mono" style="color:var(--muted)">#${l.id} · ${esc(timePart)}</span>
              ${systemBadge(l.system)}
              <span class="log-method">${esc(l.method)}</span>
              <span class="mono">${esc(l.path)}</span>
              ${statusCodeBadge(l.status_code)}
              <span class="mono" style="margin-left:auto;color:var(--muted)">${l.duration_ms} мс</span>
            </summary>
            <div class="log-payloads">
              <div>
                <div style="font-size:11.5px;color:var(--muted);margin-bottom:4px">Запрос</div>
                ${reqJson}
              </div>
              <div>
                <div style="font-size:11.5px;color:var(--muted);margin-bottom:4px">Ответ</div>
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

  async function refresh() {
    try {
      state = await api(`${EMU_BASE}/api/admin/state`);
      renderLogs();
    } catch {
      // silent during background poll
    }
    renderNotifications();
    if (typeof window.skycareRefreshPartners === 'function') {
      window.skycareRefreshPartners();
    }
  }

  // ---- Event Listeners ----
  $('form-notif')?.addEventListener('submit', async (e) => {
    e.preventDefault();
    try {
      await api(`${EMU_BASE}/api/notifications/send`, {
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
    try {
      await api(`${EMU_BASE}/api/notifications/settings`, {
        method: 'PUT',
        body: JSON.stringify({ simulate_unavailable: e.target.checked }),
      });
      showToast(e.target.checked ? 'Шлюз уведомлений переведён в режим 503' : 'Шлюз уведомлений активен');
      await refresh();
    } catch (err) {
      showToast(err.message, true);
    }
  });

  document.querySelectorAll('#log-filter-chips .filter-chip').forEach((chip) => {
    chip.addEventListener('click', () => {
      activeLogFilter = chip.dataset.logSys || '';
      document.querySelectorAll('#log-filter-chips .filter-chip').forEach((c) => {
        c.classList.toggle('active', c === chip);
      });
      renderLogs();
    });
  });

  $('btn-clear-logs')?.addEventListener('click', async () => {
    try {
      await api(`${EMU_BASE}/api/logs`, { method: 'DELETE' });
      openLogIds.clear();
      showToast('Журнал очищен');
      await refresh();
    } catch (err) {
      showToast(err.message, true);
    }
  });

  window.skycareApp = { EMU_BASE, $, esc, api, showToast, formatTime, refresh };
  window.skycareRefresh = refresh;

  refresh();
  setInterval(() => {
    const tag = document.activeElement?.tagName;
    if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT') return;
    refresh();
  }, 2500);
})();
