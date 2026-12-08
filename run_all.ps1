# Runs all experiments from the article (~6.5 h total). Safe to stop and start again:
# finished runs are skipped, so it continues where it left off.
#   .\run_all.ps1 -Java "C:\path\to\jdk-25\bin\java.exe"
param([string]$Java = "java")
Set-Location $PSScriptRoot
.\run_benchmarks.ps1 -Java $Java                                                                              # Exp 1 + 3
.\run_benchmarks.ps1 -Java $Java -Configs g1,g1-c1,g1-aot -Duration 40 -ResultsDir results-warmup           # Exp 2
.\run_benchmarks.ps1 -Java $Java -Modes naive -Entities 2000,4000,6000,8000 -Runs 5 -Duration 60 -ResultsDir results-scaling  # Exp 4
Write-Host "ALL DONE"
