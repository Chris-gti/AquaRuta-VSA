$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
if (-not $env:JAVA_HOME -or -not (Test-Path "$env:JAVA_HOME\bin\java.exe")) {
    $javaCmd = Get-Command java -ErrorAction SilentlyContinue
    if ($javaCmd -and (Test-Path $javaCmd.Source)) {
        $env:JAVA_HOME = Split-Path (Split-Path $javaCmd.Source -Parent) -Parent
    } else {
        $jdkDir = Get-ChildItem "C:\Program Files\Java\jdk-*" -Directory -ErrorAction SilentlyContinue |
            Where-Object { Test-Path (Join-Path $_.FullName "bin\java.exe") } |
            Sort-Object Name -Descending |
            Select-Object -First 1
        if ($jdkDir) {
            $env:JAVA_HOME = $jdkDir.FullName
        } elseif (Test-Path "C:\Program Files\Java\latest\bin\java.exe") {
            $env:JAVA_HOME = "C:\Program Files\Java\latest"
        }
    }
}
$MvnCmd = Join-Path $ScriptDir ".mvn\apache-maven-3.9.9\bin\mvn.cmd"
& $MvnCmd @args
