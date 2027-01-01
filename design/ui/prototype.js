// 数艺工坊 design prototype: renders the console's window and its six views from sample data.
// Glyph paths are the ones Icons.java draws (20 x 20 grid, strokes). Nothing here talks to a backend;
// the controls above the window only switch the sample state, the theme and the window width.

const GLYPHS = {
  overview: "M10 3.2a6.8 6.8 0 1 0 0.01 0Z M10 7.6a2.4 2.4 0 1 0 0.01 0Z M10 3.2v2.2",
  jobs: "M4.2 4.2h11.6v11.6H4.2Z M8.4 7.6l4.2 2.4-4.2 2.4Z",
  pipelines: "M2.8 4.6h5v3.4h-5Z M12.2 12h5v3.4h-5Z M7.8 6.3h2.4a1.6 1.6 0 0 1 1.6 1.6v4.1 M12.2 6.3h5",
  monitor: "M3.4 13.8a6.6 6.6 0 1 1 13.2 0 M10 13.8l3.2-3.6 M3.4 13.8h1.8 M14.8 13.8h1.8",
  activity: "M2.6 10h3.6l2-5.2 3.8 10.4 2-5.2h3.4",
  settings: "M3.5 6h13 M3.5 14h13 M7.5 3.8v4.4 M12.5 11.8v4.4",
  refresh: "M15.6 8.2A6 6 0 1 0 16 11.6 M16 4.2v4h-4",
  folder: "M3 6h5l1.6 1.8H17v7.6H3Z",
  trash: "M4.8 6.4h10.4 M8 6.4V4.4h4v2 M6.4 6.4l0.8 9.2h5.6l0.8-9.2",
  engine: "M10 2.8l6.2 3.6v7.2L10 17.2l-6.2-3.6V6.4Z M3.8 6.4L10 10l6.2-3.6 M10 10v7.2",
  airflow: "M10 10C10 6.6 11.4 3.4 14.6 3.4 14.6 6.6 12.8 9 10 10Z M10 10C13.4 10 16.6 11.4 16.6 14.6 13.4 14.6 11 12.8 10 10Z M10 10C10 13.4 8.6 16.6 5.4 16.6 5.4 13.4 7.2 11 10 10Z M10 10C6.6 10 3.4 8.6 3.4 5.4 6.6 5.4 9 7.2 10 10Z",
  clock: "M10 3.4a6.6 6.6 0 1 0 0.01 0Z M10 6.4v3.8l2.6 1.6",
  manual: "M5.4 3.6l9 5.8-3.8 1 2.4 4.6-1.8 0.9-2.4-4.6-2.8 2.7Z",
  play: "M7 5l8 5-8 5Z",
  info: "M10 3.4a6.6 6.6 0 1 0 0.01 0Z M10 9.2v4.4 M10 6.6v0.2",
  check: "M5 10.4l3.2 3.2L15 6.8",
  cross: "M6.2 6.2l7.6 7.6 M13.8 6.2l-7.6 7.6",
  warning: "M10 3.6l7 12.4H3Z M10 8v3.8 M10 13.8v0.2",
  pulse: "M2.6 11h3l1.6-4 2.6 8 2.2-6 1.4 2h4",
  jvm: "M4.6 8h8.8v4.2a3.4 3.4 0 0 1-3.4 3.4H8a3.4 3.4 0 0 1-3.4-3.4Z M13.4 9h1.2a1.8 1.8 0 0 1 0 3.6h-1.2 M7.4 3.6v2.2 M10.4 3.6v2.2",
  spark: "M10 2.8v4.4 M10 12.8v4.4 M2.8 10h4.4 M12.8 10h4.4 M4.9 4.9l3.1 3.1 M12 12l3.1 3.1 M4.9 15.1L8 12 M12 8l3.1-3.1",
  builtin: "M4.6 4.6h10.8v10.8H4.6Z M10 7.8a2.2 2.2 0 1 0 0.01 0Z",
  link: "M8.6 11.4a3 3 0 0 0 4.2 0l2.4-2.4a3 3 0 0 0-4.2-4.2l-0.8 0.8 M11.4 8.6a3 3 0 0 0-4.2 0L4.8 11a3 3 0 0 0 4.2 4.2l0.8-0.8",
  search: "M8.8 3.8a5 5 0 1 0 0.01 0Z M12.5 12.5l3.9 3.9",
  plus: "M10 5v10 M5 10h10",
  chevron: "M6.4 8.4l3.6 3.4 3.6-3.4",
  copy: "M7 7h8.4v8.4H7Z M4.6 12.6V4.6h8",
  bolt: "M11 2.8L5.2 11h4.2l-1 6.2L14.8 9h-4.2Z",
  leaf: "M4.4 15.6C4.4 8.6 9 4.4 15.6 4.4c0 7-4.4 11.2-11.2 11.2Z M4.4 15.6l6-6",
  app: "M3.4 4.6h13.2v10.8H3.4Z M3.4 7.6h13.2",
  grid: "M4 4h5v5H4Z M11 4h5v5h-5Z M4 11h5v5H4Z M11 11h5v5h-5Z",
};

