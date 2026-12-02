# 检索层 POC 镜像/模型预检
# 用法：powershell -ExecutionPolicy Bypass -File .\scripts\preflight-search.ps1
# 目标：在改 compose / 重启 app 之前，确认三件事不会在第一步卡住。

$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath (Split-Path -Parent $PSScriptRoot)

Write-Host "==> 1/3 预检 pgvector 镜像" -ForegroundColor Cyan
docker pull pgvector/pgvector:0.8.0-pg16
if ($LASTEXITCODE -ne 0) { throw "pgvector 镜像拉取失败" }

Write-Host "==> 2/3 预检 TEI 镜像（ghcr.io）" -ForegroundColor Cyan
docker pull ghcr.io/huggingface/text-embeddings-inference:cpu-1.8
if ($LASTEXITCODE -ne 0) {
    Write-Warning "ghcr.io 不可达。备选：在可联网机器 docker save / docker load，或改内网仓库。"
}

Write-Host "==> 3/3 预检模型目录" -ForegroundColor Cyan
$embed = Join-Path (Get-Location) 'models\bge-large-zh-v1.5'
$rerank = Join-Path (Get-Location) 'models\bge-reranker-v2-m3'
foreach ($dir in @($embed, $rerank)) {
    if (Test-Path $dir) {
        $n = (Get-ChildItem -Recurse -File $dir | Measure-Object).Count
        Write-Host "    OK $dir ($n files)" -ForegroundColor Green
    } else {
        Write-Warning "缺少模型目录：$dir"
    }
}

Write-Host @"

模型下载（ModelScope，二选一；下载后放 models/ 下）：
  pip install modelscope
  modelscope download --model BAAI/bge-large-zh-v1.5 --local_dir models/bge-large-zh-v1.5
  modelscope download --model BAAI/bge-reranker-v2-m3 --local_dir models/bge-reranker-v2-m3

启动语义检索 serving：
  docker compose --profile search up -d embed rerank
  curl http://localhost:8081/health
  curl http://localhost:8082/health
"@ -ForegroundColor Yellow
