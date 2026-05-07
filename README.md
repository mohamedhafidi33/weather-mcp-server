# weather-mcp-server

A minimal MCP server in Java that exposes one tool — `get_current_weather` — using the official [MCP Java SDK](https://github.com/modelcontextprotocol/java-sdk) (`io.modelcontextprotocol.sdk:mcp:1.1.2`).

- **Transport:** stdio
- **Weather data:** [Open-Meteo](https://open-meteo.com/) (free, no API key)
- **Location:** auto-detected from the host's public IP via [ipapi.co](https://ipapi.co/), or explicit `latitude` / `longitude` arguments

## Build

```powershell
mvn -DskipTests package
```

Produces a runnable shaded jar at `target\weather-mcp-server-1.0.0.jar`.

## Tool

| Name | Arguments | Returns |
|---|---|---|
| `get_current_weather` | `latitude` (number, optional), `longitude` (number, optional) | Plain-text summary: temperature, humidity, wind speed/direction, WMO conditions, local time |

If both coordinates are absent, the server resolves the caller's location via IP geolocation.

## Register with Claude Code

```powershell
claude mcp add weather --scope user -- java -jar C:\Users\hafidi\tools\mcp-weather-server\target\weather-mcp-server-1.0.0.jar
```

The `--scope user` flag makes the server available in every Claude Code session on this machine, not just the current project.

Verify in a Claude Code session:

1. Type `/mcp` — `weather` should appear with status **connected**.
2. Ask: *"What's the weather at my location?"* — Claude calls `get_current_weather` with no args; you should get current local conditions.
3. Ask: *"What's the weather in Berlin?"* — Claude passes `latitude: 52.52, longitude: 13.40`; you should see Berlin's weather.

To remove: `claude mcp remove weather --scope user`.

## Manual smoke test (no Claude Code)

```powershell
$jar = '.\target\weather-mcp-server-1.0.0.jar'
@'
{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2024-11-05","capabilities":{},"clientInfo":{"name":"manual","version":"0"}}}
'@ | Out-File -Encoding ascii .\req.jsonl
Start-Process java -ArgumentList '-jar', $jar -RedirectStandardInput .\req.jsonl -RedirectStandardOutput .\out.txt -NoNewWindow -Wait -RedirectStandardError $null
Get-Content .\out.txt
```

Expect a single JSON-RPC response on stdout with `serverInfo.name == "weather-mcp-server"`. Any text outside the JSON frame on stdout means stdout pollution — fix before registering.

## Implementation notes

- Stdio transport speaks JSON-RPC on **stdout**. Never use `System.out` for logs — all `System.err` only.
- The SDK pulls in **Jackson 3** (`tools.jackson.*`) via `mcp-json-jackson3`. Adding Jackson 2 alongside causes a `NoSuchMethodError` on `JsonProperty.isRequired()` (annotation-version clash). The shaded jar uses Jackson 3 throughout.
- The shade plugin's `ServicesResourceTransformer` is required so the SDK's `ServiceLoader` lookup for `McpJsonMapperSupplier` keeps working from the uber-jar.
- The server uses `ServerCapabilities.tools(false)` (no dynamic `listChanged` events) — the tool list is static.
