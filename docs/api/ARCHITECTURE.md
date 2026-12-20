# API 구조 안내

Kotlin과 Spring을 처음 보는 상태에서 이 저장소의 API를 읽고 고칠 수 있도록 정리한
문서다. 일반적인 Spring 설명이 아니라 이 프로젝트에 실제로 있는 파일만 다룬다.

제품 방향은 `docs/PLAN.md`, 결정 배경은 `docs/DECISIONS.md`, 데이터 관계와 금액 의미는
`docs/api/DATA_MODEL.md`, 보안 기준은 `docs/SECURITY.md`, 작업 규칙은 `AGENTS.md`를 본다.

## 1. 전체 그림

```
브라우저
   │
   ▼
Caddy (운영에만 존재)            deploy/Caddyfile
   ├── /api/*  ──▶ Spring API   apps/api
   └── 그 외    ──▶ Next.js 웹   apps/web
                        │
Spring API ──▶ PostgreSQL
```

운영에서는 Caddy가 한 도메인을 웹과 API로 나눈다. Caddy는 `/api` 접두사를 떼지 않고
그대로 넘기고, API 컨테이너가 `SERVER_SERVLET_CONTEXT_PATH=/api`로 떠 있어서
`/api/transactions` 요청이 코드의 `/transactions` 매핑에 도달한다.

로컬 개발에서는 Caddy가 없다. 웹은 `localhost:3100`, API는 `localhost:8080`으로 따로
뜨고 context path도 없다. 서로 다른 출처이므로 이때만 CORS 설정이 실제로 동작한다.
운영에서 CORS 문제가 안 보이는데 로컬에서만 막힌다면 이 차이 때문이다.

## 2. 요청 하나가 지나가는 길

거래를 등록하는 `POST /transactions`를 따라가면 전체 구조가 한 번에 보인다.

| 순서 | 파일 | 하는 일 |
| --- | --- | --- |
| 1 | `config/SecurityConfig.kt` | 로그인 여부 확인. 안 했으면 여기서 401로 끝난다 |
| 2 | `auth/AllowedGoogleAccountFilter.kt` | 허용된 Google 계정인지 매 요청 다시 확인 |
| 3 | `auth/CurrentUserArgumentResolver.kt` | 로그인 정보를 `CurrentUser`(내부 사용자 + household)로 변환 |
| 4 | `transaction/TransactionController.kt` | JSON을 객체로 받고 입력값 검증 |
| 5 | `transaction/TransactionService.kt` | 실제 규칙 판단 (결제자가 우리 household인가 등) |
| 6 | `transaction/TransactionRepository.kt` | SQL 실행 |
| 7 | PostgreSQL | 저장 |

중간에 문제가 생기면 `error/ApiExceptionHandler.kt`가 받아서 오류 JSON을 만든다.

로그인 후 개인정보 동의는 다음 경로를 지난다.

| 순서 | 파일 | 하는 일 |
| --- | --- | --- |
| 1 | `auth/AuthController.kt` | `/auth/me`에서 현재 사용자, 방침 버전별 동의 상태와 서버 설정의 모델명(`aiModel`)을 반환한다 |
| 2 | `privacy/PrivacyConsentController.kt` | 필수 개인정보 처리 동의와 선택 AI 국외 이전 동의를 분리해 받는다 |
| 3 | `privacy/PrivacyConsentService.kt` | 현재 버전 동의 여부를 판단하고 AI 기능 실행 전 선택 동의를 검사한다 |
| 4 | `privacy/PrivacyConsentRepository.kt` | 사용자별 동의·철회 이벤트를 시각순으로 저장하고 최신 상태를 조회한다 |
| 5 | `V18__create_privacy_consent_events.sql` | 버전별 동의 이력을 사용자 소유 데이터로 보존한다 |

웹은 필수 동의 전 앱 내용을 렌더링하지 않는다. AI 거래 초안, 자유 형식 가계 분석과
카드 캡처 분석 Service는 OpenAI 호출 전에 선택 동의를 다시 검사한다. 가계 분석은
동의하지 않은 household 구성원의 거래도 외부 전송 목록에서 제외한다.

읽는 순서를 하나만 고르라면 **Controller → Service → Repository**다. 이 세 개만
따라가면 대부분의 기능을 이해할 수 있다.

