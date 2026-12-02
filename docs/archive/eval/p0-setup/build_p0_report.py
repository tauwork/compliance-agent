# -*- coding: utf-8 -*-
"""生成 P0 检索层评测的单文件可视化报告。"""
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[4]
EVAL = Path(__file__).resolve().parents[1]
RUN = EVAL / "run-p0-fallback-20261127.json"
GOLDEN = EVAL / "golden-set.json"
OUT = EVAL / "p0-report-20261127.html"


def load(path):
    with path.open(encoding="utf-8") as f:
        return json.load(f)


def main():
    run = load(RUN)
    golden = load(GOLDEN)
    payload = {
        "run": run,
        "golden": {"meta": golden.get("meta", {}), "cases": golden.get("cases", [])},
    }
    data = json.dumps(payload, ensure_ascii=False, separators=(",", ":")).replace("</", "<\\/")

    html = """<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>P0 问答链路 · 检索层评测报告</title>
<style>
  :root{
    --bg:#f4f6f9; --panel:#fff; --ink:#18202b; --ink2:#3f4b5b; --muted:#788394;
    --line:#e3e8ef; --line2:#eef2f6; --accent:#2463eb; --accent-soft:#eaf1ff;
    --good:#23845e; --good-soft:#e8f7ef; --warn:#b56a0a; --warn-soft:#fdf3e2;
    --bad:#c33c38; --bad-soft:#fbeceb; --mono:Consolas,"SFMono-Regular",Menlo,monospace;
  }
  *{box-sizing:border-box}
  html{scroll-behavior:smooth}
  body{margin:0;background:var(--bg);color:var(--ink);font:14px/1.6 -apple-system,BlinkMacSystemFont,"Segoe UI","PingFang SC","Microsoft YaHei",sans-serif}
  .wrap{max-width:1180px;margin:0 auto;padding:28px 22px 60px}
  header{padding:26px 28px;border-radius:16px;background:linear-gradient(135deg,#17233a,#244b7a);color:#fff;box-shadow:0 10px 30px rgba(20,40,80,.18)}
  header h1{margin:0 0 6px;font-size:28px;letter-spacing:.3px}
  header p{margin:0;color:#cfe0ff;font-size:13px}
  .badges{display:flex;flex-wrap:wrap;gap:8px;margin-top:18px}
  .badge{background:rgba(255,255,255,.12);border:1px solid rgba(255,255,255,.2);border-radius:999px;padding:4px 10px;font-size:12px}
  .notice{margin:20px 0;padding:16px 18px;border:1px solid #cfdcf6;background:#f7faff;border-radius:12px;color:var(--ink2)}
  .notice b{color:var(--ink)}
  h2{font-size:20px;margin:34px 0 6px;display:flex;align-items:center;gap:10px}
  h2 .idx{display:inline-flex;align-items:center;justify-content:center;width:30px;height:30px;border-radius:9px;background:var(--accent);color:#fff;font-size:12px;letter-spacing:.5px}
  .lead{color:var(--muted);margin:0 0 14px;font-size:13px}
  .grid{display:grid;gap:12px}
  .kpis{grid-template-columns:repeat(4,minmax(0,1fr))}
  .kpi{background:var(--panel);border:1px solid var(--line);border-radius:12px;padding:16px 16px 14px;box-shadow:0 2px 8px rgba(20,35,60,.03)}
  .kpi .label{font-size:12px;color:var(--muted)}
  .kpi .value{font-size:28px;font-weight:700;margin:2px 0 2px;font-variant-numeric:tabular-nums}
  .kpi .hint{font-size:11.5px;color:var(--muted)}
  .two{grid-template-columns:1fr 1fr}
  .card{background:var(--panel);border:1px solid var(--line);border-radius:12px;padding:18px;box-shadow:0 2px 8px rgba(20,35,60,.03)}
  .card h3{margin:0 0 14px;font-size:14px}
  .bar-row{display:grid;grid-template-columns:118px 1fr 72px;gap:10px;align-items:center;margin:9px 0;font-size:12.5px}
  .bar-row .name{color:var(--ink2)}
  .bar-row .track{height:9px;border-radius:999px;background:var(--line2);overflow:hidden}
  .bar-row .fill{height:100%;border-radius:999px;background:var(--accent)}
  .bar-row .val{text-align:right;font-family:var(--mono);font-size:12px;color:var(--muted)}
  .note{color:var(--muted);font-size:12px;margin:12px 0 0}
  table{width:100%;border-collapse:collapse;font-size:12.5px}
  th,td{padding:9px 10px;border-bottom:1px solid var(--line2);text-align:left;vertical-align:top}
  th{font-size:11.5px;color:var(--muted);font-weight:600;background:#fafbfd}
  td.num,th.num{text-align:right;font-variant-numeric:tabular-nums}
  .table-wrap{background:var(--panel);border:1px solid var(--line);border-radius:12px;overflow:auto}
  .chip{display:inline-block;border-radius:999px;padding:1px 8px;font-size:11px;white-space:nowrap}
  .chip.pass{background:var(--good-soft);color:var(--good)}
  .chip.fail{background:var(--bad-soft);color:var(--bad)}
  .chip.warn{background:var(--warn-soft);color:var(--warn)}
  .chip.muted{background:#eef1f5;color:#667085}
  .toolbar{display:flex;flex-wrap:wrap;gap:8px;align-items:center;margin:0 0 12px}
  .toolbar button{border:1px solid var(--line);background:#fff;color:var(--ink2);padding:5px 11px;border-radius:8px;font-size:12px;cursor:pointer}
  .toolbar button.on{border-color:var(--accent);background:var(--accent-soft);color:var(--accent)}
  .toolbar input{border:1px solid var(--line);background:#fff;padding:6px 10px;border-radius:8px;font-size:12px;min-width:220px;outline:none}
  .case-q{max-width:420px}
  .case-q .sub{color:var(--muted);font-size:11px;margin-top:2px}
  .case-src{color:var(--ink2);font-size:11.5px;line-height:1.45}
  details summary{cursor:pointer;color:var(--accent);font-size:12px}
  .detail-box{margin:8px 0 2px;padding:12px;border-radius:9px;background:#f8fafc;border:1px solid var(--line2);font-size:12px;color:var(--ink2)}
  .detail-box b{color:var(--ink)}
  .detail-box ul{margin:6px 0 0;padding-left:18px}
  .detail-box li{margin:3px 0}
  footer{margin-top:36px;padding-top:16px;border-top:1px solid var(--line);color:var(--muted);font-size:12px}
  @media(max-width:900px){.kpis{grid-template-columns:repeat(2,minmax(0,1fr))}.two{grid-template-columns:1fr}.bar-row{grid-template-columns:90px 1fr 62px}}
  @media(max-width:560px){.kpis{grid-template-columns:1fr}.wrap{padding:16px 12px 40px}header{padding:20px 18px}header h1{font-size:22px}}
</style>
</head>
<body>
<script id="payload" type="application/json">__PAYLOAD__</script>
<div class="wrap">
  <header>
    <h1>P0 问答链路 · 检索层评测</h1>
    <p>pcm_p0 / V16 / chunk 召回 / demo-fallback / 60 条 golden set</p>
    <div class="badges" id="badges"></div>
  </header>

  <div class="notice">
    <b>看报告前先看边界：</b>本报告只评价检索层，<b>sources 是调用模型前生成的</b>。
    本次 `DEEPSEEK_API_KEY` 为空，答案为条款原文拼接，因此拒答、引用、字段类 answer 指标不适用（显示为 —）。
    P0 库的结构重建没有执行，原因是它会改变条款号格式和条款集合，破坏 golden set 的对齐口径；
    环境只做了 `clause_id` 回填和孤儿分片禁用。
  </div>

  <section>
    <h2><span class="idx">01</span>核心指标</h2>
    <p class="lead">队 A 共 54 条计分用例；队 B 的 5 条已知缺口照跑但不进这些分母。</p>
    <div class="grid kpis" id="kpis"></div>
    <p class="note" id="kpi-note"></p>
  </section>

  <section>
    <h2><span class="idx">02</span>问法变体：原话、同义、口语</h2>
    <p class="lead">11 条核心条款 × 3 种问法。条款相同，只改措辞。</p>
    <div class="two grid">
      <div class="card"><h3>recall_any</h3><div id="variant-recall"></div></div>
      <div class="card"><h3>top1_accuracy</h3><div id="variant-top1"></div></div>
    </div>
  </section>

  <section>
    <h2><span class="idx">03</span>难度与题型</h2>
    <p class="lead">难度是标注值，不是模型判断；用来检查标注与实测是否一致。</p>
    <div class="two grid">
      <div class="card"><h3>按难度</h3><div id="difficulty"></div></div>
      <div class="card"><h3>按题型</h3><div class="table-wrap" style="border:0"><table id="category-table"></table></div></div>
    </div>
  </section>

  <section>
    <h2><span class="idx">04</span>失败归因</h2>
    <p class="lead">同一道题只记一个 failure_reason；pass 不计入失败条。</p>
    <div class="card"><div id="failure-bars"></div><p class="note" id="failure-note"></p></div>
  </section>

  <section>
    <h2><span class="idx">05</span>用例明细</h2>
    <p class="lead">默认显示全部 60 条；可切到「队 A 未通过」看当前要修的题。</p>
    <div class="toolbar">
      <button data-filter="all" class="on">全部</button>
      <button data-filter="failA">队 A 未通过</button>
      <button data-filter="A">队 A</button>
      <button data-filter="B">队 B</button>
      <input id="search" placeholder="搜 ID 或问题，例如 Q01 / 担保">
      <span id="count" class="note" style="margin:0"></span>
    </div>
    <div class="table-wrap">
      <table>
        <thead><tr><th>ID</th><th>队</th><th>题型</th><th>问题</th><th>结果</th><th>Top1</th><th class="num">依据数</th></tr></thead>
        <tbody id="case-body"></tbody>
      </table>
    </div>
    <p class="note" id="case-note"></p>
  </section>

  <footer>
    数据源：<code>docs/_drafts/eval/run-p0-fallback-20261127.json</code> ·
    评测集：<code>docs/_drafts/eval/golden-set.json</code> ·
    生成脚本：<code>docs/_drafts/eval/p0-setup/build_p0_report.py</code>
  </footer>
</div>
<script>
const P = JSON.parse(document.getElementById('payload').textContent);
const run = P.run, golden = P.golden;
const s = run.summary, A = s.A, p = run.provenance;
const casesById = Object.fromEntries(golden.cases.map(c => [c.id, c]));
const pct = v => v == null ? '—' : (v * 100).toFixed(1) + '%';
const esc = s => String(s == null ? '' : s).replace(/[&<>"']/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));

document.getElementById('badges').innerHTML = [
  'commit ' + p.git_commit,
  p.git_dirty ? '工作区 dirty' : '工作区干净',
  p.base_url,
  'X-User-Id ' + p.user_id,
  p.started_at
].map(x => '<span class="badge">' + esc(x) + '</span>').join('');

const kpis = [
  ['recall_any', A.recall_any, '至少命中一个必中组'],
  ['recall_all', A.recall_all, '所有必中组都命中'],
  ['top1_accuracy', A.top1_accuracy, '第一条依据就是 golden'],
  ['zero_source_on_refuse', A.zero_source_on_refuse, '该拒时零依据'],
  ['zero_source_on_recall', A.zero_source_on_recall, '该答时零依据'],
  ['sources_returned_avg', A.sources_returned_avg, '平均返回依据数', true],
  ['duplicate_rate', A.duplicate_rate, '重复项占比'],
  ['cross_domain_leaks', A.cross_domain_leaks, '出现禁入政策', true]
];
document.getElementById('kpis').innerHTML = kpis.map(([name, v, hint, raw]) =>
  '<div class="kpi"><div class="label">' + esc(name) + '</div><div class="value">' +
  (raw ? (v == null ? '—' : (Number.isInteger(Number(v)) ? Number(v).toFixed(0) : Number(v).toFixed(2))) : pct(v)) +
  '</div><div class="hint">' + esc(hint) + '</div></div>'
).join('');
document.getElementById('kpi-note').innerHTML =
  '队 A：n=' + A.n_cases + '，verified=' + A.n_verified + '，unverified=' + A.n_unverified +
  '；' + esc(A.answer.reason) + '。';

function bars(el, rows, valueKey) {
  el.innerHTML = rows.map(r => {
    const v = r[valueKey];
    const w = v == null ? 0 : Math.max(0, Math.min(1, v)) * 100;
    return '<div class="bar-row"><div class="name">' + esc(r.label) + ' <span style="color:var(--muted)">' + esc(r.sub || '') + '</span></div>' +
      '<div class="track"><div class="fill" style="width:' + w + '%;background:' + (v == null ? 'var(--line)' : v >= .8 ? 'var(--good)' : v >= .45 ? 'var(--warn)' : 'var(--bad)') + '"></div></div>' +
      '<div class="val">' + pct(v) + '</div></div>';
  }).join('');
}
const vb = s.by_variant || {};
const vrows = ['verbatim','synonym','colloquial'].filter(k => vb[k]).map(k => ({label:k, sub:'n=' + vb[k].n, v:vb[k].recall_any, top:vb[k].top1_accuracy}));
bars(document.getElementById('variant-recall'), vrows, 'v');
bars(document.getElementById('variant-top1'), vrows.map(r => ({...r, v:r.top})), 'v');

const db = s.by_difficulty || {};
bars(document.getElementById('difficulty'),
  ['easy','medium','hard'].filter(k => db[k]).map(k => ({label:k, sub:'n=' + db[k].n + ' / top1 ' + pct(db[k].top1_accuracy), v:db[k].recall_any})), 'v');

const CATN = {matrix:'条款矩阵',cross_domain:'跨域',refuse:'库外拒答',followup:'追问',multi_intent:'多意图',field:'字段',timeliness:'时效',trap:'陷阱'};
const cb = s.by_category || {};
document.getElementById('category-table').innerHTML =
  '<thead><tr><th>题型</th><th class="num">n</th><th class="num">recall_any</th><th class="num">top1</th><th class="num">leaks</th></tr></thead><tbody>' +
  Object.keys(cb).sort((a,b) => cb[b].n - cb[a].n).map(k =>
    '<tr><td>' + esc(CATN[k] || k) + '</td><td class="num">' + cb[k].n + '</td><td class="num">' + pct(cb[k].recall_any) +
    '</td><td class="num">' + pct(cb[k].top1_accuracy) + '</td><td class="num">' + cb[k].leaks + '</td></tr>'
  ).join('') + '</tbody>';

const FRN = {pass:'通过',no_sources:'零召回',not_in_top5:'不在 Top5',partial_recall:'部分命中',top1_wrong:'首条错',sources_present:'该拒却给依据',no_refusal_marker:'未明说拒答',not_verified:'未验证',manual:'不计分',request_error:'请求失败'};
const fr = s.failure_reasons || {};
const frRows = Object.keys(fr).filter(k => k !== 'pass').sort((a,b) => fr[b] - fr[a]).map(k => ({label:FRN[k] || k, sub:fr[k] + ' 条', v:fr[k] / run.records.length}));
document.getElementById('failure-bars').innerHTML = frRows.map(r =>
  '<div class="bar-row"><div class="name">' + esc(r.label) + ' <span style="color:var(--muted)">' + esc(r.sub) + '</span></div>' +
  '<div class="track"><div class="fill" style="width:' + (r.v * 100).toFixed(1) + '%;background:' + (r.v >= .15 ? 'var(--bad)' : r.v >= .05 ? 'var(--warn)' : '#a7aeb8') + '"></div></div>' +
  '<div class="val">' + r.sub.replace(' 条','') + '</div></div>'
).join('');
document.getElementById('failure-note').textContent =
  'pass=' + (fr.pass || 0) + '；队 B 的 not_verified/manual 单独可辨，不混入队 A 的 54 条分母。';

let filter = 'all', query = '';
function resultChip(r) {
  if (r.error) return '<span class="chip fail">请求失败</span>';
  if (r.failure_reason === 'pass') return '<span class="chip pass">通过</span>';
  if (r.failure_reason === 'manual') return '<span class="chip muted">不计分</span>';
  if (r.failure_reason === 'not_verified') return '<span class="chip warn">未验证</span>';
  if (r.cohort === 'B') return '<span class="chip warn">已知缺口</span>';
  return '<span class="chip fail">未通过</span>';
}
function expectedText(c) {
  if (!c || !c.expect_sources || !c.expect_sources.length) return c && c.expect_action === 'refuse' ? '应拒答（sources 为空）' : '—';
  return c.expect_sources.map(g => {
    const opts = [g].concat(g.alt || []);
    return opts.map(x => esc(x.policy_contains) + ' / ' + esc(x.clause_no)).join(' 或 ');
  }).join('；');
}
function sourceLines(r) {
  if (!r.sources || !r.sources.length) return '<span style="color:var(--muted)">（无依据）</span>';
  return '<ul>' + r.sources.map(x =>
    '<li><b>[' + x.index + ']</b> ' + esc(x.policy) + ' · ' + esc(x.clauseNo || '无条号') +
    ' · score ' + esc(x.score) + '<br><span style="color:var(--muted)">' + esc(x.heading || x.content) + '</span></li>'
  ).join('') + '</ul>';
}
function render() {
  const rows = run.records.filter(r => {
    if (filter === 'A' && r.cohort !== 'A') return false;
    if (filter === 'B' && r.cohort !== 'B') return false;
    if (filter === 'failA' && !(r.cohort === 'A' && r.failure_reason !== 'pass')) return false;
    return !query || (r.id + ' ' + r.q).toLowerCase().includes(query);
  });
  document.getElementById('case-body').innerHTML = rows.map(r => {
    const c = casesById[r.id] || {};
    const sub = [r.clause_key, r.variant, r.difficulty, r.gap_reason].filter(Boolean).join(' · ');
    return '<tr><td><b>' + esc(r.id) + '</b></td><td>' + esc(r.cohort) + '</td><td>' + esc(r.cat) + '</td>' +
      '<td class="case-q">' + esc(r.q) + '<div class="sub">' + esc(sub) + '</div></td>' +
      '<td>' + resultChip(r) + '<div class="sub">' + esc(r.failure_reason) + '</div></td>' +
      '<td class="case-src">' + esc(r.top1 || '—') + '</td><td class="num">' + (r.sources_returned || 0) + '</td></tr>' +
      '<tr><td colspan="7" style="padding-top:0;border-bottom:1px solid var(--line2)"><details><summary>依据与 golden</summary>' +
      '<div class="detail-box"><b>期望：</b>' + expectedText(c) +
      '<br><b>实际 Top1：</b>' + esc(r.top1 || '—') + '　<b>mode：</b>' + esc(r.mode || '—') +
      '<br><b>返回依据：</b>' + sourceLines(r) +
      (r.answer ? '<br><b>答案：</b>' + esc(r.answer) : '') +
      (r.unverified_reason ? '<br><b>未验证原因：</b>' + esc(r.unverified_reason) : '') +
      '</div></details></td></tr>';
  }).join('');
  document.getElementById('count').textContent = '显示 ' + rows.length + ' / ' + run.records.length + ' 条';
}
document.querySelectorAll('[data-filter]').forEach(b => b.onclick = () => {
  filter = b.dataset.filter;
  document.querySelectorAll('[data-filter]').forEach(x => x.classList.toggle('on', x === b));
  render();
});
document.getElementById('search').oninput = e => { query = e.target.value.trim().toLowerCase(); render(); };
render();
</script>
</body>
</html>
"""
    OUT.write_text(html.replace("__PAYLOAD__", data), encoding="utf-8")
    print(f"wrote {OUT} ({OUT.stat().st_size} bytes)")


if __name__ == "__main__":
    main()
