package fr.tropicube.core.commands;

import fr.tropicube.core.TropicubeCore;
import fr.tropicube.core.managers.PermissionManager;
import fr.tropicube.core.util.DurationParser;
import fr.tropicube.core.util.CommandAsync;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.*;
import java.util.stream.Collectors;

// /rank <set|info|list> [player] [rank] [duration]
/** Administers ranks, their priorities and their allocation to players. */
public class GradeCommand implements CommandExecutor, TabCompleter {

    private final TropicubeCore plugin;

    public GradeCommand(TropicubeCore p) { this.plugin = p; }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        var lm = plugin.getLanguageManager();
        var pm = plugin.getPermissionManager();

        if (sender instanceof Player player && pm.getModLevel(player.getUniqueId()) < 3) {
            sender.sendMessage(lm.getComponentForLang(lang(sender), "general.no-permission"));
            return true;
        }
        if (args.length == 0) {
            sender.sendMessage(lm.getComponentForLang(lang(sender), "commands.grade-usage"));
            return true;
        }

        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "list" -> {
                sender.sendMessage(lm.getComponentForLang(lang(sender), "grade.list-header"));
                pm.getAllGrades().values().stream()
                        .sorted(Comparator.comparingInt(PermissionManager.Grade::priority))
                        .forEach(g -> sender.sendMessage(lm.getComponentForLang(lang(sender), "grade.list-entry",
                                g.prefix(), g.displayName(), g.priority())));
            }
            case "set" -> {
                if (args.length < 3) {
                    sender.sendMessage(lm.getComponentForLang(lang(sender), "commands.grade-set-usage"));
                    return true;
                }
                if (!pm.getAllGrades().containsKey(args[2].toUpperCase(Locale.ROOT))) {
                    sender.sendMessage(lm.getComponentForLang(lang(sender), "grade.invalid", args[2]));
                    return true;
                }
                if (sender instanceof Player sPlayer) {
                    int senderLevel = pm.getModLevel(sPlayer.getUniqueId());
                    int targetLevel = pm.getAllGrades().get(args[2].toUpperCase(Locale.ROOT)).defaultModLevel();
                    if (targetLevel >= senderLevel) {
                        sender.sendMessage(lm.getComponentForLang(lang(sender), "grade.no-downgrade"));
                        return true;
                    }
                }
                long duration = -1;
                if (args.length >= 4) {
                    var parsed = DurationParser.parseSeconds(args[3]);
                    if (parsed.isEmpty()) {
                        sender.sendMessage(lm.getComponentForLang(lang(sender), "general.invalid-number"));
                        return true;
                    }
                    duration = parsed.getAsLong();
                }
                String targetName = args[1];
                Player online = plugin.getServer().getPlayer(targetName);
                UUID onlineUuid = online == null ? null : online.getUniqueId();
                String gradeName = args[2].toUpperCase(Locale.ROOT);
                String language = lang(sender);
                long gradeDuration = duration;
                var g = pm.getAllGrades().get(args[2].toUpperCase(Locale.ROOT));
                CommandAsync.run(plugin, sender, language, () -> {
                    UUID target = onlineUuid != null ? onlineUuid
                            : plugin.getPlayerDataManager().getUuidByName(targetName).orElse(null);
                    if (target != null && !target.equals(sender instanceof Player p ? p.getUniqueId() : null))
                        pm.setGrade(target, gradeName, gradeDuration,
                                sender instanceof Player p ? p.getUniqueId() : null, "COMMAND_GRADE");
                    return target;
                }, target -> {
                    if (target == null) sender.sendMessage(lm.getComponentForLang(language,
                            "general.player-not-found", targetName));
                    else if (sender instanceof Player player && target.equals(player.getUniqueId()))
                        sender.sendMessage(lm.getComponentForLang(language, "access.no-self"));
                    else sender.sendMessage(lm.getComponentForLang(language, "grade.set-success",
                            targetName, g.prefix() + g.displayName()));
                });
            }
            case "info" -> {
                if (args.length < 2) {
                    sender.sendMessage(lm.getComponentForLang(lang(sender), "commands.grade-info-usage"));
                    return true;
                }
                String targetName = args[1];
                Player online = plugin.getServer().getPlayer(targetName);
                UUID onlineUuid = online == null ? null : online.getUniqueId();
                String language = lang(sender);
                CommandAsync.run(plugin, sender, language, () -> {
                    UUID target = onlineUuid != null ? onlineUuid
                            : plugin.getPlayerDataManager().getUuidByName(targetName).orElse(null);
                    return target == null ? null : pm.getGradeInfo(target);
                }, g -> {
                    if (g == null) {
                        sender.sendMessage(lm.getComponentForLang(language,
                                "general.player-not-found", targetName));
                        return;
                    }
                    sender.sendMessage(lm.getComponentForLang(language, "commands.grade-info-grade",
                            targetName, g.prefix() + g.displayName()));
                    sender.sendMessage(lm.getComponentForLang(language, "access.grade-defaults",
                            g.defaultVipLevel(), g.defaultModLevel()));
                });
            }
            default -> sender.sendMessage(lm.getComponentForLang(lang(sender), "commands.grade-usage"));
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String label, String[] args) {
        if (sender instanceof Player player && plugin.getPermissionManager().getModLevel(player.getUniqueId()) < 3)
            return Collections.emptyList();
        var pm = plugin.getPermissionManager();

        if (args.length == 1) {
            return filter(List.of("set", "info", "list"), args[0]);
        }
        if (args.length == 2 && !args[0].equalsIgnoreCase("list")) {
            return filter(plugin.getServer().getOnlinePlayers().stream()
                    .map(Player::getName).toList(), args[1]);
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("set")) {
            int senderLevel = sender instanceof Player player ? pm.getModLevel(player.getUniqueId()) : 5;
            return filter(pm.getAllGrades().values().stream()
                    .filter(grade -> grade.defaultModLevel() < senderLevel)
                    .map(PermissionManager.Grade::name).toList(), args[2]);
        }
        return Collections.emptyList();
    }

    private List<String> filter(List<String> options, String prefix) {
        return options.stream()
                .filter(s -> s.toLowerCase(Locale.ROOT).startsWith(prefix.toLowerCase(Locale.ROOT)))
                .sorted()
                .collect(Collectors.toList());
    }

    private String lang(CommandSender sender) {
        return sender instanceof Player p
                ? plugin.getLanguageManager().getPlayerLanguage(p.getUniqueId()) : "fr";
    }
}