const VIEWS = [
  ["overview", "总览"], ["jobs", "作业"], ["pipelines", "流水线"],
  ["monitor", "监控"], ["activity", "活动"], ["settings", "设置"],
];

const DAGS = [
  { id: "datacraft_engine_jobs", schedule: "clock", runs: "ssssssfsss", when: "40 分钟前", tone: "success" },
  { id: "datacraft_sftp_ingest", schedule: "manual", runs: "", when: "还没有运行", tone: "none", paused: true },
  { id: "datacraft_spark_etl", schedule: "manual", runs: "sfssfr", when: "3 分钟前", tone: "running" },
];

const JOBS = [
  ["csv-profile", "jvm"], ["csv-quality", "jvm"], ["file-checksum", "jvm"], ["csv-to-parquet", "spark"],
  ["row-count", "spark"], ["spark-version", "spark"], ["echo", "builtin"], ["noop", "builtin"],
];

const state = { view: "overview", theme: "light", sample: "normal", compact: false, cleared: false };

function cacheSummary() {
  const count = (glyph, name, value) => {
    const text = name + " " + (state.cleared ? 0 : value);
    return `<span class="chip" title="${text} 条">${icon(glyph)}${text}</span>`;
  };
  return count("jobs", "运行", 12) + " " + count("activity", "活动", 36);
}

/* ---------- pieces ---------- */

const icon = (name, cls = "") =>
  `<svg class="glyph ${cls}" viewBox="0 0 20 20" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="${GLYPHS[name]}"/></svg>`;
const dot = (tone) => `<span class="dot ${tone}"></span>`;
const mark = (tone, glyph, big = "") => `<span class="mark-disc ${tone} ${big}">${icon(glyph)}</span>`;
const grow = `<span class="grow"></span>`;
const badge = (count, quiet = "") => (count ? `<span class="badge ${quiet}">${count}</span>` : "");
const details = (title, content, text = "", cls = "quiet-button") =>
  `<button class="${cls}${text ? "" : " icon-button"}" aria-label="${title}" title="${title}" data-detail="${content}">${icon("info")}${text}</button>`;
// The one page structure: a plain heading over a sheet.
const section = (title, body, { extra = "", sheet = "sheet" } = {}) =>
  `<section class="section">${title === null ? "" : `<div class="heading"><span>${title}</span>${extra}</div>`}<div class="${sheet}">${body}</div></section>`;

function appIcon() {
  return `<svg class="app-icon" viewBox="0 0 48 48" aria-hidden="true"><rect width="48" height="48" rx="10.5" fill="#12384F"/>
    ${["#4CC2B2", "#4CC2B2", "#5DB2E6", "#4CC2B2", "#E6EEF5"].map((colour, index) =>
      `<rect x="${8.64 + index * 6.53}" y="14.4" width="4.13" height="19.2" rx="1.2" fill="${colour}"/>`).join("")}</svg>`;
}

// parts: [share of the circle, tone], drawn one after the other from the top.
function ring(parts, glyph) {
  const length = 2 * Math.PI * 26;
  let offset = 0;
  const arcs = parts.map(([share, tone]) => {
    const arc = `<circle cx="28" cy="28" r="26" stroke="var(--dc-${tone})" transform="rotate(-90 28 28)"
      stroke-dasharray="${share * length} ${length}" stroke-dashoffset="${-offset * length}"/>`;
    offset += share;
    return arc;
  }).join("");
  return `<svg class="ring" viewBox="0 0 56 56" aria-hidden="true"><circle class="track" cx="28" cy="28" r="26"/>${arcs}
    <g transform="translate(17 17) scale(1.1)"><path stroke-width="1.4" stroke-linecap="round" stroke-linejoin="round" d="${GLYPHS[glyph]}"/></g></svg>`;
}

