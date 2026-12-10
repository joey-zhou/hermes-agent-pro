FROM python:3.12-slim
WORKDIR /app
COPY server.py /app/server.py
RUN mkdir -p /opt/data/memories /opt/data/workspace /opt/data/skills
EXPOSE 8642
CMD ["python3", "-u", "/app/server.py"]
