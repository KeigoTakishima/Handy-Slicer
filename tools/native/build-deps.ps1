<#
.SYNOPSIS
  libslic3r が必要とする依存ライブラリを Android NDK でビルドする。

.EXAMPLE
  . .\tools\env.ps1
  .\tools\native\build-deps.ps1 -Abi arm64-v8a
  .\tools\native\build-deps.ps1 -Abi arm64-v8a -Only Boost   # 一部だけ作り直す
#>
param(
    [string]$Abi = "arm64-v8a",
    [int]$Api = 29,
    [string[]]$Only = @(),
    [string]$Root = $(if ($env:HS_DEPS_ROOT) { $env:HS_DEPS_ROOT } else { "D:\dev\handy-deps" })
)
# Native tools write progress to stderr; PowerShell 5.1 would treat that as an error under "Stop".
$ErrorActionPreference = "Continue"

$repo = (Resolve-Path "$PSScriptRoot\..\..").Path
$fork = Join-Path $repo "native\bambustudio"
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { "$env:LOCALAPPDATA\Android\Sdk" }
$ndk = (Get-ChildItem "$sdk\ndk" -Directory | Sort-Object { [version]$_.Name } | Select-Object -Last 1).FullName
$cmakeBin = (Get-ChildItem "$sdk\cmake" -Directory | Sort-Object { [version]$_.Name } | Select-Object -Last 1).FullName + "\bin"
$cmake = "$cmakeBin\cmake.exe"
$ninja = "$cmakeBin\ninja.exe"

$downloads = Join-Path $Root "downloads"
$srcRoot = Join-Path $Root "src"
$buildRoot = Join-Path $Root "build\$Abi"
$prefix = Join-Path $Root $Abi
New-Item -ItemType Directory -Force $downloads, $srcRoot, $buildRoot, $prefix | Out-Null

Write-Host "NDK    = $ndk"
Write-Host "CMake  = $cmake"
Write-Host "Prefix = $prefix"

function Get-Source([string]$Name, [string]$Url, [string]$Sha256, [string]$Patch = "") {
    $dir = Join-Path $srcRoot $Name
    if (Test-Path "$dir\.hs-ok") { return $dir }
    $file = Join-Path $downloads ([IO.Path]::GetFileName(([Uri]$Url).AbsolutePath))
    if (-not (Test-Path $file)) {
        Write-Host "download $Url"
        $ProgressPreference = "SilentlyContinue"
        Invoke-WebRequest -Uri $Url -OutFile "$file.part" -UseBasicParsing
        Move-Item "$file.part" $file
    }
    $hash = (Get-FileHash $file -Algorithm SHA256).Hash
    if ($Sha256 -and $hash -ne $Sha256.ToUpper()) { throw "SHA256 mismatch for ${file}: $hash" }
    $tmp = Join-Path $srcRoot "_extract_$Name"
    if (Test-Path $tmp) { Remove-Item -Recurse -Force $tmp }
    if (Test-Path $dir) { Remove-Item -Recurse -Force $dir }
    New-Item -ItemType Directory -Force $tmp | Out-Null
    # Boost has test files whose names Windows cannot create; tar reports them but extracts the rest.
    tar -xf $file -C $tmp; $rc = $LASTEXITCODE
    if ($rc -ne 0) { Write-Warning "tar reported errors for $file (exit $rc); continuing" }
    if (-not (Get-ChildItem $tmp)) { throw "extract failed: $file" }
    $top = Get-ChildItem $tmp
    if ($top.Count -eq 1 -and $top[0].PSIsContainer) { Move-Item $top[0].FullName $dir; Remove-Item $tmp }
    else { Move-Item $tmp $dir }
    if ($Patch) {
        git -C $dir apply --ignore-space-change --whitespace=nowarn $Patch
        if ($LASTEXITCODE -ne 0) { throw "patch failed: $Patch" }
    }
    New-Item -ItemType File "$dir\.hs-ok" | Out-Null
    return $dir
}

function Build-CMake([string]$Name, [string]$SourceDir, [string[]]$CMakeArgs = @()) {
    $bdir = Join-Path $buildRoot $Name
    $common = @(
        "-G", "Ninja",
        "-DCMAKE_MAKE_PROGRAM=$ninja",
        "-DCMAKE_TOOLCHAIN_FILE=$ndk\build\cmake\android.toolchain.cmake",
        "-DANDROID_ABI=$Abi",
        "-DANDROID_PLATFORM=android-$Api",
        "-DANDROID_STL=c++_static",
        "-DCMAKE_BUILD_TYPE=Release",
        "-DCMAKE_INSTALL_PREFIX=$prefix",
        "-DCMAKE_PREFIX_PATH=$prefix",
        "-DCMAKE_FIND_ROOT_PATH=$prefix",
        "-DCMAKE_POSITION_INDEPENDENT_CODE=ON",
        "-DBUILD_SHARED_LIBS=OFF",
        "-DCMAKE_POLICY_VERSION_MINIMUM=3.5"
    )
    Write-Host "==== configure $Name"
    & $cmake -S $SourceDir -B $bdir @common @CMakeArgs
    if ($LASTEXITCODE -ne 0) { throw "configure failed: $Name" }
    Write-Host "==== build $Name"
    & $cmake --build $bdir --parallel
    if ($LASTEXITCODE -ne 0) { throw "build failed: $Name" }
    & $cmake --install $bdir
    if ($LASTEXITCODE -ne 0) { throw "install failed: $Name" }
    New-Item -ItemType File -Force (Join-Path $prefix ".hs-$Name") | Out-Null
}