수동 입력의 가맹점 분류 추천은 다음 경로를 추가로 지난다.

| 순서 | 파일 | 하는 일 |
| --- | --- | --- |
| 1 | `transaction/MerchantClassificationRuleController.kt` | 가맹점 문자열을 추천 조회 요청으로 받는다 |
| 2 | `transaction/MerchantClassificationRuleService.kt` | 가맹점을 정규화하고 현재 household 규칙만 찾는다 |
| 3 | `transaction/MerchantClassificationRuleRepository.kt` | 규칙과 태그를 조회하거나 거래 저장과 함께 갱신한다 |

거래 생성 요청에 추천 규칙 ID가 있으면 `TransactionService`가 household, 정규화
가맹점, 카테고리와 태그가 현재 규칙과 모두 같은지 다시 검사한다. 일치할 때만 분류
출처를 `MERCHANT_RULE`로 기록하므로 다른 household 규칙 ID를 보내도 적용되지 않는다.

AI 자연어 거래 입력은 다음 경로를 지난다.

| 순서 | 파일 | 하는 일 |
| --- | --- | --- |
| 1 | `ai/AiTransactionDraftController.kt` | 최대 세 개의 사용자 메시지 형식과 길이를 검증한다 |
| 2 | `privacy/PrivacyConsentService.kt` | 현재 OpenAI 국외 이전 동의가 없으면 요청을 403으로 거부한다 |
| 3 | `ai/AiSensitiveInputGuard.kt` | 외부 전송 금지 데이터가 있으면 요청을 400으로 거부한다 |
| 4 | `ai/AiTransactionDraftService.kt` | 메시지를 한 거래 문맥으로 합치고 현재 시각과 내부 사용자 ID를 생성 문맥에 넣는다 |
| 5 | `ai/OpenAiTransactionDraftGenerator.kt` | 프롬프트와 응답 스키마를 만들고 Responses API를 호출한다 |
| 6 | `ai/AiTransactionDraftService.kt` | 모델 출력을 서버 규칙으로 검증하고 household 구성원 결제자로 변환한다 |

기간별 지출 통계와 반복 지출 설명은 다음 경로를 지난다.

| 순서 | 파일 | 하는 일 |
| --- | --- | --- |
| 1 | `statistics/SpendingStatisticsController.kt` | 기간, 기준 날짜, 결제자와 선택적 월간 요약·일별 집계·일간 거래 상세 필터를 받는다 |
| 2 | `statistics/SpendingStatisticsService.kt` | 서울 시간 범위와 이전 비교 기간을 정하고 요청한 월간·일간 부가 데이터를 조합한다 |
| 3 | `statistics/SpendingStatisticsRepository.kt` | household와 결제자 범위 안에서 합계, 카테고리, 태그와 서울 날짜별 금액·건수를 집계하고 월간 근거 거래 또는 일간 전체 거래를 조회한다 |
| 4 | `statistics/SpendingStatisticsService.kt` | 월간 통계에서 가장 큰 카테고리, 총지출 비중과 금액순 상위 근거 거래 세 건을 조합한다 |
| 5 | `statistics/RecurringSpendingChangeExplainer.kt` | 확정 태그의 신규·증가·감소·종료를 결정적인 문장으로 만든다 |

반복 지출 설명은 외부 AI를 호출하지 않는다. 사용자가 확정한 `구독`, `공과금`,
`정기결제` 태그만 비교하고, 반복성이 보장되지 않는 `생활` 카테고리나 가맹점 패턴은
자동으로 반복 지출이라 판단하지 않는다. 태그는 서로 겹칠 수 있으므로 설명별 금액을
더해 반복 지출 총액으로 사용하지 않는다.

월간 지출 요약도 외부 AI를 호출하지 않는다. 통계 화면이 `includeMonthlySummary=true`로
명시한 요청에서만 선택한 household, 결제자와 서울 시간 범위의 집계 중 금액이 가장 큰
카테고리를 고르고, 같은 조건과 카테고리에 속한 거래를 금액순으로 최대 세 건만 조회해
설명의 근거로 반환한다. 홈처럼 근거를 사용하지 않는 요청, 일간·주간과 거래가 없는 월에는
월간 요약을 반환하지 않는다.