function bars(runs, total, big = false) {
  const heights = [20, 18, 22, 16, 24, 19, 21, 17, 23, 20, 18, 22];
  const cells = Array.from({ length: total - runs.length }, () => `<i class="none"></i>`);
  [...runs].forEach((code, index) => {
    const tone = { s: "success", f: "failed", r: "running" }[code];
    const height = code === "r" ? 24 : heights[index % heights.length];
    const picked = big && index === runs.length - 1 ? " picked" : "";
    cells.push(`<i class="${tone}${picked}" style="height:${big ? height * 2 : height}px"></i>`);
  });
  return `<div class="bars${big ? " big" : ""}">${cells.join("")}</div>`;
}

/* ---------- the window ---------- */

function frame() {
  return `<div class="frame">${appIcon()}<span>数艺工坊</span>${grow}<span class="controls" aria-hidden="true"><span>─</span><span>□</span><span>✕</span></span></div>`;
}

function topBar() {
  const alerts = state.sample === "attention" ? 4 : 0;
  const tabs = VIEWS.map(([id, title], index) => {
    const count = id === "monitor" ? alerts : 0;
    return `<button class="${state.view === id ? "selected" : ""}" data-view="${id}" title="${title}（Ctrl+${index + 1}）"
      aria-label="${title}${count ? `，${count} 项需要关注` : ""}">${icon(id)}<span>${title}</span>${badge(count)}</button>`;
  }).join("");
  const tones = { normal: ["success", "success"], attention: ["warning", "success"], offline: ["none", "none"] }[state.sample];
  const name = state.sample === "offline" ? "未连接" : "本机部署";
  const words = { normal: "正常，4 ms", attention: "状态异常", offline: "未配置" }[state.sample];
  return `<header class="top-bar"><nav class="nav" aria-label="视图">${tabs}</nav>${grow}
    <button class="quiet-button" aria-label="连接" title="${name}：引擎${words}" data-detail="${name}\n引擎  ${words}\nAirflow  ${
      state.sample === "offline" ? "未配置" : "正常，6 ms"}">${dot(tones[0])}${dot(tones[1])}${
      state.sample === "attention" ? `<span class="text-warning">引擎异常</span>` : ""}<span>${name}</span>${icon("chevron")}</button>
    <button id="refresh-view" class="quiet-button icon-button" aria-label="刷新" title="刷新（Ctrl+R）">${icon("refresh")}</button></header>`;
}

function empty() {
  return `<div class="empty">${icon("link")}<span>先连接你的引擎与 Airflow</span>
    <button class="primary" data-view="settings">${icon("plus")}添加连接</button></div>`;
}

/* ---------- views ---------- */

function overview() {
  const tile = (name, glyph, figure, detail, extra = "", parts = [[1, "success"]]) =>
    `<div class="sheet roomy tile">${ring(parts, glyph)}<div class="grow"><div class="secondary">${name}</div>
      <div class="figure">${figure}</div><div class="caption">${detail}</div></div>${extra}</div>`;
  const lanes = DAGS.map((dag) => `<div class="lane${dag.paused ? " paused" : ""}">${icon(dag.schedule)}
    <span class="name latin">${dag.id}</span>${bars(dag.runs, 10)}${dot(dag.tone)}<span class="secondary">${dag.when}</span>
    ${dag.paused ? `<span class="chip">Ⅱ 已暂停</span>` : "<span></span>"}
    <button class="quiet-button icon-button" aria-label="触发运行 ${dag.id}" title="触发运行" data-detail="${dag.id}">${icon("play")}</button></div>`).join("");
  const dots = (marks, top) => marks.map(([at, tone]) =>
    `<span class="mark" style="left:calc(32px + (100% - 32px) * ${at / 100});top:${top}px;background:var(--dc-${tone})"></span>`).join("");
  const recent = [["jobs", "csv-profile", "success", "1.2 s", "20:57:50"], ["pipelines", "datacraft_spark_etl", "running", "", "20:54:00"],
    ["pipelines", "datacraft_engine_jobs", "success", "48 s", "20:17:00"]];
  return `<div class="tiles three">
      ${tile("引擎 API", "engine", "4 ms", "作业 8 个", details("连接详情", "引擎 API\n正常，4 ms\n作业 8 个"))}
      ${tile("Airflow", "airflow", "6 ms", "心跳 刚刚", details("连接详情", "Airflow\n正常，6 ms\n心跳 刚刚"))}
      ${tile("近期成功率", "pulse", "83%", `${dot("success")} 15 ${dot("failed")} 3 ${dot("running")} 1`, "", [[0.79, "success"], [0.16, "failed"], [0.05, "running"]])
        .replace('<div class="caption">', '<div class="caption" style="display:flex;gap:8px;align-items:center">')}</div>
    ${section("流水线", lanes)}
    ${section("最近运行", `<div class="timeline"><span class="rail" style="top:9px"></span><span class="rail" style="top:35px"></span>
        ${icon("pipelines")}<span style="position:absolute;top:26px">${icon("jobs")}</span>
        ${dots([[0.5, "success"], [19, "failed"], [39, "success"], [59, "success"], [79, "failed"], [97, "success"], [99.5, "running"]], 10)}
        ${dots([[99.7, "success"]], 36)}<span class="ends caption"><span class="latin">12-30 20:17</span><span>现在</span></span></div>
      ${recent.map(([glyph, name, tone, took, at]) => `<div class="lane recent">${icon(glyph)}<span class="name latin">${name}</span>
        <span class="secondary latin">${took}</span>${dot(tone)}<span class="secondary latin">${at}</span></div>`).join("")}`)}`;
}

