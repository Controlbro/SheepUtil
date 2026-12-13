package com.sheeputil.gui;

import com.sheeputil.SheepUtil;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/** Asks a player to type something in chat (used by GUIs for text / amount input). */
public class ChatInput implements Listener {

    private record Pending(Consumer<String> onInput, Runnable onCancel, long expires) {
    }

    private final SheepUtil plugin;
    private final Map<UUID, Pending> pending = new ConcurrentHashMap<>();

    public ChatInput(SheepUtil plugin) {
        this.plugin = plugin;
    }

    public void prompt(Player p, Component prompt, Consumer<String> onInput, Runnable onCancel) {
        plugin.later(1, () -> {
            if (pending.containsKey(p.getUniqueId())) p.closeInventory();
        });
        pending.put(p.getUniqueId(), new Pending(onInput, onCancel, System.currentTimeMillis() + 120_000));
        p.sendMessage(prompt);
        plugin.msg().send(p, "general.input-hint");
    }

    public boolean isWaiting(Player p) {
        return pending.containsKey(p.getUniqueId());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onChat(AsyncChatEvent e) {
        Player p = e.getPlayer();
        Pending input = pending.remove(p.getUniqueId());
        if (input == null) return;
        e.setCancelled(true);
        String text = PlainTextComponentSerializer.plainText().serialize(e.message()).trim();
        plugin.sync(() -> {
            if (!p.isOnline()) return;
            if (System.currentTimeMillis() > input.expires()) {
                plugin.msg().send(p, "general.input-expired");
                return;
            }
            if (text.equalsIgnoreCase("cancel")) {
                plugin.msg().send(p, "general.input-cancelled");
                if (input.onCancel() != null) input.onCancel().run();
                return;
            }
            input.onInput().accept(text);
        });
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        pending.remove(e.getPlayer().getUniqueId());
    }
}
