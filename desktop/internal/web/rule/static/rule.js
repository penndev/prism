const $ = (id) => document.getElementById(id);

const state = {
  lang: "zh-CN",
  db: null, // IP 库摘要，null 表示没有库
  editingDb: false,
  areas: [],
  parents: new Map(), // 地区 id → 父节点，取消勾选时要沿着它往上拆开祖先
  geoMode: "global",
  areaIds: new Set(),
  expanded: new Set(),
};

function t(key, params = {}) {
  const text = I18N[state.lang][key] ?? key;
  return text.replace(/\{(\w+)\}/g, (_, k) => params[k] ?? "");
}

async function api(path, { method = "GET", json, body } = {}) {
  const resp = await fetch(path, {
    method,
    headers: json === undefined ? {} : { "content-type": "application/json" },
    body: json === undefined ? body : JSON.stringify(json),
  });
  if (!resp.ok) throw new Error((await resp.text()).trim() || resp.statusText);
  return resp.status === 204 ? null : resp.json();
}

// 写操作排队串行。保存在轮到自己时才读当前勾选，
// 所以排在换库、删库后面的保存不会把旧库的地区写回去。
let queue = Promise.resolve();
function enqueue(task) {
  const run = queue.then(task);
  queue = run.catch(() => {});
  return run;
}

const ruleText = $("ruleText");

// clean 为 true 时服务端会整理规则：去重，去掉被上级域名或更大网段以同样动作覆盖的行。
// 打字时不整理，见 Go 侧 PutConfig。整理结果只在文本还是发出去的那一版时写回，避免覆盖保存期间的新输入。
let saveTimer;
function save(clean) {
  clearTimeout(saveTimer);
  $("saveStatus").textContent = t("status.saving");
  enqueue(async () => {
    const sent = ruleText.value;
    const saved = await api("/rule/api/config" + (clean ? "?clean" : ""), {
      method: "PUT",
      json: { geoMode: state.geoMode, areaIds: state.db ? [...state.areaIds] : [], rules: sent },
    });
    if (ruleText.value !== sent || saved.rules === sent) return;
    const start = ruleText.selectionStart;
    const end = ruleText.selectionEnd;
    ruleText.value = saved.rules;
    if (document.activeElement === ruleText) {
      ruleText.setSelectionRange(Math.min(start, saved.rules.length), Math.min(end, saved.rules.length));
    }
    renderRuleStats();
  }).then(
    () => ($("saveStatus").textContent = t("status.saved")),
    (e) => ($("saveStatus").textContent = e.message),
  );
}

function scheduleSave() {
  clearTimeout(saveTimer);
  saveTimer = setTimeout(() => save(false), 300);
}

// ---- 域名和 IP，同一个输入框 ----

// 和 Go 侧 parseIPLine 一致：IPv4/IPv6 网段，或不带掩码的单个 IP。
function isIP(s) {
  const [addr, bits, extra] = s.split("/");
  if (extra !== undefined) return false;
  let max = 32;
  if (!/^((25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)\.){3}(25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)$/.test(addr)) {
    // 浏览器没有现成的 IPv6 校验，借 URL 解析：不是合法 IPv6 字面量会抛错
    try {
      new URL(`http://[${addr}]`);
    } catch {
      return false;
    }
    max = 128;
  }
  return bits === undefined || (/^(0|[1-9]\d{0,2})$/.test(bits) && Number(bits) <= max);
}

// 逗号前的部分要和 Go 侧解析一致。动作写错时 Go 按代理处理，这里算作格式有误提醒用户。
function renderRuleStats() {
  const n = { domain: 0, ip: 0, proxy: 0, direct: 0, reject: 0, invalid: 0 };
  const actions = { "": "proxy", PROXY: "proxy", DIRECT: "direct", REJECT: "reject" };
  for (const line of ruleText.value.split("\n")) {
    const i = line.indexOf(",");
    const key = (i < 0 ? line : line.slice(0, i)).trim();
    if (!key || key.startsWith("#")) continue;
    const action = actions[i < 0 ? "" : line.slice(i + 1).trim().toUpperCase()];
    const d = key.toLowerCase().replace(/^\./, "");
    const isDomain = d.length <= 253 && /^([a-z0-9_-]{1,63}\.)*[a-z0-9_-]{1,63}\.?$/.test(d);
    // IP 优先：1.1.1.1 也符合域名格式，但要按网段计。
    const kind = isIP(key) ? "ip" : isDomain ? "domain" : "";
    if (!kind || !action) {
      n.invalid++;
      continue;
    }
    n[kind]++;
    n[action]++;
  }
  $("ruleStats").textContent = t("stats", n) + (n.invalid ? t("stats.invalid", n) : "");
}

