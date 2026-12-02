# 检索层 POC 验收检查（§8）
# 用法：
#   powershell -ExecutionPolicy Bypass -File .\scripts\verify-search-poc.ps1
#   powershell -ExecutionPolicy Bypass -File .\scripts\verify-search-poc.ps1 -Base http://127.0.0.1:18082 -RebuildEmbeddings
param(
    [string]$Base = 'http://127.0.0.1:8080',
    [long]$UserId = 1,
    [switch]$RebuildEmbeddings
)

$ErrorActionPreference = 'Stop'

function Show-Json($title, $obj) {
    Write-Host ""
    Write-Host "==> $title" -ForegroundColor Cyan
    $obj | ConvertTo-Json -Depth 8
}

$headers = @{ 'X-User-Id' = "$UserId" }

Show-Json '状态' (Invoke-RestMethod -Uri "$Base/api/search/status" -Headers $headers)

if ($RebuildEmbeddings) {
    Show-Json '嵌入重建入队' (Invoke-RestMethod -Method Post -Uri "$Base/api/search/embeddings/rebuild" -Headers $headers)
}

Show-Json '验收检查' (Invoke-RestMethod -Uri "$Base/api/search/verify" -Headers $headers)

Write-Host ""
Write-Host "说明：check2 要等 TEI 起来、Worker 跑完；check1/3/4/5 不依赖模型。" -ForegroundColor Yellow
