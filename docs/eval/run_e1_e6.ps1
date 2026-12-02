# E1–E6 清洗后检索评测（统一入口）。
# 默认：dev + 不调用 LLM。答案层实验用 -WithLlm。
# 前置：TEI embed/rerank 已启动，pcm-app-p0 镜像已按当前代码重建。
# 用法：
#   powershell -ExecutionPolicy Bypass -File docs\eval\run_e1_e6.ps1 -Split dev -Repeat 3 -Warmup 3
#   powershell -ExecutionPolicy Bypass -File docs\eval\run_e1_e6.ps1 -Only e5,e6 -Split dev -WithLlm

param(
  [string]$Only = "",
  [int]$Repeat = 3,
  [int]$Warmup = 3,
  [string]$Suffix = "",
  [string]$Image = "complicance-agent-app:pg-local",
  [ValidateSet("", "dev", "heldout")]
  [string]$Split = "",
  [switch]$WithLlm
)

$ErrorActionPreference = "Stop"
$image   = $Image
$network = "complicance-agent_default"
$root    = (Resolve-Path "$PSScriptRoot\..\..").Path
$outDir  = $PSScriptRoot
$base    = "http://127.0.0.1:18082"
if (-not $Suffix) { $Suffix = $(if ($WithLlm) { "llm" } else { "timing" }) }

$common = @(
  "-e", "PG_HOST=pcm-postgres", "-e", "PG_PORT=5432", "-e", "PG_DB=pcm_p0",
  "-e", "PG_USER=pcm", "-e", "PG_PASSWORD=pcm123456",
  "-e", "STRUCTURE_V2_ENABLED=true",
  "-e", "CHAT_RETRIEVAL=auto", "-e", "CHAT_MIN_SCORE=2.0",
  "-e", "CHAT_MAX_SOURCES=5", "-e", "CHAT_MAX_CONTEXT_CHARS=12000",
  "-e", "CHAT_QA_RECALL_ENABLED=false",
  "-e", "CHAT_LLM_ENABLED=$(if ($WithLlm) { 'true' } else { 'false' })",
  "-e", "DEEPSEEK_API_KEY=$env:DEEPSEEK_API_KEY",
  "-e", "EMBEDDING_BASE_URL=http://embed:80", "-e", "RERANK_BASE_URL=http://rerank:80",
  "-e", "TZ=Asia/Shanghai",
  "-v", "$root\logs\p0:/app/logs"
)

$experiments = @(
  @{ name = "e1"; label = "清洗后+老链路"; env = @(
      "SEARCH_MODE=legacy") },
  @{ name = "e2"; label = "清洗后+结构/词面"; env = @(
      "SEARCH_MODE=hybrid", "SEARCH_LEXICAL_ENABLED=true", "SEARCH_STRUCTURED_ENABLED=true",
      "SEARCH_SEMANTIC_ENABLED=false", "FUSION_MODE=rrf", "RERANK_ENABLED=false", "GATE_MODE=off") },
  @{ name = "e3"; label = "清洗后+语义"; env = @(
      "SEARCH_MODE=hybrid", "SEARCH_LEXICAL_ENABLED=false", "SEARCH_STRUCTURED_ENABLED=false",
      "SEARCH_SEMANTIC_ENABLED=true", "FUSION_MODE=off", "RERANK_ENABLED=false", "GATE_MODE=off") },
  @{ name = "e4"; label = "清洗后+三路RRF"; env = @(
      "SEARCH_MODE=hybrid", "SEARCH_LEXICAL_ENABLED=true", "SEARCH_STRUCTURED_ENABLED=true",
      "SEARCH_SEMANTIC_ENABLED=true", "FUSION_MODE=rrf", "RERANK_ENABLED=false", "GATE_MODE=off") },
  @{ name = "e5"; label = "清洗后+RRF+rerank"; env = @(
      "SEARCH_MODE=hybrid", "SEARCH_LEXICAL_ENABLED=true", "SEARCH_STRUCTURED_ENABLED=true",
      "SEARCH_SEMANTIC_ENABLED=true", "FUSION_MODE=rrf", "RERANK_ENABLED=true", "GATE_MODE=off") },
  @{ name = "e6"; label = "清洗后+RRF+rerank+gate"; env = @(
      "SEARCH_MODE=hybrid", "SEARCH_LEXICAL_ENABLED=true", "SEARCH_STRUCTURED_ENABLED=true",
      "SEARCH_SEMANTIC_ENABLED=true", "FUSION_MODE=rrf", "RERANK_ENABLED=true",
      "GATE_MODE=on", "GATE_THRESHOLD=0.05") }
)

