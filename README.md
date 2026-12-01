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
| `GET /api/github/users/{username}/repos` | `/users/{username}/repos` | `per_page, page, sort, direction, type` |
| `GET /api/github/users/{username}/events` | `/users/{username}/events` | `per_page, page` |
| `GET /api/github/repos/{owner}/{repo}` | `/repos/{owner}/{repo}` | – |
| `GET /api/github/repos/{owner}/{repo}/contributors` | `/repos/{owner}/{repo}/contributors` | `per_page, page, anon` |
| `GET /api/github/repos/{owner}/{repo}/languages` | `/repos/{owner}/{repo}/languages` | – |
| `GET /api/github/search/repositories` | `/search/repositories` | `q`(필수), `per_page, page, sort, order` |
| `GET /health` | – | – |

- GitHub의 상태 코드와 본문(404, 403, 422 등)을 그대로 돌려주므로 프론트의 `error.response?.status` 처리는 그대로 동작합니다.
- 잘못된 사용자명/저장소명은 `400`, GitHub 연결 실패는 `502`로 응답하며 본문은 `{"message": "..."}`입니다.
- 응답 헤더 `X-Proxy-Cache`의 값은 `HIT`, `MISS`, `REVALIDATED`, `STALE` 중 하나입니다. `X-RateLimit-*`와 `Retry-After`는 GitHub 응답에서 그대로 전달합니다.

## 실행

`src/main/resources/application.yaml`은 토큰을 넣는 로컬 파일이라 `.gitignore` 대상입니다. 처음 받으면 예시 파일을 복사하세요.

```bash
cp src/main/resources/application.yaml.example src/main/resources/application.yaml
# application.yaml의 token: ${GITHUB_TOKEN:} 에서 콜론 뒤에 토큰을 넣거나, 환경 변수로 지정
export GITHUB_TOKEN=ghp_xxx   # 선택. 권한(scope) 없는 토큰이면 충분
./gradlew bootRun             # http://localhost:8080
```

공통 설정(CORS 주소, 캐시 등)을 바꿀 때는 `application.yaml.example`도 같이 수정해서 커밋하세요.

Docker:

```bash
docker build -t github-proxy .
docker run -p 8080:8080 -e GITHUB_TOKEN=ghp_xxx \
  -e CORS_ALLOWED_ORIGINS=https://react-github-visualizer-omega.vercel.app \
  github-proxy
```

### 환경 변수

| 변수 | 기본값 | 설명 |
|---|---|---|
| `GITHUB_TOKEN` | (없음) | GitHub Personal Access Token. 없으면 비인증으로 동작 |
| `CORS_ALLOWED_ORIGINS` | `http://localhost:5173,http://localhost:4173,https://react-github-visualizer-omega.vercel.app` | 쉼표로 구분. `https://*.vercel.app` 같은 패턴 가능 |
| `PORT` | `8080` | 서버 포트 |
| `CACHE_FRESH_TTL` | `60s` | 이 시간 동안은 GitHub에 묻지 않음 |
| `CACHE_MAX_AGE` | `1h` | 캐시 항목 최대 보관 시간 |
| `CACHE_MAX_ENTRIES` | `1000` | 캐시 최대 항목 수 |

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
