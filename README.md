# KuCL Redis + MySQL Demo (Java)

A deliberately small Java app to use as the "application" tier in later
Docker / Kubernetes labs. No framework, no Spring Boot — just JDK's built-in
`HttpServer`, a JDBC connection to MySQL, and a Jedis connection to Redis. It
runs as a single fat jar in a single container, and takes all connection
details from environment variables.

## What it does

| Endpoint   | Behaviour |
|------------|-----------|
| `GET /`        | Increments a Redis counter (`INCR visit_count`) and inserts a row into a MySQL `visits` table. Returns both values. |
| `GET /recent`  | Reads the last 5 rows back from MySQL — proof the data really landed in durable storage. |
| `GET /health`  | Plain `OK`, for liveness/readiness probes. |

The two stores play deliberately different roles, useful for the same
"where does your data live" conversation as the PV/PVC lab:

- **Redis** — fast counter, in-memory. If the Redis Pod/container restarts
  without persistence configured, `visit_count` goes back to 0.
- **MySQL** — the system of record. Every visit is a durable row and survives
  the app restarting, as long as MySQL's own storage survives.

## Environment variables

| Variable         | Default     |
|------------------|-------------|
| `MYSQL_HOST`     | `localhost` |
| `MYSQL_PORT`     | `3306`      |
| `MYSQL_DB`       | `kucl_app`  |
| `MYSQL_USER`     | `root`      |
| `MYSQL_PASSWORD` | `root`      |
| `REDIS_HOST`     | `localhost` |
| `REDIS_PORT`     | `6379`      |
| `APP_PORT`       | `8080`      |

## Run locally with Docker Compose

```bash
docker compose up --build
curl http://localhost:8080/
curl http://localhost:8080/recent
```

## Build and run the jar directly

```bash
mvn -DskipTests package
java -jar target/redis-mysql-demo-1.0.0.jar
```

## Kubernetes

The `k8s/` folder has the full manifest set converted from
`docker-compose.yml` -- Secret, PVC, MySQL Deployment+Service, Redis
Deployment+Service, ConfigMap, and the app Deployment+Service. See the
implementation PDF for step-by-step apply/verify/cleanup instructions.
