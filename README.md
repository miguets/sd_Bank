# Fintech GCP

Plataforma fintech distribuida basada en microservicios Java sobre Google Cloud Platform. Incluye autenticación con JWT, cuentas, transferencias atómicas event-driven, auditoría persistida en GCS y un dashboard de monitoreo en terminal.

> **Stack:** Java 17 · Maven multi-módulo · HTTP nativo de la JDK · Firestore · Pub/Sub · Secret Manager · Cloud Storage · Compute Engine + systemd · Lanterna (TUI)

---

## Capturas

### Panel de usuario
Saldo, depósitos, retiros, transferencias e historial en vivo.

![Panel de usuario](images/panel_usuario.png)

### Panel de administración
Fondos totales del sistema, listado de usuarios e historial por CURP.

![Panel de administración](images/panel_administrador.png)

### Monitor Lanterna (TUI)
Dashboard en terminal que consulta `/internal/metrics` de cada servicio.

![Monitor Lanterna](images/monitorlaterna.png)

---

## Arquitectura

```mermaid
flowchart LR
    User([Usuario web])
    Admin([Admin web])
    MonitorTUI([Monitor TUI])

    subgraph GCE[Compute Engine + systemd]
      GW["Gateway :8080<br/>(reverse proxy + UI estática)"]
      AUTH["Auth :8081"]
      ACC1["Account-1 :8082"]
      ACC2["Account-2 :8082"]
      TX1["Transaction-1 :8083"]
      TX2["Transaction-2 :8083"]
      AUD["Audit :8084"]
    end

    subgraph GCP[Servicios gestionados GCP]
      FS[(Firestore<br/>users / accounts / tx)]
      PS{{Pub/Sub<br/>tx-events / tx-confirmed}}
      SM[Secret Manager]
      GCS[(Cloud Storage<br/>logs auditoría)]
    end

    User -->|HTTPS| GW
    Admin -->|HTTPS| GW
    GW -->|/api/auth/*| AUTH
    GW -->|/api/account/*<br/>round-robin| ACC1
    GW -->|/api/account/*<br/>round-robin| ACC2

    AUTH --> FS
    ACC1 --> FS
    ACC2 --> FS
    ACC1 -->|publish tx-events| PS
    ACC2 -->|publish tx-events| PS

    PS -->|subscribe| TX1
    PS -->|subscribe| TX2
    TX1 --> FS
    TX2 --> FS
    TX1 -->|publish tx-confirmed| PS
    TX2 -->|publish tx-confirmed| PS

    PS -->|subscribe events + confirmed| AUD
    AUD --> FS
    AUD --> GCS

    AUTH --- SM
    ACC1 --- SM
    ACC2 --- SM

    MonitorTUI -.->|/internal/metrics| GW
    MonitorTUI -.->|/internal/metrics| AUTH
    MonitorTUI -.->|/internal/metrics| ACC1
    MonitorTUI -.->|/internal/metrics| ACC2
    MonitorTUI -.->|/internal/metrics| TX1
    MonitorTUI -.->|/internal/metrics| TX2
    MonitorTUI -.->|/internal/metrics| AUD
```

### Módulos

| Módulo               | Tipo            | Puerto | Responsabilidad                                                                                          |
|----------------------|-----------------|--------|----------------------------------------------------------------------------------------------------------|
| `common`             | librería        | —      | HTTP base, JWT, hashing de password, utils Firestore/Pub/Sub/Secret Manager/GCS, métricas, JSON          |
| `auth-service`       | microservicio   | 8081   | Registro/login con CURP, validación de JWT, bootstrap de admin                                           |
| `account-service`    | microservicio   | 8082   | Saldo, depósito, retiro, transferencia, endpoints admin; publica eventos `tx-events`                     |
| `transaction-service`| worker          | 8083   | Consume `tx-events`, aplica transferencia atómica en transacción Firestore, publica `tx-confirmed`       |
| `audit-service`      | worker          | 8084   | Consume `tx-events` y `tx-confirmed`, persiste bitácora en Firestore + Cloud Storage                     |
| `gateway-service`    | edge            | 8080   | Reverse proxy `/api/*`, sirve frontend estático (`/user/`, `/admin/`), load balancing round-robin        |
| `simulator-cli`      | CLI             | —      | Generador de tráfico para pruebas de carga                                                               |
| `monitor-lanterna`   | TUI             | —      | Dashboard en terminal con estado y latencias en vivo (key compartida `MONITOR_KEY`)                      |

