param(
    [Parameter(Mandatory = $true)][string]$Repo,
    [Parameter(Mandatory = $true)][string]$FilePath,
    [Parameter(Mandatory = $true)][string]$OutFile,
    [int]$Connections = 12
)

$ErrorActionPreference = 'Stop'
$api = "https://www.modelscope.cn/api/v1/models/$Repo/repo?Revision=master&FilePath=$FilePath"

Write-Host "resolve: $api"
$headers = & curl.exe -s -D - -o NUL "$api"
$loc = ($headers | Select-String -Pattern '^Location:' | Select-Object -Last 1)
if (-not $loc) { throw "no redirect location" }
$loc = $loc.ToString().Substring(9).Trim()
if (-not $loc) { throw "empty redirect location" }

$rangeHeaders = & curl.exe -s -L -r 0-0 -D - -o NUL "$loc"
$contentRange = ($rangeHeaders | Select-String -Pattern '^Content-Range:' | Select-Object -Last 1)
if (-not $contentRange) { throw "no Content-Range" }
$contentRange = $contentRange.ToString().Trim()
$total = [int64]($contentRange -replace '.*/\s*', '')
if ($total -le 0) { throw "invalid total size: $contentRange" }

$dir = Split-Path -Parent $OutFile
if ($dir) { New-Item -ItemType Directory -Force -Path $dir | Out-Null }
$tmpPrefix = "$OutFile.part"
Get-ChildItem "$tmpPrefix*" -ErrorAction SilentlyContinue | Remove-Item -Force
Remove-Item $OutFile -Force -ErrorAction SilentlyContinue

$n = [Math]::Max(1, $Connections)
$chunk = [int64][Math]::Ceiling($total / $n)
Write-Host ("total={0} bytes, connections={1}, chunk={2}" -f $total, $n, $chunk)

$procs = New-Object System.Collections.Generic.List[object]
$expected = @{}
for ($i = 0; $i -lt $n; $i++) {
    $start = [int64]$i * $chunk
    $end = [Math]::Min($total - 1, $start + $chunk - 1)
    if ($start -gt $end) { continue }
    $part = "$tmpPrefix$i"
    $len = $end - $start + 1
    $expected[$i] = $len
    Write-Host ("part {0}: {1}-{2} ({3} bytes)" -f $i, $start, $end, $len)
    $p = Start-Process -FilePath "curl.exe" -ArgumentList @(
        '-s', '-L', '--retry', '5', '--retry-delay', '2',
        '-r', "$start-$end", '-o', $part, $loc
    ) -NoNewWindow -PassThru
    $procs.Add($p)
}

foreach ($p in $procs) { $p.WaitForExit() }

$bad = @()
foreach ($i in $expected.Keys) {
    $part = "$tmpPrefix$i"
    if (-not (Test-Path $part)) { $bad += "${i}: missing"; continue }
    $actual = (Get-Item $part).Length
    if ($actual -ne $expected[$i]) { $bad += "${i}: $actual != $($expected[$i])" }
}
if ($bad.Count -gt 0) {
    Write-Warning ("parts failed: " + ($bad -join '; '))
    throw "download incomplete"
}

Write-Host "merge parts ..."
$out = [System.IO.File]::Create($OutFile)
try {
    for ($i = 0; $i -lt $n; $i++) {
        $part = "$tmpPrefix$i"
        if (-not (Test-Path $part)) { continue }
        $in = [System.IO.File]::OpenRead($part)
        try { $in.CopyTo($out) } finally { $in.Close() }
    }
} finally {
    $out.Close()
}

$final = (Get-Item $OutFile).Length
if ($final -ne $total) { throw "merged size $final != $total" }
Get-ChildItem "$tmpPrefix*" -ErrorAction SilentlyContinue | Remove-Item -Force
Write-Host ("DONE {0} ({1} bytes)" -f $OutFile, $final)
