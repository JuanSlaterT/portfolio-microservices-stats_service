# stats-service

[English](README.md) | **Español**

Microservicio de estadísticas del portafolio. Expone una API HTTP interna que consulta OP.GG y HenrikDev, transforma sus respuestas y devuelve una vista agregada de estadísticas de League of Legends y VALORANT.

El servicio está implementado con Java 21 y Spring Boot. En producción no es público: Nginx recibe el tráfico de Internet, lo entrega al BFF y solo el BFF puede llamar a `stats-service` dentro de la red privada de Docker.

## Fuentes y alcance

Este documento distingue dos fuentes:

- **Aplicación:** comportamiento verificado en el código de este repositorio, incluidos controladores, clientes HTTP, transformaciones, configuración, pruebas, `Dockerfile` y workflow de publicación.
- **Infraestructura:** contrato de despliegue vigente proporcionado para Terraform, AWS y Docker Compose. Los archivos Terraform y el Compose generado no forman parte de este repositorio.

Las recomendaciones aparecen expresamente como tales; no describen capacidades existentes.

## Responsabilidades y límites

`stats-service` actualmente:

- Expone una operación agregada de estadísticas.
- Consulta un perfil fijo: `Jennly1510#LAN`.
- Obtiene estadísticas de League of Legends mediante una llamada JSON-RPC a OP.GG.
- Obtiene cuenta, MMR e historial competitivo de VALORANT mediante HenrikDev.
- Calcula y normaliza los campos que consume el BFF.
- Mantiene todo el procesamiento en memoria y no persiste datos.

No es responsabilidad de este servicio:

- Terminar TLS, resolver el dominio público o aceptar tráfico directo de Internet.
- Enrutar solicitudes públicas; esa decisión corresponde al BFF.
- Autenticar clientes públicos; no se encontró autenticación en este código.
- Usar S3, una base de datos, caché, cola o almacenamiento persistente.
- Consumir el IAM Role de la EC2 o credenciales de instancia.

## Arquitectura

```mermaid
flowchart LR
    Client[Cliente] --> DNS[DNS externo<br/>api-portfolio.zapto.org]
    DNS --> EIP[Elastic IP]
    EIP --> SG[Security Group<br/>TCP 80 y 443]

    subgraph EC2[EC2 Amazon Linux 2023 · us-east-1]
        Nginx[Nginx<br/>TLS y redirección HTTP → HTTPS<br/>red edge]
        BFF[BFF :8080<br/>redes edge + microservices]
        Stats[stats-service :8082<br/>solo red microservices]
        Language[language-service<br/>solo red microservices]

        Nginx -->|http://bff:8080| BFF
        BFF -->|http://stats-service:8082| Stats
        BFF --> Language
    end

    SG --> Nginx
    Stats -->|HTTPS mediante egreso de la EC2| OPGG[OP.GG]
    Stats -->|HTTPS + Authorization| Henrik[HenrikDev]

    NoDirect[✕ Cliente y Nginx no tienen acceso directo a stats-service]:::warning
    NoDirect -.-> Stats

    classDef warning fill:#fff3cd,stroke:#b58105,color:#4d3900
```

El flujo completo de una solicitud de estadísticas es:

1. El cliente resuelve `api-portfolio.zapto.org`, cuyo DNS externo apunta a la Elastic IP.
2. El Security Group acepta únicamente HTTP/HTTPS en los puertos 80 y 443.
3. Nginx redirige HTTP a HTTPS, termina TLS y reenvía la solicitud al BFF mediante `http://bff:8080`.
4. El BFF decide si delega la solicitud a `http://stats-service:8082`.
5. `stats-service` consulta primero OP.GG. Si esa etapa termina correctamente, realiza las tres consultas de HenrikDev en paralelo usando virtual threads.
6. La respuesta agregada vuelve por BFF y Nginx hasta el cliente.

Nginx y `stats-service` no comparten una red Docker. Por ello, Nginx no puede resolver ni llamar directamente al microservicio.

## Tecnología y estructura