소비 캘린더의 일별 집계는 통계 화면이 `includeDailyBreakdown=true`로 요청한 월간 통계에서만
반환한다. 저장된 timezone을 서울 날짜로 명시적으로 변환해 금액과 거래 건수를 묶으며,
지출이 없는 날짜는 웹이 월 시작일과 종료일로 채운다. 날짜를 선택하면 웹의
`/stats/daily/{date}` 상세 라우트가 같은 결제자 조건으로 기존 일간 통계를 조회한다. 이때
`includeDailyTransactions=true`인 일간 응답에만 해당 날짜의 가맹점, 내역, 금액, 시간,
결제자, 결제수단, 카테고리와 태그를 시간순으로 모두 반환한다. 웹의 기존 거래 수정 폼을
바로 열 수 있도록 결제자 ID, 분류·결제 원본 값, 잔액 계정과 생성·수정 시각도 함께 반환한다.
조회 SQL에도 household, 결제자와 서울 날짜 경계를 함께 적용하며 월간·주간 응답에는 거래
상세를 포함하지 않는다.

자유 형식 가계 분석은 다음 경로를 지난다.

| 순서 | 파일 | 하는 일 |
| --- | --- | --- |
| 1 | `statistics/SpendingAnalysisController.kt` | 최대 200자의 질문 형식을 검증한다 |
| 2 | `statistics/SpendingAnalysisService.kt` | 요청자의 국외 이전 동의, 질문의 민감정보, 분석 가능한 거래와 일일 한도를 확인하고 요청별 도구를 만든다 |
| 3 | `ai/SpendingAnalysisAiConfig.kt` | Spring AI 2.1의 Responses 모델과 최대 4회 도구 실행을 구성한다 |
| 4 | `ai/OpenAiSpendingAnalysisGenerator.kt` | 질문과 서울 시각을 보내고 Spring AI가 조회 도구 호출·결과 전달을 이어간다 |
| 5 | `statistics/SpendingAnalysisTools.kt` | 날짜·카테고리를 검증하고 인증된 사용자와 household를 고정해 조회한다 |
| 6 | `statistics/SpendingAnalysisRepository.kt` | 결제자의 최신 국외 이전 동의 조건을 거래 존재 여부, 카테고리별 합계와 금액순 근거 조회에 공통 적용한다 |
| 7 | `statistics/SpendingAnalysisService.kt` | 모델의 근거 참조를 이번 요청에서 실제 전달한 거래와 대조한다 |

도구는 서울 날짜 기준 시작·종료일 포함 최대 366일, 카테고리와 나·배우자 필터만 받는다.
가구나 사용자 ID는 모델이 지정할 수 없다. 전체 합계·건수는 서버 SQL로 계산하고,
근거 거래는 호출당 최대 5건, 요청 전체로는 설정 한도(최대 200건)까지만 전달한다.
민감한 가맹점은 근거에서 제거하지만 가맹점 정보가 없는 숫자 집계에는 포함한다.
`dataLimited`는 합계 누락이 아니라 근거 목록의 생략 여부를 뜻한다.

도구 결과에는 임시 참조, 가맹점, 금액, 서울 날짜, ME/PARTNER, 결제수단, 카테고리와
태그만 포함한다. 내역, 사용자 이름과 내부 거래 ID는 외부에 보내지 않는다. 알 수 없는
근거가 하나라도 있거나 유효한 근거가 없는 성공 답변은 거부한다. 질문과 응답은 저장하지
않고 `store: false`, HMAC `safety_identifier`를 유지한다. 기본 한도는 household별 하루
20개 질문, 질문당 최대 4회 조회, 모델 호출당 출력 500토큰이며 외부 호출 재시도는 없다.
현재 방침에 동의한 결제자의 거래가 전혀 없으면 모델 호출·횟수 차감 없이 `NO_DATA`를 반환한다.
분석 가능한 거래는 있지만 질문 조건에 맞는 거래가 없으면 모델이 도구로 확인하므로 질문 1회를 사용한다.
API 요청·응답 형식은 기존과 같다.

Spring Boot 4.2와 Spring AI 2.1을 사용한다. 자동 설정 starter 대신 분석 전용 모델·채팅
모듈과 명시적 설정을 사용하며 자연어 거래 초안은 기존 RestClient 경로를 유지한다.

