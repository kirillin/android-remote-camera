FROM python:3.11-slim-bookworm

ENV PYTHONUNBUFFERED=1 \
    PYTHONDONTWRITEBYTECODE=1 \
    UV_COMPILE_BYTECODE=1 \
    UV_LINK_MODE=copy \
    NEXUS_VIEWER_DOWNLOAD_DIR=/photos

RUN apt-get update \
    && apt-get install -y --no-install-recommends python3-tk \
    && rm -rf /var/lib/apt/lists/*

COPY --from=ghcr.io/astral-sh/uv:0.11.9 /uv /uvx /bin/

# PyPI внутри контейнера иногда отвечает медленно; даём uv больше времени на скачивание.
ENV UV_HTTP_TIMEOUT=300

WORKDIR /app

COPY pyproject.toml uv.lock ./
RUN uv sync --frozen --no-dev

COPY nexus_viewer ./nexus_viewer

CMD ["uv", "run", "--no-sync", "python", "-m", "nexus_viewer"]
