(() => {
  const EMU_BASE = window.location.pathname.startsWith('/emulators-gate') ? '/emulators-gate' : '';
  const $ = (id) => document.getElementById(id);

  if ($('link-download-flights')) {
    $('link-download-flights').href = `${EMU_BASE}/api/dcs/dataset/flights.json`;
  }

  const esc = (v) => String(v ?? '').replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');

  function showToast(msg) {
    const t = $('toast');
    if (!t) return;
    t.textContent = msg;
    t.classList.add('visible');
    clearTimeout(t._tm);
    t._tm = setTimeout(() => t.classList.remove('visible'), 2600);
  }

  async function req(url, body) {
    const res = await fetch(url, body !== undefined
      ? { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) }
      : { method: 'GET' });
    const data = await res.json().catch(() => ({ raw: res.status }));
    if (!res.ok) throw new Error(data?.error?.message || data?.detail || `Ошибка ${res.status}`);
    return data;
  }

  function cfg() {
    return {
      target_url: ($('dcs-target')?.value || '').trim(),
      api_key: ($('dcs-key')?.value || '').trim(),
      interval_sec: Math.max(0.05, parseFloat($('dcs-interval')?.value || '3.0') || 3.0),
      jitter_sec: Math.max(0, parseFloat($('dcs-jitter')?.value || '1.0') || 0),
      batch_size: Math.max(1, Math.min(50, parseInt($('dcs-batch')?.value || '1', 10) || 1)),
      order_mode: $('dcs-order')?.value || 'nearest_first',
      unique_only: $('dcs-unique') ? $('dcs-unique').checked : true,
      max_events: Math.max(0, parseInt($('dcs-max')?.value || '0', 10) || 0),
    };
  }

  function showBanner(kind, text) {
    const b = $('dcs-result-banner');
    if (!b) return;
    b.style.display = 'block';
    b.className = 'result-line ' + kind;
    b.textContent = text;
  }

  function showOut(obj) {
    const el = $('dcs-last-out');
    if (el) el.textContent = JSON.stringify(obj, null, 2);
    if (obj && typeof obj.http_status === 'number') {
      if (obj.http_status === 200) showBanner('ok', `Регистрация принята и сохранена (${obj.duration_ms ?? '?'} мс)`);
      else if (obj.http_status === 409) showBanner('warn', 'Дубликат отклонён: эта регистрация уже есть в системе');
      else if (obj.http_status === 404) showBanner('warn', 'Рейс не найден. Сначала отправьте расписание рейсов кнопкой «Отправить расписание рейсов».');
      else if (obj.http_status === 400) showBanner('err', `Ошибка проверки данных: ${obj.body?.error?.message || 'проверьте поля'}`);
      else showBanner('err', obj.error || obj.body?.error?.message || `Ошибка обработки (${obj.http_status})`);
    }
  }

  let defaultsSynced = false;

  async function refreshBackendSnapshot() {
    try {
      const c = cfg();
      const params = { limit: '8' };
      if (c.target_url) params.target_url = c.target_url;
      if (c.api_key) params.api_key = c.api_key;
      const qs = new URLSearchParams(params);
      const snap = await req(`${EMU_BASE}/api/dcs/backend-snapshot?` + qs.toString());
      if (snap.connected && snap.stats) {
        const flCount = Number(snap.stats.flights_count ?? 0);
        if ($('pg-flights')) $('pg-flights').textContent = String(flCount);
        if ($('pg-passengers')) $('pg-passengers').textContent = String(snap.stats.passengers_count ?? snap.stats.check_ins_count ?? 0);
        if ($('pg-checkins')) $('pg-checkins').textContent = String(snap.stats.check_ins_count ?? 0);
        if ($('pg-dups')) $('pg-dups').textContent = String(snap.stats.duplicates_rejected ?? 0);
        const s2 = $('step2-badge');
        if (s2) {
          s2.textContent = flCount > 0 ? `В системе: ${flCount}` : 'Ожидает';
          s2.className = 'badge ' + (flCount > 0 ? 'badge-ok' : 'badge-muted');
        }

        const tbody = $('dcs-recent-body');
        if (tbody) {
          const rows = snap.recent || [];
          if (!rows.length) {
            tbody.innerHTML = '<tr><td colspan="4" class="empty-state">Принятых регистраций пока нет. Запустите поток или отправьте одну запись.</td></tr>';
          } else {
            tbody.innerHTML = rows.map(r => {
              const paxName = r.full_name || [r.surname, r.given_name].filter(Boolean).join(' ') || '—';
              const paxMeta = [r.phone, r.citizenship, r.document_type].filter(Boolean).join(' · ');
              return `
              <tr>
                <td>
                  <strong class="mono">${esc(r.flight_number)}</strong>
                  <div style="font-size:11px; color:var(--muted)">${esc(r.origin)}→${esc(r.destination)} · ${esc(r.flight_date)}</div>
                </td>
                <td>
                  <strong>${esc(paxName)}</strong>
                  ${paxMeta ? `<div style="font-size:11px; color:var(--muted)">${esc(paxMeta)}</div>` : ''}
                </td>
                <td class="mono">${esc(r.pnr)} / ${esc(r.seat)}</td>
                <td>
                  <button class="btn btn-sm" type="button" data-copy-bc="${esc(r.barcode)}">Копировать</button>
                </td>
              </tr>
            `;
            }).join('');
            tbody.querySelectorAll('[data-copy-bc]').forEach(btn => {
              btn.addEventListener('click', async () => {
                try {
                  await navigator.clipboard.writeText(btn.dataset.copyBc);
                  showToast('Штрихкод посадочного скопирован');
                } catch {
                  showToast(btn.dataset.copyBc);
                }
              });
            });
          }
        }
      }
    } catch {}
  }

  async function refreshDcs() {
    try {
      const s = await req(`${EMU_BASE}/api/dcs/status`);
      if (!defaultsSynced) {
        defaultsSynced = true;
        if (s.target_url && $('dcs-target')) {
          $('dcs-target').placeholder = `Из .env (${s.target_url})`;
        }
      }

      const badge = $('dcs-stream-badge');
      if (badge) {
        badge.textContent = s.running
          ? `Поток идёт (${s.batch_size || 1} шт / ${s.interval_sec}с ±${s.jitter_sec}с)`
          : 'Поток остановлен';
        badge.className = 'badge ' + (s.running ? 'badge-ok' : 'badge-muted');
      }
      const s3 = $('step3-badge');
      if (s3) {
        s3.textContent = s.running ? 'Активен' : (s.sent_total > 0 ? `Отправлено: ${s.sent_total}` : 'Готов');
        s3.className = 'badge ' + (s.running || s.accepted > 0 ? 'badge-ok' : 'badge-muted');
      }
      const cnt = $('count-dcs');
      if (cnt) cnt.textContent = String(s.sent_total || 0);

      const s1 = $('step1-badge');
      const info = $('dcs-dataset-info');
      if (s.dataset) {
        if (s1) { s1.textContent = 'Готово'; s1.className = 'badge badge-ok'; }
        if (info) {
          const rem = typeof s.remaining_unique === 'number' ? ` · осталось уникальных: ${s.remaining_unique}` : '';
          info.textContent =
            `Пассажиров: ${s.dataset.passengers_count} · рейсов: ${s.dataset.flights_count} · регистраций: ${s.dataset.check_ins_count}${rem}` +
            (s.sent_total > 0 ? ` · отправлено: ${s.sent_total} (принято: ${s.accepted}, дубли: ${s.duplicates}, ошибки: ${s.errors})` : '');
        }
      } else {
        if (s1) { s1.textContent = 'Не создан'; s1.className = 'badge badge-muted'; }
        if (info) info.textContent = 'Датасет ещё не создан — нажмите «Сгенерировать датасет».';
      }
      if (s.last_response && s.running) showOut(s.last_response);
    } catch {}
    try {
      const rs = await req(`${EMU_BASE}/api/dcs/rolling/status`);
      const s4 = $('step4-badge');
      const rInfo = $('rolling-pool-info');
      if (s4) {
        s4.textContent = rs.running ? `Активен (${rs.avg_target_fill_pct}% посадка)` : (rs.sent_total > 0 ? 'Остановлен' : 'Готов');
        s4.className = 'badge ' + (rs.running ? 'badge-ok' : 'badge-muted');
      }
      if (rInfo && (rs.running || rs.sent_total > 0 || rs.busy_passengers > 0)) {
        rInfo.textContent =
          `Пул: ${rs.pool_size} · в рейсах: ${rs.busy_passengers} · свободно: ${rs.free_passengers} · переиспользовано: ${rs.recycled_total} · ` +
          `рейсов в окне: ${rs.active_flights} · отправлено: ${rs.sent_total} (принято: ${rs.accepted}, ошибки: ${rs.errors})`;
      }
    } catch {}
    await refreshBackendSnapshot();
  }

  function makeTemplate(kind) {
    const tag = String(Date.now()).slice(-6);
    const mskOffsetMs = 3 * 60 * 60 * 1000;
    const tomorrow = new Date(Date.now() + mskOffsetMs + 86400000).toISOString().slice(0, 10);
    if (kind === 'ru') {
      return {
        event_id: `MANUAL-RU-${tag}`,
        flight_number: 'S71001',
        flight_date: tomorrow,
        full_name: 'SMIRNOV ARTEM SERGEEVICH',
        phone: '+79161234567',
        passenger: {
          external_id: `PAX-MANUAL-${tag}`,
          full_name: 'SMIRNOV ARTEM SERGEEVICH',
          surname: 'SMIRNOV',
          given_name: 'ARTEM',
          patronymic: 'SERGEEVICH',
          birth_date: '1999-05-14',
          gender: 'M',
          citizenship: 'RU',
          document_type: 'RU_PASSPORT',
          document_number: `4518${tag}`,
          phone: '+79161234567',
          email: 'artem.smirnov@skycare.test'
        },
        pnr: `R${tag.slice(1, 6)}`,
        seat: '12A',
        compartment: 'Y',
        sequence_number: '0042',
        barcode: `M1SMIRNOV/ARTEM       ER${tag.slice(1, 6)} DMEOVBS7 1001 343Y012A0042 000 TEL:+79161234567`,
        provider: 's7_dcs'
      };
    }
    if (kind === 'de') {
      return {
        event_id: `MANUAL-DE-${tag}`,
        flight_number: 'S71025',
        flight_date: tomorrow,
        full_name: 'MULLER LUKAS',
        phone: '+491701234567',
        passenger: {
          external_id: `PAX-DE-${tag}`,
          full_name: 'MULLER LUKAS',
          surname: 'MULLER',
          given_name: 'LUKAS',
          patronymic: null,
          birth_date: '1991-09-22',
          gender: 'M',
          citizenship: 'DE',
          document_type: 'FOREIGN_PASSPORT',
          document_number: `C01X${tag}`,
          phone: '+491701234567',
          email: 'lukas.muller@skycare.test'
        },
        pnr: `D${tag.slice(1, 6)}`,
        seat: '8F',
        compartment: 'Y',
        sequence_number: '0019',
        barcode: `M1MULLER/LUKAS        ED${tag.slice(1, 6)} DMEISTS7 1025 343Y008F0019 000 TEL:+491701234567`,
        provider: 's7_dcs'
      };
    }
    return {
      event_id: `MANUAL-BAD-${tag}`,
      flight_number: 'S71001',
      flight_date: tomorrow,
      passenger: {
        surname: '',
        given_name: 'TEST',
        birth_date: '2099-01-01',
        gender: 'M',
        citizenship: 'RU',
        document_type: 'RU_PASSPORT',
        document_number: '0000'
      },
      pnr: 'BAD123',
      seat: '1A',
      barcode: 'INVALID'
    };
  }

  $('btn-tpl-ru')?.addEventListener('click', () => {
    $('dcs-custom-json').value = JSON.stringify(makeTemplate('ru'), null, 2);
    showToast('Подставлен шаблон пассажира РФ');
  });
  $('btn-tpl-de')?.addEventListener('click', () => {
    $('dcs-custom-json').value = JSON.stringify(makeTemplate('de'), null, 2);
    showToast('Подставлен шаблон иностранного пассажира');
  });
  $('btn-tpl-bad')?.addEventListener('click', () => {
    $('dcs-custom-json').value = JSON.stringify(makeTemplate('bad'), null, 2);
    showToast('Подставлен некорректный шаблон для проверки валидации');
  });

  $('btn-dcs-refresh-db')?.addEventListener('click', async () => {
    await refreshBackendSnapshot();
    showToast('Список обновлён');
  });

  $('btn-dcs-gen')?.addEventListener('click', async () => {
    const winH = Math.max(1, Math.min(72, parseInt($('dcs-win-hours')?.value || '48', 10) || 48));
    const paxPer = Math.max(10, Math.min(300, parseInt($('dcs-pax-flight')?.value || '200', 10) || 200));
    showBanner('warn', `Генерация уникальных пассажиров (окно ${winH} ч МСК, до ${paxPer} пасс./рейс)…`);
    try {
      const res = await req(`${EMU_BASE}/api/dcs/dataset/generate`, {
        checkins_window_hours: winH,
        pax_per_flight: paxPer,
      });
      showOut(res);
      showBanner('ok', `Датасет готов за ${res.dataset.elapsed_sec} с (${res.dataset.check_ins_count} уникальных регистраций)`);
      showToast('Датасет готов');
      await refreshDcs();
    } catch (e) {
      showBanner('err', e.message);
      showOut({ error: e.message });
    }
  });

  $('btn-dcs-push-flights')?.addEventListener('click', async () => {
    const c = cfg();
    const rawLimit = parseInt($('dcs-flights-limit')?.value || '1000', 10);
    const limit = Number.isFinite(rawLimit) ? Math.max(1, Math.min(10000, rawLimit)) : 1000;
    showBanner('warn', `Отправка расписания рейсов (${limit} шт.) в SkyCare по X-Api-Key…`);
    try {
      const res = await req(`${EMU_BASE}/api/dcs/push/flights`, {
        target_url: c.target_url,
        api_key: c.api_key,
        limit,
      });
      showOut(res);
      showBanner('ok', `Отправлено рейсов: ${res.flights_sent} за ${res.elapsed_sec} с`);
      showToast(`Расписание отправлено (${res.flights_sent} рейсов)`);
      await refreshDcs();
    } catch (e) {
      showBanner('err', e.message);
      showOut({ error: e.message });
    }
  });

  $('btn-dcs-start')?.addEventListener('click', async () => {
    try {
      showOut(await req(`${EMU_BASE}/api/dcs/stream/start`, cfg()));
      showBanner('ok', 'Фоновый поток регистраций запущен');
      await refreshDcs();
    } catch (e) {
      showBanner('err', e.message);
      showOut({ error: e.message });
    }
  });

  $('btn-dcs-stop')?.addEventListener('click', async () => {
    try {
      showOut(await req(`${EMU_BASE}/api/dcs/stream/stop`, {}));
      showBanner('warn', 'Поток остановлен');
      await refreshDcs();
    } catch (e) {
      showOut({ error: e.message });
    }
  });

  $('btn-dcs-send-one')?.addEventListener('click', async () => {
    try {
      const c = cfg();
      const r = await req(`${EMU_BASE}/api/dcs/send-one`, {
        target_url: c.target_url,
        api_key: c.api_key,
        order_mode: c.order_mode,
        unique_only: c.unique_only,
      });
      showOut(r.result);
      await refreshDcs();
    } catch (e) {
      showBanner('err', e.message);
      showOut({ error: e.message });
    }
  });

  $('btn-dcs-dup')?.addEventListener('click', async () => {
    try {
      const c = cfg();
      const r = await req(`${EMU_BASE}/api/dcs/send-duplicate`, { target_url: c.target_url, api_key: c.api_key });
      showOut(r.result);
      await refreshDcs();
    } catch (e) {
      showBanner('err', e.message);
      showOut({ error: e.message });
    }
  });

  $('btn-dcs-send-custom')?.addEventListener('click', async () => {
    try {
      const raw = ($('dcs-custom-json')?.value || '').trim();
      if (!raw) throw new Error('Выберите шаблон или вставьте JSON');
      const parsed = JSON.parse(raw);
      const c = cfg();
      const r = await req(`${EMU_BASE}/api/dcs/send-one`, { target_url: c.target_url, api_key: c.api_key, custom_payload: parsed });
      showOut(r.result);
      await refreshDcs();
    } catch (e) {
      showBanner('err', e.message);
      showOut({ error: e.message });
    }
  });

  $('btn-dcs-load')?.addEventListener('click', async () => {
    const c = cfg();
    const cnt = Math.max(10, Math.min(10000, parseInt($('dcs-load-count')?.value || '500', 10) || 500));
    showBanner('warn', `Выполняется нагрузочный прогон (${cnt} уникальных регистраций)…`);
    try {
      const res = await req(`${EMU_BASE}/api/dcs/load-test`, {
        target_url: c.target_url,
        api_key: c.api_key,
        count: cnt,
        concurrency: 12,
        order_mode: c.order_mode,
        unique_only: c.unique_only,
      });
      showOut(res);
      showBanner('ok', `Готово: ${res.sent} шт. за ${res.elapsed_sec} с (${res.throughput_rps} req/s, p95=${res.latency_ms.p95} мс)`);
      await refreshDcs();
    } catch (e) {
      showBanner('err', e.message);
      showOut({ error: e.message });
    }
  });

  $('btn-roll-start')?.addEventListener('click', async () => {
    const c = cfg();
    const payload = {
      target_url: c.target_url,
      api_key: c.api_key,
      pool_size: Math.max(100, Math.min(200000, parseInt($('roll-pool')?.value || '30000', 10) || 30000)),
      flights_per_day: 100,
      horizon_hours: 48,
      checkin_open_hours: Math.max(1, Math.min(48, parseInt($('roll-open')?.value || '36', 10) || 36)),
      target_load_pct: Math.max(10, Math.min(100, parseInt($('roll-load')?.value || '92', 10) || 92)),
      cooldown_minutes: Math.max(0, Math.min(1440, parseInt($('roll-cooldown')?.value || '120', 10) || 120)),
      interval_sec: Math.max(0.05, Math.min(60, parseFloat($('roll-interval')?.value || '0.5') || 0.5)),
      batch_size: Math.max(1, Math.min(50, parseInt($('roll-batch')?.value || '5', 10) || 5)),
    };
    showBanner('warn', `Запуск скользящего пула (${payload.pool_size} уникальных пассажиров)…`);
    try {
      const res = await req(`${EMU_BASE}/api/dcs/rolling/start`, payload);
      showOut(res);
      showBanner('ok', `Скользящий пул запущен (свободно: ${res.free_passengers} из ${res.pool_size})`);
      await refreshDcs();
    } catch (e) {
      showBanner('err', e.message);
      showOut({ error: e.message });
    }
  });

  $('btn-roll-stop')?.addEventListener('click', async () => {
    try {
      showOut(await req(`${EMU_BASE}/api/dcs/rolling/stop`, {}));
      showBanner('warn', 'Скользящий пул остановлен');
      await refreshDcs();
    } catch (e) {
      showOut({ error: e.message });
    }
  });

  setInterval(refreshDcs, 2500);
  refreshDcs();
})();
