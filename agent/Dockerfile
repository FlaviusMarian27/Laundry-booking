FROM python:3.12-slim@sha256:5b5fe805d367f8f5a359ded6ab2652b7f9a206453ee6ee789c0045ba6ec15016 AS base

FROM base AS build
WORKDIR /build
ENV SOURCE_DATE_EPOCH=1704067200
COPY requirements.lock ./
RUN python -m pip download --only-binary=:all: --dest /wheels -r requirements.lock \
    && python -m pip install --only-binary=:all: setuptools==80.9.0
COPY pyproject.toml ./
COPY agent ./agent
RUN python -m pip wheel --no-build-isolation --no-deps --wheel-dir /wheels . \
    && python -m venv --without-pip /opt/venv \
    && python -m pip --python /opt/venv install --no-index --find-links=/wheels \
        --no-deps -r requirements.lock /wheels/laundry_booking_agent-*.whl \
    && python -m pip --python /opt/venv check

FROM base AS runtime
RUN groupadd --system --gid 10001 agent \
    && useradd --system --uid 10001 --gid 10001 --home-dir /var/lib/laundry-agent agent \
    && install -d -m 0700 -o 10001 -g 10001 /var/lib/laundry-agent
COPY --from=build /opt/venv /opt/venv
ENV PYTHONUNBUFFERED=1 \
    PYTHONDONTWRITEBYTECODE=1 \
    AGENT_JOURNAL_PATH=/var/lib/laundry-agent/writes.sqlite3
USER 10001:10001
WORKDIR /var/lib/laundry-agent
STOPSIGNAL SIGTERM
ENTRYPOINT ["/opt/venv/bin/python", "-m", "agent"]
CMD ["--schedule"]
