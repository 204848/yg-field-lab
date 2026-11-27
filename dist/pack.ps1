<#
.SYNOPSIS
    打包 NTM Cursed Addon：把已构建的 jar 复制进 dist\，并把简体中文资源包重新压成 zip。

.DESCRIPTION
    本脚本只做「搬运 + 压缩」，不调用 gradle、不编译、不启动游戏。
    版本号默认从 buildscript.properties 的 modVersion 读取（读不到时回退 mcmod.info 的 version 字段）。

    产物：
      dist\NTM_Cursed_Edition-CE_Addon-<version>.jar
      dist\NTM-Cursed-Addon-zh_cn-ResourcePack.zip

.PARAMETER Jar
    要打包的 jar。相对路径按仓库根目录解析（即 dist 的上一级）。
    默认：build\libs\NTM_Cursed_Edition-CE_Addon.jar
    若该路径不存在，脚本会自动去 build\libs\ 里找最新的 NTM_Cursed_Edition-*.jar
    （跳过 -sources / -dev / -api / -javadoc / -shadow 这些附属产物）。

.PARAMETER Version
    手动指定版本号。省略时自动读取（默认 1.5.1.8-cursed-ff2）。

.PARAMETER NoLangSync
    跳过「把 src 里的 zh_cn.lang 同步进 dist\resourcepack_zh_cn」这一步。
    默认会同步，避免资源包 zip 里躺着旧的、缺条目的语言文件。

.PARAMETER NoResourcePack
    只复制 jar，不重打资源包 zip。

.EXAMPLE
    pwsh -File dist\pack.ps1

.EXAMPLE
    pwsh -File dist\pack.ps1 -Jar build\libs\NTM_Cursed_Edition-1.5.1.8-cursed-ff2.jar

.EXAMPLE
    pwsh -File dist\pack.ps1 -WhatIf

.NOTES
    -WhatIf 支持说明（已实现，不只是注释）：
        脚本声明了 [CmdletBinding(SupportsShouldProcess = $true)]，所以 -WhatIf / -Confirm 是真的生效的
        ——每个写盘动作（Copy-Item、Remove-Item、ZipFile::CreateFromDirectory）都先过
        $PSCmdlet.ShouldProcess。加 -WhatIf 只会打印「将要做什么」，一个字节都不会动；
        加 -Confirm 则每个动作都会问你一次。想连删除旧 zip 都看清楚，就 -WhatIf -Verbose。

    资源包 zip 约定：
        - 内部路径分隔符统一是 '/'（zip 规范只认正斜杠）；
        - pack.mcmeta 直接躺在 zip 根部 —— 靠 CreateFromDirectory 的 includeBaseDirectory = $false 实现，
          千万别改成 $true，否则会多套一层 resourcepack_zh_cn\ 目录，游戏就认不出来了；
        - 注意 Windows PowerShell（.NET Framework）的 CreateFromDirectory 会把条目名写成反斜杠，
          游戏读不出来。脚本里 New-ZipFromDirectory 会检测并自动用 '/' 重打一遍，别把那段删了。

    重打 zip 前会先删掉同名旧文件，因为 CreateFromDirectory 遇到已存在的目标 zip 会直接抛异常。
#>

[CmdletBinding(SupportsShouldProcess = $true)]
param(
    [string]$Jar = 'build\libs\NTM_Cursed_Edition-CE_Addon.jar',
    [string]$Version,
    [switch]$NoLangSync,
    [switch]$NoResourcePack
)

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem

$DistDir  = $PSScriptRoot
$RepoRoot = Split-Path -Parent $DistDir
$PackDir  = Join-Path $DistDir 'resourcepack_zh_cn'
$ZipPath  = Join-Path $DistDir 'NTM-Cursed-Addon-zh_cn-ResourcePack.zip'

function Get-ModVersion {
    param([string]$Root)

    $props = Join-Path $Root 'buildscript.properties'
    if (Test-Path -LiteralPath $props) {
        foreach ($line in [IO.File]::ReadAllLines($props)) {
            if ($line -match '^\s*modVersion\s*=\s*(.+?)\s*$') {
                $value = $Matches[1].Trim()
                if ($value) { return $value }
            }
        }
    }

    $mcmod = Join-Path $Root 'src\main\resources\mcmod.info'
    if (Test-Path -LiteralPath $mcmod) {
        $text = [IO.File]::ReadAllText($mcmod)
        if ($text -match '"version"\s*:\s*"([^"$]+)"') { return $Matches[1] }
    }

    return 'UNKNOWN'
}

function Resolve-JarPath {
    param([string]$Path, [string]$Root)

    if (-not [IO.Path]::IsPathRooted($Path)) { $Path = Join-Path $Root $Path }
    if (Test-Path -LiteralPath $Path) { return (Resolve-Path -LiteralPath $Path).Path }

    $libs = Join-Path $Root 'build\libs'
    if (Test-Path -LiteralPath $libs) {
        $candidate = Get-ChildItem -LiteralPath $libs -Filter 'NTM_Cursed_Edition-*.jar' -File -ErrorAction SilentlyContinue |
            Where-Object { $_.Name -notmatch '-(sources|dev|api|javadoc|shadow)\.jar$' } |
            Sort-Object LastWriteTime -Descending |
            Select-Object -First 1
        if ($candidate) { return $candidate.FullName }
    }

    return $null
}

