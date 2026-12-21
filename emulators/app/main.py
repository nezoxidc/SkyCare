from __future__ import annotations

import base64
import json
import os
import secrets
import time
from pathlib import Path
from typing import Any

from fastapi import FastAPI, Request
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import FileResponse, JSONResponse, Response
from fastapi.staticfiles import StaticFiles

from app.routers import baggage, barcodes, dcs, hotels, meta, notifications, transfers
from app.store import DomainError, store

BASE_DIR = Path(__file__).resolve().parent.parent
STATIC_DIR = BASE_DIR / "static"

SWAGGER_PATHS = ("/docs", "/redoc", "/openapi.json")


def _swagger_enabled() -> bool:
    return os.getenv("SWAGGER_ENABLED", "true").strip().lower() not in ("0", "false", "no", "off")


def _swagger_credentials() -> tuple[str, str]:
    user = os.getenv("SWAGGER_USER", "swagger")
    password = os.getenv("SWAGGER_PASSWORD", "skycare-docs-dev")
    return user, password


def _is_swagger_path(path: str) -> bool:
    return any(path == prefix or path.startswith(prefix + "/") for prefix in SWAGGER_PATHS)


def _check_basic_auth(auth_header: str | None) -> bool:
    expected_user, expected_pass = _swagger_credentials()
    if not expected_pass:
        return False
    if not auth_header or not auth_header.startswith("Basic "):
        return False
    try:
        decoded = base64.b64decode(auth_header[6:].strip()).decode("utf-8")
    except Exception:
        return False
    if ":" not in decoded:
        return False
    user, password = decoded.split(":", 1)
    return secrets.compare_digest(user, expected_user) and secrets.compare_digest(password, expected_pass)


app = FastAPI(
    title="SkyCare — Эмуляторы DCS, партнёров и шлюз уведомлений",
    description=(
        "Эмуляторы внешних систем для SkyCare: поставщик данных DCS (S7), отели (PMS API), "
        "служба трансферов, камера хранения / багаж и шлюз SMS / push уведомлений."
    ),
    version="1.4.0",
)

app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_credentials=True,
    allow_methods=["*"],
    allow_headers=["*"],
)


@app.middleware("http")
async def swagger_auth_middleware(request: Request, call_next) -> Response:
    if not _is_swagger_path(request.url.path):
        return await call_next(request)

    if not _swagger_enabled():
        return JSONResponse(
            status_code=404,
            content={"error": {"code": "NOT_FOUND", "message": "API documentation is disabled"}},
            headers={"X-Robots-Tag": "noindex, nofollow", "Cache-Control": "no-store"},
        )

    if not _check_basic_auth(request.headers.get("Authorization")):
        return JSONResponse(
            status_code=401,
            content={"error": {"code": "UNAUTHORIZED", "message": "Требуется авторизация для доступа к Swagger"}},
            headers={
                "WWW-Authenticate": 'Basic realm="SkyCare Emulators API Docs"',
                "X-Robots-Tag": "noindex, nofollow",
                "Cache-Control": "no-store",
            },
        )

    response = await call_next(request)
    response.headers["X-Robots-Tag"] = "noindex, nofollow"
    response.headers["Cache-Control"] = "no-store"
    return response


def _detect_system(path: str) -> str | None:
    if path.startswith("/api/dcs"):
        return "dcs"
    if path.startswith("/api/hotels"):
        return "hotels"
    if path.startswith("/api/transfers"):
        return "transfers"
    if path.startswith("/api/baggage"):
        return "baggage"
    if path.startswith("/api/notifications"):
        return "notifications"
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
app.include_router(hotels.router)
app.include_router(transfers.router)
app.include_router(baggage.router)
app.include_router(notifications.router)
app.include_router(barcodes.router)
app.include_router(meta.router)

if STATIC_DIR.exists():
    app.mount("/static", StaticFiles(directory=str(STATIC_DIR)), name="static")


@app.get("/", include_in_schema=False)
def index() -> FileResponse:
    return FileResponse(STATIC_DIR / "index.html")


if __name__ == "__main__":
    import uvicorn

    uvicorn.run("app.main:app", host="127.0.0.1", port=8081, reload=True)
