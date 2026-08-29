# stats-service

**English** | [Español](README.es.md)

Portfolio statistics microservice. It exposes an internal HTTP API that queries OP.GG and HenrikDev, transforms their responses, and returns an aggregated view of League of Legends and VALORANT statistics.

The service is implemented with Java 21 and Spring Boot. It is not public in production: Nginx receives Internet traffic, forwards it to the BFF, and only the BFF can call `stats-service` inside the private Docker network.

## Sources and scope

This document distinguishes between two sources:

- **Application:** behavior verified in this repository's code, including controllers, HTTP clients, transformations, configuration, tests, `Dockerfile`, and publishing workflow.
- **Infrastructure:** the current Terraform, AWS, and Docker Compose deployment contract provided for this service. The Terraform files and generated Compose file are not part of this repository.

Recommendations are explicitly labeled and do not describe existing capabilities.

## Responsibilities and boundaries

`stats-service` currently:

- Exposes one aggregated statistics operation.
- Queries a fixed profile: `Jennly1510#LAN`.
- Retrieves League of Legends statistics through a JSON-RPC request to OP.GG.
- Retrieves a VALORANT account, MMR, and competitive match history through HenrikDev.
- Calculates and normalizes the fields consumed by the BFF.
- Performs all processing in memory and does not persist data.

This service is not responsible for:

- Terminating TLS, resolving the public domain, or accepting direct Internet traffic.
- Routing public requests; that decision belongs to the BFF.
- Authenticating public clients; no authentication was found in this code.
- Using S3, a database, cache, queue, or persistent storage.
- Consuming the EC2 IAM Role or instance credentials.

## Architecture

```mermaid
flowchart LR
    Client[Client] --> DNS[External DNS<br/>api-portfolio.zapto.org]
    DNS --> EIP[Elastic IP]
    EIP --> SG[Security Group<br/>TCP 80 and 443]

    subgraph EC2[EC2 Amazon Linux 2023 · us-east-1]
        Nginx[Nginx<br/>TLS and HTTP → HTTPS redirect<br/>edge network]
        BFF[BFF :8080<br/>edge + microservices networks]
        Stats[stats-service :8082<br/>microservices network only]
        Language[language-service<br/>microservices network only]

        Nginx -->|http://bff:8080| BFF
        BFF -->|http://stats-service:8082| Stats
        BFF --> Language
    end

    SG --> Nginx
    Stats -->|HTTPS through EC2 egress| OPGG[OP.GG]
    Stats -->|HTTPS + Authorization| Henrik[HenrikDev]

    NoDirect[✕ Client and Nginx have no direct access to stats-service]:::warning
    NoDirect -.-> Stats

    classDef warning fill:#fff3cd,stroke:#b58105,color:#4d3900
```

The complete statistics request flow is:

1. The client resolves `api-portfolio.zapto.org`, whose externally managed DNS points to the Elastic IP.
2. The Security Group accepts HTTP/HTTPS traffic only on ports 80 and 443.
3. Nginx redirects HTTP to HTTPS, terminates TLS, and forwards the request to the BFF at `http://bff:8080`.
4. The BFF decides whether to delegate the request to `http://stats-service:8082`.
5. `stats-service` queries OP.GG first. If that stage succeeds, it performs the three HenrikDev requests concurrently using virtual threads.
6. The aggregated response returns through the BFF and Nginx to the client.

Nginx and `stats-service` do not share a Docker network. Therefore, Nginx cannot resolve or call the microservice directly.

## Technology and project structure

| Component | Verified use |
| --- | --- |
| Java 21 | Language and build/runtime version |
| Spring Boot 4.1.0 | Bootstrap, configuration, and embedded server |
| Spring Web MVC | REST controller and servlet API |
| Spring `RestClient` | Synchronous HTTP client for OP.GG and HenrikDev |
| Resilience4j 2.4.0 | Provider retry and circuit-breaker policies |
| Jackson 3 (`tools.jackson`) | JSON trees and streaming parsing |
| Spring Boot Actuator | Health endpoints |
| Spring Cloud 2025.1.2 | BOM imported by Maven |
| Spring Cloud Gateway Server Web MVC | Declared dependency; no Gateway routes were found in the repository |
| Maven Wrapper 3.9.16 | Build and test tooling |
| Embedded Tomcat | HTTP server provided by Spring Web MVC |

