package net.domcraft.domnametag;

import org.bukkit.Bukkit;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.IllegalPluginAccessException;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.function.Consumer;

/** JDBC は Bukkit の非同期タスク上の単一ワーカーだけが操作する。 */
public final class HiddenStore {
    private final DomNametag plugin;
    private final String url;
    private final String username;
    private final String password;
    private final String table;
    private final BlockingQueue<Runnable> jobs = new LinkedBlockingQueue<>();
    private final Set<CompletableFuture<?>> pending = ConcurrentHashMap.newKeySet();
    private volatile ConcurrentHashMap<UUID, String> cache;
    private volatile boolean closed;
    // 一度も読めていない間は「誰も隠していない」と区別できないので、team を触らせない
    private volatile boolean loaded;
    private boolean started;
    private Connection connection;
    private boolean schemaReady;
    private boolean failing;
    private CompletableFuture<Void> refreshing;

    public HiddenStore(DomNametag plugin) {
        this(plugin, Map.of());
    }

    HiddenStore(DomNametag plugin, Map<UUID, String> previous) {
        this.plugin = plugin;
        this.cache = new ConcurrentHashMap<>(previous);
        this.loaded = !previous.isEmpty();
        FileConfiguration config = plugin.getConfig();
        String rawTable = config.getString("database.table", "domnametag_hidden");
        this.table = rawTable != null && rawTable.matches("[A-Za-z0-9_]{1,64}")
                ? rawTable : "domnametag_hidden";
        if (!table.equals(rawTable)) {
            plugin.getLogger().warning("database.table が不正なため domnametag_hidden を使います。");
        }
        this.url = "jdbc:mysql://" + config.getString("database.host", "localhost")
                + ":" + config.getInt("database.port", 3306)
                + "/" + config.getString("database.database", "minecraft")
                + "?useSSL=" + config.getBoolean("database.useSSL", false)
                + "&allowPublicKeyRetrieval=" + config.getBoolean("database.allowPublicKeyRetrieval", true)
                + "&useUnicode=true"
                + "&characterEncoding=" + config.getString("database.characterEncoding", "UTF-8")
                + "&serverTimezone=" + config.getString("database.serverTimezone", "Asia/Tokyo")
                + "&connectTimeout=" + config.getInt("database.connect-timeout-ms", 5000)
                + "&socketTimeout=" + config.getInt("database.socket-timeout-ms", 15000);
        this.username = config.getString("database.username", "");
        this.password = config.getString("database.password", "");
    }

    public synchronized void init() {
        if (started || closed) {
            return;
        }
        started = true;
        Bukkit.getScheduler().runTaskAsynchronously(plugin, this::work);
        refresh();
    }

