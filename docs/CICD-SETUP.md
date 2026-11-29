# CI/CD 설정 가이드

2-환경 배포 파이프라인. 브랜치별로 분리된 서버/DB에 배포한다.

| 브랜치 | GitHub Environment | Spring 프로파일 | 서버 | DB |
|---|---|---|---|---|
| `main` | `prod` | `prod` | prod EC2 | 공용 RDS 의 `safori_prod` 스키마 |
| `develop` | `alpha` | `alpha` | alpha EC2 | 공용 RDS 의 `safori_alpha` 스키마 |

## 워크플로

- `.github/workflows/deploy.yml` — `main`/`develop` push 시 ECR 이미지 push → SSM 배포 (테스트는 PR 에서 test.yml 이 이미 돌렸으므로 생략)
- `.github/workflows/test.yml` — 그 외 브랜치 push + PR 시 테스트만

배포 잡은 `github.ref_name` 으로 `prod`/`alpha` Environment 를 선택하고, 컨테이너에 `SPRING_PROFILES_ACTIVE` 를 주입한다.

실제 서버 작업은 `.github/scripts/remote-deploy.sh` 에 있다. 워크플로가 이 스크립트를 SSM 으로 대상 EC2(`tag:Name`)에 보내 실행한다.
인스턴스 안에서는 blue/green 으로 무중단 교체한다.
인스턴스가 여러 대면 한 대씩 순차 배포하고(`--max-concurrency 1`), 한 대라도 실패하면 멈춘다.
대상 인스턴스가 0대(예: alpha 정지 중)면 배포 실패로 끝난다.
이미지 태그는 `<env>-<sha>` 이고 ECR 에는 환경별 최근 5개만 남는다.
배포에 성공하면 이미지와 배포 스크립트를 SSM(`/safori/<env>/deploy/*`)에 기록한다. prod ASG 가 인스턴스를 교체하면 이 값으로 다시 띄운다(`infra/README.md` 의 "prod 자동 복구").

### 서버 구성

```
사용자 → Cloudflare ═ Tunnel ═ cloudflared-<color> ─(safori-<color> 네트워크)→ safori-app:8080 = safori-server-<color>
                                                    safori-server-<color> → otel-collector:4318 (DOCKER_NETWORK)
```

- 색깔(blue/green)마다 앱 + 전용 `cloudflared` 한 쌍. 새 색깔이 헬스체크(컨테이너 IP:9082)를 통과하면
  Tunnel 에 합류시키고, 이전 색깔을 graceful 종료한다. 현재 색깔은 `${APP_DIR}/active-color`.
- 앞단 리버스 프록시(nginx)는 없다. 앱 포트는 호스트에 열지 않고, EC2 보안 그룹에 인바운드 규칙이 없다.
- 경로 제한(`/v1/api/**` 만 통과, prod 에서 `/v1/api/dev/**` 차단 등)은 Cloudflare Tunnel 의 Public Hostname 경로 규칙으로 관리한다.
  서비스 URL 은 `http://safori-app:8080`. 인프라 구성은 `infra/README.md`.

## 환경 변수 관리 (Safori-Back-Env)

```
Safori-Back-Env/
├── alpha/.env
└── prod/.env
```

- 레포의 `.env.example` 은 **로컬 개발용 템플릿**일 뿐, 실제 alpha/prod 값은 `Safori-Back-Env` 가 소스 오브 트루스.
- 타겟 EC2 의 `${APP_DIR}/.env` 는 `Safori-Back-Env` 의 해당 환경 디렉토리에서 동기화한다. (배포 시 시크릿이 워크플로 로그에 노출되지 않도록, 타겟 서버가 `Safori-Back-Env` 를 직접 pull 해 사용하는 방식 권장.)

## GitHub Environments 설정

Settings → Environments 에서 **`prod`**, **`alpha`** 두 개 생성 후 각각 아래 값 입력.

### Variables (환경별로 다른 값)

