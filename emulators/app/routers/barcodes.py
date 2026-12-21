from __future__ import annotations

import io
from typing import Final

import pdf417gen
import qrcode
from fastapi import APIRouter, Query
from fastapi.responses import Response
from PIL import Image, ImageOps

from app.store import DomainError

try:
    from aztec_code_generator import AztecCode  # type: ignore[import-untyped]
except Exception:  # pragma: no cover - optional fallback if package unavailable
    AztecCode = None  # type: ignore[assignment]

router = APIRouter(prefix="/api/barcodes", tags=["Штрихкоды"])

SUPPORTED_FORMATS: Final[frozenset[str]] = frozenset({"pdf417", "qr", "aztec"})
MAX_DATA_LENGTH: Final[int] = 1024
MIN_QUIET_ZONE_PX: Final[int] = 16


def _ensure_rgb_with_quiet_zone(img: Image.Image, min_padding: int = MIN_QUIET_ZONE_PX) -> Image.Image:
    rgb = img.convert("RGB")
    if min_padding > 0:
        rgb = ImageOps.expand(rgb, border=min_padding, fill="#FFFFFF")
    return rgb


def _render_pdf417(data: str) -> Image.Image:
    initial_columns = 6 if len(data) <= 220 else 8 if len(data) <= 500 else 10
    candidates = [c for c in (initial_columns, 4, 3, 2, 1) if c <= initial_columns]
    last_error: Exception | None = None
    codes = None
    for cols in candidates:
        try:
            codes = pdf417gen.encode(data, columns=cols, security_level=2)
            break
        except ValueError as exc:
            last_error = exc
            continue
    if codes is None:
        raise last_error or ValueError("Unable to encode PDF417 data")
    img = pdf417gen.render_image(
        codes,
        scale=3,
        ratio=3,
        padding=MIN_QUIET_ZONE_PX,
        fg_color="#000000",
        bg_color="#FFFFFF",
    )
    return img.convert("RGB")


def _render_qr(data: str) -> Image.Image:
    qr = qrcode.QRCode(
        version=None,
        error_correction=qrcode.constants.ERROR_CORRECT_M,
        box_size=6,
        border=4,
    )
    qr.add_data(data)
    qr.make(fit=True)
    img = qr.make_image(fill_color="black", back_color="white").get_image()
    return _ensure_rgb_with_quiet_zone(img, min_padding=10)


def _render_aztec(data: str) -> Image.Image:
    if AztecCode is None:
        raise DomainError(
            400,
            "BARCODE_FORMAT_UNAVAILABLE",
            "Генерация формата aztec недоступна в текущем окружении",
            {"format": "aztec"},
        )
    try:
        aztec = AztecCode(data)
    except UnicodeEncodeError:
        aztec = AztecCode(data.encode("utf-8"))
    img = aztec.image(module_size=5, border=3)
    return _ensure_rgb_with_quiet_zone(img, min_padding=10)


@router.get(
    "/render",
    summary="Сгенерировать штрихкод (PDF417, QR, Aztec) в формате PNG",
    responses={
        200: {"content": {"image/png": {}}, "description": "PNG-изображение штрихкода с белым полем"},
        400: {"description": "Некорректный формат или строка данных"},
    },
)
def render_barcode(
    format: str = Query(
        default="pdf417",
        description="Формат штрихкода: pdf417 | qr | aztec",
    ),
    data: str = Query(
        default="",
        description="Данные для кодирования (например, IATA BCBP строка посадочного талона, до 1024 символов)",
    ),
) -> Response:
    fmt = format.strip().lower()
    if fmt not in SUPPORTED_FORMATS:
        raise DomainError(
            400,
            "INVALID_BARCODE_FORMAT",
            "Поддерживаются только форматы: pdf417, qr, aztec",
            {"format": format, "supported": sorted(SUPPORTED_FORMATS)},
        )

    if not data or not data.strip():
        raise DomainError(
            400,
            "EMPTY_BARCODE_DATA",
            "Параметр data не должен быть пустым",
        )

    if len(data) > MAX_DATA_LENGTH:
        raise DomainError(
            400,
            "BARCODE_DATA_TOO_LONG",
            f"Длина data превышает максимум {MAX_DATA_LENGTH} символов",
            {"length": len(data), "max_length": MAX_DATA_LENGTH},
        )

    try:
        if fmt == "pdf417":
            image = _render_pdf417(data)
        elif fmt == "qr":
            image = _render_qr(data)
        else:
            image = _render_aztec(data)
    except DomainError:
        raise
    except Exception as exc:
        raise DomainError(
            400,
            "BARCODE_RENDER_ERROR",
            f"Не удалось сформировать штрихкод ({fmt}): {exc}",
            {"format": fmt},
        ) from exc

    buf = io.BytesIO()
    image.save(buf, format="PNG")
    return Response(
        content=buf.getvalue(),
        media_type="image/png",
        headers={"Cache-Control": "no-store"},
    )
