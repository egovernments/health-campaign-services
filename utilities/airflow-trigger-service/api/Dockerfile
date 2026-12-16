FROM python:3.11-slim@sha256:7032841967d07aa3353905945dc186901c89b6b319c61425f4439f677a4a8a34
ARG WORK_DIR
WORKDIR /app
COPY ${WORK_DIR}/requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
COPY ${WORK_DIR}/main.py .
COPY ${WORK_DIR}/migrate.py .
CMD ["uvicorn", "main:app", "--host", "0.0.0.0", "--port", "8000"]
