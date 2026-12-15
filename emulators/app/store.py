from __future__ import annotations

import threading
from collections import deque
from datetime import datetime
from typing import Any, Optional

from app.schemas import RequestLogEntry


class DomainError(Exception):
    def __init__(self, status_code: int, code: str, message: str, details: Optional[dict[str, Any]] = None):
        super().__init__(message)
        self.status_code = status_code
        self.code = code
        self.message = message
        self.details = details or {}


class EmulatorStore:
    """In-memory HTTP request log store for the DCS and Notifications emulators."""

    def __init__(self) -> None:
        self._lock = threading.RLock()
        self._logs: deque[RequestLogEntry] = deque(maxlen=200)
        self._log_seq = 0

    def reset(self) -> None:
        self.clear_logs()

    def add_log(
        self,
        system: str,
        method: str,
        path: str,
        status_code: int,
        duration_ms: float,
        request_body: Any = None,
        response_body: Any = None,
    ) -> RequestLogEntry:
        with self._lock:
            self._log_seq += 1
            entry = RequestLogEntry(
                id=self._log_seq,
                timestamp=datetime.now().replace(microsecond=0),
                system=system,
                method=method,
                path=path,
                status_code=status_code,
                duration_ms=round(duration_ms, 2),
                request_body=request_body,
                response_body=response_body,
            )
            self._logs.appendleft(entry)
            return entry

    def list_logs(self, system: Optional[str] = None, limit: int = 100) -> list[RequestLogEntry]:
        with self._lock:
            items = list(self._logs)
            if system:
                items = [x for x in items if x.system == system]
            return items[: max(1, min(limit, 200))]

    def clear_logs(self) -> None:
        with self._lock:
            self._logs.clear()


store = EmulatorStore()
