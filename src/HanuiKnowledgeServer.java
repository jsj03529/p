import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public class HanuiKnowledgeServer {
    private static final int DEFAULT_PORT = 7070;

    public static void main(String[] args) throws IOException {
        int port = resolvePort(args);
        KnowledgeRepository repository = KnowledgeRepository.demo();
        QuestionLogStore logStore = new QuestionLogStore(Path.of("data", "unanswered-log.jsonl"));
        Optional<PythonLlmClient> llmClient = Optional.ofNullable(System.getenv("PY_LLM_URL"))
                .filter(value -> !value.isBlank())
                .map(PythonLlmClient::new);

        ChatService chatService = new ChatService(repository, logStore, llmClient);
        IntakeService intakeService = new IntakeService();
        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);
        server.createContext("/api/health", new HealthHandler(llmClient));
        server.createContext("/api/graph", new GraphHandler(repository));
        server.createContext("/api/chat", new ChatHandler(chatService));
        server.createContext("/api/intake", new IntakeHandler(intakeService));
        server.createContext("/api/admin/unanswered", new UnansweredHandler(logStore));
        server.createContext("/", new StaticFileHandler(Path.of("web")));
        server.setExecutor(null);
        server.start();

        System.out.println("Hanui Knowledge MVP is running");
        System.out.println("Open http://localhost:" + port);
        llmClient.ifPresentOrElse(
                client -> System.out.println("Python LLM wrapper enabled: " + client.url()),
                () -> System.out.println("Python LLM wrapper disabled. Set PY_LLM_URL to enable it.")
        );
    }

    private static int resolvePort(String[] args) {
        if (args.length > 0) {
            return Integer.parseInt(args[0]);
        }
        String fromEnv = System.getenv("PORT");
        if (fromEnv != null && !fromEnv.isBlank()) {
            return Integer.parseInt(fromEnv);
        }
        return DEFAULT_PORT;
    }

    private record Concept(String id, String type, String name, List<String> aliases, String description) {
    }

    private record Edge(String id, String from, String to, String rel, String scope, String summary,
                        List<String> evidenceIds) {
    }

    private record Evidence(String id, String documentId, String title, String refType, String level, String citation,
                            String url) {
    }

    private record SourceDocument(String id, String title, String refId, String url, String summary) {
    }

    private record Chunk(String id, String documentId, String conceptId, String evidenceId, String text,
                         int chunkIndex, int charStart, int charEnd) {
    }

    private record SearchHit(Chunk chunk, Evidence evidence, SourceDocument document, int score) {
    }

    private record ChatResult(String answer, boolean answered, List<SearchHit> hits, boolean usedPythonLlm,
                              List<String> warnings) {
    }

    private record IntakeResult(String summary, String riskLevel, List<String> tags, List<String> nextActions) {
    }

    private static final class KnowledgeRepository {
        private final List<Concept> concepts;
        private final List<Edge> edges;
        private final List<Evidence> evidence;
        private final List<SourceDocument> documents;
        private final List<Chunk> chunks;
        private final Map<String, Concept> conceptById;
        private final Map<String, Evidence> evidenceById;
        private final Map<String, SourceDocument> documentById;

        private KnowledgeRepository(List<Concept> concepts, List<Edge> edges, List<Evidence> evidence,
                                    List<SourceDocument> documents, List<Chunk> chunks) {
            this.concepts = concepts;
            this.edges = edges;
            this.evidence = evidence;
            this.documents = documents;
            this.chunks = chunks;
            this.conceptById = concepts.stream().collect(Collectors.toMap(Concept::id, concept -> concept));
            this.evidenceById = evidence.stream().collect(Collectors.toMap(Evidence::id, item -> item));
            this.documentById = documents.stream().collect(Collectors.toMap(SourceDocument::id, item -> item));
        }

        static KnowledgeRepository demo() {
            List<Concept> concepts = List.of(
                    new Concept("tx_acu", "Treatment", "침치료", List.of("침", "전침", "acupuncture"),
                            "한방 치료법. 본 MVP에서는 일반 기전과 파킨슨병 적용 예시를 연결합니다."),
                    new Concept("tx_herbal", "Treatment", "한약치료", List.of("한약", "처방", "탕약", "herbal"),
                            "처방과 약재 기반 치료. 실제 처방명과 용량은 의료진 검토 콘텐츠에서만 다룹니다."),
                    new Concept("mech_da", "Mechanism", "도파민 신경보호", List.of("도파민", "신경보호"),
                            "도파민성 신경세포 보호와 관련된 설명 축입니다."),
                    new Concept("mech_anti_inflam", "Mechanism", "신경염증 억제", List.of("항염증", "염증", "microglia"),
                            "염증성 사이토카인과 미세아교세포 반응 조절을 설명하는 축입니다."),
                    new Concept("mech_trophic", "Mechanism", "신경영양인자 상향", List.of("BDNF", "GDNF", "신경영양"),
                            "BDNF, GDNF 같은 신경영양인자 경로를 설명하는 축입니다."),
                    new Concept("dz_pd", "Disease", "파킨슨병", List.of("파킨슨", "Parkinson", "PD"),
                            "운동증상과 비운동증상을 포함하는 신경퇴행성 질환입니다."),
                    new Concept("dz_stroke", "Disease", "뇌졸중", List.of("중풍", "stroke"),
                            "향후 전문 도메인 지식을 추가할 질병 노드입니다."),
                    new Concept("sx_gait", "Symptom", "보행장애", List.of("보행", "걷기", "균형"),
                            "파킨슨병 등에서 자주 묻는 운동 증상입니다."),
                    new Concept("sx_brady", "Symptom", "서동", List.of("움직임 느림", "느려짐", "bradykinesia"),
                            "움직임이 느려지는 증상입니다."),
                    new Concept("sx_tremor", "Symptom", "떨림", List.of("진전", "손떨림", "tremor"),
                            "파킨슨병에서 흔히 질문되는 증상입니다."),
                    new Concept("info_admission", "Guide", "입원 안내", List.of("입원", "준비물", "병동", "면회"),
                            "병원 정책 기반으로 관리해야 하는 일반 안내 영역입니다."),
                    new Concept("info_caregiver", "Guide", "간병 안내", List.of("간병", "보호자", "상주"),
                            "간병인과 보호자 관련 운영 안내 영역입니다."),
                    new Concept("info_unknown", "Operation", "미답변 질문", List.of("답변 못한 질문", "unanswered"),
                            "DB에 근거가 없는 질문을 안전하게 기록해 콘텐츠를 보강하는 운영 노드입니다.")
            );

            List<SourceDocument> documents = List.of(
                    new SourceDocument("doc_mht", "Claude.mht 설계 대화 요약", "local:Claude.mht", "",
                            "지식 그래프, kb_chunk, source_document, 가드레일, 미답변 로그 설계가 정리된 대화 파일입니다."),
                    new SourceDocument("doc_pd_demo", "파킨슨병 침치료 근거 샘플", "demo:replace-with-PMID", "",
                            "실제 논문 56편을 넣기 전 구조 확인을 위한 샘플 문서입니다. 실제 런칭 전 PMID/KCI/원문 링크로 교체해야 합니다."),
                    new SourceDocument("doc_hospital_demo", "한방병원 입원 안내 샘플", "demo:hospital-guide", "",
                            "입원, 간병, 준비물, 면회 같은 일반 안내 예시입니다. 병원 내부 최신 정책으로 교체해야 합니다.")
            );

            List<Evidence> evidence = List.of(
                    new Evidence("ev_schema", "doc_mht", "치료법-기전-질병-증상-근거 지식 그래프 설계",
                            "design-note", "설계 근거", "Claude.mht 설계 대화", ""),
                    new Evidence("ev_chunk_tracking", "doc_mht", "source_document와 kb_chunk 원문 추적 설계",
                            "design-note", "설계 근거", "Claude.mht: kb_chunk는 본문 전체가 아니라 조각", ""),
                    new Evidence("ev_guardrail", "doc_mht", "진단·처방 금지 및 담당 의료진 상담 가드레일",
                            "policy-note", "운영 원칙", "Claude.mht: 의료 안내 챗봇 가드레일", ""),
                    new Evidence("ev_pd_acu_demo", "doc_pd_demo", "파킨슨병 침치료 기전 샘플",
                            "literature-placeholder", "실제 근거 입력 필요", "샘플 근거: 실제 논문 정보로 교체 필요", ""),
                    new Evidence("ev_hospital_demo", "doc_hospital_demo", "입원·간병 안내 샘플",
                            "hospital-policy-placeholder", "병원 정책 입력 필요", "샘플 안내: 병원 내부 최신 정책으로 교체 필요", "")
            );

            List<Edge> edges = List.of(
                    new Edge("ed_acu_da", "tx_acu", "mech_da", "acts_via", "general",
                            "침치료의 일반 기전 중 하나로 도파민 신경보호 축을 둡니다.", List.of("ev_pd_acu_demo")),
                    new Edge("ed_acu_inflam", "tx_acu", "mech_anti_inflam", "acts_via", "general",
                            "침치료의 일반 기전 중 하나로 신경염증 억제 축을 둡니다.", List.of("ev_pd_acu_demo")),
                    new Edge("ed_acu_trophic", "tx_acu", "mech_trophic", "acts_via", "general",
                            "침치료의 일반 기전 중 하나로 신경영양인자 상향 축을 둡니다.", List.of("ev_pd_acu_demo")),
                    new Edge("ed_pd_gait", "dz_pd", "sx_gait", "manifests", "PD_specific",
                            "파킨슨병 질문에서 보행장애는 주요 증상 노드로 연결됩니다.", List.of("ev_pd_acu_demo")),
                    new Edge("ed_pd_brady", "dz_pd", "sx_brady", "manifests", "PD_specific",
                            "파킨슨병 질문에서 서동은 주요 증상 노드로 연결됩니다.", List.of("ev_pd_acu_demo")),
                    new Edge("ed_acu_pd", "tx_acu", "dz_pd", "treats", "PD_specific",
                            "침치료와 파킨슨병의 연결은 실제 논문 근거가 입력된 뒤 표시해야 합니다.", List.of("ev_pd_acu_demo")),
                    new Edge("ed_acu_gait", "tx_acu", "sx_gait", "relieves", "PD_specific",
                            "침치료와 보행장애 연결은 근거 기반 설명의 후보입니다.", List.of("ev_pd_acu_demo")),
                    new Edge("ed_chunk_source", "info_unknown", "info_admission", "supported_by", "operation",
                            "검색 조각은 source_document로 원문과 위치를 추적합니다.", List.of("ev_chunk_tracking")),
                    new Edge("ed_guardrail", "info_unknown", "info_caregiver", "supported_by", "operation",
                            "DB 밖 질문은 안전하게 기록하고 담당 부서 상담으로 안내합니다.", List.of("ev_guardrail"))
            );

            List<Chunk> chunks = List.of(
                    new Chunk("ch_schema_1", "doc_mht", "tx_acu", "ev_schema",
                            "지식 그래프의 핵심 노드는 치료법(Treatment), 기전(Mechanism), 질병(Disease), 증상(Symptom), 근거(Evidence)입니다. 관계는 acts_via, treats, relieves, manifests, mechanism_active_in, supported_by 같은 방향성 엣지로 연결합니다.",
                            0, 0, 174),
                    new Chunk("ch_schema_2", "doc_mht", "info_unknown", "ev_chunk_tracking",
                            "kb_chunk는 본문 전체가 아니라 잘라 저장한 검색용 조각입니다. 각 chunk는 source_document의 document_id, chunk_index, char_start, char_end를 저장해 원문 위치를 추적합니다.",
                            1, 175, 320),
                    new Chunk("ch_pd_acu_1", "doc_pd_demo", "dz_pd", "ev_pd_acu_demo",
                            "파킨슨병 침치료 질문은 질병 특이 지식(PD_specific)으로 다룹니다. 침치료, 파킨슨병, 보행장애, 서동, 떨림, 도파민 신경보호, 신경염증 억제 같은 노드를 함께 탐색합니다.",
                            0, 0, 129),
                    new Chunk("ch_pd_acu_2", "doc_pd_demo", "tx_acu", "ev_pd_acu_demo",
                            "침치료의 일반 기전은 도파민 신경보호, 신경영양인자 상향, 신경염증 억제처럼 질병 비특이적으로 정의하고, 파킨슨병에서는 scope=PD_specific 엣지로 재사용합니다.",
                            1, 130, 268),
                    new Chunk("ch_hospital_1", "doc_hospital_demo", "info_admission", "ev_hospital_demo",
                            "입원 안내 질문은 진단이나 처방이 아니라 원무, 병동, 준비물, 면회, 비용, 서류 같은 병원 운영 정보로 답합니다. 실제 답변 내용은 병원 내부 최신 정책으로 교체해야 합니다.",
                            0, 0, 148),
                    new Chunk("ch_hospital_2", "doc_hospital_demo", "info_caregiver", "ev_hospital_demo",
                            "간병, 보호자 상주, 면회 같은 질문은 병동 정책에 따라 안내해야 합니다. 정책이 DB에 없으면 저장하지 않은 민감정보를 제거한 뒤 미답변 질문으로 기록하고 담당 부서 상담을 안내합니다.",
                            1, 149, 309),
                    new Chunk("ch_guardrail_1", "doc_mht", "info_unknown", "ev_guardrail",
                            "챗봇은 개별 진단, 처방, 약명이나 용량 변경, 개인별 치료 적합성 판정을 하지 않습니다. 모든 답변은 일반 정보이며 담당 의료진 상담과 응급 시 119 안내를 포함해야 합니다.",
                            2, 321, 470),
                    new Chunk("ch_unknown_1", "doc_mht", "info_unknown", "ev_guardrail",
                            "답변 못 한 질문은 민감정보 필터를 거친 뒤 unanswered log로 저장합니다. 의료진이나 관리자가 자주 나온 질문을 검토하고 지식베이스 콘텐츠로 보강합니다.",
                            3, 471, 590)
            );

            return new KnowledgeRepository(concepts, edges, evidence, documents, chunks);
        }

        List<SearchHit> search(String question) {
            String normalized = normalize(question);
            Set<String> tokens = tokens(normalized);
            Map<String, Integer> conceptScores = scoreConcepts(normalized, tokens);

            return chunks.stream()
                    .map(chunk -> {
                        int score = scoreChunk(chunk, normalized, tokens, conceptScores);
                        Evidence ev = evidenceById.get(chunk.evidenceId());
                        SourceDocument doc = documentById.get(chunk.documentId());
                        return new SearchHit(chunk, ev, doc, score);
                    })
                    .filter(hit -> hit.score() > 0)
                    .sorted(Comparator.comparingInt(SearchHit::score).reversed())
                    .limit(4)
                    .toList();
        }

        List<Concept> detectConcepts(String question) {
            String normalized = normalize(question);
            return concepts.stream()
                    .filter(concept -> containsAny(normalized, termsFor(concept)))
                    .limit(6)
                    .toList();
        }

        String graphJson() {
            String conceptsJson = concepts.stream()
                    .map(concept -> "{" +
                            field("id", concept.id()) + "," +
                            field("type", concept.type()) + "," +
                            field("name", concept.name()) + "," +
                            field("description", concept.description()) +
                            "}")
                    .collect(Collectors.joining(","));
            String edgesJson = edges.stream()
                    .map(edge -> "{" +
                            field("id", edge.id()) + "," +
                            field("from", edge.from()) + "," +
                            field("to", edge.to()) + "," +
                            field("rel", edge.rel()) + "," +
                            field("scope", edge.scope()) + "," +
                            field("summary", edge.summary()) +
                            "}")
                    .collect(Collectors.joining(","));
            String evidenceJson = evidence.stream()
                    .map(item -> "{" +
                            field("id", item.id()) + "," +
                            field("documentId", item.documentId()) + "," +
                            field("title", item.title()) + "," +
                            field("level", item.level()) + "," +
                            field("citation", item.citation()) +
                            "}")
                    .collect(Collectors.joining(","));
            String documentsJson = documents.stream()
                    .map(doc -> "{" +
                            field("id", doc.id()) + "," +
                            field("title", doc.title()) + "," +
                            field("refId", doc.refId()) + "," +
                            field("summary", doc.summary()) +
                            "}")
                    .collect(Collectors.joining(","));
            return "{" +
                    "\"concepts\":[" + conceptsJson + "]," +
                    "\"edges\":[" + edgesJson + "]," +
                    "\"evidence\":[" + evidenceJson + "]," +
                    "\"documents\":[" + documentsJson + "]" +
                    "}";
        }

        private Map<String, Integer> scoreConcepts(String normalized, Set<String> tokens) {
            Map<String, Integer> scores = new LinkedHashMap<>();
            for (Concept concept : concepts) {
                int score = 0;
                for (String term : termsFor(concept)) {
                    String normalizedTerm = normalize(term);
                    if (!normalizedTerm.isBlank() && normalized.contains(normalizedTerm)) {
                        score += 8;
                    }
                    if (tokens.contains(normalizedTerm)) {
                        score += 3;
                    }
                }
                if (score > 0) {
                    scores.put(concept.id(), score);
                }
            }
            return scores;
        }

        private int scoreChunk(Chunk chunk, String normalized, Set<String> tokens, Map<String, Integer> conceptScores) {
            String chunkText = normalize(chunk.text());
            int score = conceptScores.getOrDefault(chunk.conceptId(), 0);
            Evidence ev = evidenceById.get(chunk.evidenceId());
            if (ev != null && normalize(ev.title()).contains(anyJoined(tokens))) {
                score += 2;
            }
            for (String token : tokens) {
                if (token.length() >= 2 && chunkText.contains(token)) {
                    score += 3;
                }
            }
            if (normalized.contains("기전") || normalized.contains("왜")) {
                if (chunkText.contains("기전") || chunkText.contains("도파민") || chunkText.contains("염증")) {
                    score += 4;
                }
            }
            if (normalized.contains("입원") || normalized.contains("간병") || normalized.contains("면회") || normalized.contains("준비")) {
                if (chunkText.contains("입원") || chunkText.contains("간병") || chunkText.contains("병동")) {
                    score += 7;
                }
            }
            return score;
        }

        private List<String> termsFor(Concept concept) {
            List<String> terms = new ArrayList<>();
            terms.add(concept.name());
            terms.addAll(concept.aliases());
            return terms;
        }
    }

    private static final class ChatService {
        private final KnowledgeRepository repository;
        private final QuestionLogStore logStore;
        private final Optional<PythonLlmClient> llmClient;

        ChatService(KnowledgeRepository repository, QuestionLogStore logStore, Optional<PythonLlmClient> llmClient) {
            this.repository = repository;
            this.logStore = logStore;
            this.llmClient = llmClient;
        }

        ChatResult answer(String question, String sessionId) {
            String trimmed = question == null ? "" : question.trim();
            if (trimmed.isBlank()) {
                return new ChatResult("질문을 입력해 주세요.", false, List.of(), false, List.of());
            }

            if (looksEmergency(trimmed)) {
                String answer = "응급 가능성이 있는 표현이 포함되어 있습니다.\n\n" +
                        "갑작스러운 의식저하, 흉통, 호흡곤란, 심한 마비, 자해 위험 등은 챗봇으로 판단하지 말고 즉시 119 또는 가까운 응급실에 연락해 주세요.";
                return new ChatResult(answer, true, List.of(), false, List.of("emergency"));
            }

            List<SearchHit> hits = repository.search(trimmed);
            boolean answered = !hits.isEmpty() && hits.get(0).score() >= 4;
            List<String> warnings = safetyWarnings(trimmed);

            if (!answered) {
                logStore.append(trimmed, sessionId, "NO_KB_MATCH");
                String fallback = "현재 지식베이스에서 근거가 충분한 답을 찾지 못했습니다.\n\n" +
                        "이 질문은 민감정보를 제거한 형태로 미답변 목록에 기록해 콘텐츠 보강 후보로 남겼습니다. " +
                        "입원, 비용, 간병, 치료 판단처럼 실제 정책이나 개인 상태가 필요한 내용은 담당 의료진 또는 원무과에 확인해 주세요.";
                return new ChatResult(fallback, false, hits, false, warnings);
            }

            if (llmClient.isPresent()) {
                try {
                    Optional<String> generated = llmClient.get().generate(trimmed, hits, warnings);
                    if (generated.isPresent()) {
                        return new ChatResult(ensureSafetyEnding(generated.get()), true, hits, true, warnings);
                    }
                } catch (Exception ignored) {
                    warnings = new ArrayList<>(warnings);
                    warnings.add("python_llm_fallback");
                }
            }

            String localAnswer = buildLocalAnswer(trimmed, hits, warnings);
            return new ChatResult(localAnswer, true, hits, false, warnings);
        }

        private String buildLocalAnswer(String question, List<SearchHit> hits, List<String> warnings) {
            List<Concept> detected = repository.detectConcepts(question);
            String conceptLine = detected.isEmpty()
                    ? "질문에서 명확한 도메인 노드는 아직 좁히지 못했습니다."
                    : "탐지된 노드: " + detected.stream()
                    .map(concept -> concept.name() + "(" + concept.type() + ")")
                    .collect(Collectors.joining(", "));

            String context = hits.stream()
                    .map(hit -> "- " + hit.chunk().text())
                    .collect(Collectors.joining("\n"));

            String sources = hits.stream()
                    .map(hit -> "- " + hit.evidence().citation() + " / " + hit.document().title() +
                            " / chunk " + hit.chunk().chunkIndex())
                    .distinct()
                    .collect(Collectors.joining("\n"));

            StringBuilder builder = new StringBuilder();
            builder.append(conceptLine).append("\n\n");
            builder.append("지식베이스 기준 답변:\n");
            builder.append(context).append("\n\n");
            if (!warnings.isEmpty()) {
                builder.append("안전 제한:\n");
                builder.append("- 이 질문은 개인별 진단·처방·용량 판단으로 확장될 수 있어 일반 정보 범위에서만 답합니다.\n\n");
            }
            builder.append("출처/근거:\n").append(sources);
            return ensureSafetyEnding(builder.toString());
        }

        private static String ensureSafetyEnding(String answer) {
            String safety = "\n\n이 답변은 진단이나 처방이 아닌 일반 안내입니다. 개인 상태에 따른 판단은 담당 의료진과 상담해 주세요.";
            if (answer.contains("진단이나 처방이 아닌 일반 안내")) {
                return answer;
            }
            return answer + safety;
        }

        private static boolean looksEmergency(String question) {
            String normalized = normalize(question);
            return containsAny(normalized, List.of("응급", "119", "호흡곤란", "흉통", "의식저하", "자살", "자해", "쓰러", "마비가 갑자기"));
        }

        private static List<String> safetyWarnings(String question) {
            String normalized = normalize(question);
            List<String> warnings = new ArrayList<>();
            if (containsAny(normalized, List.of("진단", "처방", "용량", "복용", "먹어도", "줄여", "늘려", "나에게", "맞나요", "치료가 맞"))) {
                warnings.add("medical_judgment");
            }
            return warnings;
        }
    }

    private static final class IntakeService {
        IntakeResult summarize(Map<String, String> values, List<String> risks) {
            String visitReason = value(values, "visitReason", "방문 목적 미입력");
            String symptom = value(values, "primarySymptom", "주요 증상 미입력");
            String duration = value(values, "duration", "기간 미입력");
            String diagnosisHistory = value(values, "diagnosisHistory", "기존 진단 정보 미입력");
            String medication = value(values, "medication", "복용약 정보 미입력");
            String supportNeeds = value(values, "supportNeeds", "요청 사항 미입력");

            List<String> tags = new ArrayList<>();
            tags.add(visitReason);
            addIfContains(tags, symptom, "보행", "보행장애");
            addIfContains(tags, symptom, "떨림", "떨림");
            addIfContains(tags, symptom, "파킨슨", "파킨슨");
            addIfContains(tags, symptom, "통증", "통증");
            addIfContains(tags, supportNeeds, "입원", "입원상담");
            addIfContains(tags, supportNeeds, "간병", "간병상담");
            if (tags.size() == 1) {
                tags.add("일반문진");
            }

            String joinedRisks = String.join(" ", risks) + " " + symptom + " " + supportNeeds;
            String normalized = normalize(joinedRisks);
            boolean emergency = containsAny(normalized, List.of("갑작스러운 마비", "호흡곤란", "흉통", "의식저하", "실신", "자해", "응급"));
            boolean priority = emergency || containsAny(normalized, List.of("낙상", "삼킴", "연하", "심한 통증", "고열", "악화"));

            String riskLevel = emergency ? "응급 확인 필요" : priority ? "우선 확인" : "일반";
            List<String> nextActions = new ArrayList<>();
            if (emergency) {
                nextActions.add("챗봇 답변보다 119/응급실/병원 연락을 먼저 안내");
                nextActions.add("직원이 즉시 의료진에게 문진 내용을 전달");
            } else if (priority) {
                nextActions.add("접수 전 의료진 또는 책임 직원이 먼저 확인");
                nextActions.add("낙상·삼킴·급격한 악화 여부를 추가 질문");
            } else {
                nextActions.add("일반 접수/예약 안내 후 진료 전 문진으로 전달");
            }
            if (containsAny(normalize(supportNeeds + " " + visitReason), List.of("입원", "간병", "면회", "준비물"))) {
                nextActions.add("원무/병동 안내 콘텐츠로 연결");
            }
            if (containsAny(normalize(medication), List.of("있", "복용", "약", "레보도파", "혈압", "당뇨"))) {
                nextActions.add("복용약은 변경 안내 금지, 의료진 확인 항목으로 표시");
            }

            String summary = "방문 목적: " + visitReason + "\n" +
                    "주요 증상: " + symptom + "\n" +
                    "증상 기간/양상: " + duration + "\n" +
                    "기존 진단/치료력: " + diagnosisHistory + "\n" +
                    "복용약/주의사항: " + medication + "\n" +
                    "환자 요청: " + supportNeeds + "\n\n" +
                    "직원 메모: 이 내용은 진단이 아니라 진료 전 정보 정리입니다. 의료진 확인 전에는 병명 판단, 처방, 약물 조정 안내를 하지 않습니다.";

            return new IntakeResult(summary, riskLevel, dedupe(tags), nextActions);
        }

        private static String value(Map<String, String> values, String key, String fallback) {
            String value = values.getOrDefault(key, "").trim();
            return value.isBlank() ? fallback : value;
        }

        private static void addIfContains(List<String> tags, String text, String needle, String tag) {
            if (normalize(text).contains(normalize(needle))) {
                tags.add(tag);
            }
        }

        private static List<String> dedupe(List<String> values) {
            return new ArrayList<>(new LinkedHashSet<>(values));
        }
    }

    private static final class PythonLlmClient {
        private final String url;
        private final HttpClient httpClient = HttpClient.newHttpClient();

        PythonLlmClient(String url) {
            this.url = url;
        }

        String url() {
            return url;
        }

        Optional<String> generate(String question, List<SearchHit> hits, List<String> warnings) throws IOException, InterruptedException {
            String context = hits.stream()
                    .map(hit -> "{" +
                            field("chunk_id", hit.chunk().id()) + "," +
                            field("text", hit.chunk().text()) + "," +
                            field("citation", hit.evidence().citation()) + "," +
                            field("document_id", hit.document().id()) +
                            "}")
                    .collect(Collectors.joining(","));
            String guardrails = warnings.stream().map(HanuiKnowledgeServer::quote).collect(Collectors.joining(","));
            String body = "{" +
                    field("question", question) + "," +
                    "\"context\":[" + context + "]," +
                    "\"guardrails\":[\"no_diagnosis\",\"no_prescription\",\"cite_sources\",\"recommend_clinician\"" +
                    (guardrails.isBlank() ? "" : "," + guardrails) + "]" +
                    "}";
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .header("Content-Type", "application/json; charset=utf-8")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                return extractString(response.body(), "answer");
            }
            return Optional.empty();
        }
    }

    private static final class QuestionLogStore {
        private static final Pattern PHONE = Pattern.compile("\\b(01[016789])-?\\d{3,4}-?\\d{4}\\b");
        private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
        private static final Pattern LONG_NUMBER = Pattern.compile("\\b\\d{6,}\\b");
        private final Path file;

        QuestionLogStore(Path file) {
            this.file = file;
        }

        void append(String question, String sessionId, String reason) {
            try {
                Files.createDirectories(file.getParent());
                String safeQuestion = sanitize(question);
                String safeSession = sessionId == null || sessionId.isBlank() ? "anonymous" : sanitize(sessionId);
                String line = "{" +
                        field("time", Instant.now().toString()) + "," +
                        field("sessionId", safeSession) + "," +
                        field("reason", reason) + "," +
                        field("question", safeQuestion) +
                        "}\n";
                Files.writeString(file, line, StandardCharsets.UTF_8,
                        Files.exists(file)
                                ? java.nio.file.StandardOpenOption.APPEND
                                : java.nio.file.StandardOpenOption.CREATE);
            } catch (IOException ignored) {
            }
        }

        String listJson() {
            if (!Files.exists(file)) {
                return "{\"items\":[]}";
            }
            try {
                List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
                int from = Math.max(0, lines.size() - 200);
                String items = lines.subList(from, lines.size()).stream()
                        .filter(line -> line.trim().startsWith("{"))
                        .collect(Collectors.joining(","));
                return "{\"items\":[" + items + "]}";
            } catch (IOException e) {
                return "{\"items\":[]}";
            }
        }

        private static String sanitize(String value) {
            String sanitized = PHONE.matcher(value).replaceAll("[전화번호]");
            sanitized = EMAIL.matcher(sanitized).replaceAll("[이메일]");
            sanitized = LONG_NUMBER.matcher(sanitized).replaceAll("[긴숫자]");
            return sanitized;
        }
    }

    private static final class HealthHandler implements HttpHandler {
        private final Optional<PythonLlmClient> llmClient;

        HealthHandler(Optional<PythonLlmClient> llmClient) {
            this.llmClient = llmClient;
        }

        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleCors(exchange)) {
                return;
            }
            String mode = llmClient.isPresent() ? "python-wrapper" : "local-rag";
            sendJson(exchange, 200, "{" + field("status", "ok") + "," + field("mode", mode) + "}");
        }
    }

    private static final class GraphHandler implements HttpHandler {
        private final KnowledgeRepository repository;

        GraphHandler(KnowledgeRepository repository) {
            this.repository = repository;
        }

        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleCors(exchange)) {
                return;
            }
            sendJson(exchange, 200, repository.graphJson());
        }
    }

    private static final class ChatHandler implements HttpHandler {
        private final ChatService chatService;

        ChatHandler(ChatService chatService) {
            this.chatService = chatService;
        }

        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleCors(exchange)) {
                return;
            }
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendJson(exchange, 405, "{\"error\":\"POST only\"}");
                return;
            }
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String message = extractString(body, "message").orElse("");
            String sessionId = extractString(body, "sessionId").orElse("");
            ChatResult result = chatService.answer(message, sessionId);
            String hitsJson = result.hits().stream()
                    .map(hit -> "{" +
                            field("chunkId", hit.chunk().id()) + "," +
                            field("text", hit.chunk().text()) + "," +
                            field("document", hit.document().title()) + "," +
                            field("citation", hit.evidence().citation()) + "," +
                            "\"score\":" + hit.score() +
                            "}")
                    .collect(Collectors.joining(","));
            String warnings = result.warnings().stream().map(HanuiKnowledgeServer::quote).collect(Collectors.joining(","));
            String json = "{" +
                    field("answer", result.answer()) + "," +
                    "\"answered\":" + result.answered() + "," +
                    "\"usedPythonLlm\":" + result.usedPythonLlm() + "," +
                    "\"warnings\":[" + warnings + "]," +
                    "\"hits\":[" + hitsJson + "]" +
                    "}";
            sendJson(exchange, 200, json);
        }
    }

    private static final class IntakeHandler implements HttpHandler {
        private final IntakeService intakeService;

        IntakeHandler(IntakeService intakeService) {
            this.intakeService = intakeService;
        }

        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleCors(exchange)) {
                return;
            }
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendJson(exchange, 405, "{\"error\":\"POST only\"}");
                return;
            }
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            Map<String, String> values = new LinkedHashMap<>();
            for (String key : List.of("visitReason", "primarySymptom", "duration", "diagnosisHistory", "medication", "supportNeeds")) {
                values.put(key, extractString(body, key).orElse(""));
            }
            List<String> risks = extractStringArray(body, "risks");
            IntakeResult result = intakeService.summarize(values, risks);
            String tags = result.tags().stream().map(HanuiKnowledgeServer::quote).collect(Collectors.joining(","));
            String nextActions = result.nextActions().stream().map(HanuiKnowledgeServer::quote).collect(Collectors.joining(","));
            String json = "{" +
                    field("summary", result.summary()) + "," +
                    field("riskLevel", result.riskLevel()) + "," +
                    "\"tags\":[" + tags + "]," +
                    "\"nextActions\":[" + nextActions + "]" +
                    "}";
            sendJson(exchange, 200, json);
        }
    }

    private static final class UnansweredHandler implements HttpHandler {
        private final QuestionLogStore logStore;

        UnansweredHandler(QuestionLogStore logStore) {
            this.logStore = logStore;
        }

        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleCors(exchange)) {
                return;
            }
            sendJson(exchange, 200, logStore.listJson());
        }
    }

    private static final class StaticFileHandler implements HttpHandler {
        private final Path root;

        StaticFileHandler(Path root) {
            this.root = root.toAbsolutePath().normalize();
        }

        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleCors(exchange)) {
                return;
            }
            String requestedPath = exchange.getRequestURI().getPath();
            if (requestedPath.startsWith("/api/")) {
                sendJson(exchange, 404, "{\"error\":\"not found\"}");
                return;
            }
            if ("/".equals(requestedPath)) {
                requestedPath = "/index.html";
            }
            Path file = root.resolve(requestedPath.substring(1)).normalize();
            if (!file.startsWith(root) || !Files.exists(file) || Files.isDirectory(file)) {
                sendText(exchange, 404, "Not found", "text/plain; charset=utf-8");
                return;
            }
            byte[] bytes = Files.readAllBytes(file);
            sendBytes(exchange, 200, bytes, contentType(file));
        }
    }

    private static boolean handleCors(HttpExchange exchange) throws IOException {
        Headers headers = exchange.getResponseHeaders();
        headers.set("Access-Control-Allow-Origin", "*");
        headers.set("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
        headers.set("Access-Control-Allow-Headers", "Content-Type");
        if ("OPTIONS".equalsIgnoreCase(exchange.getRequestMethod())) {
            exchange.sendResponseHeaders(204, -1);
            return true;
        }
        return false;
    }

    private static void sendJson(HttpExchange exchange, int status, String json) throws IOException {
        sendText(exchange, status, json, "application/json; charset=utf-8");
    }

    private static void sendText(HttpExchange exchange, int status, String text, String contentType) throws IOException {
        sendBytes(exchange, status, text.getBytes(StandardCharsets.UTF_8), contentType);
    }

    private static void sendBytes(HttpExchange exchange, int status, byte[] bytes, String contentType) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream stream = exchange.getResponseBody()) {
            stream.write(bytes);
        }
    }

    private static String contentType(Path file) {
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".html")) {
            return "text/html; charset=utf-8";
        }
        if (name.endsWith(".css")) {
            return "text/css; charset=utf-8";
        }
        if (name.endsWith(".js")) {
            return "text/javascript; charset=utf-8";
        }
        if (name.endsWith(".svg")) {
            return "image/svg+xml";
        }
        return "application/octet-stream";
    }

    private static Optional<String> extractString(String json, String key) {
        Pattern pattern = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*\"((?:\\\\.|[^\"])*)\"");
        Matcher matcher = pattern.matcher(json);
        if (!matcher.find()) {
            return Optional.empty();
        }
        return Optional.of(unescapeJson(matcher.group(1)));
    }

    private static List<String> extractStringArray(String json, String key) {
        Pattern arrayPattern = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*\\[(.*?)\\]", Pattern.DOTALL);
        Matcher arrayMatcher = arrayPattern.matcher(json);
        if (!arrayMatcher.find()) {
            return List.of();
        }
        Pattern itemPattern = Pattern.compile("\"((?:\\\\.|[^\"])*)\"");
        Matcher itemMatcher = itemPattern.matcher(arrayMatcher.group(1));
        List<String> items = new ArrayList<>();
        while (itemMatcher.find()) {
            items.add(unescapeJson(itemMatcher.group(1)));
        }
        return items;
    }

    private static String unescapeJson(String value) {
        StringBuilder builder = new StringBuilder();
        boolean escaping = false;
        for (int i = 0; i < value.length(); i++) {
            char current = value.charAt(i);
            if (escaping) {
                switch (current) {
                    case '"' -> builder.append('"');
                    case '\\' -> builder.append('\\');
                    case '/' -> builder.append('/');
                    case 'b' -> builder.append('\b');
                    case 'f' -> builder.append('\f');
                    case 'n' -> builder.append('\n');
                    case 'r' -> builder.append('\r');
                    case 't' -> builder.append('\t');
                    case 'u' -> {
                        if (i + 4 < value.length()) {
                            builder.append((char) Integer.parseInt(value.substring(i + 1, i + 5), 16));
                            i += 4;
                        }
                    }
                    default -> builder.append(current);
                }
                escaping = false;
            } else if (current == '\\') {
                escaping = true;
            } else {
                builder.append(current);
            }
        }
        return builder.toString();
    }

    private static String field(String name, String value) {
        return quote(name) + ":" + quote(value);
    }

    private static String quote(String value) {
        return "\"" + json(value) + "\"";
    }

    private static String json(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char current = value.charAt(i);
            switch (current) {
                case '"' -> builder.append("\\\"");
                case '\\' -> builder.append("\\\\");
                case '\n' -> builder.append("\\n");
                case '\r' -> builder.append("\\r");
                case '\t' -> builder.append("\\t");
                default -> {
                    if (current < 0x20) {
                        builder.append(String.format("\\u%04x", (int) current));
                    } else {
                        builder.append(current);
                    }
                }
            }
        }
        return builder.toString();
    }

    private static String normalize(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").trim();
    }

    private static Set<String> tokens(String normalized) {
        String[] raw = normalized.split("[^\\p{IsAlphabetic}\\p{IsDigit}가-힣]+");
        Set<String> tokens = new LinkedHashSet<>();
        for (String token : raw) {
            if (token.length() >= 2) {
                tokens.add(token);
            }
        }
        return tokens;
    }

    private static boolean containsAny(String normalized, List<String> terms) {
        for (String term : terms) {
            String normalizedTerm = normalize(term);
            if (!normalizedTerm.isBlank() && normalized.contains(normalizedTerm)) {
                return true;
            }
        }
        return false;
    }

    private static String anyJoined(Set<String> tokens) {
        return tokens.stream().findFirst().orElse("");
    }
}