Main structure:

```text
src/main/java/com/juandiego/stats_service/
├── clients/       # Requests to OP.GG and HenrikDev
├── controllers/   # HTTP API
├── exceptions/    # Provider exceptions and global HTTP error mapping
├── filters/       # Correlation ID and terminal request logging
├── observability/ # Structured HTTP log context and emitter
├── resilience/    # Provider timeout, retry, and circuit-breaker policy
├── responses/     # Internal records
├── services/      # Transformation and aggregation
└── utils/         # MediaType utility; unused by the current flow
```

`ApiResponse<T>` is defined, but the current controller does not use it or wrap its response with that record.

## Port and endpoints

The application configures:

```properties
server.port=${PORT:8082}
```

It therefore listens on `8082` when `PORT` is not defined. This matches `EXPOSE 8082` in the `Dockerfile` and `STATS_SERVICE_URL=http://stats-service:8082` in the BFF.

> `EXPOSE 8082` is image metadata, not a published host port. The production Compose service has no `ports` entry.

### Business API

| Method | Path | Input | Behavior |
| --- | --- | --- | --- |
| `GET` | `/api/stats` | No body, parameters, or path variables | Returns aggregated statistics for the fixed profile |
| `GET` | `/api/stats/` | No body, parameters, or path variables | Same operation; the trailing slash is declared explicitly |

There is no input validation because the endpoint accepts no client-provided values. Region, platform, name, and tag are defined in the controller.

The response contains two top-level objects, `lol` and `valorant`:

| Object | Field | Type | Source or calculation |
| --- | --- | --- | --- |
| `lol` | `level` | integer | Level extracted from the OP.GG profile |
| `lol` | `rank` | string | Tier and Roman-numeral division (`I` through `IV`) |
| `lol` | `lp` | integer | League Points |
| `lol` | `wins` | integer | Wins |
| `lol` | `losses` | integer | Losses |
| `lol` | `winRate` | decimal | `wins / (wins + losses) * 100`, rounded to 2 decimal places; `0.0` with no games |
| `lol` | `mostPlayedChampion` | string | Main champion extracted from the profile |
| `valorant` | `accountLevel` | integer | HenrikDev `data.account_level` |
| `valorant` | `rank` | string | MMR `data.current.tier.name` |
| `valorant` | `rr` | integer | `data.current.rr` |
| `valorant` | `kd` | decimal | Aggregated kills/deaths, rounded to 2 decimal places; when deaths is 0, uses kills |
| `valorant` | `headshotPercentage` | decimal | Headshots over headshots + bodyshots + legshots, rounded to 1 decimal place |
| `valorant` | `mainAgent` | string or `null` | Agent with the most appearances; ties keep the first encountered agent |

The operation is **all or nothing**: no partial response is returned when a provider fails or its payload does not match the expected structure.

### Actuator

The following endpoints were verified locally with the current configuration:

| Method | Path | Purpose |
| --- | --- | --- |
| `GET` | `/actuator` | Index of exposed Actuator links |
| `GET` | `/actuator/health` | Overall health |
| `GET` | `/actuator/health/liveness` | Liveness state |
| `GET` | `/actuator/health/readiness` | Readiness state |

There are no custom health indicators for OP.GG or HenrikDev. An `UP` status does not confirm that `/api/stats` can complete its integrations. The current infrastructure also does not connect these endpoints to a Docker Compose health check or readiness condition.

## External integrations

### OP.GG

`OPGGClient` creates a `RestClient` with `SERVICES_OPGG_URL` as its base URL. The operation sends a `POST` request to that same URL without appending a path, using `Content-Type: application/json` and accepting `application/json` or `text/event-stream`.

JSON-RPC body constructed by the code:

```json
{
  "jsonrpc": "2.0",
  "id": 2,
  "method": "tools/call",
  "params": {
    "name": "lol_get_summoner_profile",
    "arguments": {
      "region": "LAN",
      "game_name": "Jennly1510",
      "tag_line": "LAN",
      "desired_output_fields": [
        "data.summoner"
      ]
    }
  }
}
```

The service reads `result.content[0].text` and interprets it with regular expressions to extract level, solo rank, LP, wins, losses, and most-played champion. It validates that:

