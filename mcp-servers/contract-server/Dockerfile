FROM python:3.12-slim
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 MCP_HOST=0.0.0.0
RUN useradd --system --uid 10001 guardian
WORKDIR /app
COPY requirements.lock .
RUN pip install --no-cache-dir -r requirements.lock
COPY contract_server contract_server
USER 10001
EXPOSE 8100
CMD ["python", "-m", "contract_server"]