| 키 | 설명 | 예시(alpha) |
|---|---|---|
| `AWS_REGION` | AWS 리전 | `ap-northeast-2` |
| `ECR_REPOSITORY` | ECR 리포지토리 이름 | `safori-server` |
| `SSM_TARGET_KEY` | SSM 타겟 필터 키 | `tag:Name` |
| `SSM_TARGET_VALUE` | SSM 타겟 필터 값 (대상 EC2) | `safori-alpha` |
| `APP_DIR` | 타겟 서버의 앱 디렉토리 (`.env` 위치) | `/opt/safori` |
| `CONTAINER_NAME` | 컨테이너 이름 접두어 (`<이름>-blue` / `<이름>-green`) | `safori-server` |
| `DOCKER_NETWORK` | 앱·otel-collector 공용 docker 네트워크 이름 | `safori-net` |

### Secrets

| 키 | 설명 |
|---|---|
| `AWS_ROLE_TO_ASSUME` | GitHub OIDC 로 assume 할 IAM Role ARN (ECR push + SSM 권한) |

## 타겟 EC2 사전 준비 (prod / alpha 각각)

`infra/` 테라폼 + EC2 user-data 가 처리한다. 수동으로 준비할 것은 SSM Parameter Store 두 값뿐이다.

| 파라미터 | 용도 |
|---|---|
| `/safori/<env>/env-repo-deploy-key` | `Safori-Back-Env` clone 용 deploy key(비공개 키) |
| `/safori/<env>/cloudflared-token` | Cloudflare Tunnel 토큰 |

## IAM Role (OIDC) 권한

- ECR: `GetAuthorizationToken`, push/pull
- SSM: `SendCommand`, `ListCommands`, `ListCommandInvocations`, `GetCommandInvocation`, `PutParameter`(`/safori/<env>/deploy/*`)
- 신뢰 정책: `token.actions.githubusercontent.com`, 레포 + 환경(`prod`/`alpha`) 조건

## 모니터링 (OpenTelemetry → Grafana Cloud)

| 신호 | 경로 |
|---|---|
| 트레이스·로그 | 앱(OTel Java agent, `-javaagent`) → OTLP push → `otel-collector` → Grafana Tempo / Loki |
| 메트릭 | collector 가 `<CONTAINER_NAME>-blue/green:9082/actuator/prometheus` 를 60초마다 scrape → Grafana Mimir |

- agent 가 Spring MVC, JDBC, RestClient, AWS SDK(SQS·S3), OkHttp(Gemini), `@Scheduled` 를 코드 수정 없이 계측한다.
- 쉬는 색깔은 항상 `up=0` 이다. 앱 다운 알림은 `max(up{job="safori"}) == 0`.
- alpha/prod 는 Grafana stack(테넌트) 1개를 같이 쓴다. 구분은 메트릭 `env`, 트레이스·로그 `deployment.environment`.
- Free 한도(메트릭 10k active series, 로그·트레이스 각 50GB/월, 보존 14일)도 같이 쓴다. 넘으면 과금 없이 초과분이 버려진다.
- 메트릭 예산: 인스턴스당 기동 직후 약 105, 트래픽 후 약 850 series → 최악 약 3.5k. URI·사용자 ID 같은 태그를 새로 붙일 땐 시리즈 수를 먼저 본다.

### Safori-Back-Env 에 추가할 것

1. 이 레포 `docker/otel-collector-config.yaml` 을 env-repo **루트**에 복사 (alpha/prod 공용).
2. `alpha.env` / `prod.env` 를 **같이** 맞춘다. 키가 빠지면 배포 스크립트의 collector 검증에서 배포가 멈춘다(기존 컨테이너는 그대로).