| Componente | Uso verificado |
| --- | --- |
| Java 21 | Lenguaje y versión de compilación/ejecución |
| Spring Boot 4.1.0 | Arranque, configuración y servidor embebido |
| Spring Web MVC | Controlador REST y API servlet |
| Spring `RestClient` | Cliente HTTP síncrono para OP.GG y HenrikDev |
| Resilience4j 2.4.0 | Políticas de reintentos y circuit breaker para proveedores |
| Jackson 3 (`tools.jackson`) | Árboles JSON y parsing por streaming |
| Spring Boot Actuator | Endpoints de salud |
| Spring Cloud 2025.1.2 | BOM importado por Maven |
| Spring Cloud Gateway Server Web MVC | Dependencia declarada; no se encontraron rutas Gateway en el repositorio |
| Maven Wrapper 3.9.16 | Construcción y pruebas |
| Tomcat embebido | Servidor HTTP aportado por Spring Web MVC |

Estructura principal:

```text
src/main/java/com/juandiego/stats_service/
├── clients/       # Solicitudes a OP.GG y HenrikDev
├── controllers/   # API HTTP
├── exceptions/    # Excepciones de proveedor y mapeo global de errores HTTP
├── filters/       # Correlation ID y logging terminal de solicitudes
├── observability/ # Contexto y emisor de logs HTTP estructurados
├── resilience/    # Timeouts, reintentos y circuit breaker de proveedores
├── responses/     # Records internos
├── services/      # Transformación y agregación
└── utils/         # Utilidad de MediaType; no usada por el flujo actual
```

`ApiResponse<T>` está definido, pero el controlador actual no lo usa ni envuelve su respuesta con ese record.

## Puerto y endpoints

La aplicación configura:

```properties
server.port=${PORT:8082}
```

Por tanto, usa `8082` si `PORT` no está definido. Esto coincide con `EXPOSE 8082` en el `Dockerfile` y con `STATS_SERVICE_URL=http://stats-service:8082` en el BFF.

> `EXPOSE 8082` es metadato de la imagen, no una publicación del puerto. El Compose de producción no tiene una sección `ports` para este servicio.

### API de negocio

| Método | Ruta | Entrada | Comportamiento |
| --- | --- | --- | --- |
| `GET` | `/api/stats` | Sin body, parámetros ni path variables | Devuelve las estadísticas agregadas del perfil fijo |
| `GET` | `/api/stats/` | Sin body, parámetros ni path variables | Misma operación; la barra final está declarada explícitamente |

No hay validación de entrada porque el endpoint no recibe valores del cliente. Región, plataforma, nombre y tag están definidos en el controlador.

La respuesta contiene dos objetos de primer nivel, `lol` y `valorant`:

| Objeto | Campo | Tipo | Origen o cálculo |
| --- | --- | --- | --- |
| `lol` | `level` | entero | Nivel extraído del perfil de OP.GG |
| `lol` | `rank` | texto | Tier y división romana (`I` a `IV`) |
| `lol` | `lp` | entero | League Points |
| `lol` | `wins` | entero | Victorias |
| `lol` | `losses` | entero | Derrotas |
| `lol` | `winRate` | decimal | `wins / (wins + losses) * 100`, redondeado a 2 decimales; `0.0` sin partidas |
| `lol` | `mostPlayedChampion` | texto | Campeón principal extraído del perfil |
| `valorant` | `accountLevel` | entero | `data.account_level` de HenrikDev |
| `valorant` | `rank` | texto | `data.current.tier.name` del MMR |
| `valorant` | `rr` | entero | `data.current.rr` |
| `valorant` | `kd` | decimal | Kills/deaths agregados, redondeado a 2 decimales; si deaths es 0, usa kills |
| `valorant` | `headshotPercentage` | decimal | Headshots sobre headshots + bodyshots + legshots, redondeado a 1 decimal |
| `valorant` | `mainAgent` | texto o `null` | Agente con más apariciones; en empate conserva el primero encontrado |

La operación es **todo o nada**: no existe una respuesta parcial si falla un proveedor o si su payload no cumple la forma esperada.