- The profile text is not blank.
- All three expected sections are present.
- The division is between 1 and 4.

This integration depends on the provider's current textual format rather than a typed JSON model.

### HenrikDev

`HenrikDevClient` also uses Spring `RestClient`. It sends the value of `HENRIKDEV_API_KEY` exactly as the HTTP `Authorization` header; the code does not prepend `Bearer` or any other scheme.

The paths relative to `SERVICES_HENRIKDEV_URL` are:

| Method | Path | Use |
| --- | --- | --- |
| `GET` | `/valorant/v2/account/{gameName}/{tagLine}` | Account profile and level |
| `GET` | `/valorant/v3/mmr/{region}/{platform}/{gameName}/{tagLine}` | Current rank and RR |
| `GET` | `/valorant/v4/matches/{region}/{platform}/{gameName}/{tagLine}?mode={mode}&size={size}` | Match history |

The flow invoked by the controller uses:

- Account: `gameName=Jennly1510`, `tagLine=LAN`.
- MMR: `region=na`, `platform=PC`, `gameName=Jennly1510`, `tagLine=LAN`.
- Matches: the same values, with `mode=competitive` and `size=20`.

The three requests are started concurrently using `CompletableFuture` and a virtual-thread `ExecutorService`. The logging MDC is propagated to those tasks so provider events retain the request correlation ID. If one fails, the service attempts to cancel the others and propagates the cause.

The match history is processed with a streaming JSON parser. For every match, the client finds the player name and tag case-insensitively, discards other players, and requires non-negative values for agent, kills, deaths, headshots, bodyshots, and legshots. `HenrikDevService` then aggregates the matches and calculates K/D, headshot percentage, and main agent.

### Timeouts, retries, and errors

Each provider has an isolated JDK HTTP client and Resilience4j policy:

| Behavior | OP.GG default | HenrikDev default |
| --- | --- | --- |
| Connection timeout | 2 seconds | 2 seconds |
| Read timeout | 8 seconds | 5 seconds |
| Attempts | 2 total: initial call plus at most one retry | 2 total: initial call plus at most one retry |
| Retry delay | Exponential backoff from 200 ms, multiplier 2, with 50% jitter | Same |
| Circuit window | Last 10 logical calls, evaluated after at least 5 | Same |
| Opening threshold | 50% failures | 50% failures |
| Open state | 30 seconds, then 2 half-open trial calls | Same |

Retries apply only to network unavailability, timeouts, HTTP `408`, and provider `5xx` responses. Invalid payloads, `429`, and other `4xx` responses are not retried. OP.GG uses `POST`, but its configured JSON-RPC operation is a read-only lookup and is intentionally treated as retryable for the listed transient failures. The circuit breaker wraps the complete retry sequence, so one incoming operation contributes one circuit result instead of one result per attempt. There is no fallback, partial response, cache, or rate limiter.

Both provider clients convert failures into a shared `ProviderServiceException` contract. `GlobalExceptionHandler` maps the failure type to a stable API status and code:

| Failure type | API status | Error code | Meaning |
| --- | --- | --- | --- |
| `UNAVAILABLE` | `503 Service Unavailable` | `PROVIDER_UNAVAILABLE` | Network access failed for a reason other than a recognized timeout |
| `TIMEOUT` | `504 Gateway Timeout` | `PROVIDER_TIMEOUT` | The provider request timed out |
| `CIRCUIT_OPEN` | `503 Service Unavailable` | `PROVIDER_CIRCUIT_OPEN` | Calls are rejected locally while the provider circuit is open |
| `UPSTREAM_ERROR` | `502 Bad Gateway` | `PROVIDER_UPSTREAM_ERROR` | The provider returned an HTTP error; `upstreamStatus` contains its status |
| `INVALID_RESPONSE` | `502 Bad Gateway` | `PROVIDER_INVALID_RESPONSE` | The provider returned a missing, malformed, or semantically invalid response |

The same handler also maps an unknown application route to `404 RESOURCE_NOT_FOUND`, other Spring MVC client errors to `4xx INVALID_REQUEST`, and unexpected failures to `500 INTERNAL_ERROR`. Internal exception details are not returned to the caller.

