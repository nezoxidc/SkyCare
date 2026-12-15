(() => {
  const $ = (id) => document.getElementById(id);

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
    if (!res.ok) throw new Error(data?.error?.message || data?.detail || `HTTP ${res.status}`);
    return data;
  }

  function cfg() {
    return {
      target_url: ($('dcs-target')?.value || 'http://127.0.0.1:8080').trim(),
      api_key: ($('dcs-key')?.value || 'skycare-dcs-demo-key').trim(),
      interval_sec: parseFloat($('dcs-interval')?.value || '3.0'),
      jitter_sec: parseFloat($('dcs-jitter')?.value || '1.0'),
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
      if (obj.http_status === 200) showBanner('ok', `HTTP 200 — Принято и сохранено в PostgreSQL (${obj.duration_ms ?? '?'} мс)`);
      else if (obj.http_status === 409) showBanner('warn', `HTTP 409 — Дубль отклонён (${obj.body?.error?.code || 'DUPLICATE_CHECK_IN'})`);
      else if (obj.http_status === 404) showBanner('warn', `HTTP 404 — Рейс не найден в БД. Сначала сотрудник авиакомпании должен загрузить расписание рейсов.`);
      else if (obj.http_status === 400) showBanner('err', `HTTP 400 — Ошибка валидации: ${obj.body?.error?.message || 'проверьте поля'}`);
      else showBanner('err', `HTTP ${obj.http_status} — ${obj.error || obj.body?.error?.message || 'ошибка'}`);
    }
  }

  let defaultsSynced = false;
  let webUrlResolved = `${window.location.protocol}//${window.location.hostname}:8082/`;

  function applyResolvedHostLinks(frontendPort) {
    const port = String(frontendPort || '8082').trim();
    const proto = window.location.protocol;
    const host = window.location.hostname;
    const isDefaultPort = (proto === 'http:' && port === '80') || (proto === 'https:' && port === '443');
    webUrlResolved = isDefaultPort ? `${proto}//${host}/` : `${proto}//${host}:${port}/`;
    const swaggerUrl = `${webUrlResolved}swagger-ui.html`;
    document.querySelectorAll('[data-web-link]').forEach((a) => { a.href = webUrlResolved; });
    document.querySelectorAll('[data-swagger-link]').forEach((a) => { a.href = swaggerUrl; });
  }

  async function refreshBackendSnapshot() {
    try {
      const c = cfg();
      const qs = new URLSearchParams({ target_url: c.target_url, api_key: c.api_key, limit: '8' });
      const snap = await req('/api/dcs/backend-snapshot?' + qs.toString());
      const badge = $('dcs-backend-badge');
      if (snap.connected && snap.stats) {
        if (badge) {
          badge.textContent = `PostgreSQL подключён`;
          badge.className = 'badge badge-ok';
        }
        if ($('pg-flights')) $('pg-flights').textContent = String(snap.stats.flights_count ?? 0);
        if ($('pg-passengers')) $('pg-passengers').textContent = String(snap.stats.passengers_count ?? 0);
        if ($('pg-checkins')) $('pg-checkins').textContent = String(snap.stats.check_ins_count ?? 0);
        if ($('pg-dups')) $('pg-dups').textContent = String(snap.stats.duplicates_rejected ?? 0);

        const s2 = $('step2-badge');
        if (s2) {
          if ((snap.stats.flights_count || 0) > 0) {
            s2.textContent = `В БД: ${snap.stats.flights_count}`;
            s2.className = 'badge badge-ok';
          } else {
            s2.textContent = 'Ожидает';
            s2.className = 'badge badge-muted';
          }
        }

        const tbody = $('dcs-recent-body');
        if (tbody) {
          const rows = snap.recent || [];
          if (!rows.length) {
            tbody.innerHTML = '<tr><td colspan="4" style="text-align:center; color:var(--muted); padding:20px">В таблице check_ins пока 0 записей. Нажмите «▶ Старт потока» или «+1 запись».</td></tr>';
          } else {
            tbody.innerHTML = rows.map(r => `
              <tr>
                <td>
                  <strong class="mono">${esc(r.flight_number)}</strong>
                  <div style="font-size:11px; color:var(--muted)">${esc(r.origin)}→${esc(r.destination)} · ${esc(r.flight_date)}</div>
                </td>
                <td>
                  <strong>${esc(r.surname)} ${esc(r.given_name)}</strong>
                  <div style="font-size:11px; color:var(--muted)">${esc(r.citizenship)} · ${esc(r.document_type)}</div>
                </td>
                <td class="mono">${esc(r.pnr)} / ${esc(r.seat)}</td>
                <td>
                  <button class="btn btn-sm" type="button" data-copy-bc="${esc(r.barcode)}">Копировать BCBP</button>
                </td>
              </tr>
            `).join('');
            tbody.querySelectorAll('[data-copy-bc]').forEach(btn => {
              btn.addEventListener('click', async () => {
                try {
                  await navigator.clipboard.writeText(btn.dataset.copyBc);
                  showToast(`Штрихкод скопирован — вставьте его на ${webUrlResolved}`);
                } catch {
                  showToast(btn.dataset.copyBc);
                }
              });
            });
          }
        }
      } else {
        if (badge) {
          badge.textContent = '○ Нет связи с SkyCare Backend';
          badge.className = 'badge badge-err';
        }
      }
    } catch {}
  }

  async function refreshDcs() {
    try {
      const s = await req('/api/dcs/status');
      if (!defaultsSynced) {
        defaultsSynced = true;
        if (s.target_url && $('dcs-target')) $('dcs-target').value = s.target_url;
        applyResolvedHostLinks(s.frontend_port);
      }
      if ($('dcs-target-preview')) $('dcs-target-preview').textContent = $('dcs-target')?.value || s.target_url;

      const badge = $('dcs-stream-badge');
      if (badge) {
        badge.textContent = s.running ? `● Поток идёт (${s.interval_sec}с ±${s.jitter_sec}с)` : 'Поток остановлен';
        badge.className = 'badge ' + (s.running ? 'badge-ok' : 'badge-muted');
      }
      const s3 = $('step3-badge');
      if (s3) {
        s3.textContent = s.running ? 'Идёт поток' : (s.sent_total > 0 ? `Отправлено: ${s.sent_total}` : 'Готов');
        s3.className = 'badge ' + (s.running || s.accepted > 0 ? 'badge-ok' : 'badge-muted');
      }
      const cnt = $('count-dcs');
      if (cnt) cnt.textContent = String(s.sent_total || 0);

      const s1 = $('step1-badge');
      const info = $('dcs-dataset-info');
      if (s.dataset) {
        if (s1) { s1.textContent = 'Готово'; s1.className = 'badge badge-ok'; }
        if (info) {
          info.textContent =
            `Датасет (${s.dataset.generated_at}): пассажиров ${s.dataset.passengers_count}, рейсов ${s.dataset.flights_count}, регистраций ${s.dataset.check_ins_count}. ` +
            `Отправлено за сессию: ${s.sent_total} (принято: ${s.accepted}, дубли 409: ${s.duplicates}, ошибки: ${s.errors}).`;
        }
      } else {
        if (s1) { s1.textContent = 'Не создан'; s1.className = 'badge badge-muted'; }
        if (info) info.textContent = 'Датасет ещё не сгенерирован. Нажмите Шаг 1 («Сгенерировать датасет»).';
      }
      if (s.last_response && s.running) showOut(s.last_response);
    } catch {}
    await refreshBackendSnapshot();
  }

  function makeTemplate(kind) {
    const tag = String(Date.now()).slice(-6);
    const tomorrow = new Date(Date.now() + 86400000).toISOString().slice(0, 10);
    if (kind === 'ru') {
      return {
        event_id: `MANUAL-RU-${tag}`,
        flight_number: 'S71001',
        flight_date: tomorrow,
        flight: {
          flight_number: 'S71001',
          carrier: 'S7',
          flight_date: tomorrow,
          origin: 'DME',
          destination: 'OVB',
          scheduled_departure: `${tomorrow}T10:30:00`,
          aircraft_type: 'A320neo',
          capacity: 180,
          status: 'scheduled'
        },
        passenger: {
          external_id: `PAX-MANUAL-${tag}`,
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
        barcode: `M1SMIRNOV/ARTEM       ER${tag.slice(1, 6)} DMEOVBS7 1001 343Y012A0042 000`,
        provider: 's7_dcs'
      };
    }
    if (kind === 'de') {
      return {
        event_id: `MANUAL-DE-${tag}`,
        flight_number: 'S71025',
        flight_date: tomorrow,
        flight: {
          flight_number: 'S71025',
          carrier: 'S7',
          flight_date: tomorrow,
          origin: 'DME',
          destination: 'IST',
          scheduled_departure: `${tomorrow}T14:20:00`,
          aircraft_type: 'A321neo',
          capacity: 204,
          status: 'scheduled'
        },
        passenger: {
          external_id: `PAX-DE-${tag}`,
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
        barcode: `M1MULLER/LUKAS        ED${tag.slice(1, 6)} DMEISTS7 1025 343Y008F0019 000`,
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
    showToast('Подставлен валидный шаблон (гражданин РФ)');
  });
  $('btn-tpl-de')?.addEventListener('click', () => {
    $('dcs-custom-json').value = JSON.stringify(makeTemplate('de'), null, 2);
    showToast('Подставлен валидный шаблон (иностранец DE)');
  });
  $('btn-tpl-bad')?.addEventListener('click', () => {
    $('dcs-custom-json').value = JSON.stringify(makeTemplate('bad'), null, 2);
    showToast('Подставлен невалидный JSON (ожидается 400)');
  });

  $('btn-dcs-refresh-db')?.addEventListener('click', async () => {
    await refreshBackendSnapshot();
    showToast('Сводка из PostgreSQL обновлена');
  });

  $('btn-dcs-gen')?.addEventListener('click', async () => {
    showBanner('warn', 'Генерация 100 000 пассажиров, 9 000 рейсов и ~38 000 регистраций…');
    try {
      const res = await req('/api/dcs/dataset/generate', {});
      showOut(res);
      showBanner('ok', `Датасет создан за ${res.dataset.elapsed_sec} с (seed=${res.seed})`);
      showToast('Датасет сгенерирован');
      await refreshDcs();
    } catch (e) {
      showBanner('err', e.message);
      showOut({ error: e.message });
    }
  });

  $('btn-dcs-push-flights')?.addEventListener('click', async () => {
    showBanner('warn', 'Отправка расписания рейсов S7 в PostgreSQL…');
    try {
      const c = cfg();
      const res = await req('/api/dcs/push/flights', { target_url: c.target_url, api_key: c.api_key, limit: 1000, sync_to_board: true });
      showOut(res);
      showBanner('ok', `Загружено ${res.flights_sent} рейсов в PostgreSQL (+${res.board_synced} на табло) за ${res.elapsed_sec} с`);
      showToast('Расписание загружено');
      await refreshDcs();
    } catch (e) {
      showBanner('err', e.message);
      showOut({ error: e.message });
    }
  });

  $('btn-dcs-start')?.addEventListener('click', async () => {
    try {
      showOut(await req('/api/dcs/stream/start', cfg()));
      showBanner('ok', 'Фоновый поток регистраций S7 запущен');
      await refreshDcs();
    } catch (e) {
      showBanner('err', e.message);
      showOut({ error: e.message });
    }
  });

  $('btn-dcs-stop')?.addEventListener('click', async () => {
    try {
      showOut(await req('/api/dcs/stream/stop', {}));
      showBanner('warn', 'Поток остановлен');
      await refreshDcs();
    } catch (e) {
      showOut({ error: e.message });
    }
  });

  $('btn-dcs-send-one')?.addEventListener('click', async () => {
    try {
      const c = cfg();
      const r = await req('/api/dcs/send-one', { target_url: c.target_url, api_key: c.api_key });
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
      const r = await req('/api/dcs/send-duplicate', { target_url: c.target_url, api_key: c.api_key });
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
      const r = await req('/api/dcs/send-one', { target_url: c.target_url, api_key: c.api_key, custom_payload: parsed });
      showOut(r.result);
      await refreshDcs();
    } catch (e) {
      showBanner('err', e.message);
      showOut({ error: e.message });
    }
  });

  $('btn-dcs-load')?.addEventListener('click', async () => {
    showBanner('warn', 'Выполняется нагрузочный прогон 500 регистраций (12 потоков)…');
    try {
      const c = cfg();
      const res = await req('/api/dcs/load-test', { target_url: c.target_url, api_key: c.api_key, count: 500, concurrency: 12 });
      showOut(res);
      showBanner('ok', `Готово: ${res.sent} шт. за ${res.elapsed_sec} с (${res.throughput_rps} req/s ≈ ${(res.projected_per_day / 1e6).toFixed(1)} млн/сут, p95=${res.latency_ms.p95} мс)`);
      await refreshDcs();
    } catch (e) {
      showBanner('err', e.message);
      showOut({ error: e.message });
    }
  });

  setInterval(refreshDcs, 2500);
  refreshDcs();
})();
