from __future__ import annotations

import json
import logging
import re
from datetime import datetime, timezone
from pathlib import Path
from threading import Lock
from typing import Any

logger = logging.getLogger("skycare.bot.subscribers")

_PNR_RE = re.compile(r"^[A-Z0-9]{4,10}$")


def normalize_phone(raw: str) -> str:
    digits = re.sub(r"\D+", "", raw)
    if len(digits) == 11 and digits.startswith("8"):
        digits = "7" + digits[1:]
    return digits


def normalize_key(raw: str) -> tuple[str, str] | None:
    """Classify a /start argument as ('pnr', VALUE) or ('phone', DIGITS)."""
    cleaned = raw.strip()
    if not cleaned:
        return None
    upper = cleaned.upper()
    if _PNR_RE.fullmatch(upper) and any(ch.isalpha() for ch in upper):
        return ("pnr", upper)
    digits = normalize_phone(cleaned)
    if len(digits) >= 7:
        return ("phone", digits)
    if _PNR_RE.fullmatch(upper):
        return ("pnr", upper)
    return None


class SubscriberStore:
    """Thread-safe in-memory subscriber store with optional JSON file persistence."""

    def __init__(self, json_path: str | None = None) -> None:
        self._lock = Lock()
        self._path = Path(json_path).expanduser() if json_path and json_path.strip() else None
        self._by_pnr: dict[str, list[dict[str, Any]]] = {}
        self._by_phone: dict[str, list[dict[str, Any]]] = {}
        self._load()

    def _load(self) -> None:
        if not self._path or not self._path.exists():
            return
        try:
            raw = json.loads(self._path.read_text(encoding="utf-8"))
            if isinstance(raw, dict):
                self._by_pnr = dict(raw.get("by_pnr") or {})
                self._by_phone = dict(raw.get("by_phone") or {})
        except Exception as exc:
            logger.warning("Failed to load subscribers from %s: %s", self._path, exc)

    def _save(self) -> None:
        if not self._path:
            return
        try:
            self._path.parent.mkdir(parents=True, exist_ok=True)
            payload = {"by_pnr": self._by_pnr, "by_phone": self._by_phone}
            tmp = self._path.with_suffix(self._path.suffix + ".tmp")
            tmp.write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")
            tmp.replace(self._path)
        except Exception as exc:
            logger.warning("Failed to persist subscribers to %s: %s", self._path, exc)

    def subscribe(
        self,
        *,
        key_type: str,
        key_value: str,
        channel: str,
        chat_id: str,
        username: str | None = None,
    ) -> dict[str, Any]:
        entry = {
            "channel": channel,
            "chat_id": str(chat_id),
            "username": username,
            "updated_at": datetime.now(timezone.utc).isoformat(timespec="seconds"),
        }
        with self._lock:
            bucket = self._by_pnr if key_type == "pnr" else self._by_phone
            existing = bucket.setdefault(key_value, [])
            existing = [
                item
                for item in existing
                if not (item.get("channel") == channel and str(item.get("chat_id")) == str(chat_id))
            ]
            existing.append(entry)
            bucket[key_value] = existing
            self._save()
        return {"key_type": key_type, "key_value": key_value, **entry}

    def find_chat_ids(
        self,
        *,
        channel: str,
        pnr: str | None = None,
        phone: str | None = None,
    ) -> list[str]:
        found: list[str] = []
        seen: set[str] = set()
        with self._lock:
            if pnr:
                for item in self._by_pnr.get(pnr.strip().upper(), []):
                    if item.get("channel") == channel:
                        cid = str(item["chat_id"])
                        if cid not in seen:
                            seen.add(cid)
                            found.append(cid)
            if phone:
                digits = normalize_phone(phone)
                if digits:
                    for item in self._by_phone.get(digits, []):
                        if item.get("channel") == channel:
                            cid = str(item["chat_id"])
                            if cid not in seen:
                                seen.add(cid)
                                found.append(cid)
        return found

    def stats(self) -> dict[str, int]:
        with self._lock:
            return {
                "pnr_keys": len(self._by_pnr),
                "phone_keys": len(self._by_phone),
            }