### Actuator

Con la configuración actual se verificaron localmente:

| Método | Ruta | Propósito |
| --- | --- | --- |
| `GET` | `/actuator` | Índice de enlaces Actuator expuestos |
| `GET` | `/actuator/health` | Salud general |
| `GET` | `/actuator/health/liveness` | Estado de liveness |
| `GET` | `/actuator/health/readiness` | Estado de readiness |

No hay indicadores personalizados que consulten OP.GG o HenrikDev. Un estado `UP` no confirma que `/api/stats` pueda completar sus integraciones. Además, la infraestructura actual no conecta estos endpoints a un health check de Docker Compose ni a una condición de readiness.

## Integraciones externas

### OP.GG

`OPGGClient` crea un `RestClient` con `SERVICES_OPGG_URL` como URL base. La operación hace `POST` a esa misma URL, sin agregar una ruta, con `Content-Type: application/json` y aceptación de `application/json` o `text/event-stream`.

Body JSON-RPC construido por el código:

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

El servicio toma `result.content[0].text` y lo interpreta con expresiones regulares para extraer nivel, solo rank, LP, victorias, derrotas y campeón más jugado. Valida que:

- El texto de perfil no esté vacío.
- Existan las tres secciones esperadas.
- La división esté entre 1 y 4.

Esta integración depende del formato textual actual del proveedor, no de un modelo JSON tipado.

### HenrikDev

`HenrikDevClient` también usa Spring `RestClient`. Envía el valor de `HENRIKDEV_API_KEY` exactamente como header HTTP `Authorization`; el código no antepone `Bearer` ni otro esquema.

Las rutas relativas a `SERVICES_HENRIKDEV_URL` son:

| Método | Ruta | Uso |
| --- | --- | --- |
| `GET` | `/valorant/v2/account/{gameName}/{tagLine}` | Perfil y nivel de cuenta |
| `GET` | `/valorant/v3/mmr/{region}/{platform}/{gameName}/{tagLine}` | Rango y RR actuales |
| `GET` | `/valorant/v4/matches/{region}/{platform}/{gameName}/{tagLine}?mode={mode}&size={size}` | Historial de partidas |

El flujo invocado por el controlador usa:

- Cuenta: `gameName=Jennly1510`, `tagLine=LAN`.
- MMR: `region=na`, `platform=PC`, `gameName=Jennly1510`, `tagLine=LAN`.
- Partidas: los mismos valores, `mode=competitive` y `size=20`.

Las tres solicitudes se lanzan en paralelo mediante `CompletableFuture` y un `ExecutorService` de virtual threads. El MDC de logging se propaga a esas tareas para que los eventos del proveedor conserven el identificador de correlación de la solicitud. Si una falla, se intenta cancelar las demás y se propaga la causa.

El historial se procesa con un parser JSON por streaming. Para cada partida, el cliente busca nombre y tag sin distinguir mayúsculas/minúsculas, descarta los demás jugadores y exige agente, kills, deaths, headshots, bodyshots y legshots no negativos. Después, `HenrikDevService` agrega las partidas y calcula K/D, porcentaje de headshots y agente principal.

### Timeouts, reintentos y errores

Cada proveedor tiene un cliente HTTP JDK y una política Resilience4j aislados:

| Comportamiento | Valor OP.GG | Valor HenrikDev |
| --- | --- | --- |
| Timeout de conexión | 2 segundos | 2 segundos |
| Timeout de lectura | 8 segundos | 5 segundos |
| Intentos | 2 en total: llamada inicial y máximo un reintento | 2 en total: llamada inicial y máximo un reintento |
| Espera del reintento | Backoff exponencial desde 200 ms, multiplicador 2 y jitter de 50% | Igual |
| Ventana del circuito | Últimas 10 operaciones lógicas, evaluada después de al menos 5 | Igual |
| Umbral de apertura | 50% de fallos | 50% de fallos |
| Estado abierto | 30 segundos y después 2 llamadas de prueba en half-open | Igual |

