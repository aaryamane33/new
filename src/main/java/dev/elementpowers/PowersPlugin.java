package dev.elementpowers;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.TabExecutor;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;

import java.io.File;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

public class PowersPlugin extends JavaPlugin implements TabExecutor {

    public record Steal(Power power, int level, UUID victim, long expires) {}

    private final Map<UUID, Power> powers = new HashMap<>();
    private final Map<UUID, Integer> kills = new HashMap<>();
    private final Map<UUID, Map<String, Long>> cooldowns = new HashMap<>();
    private final Map<UUID, Steal> steals = new HashMap<>();     // thief -> steal
    private final Map<UUID, UUID> stolenFrom = new HashMap<>();  // victim -> thief
    private final Random random = new Random();

    private File dataFile;
    private int[] thresholds = {0, 40, 90, 130, 200};
    private int mobKillValue = 1;
    private int playerKillValue = 5;
    private boolean dirty = false;
    private int tickCount = 0;
    private Abilities abilities;

    // ------------------------------------------------------------------ lifecycle

    @Override
    public void onEnable() {
        saveDefaultConfig();
        loadSettings();
        loadData();

        abilities = new Abilities(this);
        getServer().getPluginManager().registerEvents(new PowerListener(this, abilities), this);

        PluginCommand cmd = getCommand("power");
        if (cmd != null) {
            cmd.setExecutor(this);
            cmd.setTabCompleter(this);
        }

        getServer().getScheduler().runTaskTimer(this, this::tick, 20L, 10L);
        getServer().getScheduler().runTaskTimer(this, this::saveIfDirty, 20L * 60, 20L * 60);
        abilities.startTrailTask();
    }

    @Override
    public void onDisable() {
        if (abilities != null) abilities.shutdown();
        saveData();
    }

    private void loadSettings() {
        List<Integer> lv = getConfig().getIntegerList("levels");
        if (lv.size() >= 2) {
            thresholds = lv.stream().mapToInt(Integer::intValue).toArray();
        }
        mobKillValue = getConfig().getInt("kills.mob", 1);
        playerKillValue = getConfig().getInt("kills.player", 5);
    }

    // ------------------------------------------------------------------ data

    private void loadData() {
        getDataFolder().mkdirs();
        dataFile = new File(getDataFolder(), "data.yml");
        YamlConfiguration y = YamlConfiguration.loadConfiguration(dataFile);
        ConfigurationSection sec = y.getConfigurationSection("players");
        if (sec == null) return;
        for (String key : sec.getKeys(false)) {
            try {
                UUID id = UUID.fromString(key);
                String saved = sec.getString(key + ".power", "");
                Power p = Power.fromString(saved);
                if (p == null && !saved.isEmpty()) {
                    // Power no longer exists (for example the removed Illusion): give a new one.
                    p = rollRandom();
                    dirty = true;
                }
                if (p != null) powers.put(id, p);
                kills.put(id, sec.getInt(key + ".kills", 0));
            } catch (IllegalArgumentException ignored) {
                // skip bad key
            }
        }
    }

    public void saveData() {
        YamlConfiguration y = new YamlConfiguration();
        for (Map.Entry<UUID, Power> en : powers.entrySet()) {
            String base = "players." + en.getKey();
            y.set(base + ".power", en.getValue().name());
            y.set(base + ".kills", kills.getOrDefault(en.getKey(), 0));
        }
        try {
            y.save(dataFile);
            dirty = false;
        } catch (IOException ex) {
            getLogger().severe("Could not save data.yml: " + ex.getMessage());
        }
    }

    private void saveIfDirty() {
        if (dirty) saveData();
    }

    // ------------------------------------------------------------------ powers & levels

    public Power getPower(UUID id) { return powers.get(id); }

    public void setPower(UUID id, Power p) {
        powers.put(id, p);
        kills.putIfAbsent(id, 0);
        saveData();
    }

    public Power rollRandom() {
        List<Power> pool = Power.rollable();
        return pool.get(random.nextInt(pool.size()));
    }

    public int getKills(UUID id) { return kills.getOrDefault(id, 0); }

    public void setKills(UUID id, int amount) {
        kills.put(id, Math.max(0, amount));
        dirty = true;
    }

    public int mobKillValue() { return mobKillValue; }
    public int playerKillValue() { return playerKillValue; }