The response is JSON and contains `timestamp`, `status`, `error`, `code`, `message`, `provider`, `operation`, `upstreamStatus`, `path`, and `correlationId`. For example:

```json
{
  "timestamp": "2026-08-25T23:30:00Z",
  "status": 502,
  "error": "Bad Gateway",
  "code": "PROVIDER_UPSTREAM_ERROR",
  "message": "HenrikDev returned an error response",
  "provider": "henrikdev",
  "operation": "getMmr",
  "upstreamStatus": 429,
  "path": "/api/stats",
  "correlationId": "4af89d5e-9a6e-4d38-a9f2-7e272df65b62"
}
```

Every request accepts an optional `X-Correlation-ID` header. Safe values of at most 128 characters are reused; otherwise, the service generates a UUID. The selected value is returned in the same response header, included in error responses, and added to the logging MDC.

## Environment variables

| Variable | Required | Secret | Purpose |
| --- | --- | --- | --- |
| `SERVICES_OPGG_URL` | Yes | No | Full/base URL used by the OP.GG client; the code appends no path |
| `SERVICES_HENRIKDEV_URL` | Yes | No | HenrikDev base URL |
| `HENRIKDEV_API_KEY` | Yes | **Yes** | Value sent unchanged in HenrikDev's `Authorization` header |
| `PORT` | No | No | Overrides the internal port; defaults to `8082` |
| `LOGGING_STRUCTURED_FORMAT_CONSOLE` | No | No | Console log format; defaults to `logstash`; set an empty value to use the standard text format locally |
| `LOGGING_STACKTRACE_MAX_LENGTH` | No | No | Maximum structured stack-trace length; defaults to `4096` characters |

The three variables supplied by Terraform's `stats_environment` match the properties required by Spring exactly. Terraform does not supply `PORT`, which is compatible because the application defaults to `8082`.

The resilience defaults can be overridden through Spring properties under `services.<provider>.resilience`. Spring Boot also accepts their standard environment-variable equivalents.

| Property suffix | OP.GG | HenrikDev |
| --- | --- | --- |
| `connect-timeout` | `2s` | `2s` |
| `read-timeout` | `8s` | `5s` |
| `retry.max-attempts` | `2` | `2` |
| `retry.initial-delay` | `200ms` | `200ms` |
| `retry.multiplier` | `2.0` | `2.0` |
| `retry.jitter` | `0.5` | `0.5` |
| `circuit-breaker.sliding-window-size` | `10` | `10` |
| `circuit-breaker.minimum-number-of-calls` | `5` | `5` |
| `circuit-breaker.failure-rate-threshold` | `50.0` | `50.0` |
| `circuit-breaker.open-state-duration` | `30s` | `30s` |
| `circuit-breaker.half-open-permitted-calls` | `2` | `2` |

Example configuration without real values:

```dotenv
SERVICES_OPGG_URL=https://replace-me.example
SERVICES_HENRIKDEV_URL=https://replace-me.example
HENRIKDEV_API_KEY=<secret>
PORT=8082
LOGGING_STRUCTURED_FORMAT_CONSOLE=logstash
LOGGING_STACKTRACE_MAX_LENGTH=4096
```

The included VS Code launch profile can read a `.env` file, and `.gitignore` excludes it. Still, never store or commit a real credential in the repository.

## Local development

Requirements:

- JDK 21.
- Network access to the configured providers.
- A valid HenrikDev credential.
- Docker, only when running the image.

### PowerShell

```powershell
$env:SERVICES_OPGG_URL = "https://replace-me.example"
$env:SERVICES_HENRIKDEV_URL = "https://replace-me.example"
$env:HENRIKDEV_API_KEY = "<secret>"
$env:PORT = "8082"

.\mvnw.cmd spring-boot:run
```

### Bash

```bash
export SERVICES_OPGG_URL='https://replace-me.example'
export SERVICES_HENRIKDEV_URL='https://replace-me.example'
export HENRIKDEV_API_KEY='<secret>'
export PORT='8082'

./mvnw spring-boot:run
```

This check does not call the external providers:

```bash
curl http://localhost:8082/actuator/health
```

The business request does perform real external calls:

```bash
curl http://localhost:8082/api/stats
```

If the Maven Wrapper cannot run in the local environment, use a compatible Maven installation:

