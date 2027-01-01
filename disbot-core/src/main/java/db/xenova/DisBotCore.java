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
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.interactions.commands.Command;
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData;
import net.dv8tion.jda.api.requests.GatewayIntent;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

public final class DisBotCore {

    private final File dataFolder;
    private final Logger logger;
    private final ProxyAdapter proxy;

    private JDA jda;
    private CustomCommandLoader loader;
    private SlashCommandsListener slashListener;

    private List<String> bridgeChannels = List.of();
    private String mcToDiscordFormat    = "**{luckperms_prefix} {username}:** {message}";
    private boolean commandsEnabled       = true;
    private boolean prefixCommandsEnabled = true;
    private boolean slashCommandsEnabled  = true;

    private boolean joinEmbedEnabled    = false;
    private String joinEmbedMessage     = "**{username}** se ha unido al servidor.";
    private String joinEmbedColor       = "#57F287";
    private String joinEmbedThumbnail   = "";

    private boolean leaveEmbedEnabled   = false;
    private String leaveEmbedMessage    = "**{username}** ha salido del servidor.";
    private String leaveEmbedColor      = "#ED4245";
    private String leaveEmbedThumbnail  = "";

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

        String formatted = mcToDiscordFormat
                .replace("{username}", playerName)
                .replace("{message}", message)
                .replace("{luckperms_prefix}", luckpermsPrefix);

        formatted = formatted.replaceAll("§[0-9a-fk-orA-FK-OR]", "");

