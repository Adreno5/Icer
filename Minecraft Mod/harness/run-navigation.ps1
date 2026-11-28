# Compile and run the exact navigation sources. No Loom, Minecraft or JUnit required.
[CmdletBinding()]
param([string]$JdkHome = $env:JAVA_HOME, [switch]$Courses)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
if (-not $JdkHome) {
    $jdk = Get-ChildItem (Join-Path $HOME '.jdks') -Directory -Filter '*25*' -ErrorAction SilentlyContinue | Select-Object -First 1
    $JdkHome = if ($jdk) { $jdk.FullName } else { Split-Path -Parent (Split-Path -Parent (Get-Command javac).Source) }
}
$java = Join-Path $JdkHome 'bin/java.exe'
$prop = Get-Content (Join-Path $root 'build.gradle') -Raw
$version = [regex]::Match($prop, 'id "org.jetbrains.kotlin.jvm" version "([^"]+)"').Groups[1].Value
$out = Join-Path $root 'build/navigation-harness'
New-Item -ItemType Directory -Force $out | Out-Null
$jar = Join-Path $out 'navigation.jar'
$sources = @(Get-ChildItem (Join-Path $root 'src/main/kotlin/adreno/turneler/navigation'),(Join-Path $root 'src/harness/kotlin') -Recurse -Filter '*.kt' | ForEach-Object FullName)
$compiler = Get-Command kotlinc -ErrorAction SilentlyContinue
Push-Location $root
try {
    if ($compiler) {
        & $compiler.Source -jvm-target 25 -jdk-home $JdkHome -include-runtime -d $jar @sources
        $cp = $jar
    } else {
        $caches = @($env:GRADLE_RO_DEP_CACHE, "${env:GRADLE_USER_HOME}/caches", "$HOME/.gradle/caches") | Where-Object { $_ -and (Test-Path -LiteralPath "$_/modules-2/files-2.1") }
        function Artifact([string]$group, [string]$name, [string]$v) {
            foreach ($c in $caches) {
                $hit = Get-ChildItem -LiteralPath "$c/modules-2/files-2.1/$group/$name/$v" -Recurse -Filter "$name-$v.jar" -ErrorAction SilentlyContinue | Select-Object -First 1
                if ($hit) { return $hit.FullName }
            }
            throw "Missing cached ${group}:${name}:${v}. Install kotlinc or warm the project's Gradle cache."
        }
        $stdlib = Artifact 'org.jetbrains.kotlin' 'kotlin-stdlib' $version
        $libs = @($stdlib)
        foreach ($k in 'compiler-embeddable','build-tools-api','script-runtime','daemon-embeddable') { $libs += Artifact 'org.jetbrains.kotlin' "kotlin-$k" $version }
        $libs += Artifact 'org.jetbrains.kotlin' 'kotlin-reflect' '1.6.10'
        $libs += Artifact 'org.jetbrains.kotlinx' 'kotlinx-coroutines-core-jvm' '1.8.0'
        $libs += Artifact 'org.jetbrains' 'annotations' '13.0'
        & $java -cp ($libs -join [IO.Path]::PathSeparator) org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -jvm-target 25 -classpath $stdlib -d $jar @sources
        $cp = $jar + [IO.Path]::PathSeparator + $stdlib
    }
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    & $java -cp $cp adreno.turneler.navigation.NavigationHarness
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    if ($Courses) { & $java -cp $cp adreno.turneler.navigation.CourseReplay }
    exit $LASTEXITCODE
} finally { Pop-Location }