---

## Endpoints principales

### Auth (`auth-service:8081`)
| Método | Ruta                | Descripción                                |
|--------|---------------------|--------------------------------------------|
| POST   | `/auth/register`    | Crea usuario con CURP + password           |
| POST   | `/auth/login`       | Devuelve JWT (TTL configurable)            |
| GET    | `/auth/validate`    | Valida `Authorization: Bearer <jwt>`       |

### Account (`account-service:8082`)
| Método | Ruta                            | Rol      |
|--------|---------------------------------|----------|
| GET    | `/account/balance`              | USER     |
| POST   | `/account/deposit`              | USER     |
| POST   | `/account/withdraw`             | USER     |
| POST   | `/account/transfer`             | USER     |
| GET    | `/account/transactions`         | USER     |
| GET    | `/admin/total`                  | ADMIN    |
| GET    | `/admin/users`                  | ADMIN    |
| GET    | `/admin/user/transactions`      | ADMIN    |
| GET    | `/admin/metrics/tx`             | ADMIN    |

### Internas
| Ruta                  | Descripción                                                  |
|-----------------------|--------------------------------------------------------------|
| `GET /status`         | health check público                                          |
| `GET /internal/metrics` | métricas para el Monitor; protegido con `MONITOR_KEY` header |

> Todos los endpoints HTTP del usuario son consumibles a través del Gateway en `/api/...` para evitar CORS.

---

## Diseño y decisiones

- **HTTP nativo de la JDK** (`com.sun.net.httpserver.HttpServer`) en lugar de Spring: arranque inmediato y uber-jars pequeños, suficiente para el modelo de cargas previsto.
- **Consistencia atómica** de transferencias: el `transaction-service` ejecuta `firestore.runTransaction(...)` para aplicar débito + crédito en una sola transacción, evitando estados intermedios.
- **Event-driven** vía Pub/Sub (`tx-events` → `tx-confirmed`): desacopla la API del cómputo, permite escalar workers y habilita auditoría sin acoplamiento.
- **Secret Manager** como fuente de verdad para `JWT_SECRET` y `MONITOR_KEY`. La env file admite plain values (dev) o referencias `projects/<id>/secrets/<name>/versions/<n>` que el `SecretProvider` resuelve en runtime.
- **Money safety**: amounts en `long` de centavos (`MoneyUtil`), nunca floats.
- **Auditoría**: el `audit-service` escribe a Firestore (consulta) y a GCS (archivo append-only) para retención larga.
- **Observabilidad**: cada servicio expone `/internal/metrics` (latencias y contadores). El `monitor-lanterna` los pintael en una grilla TUI refrescada cada N segundos.

---

## Build

Requisitos: **JDK 17** y **Maven 3.9+**.

```bash
# Compila todos los módulos y produce uber-jars con maven-shade-plugin
mvn -q -DskipTests package
```

Los artefactos quedan en `<módulo>/target/<módulo>.jar` (auto-contenidos, ejecutables con `java -jar`).

---

## Ejecución local

Cada servicio se configura por variables de entorno. Ejemplo mínimo (auth):

```bash
export GOOGLE_APPLICATION_CREDENTIALS=/ruta/a/sa.json   # cuenta de servicio con perms a Firestore/Pub/Sub
export PORT=8081
export JWT_SECRET=dev-secret-change-me
export ADMIN_CURP=AAAA000000HDFLNS09
export ADMIN_PASSWORD=AdminPass123!

java -jar auth-service/target/auth-service.jar
```

Variables relevantes por servicio:

| Servicio       | Variables                                                                                          |
|----------------|----------------------------------------------------------------------------------------------------|
| auth           | `PORT`, `JWT_SECRET` o `SECRET_JWT_SECRET`, `JWT_TTL_SECONDS`, `ADMIN_CURP`, `ADMIN_PASSWORD`, `MONITOR_KEY` |
| account        | `PORT`, `TX_EVENTS_TOPIC=tx-events`, `JWT_SECRET`, `MONITOR_KEY`                                   |
| transaction    | `PORT`, `TX_EVENTS_SUB=tx-events-sub`, `TX_CONFIRMED_TOPIC=tx-confirmed`, `MONITOR_KEY`            |
| audit          | `PORT`, `AUDIT_SUB_EVENTS=tx-events-audit-sub`, `AUDIT_SUB_CONFIRMED=tx-confirmed-audit-sub`, `GCS_LOG_BUCKET` |
| gateway        | `PORT=8080`, `AUTH_URL=http://...:8081`, `ACCOUNT_URLS=http://a:8082,http://b:8082`                |
| monitor        | `MONITOR_KEY`, `MONITOR_TARGETS="Auth@http://...:8081,Account-1@http://...:8082,..."`, `MONITOR_INTERVAL_SEC` |

---

## Despliegue en GCP

Recursos previos (uno por proyecto):

```bash
# Topics + suscripciones Pub/Sub
gcloud pubsub topics create tx-events
gcloud pubsub topics create tx-confirmed
gcloud pubsub subscriptions create tx-events-sub          --topic=tx-events
gcloud pubsub subscriptions create tx-events-audit-sub    --topic=tx-events
gcloud pubsub subscriptions create tx-confirmed-audit-sub --topic=tx-confirmed

# Buckets
gsutil mb gs://fintech-artifacts-$PROJECT_ID
gsutil mb gs://fintech-logs-$PROJECT_ID

# Secrets
echo -n "<jwt>"     | gcloud secrets create jwt-secret    --data-file=-
echo -n "<monkey>"  | gcloud secrets create monitor-key   --data-file=-

# Sube los uber-jars
for m in auth-service account-service transaction-service audit-service gateway-service; do
  gsutil cp $m/target/$m.jar gs://fintech-artifacts-$PROJECT_ID/$m.jar
done
```

En cada VM, instalar el servicio como unit de **systemd** con el script provisto:

```bash
# Sintaxis: sudo ./install-service.sh <serviceName> <port> <jarName>
sudo ./deploy/install-service.sh auth         8081 auth-service.jar
sudo ./deploy/install-service.sh account1     8082 account-service.jar
sudo ./deploy/install-service.sh transaction1 8083 transaction-service.jar
sudo ./deploy/install-service.sh audit        8084 audit-service.jar
sudo ./deploy/install-service.sh gateway      8080 gateway-service.jar
```

El script descarga el jar desde `gs://fintech-artifacts-$PROJECT_ID/`, crea `/etc/fintech/<service>.env`, registra la unit en `/etc/systemd/system/` y la habilita. Edita el `.env` para apuntar a tus secrets/URLs y reinicia con `systemctl restart <service>`.

---

## Frontend

El `gateway-service` empaqueta y sirve dos SPAs estáticas:

- `/user/` — login, saldo, depósitos, retiros, transferencias e historial.
- `/admin/` — total del sistema, usuarios, transacciones por usuario y métricas.

Ambas consumen el Gateway vía `/api/...`, evitando CORS.

---

## Monitor TUI

```bash
export MONITOR_KEY=<misma-que-en-secrets>
export MONITOR_TARGETS="Gateway@http://10.0.0.1:8080,Auth@http://10.0.0.2:8081,Account-1@http://10.0.0.3:8082,Tx-1@http://10.0.0.4:8083,Audit@http://10.0.0.5:8084"
export MONITOR_INTERVAL_SEC=3

java -jar monitor-lanterna/target/monitor-lanterna.jar
# q para salir
```

---

## Estructura del repositorio

```
fintech-gcp/
├── pom.xml                      # parent POM
├── common/                      # librería compartida
├── auth-service/
├── account-service/
├── transaction-service/
├── audit-service/
├── gateway-service/             # incluye src/main/resources/static (UI)
├── simulator-cli/
├── monitor-lanterna/
└── deploy/
    ├── install-service.sh       # instalador systemd para VMs
    └── README-deploy.md
```