    /** 同時に複数の poll を溜めず、進行中の読み込みを共有する。 */
    public synchronized CompletableFuture<Void> refresh() {
        if (refreshing != null && !refreshing.isDone()) {
            return refreshing;
        }
        refreshing = submit(() -> {
            Map<UUID, String> loaded = new HashMap<>();
            try (PreparedStatement statement = database().prepareStatement(
                    "SELECT uuid, name FROM " + table);
                 ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    try {
                        loaded.put(UUID.fromString(rows.getString("uuid")), rows.getString("name"));
                    } catch (IllegalArgumentException | NullPointerException e) {
                        // 不完全な読み込みで既存キャッシュを消さない。
                        throw new SQLException("プレイヤー行が不正です", "22000");
                    }
                }
            }
            return loaded;
        }, loaded -> {
            cache = new ConcurrentHashMap<>(loaded);
            this.loaded = true;
            plugin.storeChanged(this);
        }).thenApply(ignored -> null);
        return refreshing;
    }

    public CompletableFuture<Boolean> hide(UUID uuid, String name, String by) {
        return submit(() -> {
            try (PreparedStatement statement = database().prepareStatement(
                    "INSERT INTO " + table + " (uuid, name, hidden_by, updated_at) VALUES (?, ?, ?, NOW()) "
                            + "ON DUPLICATE KEY UPDATE name=VALUES(name), hidden_by=VALUES(hidden_by), "
                            + "updated_at=VALUES(updated_at)")) {
                statement.setString(1, uuid.toString());
                statement.setString(2, name);
                statement.setString(3, by);
                statement.executeUpdate();
            }
            return true;
        }, ignored -> {
            cache.put(uuid, name);
            plugin.storeChanged(this);
        }).exceptionally(ignored -> false);
    }

    public CompletableFuture<Boolean> show(UUID uuid) {
        return submit(() -> {
            try (PreparedStatement statement = database().prepareStatement(
                    "DELETE FROM " + table + " WHERE uuid = ?")) {
                statement.setString(1, uuid.toString());
                statement.executeUpdate();
            }
            return true;
        }, ignored -> {
            cache.remove(uuid);
            plugin.storeChanged(this);
        }).exceptionally(ignored -> false);
    }

    public void updateName(UUID uuid, String name) {
        if (!cache.containsKey(uuid) || name.equals(cache.get(uuid))) {
            return;
        }
        submit(() -> {
            try (PreparedStatement statement = database().prepareStatement(
                    "UPDATE " + table + " SET name = ? WHERE uuid = ?")) {
                statement.setString(1, name);
                statement.setString(2, uuid.toString());
                return statement.executeUpdate();
            }
        }, affected -> {
            if (affected > 0) {
                cache.computeIfPresent(uuid, (id, previous) -> name);
                plugin.storeChanged(this);
            }
        });
    }

    public boolean isLoaded() {
        return loaded;
    }

    public Map<UUID, String> snapshot() {
        return Map.copyOf(cache);
    }

    public Optional<UUID> findByName(String name) {
        return cache.entrySet().stream()
                .filter(entry -> entry.getValue().equalsIgnoreCase(name))
                .map(Map.Entry::getKey).findFirst();
    }

    /** ワーカーを起こし、接続の close もその非同期タスクで行う。 */
    public synchronized void close() {
        closed = true;
        jobs.clear();
        jobs.offer(() -> { });
        pending.forEach(future -> future.cancel(false));
        pending.clear();
    }

    private <T> CompletableFuture<T> submit(SqlOperation<T> operation, Consumer<T> apply) {
        CompletableFuture<T> future = new CompletableFuture<>();
        synchronized (this) {
            if (closed) {
                future.cancel(false);
                return future;
            }
            pending.add(future);
            jobs.offer(() -> {
                try {
                    T value = operation.run();
                    healthy();
                    publish(future, () -> {
                        apply.accept(value);
                        future.complete(value);
                    });
                } catch (SQLException | RuntimeException e) {
                    failed(e);
                    disconnect();
                    publish(future, () -> future.completeExceptionally(e));
                }
            });
        }
        future.whenComplete((value, error) -> pending.remove(future));
        return future;
    }

    private void work() {
        try {
            try {
                Class.forName("com.mysql.cj.jdbc.Driver");
            } catch (ClassNotFoundException ignored) {
                // サーバー提供の JDBC ドライバを ServiceLoader で探す。
            }
            while (!closed) {
                Runnable job = jobs.take();
                if (!closed) {
                    job.run();
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            disconnect();
        }
    }

    private Connection database() throws SQLException {
        boolean valid = false;
        if (connection != null) {
            try {
                valid = connection.isValid(2);
            } catch (SQLException ignored) {
                // 張り直す。
            }
        }
        if (!valid) {
            disconnect();
            connection = DriverManager.getConnection(url, username, password);
        }
        if (!schemaReady) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("CREATE TABLE IF NOT EXISTS " + table + " ("
                        + "uuid CHAR(36) NOT NULL PRIMARY KEY, name VARCHAR(16) NOT NULL, "
                        + "hidden_by VARCHAR(64) NOT NULL, updated_at DATETIME NOT NULL) DEFAULT CHARSET=utf8mb4");
            }
            schemaReady = true;
        }
        return connection;
    }

    private void disconnect() {
        if (connection != null) {
            try {
                connection.close();
            } catch (SQLException ignored) {
                // 既に切れた接続も破棄する。
            }
            connection = null;
        }
        schemaReady = false;
    }

    private <T> void publish(CompletableFuture<T> future, Runnable action) {
        if (closed) {
            // close() が呼出元（メインスレッド）でキャンセルする。
            return;
        }
        try {
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (closed) {
                    future.cancel(false);
                    return;
                }
                try {
                    action.run();
                } catch (RuntimeException e) {
                    future.completeExceptionally(e);
                    plugin.getLogger().warning("DB の結果を反映できませんでした。次の同期で再試行します。");
                }
            });
        } catch (IllegalPluginAccessException e) {
            future.cancel(false);
        }
    }

    private void failed(Exception error) {
        if (!failing && !closed) {
            // JDBC の例外本文には接続情報が含まれ得るため出力しない。
            String state = error instanceof SQLException sql ? sql.getSQLState() : null;
            plugin.getLogger().warning("DB 操作に失敗しました。直前のキャッシュを維持して再試行します。"
                    + (state == null ? "" : " (SQLState: " + state + ")"));
        }
        failing = true;
    }

    private void healthy() {
        if (failing && !closed) {
            plugin.getLogger().info("DB 接続が復旧しました。");
        }
        failing = false;
    }

    @FunctionalInterface
    private interface SqlOperation<T> {
        T run() throws SQLException;
    }
}
