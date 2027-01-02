package db.xenova.platform;

import net.luckperms.api.LuckPermsProvider;
import net.luckperms.api.model.user.User;

import java.util.List;

public interface ProxyAdapter {

    List<String> getOnlinePlayerNames();

    String getPlatformName();

    long startTime();

    void broadcastMessage(String message);

    // The LuckPerms API is platform independent and thread-safe.
    default String getPlayerPrefix(String playerName) {
        try {
            User user = LuckPermsProvider.get().getUserManager().getUser(playerName);
            if (user == null) return "";

            String prefix = user.getCachedData().getMetaData().getPrefix();
            return prefix != null ? prefix : "";
        } catch (IllegalStateException | NoClassDefFoundError e) {
            return ""; // LuckPerms is not installed or not loaded yet
        }
    }
}