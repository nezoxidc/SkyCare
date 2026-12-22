(() => {
  const EMU_BASE = window.location.pathname.startsWith('/emulators-gate') ? '/emulators-gate' : '';
  const $ = (id) => document.getElementById(id);
  const numFmt = new Intl.NumberFormat('ru-RU');
  const MAX_FEED_ROWS = 15;
  const POLL_MS = 1500;
  const SNAPSHOT_EVERY = 3; // ~4.5s

  const esc = (v) => String(v ?? '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;');

  const isNum = (v) => v !== null && v !== undefined && v !== '' && Number.isFinite(Number(v));
  const fmtInt = (v) => numFmt.format(Math.max(0, Math.round(Number(v) || 0)));
  const fmtRate = (v) => (isNum(v) ? Number(v).toFixed(1) : '0.0');

  let isRunning = false;
  let toggleBusy = false;
  let burstBusy = false;
  let lastPillRate = 5.0;
  let rateDebounceTimer = null;
  let rateDirtyUntil = 0;
  let defaultsSynced = false;
  let pollCounter = 0;
  let dbFlightsCount = null;
  let dbPassesCount = null;
  let lastErrorText = '';
  let localErrorText = '';

  function showToast(msg, isError = false) {
    const t = $('toast');
    if (!t) return;
    t.textContent = msg;
    t.className = 'toast visible' + (isError ? ' error' : '');
    clearTimeout(t._tm);
    t._tm = setTimeout(() => t.classList.remove('visible'), 2800);
  }

  async function req(url, body) {
    const res = await fetch(url, body !== undefined
      ? { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) }
      : { method: 'GET' });
    const data = await res.json().catch(() => ({ raw: res.status }));
    if (!res.ok) throw new Error(data?.error?.message || data?.detail || `Ошибка ${res.status}`);
    return data;
  }

  function connCfg() {
    return {
      target_url: ($('dcs-target')?.value || '').trim(),
      api_key: ($('dcs-key')?.value || '').trim(),
    };
  }

  function clampRate(val) {
    const n = parseFloat(val);
    if (!Number.isFinite(n)) return 5.0;
    return Math.round(Math.max(0.5, Math.min(30, n)) * 2) / 2;
  }

  function currentRate() {
    return clampRate($('dcs-rate-input')?.value ?? $('dcs-rate-slider')?.value ?? 5);
  }

  function syncPresetChips(rate) {
    document.querySelectorAll('.dcs-preset-chip[data-rate]').forEach((chip) => {
      const chipRate = parseFloat(chip.dataset.rate);
      chip.classList.toggle('active', Math.abs(chipRate - rate) < 0.01);
    });
  }

  function applyRateToInputs(rate) {
    const r = clampRate(rate);
    const slider = $('dcs-rate-slider');
    const input = $('dcs-rate-input');
    if (slider) slider.value = String(r);
    if (input) input.value = String(r);
    syncPresetChips(r);
  }

  function renderErrorLine() {
    const el = $('dcs-error-line');
    if (!el) return;
    const text = localErrorText || lastErrorText;
    if (text) {
      el.textContent = text;
      el.hidden = false;
    } else {
      el.textContent = '';
      el.hidden = true;
    }
  }

  function bucketMeta(bucket) {
    const b = String(bucket || '').trim().toLowerCase();
    if (b === 'today' || b === 'nearest') {
      return { pillCls: 'is-today', barCls: 'is-today', label: 'Сегодня' };
    }
    if (b === 'tomorrow') {
      return { pillCls: 'is-tomorrow', barCls: 'is-tomorrow', label: 'Завтра' };
    }
    return { pillCls: 'is-week', barCls: 'is-week', label: '3–7 дн.' };
  }

  function formatMskTime(raw) {
    if (!raw) return '—';
    const str = String(raw).trim();
    const m = str.match(/(\d{2}:\d{2})/);
    return m ? `${m[1]} МСК` : str;
  }

  function renderToggleAndPill(running, rate) {
    const pill = $('dcs-stream-badge');
    const pillText = $('dcs-stream-badge-text');
    if (pill && pillText) {
      pill.className = 'dcs-status-pill ' + (running ? 'is-live' : 'is-idle');
      pillText.textContent = running ? `Поток идёт · ${fmtRate(rate)} рег/с` : 'Остановлен';
    }

    const btn = $('btn-dcs-toggle');
    if (btn && !toggleBusy) {
      btn.textContent = running ? 'Остановить поток' : 'Запустить поток';
      btn.className = 'btn dcs-toggle-btn ' + (running ? 'btn-danger' : 'btn-primary');
    }
  }

  function renderFlights(topFlights) {
    const list = $('dcs-flights-list');
    const meta = $('dcs-flights-meta');
    if (!list) return;
    const rows = Array.isArray(topFlights) ? topFlights : [];
    if (meta) {
      meta.textContent = rows.length ? `Ближайших рейсов: ${rows.length}` : 'Топ ближайших вылетов';
    }
    if (!rows.length) {
      list.innerHTML = '<div class="dcs-empty">Нет активных рейсов в окне</div>';
      return;
    }
    list.innerHTML = rows.map((f) => {
      const filled = Math.max(0, Number(f.filled) || 0);
      const target = Math.max(0, Number(f.target) || 0);
      const pct = isNum(f.pct)
        ? Math.max(0, Math.min(100, Math.round(Number(f.pct))))
        : (target > 0 ? Math.min(100, Math.round((filled / target) * 100)) : 0);
      const bm = bucketMeta(f.bucket);
      const fillCls = pct >= 100 ? 'is-full' : bm.barCls;
      const pillCls = bm.pillCls;
      const pillLabel = bm.label;
      const route = `${esc(f.origin || '—')} → ${esc(f.destination || '—')}`;
      return `
        <div class="dcs-flight-row">
          <div class="dcs-flight-top">
            <div class="dcs-flight-id">
              <span class="dcs-flight-num">${esc(f.flight_number || '—')}</span>
              <span class="dcs-flight-route">${route}</span>
            </div>
            <div class="dcs-flight-meta">
              <span class="dcs-flight-time">${esc(formatMskTime(f.scheduled_time))}</span>
              <span class="dcs-bucket-pill ${pillCls}">${pillLabel}</span>
            </div>
          </div>
          <div class="dcs-flight-bar-row">
            <div class="dcs-flight-bar">
              <div class="dcs-flight-bar-fill ${fillCls}" style="width:${pct}%"></div>
            </div>
            <div class="dcs-flight-count">${fmtInt(filled)} / ${fmtInt(target)} <span class="dcs-flight-pct">(${pct}%)</span></div>
          </div>
        </div>
      `;
    }).join('');
  }

  function renderFeed(events, running) {
    const list = $('dcs-feed-list');
    const meta = $('dcs-feed-meta');
    if (!list) return;
    const rows = Array.isArray(events) ? events.slice(0, MAX_FEED_ROWS) : [];
    if (meta) {
      meta.textContent = rows.length
        ? `Последние ${rows.length} событий`
        : (running ? 'Ожидание событий…' : 'Ожидание запуска');
    }
    if (!rows.length) {
      list.innerHTML = `<div class="dcs-empty">${running ? 'Ожидание первых регистраций…' : 'Поток остановлен'}</div>`;
      return;
    }
    list.innerHTML = rows.map((ev) => {
      const code = Number(ev.http_status);
      const dotCls = code === 200 ? 'is-ok' : (code === 409 ? 'is-warn' : 'is-err');
      const bm = bucketMeta(ev.bucket);
      const pillCls = bm.pillCls;
      const pillLabel = bm.label;
      const route = `${esc(ev.origin || '—')} → ${esc(ev.destination || '—')}`;
      const codeText = Number.isFinite(code) && code > 0 ? String(code) : 'ERR';
      return `
        <div class="dcs-feed-row">
          <span class="dcs-feed-dot ${dotCls}" title="HTTP ${esc(codeText)}" aria-label="HTTP ${esc(codeText)}"></span>
          <div class="dcs-feed-main">
            <div class="dcs-feed-top">
              <span class="dcs-feed-flight">${esc(ev.flight_number || '—')}</span>
              <span class="dcs-feed-route">${route} · ${esc(formatMskTime(ev.scheduled_time))}</span>
              <span class="dcs-bucket-pill ${pillCls}">${pillLabel}</span>
            </div>
            <div class="dcs-feed-pax">${esc(ev.passenger_name || '—')}</div>
          </div>
          <div class="dcs-feed-right">
            <span class="dcs-feed-pnr">${esc(ev.pnr || '—')} · ${esc(ev.seat || '—')}</span>
            <span class="dcs-feed-code">${esc(codeText)}</span>
          </div>
        </div>
      `;
    }).join('');
  }

  function clampBurst(val) {
    const n = parseInt(val, 10);
    if (!Number.isFinite(n)) return 500;
    return Math.max(1, Math.min(5000, n));
  }

  function syncBurstChips(count) {
    document.querySelectorAll('.dcs-burst-chip[data-burst]').forEach((chip) => {
      const chipVal = parseInt(chip.dataset.burst, 10);
      chip.classList.toggle('active', chipVal === count);
    });
  }

  function renderDbSub() {
    const el = $('dcs-kpi-flights-db');
    if (!el) return;
    if (dbFlightsCount !== null) {
      const paxPart = dbPassesCount !== null ? ` · посадочных: ${fmtInt(dbPassesCount)}` : '';
      el.textContent = `в БД: ${fmtInt(dbFlightsCount)}${paxPart}`;
    } else {
      el.textContent = 'в БД: —';
    }
  }

  function renderStatus(rs) {
    isRunning = !!rs.running;

    const busy = Math.max(0, Number(rs.busy_passengers) || 0);
    const activeFlights = Math.max(0, Number(rs.active_flights) || 0);
    const sentTotal = Math.max(0, Number(rs.sent_total) || 0);
    const targetRate = isNum(rs.rate_per_sec) ? Number(rs.rate_per_sec) : currentRate();
    const actualRate = isNum(rs.actual_rate_per_sec) ? Number(rs.actual_rate_per_sec) : 0;

    lastPillRate = isRunning ? (actualRate > 0 ? actualRate : targetRate) : targetRate;
    renderToggleAndPill(isRunning, lastPillRate);

    // Sync rate control only when user is not actively editing it
    const activeEl = document.activeElement;
    const editingRate = activeEl === $('dcs-rate-slider') || activeEl === $('dcs-rate-input');
    if (!editingRate && Date.now() > rateDirtyUntil && isNum(rs.rate_per_sec)) {
      applyRateToInputs(rs.rate_per_sec);
    }

    // Sidebar counter
    const cnt = $('count-dcs');
    if (cnt) cnt.textContent = String(sentTotal > 0 ? sentTotal : busy);

    // KPI 1: Flights in window + DB counts
    if ($('dcs-kpi-flights')) $('dcs-kpi-flights').textContent = fmtInt(activeFlights);
    renderDbSub();

    // KPI 2: Throughput rate
    if ($('dcs-kpi-rate')) $('dcs-kpi-rate').textContent = fmtRate(actualRate);
    if ($('dcs-kpi-rate-target')) $('dcs-kpi-rate-target').textContent = `настройка: ${fmtRate(targetRate)} рег/с`;

    // Backend-reported stream error (non-noisy)
    lastErrorText = rs.last_error ? String(rs.last_error) : '';
    renderErrorLine();

    // Live panels
    renderFlights(rs.top_flights);
    renderFeed(rs.recent_events, isRunning);
  }

  async function refreshBackendSnapshot() {
    try {
      const c = connCfg();
      const params = { limit: '1' };
      if (c.target_url) params.target_url = c.target_url;
      if (c.api_key) params.api_key = c.api_key;
      const snap = await req(`${EMU_BASE}/api/dcs/backend-snapshot?` + new URLSearchParams(params).toString());
      if (snap && snap.connected && snap.stats) {
        dbFlightsCount = Number(snap.stats.flights_count ?? 0);
        dbPassesCount = Number(snap.stats.check_ins_count ?? snap.stats.passes_count ?? 0);
        renderDbSub();
      }
    } catch {
      // silent during background poll
    }
  }

  async function syncConnectionPlaceholder() {
    if (defaultsSynced) return;
    defaultsSynced = true;
    try {
      const s = await req(`${EMU_BASE}/api/dcs/status`);
      if (s && s.target_url && $('dcs-target')) {
        $('dcs-target').placeholder = `Из .env (${s.target_url})`;
      }
    } catch {
      // silent
    }
  }

  async function refreshRolling(forceSnapshot = false) {
    try {
      const rs = await req(`${EMU_BASE}/api/dcs/rolling/status`);
      renderStatus(rs);
    } catch {
      // silent during background poll
    }

    const shouldSnap = forceSnapshot || pollCounter % SNAPSHOT_EVERY === 0;
    pollCounter += 1;
    if (shouldSnap) {
      await refreshBackendSnapshot();
    }
  }

  async function sendLiveRate(rate) {
    try {
      const rs = await req(`${EMU_BASE}/api/dcs/rolling/rate`, { rate_per_sec: rate });
      localErrorText = '';
      renderErrorLine();
      renderStatus(rs);
    } catch (e) {
      showToast(e.message, true);
    }
  }

  function scheduleRateUpdate(rawVal, immediate = false) {
    const rate = clampRate(rawVal);
    applyRateToInputs(rate);
    rateDirtyUntil = Date.now() + 2500;
    if ($('dcs-kpi-rate-target')) {
      $('dcs-kpi-rate-target').textContent = `настройка: ${fmtRate(rate)} рег/с`;
    }
    clearTimeout(rateDebounceTimer);
    if (immediate) {
      sendLiveRate(rate);
    } else {
      rateDebounceTimer = setTimeout(() => sendLiveRate(rate), 220);
    }
  }

  // ---- Event Listeners ----
  $('dcs-rate-slider')?.addEventListener('input', (e) => {
    scheduleRateUpdate(e.target.value, false);
  });

  $('dcs-rate-slider')?.addEventListener('change', (e) => {
    scheduleRateUpdate(e.target.value, true);
  });

  $('dcs-rate-input')?.addEventListener('input', (e) => {
    const raw = parseFloat(e.target.value);
    if (!Number.isFinite(raw)) return;
    const clamped = clampRate(raw);
    if ($('dcs-rate-slider')) $('dcs-rate-slider').value = String(clamped);
    syncPresetChips(clamped);
    rateDirtyUntil = Date.now() + 2500;
    if ($('dcs-kpi-rate-target')) {
      $('dcs-kpi-rate-target').textContent = `настройка: ${fmtRate(clamped)} рег/с`;
    }
    clearTimeout(rateDebounceTimer);
    rateDebounceTimer = setTimeout(() => sendLiveRate(clamped), 300);
  });

  $('dcs-rate-input')?.addEventListener('change', (e) => {
    scheduleRateUpdate(e.target.value, true);
  });

  document.querySelectorAll('.dcs-preset-chip[data-rate]').forEach((chip) => {
    chip.addEventListener('click', () => {
      scheduleRateUpdate(chip.dataset.rate, true);
    });
  });

  $('dcs-burst-count')?.addEventListener('input', (e) => {
    const raw = parseInt(e.target.value, 10);
    if (Number.isFinite(raw)) syncBurstChips(raw);
  });

  document.querySelectorAll('.dcs-burst-chip[data-burst]').forEach((chip) => {
    chip.addEventListener('click', () => {
      const val = clampBurst(chip.dataset.burst);
      if ($('dcs-burst-count')) $('dcs-burst-count').value = String(val);
      syncBurstChips(val);
    });
  });

  $('btn-dcs-burst')?.addEventListener('click', async () => {
    if (burstBusy) return;
    const btn = $('btn-dcs-burst');
    const count = clampBurst($('dcs-burst-count')?.value);
    if ($('dcs-burst-count')) $('dcs-burst-count').value = String(count);
    syncBurstChips(count);

    burstBusy = true;
    if (btn) {
      btn.disabled = true;
      btn.textContent = `Добавление (${fmtInt(count)})…`;
    }
    localErrorText = '';
    renderErrorLine();

    try {
      const c = connCfg();
      const res = await req(`${EMU_BASE}/api/dcs/rolling/burst`, {
        count,
        target_url: c.target_url,
        api_key: c.api_key,
      });
      if (res.state) renderStatus(res.state);
      await refreshBackendSnapshot();
      showToast(`Добавлено ${fmtInt(res.accepted ?? res.sent ?? 0)} пасс. за ${res.elapsed_sec ?? 0} с`);
    } catch (e) {
      localErrorText = e.message || 'Не удалось добавить пассажиров';
      renderErrorLine();
      showToast(localErrorText, true);
    } finally {
      burstBusy = false;
      if (btn) {
        btn.disabled = false;
        btn.textContent = 'Добавить сейчас';
      }
    }
  });

  $('btn-dcs-toggle')?.addEventListener('click', async () => {
    if (toggleBusy) return;
    const btn = $('btn-dcs-toggle');
    toggleBusy = true;
    if (btn) btn.disabled = true;
    localErrorText = '';
    renderErrorLine();

    try {
      if (isRunning) {
        await req(`${EMU_BASE}/api/dcs/rolling/stop`, {});
        showToast('Поток DCS остановлен');
      } else {
        const c = connCfg();
        const rate = currentRate();
        await req(`${EMU_BASE}/api/dcs/rolling/start`, {
          target_url: c.target_url,
          api_key: c.api_key,
          rate_per_sec: rate,
        });
        showToast(`Поток запущен (${fmtRate(rate)} рег/с)`);
      }
      await refreshRolling(true);
    } catch (e) {
      localErrorText = e.message || 'Не удалось переключить поток';
      renderErrorLine();
      showToast(localErrorText, true);
    } finally {
      toggleBusy = false;
      if (btn) btn.disabled = false;
      renderToggleAndPill(isRunning, isRunning ? lastPillRate : currentRate());
    }
  });

  syncConnectionPlaceholder();
  refreshRolling(true);
  setInterval(() => refreshRolling(false), POLL_MS);
})();
