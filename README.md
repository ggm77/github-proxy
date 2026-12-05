# github-proxy

[react-github-visualizer](https://github.com/2026-OSS-team-project/react-github-visualizer)용 GitHub REST API 프록시 서버 (Spring Boot 4.2 / Java 25).

브라우저에서 `api.github.com`을 직접 호출하면 **방문자 IP당 시간당 60회** 제한에 금방 걸립니다.
이 프록시는

- GitHub 토큰을 **서버에만** 두고 인증 요청으로 보냅니다 (시간당 5,000회, 토큰은 브라우저에 노출되지 않음)
- 응답을 캐시합니다. 60초 동안은 캐시로 바로 응답하고, 그 이후에는 ETag로 재검증합니다. 재검증 결과가 `304 Not Modified`이면 rate limit이 차감되지 않습니다.
- GitHub 장애(5xx)나 rate limit 초과(403/429) 때 이전 캐시가 있으면 그걸로 응답합니다.
- 프론트엔드가 쓰는 엔드포인트 6개만 열어 둡니다. 허용된 쿼리 파라미터만 전달하고 입력값을 검증합니다.

## 엔드포인트

GitHub API와 경로가 같으므로 프론트엔드는 `baseURL`만 바꾸면 됩니다.

| 프록시 | GitHub | 전달되는 쿼리 |
|---|---|---|
| `GET /api/github/users/{username}` | `/users/{username}` | – |
| `GET /api/github/users/{username}/repos` | `/users/{username}/repos` | `per_page, page, sort, direction, type` |
| `GET /api/github/users/{username}/events` | `/users/{username}/events` | `per_page, page` |
| `GET /api/github/repos/{owner}/{repo}` | `/repos/{owner}/{repo}` | – |
| `GET /api/github/repos/{owner}/{repo}/contributors` | `/repos/{owner}/{repo}/contributors` | `per_page, page, anon` |
| `GET /api/github/repos/{owner}/{repo}/readme` | `/repos/{owner}/{repo}/readme` | `ref` |
| `GET /api/github/repos/{owner}/{repo}/languages` | `/repos/{owner}/{repo}/languages` | – |
| `GET /api/github/search/repositories` | `/search/repositories` | `q`(필수), `per_page, page, sort, order` |
| `GET /health` | – | – |

- README는 GitHub 응답(`content`는 base64, `encoding`, `download_url` 등)을 그대로 전달하고, README가 없으면 GitHub의 404를 그대로 돌려줍니다. 프로필 README는 `owner`와 `repo`에 같은 사용자명을 넣으면 됩니다 (`/repos/octocat/octocat/readme`).
- GitHub의 상태 코드와 본문(404, 403, 422 등)을 그대로 돌려주므로 프론트의 `error.response?.status` 처리는 그대로 동작합니다.
- 잘못된 사용자명/저장소명은 `400`, GitHub 연결 실패는 `502`로 응답하며 본문은 `{"message": "..."}`입니다.
- 응답 헤더 `X-Proxy-Cache`의 값은 `HIT`, `MISS`, `REVALIDATED`, `STALE` 중 하나입니다. `X-RateLimit-*`와 `Retry-After`는 GitHub 응답에서 그대로 전달합니다.

## GraphQL 기반 조회

REST로는 얻을 수 없거나 여러 번 호출해야 하는 데이터는 GitHub GraphQL로 가져옵니다. 쿼리는 서버 코드에 고정되어 있고, 프론트엔드는 다른 엔드포인트와 똑같이 `GET`으로 호출합니다. **서버에 `GITHUB_TOKEN`이 있어야 동작**하며, 없으면 `503`을 돌려줍니다.

| 엔드포인트 | 내용 |
|---|---|
| `GET /api/github/graphql/users/{username}/contributions?year=2025` | 기여 캘린더(잔디). `year`를 생략하면 최근 1년. 사용자만 가능(조직은 404) |
| `GET /api/github/graphql/users/{username}/pinned` | 프로필에 고정한 저장소 (최대 6개) |
| `GET /api/github/graphql/users/{username}/profile?include_forks=false` | 프로필 + 팔로워 수 + 전체 스타/포크 수 + 상위 5개 언어 |
| `GET /api/github/graphql/users/{username}/languages?include_forks=false&format=map` | 공개 저장소 전체에서 사용한 언어 (바이트 기준 비율) |

- `{username}`에는 사용자와 조직 모두 쓸 수 있습니다 (기여 캘린더 제외).
- 언어와 스타 집계는 해당 계정이 소유한 **공개** 저장소만 대상으로 합니다. 포크는 기본적으로 빼고, `include_forks=true`를 주면 포함합니다. 저장소는 최대 1,000개까지만 집계하며, 그보다 많으면 `truncated: true`가 붙습니다.
- 결과는 10분(`CACHE_GRAPHQL_FRESH_TTL`) 동안 캐시합니다. `profile`과 `languages`는 같은 저장소 목록을 공유하므로 둘 중 하나를 먼저 부르면 다른 하나는 캐시로 응답합니다.
- 오류는 다른 엔드포인트와 같은 `{"message": "..."}` 형식입니다. 없는 사용자는 `404`, rate limit 초과는 `403`/`429`, 잘못된 파라미터는 `400`입니다.

`/languages`에 `format=map`을 주면 REST `/repos/{owner}/{repo}/languages`와 같은 형태(바이트 내림차순)로 돌려줍니다. 저장소가 1,000개를 넘어 일부만 집계했으면 `X-Repositories-Truncated: true` 헤더가 붙습니다.

```json
{ "Java": 2864526, "TypeScript": 1022101, "HTML": 925601 }
```

응답 예시 (`/languages`, 기본 형식):

```json
{
  "login": "torvalds",
  "includeForks": false,
  "analyzedRepositories": 9,
  "truncated": false,
  "totalBytes": 1520254625,
  "languages": [
    { "name": "C", "color": "#555555", "bytes": 1485445324, "percentage": 97.71, "repositories": 8 },
    { "name": "Assembly", "color": "#6E4C13", "bytes": 9497805, "percentage": 0.62, "repositories": 1 }
  ]
}
```

응답 예시 (`/contributions`):

```json
{
  "login": "octocat",
  "from": "2025-01-01T00:00:00Z",
  "to": "2025-12-31T23:59:59Z",
  "totalContributions": 21,
  "breakdown": { "commits": 10, "issues": 2, "pullRequests": 3, "pullRequestReviews": 1, "repositories": 1, "restricted": 4 },
  "contributionYears": [2026, 2025],
  "weeks": [
    { "days": [ { "date": "2025-01-05", "count": 5, "level": "FOURTH_QUARTILE", "color": "#216e39", "weekday": 0 } ] }
  ]
}
```

`level`은 `NONE`, `FIRST_QUARTILE` ~ `FOURTH_QUARTILE`이고, `weekday`는 0(일요일)부터 6(토요일)입니다.

## 실행

`src/main/resources/application.yaml`은 토큰을 넣는 로컬 파일이라 `.gitignore` 대상입니다. 처음 받으면 예시 파일을 복사하세요.

```bash
cp src/main/resources/application.yaml.example src/main/resources/application.yaml
# application.yaml의 token: ${GITHUB_TOKEN:} 에서 콜론 뒤에 토큰을 넣거나, 환경 변수로 지정
export GITHUB_TOKEN=ghp_xxx   # 선택. 권한(scope) 없는 토큰이면 충분
./gradlew bootRun             # http://localhost:8080
```

공통 설정(CORS 주소, 캐시 등)을 바꿀 때는 `application.yaml.example`도 같이 수정해서 커밋하세요.

### 토큰 권한 검사

이 프록시는 공개 주소에서 README와 저장소 정보를 그대로 전달합니다. 그래서 토큰이 비공개 저장소를 볼 수 있으면 비공개 내용이 노출될 수 있습니다. 서버는 웹 요청을 받기 전에 토큰을 검사하고, 비공개 저장소에 접근할 수 있으면 시작을 거부합니다.

- classic 토큰은 `repo` scope가 있으면 거부합니다. `public_repo` scope는 괜찮습니다.
- 모든 토큰에 대해 `GET /user/repos?visibility=private` 결과가 비어 있지 않으면 거부합니다.
- 검사 결과는 `/health`의 `githubTokenAccess`로 확인할 수 있습니다. 값은 `PUBLIC_ONLY`, `INVALID`, `UNKNOWN`, `NO_TOKEN`, `SKIPPED` 중 하나입니다.

권장 토큰은 fine-grained 토큰에 **Repository access: Public repositories (read-only)**, 권한은 추가하지 않은 것입니다.

### 환경 변수

| 변수 | 기본값 | 설명 |
|---|---|---|
| `GITHUB_TOKEN` | (없음) | GitHub Personal Access Token. 없으면 비인증으로 동작 |
| `CORS_ALLOWED_ORIGINS` | `http://localhost:5173,http://localhost:4173,https://react-github-visualizer-omega.vercel.app` | 쉼표로 구분. `https://*.vercel.app` 같은 패턴 가능 |
| `PORT` | `8080` | 서버 포트 |
| `CACHE_FRESH_TTL` | `60s` | 이 시간 동안은 GitHub에 묻지 않음 |
| `CACHE_MAX_AGE` | `1h` | 캐시 항목 최대 보관 시간 |
| `REQUIRE_PUBLIC_ONLY_TOKEN` | `true` | 토큰이 비공개 저장소에 접근할 수 있으면 서버를 띄우지 않음 |
| `CACHE_MAX_BYTES` | `64MB` | REST 응답 캐시 최대 크기 |
| `CACHE_MAX_ENTRIES` | `1000` | GraphQL 조회 결과 캐시 최대 항목 수 |
| `CACHE_GRAPHQL_FRESH_TTL` | `10m` | GraphQL 조회 결과 캐시 시간 |

## 프론트엔드 연결

`src/services/githubService.js`:

```js
const API_BASE = import.meta.env.VITE_API_BASE_URL ?? 'https://api.github.com';
```

`.env.local` (로컬) 또는 Vercel 환경 변수:

```
VITE_API_BASE_URL=http://localhost:8080/api/github
```

프론트에서 넘기던 `token` 인자는 더 이상 필요 없습니다. 프록시는 클라이언트의 `Authorization` 헤더를 GitHub에 전달하지 않습니다.

## 테스트

```bash
./gradlew test
```