        final String finalFormatted = formatted;
        for (String channelId : bridgeChannels) {
            TextChannel channel = jda.getTextChannelById(channelId);
            if (channel != null) {
                channel.sendMessage(finalFormatted).queue(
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

        String description = message.replace("{username}", playerName);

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
        File configFile = new File(dataFolder, "config.yml");
        copyDefaultIfMissing(configFile, "config.yml");

        org.yaml.snakeyaml.Yaml yaml = new org.yaml.snakeyaml.Yaml();
        Map<String, Object> config;
        try (var in = new java.io.FileInputStream(configFile)) {
            config = yaml.load(in);
        } catch (IOException e) {
            logger.log(Level.SEVERE, "Error reading config.yml", e);
            return;
        }

        String token                 = CustomCommandLoader.getString(config, "discord-token", "");
        String prefix                = CustomCommandLoader.getString(config, "command-prefix", "db!");
        String botName               = CustomCommandLoader.getString(config, "bot-name", "DisBot");
        commandsEnabled              = CustomCommandLoader.getNestedBoolean(config, "commands", "enabled", true);
        prefixCommandsEnabled        = commandsEnabled && CustomCommandLoader.getNestedBoolean(config, "commands", "prefix", true);
        slashCommandsEnabled         = commandsEnabled && CustomCommandLoader.getNestedBoolean(config, "commands", "slash", true);
        if (prefixCommandsEnabled && prefix.isBlank()) {
            logger.warning("commands.prefix is true, but 'command-prefix' is empty. Disabling prefix commands.");
            prefixCommandsEnabled = false;
        }
        List<String> allowedChannels = CustomCommandLoader.getStringList(config, "allowed-channels");
        bridgeChannels               = CustomCommandLoader.getStringList(config, "server-channel-id");
        String discordToMcFormat     = CustomCommandLoader.getString(config, "discord-to-minecraft-format", "&9[&bDC]&9 {role}  &c{username} &7: &f{message}");
        mcToDiscordFormat            = CustomCommandLoader.getString(config, "minecraft-to-discord-format", "**{luckperms_prefix} {username}:** {message}");
        joinEmbedEnabled             = CustomCommandLoader.getBoolean(config, "join-embed-enabled");
        joinEmbedMessage             = CustomCommandLoader.getString(config, "join-embed-message", "**{username}** se ha unido al servidor.");
        joinEmbedColor               = CustomCommandLoader.getString(config, "join-embed-color", "#57F287");
        joinEmbedThumbnail           = CustomCommandLoader.getString(config, "join-embed-thumbnail", "");
        leaveEmbedEnabled            = CustomCommandLoader.getBoolean(config, "leave-embed-enabled");
        leaveEmbedMessage            = CustomCommandLoader.getString(config, "leave-embed-message", "**{username}** ha salido del servidor.");
        leaveEmbedColor              = CustomCommandLoader.getString(config, "leave-embed-color", "#ED4245");
        leaveEmbedThumbnail          = CustomCommandLoader.getString(config, "leave-embed-thumbnail", "");

        if (token.isBlank() || token.equals("TOKEN-HERE")) {
            logger.severe("Please set 'discord-token' in config.yml.");
            return;
        }

        if (allowedChannels.isEmpty()) {
            logger.info("No channel restriction set — responding in all channels.");
        } else {
            logger.info("Allowed channels: " + allowedChannels);
        }

        if (bridgeChannels.isEmpty()) {
            logger.warning("No bridge channels set (server-channel-id). Chat bridge MC→Discord disabled.");
        } else {
            logger.info("Bridge channels: " + bridgeChannels);
        }

        logger.info("Platform: " + proxy.getPlatformName());

        List<String> chatListenChannels = bridgeChannels.isEmpty() ? allowedChannels : bridgeChannels;
        ChatBridgeListener chatBridgeListener = new ChatBridgeListener(
                chatListenChannels, proxy, logger, discordToMcFormat, prefixCommandsEnabled ? prefix : ""
        );

        PrefixCommandsListener prefixListener = null;
        if (prefixCommandsEnabled || slashCommandsEnabled) {
            // ── Custom Commands ───────────────────────────────────────────
            CustomCommandManager commandManager = new CustomCommandManager();
            File commandsFolder = new File(dataFolder, "commands");
            copyDefaultCommandsIfMissing(commandsFolder);
            loader = new CustomCommandLoader(commandsFolder, commandManager, logger);
            loader.loadAll();

            // ── Discord Listeners ──────────────────────────────────────────
            if (prefixCommandsEnabled) {
                prefixListener = new PrefixCommandsListener(
                        prefix, botName, allowedChannels, commandManager, proxy, logger
                );
            }
            if (slashCommandsEnabled) {
                slashListener = new SlashCommandsListener(
                        botName, allowedChannels, commandManager, proxy, logger
                );
            } else {
                slashListener = null;
            }
        } else {
            loader = null;
            slashListener = null;
            if (!commandsEnabled) {
                logger.info("Commands disabled (commands.enabled: false).");
            } else {
                logger.info("Commands disabled (commands.prefix: false, commands.slash: false).");
            }
        }

        // ── Connection JDA ──────────────────────────────────────────────────────
        try {
            JDABuilder builder = JDABuilder.createDefault(token)
                    .enableIntents(GatewayIntent.GUILD_MESSAGES, GatewayIntent.MESSAGE_CONTENT)
                    .addEventListeners(chatBridgeListener);

            if (prefixListener != null) {
                builder.addEventListeners(prefixListener);
            }
            if (slashListener != null) {
                builder.addEventListeners(slashListener);
            }

            jda = builder.build().awaitReady();

            logger.info("Connected to Discord as: " + jda.getSelfUser().getAsTag());
            if (slashCommandsEnabled && slashListener != null) {
                syncSlashCommands(null);
            }

            if (prefixCommandsEnabled && slashCommandsEnabled) {
                logger.info("✔ DisBot active. Prefix: " + prefix + " | Slash: enabled");
            } else if (prefixCommandsEnabled) {
                logger.info("✔ DisBot active. Prefix: " + prefix + " | Slash: disabled");
            } else if (slashCommandsEnabled) {
                logger.info("✔ DisBot active. Prefix: disabled | Slash: enabled");
            } else {
                logger.info("✔ DisBot active (commands disabled).");
            }

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            logger.log(Level.SEVERE, "Discord connection interrupted.", e);
        } catch (Exception e) {
            logger.log(Level.SEVERE, "Error connecting to Discord.", e);
        }
    }

    public void stop() {
        if (jda != null) {
            logger.info("Closing Discord connection...");
            jda.shutdown();
        }
        logger.info("Plugin stopped.");
    }

    // ─── Reload ───────────────────────────────────────────────────────────────

    @FunctionalInterface
    public interface ReloadCallback {
        void reload(Runnable onDone);
    }

    public void reload(Runnable onDone) {
        if (jda == null) {
            logger.warning("Cannot reload: plugin is not fully started.");
            return;
        }
        if (!prefixCommandsEnabled && !slashCommandsEnabled) {
            logger.info("Commands disabled in config.yml. Skipping command reload.");
            onDone.run();
            return;
        }
        if (loader == null) {
            logger.warning("Cannot reload: plugin is not fully started.");
            return;
        }
        loader.loadAll();
        if (slashCommandsEnabled && slashListener != null) {
            syncSlashCommands(onDone);
        } else {
            onDone.run();
        }
    }

    // ─── Helpers ─────────────────────────────────────────────────────

    private void syncSlashCommands(Runnable onDone) {
        List<SlashCommandData> desired = slashListener.buildSlashCommandData();

        jda.retrieveCommands().queue(existingCommands -> {
            Map<String, Command> existingSlash = new HashMap<>();
            for (Command cmd : existingCommands) {
                if (cmd.getType() == Command.Type.SLASH) {
                    existingSlash.put(cmd.getName().toLowerCase(), cmd);
                }
            }

            List<SlashCommandData> toUpsert = new ArrayList<>();
            int unchanged = 0;

            for (SlashCommandData data : desired) {
                Command existing = existingSlash.get(data.getName().toLowerCase());
                if (existing != null
                        && existing.getDescription().equals(data.getDescription())
                        && existing.getOptions().isEmpty()) {
                    unchanged++;
                } else {
                    toUpsert.add(data);
                }
            }

            if (toUpsert.isEmpty()) {
                logger.info("Slash commands up to date (unchanged: " + unchanged + ").");
                if (onDone != null) onDone.run();
                return;
            }

            final int skipped = unchanged;
            AtomicInteger remaining = new AtomicInteger(toUpsert.size());
            AtomicInteger synced = new AtomicInteger();
            AtomicInteger failed = new AtomicInteger();

            for (SlashCommandData data : toUpsert) {
                jda.upsertCommand(data).queue(
                        cmd -> {
                            synced.incrementAndGet();
                            if (remaining.decrementAndGet() == 0) {
                                logger.info("Slash commands synced: " + synced.get()
                                        + ", unchanged: " + skipped
                                        + (failed.get() > 0 ? ", failed: " + failed.get() : "")
                                        + ".");
                                if (onDone != null) onDone.run();
                            }
                        },
                        err -> {
                            failed.incrementAndGet();
                            logger.warning("Failed to upsert slash command '/" + data.getName()
                                    + "': " + err.getMessage());
                            if (remaining.decrementAndGet() == 0) {
                                logger.info("Slash commands synced: " + synced.get()
                                        + ", unchanged: " + skipped
                                        + ", failed: " + failed.get() + ".");
                                if (onDone != null) onDone.run();
                            }
                        }
                );
            }
        }, err -> {
            logger.warning("Could not retrieve existing global Discord commands; skipping sync to avoid overwriting: "
                    + err.getMessage());
            if (onDone != null) onDone.run();
        });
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