```bash
mvn spring-boot:run
```

## Tests

Command intended by the repository:

```bash
./mvnw test
```

On Windows:

```powershell
.\mvnw.cmd test
```

Verified status of the current test suite:

| Test | Status | Detail |
| --- | --- | --- |
| `HenrikDevClientTests` | Passes | Verifies match parsing plus HenrikDev HTTP-error and malformed-payload classification |
| `OPGGClientTests` | Passes | Verifies retryable HTTP errors and rejection without another provider call when the circuit is open |
| `ProviderResiliencePolicyTests` | Passes | Verifies selective retry, no retry for `429`, and the configured circuit threshold |
| `GlobalExceptionHandlerTests` | Passes | Verifies provider, framework-client, and unexpected-error contracts plus correlation handling |
| `HttpRequestLoggingTests` | Passes | Verifies one terminal structured event for success, unknown-route, provider-failure, and unexpected-failure requests |
| `HenrikDevServiceTests` | Passes | Verifies aggregation using the production history size |
| `StatsServiceApplicationTests` | Passes | Verifies that the Spring context starts and binds both providers' resilience defaults |

Observed total: 19 tests executed, 0 failures, and 0 errors. There is still no end-to-end test against real provider environments.

### JVM packaging

The standard package command runs the test suite before producing the JAR:

```bash
./mvnw clean package
```

To reproduce the `Dockerfile` behavior and build the JAR without running tests:

```bash
./mvnw clean package -DskipTests
java -jar target/stats_service-0.0.1-SNAPSHOT.jar
```

The Java process requires the same environment variables described above.

## Docker build and execution

The `Dockerfile` uses a multi-stage build:

1. Maven 3.9.16 with Eclipse Temurin 21 downloads dependencies and builds the JAR.
2. Eclipse Temurin 21 JRE runs `/app/app.jar`.
3. The image declares `EXPOSE 8082` and starts with `java -jar app.jar`.

Local build:

```bash
docker build -t stats-service:local .
```

Local execution with an explicitly published host port:

```bash
docker run --rm \
  --name stats-service-local \
  -p 8082:8082 \
  -e SERVICES_OPGG_URL='https://replace-me.example' \
  -e SERVICES_HENRIKDEV_URL='https://replace-me.example' \
  -e HENRIKDEV_API_KEY='<secret>' \
  stats-service:local
```

The `-p 8082:8082` publication is for development only. Production does not publish this port.

The image build runs `./mvnw clean package -DskipTests -B`; therefore, tests do not currently act as a quality gate for the image.

### Image publishing

The `.github/workflows/docker-publish.yml` workflow builds for `linux/amd64` and publishes to Docker Hub:

```text
<dockerhub_username>/portfolio-microservices-stats_service:<tag>
```

It runs on pushes to `main`, tags matching `v*.*.*`, and manual dispatch. It generates `latest` for the default branch, `sha-*`, and semantic-version tags for releases.

## Terraform and Docker Compose deployment

### AWS

| Resource or property | Current configuration |
| --- | --- |
| Region | `us-east-1` |
| Compute | One Amazon Linux 2023 EC2 instance |
| Default instance type | `t3.small` |
| Root disk | 20 GiB, encrypted `gp3` |
| VPC | `10.0.0.0/16` |
| Public subnet | `10.0.1.0/24`, one Availability Zone |
| Internet egress | Internet Gateway, `0.0.0.0/0` route, and unrestricted IPv4 egress |
| Public address | Elastic IP |
| Domain | `api-portfolio.zapto.org`, managed externally |
| Public ingress | TCP 80 for HTTP/ACME challenges and TCP 443 for HTTPS, both to Nginx |
| Administration | AWS Systems Manager Session Manager; SSH port 22 is not open |

There is no Load Balancer, Auto Scaling Group, ECS, Kubernetes, NAT Gateway, or second instance.

### EC2 bootstrap

Terraform generates `user_data` with `templatefile()`. The first boot essentially performs these steps:

1. Installs and starts Docker.
2. Installs Docker Compose.
3. Generates the Nginx configuration and `/opt/portfolio/compose.yaml`.
4. Pulls the images.
5. Runs `docker compose up -d nginx bff language-service stats-service`.
6. Issues the initial Let's Encrypt certificate with Certbot.
7. Configures certificate renewal.