Solo se reintentan indisponibilidad de red, timeouts, HTTP `408` y respuestas `5xx` del proveedor. Los payloads inválidos, `429` y otros `4xx` no se reintentan. OP.GG usa `POST`, pero su operación JSON-RPC configurada es una consulta de solo lectura y se considera deliberadamente reintentable para los fallos transitorios indicados. El circuit breaker envuelve la secuencia completa de reintentos, por lo que una operación entrante aporta un resultado al circuito, no uno por intento. No hay fallback, respuesta parcial, caché ni rate limiter.

Ambos clientes convierten los fallos a un contrato compartido `ProviderServiceException`. `GlobalExceptionHandler` mapea el tipo de fallo a un estado y código estables para la API:

| Tipo de fallo | Estado de la API | Código de error | Significado |
| --- | --- | --- | --- |
| `UNAVAILABLE` | `503 Service Unavailable` | `PROVIDER_UNAVAILABLE` | Falló el acceso de red por una causa distinta de un timeout reconocido |
| `TIMEOUT` | `504 Gateway Timeout` | `PROVIDER_TIMEOUT` | La solicitud al proveedor agotó el tiempo de espera |
| `CIRCUIT_OPEN` | `503 Service Unavailable` | `PROVIDER_CIRCUIT_OPEN` | Las llamadas se rechazan localmente mientras el circuito del proveedor está abierto |
| `UPSTREAM_ERROR` | `502 Bad Gateway` | `PROVIDER_UPSTREAM_ERROR` | El proveedor devolvió un error HTTP; `upstreamStatus` contiene su estado |
| `INVALID_RESPONSE` | `502 Bad Gateway` | `PROVIDER_INVALID_RESPONSE` | El proveedor devolvió una respuesta ausente, malformada o semánticamente inválida |

El mismo handler también mapea una ruta inexistente a `404 RESOURCE_NOT_FOUND`, otros errores de cliente de Spring MVC a `4xx INVALID_REQUEST` y fallos inesperados a `500 INTERNAL_ERROR`. Los detalles internos de la excepción no se devuelven al cliente.

La respuesta es JSON y contiene `timestamp`, `status`, `error`, `code`, `message`, `provider`, `operation`, `upstreamStatus`, `path` y `correlationId`. Por ejemplo:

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

Cada solicitud acepta un header opcional `X-Correlation-ID`. Los valores seguros de máximo 128 caracteres se reutilizan; en otro caso, el servicio genera un UUID. El valor elegido se devuelve en el mismo header de respuesta, se incluye en las respuestas de error y se agrega al MDC de logging.

## Variables de entorno

| Variable | Obligatoria | Secreta | Propósito |
| --- | --- | --- | --- |
| `SERVICES_OPGG_URL` | Sí | No | URL completa/base usada por el cliente OP.GG; el código no agrega una ruta |
| `SERVICES_HENRIKDEV_URL` | Sí | No | URL base de HenrikDev |
| `HENRIKDEV_API_KEY` | Sí | **Sí** | Valor enviado sin modificación en el header `Authorization` de HenrikDev |
| `PORT` | No | No | Sobrescribe el puerto interno; por defecto es `8082` |
| `LOGGING_STRUCTURED_FORMAT_CONSOLE` | No | No | Formato del log de consola; por defecto `logstash`; usa un valor vacío para el formato de texto estándar en local |
| `LOGGING_STACKTRACE_MAX_LENGTH` | No | No | Longitud máxima del stack trace estructurado; por defecto `4096` caracteres |

Las tres variables suministradas por `stats_environment` en Terraform coinciden exactamente con las requeridas por Spring. Terraform no suministra `PORT`, lo cual es compatible porque la aplicación usa `8082` por defecto.

Los valores de resiliencia pueden sobrescribirse mediante propiedades Spring bajo `services.<provider>.resilience`. Spring Boot también acepta sus equivalentes estándar como variables de entorno.

| Sufijo de propiedad | OP.GG | HenrikDev |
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

Configuración de ejemplo, sin valores reales:

