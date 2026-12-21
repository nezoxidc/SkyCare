(() => {
  const EMU_BASE = window.location.pathname.startsWith('/emulators-gate') ? '/emulators-gate' : '';
  const shared = window.skycareApp || {};
  const $ = shared.$ || ((id) => document.getElementById(id));
  const esc = shared.esc || ((v) => String(v ?? '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;'));
  const api = shared.api || (async (url, options = {}) => {
    const res = await fetch(url, {
      headers: { 'Content-Type': 'application/json', ...(options.headers || {}) },
      ...options,
    });
    const data = await res.json().catch(() => null);
    if (!res.ok) throw new Error(data?.error?.message || data?.detail || `Ошибка ${res.status}`);
    return data;
  });
  const showToast = shared.showToast || (() => {});
  const formatTime = shared.formatTime || ((v) => (v ? String(v).replace('T', ' ').slice(0, 16) : '—'));

  function defaultDepartureLocal() {
    const dt = new Date(Date.now() + (3 + 1) * 60 * 60 * 1000);
    const pad = (n) => String(n).padStart(2, '0');
    return `${dt.getUTCFullYear()}-${pad(dt.getUTCMonth() + 1)}-${pad(dt.getUTCDate())}T${pad(dt.getUTCHours())}:${pad(dt.getUTCMinutes())}`;
  }

  function initTransferTimeDefault() {
    const el = $('tr-dep-time');
    if (el && !el.value) {
      el.value = defaultDepartureLocal();
    }
  }

  function formatDirection(dir) {
    if (dir === 'to_hotel') return 'В отель';
    if (dir === 'to_airport') return 'В аэропорт';
    return dir || '—';
  }

  function formatBaggageType(kind) {
    const map = {
      checked: 'Багаж',
      carry_on: 'Ручная кладь',
      oversized: 'Негабарит',
      fragile: 'Хрупкий',
    };
    return map[kind] || kind || 'Багаж';
  }

  function bookingStatusBadge(status) {
    if (status === 'booked') return '<span class="badge badge-ok">Активна</span>';
    if (status === 'cancelled') return '<span class="badge badge-muted">Отменена</span>';
    return `<span class="badge badge-info">${esc(status || '—')}</span>`;
  }

  function assignmentStatusBadge(status) {
    if (status === 'assigned') return '<span class="badge badge-ok">Назначен</span>';
    if (status === 'cancelled') return '<span class="badge badge-muted">Отменён</span>';
    return `<span class="badge badge-info">${esc(status || '—')}</span>`;
  }

  function storageStatusBadge(status) {
    if (status === 'stored') return '<span class="badge badge-ok">На хранении</span>';
    if (status === 'returned' || status === 'released') return '<span class="badge badge-muted">Выдан</span>';
    return `<span class="badge badge-info">${esc(status || '—')}</span>`;
  }

  function cellStatusBadge(status) {
    if (status === 'available') return '<span class="badge badge-ok">Свободна</span>';
    if (status === 'occupied') return '<span class="badge badge-info">Занята</span>';
    if (status === 'maintenance') return '<span class="badge badge-warn">Обслуживание</span>';
    return `<span class="badge badge-muted">${esc(status || '—')}</span>`;
  }

  // =========================================================================
  // 1. HOTELS (PMS)
  // =========================================================================
  async function refreshHotels() {
    try {
      const data = await api(`${EMU_BASE}/api/hotels`);
      const hotels = Array.isArray(data.hotels) ? data.hotels : [];
      const bookings = Array.isArray(data.bookings) ? data.bookings : [];

      if ($('count-hotels')) $('count-hotels').textContent = String(hotels.length);
      if ($('toggle-hotels-unavail')) $('toggle-hotels-unavail').checked = !!data.simulate_unavailable;
      if ($('wrap-hotels-unavail')) $('wrap-hotels-unavail').classList.toggle('active-alert', !!data.simulate_unavailable);

      const activeHotels = hotels.filter((h) => h.active !== false);
      const totalRooms = hotels.reduce((sum, h) => sum + (Number(h.total_rooms) || 0), 0);
      const freeRooms = activeHotels.reduce((sum, h) => sum + (Number(h.free_rooms) || 0), 0);
      const activeBookings = bookings.filter((b) => b.status !== 'cancelled').length;

      if ($('stat-hotels-total')) $('stat-hotels-total').textContent = `${activeHotels.length} / ${hotels.length}`;
      if ($('stat-hotels-rooms')) $('stat-hotels-rooms').textContent = String(totalRooms);
      if ($('stat-hotels-free')) $('stat-hotels-free').textContent = String(freeRooms);
      if ($('stat-hotels-bookings')) $('stat-hotels-bookings').textContent = String(activeBookings);

      const tbody = $('hotels-body');
      if (tbody) {
        if (!hotels.length) {
          tbody.innerHTML = '<tr><td colspan="6" class="empty-state">Каталог отелей пуст</td></tr>';
        } else {
          tbody.innerHTML = hotels.map((h) => {
            const isActive = h.active !== false;
            const free = Number(h.free_rooms) || 0;
            const occupied = Number(h.occupied_rooms) || 0;
            const freeCls = !isActive ? 'badge-muted' : (free > 0 ? 'badge-ok' : 'badge-warn');
            const addrLine = [h.city, h.address].filter(Boolean).join(', ');
            const contactLine = [h.contact_phone, h.contact_email].filter(Boolean).join(' · ');
            return `
              <tr>
                <td>
                  <div><strong class="mono">${esc(h.id)}</strong> <strong>${esc(h.name)}</strong></div>
                  ${addrLine ? `<div class="sub-meta">${esc(addrLine)}</div>` : ''}
                </td>
                <td><span class="badge badge-info mono">${esc(h.airport_iata || '—')}</span></td>
                <td>
                  <div>${esc(h.partner_name || '—')}</div>
                  ${contactLine ? `<div class="sub-meta mono">${esc(contactLine)}</div>` : ''}
                </td>
                <td>
                  <span class="mono">${occupied}</span> /
                  <span class="badge ${freeCls} mono">${free} своб.</span>
                </td>
                <td>
                  <div class="inline-edit">
                    <input type="number" min="0" max="5000" value="${esc(h.total_rooms)}" data-hotel-rooms="${esc(h.id)}" aria-label="Всего номеров">
                    <button class="btn btn-sm" type="button" data-save-hotel-rooms="${esc(h.id)}">Ок</button>
                  </div>
                </td>
                <td>
                  <div class="status-cell">
                    <span class="badge ${isActive ? 'badge-ok' : 'badge-muted'}">${isActive ? 'Активен' : 'Отключён'}</span>
                    <button class="btn btn-sm" type="button" data-toggle-hotel-active="${esc(h.id)}" data-next-active="${isActive ? 'false' : 'true'}">
                      ${isActive ? 'Выкл' : 'Вкл'}
                    </button>
                  </div>
                </td>
              </tr>`;
          }).join('');
        }
      }

      const bBody = $('hotels-bookings-body');
      if (bBody) {
        if (!bookings.length) {
          bBody.innerHTML = '<tr><td colspan="7" class="empty-state">Бронирований пока нет</td></tr>';
        } else {
          bBody.innerHTML = bookings.map((b) => {
            const flightMeta = [b.flight_number, b.pnr].filter(Boolean).join(' / ') || '—';
            const dates = [b.check_in, b.check_out].filter(Boolean).join(' → ') || '—';
            const canCancel = b.status !== 'cancelled';
            return `
              <tr>
                <td class="mono"><strong>${esc(b.booking_id)}</strong></td>
                <td>
                  <div>${esc(b.hotel_name || b.hotel_id)}</div>
                  ${b.hotel_id ? `<div class="sub-meta mono">${esc(b.hotel_id)}</div>` : ''}
                </td>
                <td>${esc(b.passenger_name || '—')}</td>
                <td class="mono">${esc(flightMeta)}</td>
                <td class="mono">${esc(dates)}</td>
                <td>${bookingStatusBadge(b.status)}</td>
                <td>
                  ${canCancel
                    ? `<button class="btn btn-sm btn-danger" type="button" data-cancel-hotel-booking="${esc(b.booking_id)}">Отменить</button>`
                    : '<span style="color:var(--muted)">—</span>'}
                </td>
              </tr>`;
          }).join('');
        }
      }
    } catch {
      // silent during background poll
    }
  }

  // =========================================================================
  // 2. TRANSFERS
  // =========================================================================
  async function refreshTransfers() {
    try {
      const data = await api(`${EMU_BASE}/api/transfers`);
      const transfers = Array.isArray(data.transfers) ? data.transfers : [];
      const assignments = Array.isArray(data.assignments) ? data.assignments : [];

      if ($('count-transfers')) $('count-transfers').textContent = String(transfers.length);
      if ($('toggle-transfers-unavail')) $('toggle-transfers-unavail').checked = !!data.simulate_unavailable;
      if ($('wrap-transfers-unavail')) $('wrap-transfers-unavail').classList.toggle('active-alert', !!data.simulate_unavailable);

      const totalCap = transfers.reduce((sum, t) => sum + (Number(t.capacity) || 0), 0);
      const freeSeats = transfers
        .filter((t) => t.status === 'scheduled' || t.status === 'boarding')
        .reduce((sum, t) => sum + (Number(t.free_seats) || 0), 0);
      const activeAssignments = assignments.filter((a) => a.status !== 'cancelled').length;

      if ($('stat-tr-total')) $('stat-tr-total').textContent = String(transfers.length);
      if ($('stat-tr-cap')) $('stat-tr-cap').textContent = String(totalCap);
      if ($('stat-tr-free')) $('stat-tr-free').textContent = String(freeSeats);
      if ($('stat-tr-assigned')) $('stat-tr-assigned').textContent = String(activeAssignments);

      const statusOptions = [
        ['scheduled', 'Запланирован'],
        ['boarding', 'Посадка'],
        ['departed', 'Отправлен'],
        ['completed', 'Завершён'],
        ['cancelled', 'Отменён'],
      ];

      const tbody = $('transfers-body');
      if (tbody) {
        if (!transfers.length) {
          tbody.innerHTML = '<tr><td colspan="6" class="empty-state">Список шаттлов пуст</td></tr>';
        } else {
          tbody.innerHTML = transfers.map((t) => {
            const free = Number(t.free_seats) || 0;
            const assigned = Number(t.assigned_count) || 0;
            const bookable = t.status === 'scheduled' || t.status === 'boarding';
            const freeCls = !bookable ? 'badge-muted' : (free > 0 ? 'badge-ok' : 'badge-warn');
            const opts = statusOptions.some(([val]) => val === t.status)
              ? statusOptions
              : [...statusOptions, [t.status, t.status]];
            const selectHtml = opts
              .map(([val, label]) => `<option value="${esc(val)}"${val === t.status ? ' selected' : ''}>${esc(label)}</option>`)
              .join('');
            return `
              <tr>
                <td>
                  <div><strong class="mono">${esc(t.id)}</strong></div>
                  <div class="sub-meta mono">${esc(t.vehicle_number || '—')}</div>
                </td>
                <td>
                  <div><span class="badge badge-info mono">${esc(t.airport_iata || '—')}</span></div>
                  <div class="sub-meta">${esc(formatDirection(t.direction))}</div>
                </td>
                <td>
                  <div>${esc(t.departure_location || '—')} → ${esc(t.arrival_location || '—')}</div>
                  <div class="sub-meta mono">${esc(formatTime(t.departure_time))}</div>
                </td>
                <td>
                  <span class="mono">${assigned}</span> /
                  <span class="badge ${freeCls} mono">${free} своб.</span>
                </td>
                <td>
                  <div class="inline-edit">
                    <input type="number" min="1" max="200" value="${esc(t.capacity)}" data-tr-cap="${esc(t.id)}" aria-label="Вместимость">
                    <button class="btn btn-sm" type="button" data-save-tr-cap="${esc(t.id)}">Ок</button>
                  </div>
                </td>
                <td>
                  <select class="inline-select" data-tr-status="${esc(t.id)}" aria-label="Статус шаттла">
                    ${selectHtml}
                  </select>
                </td>
              </tr>`;
          }).join('');
        }
      }

      const aBody = $('transfers-assignments-body');
      if (aBody) {
        if (!assignments.length) {
          aBody.innerHTML = '<tr><td colspan="6" class="empty-state">Назначений пока нет</td></tr>';
        } else {
          aBody.innerHTML = assignments.map((a) => {
            const flightMeta = [a.flight_number, a.pnr].filter(Boolean).join(' / ') || '—';
            const canCancel = a.status !== 'cancelled';
            return `
              <tr>
                <td class="mono"><strong>${esc(a.assignment_id)}</strong></td>
                <td>
                  <div><strong class="mono">${esc(a.vehicle_number || a.transfer_id)}</strong></div>
                  ${a.route ? `<div class="sub-meta">${esc(a.route)}</div>` : ''}
                </td>
                <td>${esc(a.passenger_name || '—')}</td>
                <td class="mono">${esc(flightMeta)}</td>
                <td>${assignmentStatusBadge(a.status)}</td>
                <td>
                  ${canCancel
                    ? `<button class="btn btn-sm btn-danger" type="button" data-cancel-tr-assign="${esc(a.assignment_id)}">Отменить</button>`
                    : '<span style="color:var(--muted)">—</span>'}
                </td>
              </tr>`;
          }).join('');
        }
      }
    } catch {
      // silent during background poll
    }
  }

  // =========================================================================
  // 3. BAGGAGE STORAGE
  // =========================================================================
  async function refreshBaggage() {
    try {
      const data = await api(`${EMU_BASE}/api/baggage/cells`);
      const cells = Array.isArray(data.cells) ? data.cells : [];
      const storedItems = Array.isArray(data.stored_items) ? data.stored_items : [];

      if ($('count-baggage')) $('count-baggage').textContent = String(cells.length);
      if ($('toggle-baggage-unavail')) $('toggle-baggage-unavail').checked = !!data.simulate_unavailable;
      if ($('wrap-baggage-unavail')) $('wrap-baggage-unavail').classList.toggle('active-alert', !!data.simulate_unavailable);

      const freeCount = cells.filter((c) => c.status === 'available').length;
      const occupiedCount = cells.filter((c) => c.status === 'occupied').length;
      const maintCount = cells.filter((c) => c.status === 'maintenance').length;

      if ($('stat-bag-total')) $('stat-bag-total').textContent = String(cells.length);
      if ($('stat-bag-free')) $('stat-bag-free').textContent = String(freeCount);
      if ($('stat-bag-occupied')) $('stat-bag-occupied').textContent = String(occupiedCount);
      if ($('stat-bag-maint')) $('stat-bag-maint').textContent = String(maintCount);

      const tbody = $('baggage-cells-body');
      if (tbody) {
        if (!cells.length) {
          tbody.innerHTML = '<tr><td colspan="6" class="empty-state">Список ячеек пуст</td></tr>';
        } else {
          tbody.innerHTML = cells.map((c) => {
            const occupantHtml = (c.occupant_name || c.baggage_tag)
              ? `<div>${esc(c.occupant_name || '—')}</div>${c.baggage_tag ? `<div class="sub-meta mono">${esc(c.baggage_tag)}</div>` : ''}`
              : '<span style="color:var(--muted)">Свободна</span>';

            let toggleHtml = '';
            if (c.status === 'available') {
              toggleHtml = `<button class="btn btn-sm" type="button" data-toggle-cell-status="${esc(c.id)}" data-next-status="maintenance">На обслуживание</button>`;
            } else if (c.status === 'maintenance') {
              toggleHtml = `<button class="btn btn-sm" type="button" data-toggle-cell-status="${esc(c.id)}" data-next-status="available">Открыть</button>`;
            } else {
              toggleHtml = '<span class="sub-meta">Выдача в таблице ниже</span>';
            }

            return `
              <tr>
                <td>
                  <div><strong class="mono">${esc(c.cell_number)}</strong></div>
                  <div class="sub-meta mono">${esc(c.id)}</div>
                </td>
                <td><span class="badge badge-info mono">${esc(c.airport_iata || '—')}</span></td>
                <td>${esc(c.location || '—')}</td>
                <td>
                  <div class="inline-edit">
                    <input type="number" min="5" max="150" step="1" value="${esc(c.max_weight_kg)}" data-cell-weight="${esc(c.id)}" aria-label="Макс. вес">
                    <button class="btn btn-sm" type="button" data-save-cell-weight="${esc(c.id)}">Ок</button>
                  </div>
                </td>
                <td>${occupantHtml}</td>
                <td>
                  <div class="status-cell">
                    ${cellStatusBadge(c.status)}
                    ${toggleHtml}
                  </div>
                </td>
              </tr>`;
          }).join('');
        }
      }

      const sBody = $('baggage-stored-body');
      if (sBody) {
        if (!storedItems.length) {
          sBody.innerHTML = '<tr><td colspan="7" class="empty-state">Принятого багажа пока нет</td></tr>';
        } else {
          sBody.innerHTML = storedItems.map((item) => {
            const flightMeta = [item.flight_number, item.pnr].filter(Boolean).join(' / ') || '—';
            const weightStr = item.weight_kg !== null && item.weight_kg !== undefined ? `${item.weight_kg} кг` : '';
            const bagMeta = [formatBaggageType(item.baggage_type), weightStr].filter(Boolean).join(' · ');
            const canRelease = item.status === 'stored';
            return `
              <tr>
                <td class="mono"><strong>${esc(item.storage_id)}</strong></td>
                <td>
                  <div><strong class="mono">${esc(item.cell_number || item.cell_id)}</strong></div>
                  ${item.location ? `<div class="sub-meta">${esc(item.location)}</div>` : ''}
                </td>
                <td>
                  <div class="mono">${esc(item.baggage_tag || '—')}</div>
                  ${bagMeta ? `<div class="sub-meta">${esc(bagMeta)}</div>` : ''}
                </td>
                <td>${esc(item.passenger_name || '—')}</td>
                <td class="mono">${esc(flightMeta)}</td>
                <td>
                  <div>${storageStatusBadge(item.status)}</div>
                  ${item.checked_in_at ? `<div class="sub-meta mono">${esc(formatTime(item.checked_in_at))}</div>` : ''}
                </td>
                <td>
                  ${canRelease
                    ? `<button class="btn btn-sm btn-danger" type="button" data-release-storage="${esc(item.storage_id)}">Выдать</button>`
                    : '<span style="color:var(--muted)">—</span>'}
                </td>
              </tr>`;
          }).join('');
        }
      }
    } catch {
      // silent during background poll
    }
  }

  async function refreshAllPartners() {
    await Promise.all([refreshHotels(), refreshTransfers(), refreshBaggage()]);
  }

  function refreshLogsAndPartners() {
    if (typeof window.skycareRefresh === 'function') {
      return window.skycareRefresh();
    }
    return refreshAllPartners();
  }

  // =========================================================================
  // EVENT HANDLERS — HOTELS
  // =========================================================================
  $('btn-hotels-refresh')?.addEventListener('click', async () => {
    await refreshHotels();
    showToast('Данные отелей обновлены');
  });

  $('toggle-hotels-unavail')?.addEventListener('change', async (e) => {
    try {
      await api(`${EMU_BASE}/api/hotels/settings`, {
        method: 'PUT',
        body: JSON.stringify({ simulate_unavailable: e.target.checked }),
      });
      showToast(e.target.checked ? 'API отелей переведён в режим сбоя 503' : 'API отелей снова доступен');
      await refreshLogsAndPartners();
    } catch (err) {
      showToast(err.message, true);
    }
  });

  async function saveHotelRooms(hotelId) {
    const input = document.querySelector(`input[data-hotel-rooms="${CSS.escape(hotelId)}"]`);
    if (!input) return;
    const totalRooms = Number.parseInt(input.value, 10);
    if (Number.isNaN(totalRooms) || totalRooms < 0) {
      showToast('Укажите корректное количество номеров', true);
      return;
    }
    try {
      await api(`${EMU_BASE}/api/hotels/${encodeURIComponent(hotelId)}`, {
        method: 'PATCH',
        body: JSON.stringify({ total_rooms: totalRooms }),
      });
      showToast(`Квота номеров для ${hotelId} обновлена`);
      await refreshLogsAndPartners();
    } catch (err) {
      showToast(err.message, true);
    }
  }

  $('hotels-body')?.addEventListener('click', async (e) => {
    const saveBtn = e.target.closest('[data-save-hotel-rooms]');
    if (saveBtn) {
      await saveHotelRooms(saveBtn.dataset.saveHotelRooms);
      return;
    }
    const toggleBtn = e.target.closest('[data-toggle-hotel-active]');
    if (toggleBtn) {
      const hotelId = toggleBtn.dataset.toggleHotelActive;
      const nextActive = toggleBtn.dataset.nextActive === 'true';
      try {
        await api(`${EMU_BASE}/api/hotels/${encodeURIComponent(hotelId)}`, {
          method: 'PATCH',
          body: JSON.stringify({ active: nextActive }),
        });
        showToast(nextActive ? `Отель ${hotelId} активирован` : `Отель ${hotelId} отключён`);
        await refreshLogsAndPartners();
      } catch (err) {
        showToast(err.message, true);
      }
    }
  });

  $('hotels-body')?.addEventListener('keydown', async (e) => {
    if (e.key !== 'Enter') return;
    const input = e.target.closest('input[data-hotel-rooms]');
    if (!input) return;
    e.preventDefault();
    await saveHotelRooms(input.dataset.hotelRooms);
  });

  $('hotels-bookings-body')?.addEventListener('click', async (e) => {
    const cancelBtn = e.target.closest('[data-cancel-hotel-booking]');
    if (!cancelBtn) return;
    const bookingId = cancelBtn.dataset.cancelHotelBooking;
    try {
      await api(`${EMU_BASE}/api/hotels/bookings/${encodeURIComponent(bookingId)}/cancel`, { method: 'POST' });
      showToast(`Бронь ${bookingId} отменена`);
      await refreshLogsAndPartners();
    } catch (err) {
      showToast(err.message, true);
    }
  });

  $('form-add-hotel')?.addEventListener('submit', async (e) => {
    e.preventDefault();
    const payload = {
      name: $('h-name').value.trim(),
      airport_iata: $('h-airport').value.trim().toUpperCase(),
      city: $('h-city').value.trim(),
      address: $('h-address').value.trim(),
      total_rooms: Number.parseInt($('h-rooms').value, 10) || 1,
    };
    const partner = $('h-partner').value.trim();
    const phone = $('h-phone').value.trim();
    if (partner) payload.partner_name = partner;
    if (phone) payload.contact_phone = phone;

    try {
      await api(`${EMU_BASE}/api/hotels`, {
        method: 'POST',
        body: JSON.stringify(payload),
      });
      e.target.reset();
      if ($('h-rooms')) $('h-rooms').value = '30';
      showToast(`Отель «${payload.name}» добавлен`);
      await refreshLogsAndPartners();
    } catch (err) {
      showToast(err.message, true);
    }
  });

  // =========================================================================
  // EVENT HANDLERS — TRANSFERS
  // =========================================================================
  $('btn-transfers-refresh')?.addEventListener('click', async () => {
    await refreshTransfers();
    showToast('Данные трансферов обновлены');
  });

  $('toggle-transfers-unavail')?.addEventListener('change', async (e) => {
    try {
      await api(`${EMU_BASE}/api/transfers/settings`, {
        method: 'PUT',
        body: JSON.stringify({ simulate_unavailable: e.target.checked }),
      });
      showToast(e.target.checked ? 'API трансферов переведён в режим сбоя 503' : 'API трансферов снова доступен');
      await refreshLogsAndPartners();
    } catch (err) {
      showToast(err.message, true);
    }
  });

  async function saveTransferCapacity(transferId) {
    const input = document.querySelector(`input[data-tr-cap="${CSS.escape(transferId)}"]`);
    if (!input) return;
    const capacity = Number.parseInt(input.value, 10);
    if (Number.isNaN(capacity) || capacity < 1) {
      showToast('Укажите корректную вместимость', true);
      return;
    }
    try {
      await api(`${EMU_BASE}/api/transfers/${encodeURIComponent(transferId)}`, {
        method: 'PATCH',
        body: JSON.stringify({ capacity }),
      });
      showToast(`Вместимость шаттла ${transferId} обновлена`);
      await refreshLogsAndPartners();
    } catch (err) {
      showToast(err.message, true);
    }
  }

  $('transfers-body')?.addEventListener('click', async (e) => {
    const saveBtn = e.target.closest('[data-save-tr-cap]');
    if (saveBtn) {
      await saveTransferCapacity(saveBtn.dataset.saveTrCap);
    }
  });

  $('transfers-body')?.addEventListener('keydown', async (e) => {
    if (e.key !== 'Enter') return;
    const input = e.target.closest('input[data-tr-cap]');
    if (!input) return;
    e.preventDefault();
    await saveTransferCapacity(input.dataset.trCap);
  });

  $('transfers-body')?.addEventListener('change', async (e) => {
    const select = e.target.closest('select[data-tr-status]');
    if (!select) return;
    const transferId = select.dataset.trStatus;
    try {
      await api(`${EMU_BASE}/api/transfers/${encodeURIComponent(transferId)}`, {
        method: 'PATCH',
        body: JSON.stringify({ status: select.value }),
      });
      showToast(`Статус шаттла ${transferId} изменён`);
      await refreshLogsAndPartners();
    } catch (err) {
      showToast(err.message, true);
    }
  });

  $('transfers-assignments-body')?.addEventListener('click', async (e) => {
    const cancelBtn = e.target.closest('[data-cancel-tr-assign]');
    if (!cancelBtn) return;
    const assignmentId = cancelBtn.dataset.cancelTrAssign;
    try {
      await api(`${EMU_BASE}/api/transfers/assignments/${encodeURIComponent(assignmentId)}/cancel`, { method: 'POST' });
      showToast(`Назначение ${assignmentId} отменено`);
      await refreshLogsAndPartners();
    } catch (err) {
      showToast(err.message, true);
    }
  });

  $('form-add-transfer')?.addEventListener('submit', async (e) => {
    e.preventDefault();
    const rawTime = ($('tr-dep-time').value || '').trim();
    const depTime = rawTime.length === 16 ? `${rawTime}:00` : rawTime;
    const payload = {
      airport_iata: $('tr-airport').value.trim().toUpperCase(),
      direction: $('tr-direction').value,
      vehicle_number: $('tr-vehicle').value.trim(),
      departure_location: $('tr-dep-loc').value.trim(),
      arrival_location: $('tr-arr-loc').value.trim(),
      departure_time: depTime,
      capacity: Number.parseInt($('tr-cap').value, 10) || 18,
    };

    try {
      await api(`${EMU_BASE}/api/transfers`, {
        method: 'POST',
        body: JSON.stringify(payload),
      });
      e.target.reset();
      if ($('tr-cap')) $('tr-cap').value = '18';
      if ($('tr-dep-time')) $('tr-dep-time').value = defaultDepartureLocal();
      showToast(`Шаттл ${payload.vehicle_number} добавлен`);
      await refreshLogsAndPartners();
    } catch (err) {
      showToast(err.message, true);
    }
  });

  // =========================================================================
  // EVENT HANDLERS — BAGGAGE STORAGE
  // =========================================================================
  $('btn-baggage-refresh')?.addEventListener('click', async () => {
    await refreshBaggage();
    showToast('Данные камеры хранения обновлены');
  });

  $('toggle-baggage-unavail')?.addEventListener('change', async (e) => {
    try {
      await api(`${EMU_BASE}/api/baggage/settings`, {
        method: 'PUT',
        body: JSON.stringify({ simulate_unavailable: e.target.checked }),
      });
      showToast(e.target.checked ? 'API камеры хранения переведён в режим сбоя 503' : 'API камеры хранения снова доступен');
      await refreshLogsAndPartners();
    } catch (err) {
      showToast(err.message, true);
    }
  });

  async function saveCellWeight(cellId) {
    const input = document.querySelector(`input[data-cell-weight="${CSS.escape(cellId)}"]`);
    if (!input) return;
    const maxWeight = Number.parseFloat(input.value);
    if (Number.isNaN(maxWeight) || maxWeight <= 0) {
      showToast('Укажите корректный максимальный вес', true);
      return;
    }
    try {
      await api(`${EMU_BASE}/api/baggage/cells/${encodeURIComponent(cellId)}`, {
        method: 'PATCH',
        body: JSON.stringify({ max_weight_kg: maxWeight }),
      });
      showToast(`Лимит веса ячейки ${cellId} обновлён`);
      await refreshLogsAndPartners();
    } catch (err) {
      showToast(err.message, true);
    }
  }

  $('baggage-cells-body')?.addEventListener('click', async (e) => {
    const saveBtn = e.target.closest('[data-save-cell-weight]');
    if (saveBtn) {
      await saveCellWeight(saveBtn.dataset.saveCellWeight);
      return;
    }
    const toggleBtn = e.target.closest('[data-toggle-cell-status]');
    if (toggleBtn) {
      const cellId = toggleBtn.dataset.toggleCellStatus;
      const nextStatus = toggleBtn.dataset.nextStatus;
      try {
        await api(`${EMU_BASE}/api/baggage/cells/${encodeURIComponent(cellId)}`, {
          method: 'PATCH',
          body: JSON.stringify({ status: nextStatus }),
        });
        showToast(nextStatus === 'maintenance' ? `Ячейка ${cellId} переведена на обслуживание` : `Ячейка ${cellId} снова открыта`);
        await refreshLogsAndPartners();
      } catch (err) {
        showToast(err.message, true);
      }
    }
  });

  $('baggage-cells-body')?.addEventListener('keydown', async (e) => {
    if (e.key !== 'Enter') return;
    const input = e.target.closest('input[data-cell-weight]');
    if (!input) return;
    e.preventDefault();
    await saveCellWeight(input.dataset.cellWeight);
  });

  $('baggage-stored-body')?.addEventListener('click', async (e) => {
    const releaseBtn = e.target.closest('[data-release-storage]');
    if (!releaseBtn) return;
    const storageId = releaseBtn.dataset.releaseStorage;
    try {
      await api(`${EMU_BASE}/api/baggage/store/${encodeURIComponent(storageId)}/release`, { method: 'POST' });
      showToast(`Багаж ${storageId} выдан, ячейка освобождена`);
      await refreshLogsAndPartners();
    } catch (err) {
      showToast(err.message, true);
    }
  });

  $('form-add-cell')?.addEventListener('submit', async (e) => {
    e.preventDefault();
    const payload = {
      cell_number: $('bg-cell-number').value.trim(),
      airport_iata: $('bg-airport').value.trim().toUpperCase(),
      location: $('bg-location').value.trim(),
      max_weight_kg: Number.parseFloat($('bg-weight').value) || 30,
    };

    try {
      await api(`${EMU_BASE}/api/baggage/cells`, {
        method: 'POST',
        body: JSON.stringify(payload),
      });
      e.target.reset();
      if ($('bg-weight')) $('bg-weight').value = '30';
      showToast(`Ячейка ${payload.cell_number} добавлена`);
      await refreshLogsAndPartners();
    } catch (err) {
      showToast(err.message, true);
    }
  });

  // =========================================================================
  // LIFECYCLE HOOKS
  // =========================================================================
  window.skycareRefreshPartners = refreshAllPartners;
  window.skycareOnTabChange = (tab) => {
    if (tab === 'hotels') refreshHotels();
    else if (tab === 'transfers') refreshTransfers();
    else if (tab === 'baggage') refreshBaggage();
  };

  initTransferTimeDefault();
  refreshAllPartners();
})();