function jobs() {
  const digest = "9f2c4e1a7b3d5c6e8f0a1b2c3d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f6a";
  const kind = { jvm: ["jvm", "jvm"], spark: ["spark", "spark-kind"], builtin: ["builtin", "builtin"] };
  const field = (name, value, filled, hint) => `<span class="latin">${name} <span title="${hint}">ⓘ</span></span>
    <span class="input${filled ? " value latin" : ""}">${value}</span>`;
  return `<div class="split">
    <div class="sheet job-list"><div class="filters"><span class="input">${icon("search")}<span class="grow">名称或说明</span></span>
        <span class="input value"><span>全部</span>${icon("chevron")}</span></div>
      ${JOBS.map(([name, type], index) => `<div class="row clickable${index === 0 ? " selected" : ""}">${icon(...kind[type])}<span class="latin">${name}</span></div>`).join("")}
    </div>
    <div class="job-detail">
      <div class="tile">${icon("jvm", "jvm")}<div class="grow"><div class="metric latin">csv-profile</div>
        <div class="caption">在 JVM 中统计一个 UTF-8 CSV 文件：行数、列数、字节数与 SHA-256</div></div>
        ${details("作业说明", "在 JVM 中统计一个 UTF-8 CSV 文件：行数、列数、字节数与 SHA-256", "作业说明")}</div>
      ${section("参数", `<div class="params">
          ${field('input <span class="text-failed">*</span>', "/opt/datacraft/data/input.csv", true, "CSV 文件在服务端的路径")}
          ${field("header", `<span>默认 true</span>${icon("chevron")}`, false, "首行是否为表头")}
          ${field("delimiter", "默认 ,", false, "分隔符，一个字符；制表符写作 \\t")}
          ${field("expectedRows", "可不填", false, "期望的数据行数，不一致时运行失败")}
          ${field("maxBytes", "默认 64 MiB", false, "默认 67108864 字节")}</div>
        <button class="quiet-button" style="margin:-8px 0 12px -10px">${icon("plus")}添加参数</button><br>
        <button class="primary">${icon("play")}运行作业</button>`,
        { sheet: "sheet roomy", extra: `${grow}<button class="quiet-button">预设${icon("chevron")}</button>` })}
      ${section("结果", `<div class="tile">${mark("success", "check", "big")}<div class="grow"><div class="text-success"><b>成功</b></div>
          <div class="secondary latin">1.2 s</div></div>${details("运行结果",
            `Profiled 12,480 rows in 6 columns\n\nrows = 12480\ncolumns = 6\nsha256 = ${digest}`, "结果详情")}</div>
        <div class="metrics">${[["12,480", "行数"], ["6", "列数"], ["1.8 MiB", "大小"]].map(([value, label]) =>
          `<div><div class="metric">${value}</div><div class="caption">${label}</div></div>`).join("")}</div>
        <div class="tile"><span class="caption">SHA-256</span><span class="mono">${digest.slice(0, 8)}…${digest.slice(-8)}</span>
          <button class="quiet-button icon-button" aria-label="复制 SHA-256 原值" title="复制 SHA-256 原值">${icon("copy")}</button></div>`, { sheet: "sheet roomy" })}
      ${section("最近运行", bars("ssssfssss", 20), { sheet: "sheet roomy" })}
    </div></div>`;
}