    public int levelForKills(int k) {
        int lvl = 1;
        for (int i = 1; i < thresholds.length; i++) {
            if (k >= thresholds[i]) lvl = i + 1;
        }
        return lvl;
    }

    public int maxLevel(Power p) {
        return p == Power.CREATOR ? Math.min(4, thresholds.length) : thresholds.length;
    }

    public int getBaseLevel(UUID id) {
        int lvl = levelForKills(getKills(id));
        Power p = powers.get(id);
        if (p != null) lvl = Math.min(lvl, maxLevel(p));
        return lvl;
    }

    public void addKills(Player p, int amount) {
        UUID id = p.getUniqueId();
        Power pw = powers.get(id);
        if (pw == null) return;
        int before = getBaseLevel(id);
        kills.merge(id, amount, Integer::sum);
        dirty = true;
        int after = getBaseLevel(id);
        if (after > before) {
            p.showTitle(Title.title(
                    Component.text("LEVEL UP!", NamedTextColor.GOLD),
                    Component.text(pw.display() + " is now level " + after, pw.color())));
            p.playSound(p.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1f, 1f);
            p.getWorld().spawnParticle(Particle.TOTEM_OF_UNDYING, p.getLocation().add(0, 1, 0), 40, 0.5, 0.8, 0.5, 0.2);
        }
    }

    /** The power the player can actually use right now (stolen power, or null if theirs was stolen). */
    public Power effectivePower(Player p) {
        UUID id = p.getUniqueId();
        Steal s = steals.get(id);
        if (s != null) return s.power();
        if (stolenFrom.containsKey(id)) return null;
        return powers.get(id);
    }

    public int effectiveLevel(Player p) {
        Steal s = steals.get(p.getUniqueId());
        if (s != null) return s.level();
        return getBaseLevel(p.getUniqueId());
    }

    // ------------------------------------------------------------------ power steal

    public boolean hasSteal(Player p) { return steals.containsKey(p.getUniqueId()); }

    public boolean isStolenFrom(Player p) { return stolenFrom.containsKey(p.getUniqueId()); }

    public void startSteal(Player thief, Player victim, Power power, int level) {
        steals.put(thief.getUniqueId(), new Steal(power, level, victim.getUniqueId(),
                System.currentTimeMillis() + 60_000L));
        stolenFrom.put(victim.getUniqueId(), thief.getUniqueId());
    }

    public void endSteal(UUID thief, boolean notify) {
        Steal s = steals.remove(thief);
        if (s == null) return;
        stolenFrom.remove(s.victim());
        if (!notify) return;
        Player tp = Bukkit.getPlayer(thief);
        Player vp = Bukkit.getPlayer(s.victim());
        if (tp != null) tp.sendMessage(Component.text("The stolen power fades away.", NamedTextColor.YELLOW));
        if (vp != null) vp.sendMessage(Component.text("Your power has returned!", NamedTextColor.GREEN));
    }

    public void endAllStealsOf(Player p) {
        UUID id = p.getUniqueId();
        if (steals.containsKey(id)) endSteal(id, true);
        UUID thief = stolenFrom.get(id);
        if (thief != null) endSteal(thief, true);
    }

    // ------------------------------------------------------------------ cooldowns

    public long cooldownLeft(Player p, String key) {
        Map<String, Long> m = cooldowns.get(p.getUniqueId());
        if (m == null) return 0;
        Long until = m.get(key);
        if (until == null) return 0;
        long left = until - System.currentTimeMillis();
        return left <= 0 ? 0 : (left + 999) / 1000;
    }

    /** Returns true (and tells the player) if the ability is still recharging. */
    public boolean onCooldown(Player p, String key) {
        long secs = cooldownLeft(p, key);
        if (secs > 0) {
            p.sendActionBar(Component.text(key + " is recharging: " + secs + "s", NamedTextColor.RED));
            return true;
        }
        return false;
    }

    public void startCooldown(Player p, String key, int seconds) {
        cooldowns.computeIfAbsent(p.getUniqueId(), k -> new HashMap<>())
                .put(key, System.currentTimeMillis() + seconds * 1000L);
    }

    // ------------------------------------------------------------------ periodic tick

