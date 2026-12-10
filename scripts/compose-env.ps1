param([switch]$Online)
# Default never calls the model. Online mode is an explicit manual opt-in.
. "$PSScriptRoot/runtime-env.ps1" -DisableModelKey:(-not $Online)
