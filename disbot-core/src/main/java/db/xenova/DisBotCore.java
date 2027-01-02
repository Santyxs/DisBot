package db.xenova;

import db.xenova.core.CustomCommandLoader;
import db.xenova.core.CustomCommandManager;
import db.xenova.discord.ChatBridgeListener;
import db.xenova.discord.MessageResolver;
import db.xenova.discord.PrefixCommandsListener;
import db.xenova.discord.SlashCommandsListener;
import db.xenova.platform.ProxyAdapter;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.interactions.commands.Command;
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData;
import net.dv8tion.jda.api.requests.GatewayIntent;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

public final class DisBotCore {

    private static final String SLASH_STATE_FILE = "registered-slash-commands.yml";

    private final File dataFolder;
    private final Logger logger;
    private final ProxyAdapter proxy;
    private final Object stateFileLock = new Object();

    private volatile JDA jda;               // only set once the connection is ready
    private JDA client;                     // set as soon as it is built, so stop() can close it
    private boolean stopped;
    private CustomCommandLoader loader;
    private ChatBridgeListener chatBridgeListener;
    private PrefixCommandsListener prefixListener;
    private SlashCommandsListener slashListener;
    private String activeToken = "";

    private volatile List<String> bridgeChannels = List.of();
    private volatile String mcToDiscordFormat    = "**{luckperms_prefix} {username}:** {message}";
    private boolean commandsEnabled              = true;
    private boolean prefixCommandsEnabled        = true;
    private boolean slashCommandsEnabled         = true;
    private boolean slashCleanupEnabled          = false;

    private volatile boolean joinEmbedEnabled    = false;
    private volatile String joinEmbedMessage     = "**{username}** se ha unido al servidor.";
    private volatile String joinEmbedColor       = "#57F287";
    private volatile String joinEmbedThumbnail   = "";

    private volatile boolean leaveEmbedEnabled   = false;
    private volatile String leaveEmbedMessage    = "**{username}** ha salido del servidor.";
    private volatile String leaveEmbedColor      = "#ED4245";
    private volatile String leaveEmbedThumbnail  = "";

    private record LoadedConfig(
            String token,
            String prefix,
            String botName,
            boolean commandsEnabled,
            boolean prefixCommandsEnabled,
            boolean slashCommandsEnabled,
            boolean slashCleanupEnabled,
            List<String> allowedChannels,
            List<String> bridgeChannels,
            String discordToMcFormat,
            String mcToDiscordFormat,
            boolean joinEmbedEnabled,
            String joinEmbedMessage,
            String joinEmbedColor,
            String joinEmbedThumbnail,
            boolean leaveEmbedEnabled,
            String leaveEmbedMessage,
            String leaveEmbedColor,
            String leaveEmbedThumbnail
    ) {}

    public DisBotCore(File dataFolder, Logger logger, ProxyAdapter proxy) {
        this.dataFolder = dataFolder;
        this.logger     = logger;
        this.proxy      = proxy;
    }

    // ─── Getters ─────────────────────────────────────────────────────

    public ProxyAdapter getProxy() {
        return proxy;
    }

    // ─── Bridge MC → Discord ──────────────────────────────────────────────────

