# 로깅 규칙

로그·트레이스·메트릭은 OTel Java agent → otel-collector → Grafana Cloud 로 간다 (`docs/CICD-SETUP.md` 모니터링 절).

## 무엇을 어디에 남기나

| 도구 | 답하는 질문 | 남기는 법 |
|---|---|---|
| 메트릭 | 얼마나 많이, 얼마나 빠르게? | 자동 (`/actuator/prometheus`) |
| 트레이스 | 요청 하나가 어디서 느렸고 어디서 실패했나? (SQL, 외부 API 포함) | 자동 (agent) |
| **로그** | **무슨 사건이 있었고, 왜 그렇게 판단했나?** | 직접 |

요청마다 로그를 찍지 않는다(접근 로그는 트레이스가 대신한다). **상태가 바뀌는 사건과 실패의 맥락**만 남긴다.

## 규칙

### 1. 메시지는 영어 고정 문구, 값은 key-value

```java
log.atInfo()
        .addKeyValue("userId", userId)
        .addKeyValue("notified", notified)
        .log("SOS received");

log.atWarn()
        .addKeyValue("voiceId", voiceId)
        .addKeyValue("durationMs", elapsed)
        .setCause(e)
        .log("Gemini analysis failed");
```

- 메시지에 변수를 넣지 않는다. 같은 사건은 항상 같은 문구 → `|= "SOS received"` 로 찾는다.
- 문구는 `<대상> <과거형 동사>`: `Push batch sent`, `Analysis timed out`, `JWT rejected`.
- 값은 `addKeyValue` 로만. Loki 에서 파싱 없이 `| userId="42"` 로 걸러진다. 콘솔(`docker logs`)에도 줄 끝에 `userId="42"` 로 찍힌다.
- 예외는 `setCause(e)`. `e.getMessage()` 만 찍지 않는다(스택트레이스가 사라진다).

### 2. 키 이름

camelCase. 아래에 있는 키를 먼저 쓰고, 없으면 같은 규칙으로 추가한 뒤 이 표에 적는다.

| 키 | 뜻 |
|---|---|
| `userId`, `voiceId`, `requestId`, `messageId`, `organizationId`, `recipientId` | 대상 ID |
| `reason` | 판단 이유·실패 종류 (enum 이름, 예외 클래스명) |
| `status` | 외부 응답 코드·처리 상태 |
| `durationMs` | 걸린 시간 |
| `count`, `successCount`, `failureCount` | 건수 |

### 3. 레벨

| 레벨 | 기준 | 예 |
|---|---|---|
| ERROR | 우리 쪽이 실패했고 사람이 봐야 한다. 데이터·흐름이 깨졌다 | 분석 결과 반영 실패, SOS 미전달 |
| WARN | 비정상이지만 처리했다 (fallback·재시도·외부 API 실패·위조 요청) | Gemini 실패 → fallback, JWT 위조 |
| INFO | 비즈니스 사건 (상태 변화, 스케줄러 실행 요약) | SOS 접수, 분석 완료, 푸시 배치 결과 |
| DEBUG | 진단용. prod 에선 안 찍힌다 | JWT 만료 |

- 클라이언트 실수(4xx 검증 실패 등)는 남기지 않는다. 메트릭(`http_server_requests`)에 이미 있다.
- 한 실패는 한 번만: 로그를 남기거나, 다시 던지거나. 둘 다 하지 않는다.
- 루프·폴러에서 반복되는 실패는 솎는다 (`EmotionAnalysisResponsePoller.logReceiveFailure`: 첫 실패 + 5분 간격만 ERROR).

### 4. 남기면 안 되는 것

로그는 외부(Grafana Cloud, 도쿄 리전)로 나간다.

- 이름, 전화번호, 로그인 아이디(`username`), 주소, 생년월일
- 음성 전사, 일기, 채팅 원문, 프롬프트·AI 응답 본문 → **길이(`textLength`)만**
- 토큰, 비밀번호, API 키, presigned URL
- IP (필요하면 트레이스의 `client.address` 를 본다)

