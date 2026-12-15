from __future__ import annotations

import json
import time
from pathlib import Path
from typing import Any

from fastapi import FastAPI, Request
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import FileResponse, JSONResponse, Response
from fastapi.staticfiles import StaticFiles

from app.routers import dcs, meta, notifications, pms, transfer
from app.store import DomainError, store

BASE_DIR = Path(__file__).resolve().parent.parent
STATIC_DIR = BASE_DIR / "static"

app = FastAPI(
    title="SkyCare — Эмуляторы внешних систем (C4 / C2)",
    description=(
        "Эмуляторы внешних систем периметра SkyCare согласно схемам C4 и C2: "
        "1) Эмулятор DCS (поток регистраций пассажиров / посадочных талонов), "
        "2) PMS отеля (квоты и бронирования), "
        "3) Система трансферной компании (заказы и подача транспорта), "
        "4) Шлюз SMS / push уведомлений. "
        "Данные о рейсах и задержках вносит исключительно сотрудник авиакомпании в веб-приложении SkyCare."
    ),
    version="1.1.0",
)

app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_credentials=True,
    allow_methods=["*"],
    allow_headers=["*"],
)


def _detect_system(path: str) -> str | None:
    if path.startswith("/api/pms"):
        return "pms"
    if path.startswith("/api/transfer"):
        return "transfer"
    if path.startswith("/api/notifications"):
        return "notifications"
    if path.startswith("/api/dcs"):
        return "dcs"
    return None


def _try_parse_json(raw: bytes) -> Any:
    if not raw:
        return None
    try:
        return json.loads(raw.decode("utf-8"))
    except Exception:
        text = raw.decode("utf-8", errors="replace")
        return text[:500]


@app.middleware("http")
async def emulator_request_logger(request: Request, call_next) -> Response:
    system = _detect_system(request.url.path)
    if system is None or request.method == "OPTIONS":
        return await call_next(request)

    req_bytes = await request.body()
    req_parsed = _try_parse_json(req_bytes)

    started = time.perf_counter()
    response = await call_next(request)
    duration_ms = (time.perf_counter() - started) * 1000.0

    resp_chunks: list[bytes] = []
    async for chunk in response.body_iterator:
        resp_chunks.append(chunk)
    resp_bytes = b"".join(resp_chunks)

    full_path = request.url.path
    if request.url.query:
        full_path = f"{full_path}?{request.url.query}"

    store.add_log(
        system=system,
        method=request.method,
        path=full_path,
        status_code=response.status_code,
        duration_ms=duration_ms,
        request_body=req_parsed,
        response_body=_try_parse_json(resp_bytes),
    )

    headers = dict(response.headers)
    headers.pop("content-length", None)
    return Response(
        content=resp_bytes,
        status_code=response.status_code,
        headers=headers,
        media_type=response.media_type,
    )


@app.exception_handler(DomainError)
async def handle_domain_error(_request: Request, exc: DomainError) -> JSONResponse:
    return JSONResponse(
        status_code=exc.status_code,
        content={
            "error": {
                "code": exc.code,
                "message": exc.message,
                "details": exc.details,
            }
        },
    )


app.include_router(dcs.router)
app.include_router(pms.router)
app.include_router(transfer.router)
app.include_router(notifications.router)
app.include_router(meta.router)

if STATIC_DIR.exists():
    app.mount("/static", StaticFiles(directory=str(STATIC_DIR)), name="static")


@app.get("/", include_in_schema=False)
def index() -> FileResponse:
    return FileResponse(STATIC_DIR / "index.html")


if __name__ == "__main__":
    import uvicorn

    uvicorn.run("app.main:app", host="127.0.0.1", port=8081, reload=True)
