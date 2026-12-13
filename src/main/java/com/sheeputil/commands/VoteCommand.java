package com.sheeputil.commands;

import com.sheeputil.SheepUtil;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Map;

public class VoteCommand implements CommandExecutor {

    private final SheepUtil plugin;

    public VoteCommand(SheepUtil plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command cmd, @NotNull String label, String @NotNull [] args) {
        plugin.msg().send(sender, "vote.header");
        List<Map<?, ?>> sites = plugin.getConfig().getMapList("vote.sites");
        int i = 1;
        for (Map<?, ?> site : sites) {
            Object name = site.get("name");
            Object url = site.get("url");
            if (url == null) continue;
            plugin.msg().send(sender, "vote.entry", "number", i++, "name", name == null ? url : name, "url", url);
        }
        if (sites.isEmpty()) plugin.msg().send(sender, "vote.none");
        plugin.msg().send(sender, "vote.footer");
        return true;
    }
}