function pipelines() {
  const pending = state.sample === "attention";
  const time = "本地时区  Asia/Tokyo\n\n实际开始  2026-12-31T20:17:00+09:00\nUTC  2026-12-31T11:17:00Z"
    + "\n\n最早调度  2026-12-31T20:16:58+09:00\nUTC  2026-12-31T11:16:58Z\n\n运行 ID  scheduled__sample";
  const pendingText = "还没有查到这次运行。稍后再核对。\n核对运行只查询原 ID。另建运行可能重复执行。\n运行 ID  manual__datacraft_sample";
  const action = pending ? ["触发待确认", pendingText, "refresh", "核对运行"] : ["触发运行", "在桌面端填写参数或 JSON，可附备注。", "play", "触发运行"];
  return `${section(null, DAGS.map((dag, index) => `<div class="lane${index === 0 ? " selected" : ""}${dag.paused ? " paused" : ""}">${icon(dag.schedule)}
      <span class="name latin">${dag.id}</span>${bars(dag.runs, 20)}${dot(dag.tone)}<span class="secondary">${dag.when}</span>
      <span class="switch${dag.paused ? "" : " on"}" title="${dag.paused ? "调度已暂停：点按恢复" : "调度中：点按暂停"}"></span>
      <button class="quiet-button icon-button" aria-label="触发运行 ${dag.id}" title="触发运行" data-detail="${dag.id}">${icon("play")}</button></div>`).join(""))}
    <section class="section"><div class="heading main-action"><span class="subject latin">datacraft_engine_jobs</span>${grow}
      <button class="primary" aria-label="${action[0]}" data-detail="${action[1]}">${icon(action[2])}${action[3]}</button></div>
    <div class="sheet roomy beside">${bars("ssssssssfsss", 25, true)}<div class="run-facts"><span class="chip">${dot("success")}成功</span>
      <span class="chip">${icon("clock")}定时</span><button class="chip" aria-label="运行时间详情" data-detail="${time}">${icon("clock")}开始 20:17:00</button>
      <span class="chip latin">48 s</span></div></div></section>
    ${section("任务", `<div class="graph">${["noop", "echo", "spark_version"].map((task) =>
      `<button class="card" aria-label="${task} 的日志" data-detail="成功 · 18 s">${dot("success")}<span><span class="latin">${task}</span>
        <span class="caption">成功 · 18 s</span></span></button>`).join("")}</div>`,
      { extra: `<span title="只统计当前账号可见的实例，优先显示失败或进行中的。点按卡片查看日志。">${icon("info")}</span>` })}`;
}

function spark(samples) {
  const width = 600, height = 40, step = (width - 6) / 119, offset = 120 - samples.length;
  const worst = Math.max(...samples.filter((value) => value > 0)) * 1.25;
  let line = "", area = "", misses = "", open = false, start = 0, last = 0, lastY = 0;
  samples.forEach((value, index) => {
    const x = 3 + (offset + index) * step;
    if (value <= 0) {
      if (open) { area += `L${last},${height - 3}L${start},${height - 3}Z`; open = false; }
      misses += `<rect class="miss" x="${x - 1.5}" y="${height - 9}" width="3" height="6"/>`;
      return;
    }
    const y = height - 3 - Math.max(1.5, (value / worst) * (height - 6));
    if (!open) { line += `M${x},${y}`; area += `M${x},${height - 3}L${x},${y}`; start = x; open = true; }
    else { line += `L${x},${y}`; area += `L${x},${y}`; }
    last = x; lastY = y;
  });
  if (open) area += `L${last},${height - 3}L${start},${height - 3}Z`;
  return `<svg class="spark" viewBox="0 0 ${width} ${height}" preserveAspectRatio="none">
    <line class="base" x1="3" x2="${width - 3}" y1="${height - 2.5}" y2="${height - 2.5}"/>
    <path class="area" d="${area}"/><path class="line" d="${line}"/>${misses}
    <circle class="dot-last" cx="${last}" cy="${lastY}" r="2.6"/></svg>`;
}