    private void tick() {
        tickCount++;
        long now = System.currentTimeMillis();

        for (UUID thief : new ArrayList<>(steals.keySet())) {
            Steal s = steals.get(thief);
            if (s == null) continue;
            if (now >= s.expires() || Bukkit.getPlayer(thief) == null || Bukkit.getPlayer(s.victim()) == null) {
                endSteal(thief, true);
            }
        }

        for (Player p : Bukkit.getOnlinePlayers()) {
            Power pw = effectivePower(p);
            if (pw != null) abilities.applyPassives(p, pw, effectiveLevel(p));
            if (tickCount % 2 == 0) actionBar(p);
        }
    }

    private void actionBar(Player p) {
        UUID id = p.getUniqueId();
        Power own = powers.get(id);
        if (own == null) return;
        int lvl = getBaseLevel(id);
        int k = getKills(id);
        String progress = lvl >= maxLevel(own) ? "MAX" : k + "/" + thresholds[lvl];

        String active = abilities.activeLabel(p);
        Component dot = active != null
                ? Component.text("\u25CF ", NamedTextColor.GREEN)
                : Component.text("\u25CF ", NamedTextColor.DARK_GRAY);

        Component c = dot
                .append(Component.text(own.display().toUpperCase(Locale.ROOT), own.color(), TextDecoration.BOLD))
                .append(Component.text("  Lv " + lvl, NamedTextColor.WHITE, TextDecoration.BOLD))
                .append(Component.text("  \u2022  ", NamedTextColor.DARK_GRAY))
                .append(Component.text(progress + " kills", NamedTextColor.GRAY));
        if (active != null) {
            c = c.append(Component.text("  \u2022  ", NamedTextColor.DARK_GRAY))
                    .append(Component.text(active, NamedTextColor.GREEN, TextDecoration.BOLD));
        }
        Steal s = steals.get(id);
        if (s != null) {
            long secs = Math.max(0, (s.expires() - System.currentTimeMillis()) / 1000);
            c = c.append(Component.text("  \u2022  Borrowed: " + s.power().display() + " (" + secs + "s)", NamedTextColor.YELLOW));
        } else if (stolenFrom.containsKey(id)) {
            c = c.append(Component.text("  \u2022  POWER STOLEN", NamedTextColor.RED, TextDecoration.BOLD));
        }
        p.sendActionBar(c);
    }

    // ------------------------------------------------------------------ first-join spin

