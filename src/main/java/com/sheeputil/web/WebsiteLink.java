package com.sheeputil.web;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sheeputil.SheepUtil;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.FileConfiguration;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Collects console commands from the OakGlow website (donation rewards etc.) and runs them.
 * The plugin asks the website every few seconds (GET plugin_api.php) and reports what it ran
 * (POST plugin_api.php?action=ack). The website never connects to the server, so no ports are needed.
 */
public class WebsiteLink {

    private record Job(int id, String command) {
    }

    private final SheepUtil plugin;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    private final AtomicBoolean busy = new AtomicBoolean();
    /** Commands that ran but whose ack didn't reach the website yet: never run these twice. */
    private final Set<Integer> ranNotAcked = ConcurrentHashMap.newKeySet();

    private volatile long lastSuccess;
    private volatile String lastError = "";
    private volatile int commandsRun;
    private volatile boolean warned;

    public WebsiteLink(SheepUtil plugin) {
        this.plugin = plugin;
    }

    public boolean enabled() {
        return plugin.getConfig().getBoolean("website-link.enabled", false);
    }

    public long pollTicks() {
        return Math.max(5, plugin.getConfig().getLong("website-link.poll-seconds", 10)) * 20L;
    }

    private String url() {
        return plugin.getConfig().getString("website-link.url", "").trim();
    }

    private String key() {
        return plugin.getConfig().getString("website-link.key", "").trim();
    }

    /** What is wrong with the settings, or null if they look fine. */
    public String problem() {
        String url = url();
        boolean local = url.startsWith("http://localhost") || url.startsWith("http://127.0.0.1");
        if (url.isEmpty() || url.contains("your-site")) return "website-link.url is not set";
        if (!url.startsWith("https://") && !local) return "website-link.url must start with https://";
        if (key().length() < 24) return "website-link.key must be the same key as in the website's config.php (24+ characters)";
        return null;
    }

    public void resetWarning() {
        warned = false;
    }

    // ------------------------------------------------------------------ polling (runs off the main thread)

