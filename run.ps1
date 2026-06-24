param(
    [int]$Port = 7070
)

$ErrorActionPreference = "Stop"

New-Item -ItemType Directory -Force -Path "out" | Out-Null
javac -encoding UTF-8 -d out src/HanuiKnowledgeServer.java
java -cp out HanuiKnowledgeServer $Port