function Want([string]$Name) {
    if ($Only.Count -gt 0) { return $Only -contains $Name }
    return -not (Test-Path (Join-Path $prefix ".hs-$Name"))
}

# ---- Boost -------------------------------------------------------------------------
if (Want "Boost") {
    $src = Get-Source "boost-1.84.0" "https://github.com/boostorg/boost/releases/download/boost-1.84.0/boost-1.84.0.tar.gz" `
        "4d27e9efed0f6f152dc28db6430b9d3dfb40c0345da7342eaa5a987dde57bd95"
    Build-CMake "Boost" $src @(
        "-DBOOST_EXCLUDE_LIBRARIES=contract;fiber;numpy;wave;test;cobalt;mpi;graph_parallel;python;stacktrace",
        "-DBOOST_LOCALE_ENABLE_ICU=OFF",
        "-DBOOST_IOSTREAMS_ENABLE_BZIP2=OFF",
        "-DBOOST_IOSTREAMS_ENABLE_LZMA=OFF",
        "-DBOOST_IOSTREAMS_ENABLE_ZSTD=OFF",
        "-DBUILD_TESTING=OFF"
    )
}

# ---- oneTBB ------------------------------------------------------------------------
if (Want "TBB") {
    $src = Get-Source "oneTBB-2021.5.0" "https://github.com/oneapi-src/oneTBB/archive/refs/tags/v2021.5.0.zip" `
        "83ea786c964a384dd72534f9854b419716f412f9d43c0be88d41874763e7bb47"
    # With TBB_STRICT=OFF, oneTBB strips "-Werror" out of the NDK's "-Werror=format-security",
    # leaving a stray "=format-security" argument. Keep the NDK flag intact.
    $clang = "$src\cmake\compilers\Clang.cmake"
    $text = Get-Content $clang -Raw
    if ($text -notmatch "# tbb_remove_compile_flag") {
        $text.Replace("tbb_remove_compile_flag(-Werror)", "# tbb_remove_compile_flag(-Werror)") | Set-Content $clang -NoNewline
    }
    Build-CMake "TBB" $src @("-DTBB_TEST=OFF", "-DTBB_STRICT=OFF", "-DTBB_EXAMPLES=OFF")
}

# ---- CGAL (header only, no GMP) ----------------------------------------------------
if (Want "CGAL") {
    $src = Get-Source "cgal-5.4" "https://github.com/CGAL/cgal/archive/refs/tags/v5.4.zip" `
        "d7605e0a5a5ca17da7547592f6f6e4a59430a0bc861948974254d0de43eab4c0" "$fork\deps\CGAL\0001-clang19.patch"
    Build-CMake "CGAL" $src @("-DCGAL_DISABLE_GMP=ON", "-DWITH_GMP=OFF", "-DWITH_MPFR=OFF")
}

# ---- NLopt -------------------------------------------------------------------------
if (Want "NLopt") {
    $src = Get-Source "nlopt-2.5.0" "https://github.com/stevengj/nlopt/archive/v2.5.0.tar.gz" `
        "c6dd7a5701fff8ad5ebb45a3dc8e757e61d52658de3918e38bab233e7fd3b4ae"
    Build-CMake "NLopt" $src @("-DNLOPT_PYTHON=OFF", "-DNLOPT_OCTAVE=OFF", "-DNLOPT_MATLAB=OFF",
        "-DNLOPT_GUILE=OFF", "-DNLOPT_SWIG=OFF", "-DNLOPT_TESTS=OFF", "-DCMAKE_DEBUG_POSTFIX=")
}

# ---- expat (bundled in the fork) ---------------------------------------------------
if (Want "EXPAT") {
    Build-CMake "EXPAT" "$fork\deps\EXPAT\expat" @()
}

# ---- libpng ------------------------------------------------------------------------
if (Want "PNG") {
    $src = Get-Source "libpng-1.6.35" "https://github.com/glennrp/libpng/archive/refs/tags/v1.6.35.zip" `
        "3d22d46c566b1761a0e15ea397589b3a5f36ac09b7c785382e6470156c04247f"
    Build-CMake "PNG" $src @("-DPNG_SHARED=OFF", "-DPNG_STATIC=ON", "-DPNG_TESTS=OFF", "-DPNG_PREFIX=prusaslicer_",
        "-DPNG_ARM_NEON=off", "-DSKIP_INSTALL_PROGRAMS=ON", "-DSKIP_INSTALL_EXECUTABLES=ON")
}

# ---- cereal (header only) ----------------------------------------------------------
if (Want "Cereal") {
    $src = Get-Source "cereal-1.3.0" "https://github.com/USCiLab/cereal/archive/refs/tags/v1.3.0.zip" `
        "71642cb54658e98c8f07a0f0d08bf9766f1c3771496936f6014169d3726d9657"
    Build-CMake "Cereal" $src @("-DJUST_INSTALL_CEREAL=ON", "-DSKIP_PERFORMANCE_COMPARISON=ON", "-DBUILD_TESTS=OFF")
}

# ---- libnoise ----------------------------------------------------------------------
if (Want "libnoise") {
    $src = Get-Source "libnoise-1.0.0" "https://github.com/bambulab/libnoise/archive/refs/tags/v1.0.0.zip" `
        "7aae3433e4c841a1b15ddf40dc995b3d32efb154b92b6796888002e275bff859"
    Build-CMake "libnoise" $src @()
}

Write-Host "done: $prefix"
