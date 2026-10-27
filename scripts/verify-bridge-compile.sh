#!/usr/bin/env bash
# 用桩程序集验证 bridge mod 的 C# 代码能否编译。
#
# 这是在「没有星露谷游戏本体」的机器上唯一能做的编译验证：
# 证明代码语法、命名空间、类型引用形式自洽，但**不能**证明 API 真实存在。
#
# 为什么需要桩：csproj 里 5 个 <Reference> 指向 $(GamePath)\Stardew Valley.dll 等，
# 没有游戏本体时 MSBuild 直接报 "can't find your game folder"。桩提供同名程序集，
# 让编译能走到「检查我们自己代码」这一步。
#
# 用法：scripts/verify-bridge-compile.sh [--keep]
set -euo pipefail

cd "$(dirname "$0")/.."
BRIDGE_DIR="$PWD/bridge"
STUB_DIR="$BRIDGE_DIR/.stub-build"
OUT_DIR="$STUB_DIR/game-path"
IMAGE="mcr.microsoft.com/dotnet/sdk:6.0"
# 持久化 NuGet 缓存：国内网络直连 nuget.org 会超时，但缓存命中后 restore 只需 2 秒。
# 用命名卷而不是容器内临时目录，否则每次都要重新联网。
NUGET_VOLUME="stardew-bridge-nuget-cache"

if ! docker image inspect "$IMAGE" >/dev/null 2>&1; then
    echo "缺少镜像 $IMAGE，正在拉取…"
    docker pull "$IMAGE"
fi

echo "==> 1/3 编译桩程序集"
rm -rf "$OUT_DIR" "$STUB_DIR/proj"
mkdir -p "$OUT_DIR/smapi-internal"

docker run --rm \
    -v "$STUB_DIR":/stub -w /stub \
    "$IMAGE" bash -lc '
        set -e
        mkdir -p proj && cd proj
        cat > stub.csproj <<EOF
<Project Sdk="Microsoft.NET.Sdk">
  <PropertyGroup>
    <TargetFramework>net6.0</TargetFramework>
    <AssemblyName>gamepathstub</AssemblyName>
    <EnableDefaultCompileItems>false</EnableDefaultCompileItems>
    <NoWarn>CS0649;CS0169;CS8632;CS8618</NoWarn>
  </PropertyGroup>
  <ItemGroup>
    <Compile Include="../StubAssemblies.cs" />
  </ItemGroup>
</Project>
EOF
        dotnet build -c Release -o /stub/game-path 2>&1 | grep -E "error|Error|Build succeeded" | head -12
    '

echo "==> 2/3 把桩产物铺成游戏目录形状"
for name in "Stardew Valley" "StardewModdingAPI" "xTile" "MonoGame.Framework" "StardewValley.GameData" "SMAPI.Toolkit.CoreInterfaces"; do
    cp "$OUT_DIR/gamepathstub.dll" "$OUT_DIR/$name.dll"
done
cp "$OUT_DIR/gamepathstub.dll" "$OUT_DIR/smapi-internal/0Harmony.dll"

echo "==> 3/3 编译 bridge mod（指向桩游戏目录）"
set +e
build_log=$(mktemp)
docker run --rm \
    -v "$BRIDGE_DIR":/src \
    -v "$OUT_DIR":/gamepath:ro \
    -v "$NUGET_VOLUME":/root/.nuget/packages \
    -w /src \
    "$IMAGE" bash -lc '
        set -e
        # 先还原（命中持久化缓存时约 2 秒）；失败再放弃
        dotnet restore 2>&1 | tail -2
        dotnet build --no-restore -p:GamePath=/gamepath -p:EnableModDeploy=false -p:EnableModZip=false 2>&1
    ' > "$build_log" 2>&1
status=$?
set -e

# 只展示关键行，但退出码取 dotnet build 的真实结果（不能靠 grep 判断成败）
grep -E "error|Build succeeded|Build FAILED|Warning\(s\)|Error\(s\)" "$build_log" | head -40

echo ""
if [ "$status" -eq 0 ] && ! grep -q "error CS\|error NU\|Build FAILED" "$build_log"; then
    echo "✅ 语法层编译通过。"
    echo "   ⚠️  这不等于 API 正确：桩只证明类型引用形式自洽。"
    echo "   真实 API 校验仍需在装有星露谷的机器上做（见 bridge/README.md 待实测项）。"
    rm -f "$build_log"
else
    echo "❌ 编译失败。请分辨错误来源："
    echo "   · CS0246/CS1061/CS0115 提到桩里没有的类型或成员 → 补 .stub-build/StubAssemblies.cs"
    echo "   · 其他错误 → 很可能是 bridge 代码本身的真实问题"
    echo "   完整日志：$build_log"
    status=1
fi
exit "$status"
