package db.xenova.core;

import org.yaml.snakeyaml.Yaml;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

public final class CustomCommandLoader {

    private static final String DEFAULT_COLOR = "#57F287";

    private final File commandsFolder;
    private final CustomCommandManager manager;
    private final Logger logger;

    public CustomCommandLoader(File commandsFolder,
                               CustomCommandManager manager,
                               Logger logger) {
        this.commandsFolder = commandsFolder;
        this.manager        = manager;
        this.logger         = logger;
    }

    public void loadAll() {
        if (!commandsFolder.exists()) {
            if (!commandsFolder.mkdirs()) {
                logger.warning("Could not create commands folder.");
                return;
            }
            logger.info("Commands folder created.");
        }

        manager.clear();

        File[] files = commandsFolder.listFiles(
                (dir, name) -> name.toLowerCase().endsWith(".yml")
        );

        if (files == null || files.length == 0) {
            logger.info("No commands found in commands folder.");
            return;
        }

        Yaml yaml = new Yaml();

        for (File file : files) {
            try (FileInputStream fis = new FileInputStream(file)) {

                Map<String, Object> data = yaml.load(fis);

                if (data == null) {
                    logger.warning("Empty file ignored: " + file.getName());
                    continue;
                }

                String cmdName       = getString(data, "name", "");
                List<String> aliases = getStringList(data, "aliases");
                String desc          = getString(data, "description", "No description");
                String message       = getString(data, "message", "");
                String footer        = getString(data, "footer", "");
                String thumbnail     = getString(data, "thumbnail", "");
                String image         = getString(data, "image", "");
                String embedColor    = getString(data, "embed-color", DEFAULT_COLOR);
                boolean embed        = getBoolean(data, "embed");
                boolean ephemeral    = getBoolean(data, "ephemeral");
                int cooldown         = getInt(data, "cooldown");

                if (cmdName.isBlank()) {
                    logger.warning("Command without 'name' ignored: " + file.getName());
                    continue;
                }

                if (message.isBlank()) {
                    logger.warning("Command without 'message' ignored: " + file.getName());
                    continue;
                }

                manager.register(new CustomCommandManager.CustomCommand(
                        cmdName, aliases, desc, message, footer, thumbnail, image, embedColor, embed, ephemeral, cooldown
                ));
                logger.info("Command loaded: " + cmdName
                        + (aliases.isEmpty() ? "" : " (aliases: " + aliases + ")"));

            } catch (IOException e) {
                logger.log(Level.WARNING, "Error reading " + file.getName(), e);
            }
        }

        logger.info("Total commands loaded: " + manager.size());
    }

    public static String getString(Map<String, Object> map, String key, String fallback) {
        if (map == null) return fallback;
        Object val = map.get(key);
        return (val instanceof String s) ? s : fallback;
    }

    public static boolean getBoolean(Map<String, Object> map, String key) {
        if (map == null) return false;
        Object val = map.get(key);
        return (val instanceof Boolean b) ? b : false;
    }

    public static boolean getNestedBoolean(Map<String, Object> map, String section, String key, boolean fallback) {
        if (map == null) return fallback;
        Object sectionVal = map.get(section);
        if (sectionVal instanceof Map<?, ?> subMap) {
            Object val = subMap.get(key);
            if (val instanceof Boolean b) {
                return b;
            }
        }
        return fallback;
    }

    public static int getInt(Map<String, Object> map, String key) {
        if (map == null) return 0;
        Object val = map.get(key);
        return (val instanceof Integer i) ? i : 0;
    }

    public static List<String> getStringList(Map<String, Object> map, String key) {
        if (map == null) return List.of();
        Object val = map.get(key);
        if (val instanceof List<?> list) {
            return list.stream()
                    .filter(e -> e instanceof String)
                    .map(e -> (String) e)
                    .toList();
        }
        return List.of();
    }
}