```dotenv
SERVICES_OPGG_URL=https://replace-me.example
SERVICES_HENRIKDEV_URL=https://replace-me.example
HENRIKDEV_API_KEY=<secret>
PORT=8082
LOGGING_STRUCTURED_FORMAT_CONSOLE=logstash
LOGGING_STACKTRACE_MAX_LENGTH=4096
```

El perfil de VS Code incluido puede leer un archivo `.env`, y `.gitignore` lo excluye. Aun así, no se debe guardar ni confirmar una credencial real en el repositorio.

## Ejecución local

Requisitos:

- JDK 21.
- Acceso de red a los proveedores configurados.
- Una credencial HenrikDev válida.
- Docker, solo si se usará la imagen.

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

Comprobación que no consume los proveedores:

```bash
curl http://localhost:8082/actuator/health
```

La consulta de negocio sí realiza llamadas externas reales:

```bash
curl http://localhost:8082/api/stats
```

Si el Maven Wrapper no puede ejecutarse en el entorno local, puede usarse una instalación compatible de Maven:

```bash
mvn spring-boot:run
```

## Pruebas

Comando previsto por el repositorio:

```bash
./mvnw test
```

En Windows:

```powershell
.\mvnw.cmd test
```

Estado verificado de la suite actual:

| Prueba | Estado | Detalle |
| --- | --- | --- |
| `HenrikDevClientTests` | Pasa | Verifica el parsing de partidas y la clasificación de errores HTTP y payloads malformados de HenrikDev |
| `OPGGClientTests` | Pasa | Verifica errores HTTP reintentables y rechazo sin otra llamada al proveedor cuando el circuito está abierto |
| `ProviderResiliencePolicyTests` | Pasa | Verifica reintentos selectivos, ausencia de reintento para `429` y el umbral configurado del circuito |
| `GlobalExceptionHandlerTests` | Pasa | Verifica contratos de proveedor, errores de cliente del framework, errores inesperados y correlación |
| `HttpRequestLoggingTests` | Pasa | Verifica un único evento estructurado terminal para éxito, ruta inexistente, fallo de proveedor y fallo inesperado |
| `HenrikDevServiceTests` | Pasa | Verifica la agregación usando el tamaño de historial de producción |
| `StatsServiceApplicationTests` | Pasa | Verifica que el contexto Spring arranque y enlace los valores de resiliencia de ambos proveedores |

Resultado total observado: 19 pruebas ejecutadas, 0 fallos y 0 errores. Todavía no hay una prueba end-to-end contra entornos reales de los proveedores.

### Empaquetado JVM

El empaquetado normal ejecuta la suite antes de producir el JAR:

```bash
./mvnw clean package
```

Para reproducir el comportamiento del `Dockerfile` y generar el JAR sin ejecutar las pruebas:

```bash
./mvnw clean package -DskipTests
java -jar target/stats_service-0.0.1-SNAPSHOT.jar
```

El proceso Java requiere las mismas variables de entorno descritas anteriormente.

## Construcción y ejecución con Docker

El `Dockerfile` usa una construcción multi-stage:

1. Maven 3.9.16 con Eclipse Temurin 21 descarga dependencias y genera el JAR.
2. Eclipse Temurin 21 JRE ejecuta `/app/app.jar`.
3. La imagen declara `EXPOSE 8082` y arranca con `java -jar app.jar`.

Construcción local:

```bash
docker build -t stats-service:local .
```

Ejecución local explícitamente publicada en el host:

```bash
docker run --rm \
  --name stats-service-local \
  -p 8082:8082 \
  -e SERVICES_OPGG_URL='https://replace-me.example' \
  -e SERVICES_HENRIKDEV_URL='https://replace-me.example' \
  -e HENRIKDEV_API_KEY='<secret>' \
  stats-service:local
```

La publicación `-p 8082:8082` es solo para desarrollo. Producción no publica este puerto.

El build de la imagen ejecuta `./mvnw clean package -DskipTests -B`; por ello, las pruebas no actúan actualmente como puerta de calidad para la imagen.

