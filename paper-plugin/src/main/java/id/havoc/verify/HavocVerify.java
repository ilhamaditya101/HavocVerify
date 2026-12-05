package id.havoc.verify;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.Executors;

public final class HavocVerify extends JavaPlugin implements Listener {
    private final SecureRandom random = new SecureRandom();
    private Connection db;
    private HttpServer http;
    private final Map<String, Pending> pendingByCode = new HashMap<>();
    private final Map<UUID, Pending> pendingByUuid = new HashMap<>();
    private record Pending(UUID uuid, String name, String code, long expiresAt) {}

    @Override public void onEnable() {
        saveDefaultConfig();
        try {
            openDatabase();
            loadPending();
            startHttp();
        } catch (Exception e) {
            getLogger().severe("Gagal memulai HavocVerify: " + e.getMessage());
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }
        Bukkit.getPluginManager().registerEvents(this, this);
        getLogger().info("HavocVerify aktif.");
    }

    @Override public void onDisable() {
        if (http != null) http.stop(0);
        try { if (db != null) db.close(); } catch (SQLException ignored) {}
    }

    private synchronized void openDatabase() throws SQLException {
        db = DriverManager.getConnection("jdbc:sqlite:" + getDataFolder().toPath().resolve("verification.db"));
        try (Statement s = db.createStatement()) {
            s.executeUpdate("CREATE TABLE IF NOT EXISTS verified (uuid TEXT PRIMARY KEY, discord_id TEXT NOT NULL, verified_at INTEGER NOT NULL)");
            s.executeUpdate("CREATE TABLE IF NOT EXISTS pending (uuid TEXT PRIMARY KEY, name TEXT NOT NULL, code TEXT UNIQUE NOT NULL, expires_at INTEGER NOT NULL)");
        }
    }

    private synchronized void loadPending() throws SQLException {
        long now = Instant.now().getEpochSecond();
        try (PreparedStatement p = db.prepareStatement("SELECT uuid,name,code,expires_at FROM pending WHERE expires_at>?")) {
            p.setLong(1, now);
            try (ResultSet r = p.executeQuery()) {
                while (r.next()) {
                    Pending item = new Pending(UUID.fromString(r.getString(1)), r.getString(2), r.getString(3), r.getLong(4));
                    pendingByCode.put(item.code(), item);
                    pendingByUuid.put(item.uuid(), item);
                }
            }
        }
        try (PreparedStatement p = db.prepareStatement("DELETE FROM pending WHERE expires_at<=?")) {
            p.setLong(1, now); p.executeUpdate();
        }
    }

