param(
  [string]$Version = "1.0",
  [string]$AppName = "DesktopPet",
  [ValidateSet("app-image", "exe", "msi")]
  [string]$PackageType = "app-image",

  # Module mode: all (safe, larger) | auto (jdeps)
  [ValidateSet("all", "auto")]
  [string]$ModuleMode = "auto",

  # Extra JDK modules to include (comma-separated)
  [string]$ExtraModules = "",

  # jpackage icon (.ico on Windows). If empty, defaults to src/main/resources/fun/vignachu/pet/icon.ico
  [string]$IconPath = "",

  # Whether to bundle plugins into the packaged app.
  # Default: false (export plugins separately).
  [switch]$BundlePlugins,

  # Whether to export plugins into a separate folder under dist/.
  # Default: true.
  [bool]$ExportPlugins = $true,

  # Output folder for exported plugins. If empty, defaults to dist/plugins-<Version>/
  [string]$ExportPluginsDir = ""
)

$ErrorActionPreference = "Stop"

$scriptStart = Get-Date

$root = Split-Path -Parent $PSScriptRoot
$dist = Join-Path $root "dist"

# Collect JDK module requirements declared by plugins
$pluginModuleDeps = @()
$pluginManifests = @()
$devPluginsDir = Join-Path $root "dev-plugins"
if (Test-Path $devPluginsDir) {
  $pluginManifests += Get-ChildItem -Path $devPluginsDir -Filter "plugin.json" -Recurse -File -ErrorAction SilentlyContinue
}
foreach ($mf in $pluginManifests) {
  try {
    $json = Get-Content -Raw -Encoding UTF8 -Path $mf.FullName | ConvertFrom-Json
    $mods = $json.jdkModules
    if ($mods -is [string]) {
      if (-not [string]::IsNullOrWhiteSpace($mods)) { $pluginModuleDeps += $mods }
    } elseif ($mods -is [System.Array]) {
      foreach ($m in $mods) {
        if ($m -ne $null -and "${m}".Trim() -ne "") { $pluginModuleDeps += "${m}".Trim() }
      }
    }
  } catch {
    Write-Host "  ! Failed to read plugin manifest: $($mf.FullName)" -ForegroundColor Yellow
  }
}

New-Item -ItemType Directory -Force -Path $dist | Out-Null

Write-Host "[1/4] Build host app jar" -ForegroundColor Cyan
Set-Location $root
mvn -DskipTests clean package

Write-Host "[2/4] Prepare app input folder for jpackage" -ForegroundColor Cyan
$appInput = Join-Path $root "target\app"
Remove-Item -Recurse -Force -ErrorAction SilentlyContinue $appInput
New-Item -ItemType Directory -Force -Path $appInput | Out-Null

# Copy main jar
Copy-Item -Force (Join-Path $root "target\desktop-pet-$Version.jar") (Join-Path $appInput "desktop-pet-$Version.jar")

# Copy runtime deps (incl. JavaFX + Jackson) into the same input folder
mvn -DskipTests -q dependency:copy-dependencies -DincludeScope=runtime -DoutputDirectory="$appInput"

Write-Host "[3/4] Build Windows package with bundled runtime (jpackage)" -ForegroundColor Cyan
$dest = $dist
$jpackage = "jpackage"

$defaultIcon = Join-Path $root "src\main\resources\fun\vignachu\pet\icon.ico"
$iconToUse = if (![string]::IsNullOrWhiteSpace($IconPath)) { $IconPath } else { $defaultIcon }
$iconArgs = @()
if (Test-Path $iconToUse) {
  $iconArgs = @("--icon", $iconToUse)
  Write-Host "  + Using jpackage icon: $iconToUse" -ForegroundColor Green
} else {
  Write-Host "  ! Icon not found (skip --icon): $iconToUse" -ForegroundColor Yellow
}

if ($PackageType -eq "app-image") {
  $existing = Join-Path $dest $AppName
  if (Test-Path $existing) {
    Remove-Item -Recurse -Force $existing
  }
}

$jpackageArgs = @(
  "--type", $PackageType,
  "--name", $AppName,
  "--app-version", $Version,
  "--dest", $dest,
  "--input", $appInput,
  "--main-jar", "desktop-pet-$Version.jar",
  "--main-class", "fun.vignachu.pet.Launcher",
  "--java-options", "-Dfile.encoding=UTF-8",
  "--module-path", "$appInput"
)