    public void sendToDiscord(String playerName, String message, String luckpermsPrefix) {
        if (jda == null) return;
        if (bridgeChannels.isEmpty()) return;

        // Prefixes usually carry & color codes, which Discord would show as text.
        String prefix = luckpermsPrefix.replaceAll("(?i)[§&](#[0-9a-f]{6}|[0-9a-fk-orx])", "").trim();
        // Without a prefix, drop its trailing space so Markdown such as ** still works.
        String format = prefix.isEmpty()
                ? mcToDiscordFormat.replace("{luckperms_prefix} ", "")
                : mcToDiscordFormat;

        String formatted = format
                .replace("{luckperms_prefix}", prefix)
                .replace("{username}", MessageResolver.escapeMarkdown(playerName))
                .replace("{message}", MessageResolver.escapeMarkdown(message));

        formatted = formatted.replaceAll("§[0-9a-fk-orA-FK-OR]", "");

        final String finalFormatted = formatted;
        for (String channelId : bridgeChannels) {
            TextChannel channel = jda.getTextChannelById(channelId);
            if (channel != null) {
                // From Minecraft only users can be pinged, never @everyone, @here or roles.
                channel.sendMessage(finalFormatted).setAllowedMentions(EnumSet.of(Message.MentionType.USER)).queue(
                        ok  -> logger.fine("[MC→Discord] " + finalFormatted),
                        err -> logger.warning("[MC→Discord] Error en canal " + channelId + ": " + err.getMessage())
                );
            } else {
                logger.warning("[MC→Discord] Canal no encontrado: " + channelId);
            }
        }
    }

    // ─── Join / Leave embeds MC → Discord ─────────────────────────────────────

    public void sendJoinEmbed(String playerName) {
        sendStatusEmbed(joinEmbedEnabled, joinEmbedMessage, joinEmbedColor, joinEmbedThumbnail, playerName, "Join");
    }

    public void sendLeaveEmbed(String playerName) {
        sendStatusEmbed(leaveEmbedEnabled, leaveEmbedMessage, leaveEmbedColor, leaveEmbedThumbnail, playerName, "Leave");
    }

    private void sendStatusEmbed(boolean enabled, String message, String hexColor, String thumbnail, String playerName, String logLabel) {
        if (jda == null) return;
        if (!enabled || message.isBlank()) return;
        if (bridgeChannels.isEmpty()) return;

        String description = message.replace("{username}", MessageResolver.escapeMarkdown(playerName));

        EmbedBuilder embed = new EmbedBuilder()
                .setDescription(description)
                .setColor(MessageResolver.parseColor(hexColor));

        if (!thumbnail.isBlank()) {
            embed.setThumbnail(thumbnail);
        }

        for (String channelId : bridgeChannels) {
            TextChannel channel = jda.getTextChannelById(channelId);
            if (channel != null) {
                channel.sendMessageEmbeds(embed.build()).queue(
                        ok  -> logger.fine("[MC→Discord] " + logLabel + " embed: " + playerName),
                        err -> logger.warning("[MC→Discord] Error enviando " + logLabel + " embed: " + err.getMessage())
                );
            } else {
                logger.warning("[MC→Discord] Canal no encontrado: " + channelId);
            }
        }
    }

    // ─── Life Cycle ────────────────────────────────────────────────────────

    public void start(Consumer<ReloadCallback> registerCommand) {
        logger.info("╔══════════════════════════╗");
        logger.info("║  DisBot - Starting ...   ║");
        logger.info("╚══════════════════════════╝");

        registerCommand.accept(this::reload);

        if (!dataFolder.exists() && !dataFolder.mkdirs()) {
            logger.severe("Could not create data folder: " + dataFolder.getAbsolutePath());
            return;
        }

        // ── Config ────────────────────────────────────────────────────────────
        LoadedConfig cfg = loadConfig();
        if (cfg == null) return;

        if (cfg.token().isBlank() || cfg.token().equals("TOKEN-HERE")) {
            logger.severe("Please set 'discord-token' in config.yml.");
            return;
        }

        activeToken = cfg.token();
        logConfigSummary(cfg);
        logger.info("Platform: " + proxy.getPlatformName());

        applyRuntimeState(cfg);

        // ── Connection JDA ──────────────────────────────────────────────────────
        // Low memory profile: no member or extra caches, and only the events DisBot reads.
        JDABuilder builder = JDABuilder.createLight(cfg.token(),
                GatewayIntent.GUILD_MESSAGES, GatewayIntent.DIRECT_MESSAGES, GatewayIntent.MESSAGE_CONTENT);

        if (chatBridgeListener != null) {
            builder.addEventListeners(chatBridgeListener);
        }
        if (prefixListener != null) {
            builder.addEventListeners(prefixListener);
        }
        if (slashListener != null) {
            builder.addEventListeners(slashListener);
        }

        // Connect off the server thread so startup is not delayed.
        Thread connector = new Thread(() -> connect(builder, cfg.prefix()), "DisBot-Connect");
        connector.setDaemon(true);
        connector.start();
    }

