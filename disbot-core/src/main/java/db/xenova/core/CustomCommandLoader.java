package db.xenova.core;

import org.yaml.snakeyaml.Yaml;

import java.io.File;
import java.io.FileInputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;

public final class CustomCommandLoader {

    private static final String DEFAULT_COLOR = "#57F287";
    private static final Pattern COMMAND_NAME_PATTERN = Pattern.compile("^[-_a-z0-9]{1,32}$");
    private static final Set<String> RESERVED_NAMES = Set.of("status");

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
                (dir, name) -> name.toLowerCase(Locale.ROOT).endsWith(".yml")
        );

        if (files == null || files.length == 0) {
            logger.info("No commands found in commands folder.");
            return;
        }

        Arrays.sort(files, Comparator.comparing(File::getName, String.CASE_INSENSITIVE_ORDER));

        Yaml yaml = new Yaml();
        Set<String> usedNames = new HashSet<>(RESERVED_NAMES);

        for (File file : files) {
            try (FileInputStream fis = new FileInputStream(file)) {

                Object loaded = yaml.load(fis);
                if (loaded == null) {
                    logger.warning("Empty file ignored: " + file.getName());
                    continue;
                }
                if (!(loaded instanceof Map<?, ?> rawMap)) {
                    logger.warning("Invalid YAML format ignored: " + file.getName());
                    continue;
                }

                @SuppressWarnings("unchecked")
                Map<String, Object> data = (Map<String, Object>) rawMap;

                String rawName       = getString(data, "name", "");
                String cmdName       = rawName.trim().toLowerCase(Locale.ROOT);
                List<String> rawAliases = getStringList(data, "aliases");
                String desc          = getString(data, "description", "No description").trim();
                String message       = getString(data, "message", "");
                String footer        = getString(data, "footer", "");
                String thumbnail     = getString(data, "thumbnail", "");
                String image         = getString(data, "image", "");
                String embedColor    = getString(data, "embed-color", DEFAULT_COLOR);
                boolean embed        = getBoolean(data, "embed");
                boolean ephemeral    = getBoolean(data, "ephemeral");
                int cooldown         = Math.max(0, getInt(data, "cooldown"));

                if (cmdName.isBlank()) {
                    logger.warning("Command without 'name' ignored: " + file.getName());
                    continue;
                }

                if (!COMMAND_NAME_PATTERN.matcher(cmdName).matches()) {
                    logger.warning("Invalid command name '" + rawName
                            + "' (must match 1-32 chars of a-z, 0-9, '-', '_') in " + file.getName() + "; ignored.");
                    continue;
                }

                if (RESERVED_NAMES.contains(cmdName)) {
                    logger.warning("Reserved command name '" + cmdName + "' in " + file.getName() + "; ignored.");
                    continue;
                }

                if (usedNames.contains(cmdName)) {
                    logger.warning("Duplicate command name or alias collision '" + cmdName
                            + "' in " + file.getName() + "; ignored.");
                    continue;
                }

                if (message.isBlank()) {
                    logger.warning("Command without 'message' ignored: " + file.getName());
                    continue;
                }

                if (desc.isEmpty()) {
                    desc = "No description";
                }

                List<String> validAliases = new ArrayList<>();
                for (String rawAlias : rawAliases) {
                    String alias = rawAlias.trim().toLowerCase(Locale.ROOT);

                    if (alias.isEmpty()) {
                        logger.warning("Empty alias ignored in " + file.getName() + " (command: " + cmdName + ").");
                        continue;
                    }
                    if (!COMMAND_NAME_PATTERN.matcher(alias).matches()) {
                        logger.warning("Invalid alias '" + rawAlias
                                + "' (must match 1-32 chars of a-z, 0-9, '-', '_') in " + file.getName() + "; ignored.");
                        continue;
                    }
                    if (RESERVED_NAMES.contains(alias)) {
                        logger.warning("Reserved alias '" + alias + "' in " + file.getName() + "; ignored.");
                        continue;
                    }
                    if (alias.equals(cmdName) || validAliases.contains(alias) || usedNames.contains(alias)) {
                        logger.warning("Duplicate alias '" + alias + "' in " + file.getName()
                                + " (command: " + cmdName + "); ignored.");
                        continue;
                    }
                    validAliases.add(alias);
                }

                if (!rawName.equals(cmdName)) {
                    logger.info("Command name normalized in " + file.getName() + ": '" + rawName + "' -> '" + cmdName + "'");
                }

                List<String> aliases = List.copyOf(validAliases);
                usedNames.add(cmdName);
                usedNames.addAll(aliases);

                manager.register(new CustomCommandManager.CustomCommand(
                        cmdName, aliases, desc, message, footer, thumbnail, image, embedColor, embed, ephemeral, cooldown
                ));
                logger.info("Command loaded: " + cmdName
                        + (aliases.isEmpty() ? "" : " (aliases: " + aliases + ")"));

            } catch (Exception e) {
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