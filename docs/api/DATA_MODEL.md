# 데이터 모델

마지막 수정: 2026-12-17

현재 기준: Flyway V19

이 문서는 데이터 관계, 소유권과 금액 의미를 빠르게 이해하기 위한 안내서다. 실제
PostgreSQL 스키마의 유일한 기준은 `apps/api/src/main/resources/db/migration`의 Flyway
migration이다. 모든 컬럼 타입과 인덱스를 이 문서에 복사하지 않는다.

다음 변경에서는 이 문서도 갱신한다.

- 테이블을 추가하거나 삭제할 때
- 주요 외래 키, 소유권 또는 삭제 정책이 바뀔 때
- 금액이나 상태 값의 의미가 바뀔 때
- 애플리케이션이 보장하는 중요한 데이터 불변조건이 바뀔 때

단순 인덱스 추가, 컬럼 길이 조정처럼 관계와 의미가 그대로인 변경은 Flyway에만 기록할
수 있다.

## 핵심 관계

```mermaid
erDiagram
    USERS ||--o{ AUTH_IDENTITIES : "로그인 수단"
    USERS ||--o{ PRIVACY_CONSENT_EVENTS : "동의 이력"
    USERS ||--o{ HOUSEHOLD_MEMBERSHIPS : "참여"
    HOUSEHOLDS ||--o{ HOUSEHOLD_MEMBERSHIPS : "구성원"

    HOUSEHOLD_MEMBERSHIPS ||--o{ TRANSACTIONS : "결제자"
    HOUSEHOLDS ||--o{ TRANSACTIONS : "소유"
    HOUSEHOLDS ||--o{ AI_DAILY_USAGE : "AI 사용량"
    HOUSEHOLDS ||--o{ CAPTURE_BATCHES : "캡처 저장 묶음"
    TRANSACTIONS ||--o{ TRANSACTION_TAGS : "태그"

    HOUSEHOLDS ||--o{ MERCHANT_CLASSIFICATION_RULES : "분류 규칙"
    USERS ||--o{ MERCHANT_CLASSIFICATION_RULES : "확정"
    MERCHANT_CLASSIFICATION_RULES ||--o{ MERCHANT_CLASSIFICATION_RULE_TAGS : "태그"

    HOUSEHOLD_MEMBERSHIPS ||--o{ STORED_VALUE_ACCOUNTS : "잔액 소유자"
    HOUSEHOLDS ||--o{ STORED_VALUE_ACCOUNTS : "잔액 범위"
    STORED_VALUE_ACCOUNTS ||--o{ STORED_VALUE_MOVEMENTS : "변동"
    TRANSACTIONS o|--o| STORED_VALUE_MOVEMENTS : "잔액 사용"

    HOUSEHOLD_MEMBERSHIPS ||--o{ CARD_STATEMENT_IMPORTS : "업로드 사용자"
    CARD_STATEMENT_IMPORTS ||--|{ CARD_STATEMENT_CANDIDATES : "후보"
    TRANSACTIONS o|--o{ CARD_STATEMENT_CANDIDATES : "반영 결과"

    USERS {
        bigint id PK
        string display_name
    }
    AUTH_IDENTITIES {
        bigint id PK
        bigint user_id FK
        string provider
        string provider_subject
    }
    PRIVACY_CONSENT_EVENTS {
        bigint id PK
        bigint user_id FK
        string consent_type
        string policy_version
        boolean agreed
        datetime created_at
    }
    HOUSEHOLDS {
        bigint id PK
        string name
    }
    AI_DAILY_USAGE {
        bigint household_id PK,FK
        date usage_date PK
        int spending_analysis_requests
        int capture_requests
    }
    CAPTURE_BATCHES {
        bigint household_id PK,FK
        uuid request_id PK
        string fingerprint
        int saved_count
    }
    HOUSEHOLD_MEMBERSHIPS {
        bigint id PK
        bigint household_id FK
        bigint user_id FK
    }
    TRANSACTIONS {
        bigint id PK
        bigint household_id FK
        bigint payer_id FK
        bigint stored_value_account_id FK
        bigint amount
        int installment_months
        string category
        string payment_method
    }
    TRANSACTION_TAGS {
        bigint transaction_id PK,FK
        string tag PK
    }
    MERCHANT_CLASSIFICATION_RULES {
        bigint id PK
        bigint household_id FK
        bigint confirmed_by_user_id FK
        string normalized_merchant
        string category
    }
    MERCHANT_CLASSIFICATION_RULE_TAGS {
        bigint rule_id PK,FK
        string tag PK
    }
    STORED_VALUE_ACCOUNTS {
        bigint id PK
        bigint household_id FK
        bigint owner_user_id FK
        string category
        string custom_category_name
        string automation_key
        datetime archived_at
    }
    STORED_VALUE_MOVEMENTS {
        bigint id PK
        bigint account_id FK
        bigint transaction_id FK
        string type
        bigint balance_delta
        bigint paid_amount
    }
    CARD_STATEMENT_IMPORTS {
        bigint id PK
        bigint household_id FK
        bigint payer_id FK
        string card_issuer
        date statement_month
        string fingerprint
    }
    CARD_STATEMENT_CANDIDATES {
        bigint id PK
        bigint import_id FK
        bigint applied_transaction_id FK
        int source_row
        bigint approved_amount
        bigint billed_amount
    }
```