if ($Only) {
  $names = $Only -split ","
  $experiments = @($experiments | Where-Object { $names -contains $_.name })
}

function Wait-Url([string]$url, [int]$tries = 90) {
  for ($i = 0; $i -lt $tries; $i++) {
    try {
      $r = Invoke-WebRequest -Uri $url -UseBasicParsing -TimeoutSec 3
      if ($r.StatusCode -eq 200) { return }
    } catch { }
    Start-Sleep -Seconds 2
  }
  throw "未就绪：$url"
}

function Start-P0([string[]]$extraEnv) {
  docker rm -f pcm-app-p0 *> $null
  Start-Sleep -Seconds 2
  $envArgs = @()
  foreach ($e in $extraEnv) { $envArgs += @("-e", $e) }
  $runArgs = @("run", "-d", "--name", "pcm-app-p0", "--network", $network,
               "-p", "18082:8080") + $common + $envArgs + @($image)
  & docker @runArgs | Out-Null
  for ($i = 0; $i -lt 60; $i++) {
    Start-Sleep -Seconds 2
    try {
      $resp = Invoke-WebRequest -Uri "$base/api/system/bootstrap" -UseBasicParsing -TimeoutSec 3
      if ($resp.StatusCode -eq 200) { return }
    } catch { }
  }
  throw "pcm-app-p0 未在 120s 内就绪"
}

$splitArgs = @()
$effectiveSuffix = $Suffix
if ($Split) {
  $splitArgs = @("--split", $Split)
  $effectiveSuffix = "$Suffix-$Split"
}

foreach ($exp in $experiments) {
  Write-Host "=== $($exp.name.ToUpper()) $($exp.label) ==="
  Wait-Url "http://127.0.0.1:8081/health"
  Wait-Url "http://127.0.0.1:8082/health"
  Start-P0 $exp.env
  $out = "$outDir\run-v3-clean-$($exp.name)-$effectiveSuffix.json"
  $evalArgs = @("$outDir\run_eval.py", "--base", $base,
                "--experiment", $exp.name.ToUpper(), "--repeat", "$Repeat",
                "--warmup", "$Warmup", "--out", $out) + $splitArgs
  python @evalArgs *> "$outDir\run-v3-clean-$($exp.name)-$effectiveSuffix.log"
  if ($LASTEXITCODE -ne 0) { throw "评测失败：$($exp.name)" }

  # 防止 CHAT_LLM_ENABLED 尚未实现/未生效时产生错误的“纯检索”基线。
  $report = Get-Content -Raw -Encoding UTF8 $out | ConvertFrom-Json
  $modes = @($report.provenance.modes_seen)
  if (-not $WithLlm -and ($modes -contains "deepseek")) {
    throw "$($exp.name.ToUpper()) 出现 deepseek：CHAT_LLM_ENABLED 尚未生效。请先实现/部署 LLM 开关，禁止把该结果当纯检索基线。"
  }
  if ($WithLlm -and -not ($modes -contains "deepseek")) {
    throw "$($exp.name.ToUpper()) 未出现 deepseek：答案层实验未配置可用 LLM。"
  }
  Write-Host "done: $out"
}

Write-Host "=== 恢复 pcm-app-p0 为 legacy（QA/LLM 均关闭） ==="
Start-P0 @("SEARCH_MODE=legacy")
Write-Host "all done"