    public void startSpin(Player player, Power result) {
        List<Power> pool = Power.rollable();
        new BukkitRunnable() {
            int tick = 0;
            int nextAt = 0;
            int step = 0;
            final int total = 28;

            @Override
            public void run() {
                if (!player.isOnline()) {
                    cancel();
                    return;
                }
                if (tick++ < nextAt) return;

                boolean last = step >= total;
                Power shown = last ? result : pool.get(random.nextInt(pool.size()));
                player.showTitle(Title.title(
                        Component.text(shown.display(), shown.color()),
                        Component.text(last ? "This is your power!" : "Rolling...", NamedTextColor.GRAY),
                        Title.Times.times(Duration.ZERO, Duration.ofMillis(1200), Duration.ofMillis(400))));
                player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 1f, 0.8f + step * 0.03f);

                if (last) {
                    player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1f, 1f);
                    player.getWorld().spawnParticle(Particle.TOTEM_OF_UNDYING,
                            player.getLocation().add(0, 1, 0), 60, 0.6, 1, 0.6, 0.3);
                    player.sendMessage(Component.text("You rolled ", NamedTextColor.GRAY)
                            .append(Component.text(result.display(), result.color()))
                            .append(Component.text("!", NamedTextColor.GRAY)));
                    player.sendMessage(Component.text(result.description(), NamedTextColor.GRAY));
                    cancel();
                    return;
                }
                step++;
                nextAt = tick + 2 + step / 5;
            }
        }.runTaskTimer(this, 0L, 1L);
    }

    // ------------------------------------------------------------------ commands

    private void sendInfo(CommandSender to, Player t) {
        UUID id = t.getUniqueId();
        Power own = powers.get(id);
        if (own == null) {
            to.sendMessage(Component.text(t.getName() + " has no power yet.", NamedTextColor.GRAY));
            return;
        }
        int lvl = getBaseLevel(id);
        to.sendMessage(Component.text(t.getName() + ": ", NamedTextColor.GRAY)
                .append(Component.text(own.display() + " level " + lvl, own.color()))
                .append(Component.text("  (" + getKills(id) + " kills)", NamedTextColor.GRAY)));
        to.sendMessage(Component.text(own.description(), NamedTextColor.DARK_GRAY));
        StringBuilder sb = new StringBuilder("Kills for each level: ");
        for (int i = 0; i < thresholds.length; i++) {
            if (own == Power.CREATOR && i >= 4) break;
            sb.append("L").append(i + 1).append("=").append(thresholds[i]).append(i < thresholds.length - 1 ? "  " : "");
        }
        to.sendMessage(Component.text(sb.toString(), NamedTextColor.DARK_GRAY));
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] a) {
        boolean admin = sender.hasPermission("elementpowers.admin");
        String sub = a.length == 0 ? "info" : a[0].toLowerCase(Locale.ROOT);

        if (sub.equals("info")) {
            Player t = null;
            if (a.length >= 2 && admin) t = Bukkit.getPlayerExact(a[1]);
            else if (sender instanceof Player sp) t = sp;
            if (t == null) {
                sender.sendMessage(Component.text("Player not found.", NamedTextColor.RED));
                return true;
            }
            sendInfo(sender, t);
            return true;
        }

        if (!sub.equals("set") && !sub.equals("reroll") && !sub.equals("kills")) {
            sender.sendMessage(Component.text("Usage: /power <info|set|reroll|kills>", NamedTextColor.RED));
            return true;
        }
        if (!admin) {
            sender.sendMessage(Component.text("You don't have permission.", NamedTextColor.RED));
            return true;
        }
        if (a.length < 2) {
            sender.sendMessage(Component.text("Usage: /power " + sub + " <player> "
                    + (sub.equals("set") ? "<power>" : sub.equals("kills") ? "<amount>" : ""), NamedTextColor.RED));
            return true;
        }
        Player target = Bukkit.getPlayerExact(a[1]);
        if (target == null) {
            sender.sendMessage(Component.text("Player not found.", NamedTextColor.RED));
            return true;
        }

        if (sub.equals("set")) {
            Power pw = a.length >= 3 ? Power.fromString(a[2]) : null;
            if (pw == null) {
                sender.sendMessage(Component.text("Unknown power. Options: " + powerNames(), NamedTextColor.RED));
                return true;
            }
            setPower(target.getUniqueId(), pw);
            sender.sendMessage(Component.text("Set " + target.getName() + " to " + pw.display() + ".", NamedTextColor.GREEN));
            target.sendMessage(Component.text("Your power is now ", NamedTextColor.GRAY)
                    .append(Component.text(pw.display(), pw.color())));
        } else if (sub.equals("reroll")) {
            Power pw = rollRandom();
            setPower(target.getUniqueId(), pw);
            startSpin(target, pw);
            sender.sendMessage(Component.text("Rerolled " + target.getName() + ".", NamedTextColor.GREEN));
        } else {
            int amount;
            try {
                amount = a.length >= 3 ? Integer.parseInt(a[2]) : -1;
            } catch (NumberFormatException ex) {
                amount = -1;
            }
            if (amount < 0) {
                sender.sendMessage(Component.text("Give a number of kills (0 or more).", NamedTextColor.RED));
                return true;
            }
            setKills(target.getUniqueId(), amount);
            sender.sendMessage(Component.text(target.getName() + " now has " + amount + " kills (level "
                    + getBaseLevel(target.getUniqueId()) + ").", NamedTextColor.GREEN));
        }
        return true;
    }

    private String powerNames() {
        StringBuilder sb = new StringBuilder();
        for (Power p : Power.values()) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(p.name().toLowerCase(Locale.ROOT));
        }
        return sb.toString();
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String alias, String[] a) {
        List<String> out = new ArrayList<>();
        if (a.length == 1) {
            for (String s : new String[]{"info", "set", "reroll", "kills"}) {
                if (s.startsWith(a[0].toLowerCase(Locale.ROOT))) out.add(s);
            }
        } else if (a.length == 2) {
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (p.getName().toLowerCase(Locale.ROOT).startsWith(a[1].toLowerCase(Locale.ROOT))) out.add(p.getName());
            }
        } else if (a.length == 3 && a[0].equalsIgnoreCase("set")) {
            for (Power p : Power.values()) {
                String n = p.name().toLowerCase(Locale.ROOT);
                if (n.startsWith(a[2].toLowerCase(Locale.ROOT))) out.add(n);
            }
        }
        return out;
    }
}
