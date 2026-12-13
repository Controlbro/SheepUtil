package com.sheeputil.commands;

import com.sheeputil.SheepUtil;
import com.sheeputil.util.Msg;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.configuration.ConfigurationSection;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Simple commands that show a configured message with a link: /discord, /web, /nucord and any others listed
 * under link-commands in config.yml.
 */
public class LinkCommands implements CommandExecutor {

    private final SheepUtil plugin;
    private final Set<String> dynamicallyRegistered = new HashSet<>();

    public LinkCommands(SheepUtil plugin) {
        this.plugin = plugin;
    }

    public void registerAll() {
        ConfigurationSection sec = plugin.getConfig().getConfigurationSection("link-commands");
        if (sec == null) return;
        for (String name : sec.getKeys(false)) {
            String lower = name.toLowerCase(Locale.ROOT);
            PluginCommand pc = plugin.getCommand(lower);
            if (pc != null) {
                pc.setExecutor(this);
                continue;
            }
            if (dynamicallyRegistered.contains(lower)) continue;
            List<String> aliases = new ArrayList<>(sec.getStringList(name + ".aliases"));
            Command dynamic = new Command(lower, "Shows the " + lower + " link", "/" + lower, aliases) {
                @Override
                public boolean execute(@NotNull CommandSender sender, @NotNull String label, String @NotNull [] args) {
                    return onCommand(sender, this, label, args);
                }
            };
            Bukkit.getCommandMap().register("sheeputil", dynamic);
            dynamicallyRegistered.add(lower);
        }
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command cmd, @NotNull String label, String @NotNull [] args) {
        String name = cmd.getName().toLowerCase(Locale.ROOT);
        ConfigurationSection sec = plugin.getConfig().getConfigurationSection("link-commands." + name);
        if (sec == null) {
            plugin.msg().send(sender, "general.link-not-configured", "command", name);
            return true;
        }
        String perm = sec.getString("permission", "");
        if (!perm.isEmpty() && !sender.hasPermission(perm)) {
            plugin.msg().send(sender, "general.no-permission");
            return true;
        }
        List<String> lines = sec.isList("message") ? sec.getStringList("message") : List.of(sec.getString("message", ""));
        String link = sec.getString("link", "");
        for (String line : lines) sender.sendMessage(Msg.parse(line.replace("{link}", link)));
        return true;
    }
}