function appendRules(s) {
  const cur = ruleText.value.trim();
  ruleText.value = cur ? cur + "\n" + s : s;
  $("ruleMsg").textContent = "";
  renderRuleStats();
  save(true);
}

ruleText.addEventListener("input", () => {
  renderRuleStats();
  scheduleSave();
});

ruleText.addEventListener("blur", () => save(true));

$("ruleFetch").addEventListener("click", async (ev) => {
  const url = $("ruleUrl").value.trim();
  if (!url) {
    $("ruleMsg").textContent = t("error.noUrl");
    return;
  }
  ev.target.disabled = true;
  try {
    const res = await api("/rule/api/fetch", { method: "POST", json: { url } });
    appendRules(res.text);
  } catch {
    $("ruleMsg").textContent = t("error.fetch");
  } finally {
    ev.target.disabled = false;
  }
});

$("ruleFile").addEventListener("change", async (ev) => {
  const file = ev.target.files[0];
  ev.target.value = "";
  const s = file ? (await file.text()).trim() : "";
  if (s) appendRules(s);
  else $("ruleMsg").textContent = t("error.emptyFile");
});

// ---- 地域规则 ----

async function loadAreas() {
  state.areas = state.db ? await api("/rule/api/areas") : [];
  state.parents = new Map();
  const walk = (nodes, parent) => {
    for (const n of nodes) {
      state.parents.set(n.id, parent);
      walk(n.children || [], n);
    }
  };
  walk(state.areas, null);
}

function renderTree() {
  const filter = $("areaFilter").value.trim().toLowerCase();
  const matches = (n) =>
    !filter ||
    n.name.toLowerCase().includes(filter) ||
    String(n.id).includes(filter) ||
    (n.children || []).some(matches);

  const build = (n, parentChecked) => {
    if (!matches(n)) return null;
    const children = n.children || [];
    const open = filter ? children.some(matches) : state.expanded.has(n.id);
    const checked = parentChecked || state.areaIds.has(n.id);

    const toggle = document.createElement("button");
    toggle.type = "button";
    toggle.className = "toggle";
    toggle.dataset.toggle = n.id;
    toggle.textContent = open ? "−" : "+";
    toggle.style.visibility = children.length ? "" : "hidden";

    const box = document.createElement("input");
    box.type = "checkbox";
    box.dataset.id = n.id;
    box.checked = checked;
    const name = document.createElement("span");
    name.textContent = n.name;
    const label = document.createElement("label");
    label.append(box, name);

    const row = document.createElement("div");
    row.className = "node-row";
    row.append(toggle, label);
    const el = document.createElement("div");
    el.append(row);
    if (open) {
      const sub = document.createElement("div");
      sub.className = "children";
      sub.append(...children.map((c) => build(c, checked)).filter(Boolean));
      el.append(sub);
    }
    return el;
  };
  $("areaTree").replaceChildren(...state.areas.map((n) => build(n, false)).filter(Boolean));
}

function render() {
  const hasDb = !!state.db;
  $("dbStatus").textContent = hasDb ? t("db.status.ready", state.db) : t("db.status.none");
  $("btnChangeDb").hidden = !hasDb;
  $("btnChangeDb").textContent = t(state.editingDb ? "button.cancel" : "button.replace");
  $("btnDeleteDb").hidden = !hasDb;
  $("dbEditor").hidden = hasDb && !state.editingDb;
  const pickAreas = state.geoMode === "bypass" || state.geoMode === "selected";
  $("areaPicker").hidden = !hasDb || !pickAreas;
  $("geoHint").textContent = t("geo.hint." + state.geoMode);
  for (const input of $("geoModes").querySelectorAll("input")) input.checked = input.value === state.geoMode;
  $("selectedCount").textContent = t("geo.selectedCount", { count: state.areaIds.size });
  renderTree();
}

// 换库或删库。服务端会清空地区勾选，这里同步清空再重新拉地区树。
function updateDb(busyKey, request) {
  $("dbBox").disabled = true;
  $("dbMsg").textContent = t(busyKey);
  return enqueue(async () => {
    state.db = await request();
    state.editingDb = false;
    // 和 replyDBChanged 一致：选中绕过、选中代理清空地区后改回全局代理。
    if (state.geoMode === "bypass" || state.geoMode === "selected") state.geoMode = "global";
    state.areaIds = new Set();
    state.expanded = new Set();
    await loadAreas();
  })
    .then(
      () => ($("dbMsg").textContent = t("db.status.done")),
      (e) => ($("dbMsg").textContent = e.message),
    )
    .finally(() => {
      $("dbBox").disabled = false;
      $("dbUrl").value = "";
      $("dbFile").value = "";
      render();
    });
}

// ---- 事件 ----

