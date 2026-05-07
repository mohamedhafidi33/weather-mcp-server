package com.example.weather;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.StdioServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.ServerCapabilities;
import io.modelcontextprotocol.spec.McpSchema.Tool;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;

public final class WeatherMcpServer {

    private static final HttpClient HTTP = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .build();

    private static final JsonMapper JSON = JsonMapper.builder().build();

    public static void main(String[] args) throws Exception {
        McpJsonMapper jsonMapper = McpJsonDefaults.getMapper();
        StdioServerTransportProvider transport = new StdioServerTransportProvider(jsonMapper);

        String inputSchema = """
            {
              "type": "object",
              "properties": {
                "latitude":  {"type": "number", "description": "Optional. Decimal degrees, -90..90."},
                "longitude": {"type": "number", "description": "Optional. Decimal degrees, -180..180."}
              }
            }
            """;

        Tool tool = Tool.builder()
            .name("get_current_weather")
            .description("Returns the current weather. If latitude/longitude are omitted, "
                       + "the location is auto-detected from the host's public IP.")
            .inputSchema(jsonMapper, inputSchema)
            .build();

        SyncToolSpecification spec = SyncToolSpecification.builder()
            .tool(tool)
            .callHandler((exchange, request) -> handleWeather(request))
            .build();

        McpSyncServer server = McpServer.sync(transport)
            .serverInfo("weather-mcp-server", "1.0.0")
            .capabilities(ServerCapabilities.builder().tools(false).build())
            .tools(spec)
            .build();

        System.err.println("[weather-mcp] ready on stdio");

        // The SDK reads stdin on a background thread; block main forever so the JVM stays alive.
        new CountDownLatch(1).await();
    }

    private static CallToolResult handleWeather(CallToolRequest request) {
        try {
            Map<String, Object> args = request.arguments() == null ? Map.of() : request.arguments();
            Double lat = asDouble(args.get("latitude"));
            Double lon = asDouble(args.get("longitude"));
            boolean autoDetected = false;
            if (lat == null || lon == null) {
                double[] ip = lookupLocationByIp();
                lat = ip[0];
                lon = ip[1];
                autoDetected = true;
            }
            String summary = fetchAndFormatWeather(lat, lon, autoDetected);
            return CallToolResult.builder()
                .addTextContent(summary)
                .isError(false)
                .build();
        } catch (Exception e) {
            return CallToolResult.builder()
                .addTextContent("Failed to fetch weather: " + e.getClass().getSimpleName() + ": " + e.getMessage())
                .isError(true)
                .build();
        }
    }

    private static Double asDouble(Object o) {
        if (o instanceof Number n) return n.doubleValue();
        if (o instanceof String s && !s.isBlank()) {
            try { return Double.parseDouble(s); } catch (NumberFormatException ignored) { }
        }
        return null;
    }

    private static double[] lookupLocationByIp() throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
            .uri(URI.create("https://ipapi.co/json/"))
            .header("Accept", "application/json")
            .header("User-Agent", "weather-mcp-server/1.0")
            .timeout(Duration.ofSeconds(10))
            .GET()
            .build();
        HttpResponse<String> res = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() / 100 != 2) {
            throw new RuntimeException("ipapi.co returned HTTP " + res.statusCode());
        }
        JsonNode body = JSON.readTree(res.body());
        JsonNode latNode = body.get("latitude");
        JsonNode lonNode = body.get("longitude");
        if (latNode == null || lonNode == null || latNode.isNull() || lonNode.isNull()) {
            throw new RuntimeException("ipapi.co response missing latitude/longitude: " + res.body());
        }
        return new double[] { latNode.asDouble(), lonNode.asDouble() };
    }

    private static String fetchAndFormatWeather(double lat, double lon, boolean autoDetected) throws Exception {
        String url = String.format(Locale.ROOT,
            "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f"
          + "&current=temperature_2m,relative_humidity_2m,weather_code,wind_speed_10m,wind_direction_10m"
          + "&timezone=auto",
            lat, lon);
        HttpRequest req = HttpRequest.newBuilder()
            .uri(URI.create(url))
            .header("Accept", "application/json")
            .timeout(Duration.ofSeconds(10))
            .GET()
            .build();
        HttpResponse<String> res = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() / 100 != 2) {
            throw new RuntimeException("open-meteo returned HTTP " + res.statusCode() + ": " + res.body());
        }
        JsonNode root = JSON.readTree(res.body());
        JsonNode current = root.get("current");
        if (current == null) {
            throw new RuntimeException("open-meteo response missing 'current': " + res.body());
        }
        double temp     = current.get("temperature_2m").asDouble();
        int humidity    = current.get("relative_humidity_2m").asInt();
        int weatherCode = current.get("weather_code").asInt();
        double windKmh  = current.get("wind_speed_10m").asDouble();
        int windDirDeg  = current.get("wind_direction_10m").asInt();
        String time     = current.get("time").asText();

        return String.format(Locale.ROOT,
              "Weather at %.4f, %.4f%s:%n"
            + "  Temperature: %.1f °C%n"
            + "  Humidity:    %d %%%n"
            + "  Wind:        %.1f km/h from %s%n"
            + "  Conditions:  %s (WMO code %d)%n"
            + "  Local time:  %s",
            lat, lon,
            autoDetected ? " (auto-detected via IP)" : "",
            temp, humidity, windKmh, compassDirection(windDirDeg),
            describeWmoCode(weatherCode), weatherCode,
            time);
    }

    private static String compassDirection(int degrees) {
        String[] dirs = { "N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE",
                          "S", "SSW", "SW", "WSW", "W", "WNW", "NW", "NNW" };
        int idx = ((int) Math.round((degrees % 360) / 22.5)) % 16;
        if (idx < 0) idx += 16;
        return dirs[idx];
    }

    private static String describeWmoCode(int code) {
        return switch (code) {
            case 0 -> "Clear sky";
            case 1 -> "Mainly clear";
            case 2 -> "Partly cloudy";
            case 3 -> "Overcast";
            case 45, 48 -> "Fog";
            case 51, 53, 55 -> "Drizzle";
            case 56, 57 -> "Freezing drizzle";
            case 61, 63, 65 -> "Rain";
            case 66, 67 -> "Freezing rain";
            case 71, 73, 75 -> "Snow";
            case 77 -> "Snow grains";
            case 80, 81, 82 -> "Rain showers";
            case 85, 86 -> "Snow showers";
            case 95 -> "Thunderstorm";
            case 96, 99 -> "Thunderstorm with hail";
            default -> "Unknown";
        };
    }
}
