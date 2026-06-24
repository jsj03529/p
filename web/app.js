const state = {
  sessionId: getSessionId()
};

document.addEventListener("DOMContentLoaded", async () => {
  bindEvents();
  await loadHealth();
  if (document.getElementById("unansweredList")) {
    renderSavedIntake();
    renderSavedHits();
    await loadUnanswered();
  }
});

function bindEvents() {
  const chatForm = document.getElementById("chatForm");
  if (chatForm) {
    chatForm.addEventListener("submit", async (event) => {
      event.preventDefault();
      const input = document.getElementById("messageInput");
      const message = input.value.trim();
      if (!message) return;
      input.value = "";
      await ask(message);
    });
  }

  const intakeForm = document.getElementById("intakeForm");
  if (intakeForm) {
    intakeForm.addEventListener("submit", async (event) => {
      event.preventDefault();
      await submitIntake();
    });
  }

  document.querySelectorAll("[data-question]").forEach((button) => {
    button.addEventListener("click", async () => {
      await ask(button.dataset.question);
    });
  });

  const refreshLogs = document.getElementById("refreshLogs");
  if (refreshLogs) {
    refreshLogs.addEventListener("click", loadUnanswered);
  }

  const clearIntake = document.getElementById("clearIntake");
  if (clearIntake) {
    clearIntake.addEventListener("click", () => {
      localStorage.removeItem("hanui-latest-intake");
      renderSavedIntake();
    });
  }
}

async function loadHealth() {
  const status = document.getElementById("serverStatus");
  try {
    const response = await fetch("/api/health");
    const data = await response.json();
    status.textContent = data.mode === "python-wrapper" ? "Python LLM 연결" : "Java 로컬 RAG";
    status.classList.add("online");
  } catch {
    status.textContent = "서버 연결 실패";
  }
}

async function submitIntake() {
  const form = document.getElementById("intakeForm");
  const notice = document.getElementById("intakeNotice");
  const risks = Array.from(form.querySelectorAll('input[name="risks"]:checked')).map((item) => item.value);
  const payload = {
    visitReason: valueOf("visitReason"),
    primarySymptom: valueOf("primarySymptom"),
    duration: valueOf("duration"),
    diagnosisHistory: valueOf("diagnosisHistory"),
    medication: valueOf("medication"),
    supportNeeds: valueOf("supportNeeds"),
    risks
  };

  if (notice) {
    notice.hidden = false;
    notice.textContent = "직원용 요약을 생성하는 중입니다.";
  }
  try {
    const response = await fetch("/api/intake", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(payload)
    });
    const data = await response.json();
    localStorage.setItem("hanui-latest-intake", JSON.stringify({ ...data, savedAt: new Date().toISOString() }));
    if (notice) {
      notice.innerHTML = '직원용 요약이 생성되었습니다. <a href="/staff.html">직원 화면에서 확인</a>';
    }
  } catch {
    if (notice) {
      notice.textContent = "요약 생성에 실패했습니다. Java 서버 상태를 확인해 주세요.";
    }
  }
}

function renderSavedIntake() {
  const summary = document.getElementById("intakeSummary");
  if (!summary) return;
  const saved = localStorage.getItem("hanui-latest-intake");
  if (!saved) {
    summary.innerHTML = '<div class="empty-log">아직 생성된 문진 요약이 없습니다.</div>';
    return;
  }
  try {
    renderIntakeSummary(JSON.parse(saved));
  } catch {
    summary.innerHTML = '<div class="empty-log">저장된 문진 요약을 읽지 못했습니다.</div>';
  }
}

function renderIntakeSummary(data) {
  const summary = document.getElementById("intakeSummary");
  if (!summary) return;
  clear(summary);

  const levelClass = data.riskLevel === "응급 확인 필요"
    ? "danger"
    : data.riskLevel === "우선 확인"
      ? "warning"
      : "normal";

  const level = document.createElement("div");
  level.className = `risk-level ${levelClass}`;
  level.textContent = data.riskLevel;

  const tags = document.createElement("div");
  tags.className = "tag-row";
  (data.tags || []).forEach((tag) => {
    const chip = document.createElement("span");
    chip.className = "tag-chip";
    chip.textContent = tag;
    tags.appendChild(chip);
  });

  const text = document.createElement("pre");
  text.className = "summary-text";
  text.textContent = data.savedAt
    ? `${data.summary || ""}\n\n저장 시각: ${formatTime(data.savedAt)}`
    : data.summary || "";

  const actions = document.createElement("div");
  actions.className = "action-list";
  const title = document.createElement("strong");
  title.textContent = "다음 확인";
  actions.appendChild(title);
  const list = document.createElement("ul");
  (data.nextActions || []).forEach((action) => {
    const item = document.createElement("li");
    item.textContent = action;
    list.appendChild(item);
  });
  actions.appendChild(list);

  summary.append(level, tags, text, actions);
}

