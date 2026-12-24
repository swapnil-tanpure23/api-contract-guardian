FROM python:3.12-slim
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1
RUN useradd --system --uid 10002 runner
WORKDIR /app
COPY requirements.lock .
RUN pip install --no-cache-dir -r requirements.lock
COPY test_runner test_runner
USER 10002
# Refuses to start unless it is run with the limits in infrastructure/compose/test-runner.yml.
CMD ["python", "-m", "test_runner"]
