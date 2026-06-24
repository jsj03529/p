# 병원 AI 안내·문진 플랫폼 MVP

`Claude.mht` 대화 내용을 바탕으로 만든 가벼운 Java 백엔드 MVP입니다. 병원에서 환자 질문을 먼저 안내하고, 진료 전 초기 문진을 직원 확인용 요약으로 정리해 반복 업무를 줄이는 목적입니다.

현재는 외부 LLM 없이 로컬 샘플 지식베이스를 검색합니다. 나중에 Python LLM 래퍼를 `PY_LLM_URL`로 붙일 수 있습니다.

## 실행

```powershell
.\run.ps1
```

브라우저에서 `http://localhost:7070`을 엽니다.

직원 화면은 `http://localhost:7070/staff.html`에서 봅니다.

포트 변경:

```powershell
.\run.ps1 -Port 8080
```

## 구성

- `src/HanuiKnowledgeServer.java`: Java 17 HTTP 서버, 안내 챗봇 API, 초기 문진 요약 API, 가드레일, 미답변 로그
- `web/index.html`: 환자용 초기 문진 + 안내 챗봇 화면
- `web/staff.html`: 직원용 문진 문서 + 답하지 못한 질문 화면
- `web/styles.css`: UI 스타일
- `web/app.js`: 그래프 렌더링과 챗 API 연동
- `data/unanswered-log.jsonl`: 실행 중 생성되는 미답변 질문 로그
- `docs/python-llm-wrapper-contract.md`: Python LLM 래퍼 연동 계약

## API

- `GET /api/health`
- `GET /api/graph`
- `POST /api/chat`
- `POST /api/intake`
- `GET /api/admin/unanswered`

## 현재 데이터 범위

샘플 데이터는 실제 의료 근거가 아니라 구조 확인용입니다. 실제 런칭 전에는 논문 PMID/KCI, 병원 내부 입원 정책, 법무·개인정보 검토가 반영된 자료로 교체해야 합니다.

`초기 진단` 기능은 제품 안에서 `초기 문진`, `진료 전 정보 수집`, `위험 신호 분류`, `의료진 확인용 요약`으로 표현하는 것이 안전합니다. AI가 병명을 확정하거나 처방·약물 변경을 안내하지 않도록 제한합니다.
