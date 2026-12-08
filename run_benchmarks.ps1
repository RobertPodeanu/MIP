<#
.SYNOPSIS
  Compiles the simulation and runs every (mode, entities, GC config) combination several times.

.EXAMPLE
  .\run_benchmarks.ps1                                   # full experiment 1 (takes a while)
  .\run_benchmarks.ps1 -Runs 2 -Duration 20              # quick check
  .\run_benchmarks.ps1 -Configs g1,g1-c1,g1-aot -Duration 40   # experiment 2 (warm-up)
  .\run_benchmarks.ps1 -Entities 2000,4000,6000,8000     # experiment 4 (scalability)
#>
param(
    [string]   $Java     = "",
    [string[]] $Configs  = @("parallel", "g1", "g1-tuned", "zgc", "shenandoah", "shenandoah-gen"),
    [string[]] $Modes    = @("naive", "pooled"),
    [int[]]    $Entities = @(4000),
    [int]      $Runs     = 10,
    [int]      $Duration = 120,
    [int]      $Fps      = 60,
    [string]   $Heap     = "2g",
    [string]   $ResultsDir = "results",
    [switch]   $Jfr
)
$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot

# --- Locate the JDK -----------------------------------------------------------------
if (-not $Java) {
    if ($env:JAVA_HOME) { $Java = Join-Path $env:JAVA_HOME "bin\java.exe" } else { $Java = "java" }
}
$Javac = if ($Java -eq "java") { "javac" } else { Join-Path (Split-Path $Java) "javac.exe" }

# --- GC configurations (same names as in the article's table) -------------------------
$GcFlags = @{
    "parallel"       = @("-XX:+UseParallelGC")
    "g1"             = @("-XX:+UseG1GC")
    "g1-tuned"       = @("-XX:+UseG1GC", "-XX:MaxGCPauseMillis=5")
    "zgc"            = @("-XX:+UseZGC")
    "shenandoah"     = @("-XX:+UseShenandoahGC")
    "shenandoah-gen" = @("-XX:+UseShenandoahGC", "-XX:ShenandoahGCMode=generational")
    # Experiment 2 (JIT warm-up): G1 with only the C1 compiler, and G1 with a Leyden AOT cache.
    "g1-c1"          = @("-XX:+UseG1GC", "-XX:TieredStopAtLevel=1")
    "g1-aot"         = @("-XX:+UseG1GC")
}
foreach ($c in $Configs) { if (-not $GcFlags.ContainsKey($c)) { throw "Unknown config '$c'. Known: $($GcFlags.Keys -join ', ')" } }

# --- Compile ------------------------------------------------------------------------
Write-Host "Compiling with $Javac"
$sources = (Get-ChildItem src -Recurse -Filter *.java).FullName
& $Javac -d out/classes $sources
if ($LASTEXITCODE -ne 0) { throw "javac failed" }

# From here on, failures are detected by exit code: Windows PowerShell 5.1 would otherwise abort
# on any line the JVM writes to stderr (e.g. "Picked up JAVA_TOOL_OPTIONS" during the AOT training run).
$ErrorActionPreference = "Continue"

$common = @("-Xms$Heap", "-Xmx$Heap", "-XX:+AlwaysPreTouch")
$total = $Runs * $Modes.Count * $Entities.Count * $Configs.Count
$i = 0

# Runs are the OUTER loop, so every config is spread over the whole session and slow drift
# of the machine (temperature, background tasks) does not hit one config only.
for ($r = 1; $r -le $Runs; $r++) {
    foreach ($mode in $Modes) {
        foreach ($n in $Entities) {
            foreach ($cfg in $Configs) {
                $i++
                $dir = "$ResultsDir/${mode}_e$n/$cfg"
                # Resume support: the CSV is written only when a run finishes, so an existing one means done.
                if (Test-Path "$dir/run$r.csv") { Write-Host "[$i/$total] skip (done) run $r  $mode  entities=$n  $cfg"; continue }
                New-Item -ItemType Directory -Force $dir | Out-Null
                $jvm = $common + $GcFlags[$cfg] + @("-Xlog:gc*:file=$dir/gc_run$r.log:uptime,level,tags")

                if ($cfg -eq "g1-aot") {
                    $cache = "$ResultsDir/aot/${mode}_e$n.aot"
                    if (-not (Test-Path $cache)) {
                        Write-Host "Training run for AOT cache $cache"
                        New-Item -ItemType Directory -Force "$ResultsDir/aot" | Out-Null
                        & $Java @common -XX:+UseG1GC "-XX:AOTCacheOutput=$cache" -cp out/classes gamebench.Main `
                            --mode $mode --entities $n --duration 30 --out "$ResultsDir/aot/training_${mode}_e$n.csv" 2>&1 | Out-Null
                        if ($LASTEXITCODE -ne 0 -or -not (Test-Path $cache)) { throw "AOT training run failed" }
                    }
                    $jvm += "-XX:AOTCache=$cache"
                }
                if ($Jfr) { $jvm += "-XX:StartFlightRecording=filename=$dir/run$r.jfr,settings=profile" }

                Write-Host ("[{0}/{1}] run {2}  {3}  entities={4}  {5}" -f $i, $total, $r, $mode, $n, $cfg)
                & $Java @jvm -cp out/classes gamebench.Main --mode $mode --entities $n `
                    --duration $Duration --fps $Fps --out "$dir/run$r.csv" 2>&1 | Out-File -Encoding utf8 "$dir/stdout_run$r.txt"
                if ($LASTEXITCODE -ne 0) { throw "Run failed, see $dir/stdout_run$r.txt" }
            }
        }
    }
}
Write-Host "Done. Next: python analyze.py --results $ResultsDir"
