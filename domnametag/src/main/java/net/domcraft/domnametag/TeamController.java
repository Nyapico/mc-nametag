package net.domcraft.domnametag;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Team;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

public final class TeamController {
    private static final String PREFIX = "dnt.";
    private static final String HIDDEN = "dnt.hidden";
    private final Logger logger;

    public TeamController(Logger logger) {
        this.logger = logger;
    }

    public void reconcile(Collection<String> hiddenNames) {
        try {
            Scoreboard main = Bukkit.getScoreboardManager().getMainScoreboard();
            Set<String> hidden = new HashSet<>(hiddenNames);
            for (Team team : new ArrayList<>(main.getTeams())) {
                if (!team.getName().startsWith(PREFIX)) {
                    continue;
                }
                for (String entry : new ArrayList<>(team.getEntries())) {
                    if (!hidden.contains(entry)) {
                        attempt(() -> restore(main, team, entry));
                    }
                }
            }
            for (String name : hidden) {
                attempt(() -> hide(main, name));
            }
            for (Team team : new ArrayList<>(main.getTeams())) {
                attempt(() -> {
                    if (team.getName().startsWith(PREFIX) && team.getSize() == 0) {
                        team.unregister();
                    }
                });
            }
        } catch (RuntimeException e) {
            report(e);
        }
    }

    private void restore(Scoreboard main, Team copy, String name) {
        String originalName = copy.getName().substring(PREFIX.length());
        Team original = HIDDEN.equals(copy.getName()) || originalName.startsWith(PREFIX)
                ? null : main.getTeam(originalName);
        if (original == null) {
            copy.removeEntry(name);
        } else {
            original.addEntry(name);
        }
    }

    private void hide(Scoreboard main, String name) {
        Team current = main.getEntryTeam(name);
        if (current == null) {
            hiddenTeam(main).addEntry(name);
        } else if (HIDDEN.equals(current.getName())) {
            visibility(current);
        } else if (current.getName().startsWith(PREFIX)) {
            String originalName = current.getName().substring(PREFIX.length());
            Team original = originalName.startsWith(PREFIX) ? null : main.getTeam(originalName);
            if (original == null) {
                hiddenTeam(main).addEntry(name);
            } else {
                synchronize(original, current);
            }
        } else {
            Team copy = main.getTeam(PREFIX + current.getName());
            if (copy == null) {
                copy = main.registerNewTeam(PREFIX + current.getName());
            }
            synchronize(current, copy);
            copy.addEntry(name);
        }
    }

    private Team hiddenTeam(Scoreboard main) {
        Team team = main.getTeam(HIDDEN);
        if (team == null) {
            team = main.registerNewTeam(HIDDEN);
        }
        visibility(team);
        return team;
    }

    private void synchronize(Team source, Team copy) {
        // Component で比べる（文字列の get/setPrefix は16進色などを落とす）
        if (!Objects.equals(source.displayName(), copy.displayName())) {
            copy.displayName(source.displayName());
        }
        if (!Objects.equals(source.prefix(), copy.prefix())) {
            copy.prefix(source.prefix());
        }
        if (!Objects.equals(source.suffix(), copy.suffix())) {
            copy.suffix(source.suffix());
        }
        if (source.hasColor() != copy.hasColor()
                || (source.hasColor() && source.getColor() != copy.getColor())) {
            copy.setColor(source.hasColor() ? source.getColor() : ChatColor.RESET);
        }
        if (source.allowFriendlyFire() != copy.allowFriendlyFire()) {
            copy.setAllowFriendlyFire(source.allowFriendlyFire());
        }
        if (source.canSeeFriendlyInvisibles() != copy.canSeeFriendlyInvisibles()) {
            copy.setCanSeeFriendlyInvisibles(source.canSeeFriendlyInvisibles());
        }
        for (Team.Option option : Team.Option.values()) {
            Team.OptionStatus value = option == Team.Option.NAME_TAG_VISIBILITY
                    ? Team.OptionStatus.NEVER : source.getOption(option);
            if (copy.getOption(option) != value) {
                copy.setOption(option, value);
            }
        }
    }

    private void visibility(Team team) {
        if (team.getOption(Team.Option.NAME_TAG_VISIBILITY) != Team.OptionStatus.NEVER) {
            team.setOption(Team.Option.NAME_TAG_VISIBILITY, Team.OptionStatus.NEVER);
        }
    }

    private void attempt(Runnable action) {
        try {
            action.run();
        } catch (RuntimeException e) {
            report(e);
        }
    }

    private void report(RuntimeException e) {
        logger.log(Level.WARNING, "ネームタグの同期に失敗しました。次回再試行します。", e);
    }
}