### Publicación de la imagen

El workflow `.github/workflows/docker-publish.yml` construye para `linux/amd64` y publica en Docker Hub:

```text
<dockerhub_username>/portfolio-microservices-stats_service:<tag>
```

Se ejecuta en pushes a `main`, tags `v*.*.*` y manualmente. Genera tags `latest` para la rama predeterminada, `sha-*` y variantes semánticas para releases.

## Despliegue con Terraform y Docker Compose

### AWS

| Recurso o propiedad | Configuración actual |
| --- | --- |
| Región | `us-east-1` |
| Cómputo | Una EC2 Amazon Linux 2023 |
| Tipo predeterminado | `t3.small` |
| Disco raíz | 20 GiB, `gp3`, cifrado |
| VPC | `10.0.0.0/16` |
| Subred pública | `10.0.1.0/24`, una sola Availability Zone |
| Salida a Internet | Internet Gateway, ruta `0.0.0.0/0` y egreso IPv4 permitido |
| Dirección pública | Elastic IP |
| Dominio | `api-portfolio.zapto.org`, administrado externamente |
| Ingreso público | TCP 80 para HTTP/desafío ACME y TCP 443 para HTTPS, ambos hacia Nginx |
| Administración | AWS Systems Manager Session Manager; no hay puerto SSH 22 abierto |

No hay Load Balancer, Auto Scaling Group, ECS, Kubernetes, NAT Gateway ni múltiples instancias.

### Bootstrap de la EC2

Terraform genera `user_data` mediante `templatefile()`. En el primer arranque se realiza, esencialmente:

1. Instalación y arranque de Docker.
2. Instalación de Docker Compose.
3. Generación de la configuración de Nginx y `/opt/portfolio/compose.yaml`.
4. Descarga de imágenes.
5. `docker compose up -d nginx bff language-service stats-service`.
6. Emisión inicial del certificado Let's Encrypt mediante Certbot.
7. Configuración de la renovación del certificado.

Nginx es el único punto de entrada público. Certbot se ejecuta bajo demanda para emitir o renovar certificados.

### Contrato del contenedor

| Propiedad | Valor actual |
| --- | --- |
| Nombre Compose | `stats-service` |
| Reinicio | `unless-stopped` |
| Puerto interno | `8082` |
| Puerto publicado al host | Ninguno |
| Volúmenes persistentes | Ninguno |
| Health check Compose | Ninguno |
| IP fija | Ninguna |
| Red | Solo `microservices` |
| URL desde el BFF | `http://stats-service:8082` |

El DNS embebido de Docker resuelve `stats-service`; no se debe depender de una IP de contenedor. El sistema de archivos del contenedor debe considerarse efímero.

### Redes Docker

| Red bridge | Miembros relevantes | Función |
| --- | --- | --- |
| `edge` | Nginx, BFF | Entrada y proxy hacia el BFF |
| `microservices` (`172.30.0.0/24`) | BFF, language-service, stats-service | Comunicación privada entre servicios |

El BFF pertenece a ambas redes y es el puente lógico. `stats-service` solo pertenece a `microservices`, puede salir a Internet a través de la EC2 y no recibe tráfico directo desde Internet o Nginx.

### Compatibilidad entre aplicación e infraestructura

| Contrato | Código | Infraestructura | Estado |
| --- | --- | --- | --- |
| Puerto | `${PORT:8082}` y `EXPOSE 8082` | BFF usa `http://stats-service:8082` | Compatible con el valor predeterminado |
| URL OP.GG | `SERVICES_OPGG_URL` | `stats_environment.SERVICES_OPGG_URL` | Compatible |
| URL HenrikDev | `SERVICES_HENRIKDEV_URL` | `stats_environment.SERVICES_HENRIKDEV_URL` | Compatible |
| API key HenrikDev | `HENRIKDEV_API_KEY` | `stats_environment.HENRIKDEV_API_KEY` | Compatible; secreto |
| Versión de imagen | CI publica tags versionados de `stats-service` | Terraform usa `stats_version` para la imagen de `stats-service` | Compatible |
| Health | Actuator expone salud | Compose no define health check | Capacidad disponible, no integrada |

