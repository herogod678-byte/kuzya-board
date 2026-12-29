package ru.kuzya.board;

import com.destroystokyo.paper.event.server.PaperServerListPingEvent;
import io.papermc.paper.chat.ChatRenderer;
import io.papermc.paper.event.player.AsyncChatEvent;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scoreboard.Criteria;
import org.bukkit.scoreboard.DisplaySlot;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Team;
import org.bukkit.util.CachedServerIcon;

/** Скорборд, список игроков (Tab), формат чата, MOTD и иконка сервера. */
public final class KuzyaBoard extends JavaPlugin implements Listener, CommandExecutor {
    private static final int LINES = 11;
    private static final MiniMessage MM = MiniMessage.miniMessage();

    private static final class Board {
        Scoreboard sb;
        Objective obj;
        final Team[] lines = new Team[LINES];
    }

    private final Map<UUID, Board> boards = new HashMap<>();
    private final Set<UUID> off = new HashSet<>();
    private File offFile;
    private Eco eco;
    private boolean ecoTried;
    private CachedServerIcon icon;
    private int frame = 0;
    private final Random rnd = new Random();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        offFile = new File(getDataFolder(), "boards-off.yml");
        loadOff();
        loadIcon();
        Bukkit.getPluginManager().registerEvents(this, this);
        PluginCommand c = getCommand("scoreboard");
        if (c != null) c.setExecutor(this);
        Bukkit.getScheduler().runTaskTimer(this, this::animateTitle, 20L, 3L);
        Bukkit.getScheduler().runTaskTimer(this, this::refreshAll, 20L, 20L);
        for (Player p : Bukkit.getOnlinePlayers()) attach(p);
        getLogger().info("KuzyaBoard включён.");
    }

    @Override
    public void onDisable() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            p.setScoreboard(Bukkit.getScoreboardManager().getMainScoreboard());
        }
        boards.clear();
    }

    // ---------- Экономика и клан (через рефлексию) ----------

    private Eco eco() {
        if (eco == null && !ecoTried) {
            Plugin shop = Bukkit.getPluginManager().getPlugin("KuzyaShop");
            if (shop != null && shop.isEnabled()) {
                ecoTried = true;
                try {
                    eco = new Eco(shop);
                } catch (ReflectiveOperationException | RuntimeException ex) {
                    getLogger().warning("Не удалось подключить экономику KuzyaShop: " + ex.getMessage());
                }
            }
        }
        return eco;
    }

    private String clanTag(Player p) {
        try {
            Plugin r = Bukkit.getPluginManager().getPlugin("KuzyaRegions");
            if (r == null || !r.isEnabled()) return "";
            Method m = r.getClass().getMethod("clanTag", UUID.class);
            Object o = m.invoke(r, p.getUniqueId());
            return o == null ? "" : o.toString();
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return "";
        }
    }

    // ---------- Группы ----------

    private String groupName(String g) {
        return getConfig().getString("groups." + g + ".name", g);
    }

    private String groupColor(String g) {
        return getConfig().getString("groups." + g + ".color", "&7");
    }

    private String chatPrefix(String g) {
        return getConfig().getString("groups." + g + ".prefix", "");
    }

    // ---------- Скорборд ----------

    private void attach(Player p) {
        if (off.contains(p.getUniqueId())) return;
        Board b = new Board();
        b.sb = Bukkit.getScoreboardManager().getNewScoreboard();
        b.obj = b.sb.registerNewObjective("kboard", Criteria.DUMMY, T.m("&d&lPOHMELIECRAFT"));
        b.obj.setDisplaySlot(DisplaySlot.SIDEBAR);
        hideNumbers(b.obj);
        for (int i = 0; i < LINES; i++) {
            String entry = "\u00a7" + Integer.toHexString(i) + "\u00a7r";
            Team t = b.sb.registerNewTeam("l" + i);
            t.addEntry(entry);
            b.obj.getScore(entry).setScore(LINES - i);
            b.lines[i] = t;
        }
        boards.put(p.getUniqueId(), b);
        p.setScoreboard(b.sb);
        update(p, b);
    }

    /** Прячем красные цифры справа (если API это умеет — иначе просто остаются). */
    private void hideNumbers(Objective o) {
        try {
            Class<?> nf = Class.forName("io.papermc.paper.scoreboard.numbers.NumberFormat");
            Object blank = nf.getMethod("blank").invoke(null);
            o.getClass().getMethod("numberFormat", nf).invoke(o, blank);
        } catch (ReflectiveOperationException | RuntimeException ex) {
            // не критично
        }
    }

    private void detach(Player p) {
        boards.remove(p.getUniqueId());
        p.setScoreboard(Bukkit.getScoreboardManager().getMainScoreboard());
    }

    private String coins(Player p) {
        Eco e = eco();
        if (e == null) return "—";
        return String.format(Locale.US, "%,d", e.coins(p.getUniqueId())).replace(',', ' ');
    }

    private String dollars(Player p) {
        Eco e = eco();
        if (e == null) return "—";
        return String.format(Locale.US, "%.2f", e.donate(p.getUniqueId()) / 100.0);
    }

    private int visibleOnline(Player viewer) {
        int n = 0;
        for (Player o : Bukkit.getOnlinePlayers()) {
            if (viewer == null || viewer.canSee(o) || viewer.equals(o)) n++;
        }
        return n;
    }

    private void update(Player p, Board b) {
        String g = Grp.of(p);
        String clan = clanTag(p);
        String[] txt = new String[LINES];
        txt[0] = "&8&m                     ";
        txt[1] = "&7Игрок: &f" + p.getName();
        txt[2] = "&7Группа: " + groupColor(g) + groupName(g);
        txt[3] = "&7Клан: " + (clan.isEmpty() ? "&8нет" : clan);
        txt[4] = " ";
        txt[5] = "&6⛁ Коины: &f" + coins(p);
        txt[6] = "&a$ Донат: &f" + dollars(p);
        txt[7] = "  ";
        txt[8] = "&7Онлайн: &f" + visibleOnline(p) + "&7  Пинг: &f" + p.getPing();
        txt[9] = "&d" + getConfig().getString("site", "pohmeliecraft.mom");
        txt[10] = "&8&m                     ";
        for (int i = 0; i < LINES; i++) b.lines[i].prefix(T.m(txt[i]));
    }

    private void refreshAll() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            Board b = boards.get(p.getUniqueId());
            if (b != null) update(p, b);
            tab(p);
        }
    }

    private void animateTitle() {
        frame = (frame + 1) % 40;
        double phase = -1.0 + 2.0 * (frame / 40.0);
        String text = getConfig().getString("title", "POHMELIECRAFT.MOM");
        String raw = "<bold><gradient:#ff3d71:#ffb300:#00e5ff:#b388ff:" + String.format(Locale.US, "%.2f", phase) + ">" + text + "</gradient></bold>";
        Component c = MM.deserialize(raw);
        for (Board b : boards.values()) b.obj.displayName(c);
    }

    // ---------- Tab ----------

    private void tab(Player p) {
        String g = Grp.of(p);
        String clan = clanTag(p);
        String name = chatPrefix(g) + (clan.isEmpty() ? "" : "&7[" + clan + "&7] ") + groupColor(g) + p.getName();
        p.playerListName(T.m(name));
        String site = getConfig().getString("site", "pohmeliecraft.mom");
        String donate = getConfig().getString("donate-site", "pohmeliecraft.fun");
        Component header = MM.deserialize("\n<bold><gradient:#ff3d71:#ffb300:#00e5ff>POHMELIECRAFT</gradient></bold><gray>.</gray><bold><gradient:#00e5ff:#b388ff>MOM</gradient></bold>\n<dark_gray>" + "━━━━━━━━━━━━━━━━━━━━" + "</dark_gray>\n");
        Component footer = T.m("\n&7Онлайн: &f" + visibleOnline(p) + "&7  |  Твой пинг: &f" + p.getPing() + " мс\n"
                + "&7IP: &d" + site + "\n&7Донат: &a" + donate + "\n");
        p.sendPlayerListHeaderAndFooter(header, footer);
    }

    // ---------- События ----------

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        final Player p = e.getPlayer();
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (!p.isOnline()) return;
            attach(p);
            tab(p);
        }, 10L);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        boards.remove(e.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onChat(AsyncChatEvent e) {
        final Player p = e.getPlayer();
        final String g = Grp.of(p);
        final String clan = clanTag(p);
        e.renderer(ChatRenderer.viewerUnaware((source, sourceDisplayName, message) -> {
            String plain = PlainTextComponentSerializer.plainText().serialize(message);
            Component msg = p.hasPermission("kboard.chat.color") ? T.m(plain) : Component.text(plain);
            Component head = T.m(chatPrefix(g) + (clan.isEmpty() ? "" : "&7[" + clan + "&7] ")
                    + groupColor(g) + p.getName() + "&8 » &f");
            return head.append(msg);
        }));
    }

    @EventHandler
    public void onPing(PaperServerListPingEvent e) {
        List<String> jokes = getConfig().getStringList("motd.jokes");
        String joke = jokes.isEmpty() ? "pohmeliecraft.mom бля к сожалению мы открылись" : jokes.get(rnd.nextInt(jokes.size()));
        String l1 = getConfig().getString("motd.line1",
                "<bold><gradient:#ff3d71:#ffb300:#00e5ff:#b388ff>POHMELIECRAFT.MOM</gradient></bold>");
        e.motd(MM.deserialize(l1).append(Component.newline()).append(MM.deserialize(joke)));
        if (icon != null) e.setServerIcon(icon);
    }

    // ---------- Иконка ----------

    private void loadIcon() {
        File f = new File(getDataFolder(), "server-icon.png");
        if (!f.exists()) saveResource("server-icon.png", false);
        try {
            icon = Bukkit.loadServerIcon(f);
        } catch (Exception ex) {
            getLogger().warning("Иконка не загружена (нужен PNG 64×64): " + ex.getMessage());
        }
    }

    // ---------- /scoreboard ----------

    @Override
    public boolean onCommand(CommandSender s, Command cmd, String label, String[] a) {
        if (!(s instanceof Player p)) {
            s.sendMessage("Только для игроков.");
            return true;
        }
        if (off.remove(p.getUniqueId())) {
            saveOff();
            attach(p);
            p.sendMessage(T.m("&aСкорборд включён."));
        } else {
            off.add(p.getUniqueId());
            saveOff();
            detach(p);
            p.sendMessage(T.m("&eСкорборд выключен. Включить обратно: &f/scoreboard"));
        }
        return true;
    }

    private void loadOff() {
        if (!offFile.exists()) return;
        for (String s : YamlConfiguration.loadConfiguration(offFile).getStringList("off")) {
            try {
                off.add(UUID.fromString(s));
            } catch (IllegalArgumentException ignored) {
                // пропускаем
            }
        }
    }

    private void saveOff() {
        List<String> l = new ArrayList<>();
        for (UUID u : off) l.add(u.toString());
        YamlConfiguration y = new YamlConfiguration();
        y.set("off", l);
        try {
            getDataFolder().mkdirs();
            y.save(offFile);
        } catch (IOException ex) {
            getLogger().severe("Не удалось сохранить boards-off.yml: " + ex.getMessage());
        }
    }
}