카드 앱 이용내역 캡처는 다음 경로를 지난다.

| 순서 | 파일 | 하는 일 |
| --- | --- | --- |
| 1 | capture/CaptureController.kt | 인증, 카드사·연도와 multipart 파일 한도를 검증한다 |
| 2 | `capture/CaptureService.kt` | 국외 이전 동의와 동시 처리 제한을 확인하고 안전검사를 요청한다 |
| 3 | `capture/CaptureImageSafetyGate.kt` | 형식과 크기를 검사하고 OCR 좌표로 승인번호 등을 가린 PNG를 돌려준다 |
| 4 | capture/OpenAiCaptureGenerator.kt | store false, HMAC safety identifier와 strict JSON Schema로 Responses API를 호출한다 |
| 5 | capture/CaptureBatchService.kt | 후보의 결제자 소유권·중복·분류 추천을 확인하고 기존 TransactionService로 한 묶음 저장한다 |
| 6 | V17__create_capture_batches.sql | 묶음 저장의 UUID·내용 fingerprint·저장 건수와 캡처 일일 사용량을 보존한다 |

로컬 OCR은 민감정보 차단과 마스킹에 사용한다. `CaptureService`는 안전검사 성공 후에만
가구별 일일 사용량을 차감하고, 새로 인코딩한 PNG만 generator에 전달한다. 금지 정보가
감지되거나 OCR이 실패하면 외부 요청을 보내지 않는다. 사용자가 선택한 후보만 저장하며 저장 직전에 기존 거래와
같은 묶음 내부의 중복을 다시 확인한다.

AI 요청에서 `AiSensitiveInputGuard`는 금지 데이터를 외부 전송 직전에 검사하고,
`OpenAiSafetyIdentifier`는 내부 사용자 ID를 HMAC 가명 식별자로 바꾼다. 허용 전송
필드, 저장 금지 데이터와 검증 기준은 `docs/SECURITY.md`를 따른다.

AI 거래 초안은 카드·현금·QR 결제 경로와 온누리상품권·임산부 바우처 잔액 유형을
서로 다른 필드로 반환한다. 외부 AI에는 household의 실제 잔액 계정 ID를 전달하지 않는다.
웹은 AI가 반환한 잔액 유형과 결제자를 현재 household에서 조회한 사용자별 계정 ID와
연결하고, 사용자가 초안을 확인한 뒤 기존 `POST /transactions` 요청으로 저장한다.

사용자가 새 가맹점 규칙을 저장하면 `MerchantClassificationRuleService`가 같은
transaction 안에서 현재 household의 재확정 대상 `MIGRATION` 거래와 이전 규칙으로
자동 보완된 미확정 거래를 조회한다. 정규화 가맹점이 정확히 같고 후보 조회 이후
`updated_at`이 바뀌지 않은 거래만 `MERCHANT_RULE/HIGH`로 보완한 뒤 규칙 태그로
교체한다. 표준 카테고리로 정상 변환된 과거 사용자 입력, 사용자가 확정한 거래,
다른 자동 분류가 적용된 거래와 동시에 수정된 거래는 변경하지 않는다.

## 3. 각 계층이 맡는 일

### Controller — HTTP 담당

`transaction/TransactionController.kt`

바깥세상(HTTP, JSON)과 안쪽(Kotlin 객체) 사이를 번역한다. 비즈니스 판단은 하지
않는다. 하는 일은 세 가지다.

- 어떤 주소가 어떤 함수인지 연결 (`@PostMapping("/transactions")`)
- 요청 JSON을 객체로 받기 (`@RequestBody`)
- 값이 말이 되는지 검사 (`@Valid`와 `@field:NotNull` 같은 표시)

응답으로 내보내는 모양은 `TransactionResponse` 같은 별도 클래스로 정의한다. 데이터베이스
모델(`Transaction`)을 그대로 내보내지 않는다. 그래야 내부 구조를 바꿔도 API 약속이
안 깨진다.