**ID 와 개수, 길이만 남긴다.**

### 5. 비용

Free 한도: 로그 50GB/월 (alpha+prod 공유). 지금 규칙대로면 하루 수백 줄 수준이라 걱정할 일은 없지만:

- Loki 라벨은 `service_name`, `deployment_environment`, `service_instance_id` 로 고정한다. 값(`userId` 등)은 라벨이 아니라 key-value(구조화 메타데이터)로 넣는다 — 라벨로 넣으면 스트림이 폭증한다.
- collector 가 INFO 미만(`OTEL_LOG_MIN_SEVERITY`)과 무거운 리소스 속성(`process.*`, `os.*`, `telemetry.*`)을 버린다.

## 남길 사건 목록

새 기능을 만들면 여기에 사건을 추가하고 그대로 찍는다.

| 영역 | 사건 (레벨) | 키 |
|---|---|---|
| 응급·돌봄 | `SOS received` (INFO), `SOS not delivered` (ERROR), `Care urgent raised` (INFO) | `userId`, `recipientId`, `notified` |
| 음성 분석 | `Voice uploaded` (INFO), `Analysis requested` (INFO), `Analysis completed` (INFO), `Analysis failed` / `Analysis timed out` (WARN) | `voiceId`, `requestId`, `durationMs`, `reason` |
| 외부 API | `<Gemini\|OpenAI\|TTS\|FCM> call failed` (WARN) | `status`, `durationMs`, `reason` |
| 푸시 | `Push batch sent` (INFO) | `successCount`, `failureCount`, `count`(무효 토큰) |
| 인증 | `Sign-in failed` (INFO), `JWT rejected` (WARN, 위조·형식 오류만) | `reason` |
| 스케줄러 | `<이름> run completed` (INFO) | `count`, `durationMs` |

## 문제 조사하기 (프론트·서버 공통)

모든 응답에 **`X-Trace-Id`** 헤더가 붙는다 (`TraceIdResponseFilter`). 실패한 요청의 이 값만 있으면 그 요청의 전부를 찾을 수 있다.

1. 실패한 응답의 `X-Trace-Id` 값을 복사한다. (앱: 응답 헤더 로그, 웹: 개발자도구 Network 탭)
2. Grafana → Explore 에서:

| 보고 싶은 것 | 데이터 소스 | 쿼리 |
|---|---|---|
| 요청 흐름 (어디서 느렸나, 어떤 SQL, 외부 API 응답) | `grafanacloud-*-traces` | TraceQL: `{trace:id="<X-Trace-Id>"}` |
| 그 요청에서 남긴 로그 | `grafanacloud-*-logs` | `{service_name="safori-server"} \| trace_id="<X-Trace-Id>"` |
| 환경 전체 에러 로그 | `grafanacloud-*-logs` | `{service_name="safori-server", deployment_environment="prod"} \| severity_text="ERROR"` |
| 특정 사건 | `grafanacloud-*-logs` | `{service_name="safori-server"} \|= "SOS not delivered"` |
| 특정 사용자 | `grafanacloud-*-logs` | `{service_name="safori-server"} \| userId="42"` |

- prod 트레이스는 요청의 50% 만 남는다(`OTEL_TRACES_SAMPLER_ARG`). 트레이스가 없으면 로그 쿼리로 본다.
- 보존 기간 14일.
- 웹 클라이언트가 다른 도메인에서 호출하게 되면 CORS 노출 헤더에 `X-Trace-Id` 를 추가해야 브라우저 JS 에서 읽힌다.

`X-Trace-Id` 는 무작위 ID 라 노출돼도 정보가 없고, Grafana 로그인 없이는 아무것도 볼 수 없다. 반대로 밖에서 들어온 `traceparent`/`baggage` 헤더는 믿지 않는다 (`OTEL_PROPAGATORS=none`).