function monitor() {
  const attention = state.sample === "attention";
  const engineSamples = Array.from({ length: 96 }, (_, index) => (attention && index > 60 && index < 66 ? 0 : 4 + ((index * 7) % 5) + (index % 23 === 0 ? 9 : 0)));
  const airflowSamples = Array.from({ length: 96 }, (_, index) => 6 + ((index * 5) % 4) + (index % 31 === 0 ? 14 : 0));
  const alerts = attention ? [
    ["failed", "cross", "1 个 DAG 文件无法解析", "/opt/airflow/dags/broken_dag.py", ""],
    ["warning", "warning", "资源池 default_pool 已满", "共 16 个槽位，运行 16，排队 4，空闲 0。", ""],
    ["warning", "warning", "1 个任务等待人工输入", "datacraft_review · approve[2] · manual__2026-12-31", "打开流水线"],
    ["warning", "warning", "引擎拒绝了 2 次运行", "同时运行数已达上限 4，新的运行请求被拒绝。稍后再试，或提高引擎的并发上限。", ""],
  ] : [];
  const tasks = [
    ["running", "datacraft_spark_etl", "csv_to_parquet", "运行中", "1 min 36 s"],
    ["waiting", "datacraft_engine_jobs", "spark_version", "排队中", "12 秒前"],
  ];
  if (attention) tasks.push(["waiting", "datacraft_review", "approve[2]", "等待输入", ""]);
  const alertRows = alerts.length
    ? alerts.map(([level, glyph, title, detail, action]) => `<div class="row">${mark(level, glyph)}
        <div class="grow"><div>${title}</div><div class="caption">${detail}</div></div>
        <button class="quiet-button" aria-label="${title}" data-detail="${detail}">详情</button>${action ? `<button class="quiet-button" data-view="pipelines">${action}</button>` : ""}</div>`).join("")
    : `<div class="row">${mark("success", "check")}<span>一切正常</span></div>`;
  const figures = [[attention ? "45" : "42", "开始"], ["38", "成功"], ["3", "失败"], [attention ? "2" : "0", "拒绝"]];
  const component = (name, beat) => `<div class="component">${dot("success")}<span>${name}</span>${grow}<span class="caption">${beat}</span></div>`;
  const latency = (glyph, name, samples, latest, spread, share, tone) => `<div class="latency-row">${icon(glyph)}<span class="chart-name">${name}</span>
    ${spark(samples)}<div class="right" title="${spread}"><div class="metric">${latest}</div><div class="caption">最近</div></div>
    <div class="right"><div class="metric ${tone}">${share}</div><div class="caption">可用</div></div></div>`;
  const pool = (name, running, queued, slots) => {
    const free = Math.max(0, slots - running - queued);
    return `<div class="row">${dot(free === 0 ? "warning" : "success")}<span class="chart-name latin">${name}</span>
      <div class="meter bar grow"><i class="running" style="width:${(running / slots) * 100}%"></i><i class="waiting" style="width:${(Math.min(queued, slots - running) / slots) * 100}%"></i></div>
      <span class="caption numeral">空闲 ${free} / ${slots}</span>
      ${details("资源池详情", `${name}\n容量  ${slots}\n运行  ${running}\n排队  ${queued}\n空闲  ${free}`)}</div>`;
  };
  return `
    ${section("需要关注", alertRows, { extra: `${badge(alerts.length)}${grow}<span class="caption latin" title="检查时间。这里只统计当前账号可见的运行、资源池与 DAG 文件。">20:57:51</span>` })}
    <div class="tiles two">
      ${section("引擎 API", `<div><span class="figure">${attention ? "4 / 4" : "1 / 4"}</span> <span class="caption">同时运行</span></div>
        <div class="meter">${Array.from({ length: 4 }, (_, index) => `<i class="${index < (attention ? 4 : 1) ? "running" : ""}"></i>`).join("")}</div>
        <div class="counters">${figures.map(([value, label]) => `<div><div class="metric">${value}</div><div class="caption">${label}</div></div>`).join("")}</div>`,
        { sheet: "sheet roomy", extra: `<span class="chip latin">v${PRODUCT_VERSION}</span>${grow}<span class="caption">已运行 3 h 00 min</span>
          ${details("引擎运行详情", `同时运行  ${attention ? 4 : 1} / 4\n${figures.map(([value, label]) => `${label}  ${value}`).join("\n")}`)}` })}
      ${section("Airflow", component("元数据库", "正常") + component("调度器", "心跳 刚刚") + component("触发器", "心跳 2 秒前") + component("DAG 处理器", "心跳 3 秒前"),
        { sheet: "sheet roomy", extra: `<span class="chip latin">v3.4.1</span>` })}
    </div>
    ${section("延迟", latency("engine", "引擎 API", engineSamples, "6 ms", "中位 6 ms\n最慢 17 ms", attention ? "94.8%" : "100.0%", attention ? "text-warning" : "text-success")
      + latency("airflow", "Airflow", airflowSamples, "7 ms", "中位 7 ms\n最慢 21 ms", "100.0%", "text-success"))}
    ${section("运行与等待", tasks.map(([tone, dag, task, label, time]) => `<div class="row clickable">${dot(tone)}
      <span class="long-name"><span class="latin">${dag}</span> <span class="secondary">› <span class="latin">${task}</span></span></span>
      <span class="state"><span class="chip">${label}</span></span><span class="secondary latin">${time}</span></div>`).join(""), { extra: badge(tasks.length, "quiet") })}
    ${section("资源池", attention ? pool("default_pool", 16, 4, 16) : pool("default_pool", 2, 1, 16))}
    ${section("DAG 导入错误", attention
      ? `<div class="row">${mark("failed", "cross")}<span class="long-name latin">broken_dag.py</span><span class="secondary grow">4 分钟前</span>
          <button class="quiet-button" aria-label="broken_dag.py" data-detail="broken_dag.py\nSyntaxError: invalid syntax">查看错误</button></div>`
      : `<div class="row">${mark("success", "check")}<span>全部可解析</span></div>`, { extra: badge(attention ? 1 : 0) })}`;
}