`spring_session`과 `spring_session_attributes`는 로그인 세션을 저장하는 Spring Session
인프라 테이블이라 제품 데이터 ER 그림에서는 제외했다. 세션 속성은 세션 삭제 시 함께
삭제된다.

`ai_daily_usage`는 질문, 답변, 이미지 내용을 저장하지 않고 household와 서울 날짜별 가계
분석 및 캡처 분석 호출 횟수만 보존한다. `(household_id, usage_date)`가 한 행이며 household
삭제 시 함께 삭제된다.

`capture_batches`는 사용자가 확인한 캡처 후보 묶음을 같은 요청 UUID로 두 번 저장하지 않기
위한 기록이다. 원본 이미지나 OCR 결과, 거래 후보 원문은 저장하지 않고 요청 내용의 SHA-256
fingerprint와 실제 저장 건수만 보존한다.

`privacy_consent_events`는 사용자별 필수 개인정보 처리방침과 선택 AI 국외 이전의 동의·철회
이력을 버전과 시각과 함께 보존한다. 현재 상태는 동의 종류별 최신 이벤트가 현재 방침 버전과
일치하는지로 판단한다. 기존 사용자를 자동으로 동의 처리하지 않으며 사용자 삭제 시 이력도
함께 삭제된다.

## 소유권 경계

### Household

`household_id`가 가계 데이터의 접근 제어 경계다. API는 요청에서 household ID를 받지
않고 인증된 `CurrentUser`에서 결정한다.

- 거래, 카드 명세서, 캡처 저장 묶음, 가맹점 분류 규칙과 잔액 계정은 household 범위에 속한다.
- `(household_id, user_id)`는 반드시 `household_memberships`에 존재해야 한다.
- 다른 household의 객체 ID를 전달해도 Repository 조회에 `household_id`가 함께 들어간다.

### 결제자와 잔액 소유자

둘은 같은 개념이 아니다.

- `transactions.payer_id`: 가맹점 거래를 실제로 결제한 구성원
- `stored_value_accounts.owner_user_id`: 상품권·바우처·지역화폐 잔액의 소유자
- `transactions.stored_value_account_id`: 해당 거래에서 사용한 잔액 계정

한 household 안에서는 결제자와 잔액 소유자가 달라도 기록할 수 있다. AI 초안은 결제자
소유 계정을 기본으로 고르지만 사용자가 확인 단계에서 바꿀 수 있다. 계정은 필요한
소유자에게만 사용자가 생성하며 소유자는 생성 후 변경하지 않는다.

`category`는 `GIFT_CERTIFICATE`, `VOUCHER`, `LOCAL_CURRENCY`, `PREPAID`, `OTHER` 중 하나다.
`OTHER`는 화면의 직접 입력 분류이며 이때 `custom_category_name`에 사용자가 정한 종류명을
필수로 저장한다. 다른 기본 분류에서는 `custom_category_name`을 저장하지 않는다.
`automation_key`는 현대카드 명세서나 AI가 특정 계정을 찾을 때만 사용하며
`ONNURI_GIFT_CERTIFICATE`, `PREGNANCY_VOUCHER` 또는 `NULL`이다. 한 소유자에게 같은
자동 연동 키의 활성 계정은 하나만 존재한다. 자유 입력 이름과 일반 분류는 자동 연동
의미를 대신하지 않는다.

### 사용자와 로그인 수단

`users`는 내부 사용자이고 `auth_identities`는 Google 같은 로그인 제공자 계정이다.
`(provider, provider_subject)`가 고유하므로 이메일 일치만으로 사용자를 합치지 않는다.

## 금액과 잔액 의미

모든 금액은 소수점 없는 원화 `BIGINT`다.