    @EventHandler
    public void onPreLogin(AsyncPlayerPreLoginEvent event) {
        UUID uuid = event.getUniqueId();
        try {
            synchronized (this) {
                try (PreparedStatement p = db.prepareStatement("SELECT 1 FROM verified WHERE uuid=?")) {
                    p.setString(1, uuid.toString());
                    try (ResultSet r = p.executeQuery()) {
                        if (r.next()) return;
                    }
                }
                Pending pending = pendingByUuid.get(uuid);
                long now = Instant.now().getEpochSecond();
                if (pending == null || pending.expiresAt() <= now) {
                    if (pending != null) removePending(pending);
                    pending = createPending(uuid, event.getName());
                }
                String raw = getConfig().getString("verification.disconnect-message", "&cVerify: %code%");
                int minutes = getConfig().getInt("verification.expiry-minutes", 15);
                String message = raw.replace("%code%", pending.code()).replace("%minutes%", String.valueOf(minutes));
                event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, color(message));
            }
        } catch (Exception e) {
            getLogger().severe("Login verification error: " + e.getMessage());
            event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, color("&cVerification sedang bermasalah. Coba lagi beberapa saat."));
        }
    }

    private Pending createPending(UUID uuid, String name) throws SQLException {
        int length = Math.max(4, Math.min(8, getConfig().getInt("verification.code-length", 4)));
        String code;
        do {
            StringBuilder b = new StringBuilder();
            for (int i=0;i<length;i++) b.append(random.nextInt(10));
            code = b.toString();
        } while (pendingByCode.containsKey(code));
        long expires = Instant.now().getEpochSecond() + getConfig().getLong("verification.expiry-minutes", 15) * 60;
        Pending item = new Pending(uuid, name, code, expires);
        try (PreparedStatement p = db.prepareStatement("INSERT OR REPLACE INTO pending(uuid,name,code,expires_at) VALUES(?,?,?,?)")) {
            p.setString(1, uuid.toString()); p.setString(2, name); p.setString(3, code); p.setLong(4, expires); p.executeUpdate();
        }
        pendingByUuid.put(uuid, item); pendingByCode.put(code, item);
        return item;
    }

    private void removePending(Pending p) throws SQLException {
        pendingByCode.remove(p.code()); pendingByUuid.remove(p.uuid());
        try (PreparedStatement s = db.prepareStatement("DELETE FROM pending WHERE uuid=?")) {
            s.setString(1, p.uuid().toString()); s.executeUpdate();
        }
    }

    private void startHttp() throws IOException {
        String host = getConfig().getString("api.bind-host", "127.0.0.1");
        int port = getConfig().getInt("api.port", 8765);
        http = HttpServer.create(new InetSocketAddress(host, port), 0);
        http.createContext("/health", ex -> respond(ex, 200, "{\"ok\":true}"));
        http.createContext("/verify", this::handleVerify);
        http.setExecutor(Executors.newFixedThreadPool(2));
        http.start();
        getLogger().info("Verification API listening on " + host + ":" + port);
    }

    private void handleVerify(HttpExchange ex) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) { respond(ex, 405, "{\"ok\":false,\"error\":\"method_not_allowed\"}"); return; }
        String expected = getConfig().getString("api.token", "");
        String supplied = ex.getRequestHeaders().getFirst("Authorization");
        if (expected.isBlank() || expected.startsWith("CHANGE_") || !("Bearer " + expected).equals(supplied)) {
            respond(ex, 401, "{\"ok\":false,\"error\":\"unauthorized\"}"); return;
        }
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        String code = jsonString(body, "code");
        String discordId = jsonString(body, "discordId");
        if (code == null || discordId == null || !discordId.matches("[0-9]{15,22}")) {
            respond(ex, 400, "{\"ok\":false,\"error\":\"invalid_request\"}"); return;
        }
        synchronized (this) {
            Pending p = pendingByCode.get(code);
            if (p == null || p.expiresAt() <= Instant.now().getEpochSecond()) {
                if (p != null) try { removePending(p); } catch (SQLException ignored) {}
                respond(ex, 404, "{\"ok\":false,\"error\":\"invalid_or_expired_code\"}"); return;
            }
            try {
                try (PreparedStatement check = db.prepareStatement("SELECT uuid FROM verified WHERE discord_id=?")) {
                    check.setString(1, discordId);
                    try (ResultSet r = check.executeQuery()) {
                        if (r.next()) { respond(ex, 409, "{\"ok\":false,\"error\":\"discord_already_linked\"}"); return; }
                    }
                }
                try (PreparedStatement p1 = db.prepareStatement("INSERT OR REPLACE INTO verified(uuid,discord_id,verified_at) VALUES(?,?,?)")) {
                    p1.setString(1, p.uuid().toString()); p1.setString(2, discordId); p1.setLong(3, Instant.now().getEpochSecond()); p1.executeUpdate();
                }
                removePending(p);
                getLogger().info("Verified " + p.name() + " (" + p.uuid() + ") with Discord ID " + discordId);
                respond(ex, 200, "{\"ok\":true,\"player\":\"" + escape(p.name()) + "\"}");
            } catch (SQLException e) {
                getLogger().severe("Database verify error: " + e.getMessage());
                respond(ex, 500, "{\"ok\":false,\"error\":\"database_error\"}");
            }
        }
    }

    private static String jsonString(String json, String key) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"" + key + "\"\\s*:\\s*\"([^\"]*)\"").matcher(json);
        return m.find() ? m.group(1) : null;
    }
    private static String escape(String s) { return s.replace("\\", "\\\\").replace("\"", "\\\""); }
    private static void respond(HttpExchange ex, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.sendResponseHeaders(status, bytes.length);
        try (var out = ex.getResponseBody()) { out.write(bytes); }
    }
    private static String color(String s) { return ChatColor.translateAlternateColorCodes('&', s); }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("havocverify.admin")) { sender.sendMessage(color("&cTidak punya izin.")); return true; }
        if (args.length == 0) { sender.sendMessage("/havocverify <reload|unlink <uuid>>"); return true; }
        if (args[0].equalsIgnoreCase("reload")) {
            reloadConfig(); sender.sendMessage(color("&aConfig HavocVerify dimuat ulang.")); return true;
        }
        if (args[0].equalsIgnoreCase("unlink") && args.length >= 2) {
            try (PreparedStatement p = db.prepareStatement("DELETE FROM verified WHERE uuid=?")) {
                p.setString(1, args[1]); int n = p.executeUpdate();
                sender.sendMessage(color(n > 0 ? "&aTautan dihapus." : "&cUUID tidak ditemukan."));
            } catch (SQLException e) { sender.sendMessage(color("&cDatabase error.")); }
            return true;
        }
        sender.sendMessage("/havocverify <reload|unlink <uuid>>"); return true;
    }
}
