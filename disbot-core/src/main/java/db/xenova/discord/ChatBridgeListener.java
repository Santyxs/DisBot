package db.xenova.discord;

import db.xenova.platform.ProxyAdapter;
import net.dv8tion.jda.api.events.message.MessageReceivedEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import java.util.List;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class ChatBridgeListener extends ListenerAdapter {

    private final List<String> bridgeChannels;
    private final ProxyAdapter proxy;
    private final Logger logger;
    private final String discordToMinecraftFormat;
    private final String commandPrefix;

    public ChatBridgeListener(List<String> bridgeChannels,
                              ProxyAdapter proxy,
                              Logger logger,
                              String discordToMinecraftFormat,
                              String commandPrefix) {
        this.bridgeChannels           = bridgeChannels;
        this.proxy                    = proxy;
        this.logger                   = logger;
        this.discordToMinecraftFormat = discordToMinecraftFormat;
        this.commandPrefix            = commandPrefix == null ? "" : commandPrefix.toLowerCase();
    }

    public void onMessageReceived(MessageReceivedEvent event) {
        if (event.getAuthor().isBot()) return;

        if (bridgeChannels.isEmpty() || !bridgeChannels.contains(event.getChannel().getId())) return;

        String raw = event.getMessage().getContentRaw().trim();

        if ((!commandPrefix.isEmpty() && raw.toLowerCase().startsWith(commandPrefix)) || raw.startsWith("/")) return;

        if (raw.isBlank()) return;

        // Shows @name, #channel and :emoji: instead of raw IDs such as <@123>.
        String content  = event.getMessage().getContentDisplay().trim();
        String username = event.getAuthor().getName();

        String role = "";
        if (event.isFromGuild() && event.getMember() != null) {
            role = event.getMember().getRoles().stream()
                    .findFirst()
                    .map(r -> "[" + r.getName() + "]")
                    .orElse("");
        }

        String formatted = format(discordToMinecraftFormat, username, content, role);

        proxy.broadcastMessage(formatted);
        logger.fine("[Discord → MC] " + username + " (" + role + "): " + content);
    }

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{(username|message|role)}");

    // Color codes are translated only in the template, before user text is inserted.
    private static String format(String template, String username, String message, String role) {
        return PLACEHOLDER.matcher(translateColorCodes(template)).replaceAll(match -> {
            String value = switch (match.group(1)) {
                case "username" -> username;
                case "message"  -> message;
                default         -> role;
            };
            // Without the section sign, users cannot inject colors or formatting.
            return Matcher.quoteReplacement(value.replace("§", ""));
        });
    }

    private static String translateColorCodes(String text) {
        StringBuilder sb = new StringBuilder(text.length());
        char[] chars = text.toCharArray();
        for (int i = 0; i < chars.length; i++) {
            if (chars[i] == '&' && i + 1 < chars.length
                    && "0123456789AaBbCcDdEeFfKkLlMmNnOoRr".indexOf(chars[i + 1]) != -1) {
                sb.append('§');
                sb.append(chars[i + 1]);
                i++;
            } else {
                sb.append(chars[i]);
            }
        }
        return sb.toString();
    }
}