| 값 | 의미 | 소비 집계 |
| --- | --- | --- |
| `transactions.amount` | 가맹점에서 소비한 액면 금액. 할부는 구매 총액 | 구매일에 한 번 포함 |
| `stored_value_movements.balance_delta` | 잔액 증가 또는 감소 | 직접 포함하지 않음 |
| `stored_value_movements.paid_amount` | 충전 시 계좌에서 실제 출금된 금액 | 충전 원가이며 소비가 아님 |
| `card_statement_candidates.approved_amount` | 카드 승인 또는 취소 금액 | 사용자 반영 전에는 거래가 아님 |
| `card_statement_candidates.billed_amount` | 명세서 청구 원금 | 대조 근거 |

잔액은 `stored_value_accounts`에 현재 값을 저장하지 않고 연결된
`stored_value_movements.balance_delta`의 합계로 계산한다.

- `CREDIT`: 잔액은 양수 증가, 실제 출금액은 0 이상이며 증가액을 넘을 수 없다.
- `SPEND`: 거래 한 건과 연결되고 잔액은 음수로 감소한다.
- `ADJUSTMENT`: 사용자가 사유와 함께 거래 없이 잔액을 증가하거나 차감한다. 소비 집계에는
  포함하지 않으며 사유는 `source_name`에 저장한다.
- `OPENING_BALANCE`: 거래 없이 최초 잔액만 설정한다.
- 한 거래에는 잔액 사용 변동이 최대 하나만 연결된다.
- 잔액 부족 검증과 거래·변동 저장은 같은 데이터베이스 transaction에서 처리한다.
- 보관한 계정은 새 `CREDIT`과 새 거래의 `SPEND`에 사용할 수 없다.
- 보관한 계정은 새 `ADJUSTMENT`에도 사용할 수 없고, 차감 조정으로 잔액이 음수가 될 수 없다.

온누리상품권 10,000원을 9,300원에 충전한 경우 잔액 증가액은 10,000원이고 실제 출금액은
9,300원이다. 이후 2,400원을 사용하면 거래 금액과 잔액 감소액은 각각 2,400원이다.
구매별 실제 원가는 FIFO나 가중평균 정책이 없으므로 계산하지 않는다.

## 거래 규칙

- `amount`는 항상 양수다. 취소 명세서 행은 음수 거래로 새로 만들지 않는다.
- `CARD`는 카드사가 필수다.
- `CASH`, `QR`, `UNKNOWN`은 카드사가 없어야 한다.
- `QR`은 애플리케이션 규칙상 잔액 계정이 필수다.
- 잔액 계정을 사용한다면 결제 경로는 `CARD` 또는 `QR`이다.
- `installment_months`는 잔액 계정이 연결되지 않은 `CARD` 거래에서만 2 이상을 기록한다.
  `NULL`은 할부 정보 미기록을 뜻한다.
- 카테고리는 표준 코드 하나, 태그는 허용 코드 여러 개를 기록한다.
- `classification_source`, `classification_confidence`, `classification_confirmed_at`은
  분류가 어디서 왔고 사용자가 어느 수준으로 확인했는지 나타낸다.
- `updated_at`은 거래 수정의 낙관적 잠금 기준이다.

카테고리 코드는 `FOOD`, `HOUSING`, `TRANSPORT`, `LIVING`, `CHILDCARE`, `HEALTH`,
`LEISURE`, `EDUCATION`, `FINANCE_INSURANCE`, `FAMILY_EVENT`, `OTHER`다. 태그 코드는
`SUBSCRIPTION`, `UTILITY`, `RECURRING_PAYMENT`다.

## 카드 명세서 규칙

- import는 `(household_id, payer_id, card_issuer, fingerprint)` 조합으로 중복을 막는다.
- 원본 파일은 저장하지 않고 정규화된 후보와 논리 fingerprint만 저장한다.
- 후보는 `(import_id, source_row)` 조합으로 고유하다.
- 할부 개월이 확인된 첫 회차를 누락 구매로 반영할 때 승인 총액과 할부 개월을 거래에 기록한다.
  후속 회차나 할부 정보가 불분명한 행은 새 거래로 반영하거나 기존 거래를 보정할 수 없다.
- 반영된 거래가 삭제되면 `applied_transaction_id`는 `NULL`로 돌아가 재검토할 수 있다.
- 현대카드 온누리 청구할인 행은 별도 후보가 아니라 직전 구매 후보의 자동 연동 키 힌트다.
- 명세서에서 새 온누리 거래를 만들면 업로드한 사용자의 활성 온누리 자동 연동 계정에
  연결한다. 계정이 없으면 자동 생성하지 않고 반영을 거부한다.

## 가맹점 분류 규칙