function New-ZipFromDirectory {
    param([string]$SourceDir, [string]$ZipPath)

    # 先按题目要求走官方便捷方法：includeBaseDirectory = $false 让 pack.mcmeta 躺在根部
    if (Test-Path -LiteralPath $ZipPath) { Remove-Item -LiteralPath $ZipPath -Force }
    [System.IO.Compression.ZipFile]::CreateFromDirectory(
        $SourceDir,
        $ZipPath,
        [System.IO.Compression.CompressionLevel]::Optimal,
        $false
    )

    # 坑：Windows PowerShell（.NET Framework）的 CreateFromDirectory 会把分隔符写成反斜杠，
    # 而 zip 规范和 Minecraft 只认 '/'。凡是条目名里出现 '\' 就按 '/' 重打一遍。
    $needsFix = $false
    $probe = [System.IO.Compression.ZipFile]::OpenRead($ZipPath)
    try {
        foreach ($entry in $probe.Entries) {
            if ($entry.FullName.Contains('\')) { $needsFix = $true; break }
        }
    } finally {
        $probe.Dispose()
    }
    if (-not $needsFix) { return }

    if (Test-Path -LiteralPath $ZipPath) { Remove-Item -LiteralPath $ZipPath -Force }
    $root = (Resolve-Path -LiteralPath $SourceDir).Path.TrimEnd('\', '/')
    $stream = [System.IO.File]::Create($ZipPath)
    try {
        $archive = New-Object System.IO.Compression.ZipArchive(
            $stream,
            [System.IO.Compression.ZipArchiveMode]::Create,
            $false
        )
        try {
            foreach ($file in Get-ChildItem -LiteralPath $root -Recurse -File) {
                $rel = $file.FullName.Substring($root.Length).TrimStart('\', '/').Replace('\', '/')
                [void][System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
                    $archive,
                    $file.FullName,
                    $rel,
                    [System.IO.Compression.CompressionLevel]::Optimal
                )
            }
        } finally {
            $archive.Dispose()
        }
    } finally {
        $stream.Dispose()
    }
}

if (-not $Version) { $Version = Get-ModVersion -Root $RepoRoot }
Write-Host "== NTM Cursed Addon 打包 ==" -ForegroundColor Cyan
Write-Host "仓库根目录 : $RepoRoot"
Write-Host "版本号     : $Version"

# ---------------------------------------------------------------- 1. jar
$jarSrc = Resolve-JarPath -Path $Jar -Root $RepoRoot
if (-not $jarSrc) {
    Write-Warning "找不到 jar：$Jar"
    Write-Warning "build\libs\ 里也没有可用的 NTM_Cursed_Edition-*.jar。先跑构建，再来打包。"
    exit 1
}

$outName = if ($Version -eq 'UNKNOWN') { Split-Path -Leaf $jarSrc } else { "NTM_Cursed_Edition-CE_Addon-$Version.jar" }
$jarDst  = Join-Path $DistDir $outName

Write-Host "源 jar     : $jarSrc"
if ($PSCmdlet.ShouldProcess($jarDst, '复制 jar 到 dist')) {
    Copy-Item -LiteralPath $jarSrc -Destination $jarDst -Force
    $size = (Get-Item -LiteralPath $jarDst).Length
    Write-Host ("jar 输出   : {0}  ({1:N1} KB)" -f $jarDst, ($size / 1KB))
}

# ---------------------------------------------------------------- 2. 资源包
if ($NoResourcePack) {
    Write-Host "资源包     : 已按 -NoResourcePack 跳过"
} elseif (-not (Test-Path -LiteralPath $PackDir)) {
    Write-Warning "资源包源目录不存在：$PackDir（跳过重打 zip）"
} else {
    $mcmeta = Join-Path $PackDir 'pack.mcmeta'
    if (-not (Test-Path -LiteralPath $mcmeta)) {
        throw "资源包缺少 pack.mcmeta：$mcmeta —— 这个 zip 打出来游戏也认不了。"
    }

    if (-not $NoLangSync) {
        $langSrc = Join-Path $RepoRoot 'src\main\resources\assets\leafia\lang\zh_cn.lang'
        $langDst = Join-Path $PackDir 'assets\leafia\lang\zh_cn.lang'
        if (Test-Path -LiteralPath $langSrc) {
            if ($PSCmdlet.ShouldProcess($langDst, '同步 zh_cn.lang 到资源包目录')) {
                New-Item -ItemType Directory -Force -Path (Split-Path -Parent $langDst) | Out-Null
                Copy-Item -LiteralPath $langSrc -Destination $langDst -Force
                Write-Host "语言文件   : 已同步 src -> resourcepack_zh_cn"
            }
        } else {
            Write-Warning "找不到源语言文件：$langSrc（跳过同步）"
        }
    }

    if ($PSCmdlet.ShouldProcess($ZipPath, '重打资源包 zip')) {
        New-ZipFromDirectory -SourceDir $PackDir -ZipPath $ZipPath
        $zipSize = (Get-Item -LiteralPath $ZipPath).Length
        Write-Host ("资源包输出 : {0}  ({1:N1} KB)" -f $ZipPath, ($zipSize / 1KB))
    }
}

Write-Host ""
Write-Host "== 完成 ==" -ForegroundColor Green
Write-Host "下一步（手动，不在本脚本里）：把两个产物丢进 .minecraft\mods / resourcepacks 实测一遍。"
