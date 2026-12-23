package com.mrmcclean.moderntekkitbots.think;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mrmcclean.moderntekkitbots.BotConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;

/**
 * Hybrid Client/Server Ollama strategic planner & chat client for All the Mods 10 (ATM10 v8.8).
 * Features:
 * - Client-Assisted LLM Offload: routes inference to a client gaming PC's RTX GPU Ollama first when enabled,
 *   freeing server RAM and VRAM on low-RAM dedicated servers (e.g. 16 GB DDR3 + 468 ATM10 mods).
 * - Automatic failover to server-local Ollama, then deterministic Rust FFM fallback.
 * - Ollama native JSON Schema (`format`) grammar constraints and Qwen3 `<think>...</think>` stripping.
 */
public final class OllamaAgent {
    private static final Logger LOG = LoggerFactory.getLogger("ModernTekkitOllama");
    private static final Pattern THINK_BLOCK = Pattern.compile("<think>.*?</think>", Pattern.DOTALL);

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .build();

    // Runtime overrides set via `/bot offload <url> [model]` or `/bot offload off`
    private static volatile Boolean runtimeOffloadEnabled = null;
    private static volatile String runtimeOffloadUrl = null;
    private static volatile String runtimeOffloadModel = null;

    /** Typed decision enforced by Ollama's native JSON Schema `format` parameter. */
    public record AgentAction(String tool, String target, int count, String reasoning, String say) {}

    private static final String ACTION_SCHEMA_JSON = """
            {
              "type": "object",
              "properties": {
                "tool": {
                  "type": "string",
                  "enum": ["idle", "follow", "mine", "craft_plan", "inspect_machine", "feed_machine", "collect_machine", "recall_memory", "run_skill", "defend", "explore"]
                },
                "target": { "type": "string" },
                "count": { "type": "integer", "minimum": 0, "maximum": 640 },
                "reasoning": { "type": "string" },
                "say": { "type": "string" }
              },
              "required": ["tool", "target", "count", "reasoning", "say"]
            }
            """;

    private static final String SYSTEM_PROMPT = """
            You are an autonomous companion player in All the Mods 10 Path-Traced (ATM10 v8.8, Minecraft 1.21.1 NeoForge).
            Core pack progression leads through Allthemodium, Vibranium, Unobtainium, and the ATM Star across
            Create 6, Mekanism, Applied Energistics 2, ExtendedAE, Modern Industrialization, Mystical Agriculture,
            Productive Bees, Powah, Industrial Foregoing, Forbidden and Arcanus, Ars Nouveau, Iron's Spells,
            Mahou Tsukai, Occultism, Silent Gear, Apotheosis, Twilight Forest, The Aether, The Other, and the Mining Dimension.
            Pick one concrete tool action and optionally one short casual chat line under 18 words (no emoji, no quotes).
            Staying alive comes first. Never mention being an AI or language model.
            """;

    private OllamaAgent() {}

    public static void setClientOffload(boolean enabled, String url, String model) {
        runtimeOffloadEnabled = enabled;
        runtimeOffloadUrl = (url != null) ? url.trim() : "";
        runtimeOffloadModel = (model != null && !model.isBlank()) ? model.trim() : null;
    }

    public static String offloadSummary() {
        boolean on = isClientOffloadActive();
        if (on) {
            return "Client-Offload=ON (" + activeClientUrl() + " [" + activeClientModel() + "], fallback=" + BotConfig.OLLAMA_URL.get() + ")";
        }
        return "Client-Offload=OFF (server-local=" + BotConfig.OLLAMA_URL.get() + " [" + BotConfig.OLLAMA_MODEL.get() + "])";
    }

    public static String getActiveOffloadEndpoint() {
        return isClientOffloadActive() ? activeClientUrl() : "";
    }

    private static boolean isClientOffloadActive() {
        boolean enabled = (runtimeOffloadEnabled != null) ? runtimeOffloadEnabled : BotConfig.CLIENT_OFFLOAD_ENABLED.get();
        return enabled && !activeClientUrl().isEmpty();
    }

    private static String activeClientUrl() {
        String u = (runtimeOffloadUrl != null) ? runtimeOffloadUrl : BotConfig.CLIENT_OFFLOAD_URL.get();
        return (u == null) ? "" : u.trim().replaceAll("/+$", "");
    }

    private static String activeClientModel() {
        if (runtimeOffloadModel != null && !runtimeOffloadModel.isBlank()) return runtimeOffloadModel;
        String m = BotConfig.CLIENT_OFFLOAD_MODEL.get();
        return (m != null && !m.isBlank()) ? m : BotConfig.OLLAMA_MODEL.get();
    }

    public static CompletableFuture<AgentAction> planAsync(String botName, String stateContext, String memoriesJson, String userMessage) {
        if (isClientOffloadActive()) {
            String clientUrl = activeClientUrl() + "/api/chat";
            String clientModel = activeClientModel();
            int timeoutSec = BotConfig.CLIENT_OFFLOAD_TIMEOUT_SECONDS.get();
            return sendChat(clientUrl, clientModel, timeoutSec, botName, stateContext, memoriesJson, userMessage)
                    .thenCompose(act -> {
                        if (act != null) return CompletableFuture.completedFuture(act);
                        LOG.debug("Client LLM offload unavailable for {}; falling back to server-local Ollama", botName);
                        return sendLocalOrFallback(botName, stateContext, memoriesJson, userMessage);
                    });
        }
        return sendLocalOrFallback(botName, stateContext, memoriesJson, userMessage);
    }