Cambiar `PORT` a un valor distinto de `8082` sin actualizar también `STATS_SERVICE_URL` en el BFF rompería la comunicación.

## Seguridad y secretos

- TLS termina en Nginx; BFF y `stats-service` se comunican por HTTP dentro de Docker.
- Las integraciones deben configurarse con URLs HTTPS. El código usa el esquema recibido en las variables y no obliga a que sea HTTPS.
- `HENRIKDEV_API_KEY` es secreta y no debe aparecer en README, logs, imágenes ni commits.
- Terraform marca `stats_environment` como sensible, pero renderiza sus valores en `user_data` y en el archivo Compose de la EC2. También pueden quedar en el estado de Terraform y artefactos de cloud-init.
- No se usa actualmente AWS Secrets Manager ni SSM Parameter Store para esta credencial.
- La regla persistente de `DOCKER-USER` bloquea a `stats-service` el acceso a EC2 Instance Metadata Service. Solo `language-service`, con IP fija `172.30.0.10`, puede acceder.
- `stats-service` no posee identidad IAM propia, no consume el IAM Role de la EC2 y no depende del bucket S3 de `language-service`.
- No se encontró Spring Security ni autenticación propia del endpoint de negocio. Su protección actual depende del aislamiento de red y del acceso a través del BFF.
- No existen actualmente WAF ni rate limiting proporcionados por la infraestructura.
- Los logs de fallos de proveedores omiten API keys y payloads. Los IDs de correlación suministrados por clientes solo se aceptan cuando cumplen el formato restringido de caracteres seguros y longitud.

**Recomendación:** migrar `HENRIKDEV_API_KEY` a AWS Secrets Manager o SSM Parameter Store y evitar que el secreto quede renderizado en `user_data`, Compose y estado sin una estrategia explícita de cifrado y acceso.

## Logs y diagnóstico

Spring Boot escribe por defecto logs JSON compatibles con Logstash en stdout/stderr; Docker recoge esa salida. Cada solicitud HTTP entrante emite exactamente un evento terminal `http.request_completed`, incluidas respuestas exitosas, redirecciones, errores de cliente, rutas inexistentes, fallos de proveedor y errores inesperados. Sus campos comunes son `http_method`, `path`, `route` cuando hubo coincidencia, `http_status`, `outcome` y `duration_ms`.

En respuestas de error, el mismo evento agrega `error_code` y el contexto de la excepción cuando está disponible. Los fallos de proveedor también agregan `provider`, `operation` y `upstream_status`. Las respuestas menores que `500` se registran en `INFO`; las `5xx`, en `ERROR` con el stack trace. Nunca se incluyen cuerpos, valores del query string, headers, credenciales ni payloads de proveedores.

La resiliencia de proveedores emite únicamente eventos operativos no terminales:

- `provider.retry_scheduled`, con proveedor, operación, código de error, número de reintento y espera seleccionada con jitter.
- `provider.circuit_state_changed`, con proveedor y estados anterior/nuevo del circuito.

Los antiguos eventos terminales `provider.request_failed` y `provider.error_response` se eliminaron para que un fallo no produzca registros finales duplicados. `correlation_id` se proporciona mediante el MDC para el evento terminal y los eventos de resiliencia, incluidas las llamadas al proveedor ejecutadas en los virtual threads de HenrikDev. Los stack traces estructurados se limitan a 4096 caracteres por defecto y pueden ajustarse con `LOGGING_STACKTRACE_MAX_LENGTH`. Configure `LOGGING_STRUCTURED_FORMAT_CONSOLE` con un valor vacío si prefiere salida de consola legible durante el desarrollo local.

Desde una sesión de SSM en la EC2:

```bash
cd /opt/portfolio
docker compose ps stats-service
docker compose logs --tail=200 stats-service
docker compose logs -f stats-service
```

