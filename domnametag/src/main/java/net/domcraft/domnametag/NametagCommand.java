package net.domcraft.domnametag;

import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

public final class NametagCommand implements CommandExecutor, TabCompleter {
    private static final List<String> SUBCOMMANDS = List.of("hide", "show", "list", "reload");
    private final DomNametag plugin;

    public NametagCommand(DomNametag plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("domnametag.admin")) {
            send(sender, "このコマンドを使う権限がありません", NamedTextColor.RED);
            return true;
        }
        if (args.length == 0) {
            usage(sender);
            return true;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "hide" -> {
                if (args.length == 2) {
                    hide(sender, args[1]);
                } else {
                    usage(sender);
                }
            }
            case "show" -> {
                if (args.length == 2) {
                    show(sender, args[1]);
                } else {
                    usage(sender);
                }
            }
            case "list" -> {
                if (args.length == 1) {
                    List<String> names = plugin.store().snapshot().values().stream()
                            .sorted(String.CASE_INSENSITIVE_ORDER).toList();
                    send(sender, names.isEmpty() ? "隠している人はいません"
                            : "隠している人: " + String.join("、", names), NamedTextColor.YELLOW);
                } else {
                    usage(sender);
                }
            }
            case "reload" -> {
                if (args.length == 1) {
                    var reload = plugin.reloadSettings();
                    HiddenStore reloaded = plugin.store();
                    reload.whenComplete((ignored, error) -> {
                        if (plugin.isEnabled() && plugin.store() == reloaded) {
                            send(sender, error == null ? "設定と DB を再読込しました"
                                            : "設定を再読込しましたが、DB を読めませんでした。次の同期で再試行します",
                                    error == null ? NamedTextColor.GREEN : NamedTextColor.RED);
                        }
                    });
                } else {
                    usage(sender);
                }
            }
            default -> usage(sender);
        }
        return true;
    }

    private void hide(CommandSender sender, String argument) {
        OfflinePlayer target = resolve(argument);
        if (target == null || target.getName() == null) {
            send(sender, "そのプレイヤーは見つかりません", NamedTextColor.RED);
            return;
        }
        HiddenStore store = plugin.store();
        String name = target.getName();
        String by = sender.getName();
        store.hide(target.getUniqueId(), name, by.length() > 64 ? by.substring(0, 64) : by)
                .thenAccept(success -> {
                    if (plugin.isEnabled() && plugin.store() == store) {
                        send(sender, success ? name + " のネームタグを消しました（全サーバー）"
                                : "DB に書けませんでした", success ? NamedTextColor.GREEN : NamedTextColor.RED);
                    }
                });
    }

    private void show(CommandSender sender, String argument) {
        HiddenStore store = plugin.store();
        UUID uuid = store.findByName(argument).orElse(null);
        OfflinePlayer target = resolve(argument);
        Map<UUID, String> snapshot = store.snapshot();
        if (target != null && snapshot.containsKey(target.getUniqueId())) {
            uuid = target.getUniqueId();
        }
        if (uuid == null) {
            send(sender, argument + " は隠していません", NamedTextColor.YELLOW);
            return;
        }
        Player online = Bukkit.getPlayer(uuid);
        String name = online == null ? snapshot.get(uuid) : online.getName();
        store.show(uuid).thenAccept(success -> {
            if (plugin.isEnabled() && plugin.store() == store) {
                send(sender, success ? name + " のネームタグを戻しました（全サーバー）"
                        : "DB に書けませんでした", success ? NamedTextColor.GREEN : NamedTextColor.RED);
            }
        });
    }

    private OfflinePlayer resolve(String name) {
        Player online = Bukkit.getPlayerExact(name);
        return online == null ? Bukkit.getOfflinePlayerIfCached(name) : online;
    }

    private void usage(CommandSender sender) {
        send(sender, "使い方: /nametag hide <名前> | show <名前> | list | reload", NamedTextColor.YELLOW);
    }

    private void send(CommandSender sender, String message, NamedTextColor color) {
        ((Audience) sender).sendMessage(Component.text(message, color));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!sender.hasPermission("domnametag.admin")) {
            return List.of();
        }
        if (args.length == 1) {
            return matching(SUBCOMMANDS.stream(), args[0]);
        }
        if (args.length == 2) {
            if (args[0].equalsIgnoreCase("hide")) {
                return matching(Bukkit.getOnlinePlayers().stream().map(Player::getName), args[1]);
            }
            if (args[0].equalsIgnoreCase("show")) {
                return matching(plugin.store().snapshot().values().stream(), args[1]);
            }
        }
        return List.of();
    }

    private List<String> matching(Stream<String> values, String prefix) {
        String lower = prefix.toLowerCase(Locale.ROOT);
        return values.filter(name -> name.toLowerCase(Locale.ROOT).startsWith(lower))
                .distinct().sorted(String.CASE_INSENSITIVE_ORDER).toList();
    }
}