Nginx is the only public entry point. Certbot runs on demand to issue or renew certificates.

### Container contract

| Property | Current value |
| --- | --- |
| Compose service name | `stats-service` |
| Restart policy | `unless-stopped` |
| Internal port | `8082` |
| Host-published port | None |
| Persistent volumes | None |
| Compose health check | None |
| Fixed IP address | None |
| Network | `microservices` only |
| URL from the BFF | `http://stats-service:8082` |

Docker's embedded DNS resolves `stats-service`; consumers must not depend on a container IP address. Treat the container filesystem as ephemeral.

### Docker networks

| Bridge network | Relevant members | Function |
| --- | --- | --- |
| `edge` | Nginx, BFF | Entry layer and proxy to the BFF |
| `microservices` (`172.30.0.0/24`) | BFF, language-service, stats-service | Private service-to-service communication |

The BFF belongs to both networks and acts as the logical bridge. `stats-service` belongs only to `microservices`, can reach the Internet through EC2 egress, and receives no direct traffic from the Internet or Nginx.

### Application/infrastructure compatibility

| Contract | Code | Infrastructure | Status |
| --- | --- | --- | --- |
| Port | `${PORT:8082}` and `EXPOSE 8082` | BFF uses `http://stats-service:8082` | Compatible with the default value |
| OP.GG URL | `SERVICES_OPGG_URL` | `stats_environment.SERVICES_OPGG_URL` | Compatible |
| HenrikDev URL | `SERVICES_HENRIKDEV_URL` | `stats_environment.SERVICES_HENRIKDEV_URL` | Compatible |
| HenrikDev API key | `HENRIKDEV_API_KEY` | `stats_environment.HENRIKDEV_API_KEY` | Compatible; secret |
| Image version | CI publishes versioned `stats-service` tags | Terraform uses `stats_version` for the `stats-service` image | Compatible |
| Health | Actuator exposes health | Compose defines no health check | Capability available but not integrated |

Changing `PORT` to a value other than `8082` without also updating `STATS_SERVICE_URL` in the BFF would break communication.

## Security and secrets

- TLS terminates at Nginx; the BFF and `stats-service` communicate over HTTP inside Docker.
- Configure the external integrations with HTTPS URLs. The code uses the scheme supplied in the variables and does not enforce HTTPS.
- `HENRIKDEV_API_KEY` is secret and must not appear in documentation, logs, images, or commits.
- Terraform marks `stats_environment` as sensitive, but renders its values into `user_data` and the EC2 Compose file. They may also remain in Terraform state and cloud-init artifacts.
- AWS Secrets Manager and SSM Parameter Store are not currently used for this credential.
- A persistent `DOCKER-USER` rule blocks `stats-service` from accessing the EC2 Instance Metadata Service. Only `language-service`, with the fixed IP `172.30.0.10`, is allowed access.
- `stats-service` has no IAM identity of its own, does not consume the EC2 IAM Role, and does not depend on the `language-service` S3 bucket.
- No Spring Security or endpoint-level authentication was found. Current protection depends on network isolation and access through the BFF.
- The infrastructure currently provides no WAF or rate limiting.
- Provider-failure logs omit API keys and provider payloads. Client-supplied correlation IDs are accepted only when they match the restricted safe-character format and length.

**Recommendation:** migrate `HENRIKDEV_API_KEY` to AWS Secrets Manager or SSM Parameter Store and prevent the secret from being rendered into `user_data`, Compose, and state without an explicit encryption and access strategy.

## Logs and diagnostics

Spring Boot writes Logstash-compatible JSON logs to stdout/stderr by default, which Docker captures. Every inbound HTTP request emits exactly one terminal `http.request_completed` event, including successful responses, redirects, client errors, unknown routes, provider failures, and unexpected errors. Its common fields are `http_method`, `path`, `route` when one matched, `http_status`, `outcome`, and `duration_ms`.

For error responses, that same event adds `error_code` and exception context when available. Provider failures also add `provider`, `operation`, and `upstream_status`. Responses below `500` are logged at `INFO`; `5xx` responses are logged at `ERROR` with the exception stack trace. Request bodies, query values, headers, credentials, and provider payloads are never included.