function activity() {
  const events = [["engine", "success", "作业 csv-profile 运行成功", "20:57:50"], ["engine", "running", "开始运行作业 csv-profile", "20:57:49"],
    ["airflow", "warning", "Airflow 状态异常", "20:31:10"], ["airflow", "running", "Airflow 已连接", "20:17:49"], ["app", "running", "已保存连接 本机部署", "20:17:48"]];
  const sources = [["grid", "全部"], ["engine", "引擎"], ["airflow", "Airflow"], ["app", "应用"]];
  return `<div class="tile"><span class="segmented" role="group" aria-label="来源">${sources.map(([glyph, name], index) =>
      `<button aria-pressed="${index === 0}">${icon(glyph)}${name}</button>`).join("")}</span>${grow}
      <button class="quiet-button danger">${icon("trash")}清除</button></div>
    <div class="sheet grow">${events.map(([glyph, tone, text, at]) => `<div class="row clickable">
      <span style="display:flex;--dc-text-secondary:var(--dc-${tone})">${icon(glyph)}</span>
      <span class="at secondary latin">${at}</span><span class="grow">${text}</span></div>`).join("")}</div>`;
}

function settings() {
  const preview = (label, theme, paper, plate, page) => `<button class="preview${state.theme === theme ? " selected" : ""}"${theme ? ` data-theme-choice="${theme}"` : ""}>
    <span class="mini" style="display:block;background:${paper};--plate:${plate};--page:${page}"></span>${label}</button>`;
  const field = (label, value, latin = true) => `<label>${label}<input class="input value${latin ? " latin" : ""}" value="${value}"></label>`;
  return `
    ${section("连接", `<div class="connection"><div><div class="row selected"><span class="grow">本机部署</span><span class="caption">当前</span></div></div>
      <div><div class="form">${field("名称", "本机部署", false)}
        <span class="local-data" style="align-self:end"><span class="switch on"></span>加密保存${details("加密保存", "令牌与口令加密保存在本机。关闭后只在本次运行中使用。")}</span>
        ${field("引擎地址", "http://127.0.0.1:8088")}<label>引擎令牌<input class="input value" type="password" value="sample"></label>
        ${field("Airflow 地址", "http://127.0.0.1:8080")}<label>口令<input class="input value" type="password" value="sample"></label></div>
        <div class="actions" style="margin-top:16px"><button class="primary">保存</button><button class="plain">测试连接</button>
          <button class="plain" disabled>使用此连接</button>${grow}<button class="quiet-button danger">删除</button></div></div></div>`,
      { sheet: "sheet roomy", extra: `${grow}<button class="quiet-button">${icon("plus")}添加连接</button>` })}
    <div class="tiles two">
      ${section("外观", `<div class="previews">${preview("浅色", "light", "#F3F6F9", "#15456A", "#FFFFFF")}${preview("深色", "dark", "#0F1821", "#2A6B9B", "#17232F")}
        ${preview("跟随系统", "", "linear-gradient(135deg,#F3F6F9 50%,#0F1821 50%)", "#15456A", "linear-gradient(135deg,#FFFFFF 50%,#17232F 50%)")}</div>
        <div class="local-data" style="margin-top:12px"><span class="switch"></span>减少动效${details("减少动效", "切换与图表直接显示。系统已减少动效时，这里不开也生效。")}</div>`, { sheet: "sheet roomy" })}
      ${section("刷新", `<div class="facts"><span class="secondary">刷新频率</span><span class="local-data"><span class="segmented"><button aria-pressed="true">${icon("bolt")}标准</button>
          <button aria-pressed="false">${icon("leaf")}节能</button></span>${details("刷新频率", "标准：连接每 5 秒、流水线每 10 秒刷新。节能：放慢到三分之一。")}</span>
        <span class="secondary">等待上限</span><span class="local-data"><span class="input value latin" style="width:108px">30</span><span class="secondary">分钟</span>
          ${details("等待上限", "运行作业最多等这么久。超过后不再等待，作业在引擎上继续运行。")}</span></div>`, { sheet: "sheet roomy" })}
      ${section("本机数据", `<div class="facts"><span class="secondary">位置</span><div class="local-data">
          <input class="input value latin" id="data-path" readonly aria-label="位置" value=".datacraft" title="C:\\Users\\you\\.datacraft">
          <button class="quiet-button icon-button" aria-label="打开文件夹" title="打开文件夹" data-detail="C:\\Users\\you\\.datacraft">${icon("folder")}</button></div>
        <span class="secondary">占用</span><span class="latin">1.4 MiB</span>
        <span class="secondary">缓存</span><span id="cache-counts" role="status">${cacheSummary()}</span></div>`,
        { sheet: "sheet roomy", extra: `${grow}<button class="quiet-button danger" id="clear-cache" ${state.cleared ? "disabled" : ""}>${icon("trash")}清除缓存</button>
          <button class="quiet-button icon-button" id="refresh-cache" aria-label="刷新本机数据" title="刷新本机数据（恢复样例）">${icon("refresh")}</button>` })}
      ${section("版本", `<div class="facts"><span class="secondary">应用</span><span class="latin" aria-label="版本 ${PRODUCT_VERSION}">${PRODUCT_VERSION}</span>
        <span class="secondary">引擎 API</span><span class="latin">${PRODUCT_VERSION}</span><span class="secondary">Airflow</span><span class="latin">3.4.1</span></div>`, { sheet: "sheet roomy" })}
    </div>`;
}