No hay centralización de logs, métricas exportadas, trazas distribuidas, dashboards ni alertas configuradas por Terraform. La dependencia Actuator y los logs del contenedor no equivalen a una plataforma centralizada de observabilidad.

## Limitaciones conocidas

1. **Reemplazo de la EC2:** el recurso usa `user_data_replace_on_change = true`. Cambios en imágenes o variables renderizadas pueden reemplazar la instancia completa durante `terraform apply`; siempre se debe revisar el plan.
2. **Perfil fijo:** el endpoint no acepta otro jugador, región o plataforma.
3. **Acoplamiento a OP.GG:** la extracción depende de expresiones regulares sobre una representación textual del proveedor.
4. **Valores de resiliencia sin calibrar:** los timeouts y valores del circuito son defaults conservadores, no valores derivados de percentiles de latencia, tráfico real o un SLO acordado. Todavía no hay fallback ni respuestas parciales.
5. **Health check no integrado:** Actuator existe, pero Compose no lo usa y su salud no comprueba los proveedores.
6. **Build sin pruebas:** el `Dockerfile` empaqueta con `-DskipTests`.
7. **Secreto materializado:** la API key puede quedar en Terraform state, `user_data`, cloud-init y Compose.
8. **Sin alta disponibilidad:** una sola EC2, una AZ, una instancia del contenedor, sin balanceador, auto scaling ni rolling deployments.
9. **Sin persistencia ni observabilidad centralizada:** no hay volúmenes, base de datos, caché, cola, métricas, trazas, dashboards o alertas.

## Troubleshooting

### La aplicación no inicia

Compruebe que estén definidas las tres variables obligatorias y que las URLs sean válidas:

```text
SERVICES_OPGG_URL
SERVICES_HENRIKDEV_URL
HENRIKDEV_API_KEY
```

No publique sus valores al compartir logs o diagnósticos.

### El BFF no puede conectarse

Verifique:

- Que el contenedor aparezca activo en `docker compose ps`.
- Que el servicio conserve el nombre Compose `stats-service`.
- Que BFF y `stats-service` pertenezcan a `microservices`.
- Que la aplicación escuche en `8082` y `PORT` no lo haya sobrescrito.
- Que el BFF use `STATS_SERVICE_URL=http://stats-service:8082`.

No intente resolverlo publicando `8082` en la EC2: el diseño requiere acceso privado desde el BFF.

### `/actuator/health` devuelve `UP`, pero `/api/stats` falla

Es posible porque no existen health indicators para OP.GG o HenrikDev. Revise los logs, las URLs, la API key y el egreso HTTPS de la EC2.

### `/api/stats` devuelve un error de proveedor

Las causas verificables incluyen:

- Indisponibilidad o timeout del proveedor.
- Respuesta HTTP de error de OP.GG o HenrikDev.
- Cambio en el texto de perfil de OP.GG.
- Payload HenrikDev sin los objetos o campos obligatorios.
- API key HenrikDev inválida.

El servicio no devuelve datos parciales: un fallo en cualquiera de estas etapas hace fallar la operación completa.

Use los campos `code`, `provider`, `operation` y el `upstreamStatus` opcional para clasificar el fallo. Busque en los logs JSON con el `correlationId` de la respuesta o el header `X-Correlation-ID`; no publique credenciales al compartir diagnósticos.

### Terraform planea reemplazar la EC2

Revise los cambios renderizados en `user_data`. Con `user_data_replace_on_change = true`, una modificación de imagen o configuración puede implicar reemplazo completo, no una actualización in-place.

## Recomendaciones pendientes

Estas acciones no están implementadas actualmente:

1. Hacer que las pruebas exitosas sean un requisito del build de imagen en lugar de usar `-DskipTests`.
2. Calibrar los valores de resiliencia con latencia, tasa de errores y SLO de solicitudes en producción.
3. Exportar los logs estructurados y añadir métricas, dashboards, trazas y alertas.
4. Conectar un health check de Compose a Actuator y definir qué significa readiness real.
5. Externalizar el secreto mediante Secrets Manager o SSM Parameter Store.