if ($ModuleMode -eq "all") {
  Write-Host "  + Module mode: ALL-MODULE-PATH (可能在含自动模块时失败，建议使用 -ModuleMode auto)" -ForegroundColor Yellow
  $jpackageArgs += @("--add-modules", "ALL-MODULE-PATH")
} else {
  # Auto-detect required JDK modules via jdeps
  $mainJar = Join-Path $appInput "desktop-pet-$Version.jar"
  $moduleDeps = $null
  try {
    $moduleDeps = & jdeps --ignore-missing-deps --multi-release 17 --print-module-deps --class-path "$appInput\*" $mainJar
  } catch {
    $moduleDeps = $null
  }

  if ([string]::IsNullOrWhiteSpace($moduleDeps)) {
    $moduleDeps = "javafx.controls,javafx.fxml,java.desktop,java.logging"
    Write-Host "  ! jdeps failed, fallback modules: $moduleDeps" -ForegroundColor Yellow
  } else {
    Write-Host "  + jdeps modules: $moduleDeps" -ForegroundColor Green
  }

  # Ensure required JDK modules for runtime/plugin reflection
  $extraList = @("java.logging", "java.management")
  if ($pluginModuleDeps.Count -gt 0) {
    $extraList += $pluginModuleDeps
  }
  if (-not [string]::IsNullOrWhiteSpace($ExtraModules)) {
    $extraList += ($ExtraModules -split ",")
  }
  $moduleList = $moduleDeps -split "," | ForEach-Object { $_.Trim() } | Where-Object { $_ -ne "" }
  foreach ($m in $extraList) {
    $mm = "$m".Trim()
    if ($mm -ne "" -and -not ($moduleList -contains $mm)) {
      $moduleList += $mm
    }
  }
  $moduleDeps = ($moduleList | Select-Object -Unique) -join ","

  $jpackageArgs += @("--add-modules", $moduleDeps)
}

& $jpackage @jpackageArgs @iconArgs
if ($LASTEXITCODE -ne 0) {
  throw "jpackage failed with exit code $LASTEXITCODE. See console output above."
}

Write-Host "[3.5/4] Copy default skins to dist" -ForegroundColor Cyan

$appHome = $dest
if ($PackageType -eq "app-image") {
  $appHome = Join-Path $dest $AppName
}

# Verify jpackage output exists before copying skins/plugins
if ($PackageType -eq "app-image") {
  if (-not (Test-Path $appHome)) {
    throw "App image not found: $appHome"
  }
} else {
  $pkg = Get-ChildItem -Path $dest -Filter "$AppName*.$PackageType" -File -ErrorAction SilentlyContinue | Select-Object -First 1
  if ($null -eq $pkg) {
    throw "Package not found in $dest (type=$PackageType)"
  }
}

# 清理旧的版本号 exe/ico（避免保留多套文件）
Get-ChildItem -Path $appHome -Filter "$AppName-*.exe" -File -ErrorAction SilentlyContinue | Remove-Item -Force -ErrorAction SilentlyContinue
Get-ChildItem -Path $appHome -Filter "$AppName-*.ico" -File -ErrorAction SilentlyContinue | Remove-Item -Force -ErrorAction SilentlyContinue

# Packaged app plugins folder (portable friendly). Create empty folder for user-installed plugins.
$pluginsOut = Join-Path $appHome "plugins"
New-Item -ItemType Directory -Force -Path $pluginsOut | Out-Null
Remove-Item -Recurse -Force -ErrorAction SilentlyContinue (Join-Path $pluginsOut "*")

# Separate plugins export folder (for distributing plugins independently)
$pluginsExportOut = $null
if ($ExportPlugins) {
  if (![string]::IsNullOrWhiteSpace($ExportPluginsDir)) {
    $pluginsExportOut = $ExportPluginsDir
  } else {
    $pluginsExportOut = Join-Path $dist ("plugins-" + $Version)
  }
  New-Item -ItemType Directory -Force -Path $pluginsExportOut | Out-Null
  Remove-Item -Recurse -Force -ErrorAction SilentlyContinue (Join-Path $pluginsExportOut "*")
}

$skinsSrc = Join-Path $root "skins"
$skinsDst = Join-Path $appHome "skins"
New-Item -ItemType Directory -Force -Path $skinsDst | Out-Null

# Always include at least the default 'defo' skin
$defoSrc = Join-Path $skinsSrc "defo"
if (Test-Path $defoSrc) {
  Copy-Item -Recurse -Force $defoSrc $skinsDst
  Write-Host "  + Included skin: defo" -ForegroundColor Green
} else {
  Write-Host "  ! Missing skins/defo in repo; cannot bundle default skin" -ForegroundColor Yellow
}

