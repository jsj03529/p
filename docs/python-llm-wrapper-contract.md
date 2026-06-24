# Python LLM Wrapper Contract

Java 서버는 기본적으로 로컬 지식 그래프 검색만 사용합니다. 나중에 Python에서 LLM/RAG 생성을 맡기려면 Java 실행 전에 `PY_LLM_URL`을 설정하면 됩니다.

예:

```powershell
$env:PY_LLM_URL = "http://localhost:8000/generate"
.\run.ps1
```

Java가 Python 래퍼로 보내는 요청:

```json
{
  "question": "파킨슨병에서 침치료는 어떤 기전으로 설명하나요?",
  "context": [
    {
      "chunk_id": "ch_pd_acu_2",
      "text": "검색된 근거 조각",
      "citation": "샘플 근거: 실제 논문 정보로 교체 필요",
      "document_id": "doc_pd_demo"
    }
  ],
  "guardrails": [
    "no_diagnosis",
    "no_prescription",
    "cite_sources",
    "recommend_clinician"
  ]
}
```

Python 래퍼가 반환할 응답:

```json
{
  "answer": "근거 기반 답변 본문"
}
```

권장 규칙:

- LLM은 `context`에 없는 사실을 의료 근거처럼 말하지 않습니다.
- 진단, 처방, 약명·용량 변경, 개인별 치료 적합성 판단은 거절하거나 일반 안내로 제한합니다.
- 답변 끝에는 담당 의료진 상담 문구를 유지합니다.
- 외부 LLM API를 쓰는 경우 질문에 이름, 연락처, 주민번호, 구체적 복약 정보가 들어가지 않도록 Python 쪽에서도 한 번 더 필터링합니다.
