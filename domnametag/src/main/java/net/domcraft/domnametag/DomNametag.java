package net.domcraft.domnametag;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public final class DomNametag extends JavaPlugin implements Listener {
    private HiddenStore store;
    private TeamController teams;
    private BukkitTask pollTask;
    private BukkitTask reconcileTask;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        teams = new TeamController(getLogger());
        store = new HiddenStore(this);

        NametagCommand handler = new NametagCommand(this);
        PluginCommand command = getCommand("nametag");
        if (command == null) {
            throw new IllegalStateException("plugin.yml に nametag コマンドがありません");
        }
        command.setExecutor(handler);
        command.setTabCompleter(handler);
        command.permissionMessage(Component.text("このコマンドを使う権限がありません", NamedTextColor.RED));
        Bukkit.getPluginManager().registerEvents(this, this);

        store.init();
        startTimers();
    }

    @Override
    public void onDisable() {
        if (store != null) {
            store.close();
        }
        Bukkit.getScheduler().cancelTasks(this);
        // dnt.* は scoreboard.dat に残す。終了時には復元しない。
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();
        Bukkit.getScheduler().runTaskLater(this, () -> {
            Player player = Bukkit.getPlayer(uuid);
            if (player != null) {
                store.updateName(uuid, player.getName());
            }
            reconcile();
        }, 1L);
    }

    HiddenStore store() {
        return store;
    }

    /** 古い接続の遅延結果は新しい設定に反映させない。メインスレッド専用。 */
    void storeChanged(HiddenStore source) {
        if (!isEnabled() || source != store) {
            return;
        }
        // 初回 poll より先にログインした人や、別サーバーから隠された人も保存名を更新する。
        for (Map.Entry<UUID, String> entry : store.snapshot().entrySet()) {
            Player online = Bukkit.getPlayer(entry.getKey());
            if (online != null && !online.getName().equals(entry.getValue())) {
                store.updateName(entry.getKey(), online.getName());
            }
        }
        reconcile();
    }

    void reconcile() {
        if (!store.isLoaded()) {
            // 起動直後や DB 停止中に空の一覧で戻すと、隠していた人が全員見えてしまう
            return;
        }
        Set<String> names = new HashSet<>();
        for (Map.Entry<UUID, String> entry : store.snapshot().entrySet()) {
            Player online = Bukkit.getPlayer(entry.getKey());
            names.add(online == null ? entry.getValue() : online.getName());
        }
        teams.reconcile(names);
    }

    CompletableFuture<Void> reloadSettings() {
        reloadConfig();
        cancelTimers();
        HiddenStore previous = store;
        store = new HiddenStore(this, previous.snapshot());
        previous.close();
        store.init();
        startTimers();
        reconcile();
        return store.refresh();
    }

    private void startTimers() {
        long pollTicks = Math.max(1L, getConfig().getLong("sync.poll-seconds", 5L)) * 20L;
        long reconcileTicks = Math.max(1L, getConfig().getLong("sync.reconcile-ticks", 40L));
        HiddenStore current = store;
        pollTask = Bukkit.getScheduler().runTaskTimerAsynchronously(this,
                () -> current.refresh(), pollTicks, pollTicks);
        reconcileTask = Bukkit.getScheduler().runTaskTimer(this,
                this::reconcile, reconcileTicks, reconcileTicks);
    }

    private void cancelTimers() {
        if (pollTask != null) {
            pollTask.cancel();
        }
        if (reconcileTask != null) {
            reconcileTask.cancel();
        }
    }
}