거래 목록은 배열을 바로 반환하지 않고 `TransactionPageResponse`의 `items`와
`nextCursor`를 반환한다. 첫 요청은 최근 20건을 조회하고, 다음 요청은 `nextCursor`를
그대로 전달해 이전 기록을 이어서 조회한다. 커서는 정렬 기준인 발생 시각과 ID를
Base64 URL 형식의 불투명한 문자열로 표현하지만, 무결성을 보장하는 서명 값은 아니다.
`payer`는 결제자를, `q`는 가맹점명과 내역을, `from`과 `to`는 서울 날짜 기준 포함 범위를
필터링한다. 다음 페이지에서도 같은 필터를 보내며 필터가 달라지면 커서를 처음부터 다시
시작한다.

### Service — 규칙 담당

`transaction/TransactionService.kt`

"이 거래를 저장해도 되는가"를 판단한다. 예를 들어 결제자가 우리 household 구성원인지,
카드 결제인데 카드사가 비어 있지는 않은지 확인한다. 별도 잔액을 사용하는 거래는
`StoredValueAccountService`와 함께 계정을 잠그고 잔액 부족 여부를 확인한 뒤 사용 변동을
저장한다. 카드와 QR은 결제 경로이며 온누리상품권과 임산부 바우처는 잔액 계정이다.
할부 개월은 잔액 계정을 사용하지 않는 카드 거래에 입력할 수 있다. 거래 응답과 일별
통계 상세 응답에 할부 개월을 제공해 각 화면의 거래 수정에서 기존 값을 유지할 수 있다.

`@Transactional`이 붙은 함수는 **중간에 실패하면 그때까지 한 일이 전부 취소된다.**
거래를 저장하고 태그를 저장하는 두 단계 중 뒤가 실패하면 앞도 없던 일이 된다.

### Repository — 데이터베이스 담당

`transaction/TransactionRepository.kt`

이 프로젝트는 두 가지 방식을 섞어 쓴다.

