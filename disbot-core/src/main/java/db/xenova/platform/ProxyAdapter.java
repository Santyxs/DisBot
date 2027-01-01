package db.xenova.platform;

import java.util.List;

public interface ProxyAdapter {

    List<String> getOnlinePlayerNames();

    String getPlatformName();

    long startTime();

    void broadcastMessage(String message);

    default String getPlayerPrefix(String playerName) {
        return "";
    }
}