    private static CompletableFuture<AgentAction> sendLocalOrFallback(String botName, String stateContext, String memoriesJson, String userMessage) {
        String localUrl = BotConfig.OLLAMA_URL.get().replaceAll("/+$", "") + "/api/chat";
        String localModel = BotConfig.OLLAMA_MODEL.get();
        return sendChat(localUrl, localModel, 18, botName, stateContext, memoriesJson, userMessage)
                .thenApply(act -> act != null ? act : fallbackAction(userMessage));
    }

    private static CompletableFuture<AgentAction> sendChat(
            String endpointUrl, String model, int timeoutSeconds,
            String botName, String stateContext, String memoriesJson, String userMessage
    ) {
        JsonObject payload = new JsonObject();
        payload.addProperty("model", model);
        payload.addProperty("stream", false);
        payload.addProperty("think", false);

        JsonArray messages = new JsonArray();
        JsonObject sys = new JsonObject();
        sys.addProperty("role", "system");
        sys.addProperty("content", SYSTEM_PROMPT + "\nYour name is " + botName + ".");
        messages.add(sys);

        JsonObject usr = new JsonObject();
        usr.addProperty("role", "user");
        usr.addProperty("content",
                "State:\n" + stateContext
                        + "\nRelevant memories & reflections:\n" + memoriesJson
                        + (userMessage != null && !userMessage.isEmpty() ? "\nPlayer says: " + userMessage : "\nChoose your next useful autonomous action."));
        messages.add(usr);
        payload.add("messages", messages);

        if (BotConfig.USE_JSON_SCHEMA.get()) {
            payload.add("format", JsonParser.parseString(ACTION_SCHEMA_JSON));
        }

        JsonObject opts = new JsonObject();
        opts.addProperty("temperature", 0.2);
        opts.addProperty("num_predict", 160);
        opts.addProperty("num_ctx", BotConfig.OLLAMA_NUM_CTX.get());
        payload.add("options", opts);

        HttpRequest req;
        try {
            req = HttpRequest.newBuilder()
                    .uri(URI.create(endpointUrl))
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(timeoutSeconds))
                    .POST(HttpRequest.BodyPublishers.ofString(payload.toString()))
                    .build();
        } catch (IllegalArgumentException badUri) {
            LOG.warn("Invalid Ollama endpoint URI '{}': {}", endpointUrl, badUri.getMessage());
            return CompletableFuture.completedFuture(null);
        }

        return HTTP.sendAsync(req, HttpResponse.BodyHandlers.ofString())
                .thenApply(resp -> {
                    if (resp.statusCode() != 200) {
                        LOG.debug("Ollama HTTP {} from {} for bot {}", resp.statusCode(), endpointUrl, botName);
                        return null;
                    }
                    return parseAction(resp.body(), userMessage);
                })
                .exceptionally(ex -> {
                    LOG.debug("Ollama endpoint {} unavailable ({})", endpointUrl, ex.getMessage());
                    return null;
                });
    }

    public static AgentAction parseAction(String ollamaBody, String userMessage) {
        try {
            JsonObject root = JsonParser.parseString(ollamaBody).getAsJsonObject();
            String content = root.has("message")
                    ? root.getAsJsonObject("message").get("content").getAsString()
                    : ollamaBody;
            content = sanitizeModelJson(content);
            JsonObject obj = JsonParser.parseString(content).getAsJsonObject();
            String tool = obj.has("tool") ? obj.get("tool").getAsString() : "idle";
            String target = obj.has("target") ? obj.get("target").getAsString() : "";
            int count = obj.has("count") ? obj.get("count").getAsInt() : 1;
            String reasoning = obj.has("reasoning") ? obj.get("reasoning").getAsString() : "";
            String say = obj.has("say") ? obj.get("say").getAsString() : "";
            return new AgentAction(tool, target, Math.max(0, count), reasoning, say);
        } catch (Exception e) {
            return fallbackAction(userMessage);
        }
    }

    /** Strips Qwen3 `<think>...</think>` reasoning blocks and markdown fences so JSON parsing never fails. */
    public static String sanitizeModelJson(String raw) {
        if (raw == null) return "{}";
        String cleaned = THINK_BLOCK.matcher(raw).replaceAll("").trim();
        if (cleaned.startsWith("```")) {
            cleaned = cleaned.replaceFirst("^```[a-zA-Z]*\\s*", "").replaceFirst("\\s*```$", "").trim();
        }
        int first = cleaned.indexOf('{');
        int last = cleaned.lastIndexOf('}');
        if (first >= 0 && last > first) {
            cleaned = cleaned.substring(first, last + 1);
        }
        return cleaned;
    }

    private static AgentAction fallbackAction(String userMessage) {
        if (userMessage != null) {
            String low = userMessage.toLowerCase();
            if (low.contains("follow")) return new AgentAction("follow", "player", 1, "direct order", "Right behind you.");
            if (low.contains("why") || low.contains("machine") || low.contains("broken") || low.contains("power")) {
                return new AgentAction("inspect_machine", "looking_at", 1, "machine doctor", "Let me inspect that machine.");
            }
            if (low.contains("craft") || low.contains("make")) {
                return new AgentAction("craft_plan", userMessage, 1, "craft request", "Checking the recipe tree.");
            }
        }
        return new AgentAction("idle", "", 0, "offline fallback", "");
    }
}
