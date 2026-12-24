#!/usr/bin/env pwsh
<#
.SYNOPSIS
    在没有星露谷游戏本体的机器上，验证 bridge mod 的 C# 代码能否编译（语法层）。

.DESCRIPTION
    为什么需要这个脚本（而不是直接用 scripts/verify-bridge-compile.sh）：
      · verify-bridge-compile.sh 依赖 Docker 镜像 mcr.microsoft.com/dotnet/sdk:6.0，
        而国内镜像加速源普遍不覆盖 mcr 路径，拉不到 —— 实测 docker.1panel.live
        与 docker.m.daocloud.io 对该镜像均 FAIL。
      · 本脚本用**宿主机**的 .NET SDK 完成同一件事，不碰 Docker。
      · 前提只有一条：宿主装了 .NET SDK 6.0+（net6.0 targeting pack 由 SDK 还原）。

    验证逻辑与 Docker 版完全一致：
      1. 编译 bridge/.stub-build/StubAssemblies.cs 成桩程序集；
      2. 把桩 dll 铺成「游戏目录」的形状（同名 dll）；
      3. 用该目录当 GamePath 编译 bridge。

    能证明：C# 语法完整、命名空间正确、类型引用形式自洽、csproj 合法、NuGet 可还原。
    不能证明：真实 SMAPI / 星露谷的 API 签名确实存在。见 bridge/README.md §5。

    重要：本脚本产出的 dll **绝对不能投放**。它引用的是 gamepathstub 而不是真实的
    StardewModdingAPI / Stardew Valley，放进 SMAPI 的 Mods 目录会加载失败。
    可部署的 dll 只能在装有正版游戏的机器上，用
    `dotnet build bridge -p:GamePath="<游戏目录>"` 产出。

.PARAMETER Keep
    保留中间的桩构建目录（默认保留，因为它是 gitignore 的构建产物，不影响仓库）。

.EXAMPLE
    pwsh scripts/verify-bridge-compile-host.ps1
#>
[CmdletBinding()]
param(
    [switch]$Keep
)

$ErrorActionPreference = 'Stop'

$repoRoot   = Split-Path -Parent $PSScriptRoot
$bridgeDir  = Join-Path $repoRoot 'bridge'
$stubDir    = Join-Path $bridgeDir '.stub-build'
$outDir     = Join-Path $stubDir 'game-path'
$projDir    = Join-Path $stubDir 'proj'
$csprojPath = Join-Path $bridgeDir 'stardew-platform-bridge.csproj'

if (-not (Get-Command dotnet -ErrorAction SilentlyContinue)) {
    Write-Host '缺少 dotnet：本脚本需要宿主机安装 .NET SDK 6.0+。' -ForegroundColor Red
    Write-Host '如果只能用 Docker，改用 scripts/verify-bridge-compile.sh（需要能拉 mcr 镜像）。'
    exit 1
}

$sdkVersion = (& dotnet --version).Trim()
Write-Host "==> 使用宿主 dotnet $sdkVersion" -ForegroundColor Cyan

# ---------------------------------------------------------------------------
Write-Host ''
Write-Host '==> 1/3 编译桩程序集' -ForegroundColor Cyan
Remove-Item -Recurse -Force $outDir, $projDir -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path (Join-Path $outDir 'smapi-internal'), $projDir | Out-Null

$stubCsproj = @'
<Project Sdk="Microsoft.NET.Sdk">
  <PropertyGroup>
    <TargetFramework>net6.0</TargetFramework>
    <AssemblyName>gamepathstub</AssemblyName>
    <EnableDefaultCompileItems>false</EnableDefaultCompileItems>
    <NoWarn>CS0649;CS0169;CS8632;CS8618</NoWarn>
    <CheckEolTargetFramework>false</CheckEolTargetFramework>
  </PropertyGroup>
  <ItemGroup>
    <Compile Include="../StubAssemblies.cs" />
  </ItemGroup>
</Project>
'@
Set-Content -Path (Join-Path $projDir 'stub.csproj') -Value $stubCsproj -Encoding UTF8

$stubLog = & dotnet build (Join-Path $projDir 'stub.csproj') -c Release -o $outDir 2>&1 | Out-String
$stubDll = Join-Path $outDir 'gamepathstub.dll'
if (-not (Test-Path $stubDll)) {
    Write-Host '❌ 桩程序集未能产出，编译日志：' -ForegroundColor Red
    Write-Host $stubLog
    exit 1
}
Write-Host "    桩程序集 OK：$stubDll" -ForegroundColor Green

# ---------------------------------------------------------------------------
Write-Host ''
Write-Host '==> 2/3 把桩产物铺成游戏目录形状' -ForegroundColor Cyan
$assemblyNames = @(
    'Stardew Valley',
    'StardewModdingAPI',
    'xTile',
    'MonoGame.Framework',
    'StardewValley.GameData',
    'SMAPI.Toolkit.CoreInterfaces'
)
foreach ($name in $assemblyNames) {
    Copy-Item $stubDll (Join-Path $outDir "$name.dll") -Force
}
Copy-Item $stubDll (Join-Path $outDir 'smapi-internal/0Harmony.dll') -Force
Write-Host "    已铺设 $($assemblyNames.Count + 1) 个桩 dll" -ForegroundColor Green

# ---------------------------------------------------------------------------
Write-Host ''
Write-Host '==> 3/3 编译 bridge mod（指向桩游戏目录）' -ForegroundColor Cyan
Push-Location $bridgeDir
try {
    $buildLog = & dotnet build $csprojPath `
        -c Release `
        "-p:GamePath=$outDir" `
        "-p:EnableModDeploy=false" `
        "-p:EnableModZip=false" 2>&1 | Out-String
    $buildExit = $LASTEXITCODE
}
finally {
    Pop-Location
}

# 只展示关键行，成败以真实退出码为准（不能靠 grep 判断）
$keyLines = $buildLog -split "`r?`n" | Where-Object {
    $_ -match 'error|warning CS|Build succeeded|Build FAILED|个错误|个警告|生成成功|生成失败'
}
$keyLines | Select-Object -First 40 | ForEach-Object { Write-Host "    $_" }

Write-Host ''
$failed = ($buildExit -ne 0) -or ($buildLog -match 'error CS|error NU|Build FAILED|生成失败')
if (-not $failed) {
    Write-Host '✅ 语法层编译通过（宿主 dotnet）。' -ForegroundColor Green
    Write-Host '   ⚠️  这不等于 API 正确：桩只证明类型引用形式自洽。'
    Write-Host '   真实 API 校验仍需在装有星露谷的机器上做（见 bridge/README.md §5）。'
    Write-Host '   ⚠️  本次产出的 dll 引用了 gamepathstub，**不可投放**。'
    if (-not $Keep) {
        Write-Host '   （-Keep 未指定，但构建目录是 gitignore 的产物，已保留）'
    }
    exit 0
}
else {
    Write-Host '❌ 编译失败。请分辨错误来源：' -ForegroundColor Red
    Write-Host '   · CS0246/CS1061/CS0115 提到桩里没有的类型或成员 → 补 .stub-build/StubAssemblies.cs'
    Write-Host '   · 其他错误 → 很可能是 bridge 代码本身的真实问题'
    exit 1
}