const RENDER = { overview, jobs, pipelines, monitor, activity, settings };

function open(view) {
  state.view = view;
  sync();
  document.querySelector("[aria-current=page]").focus();
}

function render() {
  document.documentElement.dataset.theme = state.theme;
  const offline = state.sample === "offline" && state.view !== "settings";
  document.getElementById("app").innerHTML = `<div class="window${state.compact ? " compact" : ""}">${frame()}${topBar()}
    <main class="content">${offline ? empty() : RENDER[state.view]()}</main></div>`;
  document.querySelectorAll("[data-view]").forEach((link) => {
    if (link.closest(".nav") && link.dataset.view === state.view) link.setAttribute("aria-current", "page");
    link.addEventListener("click", () => open(link.dataset.view));
  });
  document.querySelectorAll("[data-theme-choice]").forEach((choice) => choice.addEventListener("click", () => {
    state.theme = choice.dataset.themeChoice;
    sync();
  }));
  document.querySelectorAll("[data-detail]").forEach((button) => button.addEventListener("click", () => {
    document.getElementById("detail-title").textContent = button.getAttribute("aria-label") || "详情";
    document.getElementById("detail-content").textContent = button.dataset.detail;
    document.getElementById("detail").showModal();
  }));
  if (state.view === "settings") {
    const path = document.getElementById("data-path");
    path.addEventListener("focus", () => { path.value = path.title; });
    path.addEventListener("blur", () => { path.value = path.defaultValue; });
    document.getElementById("refresh-cache").addEventListener("click", () => updateCache(false));
    document.getElementById("refresh-view").addEventListener("click", () => updateCache(false));
    document.getElementById("clear-cache").addEventListener("click", () => {
      const dialog = document.getElementById("cache-confirm");
      dialog.returnValue = "";
      dialog.showModal();
    });
  }
}

function updateCache(cleared) {
  state.cleared = cleared;
  document.getElementById("cache-counts").innerHTML = cacheSummary();
  document.getElementById("clear-cache").disabled = cleared;
  if (cleared) document.getElementById("refresh-cache").focus();
}

document.getElementById("cache-confirm").addEventListener("close", (event) => {
  if (event.target.returnValue === "clear") updateCache(true);
});

document.addEventListener("keydown", (event) => {
  const tab = event.target.closest && event.target.closest(".nav button");
  const step = { ArrowLeft: -1, ArrowRight: 1 }[event.key];
  if (tab && step) {
    const index = VIEWS.findIndex(([id]) => id === state.view) + step;
    if (VIEWS[index]) open(VIEWS[index][0]);
    return;
  }
  if (state.view === "settings" && event.ctrlKey && !event.shiftKey && !event.altKey &&
      event.key.toLowerCase() === "r" && !document.querySelector("dialog[open]")) {
    event.preventDefault();
    updateCache(false);
  }
});

function sync() {
  document.querySelectorAll(".stage-bar button").forEach((button) => {
    button.setAttribute("aria-pressed", String(String(state[button.dataset.key]) === button.dataset.value));
  });
  render();
}

document.querySelectorAll(".stage-bar button").forEach((button) => button.addEventListener("click", () => {
  const value = button.dataset.value;
  state[button.dataset.key] = value === "true" ? true : value === "false" ? false : value;
  sync();
}));
sync();
