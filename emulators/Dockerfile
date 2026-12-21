FROM python:3.12-slim
WORKDIR /app

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    TZ=Europe/Moscow \
    SKYCARE_BACKEND_URL=http://backend:8080 \
    SKYCARE_DCS_API_KEY=skycare-dcs-demo-key

COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt

COPY app ./app
COPY static ./static
COPY scripts ./scripts

# Чистый каталог для генерации датасета S7 уже внутри контейнера
RUN mkdir -p /app/generated

EXPOSE 8081

CMD ["uvicorn", "app.main:app", "--host", "0.0.0.0", "--port", "8081"]
