package db.xenova.discord;

import db.xenova.core.CustomCommandManager.CustomCommand;
import db.xenova.platform.ProxyAdapter;
import net.dv8tion.jda.api.EmbedBuilder;

import java.awt.*;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class MessageResolver {

    private MessageResolver() {}

    public static EmbedBuilder buildEmbed(CustomCommand cmd, ProxyAdapter proxy) {
        EmbedBuilder embed = new EmbedBuilder()
                .setDescription(resolveVariables(cmd.message(), proxy))
                .setColor(parseColor(cmd.embedColor()));

        if (!cmd.footer().isBlank()) {
            embed.setFooter(resolveVariables(cmd.footer(), proxy));
        }

        if (!cmd.thumbnail().isBlank() && isValidUrl(cmd.thumbnail())) {
            embed.setThumbnail(cmd.thumbnail());
        }

        if (!cmd.image().isBlank() && isValidUrl(cmd.image())) {
            embed.setImage(cmd.image());
        }

        return embed;
    }

    static String onlineMessage(String botName) {
        return "✅ " + botName + " is online.";
    }

    static String cooldownMessage(long remainingMillis) {
        return "⏳ Please wait " + (remainingMillis / 1000 + 1) + "s before using this command again.";
    }

    public static String resolveVariables(String text, ProxyAdapter proxy) {
        List<String> players = proxy.getOnlinePlayerNames();

        String playerList = players.isEmpty() ? "No players online" : String.join(", ", players);
        String date       = LocalDate.now().format(DateTimeFormatter.ofPattern("dd/MM/yyyy"));
        String time       = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"));
        String uptime     = formatUptime(System.currentTimeMillis() - proxy.startTime());

        return text
                .replace("{playerlist}", playerList)
                .replace("{players}", String.valueOf(players.size()))
                .replace("{status}", "🟢 Online")
                .replace("{date}", date)
                .replace("{time}", time)
                .replace("{uptime}", uptime);
    }

    private static final Pattern URL = Pattern.compile("https?://[^\\s<>\\[\\]*`|]+");
    private static final Pattern INLINE_MARKDOWN = Pattern.compile("[\\\\*_~`|\\[\\]]");
    private static final Pattern LINE_START_MARKDOWN = Pattern.compile("^([ \\t]*)(#{1,3} |-# |[-+] |>)", Pattern.MULTILINE);

    // Escapes text written by players. URLs are left as they are so links keep working.
    public static String escapeMarkdown(String text) {
        StringBuilder result = new StringBuilder();
        Matcher url = URL.matcher(text);
        int last = 0;
        while (url.find()) {
            result.append(INLINE_MARKDOWN.matcher(text.substring(last, url.start())).replaceAll("\\\\$0"));
            result.append(url.group());
            last = url.end();
        }
        result.append(INLINE_MARKDOWN.matcher(text.substring(last)).replaceAll("\\\\$0"));
        return LINE_START_MARKDOWN.matcher(result).replaceAll("$1\\\\$2");
    }

    private static String formatUptime(long millis) {
        long seconds = millis / 1000;
        long days    = seconds / 86400;
        long hours   = (seconds % 86400) / 3600;
        long minutes = (seconds % 3600) / 60;
        long secs    = seconds % 60;

        if (days > 0)    return days + "d " + hours + "h " + minutes + "m";
        if (hours > 0)   return hours + "h " + minutes + "m " + secs + "s";
        if (minutes > 0) return minutes + "m " + secs + "s";
        return secs + "s";
    }

    private static boolean isValidUrl(String url) {
        return url.startsWith("http://") || url.startsWith("https://");
    }

    public static Color parseColor(String hex) {
        try {
            return Color.decode(hex);
        } catch (NumberFormatException e) {
            return Color.decode("#57F287");
        }
    }
}