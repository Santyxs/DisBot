package db.xenova.paper;

import db.xenova.platform.ProxyAdapter;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.List;

public final class PaperAdapter implements ProxyAdapter {

    private final Plugin plugin;
    private final long startTime;
    // Snapshot refreshed on the main thread, safe to read from any thread.
    private volatile List<String> onlinePlayerNames = List.of();

    public PaperAdapter(Plugin plugin, long startTime) {
        this.plugin    = plugin;
        this.startTime = startTime;
        refreshOnlinePlayers();
        Bukkit.getScheduler().runTaskTimer(plugin, this::refreshOnlinePlayers, 20L, 20L);
    }

    private void refreshOnlinePlayers() {
        onlinePlayerNames = Bukkit.getOnlinePlayers().stream()
                .map(Player::getName)
                .toList();
    }

    public List<String> getOnlinePlayerNames() {
        return onlinePlayerNames;
    }

    public long startTime() {
        return startTime;
    }

    // Runs the task on the main thread without blocking the caller.
    void runOnMainThread(Runnable task) {
        if (Bukkit.isPrimaryThread()) {
            task.run();
        } else if (plugin.isEnabled()) {
            Bukkit.getScheduler().runTask(plugin, task);
        }
    }

    public String getPlatformName() {
        return "Paper";
    }

    public void broadcastMessage(String message) {
        Component component = LegacyComponentSerializer.legacySection().deserialize(message);
        runOnMainThread(() -> Bukkit.broadcast(component));
    }
}