    private void connect(JDABuilder builder, String prefix) {
        try {
            JDA built;
            synchronized (this) {
                if (stopped) return;
                built = builder.build();
                client = built;
            }

            built.awaitReady();

            synchronized (this) {
                if (stopped) return;
                jda = built;
                logger.info("Connected to Discord as: " + jda.getSelfUser().getAsTag());
                syncSlashCommands(null);
                logCommandStatus(prefix);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            logger.log(Level.SEVERE, "Discord connection interrupted.", e);
        } catch (Exception e) {
            synchronized (this) {
                if (stopped) return; // shutting down while connecting is expected
            }
            logger.log(Level.SEVERE, "Error connecting to Discord.", e);
        }
    }

    public void stop() {
        JDA toClose;
        synchronized (this) {
            stopped = true;
            toClose = client;
            jda = null;
        }
        if (toClose != null) {
            logger.info("Closing Discord connection...");
            toClose.shutdown();
        }
        logger.info("Plugin stopped.");
    }

    // ─── Reload ───────────────────────────────────────────────────────────────

    public enum ReloadResult {
        SUCCESS("Reload complete."),
        CONFIG_ERROR("Reload failed: could not read config.yml. The previous configuration is still active."),
        SYNC_FAILED("Configuration reloaded, but slash command sync failed. Check the console."),
        NOT_CONNECTED("Cannot reload: Discord is not connected.");

        private final String message;

        ReloadResult(String message) {
            this.message = message;
        }

        public String message() {
            return message;
        }
    }

    @FunctionalInterface
    public interface ReloadCallback {
        void reload(Consumer<ReloadResult> onDone);
    }

    public synchronized void reload(Consumer<ReloadResult> onDone) {
        if (jda == null) {
            logger.warning("Cannot reload: Discord is not connected.");
            onDone.accept(ReloadResult.NOT_CONNECTED);
            return;
        }

        LoadedConfig cfg = loadConfig();
        if (cfg == null) {
            logger.warning("Reload aborted: keeping previous configuration.");
            onDone.accept(ReloadResult.CONFIG_ERROR);
            return;
        }

        if (!cfg.token().equals(activeToken)) {
            logger.warning("discord-token changed in config.yml — restart the server for the new token to take effect.");
        }

        logConfigSummary(cfg);

        // Detach previous listeners before swapping state
        if (chatBridgeListener != null) jda.removeEventListener(chatBridgeListener);
        if (prefixListener != null)     jda.removeEventListener(prefixListener);
        if (slashListener != null)      jda.removeEventListener(slashListener);

        applyRuntimeState(cfg);

        if (chatBridgeListener != null) jda.addEventListener(chatBridgeListener);
        if (prefixListener != null)     jda.addEventListener(prefixListener);
        if (slashListener != null)      jda.addEventListener(slashListener);

        logCommandStatus(cfg.prefix());

        syncSlashCommands(ok -> onDone.accept(ok ? ReloadResult.SUCCESS : ReloadResult.SYNC_FAILED));
    }

    // ─── Helpers ─────────────────────────────────────────────────────

    private LoadedConfig loadConfig() {
        File configFile = new File(dataFolder, "config.yml");
        copyDefaultIfMissing(configFile, "config.yml");

        org.yaml.snakeyaml.Yaml yaml = new org.yaml.snakeyaml.Yaml();
        Map<String, Object> config;
        try (var in = new java.io.FileInputStream(configFile)) {
            config = yaml.load(in);
            if (config == null) {
                logger.severe("config.yml is empty.");
                return null;
            }
        } catch (Exception e) {
            logger.log(Level.SEVERE, "Error reading config.yml", e);
            return null;
        }

        String token                 = CustomCommandLoader.getString(config, "discord-token", "");
        String prefix                = CustomCommandLoader.getString(config, "command-prefix", "db!");
        String botName               = CustomCommandLoader.getString(config, "bot-name", "DisBot");
        boolean cmdEnabled           = CustomCommandLoader.getNestedBoolean(config, "commands", "enabled", true);
        boolean prefixEnabled        = cmdEnabled && CustomCommandLoader.getNestedBoolean(config, "commands", "prefix", true);
        boolean slashEnabled         = cmdEnabled && CustomCommandLoader.getNestedBoolean(config, "commands", "slash", true);
        boolean cleanupEnabled       = CustomCommandLoader.getNestedBoolean(config, "commands", "cleanup", false);
        if (prefixEnabled && prefix.isBlank()) {
            logger.warning("commands.prefix is true, but 'command-prefix' is empty. Disabling prefix commands.");
            prefixEnabled = false;
        }
        List<String> allowedChannels = CustomCommandLoader.getStringList(config, "allowed-channels");
        List<String> srvChannels     = CustomCommandLoader.getStringList(config, "server-channel-id");
        String discordToMcFormat     = CustomCommandLoader.getString(config, "discord-to-minecraft-format", "&9[&bDC]&9 {role}  &c{username} &7: &f{message}");
        String mcToDcFormat          = CustomCommandLoader.getString(config, "minecraft-to-discord-format", "**{luckperms_prefix} {username}:** {message}");
        boolean joinEnabled          = CustomCommandLoader.getBoolean(config, "join-embed-enabled");
        String joinMessage           = CustomCommandLoader.getString(config, "join-embed-message", "**{username}** se ha unido al servidor.");
        String joinColor             = CustomCommandLoader.getString(config, "join-embed-color", "#57F287");
        String joinThumbnail         = CustomCommandLoader.getString(config, "join-embed-thumbnail", "");
        boolean leaveEnabled         = CustomCommandLoader.getBoolean(config, "leave-embed-enabled");
        String leaveMessage          = CustomCommandLoader.getString(config, "leave-embed-message", "**{username}** ha salido del servidor.");
        String leaveColor            = CustomCommandLoader.getString(config, "leave-embed-color", "#ED4245");
        String leaveThumbnail        = CustomCommandLoader.getString(config, "leave-embed-thumbnail", "");

        return new LoadedConfig(
                token, prefix, botName,
                cmdEnabled, prefixEnabled, slashEnabled, cleanupEnabled,
                allowedChannels, srvChannels,
                discordToMcFormat, mcToDcFormat,
                joinEnabled, joinMessage, joinColor, joinThumbnail,
                leaveEnabled, leaveMessage, leaveColor, leaveThumbnail
        );
    }

    private void applyRuntimeState(LoadedConfig cfg) {
        commandsEnabled       = cfg.commandsEnabled();
        prefixCommandsEnabled = cfg.prefixCommandsEnabled();
        slashCommandsEnabled  = cfg.slashCommandsEnabled();
        slashCleanupEnabled   = cfg.slashCleanupEnabled();
        bridgeChannels        = cfg.bridgeChannels();
        mcToDiscordFormat     = cfg.mcToDiscordFormat();
        joinEmbedEnabled      = cfg.joinEmbedEnabled();
        joinEmbedMessage      = cfg.joinEmbedMessage();
        joinEmbedColor        = cfg.joinEmbedColor();
        joinEmbedThumbnail    = cfg.joinEmbedThumbnail();
        leaveEmbedEnabled     = cfg.leaveEmbedEnabled();
        leaveEmbedMessage     = cfg.leaveEmbedMessage();
        leaveEmbedColor       = cfg.leaveEmbedColor();
        leaveEmbedThumbnail   = cfg.leaveEmbedThumbnail();

        if (bridgeChannels.isEmpty()) {
            chatBridgeListener = null;
        } else {
            chatBridgeListener = new ChatBridgeListener(
                    bridgeChannels, proxy, logger, cfg.discordToMcFormat(), prefixCommandsEnabled ? cfg.prefix() : ""
            );
        }

        prefixListener = null;
        slashListener = null;

        if (prefixCommandsEnabled || slashCommandsEnabled) {
            CustomCommandManager commandManager = new CustomCommandManager();
            File commandsFolder = new File(dataFolder, "commands");
            copyDefaultCommandsIfMissing(commandsFolder);
            loader = new CustomCommandLoader(commandsFolder, commandManager, logger);
            loader.loadAll();

            if (prefixCommandsEnabled) {
                prefixListener = new PrefixCommandsListener(
                        cfg.prefix(), cfg.botName(), cfg.allowedChannels(), commandManager, proxy, logger
                );
            }
            if (slashCommandsEnabled) {
                slashListener = new SlashCommandsListener(
                        cfg.botName(), cfg.allowedChannels(), commandManager, proxy, logger
                );
            }
        } else {
            loader = null;
            if (!commandsEnabled) {
                logger.info("Commands disabled (commands.enabled: false).");
            } else {
                logger.info("Commands disabled (commands.prefix: false, commands.slash: false).");
            }
        }
    }

    private void logConfigSummary(LoadedConfig cfg) {
        if (cfg.allowedChannels().isEmpty()) {
            logger.info("No channel restriction set — responding in all channels.");
        } else {
            logger.info("Allowed channels: " + cfg.allowedChannels());
        }

        if (cfg.bridgeChannels().isEmpty()) {
            logger.warning("No bridge channels set (server-channel-id). Chat bridge MC↔Discord disabled.");
        } else {
            logger.info("Bridge channels: " + cfg.bridgeChannels());
        }
    }

    private void logCommandStatus(String prefix) {
        if (prefixCommandsEnabled && slashCommandsEnabled) {
            logger.info("✔ DisBot active. Prefix: " + prefix + " | Slash: enabled");
        } else if (prefixCommandsEnabled) {
            logger.info("✔ DisBot active. Prefix: " + prefix + " | Slash: disabled");
        } else if (slashCommandsEnabled) {
            logger.info("✔ DisBot active. Prefix: disabled | Slash: enabled");
        } else {
            logger.info("✔ DisBot active (commands disabled).");
        }
    }

    private void syncSlashCommands(Consumer<Boolean> onDone) {
        final boolean cleanup = slashCleanupEnabled;

        // Slash disabled and no cleanup: leave Discord and the state file untouched.
        if (!slashCommandsEnabled && !cleanup) {
            if (onDone != null) onDone.accept(true);
            return;
        }

        final List<SlashCommandData> desired = (slashCommandsEnabled && slashListener != null)
                ? slashListener.buildSlashCommandData()
                : List.of();
        final Map<String, String> tracked = loadTrackedSlashCommands();

        if (desired.isEmpty() && tracked.isEmpty()) {
            if (onDone != null) onDone.accept(true);
            return;
        }

        jda.retrieveCommands().queue(existingCommands -> {
            Map<String, Command> existingByName = new HashMap<>();
            Map<String, Command> existingById = new HashMap<>();
            for (Command cmd : existingCommands) {
                if (cmd.getType() == Command.Type.SLASH) {
                    existingByName.put(cmd.getName().toLowerCase(), cmd);
                    existingById.put(cmd.getId(), cmd);
                }
            }

            List<SlashCommandData> toUpsert = new ArrayList<>();
            List<Command> toDelete = new ArrayList<>();
            Set<String> desiredNames = new HashSet<>();
            Map<String, String> nextTracked = Collections.synchronizedMap(new LinkedHashMap<>());
            int unchanged = 0;
            int conflicts = 0;

            for (SlashCommandData data : desired) {
                String name = data.getName().toLowerCase();
                desiredNames.add(name);
                Command existing = existingByName.get(name);
                String trackedId = tracked.get(name);

                if (existing == null) {
                    // Does not exist in Discord yet — safe to create and take ownership.
                    toUpsert.add(data);
                } else if (trackedId != null && trackedId.equals(existing.getId())) {
                    // Confirmed ownership by exact Discord command ID.
                    if (existing.getDescription().equals(data.getDescription())
                            && existing.getOptions().isEmpty()) {
                        nextTracked.put(name, existing.getId());
                        unchanged++;
                    } else {
                        toUpsert.add(data);
                    }
                } else {
                    // Exists in Discord with an unmanaged/different ID — do not adopt or overwrite.
                    conflicts++;
                    logger.warning("Skipping slash command '/" + data.getName()
                            + "' (id: " + existing.getId()
                            + "): a global command with that name already exists and is not managed by DisBot.");
                }
            }

            for (Map.Entry<String, String> entry : tracked.entrySet()) {
                String trackedName = entry.getKey();
                String trackedId = entry.getValue();
                if (desiredNames.contains(trackedName)) continue;

                Command existing = existingById.get(trackedId);
                if (existing == null || !existing.getName().equalsIgnoreCase(trackedName)) continue;

                if (cleanup) {
                    toDelete.add(existing);
                } else {
                    nextTracked.put(trackedName, trackedId); // keep it for a future cleanup
                }
            }

            int totalOps = toUpsert.size() + toDelete.size();
            if (totalOps == 0) {
                if (!nextTracked.equals(tracked)) {
                    saveTrackedSlashCommands(nextTracked);
                }
                if (desired.isEmpty()) {
                    logger.info("No previously tracked DisBot slash commands remain on Discord.");
                } else {
                    logger.info("Slash commands up to date (unchanged: " + unchanged
                            + (conflicts > 0 ? ", skipped conflicts: " + conflicts : "")
                            + ").");
                }
                if (onDone != null) onDone.accept(true);
                return;
            }

            final int skipped = unchanged;
            final int skippedConflicts = conflicts;
            AtomicInteger remaining = new AtomicInteger(totalOps);
            AtomicInteger synced = new AtomicInteger();
            AtomicInteger deleted = new AtomicInteger();
            AtomicInteger failed = new AtomicInteger();

            Runnable finishOne = () -> {
                if (remaining.decrementAndGet() == 0) {
                    saveTrackedSlashCommands(nextTracked);
                    logger.info("Slash commands synced: " + synced.get()
                            + ", deleted: " + deleted.get()
                            + ", unchanged: " + skipped
                            + (skippedConflicts > 0 ? ", skipped conflicts: " + skippedConflicts : "")
                            + (failed.get() > 0 ? ", failed: " + failed.get() : "")
                            + ".");
                    if (onDone != null) onDone.accept(failed.get() == 0);
                }
            };

            for (SlashCommandData data : toUpsert) {
                String name = data.getName().toLowerCase();
                jda.upsertCommand(data).queue(
                        cmd -> {
                            nextTracked.put(name, cmd.getId());
                            synced.incrementAndGet();
                            finishOne.run();
                        },
                        err -> {
                            String prevId = tracked.get(name);
                            if (prevId != null) {
                                nextTracked.put(name, prevId);
                            }
                            failed.incrementAndGet();
                            logger.warning("Failed to upsert slash command '/" + data.getName()
                                    + "': " + err.getMessage());
                            finishOne.run();
                        }
                );
            }

            for (Command cmd : toDelete) {
                String name = cmd.getName().toLowerCase();
                jda.deleteCommandById(cmd.getId()).queue(
                        ok -> {
                            deleted.incrementAndGet();
                            finishOne.run();
                        },
                        err -> {
                            nextTracked.put(name, cmd.getId());
                            failed.incrementAndGet();
                            logger.warning("Failed to delete slash command '/" + cmd.getName()
                                    + "' (id: " + cmd.getId() + "): " + err.getMessage());
                            finishOne.run();
                        }
                );
            }
        }, err -> {
            logger.warning("Could not retrieve existing global Discord commands; skipping sync to avoid overwriting: "
                    + err.getMessage());
            if (onDone != null) onDone.accept(false);
        });
    }

    private Map<String, String> loadTrackedSlashCommands() {
        synchronized (stateFileLock) {
            File stateFile = new File(dataFolder, SLASH_STATE_FILE);
            if (!stateFile.exists()) {
                return Map.of();
            }

            org.yaml.snakeyaml.Yaml yaml = new org.yaml.snakeyaml.Yaml();
            try (var in = new java.io.FileInputStream(stateFile)) {
                Object loaded = yaml.load(in);
                if (loaded instanceof Map<?, ?> map) {
                    Map<String, String> result = new LinkedHashMap<>();
                    for (Map.Entry<?, ?> entry : map.entrySet()) {
                        if (entry.getKey() != null && entry.getValue() != null) {
                            String name = String.valueOf(entry.getKey()).trim().toLowerCase();
                            String id = String.valueOf(entry.getValue()).trim();
                            if (!name.isEmpty() && !id.isEmpty()) {
                                result.put(name, id);
                            }
                        }
                    }
                    return result;
                }
            } catch (Exception e) {
                logger.log(Level.WARNING, "Could not read " + SLASH_STATE_FILE + "; ignoring tracked state for this sync.", e);
            }
            return Map.of();
        }
    }

    private void saveTrackedSlashCommands(Map<String, String> tracked) {
        synchronized (stateFileLock) {
            File stateFile = new File(dataFolder, SLASH_STATE_FILE);
            try {
                if (tracked.isEmpty()) {
                    Files.deleteIfExists(stateFile.toPath());
                    return;
                }

                StringBuilder sb = new StringBuilder();
                sb.append("# Managed by DisBot — do not edit manually.\n");
                sb.append("# Tracks global slash commands registered by DisBot for safe selective cleanup.\n");
                synchronized (tracked) {
                    for (Map.Entry<String, String> entry : tracked.entrySet()) {
                        sb.append(entry.getKey()).append(": \"").append(entry.getValue()).append("\"\n");
                    }
                }
                Files.writeString(stateFile.toPath(), sb.toString());
            } catch (IOException e) {
                logger.log(Level.WARNING, "Could not write " + SLASH_STATE_FILE, e);
            }
        }
    }

    private void copyDefaultIfMissing(File target, String resourceName) {
        if (target.exists()) return;
        try (InputStream in = DisBotCore.class.getClassLoader().getResourceAsStream(resourceName)) {
            if (in == null) {
                logger.warning("Resource not found in jar: " + resourceName);
                return;
            }
            Files.copy(in, target.toPath());
            logger.info("Created: " + target.getName());
        } catch (IOException e) {
            logger.log(Level.WARNING, "Could not copy " + resourceName, e);
        }
    }

    private void copyDefaultCommandsIfMissing(File commandsFolder) {
        if (!commandsFolder.exists()) {
            if (!commandsFolder.mkdirs()) {
                logger.warning("Could not create commands folder.");
                return;
            }
            copyDefaultIfMissing(new File(commandsFolder, "example.yml"), "commands/example.yml");
            copyDefaultIfMissing(new File(commandsFolder, "playerslist.yml"), "commands/playerslist.yml");
            copyDefaultIfMissing(new File(commandsFolder, "help.yml"), "commands/help.yml");
        }
    }
}