거래 목록은 household, 결제자, 선택적 카테고리, 검색어, 날짜 범위와 커서 조건을 하나의 명시적 SQL로
조합한다. Service가 종료일을 서울 시간 기준 다음 날 0시의 미만 조건으로 변환하고,
검색어의 `%`, `_`와 `\`는 와일드카드가 아닌 일반 문자로 처리한다.

**함수 이름으로 쿼리 만들기** — 몸통이 없는데 동작한다. 단순한 조회는 Spring이
이름을 읽어서 SQL을 자동으로 만든다.

```kotlin
fun findByIdAndHouseholdId(id: Long, householdId: Long): Transaction?
// → id와 household_id가 모두 일치하는 거래 한 건 조회
```

**SQL 직접 쓰기** — 조건이 복잡하면 `@Query`에 SQL을 적는다. `:householdId`처럼 콜론이
붙은 자리에 함수 인자가 들어간다.

거래 목록은 `(occurred_at, id)` 내림차순 커서 다음의 행만 `LIMIT`으로 조회한다.
household와 결제자 조건은 SQL에 함께 들어가며, Service는 실제 페이지에 포함된 거래
ID의 태그만 추가로 조회한다. 새 거래가 앞에 추가돼도 offset 페이지처럼 다음 조회의
행이 밀리지 않는다.

집계처럼 더 복잡한 건 `statistics/SpendingStatisticsRepository.kt`처럼 `JdbcTemplate`으로
직접 쓴다. `storedvalue/StoredValueAccountRepository.kt`도 계정별 변동 합계로 현재 잔액을
계산하고 동시 사용 전에 계정 행을 잠그기 위해 명시적인 SQL을 사용한다.

카드 명세서는 `CardStatementParser` 인터페이스 뒤에서 카드사별로 해석한다.
`KbCardStatementParser`는 XLSX를, `HyundaiCardStatementParser`는 HTML 기반 XLS를 읽어 같은
`StatementCandidate`로 변환한다. 현대카드 온누리 청구할인 행은 거래 후보로 만들지 않고
바로 앞 구매 후보에 `ONNURI_GIFT_CERTIFICATE` 잔액 힌트를 기록한다.
`CardStatementMatcher`는 누락 또는 불일치인 후속 할부 회차와 할부 정보가 불분명한 행을
`REVIEW_REQUIRED`로 표시한다. `CardStatementApplyService`가 반영 시점에 다시 대조해
이 상태의 행으로 소비 거래를 추가하거나 수정하려는 요청을 거부한다.

### 별도 잔액 — 상품권과 바우처

`storedvalue/StoredValueAccountController.kt`는 household 구성원별 상품권·바우처·지역화폐
계정 생성, 조회, 이름·분류·보관 상태 수정, 미사용 계정 삭제와 충전·지급·수동 조정 입력을 받는다.
조회 시 기본 계정을 자동 생성하지 않는다. `stored_value_accounts`는 자유 입력 이름,
일반 분류, `OTHER`일 때의 직접 입력 종류명, 선택적인 자동 연동 키와 `owner_user_id` 소유자를,
`stored_value_movements`는 충전·지급과 거래 사용을 보존한다. 잔액은 별도 숫자를 갱신하지
않고 변동의 `balance_delta` 합계로 계산한다.

수동 조정은 `ADJUSTMENT` 변동으로 저장하며 증가·차감 방향을 서버에서 부호로 변환한다.
차감 전에는 계정 행을 잠그고 현재 잔액을 확인하며 조정 사유는 `source_name`에 보존한다.
수동 조정은 `transactions`와 연결하지 않으므로 소비 통계에는 포함되지 않는다.

거래가 잔액 계정을 사용하면 `transactions.stored_value_account_id`와 `SPEND` 변동이
연결된다. 거래 수정에서는 기존 사용 변동을 제거한 뒤 새 금액과 계정으로 다시 검증하고,
거래 삭제에서는 외래 키의 `ON DELETE CASCADE`가 사용 변동을 함께 제거해 잔액을 복원한다.
보관한 계정은 새 충전과 새 거래에 사용할 수 없다. 변동이나 연결 거래가 없는 계정만
삭제하며 이력이 있으면 409 오류로 보관을 안내한다.

### Flyway — 데이터베이스 구조 변경

`src/main/resources/db/migration/`

`V1__...sql`부터 번호 순서대로 실행된다. 애플리케이션이 뜰 때 아직 실행 안 된 파일만
자동으로 돈다.

**이미 배포된 파일은 절대 수정하지 않는다.** 운영 데이터베이스에는 이미 실행 기록이
남아 있어서, 내용을 바꾸면 다음 배포가 실패한다. 바꾸고 싶으면 새 번호 파일을 추가한다.

## 4. Spring이 대신 해주는 것

Kotlin 문법은 아는데 "이건 왜 동작하지?" 싶은 지점들이다.

**생성자에 적은 것이 자동으로 채워진다**

```kotlin
class TransactionController(
    private val transactionService: TransactionService,
)
```

`TransactionService`를 직접 만들어 넣는 코드가 어디에도 없다. `@Service`, `@Repository`,
`@Component`, `@RestController`가 붙은 클래스는 Spring이 시작할 때 하나씩 만들어두고,
필요한 곳에 알아서 넣어준다. 그래서 생성자에 타입만 적으면 된다.

**함수 인자가 자동으로 채워진다**

```kotlin
fun create(currentUser: CurrentUser, @Valid @RequestBody request: CreateTransactionRequest)
```

`currentUser`에 아무 표시가 없는데도 값이 들어온다. `auth/CurrentUserArgumentResolver.kt`가
"`CurrentUser` 타입 인자를 보면 이렇게 채워라"고 등록돼 있기 때문이다. 등록은
`config/WebConfig.kt`의 `addArgumentResolvers`에서 한다.

**오류가 한곳으로 모인다**

`error/ApiExceptionHandler.kt`에 `@RestControllerAdvice`가 붙어 있다. 어느 Controller에서
예외가 나든 여기로 온다. 그래서 Controller마다 try/catch를 쓰지 않는다.

`ApiException(ErrorCode.TRANSACTION_NOT_FOUND, "거래를 찾을 수 없습니다.")` 하나를
던지면 404 상태와 `code` 필드가 붙은 JSON이 알아서 나간다.

## 5. 무엇을 바꾸려면 어디를 고치나

| 하고 싶은 것 | 고칠 곳 |
| --- | --- |
| 거래에 필드 추가 | 새 Flyway 파일 → `transaction/Transaction.kt` → `TransactionController.kt`의 요청·응답 클래스 |
| 카테고리 목록 변경 | `transaction/TransactionClassification.kt` + 새 Flyway 파일(CHECK 제약도 함께) |
| 상품권·바우처 잔액 변경 | `storedvalue/StoredValueAccountController.kt` → `StoredValueAccountService.kt` → `StoredValueAccountRepository.kt` |
| 카드사 명세서 형식 추가 | `statement/CardStatementParser.kt` 구현 → parser 테스트 → 공통 대조·반영 테스트 |
| 카드 앱 캡처 지원 변경 | `capture/CaptureController.kt` → `CaptureImageSafetyGate.kt` → `OpenAiCaptureGenerator.kt` → `CaptureBatchService.kt` |
| 가맹점 분류 추천 변경 | `transaction/MerchantClassificationRuleController.kt` → `MerchantClassificationRuleService.kt` → `MerchantClassificationRuleRepository.kt` |
| 새 API 주소 추가 | 해당 도메인 폴더에 Controller 함수 추가 |
| 검증 규칙 변경 | 단순 형식이면 요청 클래스의 `@field:` 표시, 판단이 필요하면 Service |
| 오류 메시지·코드 변경 | `error/ErrorCode.kt`와 예외를 던지는 곳 |
| 로그인 허용 계정 변경 | 코드가 아니라 환경변수 `GOOGLE_ALLOWED_EMAILS` |
| CORS 허용 주소·메서드 | `config/WebConfig.kt` |
| AI 프롬프트·모델 | `ai/OpenAiTransactionDraftGenerator.kt`, 모델은 환경변수 `OPENAI_MODEL` |
| 가계 분석 질문·근거·한도 | `statistics/SpendingAnalysis*`와 `ai/OpenAiSpendingAnalysisGenerator.kt` |
| AI 외부 전송 금지 데이터 | `ai/AiSensitiveInputGuard.kt` |
| AI 가명 식별자 | `ai/OpenAiSafetyIdentifier.kt`, 비밀값은 환경변수 `OPENAI_SAFETY_IDENTIFIER_SECRET` |

## 6. 고장났을 때

**로그 보기 (운영)**

```bash
cd ~/woorijip
docker compose --env-file deploy/.env -f compose.prod.yaml logs -f api
docker compose --env-file deploy/.env -f compose.prod.yaml ps
```

**증상별 확인 지점**

| 증상 | 먼저 볼 곳 |
| --- | --- |
| 애플리케이션이 아예 안 뜬다 | Flyway 오류일 가능성이 높다. 로그 맨 위쪽의 migration 실패 메시지 |
| 로그인이 안 된다 | `GOOGLE_ALLOWED_EMAILS`에 이메일이 있는지, Google 콘솔의 redirect URI |
| 로그인은 되는데 401이 계속 뜬다 | `AllowedGoogleAccountFilter`가 매 요청 allowlist를 검사한다 |
| 로컬에서만 특정 요청이 막힌다 | CORS. `config/WebConfig.kt`의 `allowedMethods` |
| 저장은 되는데 화면에 안 보인다 | household 경계. 조회 쿼리에 `household_id` 조건이 있다 |
| AI 입력이 502를 낸다 | OpenAI 키·모델 설정, 또는 타임아웃(연결 5초·읽기 30초) |

**되돌리기**

배포는 `Release production` workflow를 수동 실행하는 구조다. 문제가 생기면 이전에
성공한 commit SHA로 `Deploy production`을 다시 실행하면 애플리케이션은 돌아간다.
다만 **Flyway로 이미 바뀐 데이터베이스 구조는 되돌아가지 않는다.** 스키마를 바꾼
배포를 되돌릴 때는 이 점을 먼저 확인한다.

## 7. 테스트를 명세로 읽기

문서는 낡지만 테스트는 낡으면 실패해서 티가 난다. 어떤 동작이 보장되는지 확실히
알고 싶으면 테스트를 본다.

```bash
pnpm test:api      # 저장소 루트에서
```

테스트 이름이 곧 보장 내용이다.

```
`updates a confirmed mismatched transaction and preserves user details`
`rejects a correction when the reviewed transaction changed after preview`
```

이 테스트들은 진짜 PostgreSQL을 임시로 띄워서(Testcontainers) 실제 Flyway migration을
적용한 뒤 돈다. 그래서 통과했다면 SQL과 스키마까지 함께 검증된 것이다.

기능을 바꿀 때는 관련 테스트부터 찾아 읽으면 무엇을 깨뜨리면 안 되는지 먼저 알 수 있다.
