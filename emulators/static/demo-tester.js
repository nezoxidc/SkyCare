/**
 * Опциональный тестовый клиент (песочница API) для демонстрации работы эмуляторов
 * до интеграции с Java-бэкендом SkyCare.
 *
 * Как удалить: уберите этот файл и строку <script src="/static/demo-tester.js"></script> из static/index.html.
 */
(() => {
  const style = document.createElement('style');
  style.textContent = `
    .dt-trigger {
      background: transparent;
      border: 1px dashed #CBD5E1;
      color: #64748B;
      border-radius: 7px;
      padding: 5px 9px;
      font-size: 11.5px;
      cursor: pointer;
      width: 100%;
      text-align: center;
      transition: all 0.14s;
    }
    .dt-trigger:hover {
      border-color: #B35C0D;
      color: #B35C0D;
      background: #FAEDDE;
    }
    .dt-backdrop {
      position: fixed;
      inset: 0;
      background: rgba(17, 24, 35, 0.28);
      z-index: 80;
      display: none;
    }
    .dt-backdrop.open { display: block; }
    .dt-drawer {
      position: fixed;
      top: 0;
      right: 0;
      bottom: 0;
      width: min(440px, 95vw);
      background: #FFFFFF;
      border-left: 1px solid #D7DEE8;
      box-shadow: -8px 0 28px rgba(17, 24, 35, 0.14);
      z-index: 81;
      display: flex;
      flex-direction: column;
      transform: translateX(100%);
      transition: transform 0.2s ease;
    }
    .dt-drawer.open { transform: translateX(0); }
    .dt-head {
      padding: 14px 16px;
      border-bottom: 1px solid #D7DEE8;
      display: flex;
      align-items: center;
      justify-content: space-between;
      gap: 10px;
    }
    .dt-head h3 { margin: 0; font-size: 15px; }
    .dt-body {
      padding: 14px 16px;
      overflow-y: auto;
      flex: 1;
      display: flex;
      flex-direction: column;
      gap: 14px;
    }
    .dt-section {
      border: 1px solid #D7DEE8;
      border-radius: 9px;
      padding: 12px;
      background: #F8FAFC;
      display: flex;
      flex-direction: column;
      gap: 8px;
    }
    .dt-section-title {
      font-size: 12.5px;
      font-weight: 600;
      color: #111823;
      display: flex;
      justify-content: space-between;
      align-items: center;
    }
    .dt-row {
      display: flex;
      gap: 8px;
    }
    .dt-row > * { flex: 1; min-width: 0; }
    .dt-input {
      padding: 6px 8px;
      border: 1px solid #BCC6D6;
      border-radius: 7px;
      background: #FFFFFF;
      font-size: 12.5px;
      width: 100%;
    }
    .dt-out {
      margin: 0;
      padding: 10px;
      border-radius: 8px;
      background: #171D26;
      color: #E6EDF7;
      font-family: 'IBM Plex Mono', ui-monospace, monospace;
      font-size: 11.5px;
      max-height: 220px;
      overflow: auto;
      white-space: pre-wrap;
      word-break: break-word;
    }
    .dt-status {
      font-family: 'IBM Plex Mono', ui-monospace, monospace;
      font-size: 11.5px;
      color: #5B6676;
    }
  `;
  document.head.appendChild(style);

  // Subtle trigger button in sidebar footer
  const trigger = document.createElement('button');
  trigger.type = 'button';
  trigger.className = 'dt-trigger';
  trigger.textContent = 'Тест-клиент API (демо)';
  trigger.title = 'Отправить тестовый запрос, имитируя бэкенд SkyCare';

  const footer = document.getElementById('sidebar-footer');
  if (footer) {
    footer.appendChild(trigger);
  } else {
    trigger.style.cssText = 'position:fixed;left:12px;bottom:12px;width:auto;z-index:70;background:#fff;';
    document.body.appendChild(trigger);
  }

  const backdrop = document.createElement('div');
  backdrop.className = 'dt-backdrop';

  const drawer = document.createElement('aside');
  drawer.className = 'dt-drawer';
  drawer.innerHTML = `
    <div class="dt-head">
      <div>
        <h3>Тест-клиент (имитация бэкенда)</h3>
        <div style="font-size:11.5px;color:#5B6676">Отправляет реальные HTTP-запросы в эмуляторы</div>
      </div>
      <button type="button" class="btn btn-sm" id="dt-close">Закрыть</button>
    </div>
    <div class="dt-body">
      <div class="dt-section">
        <div class="dt-section-title">
          <span>1. Запрос статуса рейса с табло</span>
          <span class="mono" style="font-size:11px;color:#5B6676">GET /api/board</span>
        </div>
        <div class="dt-row">
          <input class="dt-input" id="dt-board-ref" value="SU123" placeholder="SU1234 или FL-1001">
          <button type="button" class="btn btn-sm btn-primary" id="dt-send-board" style="flex:0 0 auto">Запросить</button>
        </div>
      </div>

      <div class="dt-section">
        <div class="dt-section-title">
          <span>2. Бронирование номера в PMS</span>
          <span class="mono" style="font-size:11px;color:#5B6676">POST /api/pms</span>
        </div>
        <div class="dt-row">
          <input class="dt-input" id="dt-pms-name" value="IVANOV IVAN" placeholder="ФИО пассажира">
          <input class="dt-input" id="dt-pms-flight" value="SU1234" placeholder="Рейс" style="flex:0 0 92px">
        </div>
        <div class="dt-row">
          <select class="dt-input" id="dt-pms-hotel">
            <option value="">Автовыбор свободного отеля</option>
            <option value="HT-01">HT-01 · Аэро Плаза</option>
            <option value="HT-02">HT-02 · Скай Инн Пулково</option>
          </select>
          <button type="button" class="btn btn-sm btn-primary" id="dt-send-pms" style="flex:0 0 auto">Забронировать</button>
        </div>
      </div>

      <div class="dt-section">
        <div class="dt-section-title">
          <span>3. Отправка списка в трансфер</span>
          <span class="mono" style="font-size:11px;color:#5B6676">POST /api/transfer</span>
        </div>
        <div class="dt-row">
          <select class="dt-input" id="dt-tr-preset">
            <option value="2">2 пассажира → Такси</option>
            <option value="5">5 пассажиров → Минивэн</option>
            <option value="9">9 пассажиров → Микроавтобус</option>
          </select>
          <input class="dt-input" id="dt-tr-flight" value="SU1234" style="flex:0 0 88px">
          <button type="button" class="btn btn-sm btn-primary" id="dt-send-tr" style="flex:0 0 auto">Отправить</button>
        </div>
      </div>

      <div>
        <div style="display:flex;justify-content:space-between;align-items:center;margin-bottom:6px">
          <span style="font-size:12px;font-weight:600">Последний HTTP-ответ</span>
          <span class="dt-status" id="dt-status">—</span>
        </div>
        <pre class="dt-out" id="dt-out">// Нажмите любую кнопку выше, чтобы увидеть реальный JSON-ответ эмулятора</pre>
      </div>
    </div>
  `;

  document.body.appendChild(backdrop);
  document.body.appendChild(drawer);

  const openDrawer = () => {
    backdrop.classList.add('open');
    drawer.classList.add('open');
  };
  const closeDrawer = () => {
    backdrop.classList.remove('open');
    drawer.classList.remove('open');
  };

  trigger.addEventListener('click', openDrawer);
  backdrop.addEventListener('click', closeDrawer);
  drawer.querySelector('#dt-close').addEventListener('click', closeDrawer);

  let sampleCounter = 1;
  const SAMPLE_NAMES = [
    ['IVANOV IVAN', 'ABC1234', '12A'],
    ['PETROVA ANNA', 'DEF5678', '14C'],
    ['SIDOROV DMITRY', 'GHI9012', '08F'],
    ['KOZLOVA ELENA', 'JKL3456', '21B'],
    ['MOROZOV SERGEY', 'MNO7890', '05A'],
    ['VOLKOVA OLGA', 'PQR1122', '19D'],
    ['LEBEDEV PAVEL', 'STU3344', '11E'],
    ['SOKOLOVA MARIA', 'VWX5566', '03C'],
    ['NOVIKOV ARTEM', 'YZA7788', '16A'],
  ];

  async function sendDemo(method, path, body) {
    const statusEl = drawer.querySelector('#dt-status');
    const outEl = drawer.querySelector('#dt-out');
    statusEl.textContent = `${method} ${path} ...`;
    try {
      const res = await fetch(path, {
        method,
        headers: body ? { 'Content-Type': 'application/json' } : undefined,
        body: body ? JSON.stringify(body) : undefined,
      });
      const json = await res.json().catch(() => ({}));
      statusEl.textContent = `${method} ${path} → HTTP ${res.status}`;
      outEl.textContent = JSON.stringify(json, null, 2);
      if (typeof window.skycareRefresh === 'function') {
        await window.skycareRefresh();
      }
    } catch (err) {
      statusEl.textContent = 'Ошибка сети';
      outEl.textContent = String(err);
    }
  }

  drawer.querySelector('#dt-send-board').addEventListener('click', () => {
    const ref = drawer.querySelector('#dt-board-ref').value.trim() || 'SU123';
    sendDemo('GET', `/api/board/flights/${encodeURIComponent(ref)}`);
  });

  drawer.querySelector('#dt-send-pms').addEventListener('click', () => {
    const name = drawer.querySelector('#dt-pms-name').value.trim() || 'IVANOV IVAN';
    const flight = drawer.querySelector('#dt-pms-flight').value.trim() || 'SU1234';
    const hotelId = drawer.querySelector('#dt-pms-hotel').value || null;
    const caseId = `CASE-${String(sampleCounter++).padStart(4, '0')}`;
    const pnr = `PNR${String(1000 + sampleCounter)}`;
    sendDemo('POST', '/api/pms/bookings', {
      hotel_id: hotelId,
      date: '2026-10-20',
      passenger_name: name,
      pnr,
      flight_number: flight,
      case_id: caseId,
    });
  });

  drawer.querySelector('#dt-send-tr').addEventListener('click', () => {
    const count = parseInt(drawer.querySelector('#dt-tr-preset').value, 10) || 2;
    const flight = drawer.querySelector('#dt-tr-flight').value.trim() || 'SU1234';
    const passengers = SAMPLE_NAMES.slice(0, count).map(([full_name, pnr, seat], idx) => ({
      full_name,
      pnr,
      seat,
      case_id: `CASE-${String(idx + 1).padStart(4, '0')}`,
    }));
    sendDemo('POST', '/api/transfer/dispatch', {
      flight_number: flight,
      pickup_point: 'Аэропорт Пулково, терминал 1, выход 3',
      dropoff_point: 'Отель «Аэро Плаза» (Шоссейная ул., 2)',
      passengers,
    });
  });
})();