    public void poll() {
        if (!enabled()) return;
        String problem = problem();
        if (problem != null) {
            lastError = problem;
            if (!warned) {
                warned = true;
                plugin.getLogger().warning("Website link: " + problem + " (config.yml -> website-link)");
            }
            return;
        }
        if (!busy.compareAndSet(false, true)) return;
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url()))
                    .timeout(Duration.ofSeconds(10))
                    .header("X-Plugin-Key", key())
                    .header("Accept", "application/json")
                    .header("User-Agent", "SheepUtil")
                    .GET()
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                fail("HTTP " + response.statusCode() + ": " + errorText(response.body()));
                busy.set(false);
                return;
            }
            JsonObject json = JsonParser.parseString(response.body()).getAsJsonObject();
            List<Job> jobs = new ArrayList<>();
            List<Integer> alreadyRan = new ArrayList<>();
            JsonArray list = json.has("commands") ? json.getAsJsonArray("commands") : new JsonArray();
            for (JsonElement el : list) {
                JsonObject o = el.getAsJsonObject();
                int id = o.get("id").getAsInt();
                if (ranNotAcked.contains(id)) alreadyRan.add(id);
                else jobs.add(new Job(id, o.get("command").getAsString()));
            }
            lastSuccess = System.currentTimeMillis();
            if (!lastError.isEmpty()) plugin.getLogger().info("Website link: connected again.");
            lastError = "";
            warned = false;
            if (jobs.isEmpty()) {
                if (!alreadyRan.isEmpty()) ack(alreadyRan, List.of());
                busy.set(false);
                return;
            }
            Bukkit.getScheduler().runTask(plugin, () -> runJobs(jobs, alreadyRan));
        } catch (Exception e) {
            fail(e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage()));
            busy.set(false);
        }
    }

    /** Main thread: run the commands, then report back off the main thread. */
    private void runJobs(List<Job> jobs, List<Integer> alreadyRan) {
        List<Integer> done = new ArrayList<>(alreadyRan);
        List<Integer> blocked = new ArrayList<>();
        for (Job job : jobs) {
            String command = clean(job.command());
            if (command == null || !allowed(command)) {
                blocked.add(job.id());
                plugin.getLogger().warning("Website link: refused command #" + job.id() + " (not in website-link.allowed-commands): " + job.command());
                continue;
            }
            plugin.getLogger().info("Website link: running #" + job.id() + ": " + command);
            try {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command);
            } catch (Exception e) {
                plugin.getLogger().warning("Website link: command #" + job.id() + " failed: " + e.getMessage());
            }
            ranNotAcked.add(job.id());
            done.add(job.id());
            commandsRun++;
        }
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                ack(done, blocked);
            } finally {
                busy.set(false);
            }
        });
    }

    private void ack(List<Integer> done, List<Integer> blocked) {
        try {
            String body = "{\"done\":" + done + ",\"blocked\":" + blocked + "}";
            String url = url() + (url().contains("?") ? "&" : "?") + "action=ack";
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(10))
                    .header("X-Plugin-Key", key())
                    .header("Content-Type", "application/json")
                    .header("User-Agent", "SheepUtil")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 200) {
                done.forEach(ranNotAcked::remove);
            } else {
                fail("could not confirm commands (HTTP " + response.statusCode() + "): " + errorText(response.body()));
            }
        } catch (Exception e) {
            fail("could not confirm commands: " + e.getMessage());
        }
    }

    private void fail(String error) {
        if (!error.equals(lastError)) plugin.getLogger().warning("Website link: " + error);
        lastError = error;
    }

    private static String errorText(String body) {
        try {
            JsonObject o = JsonParser.parseString(body).getAsJsonObject();
            if (o.has("error")) return o.get("error").getAsString();
        } catch (Exception ignored) {
        }
        String text = body == null ? "" : body.replaceAll("\\s+", " ").trim();
        return text.length() > 120 ? text.substring(0, 120) + "..." : text;
    }

    private static String clean(String command) {
        if (command == null || command.indexOf('\n') >= 0 || command.indexOf('\r') >= 0) return null;
        String c = command.trim();
        while (c.startsWith("/")) c = c.substring(1);
        return c.isEmpty() || c.length() > 500 ? null : c;
    }

    /** Only commands whose first word is in website-link.allowed-commands may run (empty list = all). */
    private boolean allowed(String command) {
        List<String> list = plugin.getConfig().getStringList("website-link.allowed-commands");
        if (list.isEmpty()) return true;
        String first = command.split(" ", 2)[0].toLowerCase(Locale.ROOT);
        for (String a : list) if (a.trim().toLowerCase(Locale.ROOT).equals(first)) return true;
        return false;
    }

    // ------------------------------------------------------------------ status for /sheeputil website

    public List<String> status() {
        FileConfiguration cfg = plugin.getConfig();
        List<String> lines = new ArrayList<>();
        lines.add("<gold><bold>Website link</bold>");
        lines.add("<gray>Enabled: " + (enabled() ? "<green>yes" : "<red>no <gray>(website-link.enabled)"));
        lines.add("<gray>URL: <white>" + escape(url()));
        String problem = problem();
        if (problem != null) lines.add("<red>Problem: " + escape(problem));
        lines.add("<gray>Checks every <white>" + Math.max(5, cfg.getLong("website-link.poll-seconds", 10)) + "s");
        lines.add("<gray>Last successful check: <white>" + (lastSuccess == 0 ? "never"
                : ((System.currentTimeMillis() - lastSuccess) / 1000) + "s ago"));
        if (!lastError.isEmpty()) lines.add("<gray>Last error: <red>" + escape(lastError));
        lines.add("<gray>Commands run since start: <white>" + commandsRun);
        return lines;
    }

    private static String escape(String s) {
        return com.sheeputil.util.Msg.escape(s);
    }
}
