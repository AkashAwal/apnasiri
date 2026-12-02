# Downloads the small English Vosk model into app/src/main/assets/model (run once after cloning).
$dest = Join-Path $PSScriptRoot "..\app\src\main\assets"
$zip = Join-Path $env:TEMP "vosk-small.zip"
Invoke-WebRequest "https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip" -OutFile $zip
Expand-Archive $zip -DestinationPath $dest -Force
Rename-Item (Join-Path $dest "vosk-model-small-en-us-0.15") "model"
