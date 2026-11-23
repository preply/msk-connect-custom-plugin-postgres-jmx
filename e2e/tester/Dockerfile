FROM python:3.13.18-slim

WORKDIR /app
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
COPY e2e_test.py .

CMD ["python", "-u", "e2e_test.py"]