Provider resilience emits only non-terminal operational events:

- `provider.retry_scheduled`, with the provider, operation, error code, retry number, and selected jittered delay.
- `provider.circuit_state_changed`, with the provider and previous/new circuit states.

The former `provider.request_failed` and `provider.error_response` terminal events were removed so one failure cannot produce duplicate final records. `correlation_id` is supplied through the logging MDC for the terminal event and resilience events, including provider calls executed on HenrikDev virtual threads. Structured stack traces are capped at 4096 characters by default and can be adjusted with `LOGGING_STACKTRACE_MAX_LENGTH`. Set `LOGGING_STRUCTURED_FORMAT_CONSOLE` to an empty value when human-readable local console output is preferred.

From an SSM session on the EC2 instance:

```bash
cd /opt/portfolio
docker compose ps stats-service
docker compose logs --tail=200 stats-service
docker compose logs -f stats-service
```

Terraform does not configure centralized logs, exported metrics, distributed traces, dashboards, or alerts. The Actuator dependency and standard container logs do not constitute a centralized observability platform.

## Known limitations

1. **EC2 replacement:** the resource uses `user_data_replace_on_change = true`. Changes to rendered images or variables can replace the entire instance during `terraform apply`; always review the plan.
2. **Fixed profile:** the endpoint accepts no alternative player, region, or platform.
3. **OP.GG format coupling:** extraction relies on regular expressions over a textual provider representation.
4. **Uncalibrated resilience defaults:** timeout and circuit values are conservative defaults, not values derived from production latency percentiles, traffic, or an agreed request SLO. There is still no fallback or partial response.
5. **Health check not integrated:** Actuator exists, but Compose does not use it and its health does not check the providers.
6. **Build skips tests:** the `Dockerfile` packages with `-DskipTests`.
7. **Materialized secret:** the API key may remain in Terraform state, `user_data`, cloud-init, and Compose.
8. **No high availability:** one EC2 instance, one AZ, one container instance, and no load balancer, auto scaling, or rolling deployments.
9. **No persistence or centralized observability:** there are no volumes, database, cache, queue, metrics, traces, dashboards, or alerts.

## Troubleshooting

### The application does not start

Confirm that all three required variables are defined and that the URLs are valid:

```text
SERVICES_OPGG_URL
SERVICES_HENRIKDEV_URL
HENRIKDEV_API_KEY
```

Do not publish their values when sharing logs or diagnostics.

### The BFF cannot connect

Verify:

- The container is running in `docker compose ps`.
- The Compose service is still named `stats-service`.
- The BFF and `stats-service` both belong to `microservices`.
- The application is listening on `8082` and `PORT` has not overridden it.
- The BFF uses `STATS_SERVICE_URL=http://stats-service:8082`.

Do not solve this by publishing `8082` on the EC2 host: the design requires private access from the BFF.

### `/actuator/health` returns `UP`, but `/api/stats` fails

This is possible because there are no health indicators for OP.GG or HenrikDev. Check the logs, URLs, API key, and EC2 HTTPS egress.

### `/api/stats` returns a provider error

Verifiable causes include:

- Provider unavailability or timeout.
- An HTTP error response from OP.GG or HenrikDev.
- A change in the OP.GG profile text.
- A HenrikDev payload missing required objects or fields.
- An invalid HenrikDev API key.

The service does not return partial data: a failure at any stage fails the complete operation.

Use the `code`, `provider`, `operation`, and optional `upstreamStatus` fields to classify the failure. Search the JSON logs using the response's `correlationId` or `X-Correlation-ID` header; do not publish credentials when sharing diagnostics.

### Terraform plans to replace the EC2 instance

Review the rendered `user_data` changes. With `user_data_replace_on_change = true`, an image or configuration change can cause full replacement rather than an in-place update.

## Pending recommendations

The following actions are not currently implemented:

1. Make successful tests a prerequisite for image builds instead of using `-DskipTests`.
2. Calibrate the resilience defaults using production latency, error-rate, and request-SLO data.
3. Export the structured logs and add metrics, dashboards, traces, and alerts.
4. Connect a Compose health check to Actuator and define meaningful readiness.
5. Externalize the secret through Secrets Manager or SSM Parameter Store.