# Also include Akong skin by default (if present)
$akongSrc = Join-Path $skinsSrc "Akong"
if (Test-Path $akongSrc) {
  Copy-Item -Recurse -Force $akongSrc $skinsDst
  Write-Host "  + Included skin: Akong" -ForegroundColor Green
} else {
  Write-Host "  ! Missing skins/Akong in repo; skip" -ForegroundColor Yellow
}

Write-Host "[4/4] Build external plugin jars and export" -ForegroundColor Cyan

$pluginProjects = @()

# Preferred: dev-plugins folder
$devPlugins = Join-Path $root "dev-plugins"
if (Test-Path $devPlugins) {
  $pluginProjects += Get-ChildItem -Path $devPlugins -Directory | Where-Object {
    (Test-Path (Join-Path $_.FullName "pom.xml")) -and ($_.Name -ne "plugin-template")
  }
}

$pluginProjects = $pluginProjects | Sort-Object -Property FullName -Unique

if ($pluginProjects.Count -eq 0) {
  Write-Host "No plugin projects found (expected folders like plugin-xxx with a pom.xml)." -ForegroundColor Yellow
} else {
  foreach ($proj in $pluginProjects) {
    Write-Host "- Building plugin project: $($proj.Name)" -ForegroundColor Cyan
    Set-Location $proj.FullName
    mvn -DskipTests clean package

    $targetDir = Join-Path $proj.FullName "target"
    $jars = @()
    if (Test-Path $targetDir) {
      $jars = Get-ChildItem -Path $targetDir -Filter "*-$Version.jar" -File -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -notmatch "(original-|sources|javadoc)" }
      if ($jars.Count -eq 0) {
        $jars = Get-ChildItem -Path $targetDir -Filter "*.jar" -File -ErrorAction SilentlyContinue |
          Where-Object { $_.Name -notmatch "(original-|sources|javadoc)" }
      }
    }

    if ($jars.Count -eq 0) {
      Write-Host "  ! No jar found in $targetDir" -ForegroundColor Yellow
    } else {
      $manifestPath = Join-Path $proj.FullName "plugin.json"

      if (Test-Path $manifestPath) {
        try {
          $manifest = (Get-Content -Raw -Encoding UTF8 -Path $manifestPath | ConvertFrom-Json)
          $pluginId = "$($manifest.id)".Trim()
        } catch {
          $pluginId = ""
        }

        if (![string]::IsNullOrWhiteSpace($pluginId)) {
          # Export to a separate plugins folder under dist/ by default
          if ($pluginsExportOut -ne $null) {
            $pluginOutDir = Join-Path $pluginsExportOut $pluginId
            New-Item -ItemType Directory -Force -Path $pluginOutDir | Out-Null

            # Pick the first jar as plugin.jar
            $jar = $jars | Select-Object -First 1
            Copy-Item -Force $jar.FullName (Join-Path $pluginOutDir "plugin.jar")
            Copy-Item -Force $manifestPath (Join-Path $pluginOutDir "plugin.json")

            # Also export a zip package for drag-and-drop install
            $zipPath = Join-Path $pluginsExportOut ("$pluginId.zip")
            if (Test-Path $zipPath) {
              Remove-Item -Force -ErrorAction SilentlyContinue $zipPath
            }
            Compress-Archive -Path $pluginOutDir -DestinationPath $zipPath -Force
          }

          Write-Host "  + Exported: $pluginId/plugin.jar" -ForegroundColor Green
          continue
        }
      }

      foreach ($jar in $jars) {
        if ($pluginsExportOut -ne $null) {
          Copy-Item -Force $jar.FullName (Join-Path $pluginsExportOut $jar.Name)
        }
        Write-Host "  + Exported (legacy): $($jar.Name)" -ForegroundColor Green
      }
    }
  }
}

Set-Location $root

Write-Host "Done." -ForegroundColor Green
Write-Host "- Output: $dist" -ForegroundColor Green
Write-Host "- Bundled plugins: (disabled)" -ForegroundColor DarkGray
if ($pluginsExportOut -ne $null) {
  Write-Host "- Exported plugins: $pluginsExportOut" -ForegroundColor Green
} else {
  Write-Host "- Exported plugins: (disabled)" -ForegroundColor DarkGray
}

$elapsed = (Get-Date) - $scriptStart
$elapsedText = $elapsed.ToString("hh\:mm\:ss")
Write-Host "- Total time: $elapsedText" -ForegroundColor Green