async function ask(message) {
  addMessage("user", message);
  const loading = addMessage("assistant loading", "검색 중입니다.");
  try {
    const response = await fetch("/api/chat", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ message, sessionId: state.sessionId })
    });
    const data = await response.json();
    loading.remove();
    addMessage("assistant", data.answer + (data.usedPythonLlm ? "\n\n[Python LLM wrapper]" : ""));
    renderHits(data.hits || []);
    if (!data.answered) {
      await loadUnanswered();
    }
  } catch {
    loading.remove();
    addMessage("assistant", "요청 처리 중 오류가 발생했습니다. Java 서버가 실행 중인지 확인해 주세요.");
  }
}

function addMessage(role, text) {
  const messages = document.getElementById("messages");
  const article = document.createElement("article");
  article.className = `message ${role}`;
  const bubble = document.createElement("div");
  bubble.className = "bubble";
  bubble.textContent = text;
  article.appendChild(bubble);
  messages.appendChild(article);
  messages.scrollTop = messages.scrollHeight;
  return article;
}

function renderHits(hits) {
  localStorage.setItem("hanui-latest-hits", JSON.stringify({ hits, savedAt: new Date().toISOString() }));
  renderHitList(hits);
}

function renderSavedHits() {
  const saved = localStorage.getItem("hanui-latest-hits");
  if (!saved) {
    renderHitList([]);
    return;
  }
  try {
    const data = JSON.parse(saved);
    renderHitList(data.hits || []);
  } catch {
    renderHitList([]);
  }
}

function renderHitList(hits) {
  const list = document.getElementById("hitList");
  if (!list) return;
  clear(list);
  if (!hits.length) {
    const empty = document.createElement("div");
    empty.className = "empty-log";
    empty.textContent = "검색 근거가 없습니다.";
    list.appendChild(empty);
    return;
  }
  hits.forEach((hit) => {
    const item = document.createElement("div");
    item.className = "hit-item";
    const text = document.createElement("div");
    text.textContent = hit.text;
    const meta = document.createElement("div");
    meta.className = "hit-meta";
    meta.textContent = `${hit.citation} · ${hit.document} · score ${hit.score}`;
    item.append(text, meta);
    list.appendChild(item);
  });
}

async function loadUnanswered() {
  const list = document.getElementById("unansweredList");
  if (!list) return;
  try {
    const response = await fetch("/api/admin/unanswered");
    const data = await response.json();
    clear(list);
    const items = data.items || [];
    if (!items.length) {
      const empty = document.createElement("div");
      empty.className = "empty-log";
      empty.textContent = "아직 기록된 미답변 질문이 없습니다.";
      list.appendChild(empty);
      return;
    }
    items.slice().reverse().forEach((item) => {
      const row = document.createElement("div");
      row.className = "log-item";
      const text = document.createElement("div");
      text.textContent = item.question;
      const meta = document.createElement("div");
      meta.className = "log-meta";
      meta.textContent = `${formatTime(item.time)} · ${item.reason}`;
      row.append(text, meta);
      list.appendChild(row);
    });
  } catch {
    clear(list);
    const empty = document.createElement("div");
    empty.className = "empty-log";
    empty.textContent = "로그를 불러오지 못했습니다.";
    list.appendChild(empty);
  }
}

function valueOf(id) {
  return document.getElementById(id).value.trim();
}

function getSessionId() {
  const existing = localStorage.getItem("hanui-session-id");
  if (existing) return existing;
  const id = crypto.randomUUID ? crypto.randomUUID() : `session-${Date.now()}-${Math.random().toString(16).slice(2)}`;
  localStorage.setItem("hanui-session-id", id);
  return id;
}

function clear(element) {
  while (element.firstChild) {
    element.firstChild.remove();
  }
}

function formatTime(value) {
  if (!value) return "";
  try {
    return new Intl.DateTimeFormat("ko-KR", {
      month: "2-digit",
      day: "2-digit",
      hour: "2-digit",
      minute: "2-digit"
    }).format(new Date(value));
  } catch {
    return value;
  }
}