- `(household_id, normalized_merchant)` 조합으로 규칙 하나만 존재한다.
- 규칙을 확정한 사용자를 `confirmed_by_user_id`로 남긴다.
- 규칙 삭제 시 연결 태그는 함께 삭제된다.
- 거래 태그와 규칙 태그는 각각 복합 기본 키로 중복을 막는다.

## 삭제와 생명주기

| 대상 삭제 | 연결 데이터 처리 |
| --- | --- |
| 사용자 | 인증 수단과 membership은 cascade 대상이지만 거래 등 참조 데이터가 있으면 삭제가 제한될 수 있음 |
| household | membership, 분류 규칙, 잔액 계정과 AI 사용량은 cascade 대상이며 거래 참조가 있으면 삭제가 제한될 수 있음 |
| 거래 | 거래 태그와 잔액 `SPEND` 변동 삭제, 명세서 후보의 적용 거래는 `NULL`로 변경 |
| 카드 명세서 import | 모든 후보 삭제 |
| 캡처 저장 묶음 | household 삭제 시 함께 삭제 |
| 잔액 계정 | 변동과 연결 거래가 모두 없을 때만 직접 삭제, 이력이 있으면 보관 |
| 가맹점 분류 규칙 | 규칙 태그 삭제 |
| HTTP 세션 | 세션 속성 삭제 |

보관한 잔액 계정은 목록과 과거 거래에서 유지하지만 새 충전과 새 거래 선택에서는 제외한다.
기존 거래가 같은 보관 계정을 유지한 채 수정되는 경우에는 잔액 변동을 다시 검증해 저장할
수 있다. 현재 제품에는 사용자와 household를 직접 삭제하는 API가 없다.

## 테이블 역할

| 영역 | 테이블 | 역할 |
| --- | --- | --- |
| 인증 | `users` | 내부 사용자 |
| 인증 | `auth_identities` | 외부 로그인 제공자와 내부 사용자 연결 |
| 가구 | `households` | 가계 데이터 격리 단위 |
| 가구 | `household_memberships` | household와 사용자의 구성원 관계 |
| AI | `ai_daily_usage` | household·날짜별 가계 분석·캡처 분석 호출 횟수 |
| 캡처 | `capture_batches` | 확인된 캡처 후보 묶음의 멱등 저장 기록 |
| 거래 | `transactions` | 가맹점 소비와 결제·분류 정보 |
| 거래 | `transaction_tags` | 거래의 중복 불가 다중 태그 |
| 분류 | `merchant_classification_rules` | household별 가맹점 기본 분류 |
| 분류 | `merchant_classification_rule_tags` | 분류 규칙의 태그 |
| 잔액 | `stored_value_accounts` | 구성원별 커스텀 잔액 계정과 자동 연동·보관 상태 |
| 잔액 | `stored_value_movements` | 충전·지급·사용·조정 이력 |
| 명세서 | `card_statement_imports` | 월별 명세서 대조 실행 단위 |
| 명세서 | `card_statement_candidates` | 정규화된 명세서 행과 반영 상태 |
| 세션 | `spring_session` | 서버 로그인 세션 |
| 세션 | `spring_session_attributes` | 직렬화된 세션 속성 |

## Migration 이력

| 버전 | 핵심 변화 |
| --- | --- |
| V1 | 거래 기본 테이블 |
| V2 | 사용자, 인증 수단, household, membership |
| V3 | 거래를 household와 결제자에 연결 |
| V4 | 카드·현금 결제 정보 |
| V5 | PostgreSQL HTTP 세션 |
| V6 | 거래 선택 내역 |
| V7 | 카드 명세서 import와 후보 |
| V8 | 표준 카테고리, 분류 출처·신뢰도, 태그 |
| V9 | 거래 삭제 시 명세서 반영 연결 해제 |
| V10 | 가맹점 분류 규칙과 태그 |
| V11 | 육아 카테고리 |
| V12 | 상품권·바우처 잔액, 변동, 카드·QR 사용 연결 |
| V13 | 잔액 계정을 household 구성원별 소유로 전환 |
| V14 | 잔액 계정 커스텀 생성·분류·자동 연동 키·보관 상태 추가 |
| V15 | 직접 입력 잔액 종류명 추가 및 기존 `OTHER` 계정 이전 |
| V16 | household·날짜별 가계 분석 호출량 테이블 |
| V17 | 캡처 묶음 멱등 기록과 household·날짜별 캡처 분석 호출량 |
| V18 | 개인정보 처리와 국외 이전 동의 이력 |
| V19 | 카드 거래의 할부 개월과 결제 조건 제약 |

이미 적용되거나 커밋된 migration은 수정하지 않는다. 구조를 바꿀 때는 새 번호의
migration을 추가하고 이 문서에는 변경된 최종 관계와 의미를 반영한다.