| 키 | 값 |
|---|---|
| `OTEL_SDK_DISABLED` | `false` |
| `OTEL_SERVICE_NAME` | `safori-server` |
| `OTEL_RESOURCE_ATTRIBUTES` | `deployment.environment=alpha` / `prod` |
| `OTEL_PROPAGATORS` | `none` (밖에서 온 traceparent/baggage 를 믿지 않음. `sentry` 가 남아 있으면 안 됨) |
| `OTEL_TRACES_EXPORTER` / `OTEL_LOGS_EXPORTER` | `otlp` |
| `OTEL_METRICS_EXPORTER` | `none` |
| `OTEL_EXPORTER_OTLP_ENDPOINT` | `http://otel-collector:4318` |
| `OTEL_EXPORTER_OTLP_PROTOCOL` | `http/protobuf` |
| `OTEL_TRACES_SAMPLER` / `OTEL_TRACES_SAMPLER_ARG` | `parentbased_traceidratio` / `1.0` |
| `GRAFANA_OTLP_ENDPOINT` | `https://otlp-gateway-prod-<region>.grafana.net/otlp` |
| `GRAFANA_OTLP_AUTH` | `Basic <base64(instanceId:token)>` |
| `OTEL_LOG_MIN_SEVERITY` | alpha `13`(WARN) / prod `9`(INFO) |

삭제: `SENTRY_*`, `OTEL_EXPORTER_OTLP_TRACES_ENDPOINT`, `OTEL_EXPORTER_OTLP_TRACES_PROTOCOL`.

### 타겟 EC2 참고

- collector 는 docker hub `otel/opentelemetry-collector-contrib:0.155.0` 를 pull(공개 이미지, ECR 불필요).
- 영속 큐 디렉토리 `${APP_DIR}/otelcol-storage` 를 컨테이너 uid 10001 소유로 생성(스크립트가 처리).
- collector 는 4318(HTTP)/4317(gRPC) 를 docker network 내부에서만 노출, 호스트 포트 매핑 없음.

## 푸시 알림 (Firebase FCM)

FCM 서비스 계정 키를 base64 인코딩해 환경변수로 주입한다. 파일 마운트 없이 `--env-file` 로만 전달되며, 키가 비면 푸시가 비활성화될 뿐 서버는 정상 기동한다.

### Safori-Back-Env 에 추가할 것 (환경별)

각 `${SPRING_PROFILE}.env` 에 아래 키 추가 (`.env.example` 의 "Firebase" 섹션 참고):

| 키 | 설명 | 예시 |
|---|---|---|
| `FIREBASE_CREDENTIALS_BASE64` | 서비스 계정 키 JSON 을 base64 인코딩한 값 | `ewogICJ0eXBlIjogInNlcnZpY2VfYWNjb3VudCIsCiAg...` |

### 키 발급/생성 절차

1. Firebase 콘솔 → 프로젝트 설정 → 서비스 계정 → **새 비공개 키 생성** → `serviceAccountKey.json` 다운로드
2. base64 인코딩 (개행 제거):
   ```bash
   base64 -i serviceAccountKey.json | tr -d '\n'
   ```
3. 출력값을 env-repo 해당 환경 `.env` 의 `FIREBASE_CREDENTIALS_BASE64=` 에 붙여넣기
4. `serviceAccountKey.json` 원본은 저장소/이미지에 커밋 금지 — env-repo(비공개)의 `.env` 값으로만 관리

> alpha/prod 를 다른 Firebase 프로젝트로 분리하려면 프로젝트별 서비스 계정 키를 각 `.env` 에 넣는다. 추가 배포 스크립트 변경은 없다(기존 `--env-file` 로 앱 컨테이너에 그대로 주입).

## 현재 미포함 (추후 도입 예정)

- **datasource 설정**: JPA 미도입 상태라 `application-{alpha,prod}.yml` 에 DB 접속 설정 없음. JPA 도입 시 환경별 RDS 엔드포인트 연결 추가.
- **API 문서 배포(OpenAPI/Redocly)**: springdoc 미도입.
- **redis 등 부가 인프라**: 도입 시 docker network 연결 추가.
