<#
.SYNOPSIS
    将主仓 listen 的开源 Web 远控前端静态资源单向同步到托管部署仓 listen-web/web。

.DESCRIPTION
    以 e:\business\listen\app\src\main\assets\web 为唯一真源，仅同步静态前端文件至目标目录。
    明确通过白名单保护 version.json、_headers、_redirects、_routes.json、robots.txt、
    sitemap.xml 及 .well-known/ 等托管运维专属文件，绝不覆盖或误删。

.PARAMETER TargetDir
    目标静态资源目录，默认为 e:\business\listen-web\web。

.PARAMETER SourceDir
    源静态资源目录，默认为本脚本上级目录下的 app\src\main\assets\web。

.PARAMETER WhatIf
    仅预览将要执行的变更，不实际写入或删除任何文件。
#>
param(
    [string]$TargetDir = 'e:\business\listen-web\web',
    [string]$SourceDir = (Join-Path (Split-Path -Parent $PSScriptRoot) 'app\src\main\assets\web'),
    [switch]$WhatIf
)

$ErrorActionPreference = 'Stop'

# 托管运维专属白名单（大小写不敏感，同步时跳过且绝不删除）
$ProtectedFiles = @(
    'version.json',
    '_headers',
    '_redirects',
    '_routes.json',
    'robots.txt',
    'sitemap.xml'
)
$ProtectedDirPrefixes = @(
    '.well-known/'
)

function Test-IsProtectedPath {
    param([string]$RelPath)
    $normalized = $RelPath.Replace('\', '/').TrimStart('/')
    foreach ($file in $ProtectedFiles) {
        if ($normalized.Equals($file, [System.StringComparison]::OrdinalIgnoreCase)) {
            return $true
        }
    }
    foreach ($prefix in $ProtectedDirPrefixes) {
        if ($normalized.StartsWith($prefix, [System.StringComparison]::OrdinalIgnoreCase)) {
            return $true
        }
    }
    return $false
}

function Get-FileSha256 {
    param([string]$Path)
    return (Get-FileHash -Path $Path -Algorithm SHA256).Hash
}

if (-not (Test-Path -LiteralPath $SourceDir -PathType Container)) {
    Write-Error "源目录不存在：$SourceDir"
    exit 1
}
if (-not (Test-Path -LiteralPath $TargetDir -PathType Container)) {
    Write-Error "目标目录不存在：$TargetDir"
    exit 1
}

$resolvedSource = (Resolve-Path -LiteralPath $SourceDir).Path.TrimEnd('\', '/')
$resolvedTarget = (Resolve-Path -LiteralPath $TargetDir).Path.TrimEnd('\', '/')

if ($resolvedSource.Equals($resolvedTarget, [System.StringComparison]::OrdinalIgnoreCase)) {
    Write-Error "源目录与目标目录不能相同：$resolvedSource"
    exit 1
}

$added = New-Object System.Collections.Generic.List[string]
$updated = New-Object System.Collections.Generic.List[string]
$removed = New-Object System.Collections.Generic.List[string]
$unchanged = New-Object System.Collections.Generic.List[string]
$protectedSkipped = New-Object System.Collections.Generic.List[string]
$sourceSkipped = New-Object System.Collections.Generic.List[string]

$sourceMap = @{}

# 1. 遍历源目录，新增或更新目标文件
Get-ChildItem -LiteralPath $resolvedSource -Recurse -File | ForEach-Object {
    $rel = $_.FullName.Substring($resolvedSource.Length).TrimStart('\', '/').Replace('\', '/')
    if (Test-IsProtectedPath -RelPath $rel) {
        $sourceSkipped.Add($rel)
        return
    }
    $sourceMap[$rel.ToLowerInvariant()] = $true
    $targetPath = Join-Path $resolvedTarget ($rel.Replace('/', '\'))
    if (-not (Test-Path -LiteralPath $targetPath -PathType Leaf)) {
        if (-not $WhatIf) {
            $parentDir = Split-Path -Parent $targetPath
            if (-not (Test-Path -LiteralPath $parentDir -PathType Container)) {
                New-Item -ItemType Directory -Path $parentDir -Force | Out-Null
            }
            Copy-Item -LiteralPath $_.FullName -Destination $targetPath -Force
        }
        $added.Add($rel)
    } else {
        $srcHash = Get-FileSha256 -Path $_.FullName
        $dstHash = Get-FileSha256 -Path $targetPath
        if ($srcHash -ne $dstHash) {
            if (-not $WhatIf) {
                Copy-Item -LiteralPath $_.FullName -Destination $targetPath -Force
            }
            $updated.Add($rel)
        } else {
            $unchanged.Add($rel)
        }
    }
}

# 2. 遍历目标目录，仅清理源目录中不存在且未受保护的过期文件
Get-ChildItem -LiteralPath $resolvedTarget -Recurse -File | ForEach-Object {
    $rel = $_.FullName.Substring($resolvedTarget.Length).TrimStart('\', '/').Replace('\', '/')
    if (Test-IsProtectedPath -RelPath $rel) {
        $protectedSkipped.Add($rel)
        return
    }
    if (-not $sourceMap.ContainsKey($rel.ToLowerInvariant())) {
        if (-not $WhatIf) {
            Remove-Item -LiteralPath $_.FullName -Force
        }
        $removed.Add($rel)
    }
}

# 3. 清理非受保护的空目录（自深向浅）
if (-not $WhatIf) {
    Get-ChildItem -LiteralPath $resolvedTarget -Recurse -Directory |
        Sort-Object { $_.FullName.Length } -Descending |
        ForEach-Object {
            $relDir = $_.FullName.Substring($resolvedTarget.Length).TrimStart('\', '/').Replace('\', '/') + '/'
            if (Test-IsProtectedPath -RelPath $relDir) {
                return
            }
            $children = Get-ChildItem -LiteralPath $_.FullName -Force
            if ($children.Count -eq 0) {
                Remove-Item -LiteralPath $_.FullName -Force
            }
        }
}

# 4. 输出摘要报告
$modeTag = if ($WhatIf) { ' [预览模式 -WhatIf]' } else { '' }
Write-Output "=== Web 前端单向同步完成$modeTag ==="
Write-Output "源目录：$resolvedSource"
Write-Output "目标目录：$resolvedTarget"
Write-Output ("统计：新增 {0} | 更新 {1} | 删除 {2} | 未变更 {3} | 目标受保护跳过 {4}" -f $added.Count, $updated.Count, $removed.Count, $unchanged.Count, $protectedSkipped.Count)

if ($added.Count -gt 0) {
    Write-Output "新增文件："
    $added | Sort-Object | ForEach-Object { Write-Output "  + $_" }
}
if ($updated.Count -gt 0) {
    Write-Output "更新文件："
    $updated | Sort-Object | ForEach-Object { Write-Output "  ~ $_" }
}
if ($removed.Count -gt 0) {
    Write-Output "删除文件："
    $removed | Sort-Object | ForEach-Object { Write-Output "  - $_" }
}
if ($protectedSkipped.Count -gt 0) {
    Write-Output "受保护（已跳过且保留）："
    $protectedSkipped | Sort-Object | ForEach-Object { Write-Output "  * $_" }
}
if ($sourceSkipped.Count -gt 0) {
    Write-Output "源端命中保护规则（已忽略未拷贝）："
    $sourceSkipped | Sort-Object | ForEach-Object { Write-Output "  ! $_" }
}