$("btnChangeDb").addEventListener("click", () => {
  state.editingDb = !state.editingDb;
  $("dbMsg").textContent = "";
  render();
});

$("btnDeleteDb").addEventListener("click", () => {
  clearTimeout(saveTimer);
  updateDb("db.status.deleting", () => api("/rule/api/db", { method: "DELETE" }));
});

$("btnDownload").addEventListener("click", () => {
  const url = $("dbUrl").value.trim();
  if (!url) {
    $("dbMsg").textContent = t("db.error.noUrl");
    return;
  }
  updateDb("db.status.downloading", () => api("/rule/api/db/download", { method: "POST", json: { url } }));
});

$("dbFile").addEventListener("change", (ev) => {
  const file = ev.target.files[0];
  if (!file) return;
  const body = new FormData();
  body.append("file", file);
  updateDb("db.status.uploading", () => api("/rule/api/db/upload", { method: "POST", body }));
});

$("geoModes").addEventListener("change", (ev) => {
  if (ev.target.name !== "geoMode") return;
  state.geoMode = ev.target.value;
  render();
  scheduleSave();
});

$("areaFilter").addEventListener("input", renderTree);

$("areaTree").addEventListener("click", (ev) => {
  const id = Number(ev.target.dataset.toggle);
  if (!id) return;
  if (!state.expanded.delete(id)) state.expanded.add(id);
  renderTree();
});

$("areaTree").addEventListener("change", (ev) => {
  const id = Number(ev.target.dataset.id);
  const ids = state.areaIds;
  if (ev.target.checked) {
    ids.add(id);
  } else {
    // 勾中父级等于整棵子树都算选中。要排除的节点可能是被某个祖先带上的：
    // 从最上面被勾的祖先开始一路拆开，把路径以外的旁支单独勾回去。
    const path = [];
    for (let p = state.parents.get(id); p; p = state.parents.get(p.id)) path.unshift(p);
    let covered = false;
    for (let i = 0; i < path.length; i++) {
      covered = ids.delete(path[i].id) || covered;
      if (!covered) continue;
      const next = i + 1 < path.length ? path[i + 1].id : id;
      for (const c of path[i].children) if (c.id !== next) ids.add(c.id);
    }
    const siblings = path.length ? path.at(-1).children : state.areas;
    const drop = (n) => {
      ids.delete(n.id);
      (n.children || []).forEach(drop);
    };
    drop(siblings.find((c) => c.id === id));
  }
  render();
  scheduleSave();
});

$("btnSelectAll").addEventListener("click", () => {
  state.areaIds = new Set(state.areas.map((a) => a.id));
  render();
  scheduleSave();
});

// 反选只收「整段都没被勾」的最高节点，每个节点只访问一次。
$("btnInvert").addEventListener("click", () => {
  const out = [];
  // 返回子树里有没有被勾的；有的话把没被勾的子节点收进 out
  const visit = (node) => {
    if (state.areaIds.has(node.id)) return true;
    const free = [];
    let any = false;
    for (const c of node.children || []) {
      if (visit(c)) any = true;
      else free.push(c.id);
    }
    if (any) out.push(...free);
    return any;
  };
  for (const n of state.areas) if (!visit(n)) out.push(n.id);
  state.areaIds = new Set(out);
  render();
  scheduleSave();
});

// ---- 启动 ----

(async function boot() {
  const app = await api("/api/app-config").catch(() => ({}));
  if (I18N[app.language]) state.lang = app.language;
  const media = matchMedia("(prefers-color-scheme: dark)");
  const applyTheme = () => {
    const mode = app.themeMode;
    document.documentElement.dataset.theme =
      mode === "dark" || mode === "light" ? mode : media.matches ? "dark" : "light";
  };
  applyTheme();
  media.addEventListener("change", applyTheme);

  document.documentElement.lang = state.lang;
  for (const el of document.querySelectorAll("[data-i18n]")) el.textContent = t(el.dataset.i18n);
  for (const el of document.querySelectorAll("[data-i18n-placeholder]")) el.placeholder = t(el.dataset.i18nPlaceholder);

  try {
    const [db, cfg] = await Promise.all([api("/rule/api/db"), api("/rule/api/config")]);
    state.db = db;
    state.geoMode = cfg.geoMode;
    state.areaIds = new Set(cfg.areaIds || []);
    ruleText.value = cfg.rules;
    await loadAreas();
    // 默认展开已勾选地区的祖先，打开页面就能看到勾了什么
    for (const id of state.areaIds) {
      for (let p = state.parents.get(id); p; p = state.parents.get(p.id)) state.expanded.add(p.id);
    }
  } catch (e) {
    $("dbMsg").textContent = e.message;
  }
  renderRuleStats();
  render();
})();
