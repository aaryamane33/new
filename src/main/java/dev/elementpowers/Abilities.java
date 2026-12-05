package dev.elementpowers;

import com.destroystokyo.paper.profile.PlayerProfile;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.IronGolem;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.entity.Skeleton;
import org.bukkit.entity.Wolf;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

public class Abilities {

    private static final int MAX_SUMMONS = 15;
    private static final EquipmentSlot[] GEAR = {
            EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS,
            EquipmentSlot.FEET, EquipmentSlot.HAND, EquipmentSlot.OFF_HAND
    };

    private record Trail(Location loc, long expires) {}
    private record LastHit(UUID victim, long time) {}
    private record Snap(Block block, BlockData data) {}
    private record Shield(List<Snap> snaps, BukkitTask task) {}
    private record Disguise(PlayerProfile original, Component display, Component listName, String name, BukkitTask task) {}
    private record Active(String name, long until) {}

    private static final class Bubble {
        int hits;
        final long until;
        Bubble(int hits, long until) {
            this.hits = hits;
            this.until = until;
        }
    }

    private static final class Retal {
        double stored = 0;
        final long until;
        Retal(long until) {
            this.until = until;
        }
    }

    private final PowersPlugin plugin;
    private final Random random = new Random();

    private final Map<UUID, UUID> summonOwner = new HashMap<>();              // summoned entity -> owner
    private final Map<UUID, Shield> shields = new HashMap<>();
    private final Set<Block> shieldBlocks = new HashSet<>();
    private final Map<UUID, Disguise> disguises = new HashMap<>();
    private final Map<UUID, Long> bloodlustUntil = new HashMap<>();           // blood sacrifice boost
    private final Map<UUID, Long> thunderNext = new HashMap<>();
    private final Map<UUID, Long> noFallUntil = new HashMap<>();
    private final Map<UUID, LastHit> lastHit = new HashMap<>();
    private final Map<UUID, List<Trail>> trails = new HashMap<>();
    private final Map<UUID, Active> active = new HashMap<>();
    private final Map<UUID, Bubble> bubbles = new HashMap<>();
    private final Map<UUID, Retal> retaliations = new HashMap<>();
    private final Map<UUID, BukkitTask> vanishTasks = new HashMap<>();

    public Abilities(PowersPlugin plugin) {
        this.plugin = plugin;
    }

    // ================================================================== entry points

    /** F key (swap hands): second ability. Creator: Shift+F is Power Steal. */
    public void onSwap(Player p) {
        UUID id = p.getUniqueId();
        if (plugin.getPower(id) == Power.CREATOR && p.isSneaking()) {
            if (plugin.hasSteal(p)) {
                plugin.endSteal(id, true);
            } else {
                powerSteal(p);
            }
            return;
        }
        Power pw = plugin.effectivePower(p);
        if (pw == null) {
            msg(p, "Your power has been stolen!", NamedTextColor.RED);
            return;
        }
        int lvl = plugin.effectiveLevel(p);
        switch (pw) {
            case AIR -> airDash(p, lvl);
            case WATER -> bubbleShield(p, lvl);
            case FIRE -> fireDash(p, lvl);
            case SUMMONER -> summonCircle(p, lvl);
            case BLOOD -> bloodSacrifice(p, lvl);
            case SHAPESHIFTER -> vanish(p, lvl);
            case PROTECTOR -> retaliation(p, lvl);
            case CREATOR -> lightSpeed(p, lvl);
        }
    }

    /** Shift + right click: main ability. Returns true if it was used (so the click is cancelled). */
    public boolean onMain(Player p) {
        Power pw = plugin.effectivePower(p);
        if (pw == null) {
            msg(p, "Your power has been stolen!", NamedTextColor.RED);
            return true;
        }
        int lvl = plugin.effectiveLevel(p);
        switch (pw) {
            case AIR -> airBurst(p, lvl);
            case WATER -> icicleRain(p, lvl);
            case FIRE -> fireBurst(p, lvl);
            case SUMMONER -> summon(p, lvl);
            case BLOOD -> {
                return false; // Blood has no Shift+Right Click ability
            }
            case SHAPESHIFTER -> shapeshift(p, lvl);
            case PROTECTOR -> raiseShield(p, lvl);
            case CREATOR -> thunderstorm(p, lvl);
        }
        return true;
    }

    // ================================================================== status for the action bar

    private void markActive(Player p, String name, int ticks) {
        active.put(p.getUniqueId(), new Active(name, System.currentTimeMillis() + ticks * 50L));
    }

    /** Name of an ability that is running right now, or null. */
    public String activeLabel(Player p) {
        UUID id = p.getUniqueId();
        long now = System.currentTimeMillis();
        Active a = active.get(id);
        if (a != null) {
            if (a.until() > now) return a.name();
            active.remove(id);
        }
        if (disguises.containsKey(id)) return "Disguised as " + shownName(p);
        if (shields.containsKey(id)) return "Obsidian Shell";
        Bubble b = bubbles.get(id);
        if (b != null && b.until > now) return "Bubble Shield";
        Retal r = retaliations.get(id);
        if (r != null && r.until > now) return "Retaliation";
        if (vanishTasks.containsKey(id)) return "Vanish";
        if (plugin.effectivePower(p) == Power.BLOOD) {
            int tier = bloodTier(p);
            if (tier >= 3) return "Last Stand";
            if (tier == 2) return "Crimson Frenzy";
            if (tier == 1) return "Bloodrage";
        }
        return null;
    }

    // ================================================================== passives

    /** 0 = healthy, 1 = three hearts or lower, 2 = two hearts or lower, 3 = one heart. */
    private int bloodTier(Player p) {
        double hp = p.getHealth();
        if (hp <= 2.0) return 3;
        if (hp <= 4.0) return 2;
        if (hp <= 6.0) return 1;
        return 0;
    }

    public void applyPassives(Player p, Power pw, int lvl) {
        switch (pw) {
            case AIR -> {
                if (lvl >= 3) {
                    p.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 40, lvl >= 5 ? 1 : 0, false, false));
                }
            }
            case WATER -> {
                p.addPotionEffect(new PotionEffect(PotionEffectType.WATER_BREATHING, 40, 0, false, false));
                if (p.isInWater()) {
                    p.addPotionEffect(new PotionEffect(PotionEffectType.DOLPHINS_GRACE, 40, lvl >= 3 ? 1 : 0, false, false));
                }
            }
            case FIRE -> {
                p.addPotionEffect(new PotionEffect(PotionEffectType.FIRE_RESISTANCE, 40, 0, false, false));
                if (p.isInLava()) {
                    p.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 40, 1, false, false));
                }
            }
            case BLOOD -> {
                boolean sacrifice = bloodlustUntil.getOrDefault(p.getUniqueId(), 0L) > System.currentTimeMillis();
                int tier = bloodTier(p);
                if (tier >= 1 && !sacrifice) {
                    p.addPotionEffect(new PotionEffect(PotionEffectType.STRENGTH, 40, tier >= 2 ? 1 : 0, false, false));
                }
                if (tier >= 2 && !sacrifice) {
                    p.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 40, 0, false, false));
                }
                if (tier >= 3) {
                    p.addPotionEffect(new PotionEffect(PotionEffectType.RESISTANCE, 40, 0, false, false));
                }
                if (tier >= 1 && random.nextInt(3) == 0) {
                    p.getWorld().spawnParticle(Particle.DUST, p.getLocation().add(0, 1, 0), 6, 0.4, 0.6, 0.4,
                            new Particle.DustOptions(Color.fromRGB(150, 0, 0), 1.2f));
                }
            }
            default -> { }
        }
    }

    public void startTrailTask() {
        new BukkitRunnable() {
            @Override
            public void run() {
                long now = System.currentTimeMillis();
                for (Player p : Bukkit.getOnlinePlayers()) {
                    UUID id = p.getUniqueId();
                    boolean fire = plugin.effectivePower(p) == Power.FIRE && plugin.effectiveLevel(p) >= 3;
                    List<Trail> list = trails.get(id);
                    if (fire && p.isSprinting()) {
                        if (list == null) {
                            list = new ArrayList<>();
                            trails.put(id, list);
                        }
                        list.add(new Trail(p.getLocation().clone(), now + 3000));
                    }
                    if (list == null) continue;
                    list.removeIf(t -> t.expires() < now);
                    for (Trail t : list) {
                        World w = t.loc().getWorld();
                        if (w == null) continue;
                        w.spawnParticle(Particle.FLAME, t.loc(), 2, 0.3, 0.1, 0.3, 0.01);
                        for (Entity e : w.getNearbyEntities(t.loc(), 1.2, 1.5, 1.2)) {
                            if (e instanceof LivingEntity le && isValidTarget(p, le)) {
                                le.setFireTicks(Math.max(le.getFireTicks(), 60));
                            }
                        }
                    }
                    if (list.isEmpty() && !fire) trails.remove(id);
                }
            }
        }.runTaskTimer(plugin, 20L, 4L);
    }

    // ================================================================== on-hit effects

    public void onAttack(Player attacker, LivingEntity victim, EntityDamageByEntityEvent e) {
        UUID id = attacker.getUniqueId();
        long now = System.currentTimeMillis();

        if (plugin.getPower(id) == Power.CREATOR && victim instanceof Player) {
            lastHit.put(id, new LastHit(victim.getUniqueId(), now));
        }

        commandSummons(attacker, victim);

        Power pw = plugin.effectivePower(attacker);
        if (pw == null) return;
        int lvl = plugin.effectiveLevel(attacker);

        Location at = victim.getLocation().add(0, victim.getHeight() / 2, 0);
        hitParticles(pw, at);

        switch (pw) {
            case FIRE -> {
                boolean burning = victim.getFireTicks() > 0;
                victim.setFireTicks(Math.max(victim.getFireTicks(), (int) (20 * (2 + (lvl - 1) * 1.5))));
                if (burning) e.setDamage(e.getDamage() + lvl * 0.5);
            }
            case WATER -> {
                final Vector push = victim.getLocation().toVector().subtract(attacker.getLocation().toVector()).setY(0);
                if (push.lengthSquared() > 0.01) {
                    push.normalize().multiply(0.25 + 0.1 * lvl).setY(0.2);
                    Bukkit.getScheduler().runTask(plugin, () -> victim.setVelocity(victim.getVelocity().add(push)));
                }
            }
            case BLOOD -> {
                double max = maxHealth(attacker);
                double missing = 1.0 - attacker.getHealth() / max;
                e.setDamage(e.getDamage() + missing * (1 + lvl) * 1.5);

                int tier = bloodTier(attacker);
                boolean sacrifice = bloodlustUntil.getOrDefault(id, 0L) > now;
                double mult = 1.0;
                if (tier >= 1) mult = 1.5;
                if (tier >= 2) mult = 2.0;
                if (sacrifice) mult = Math.max(mult, 2.0);
                double heal = (0.5 + 0.5 * lvl) * mult;
                attacker.setHealth(Math.min(max, attacker.getHealth() + heal));

                if (tier >= 3) {
                    // Last Stand: your hits make the target bleed
                    victim.addPotionEffect(new PotionEffect(PotionEffectType.WITHER, 60, 0));
                }
            }
            case CREATOR -> {
                if (now >= thunderNext.getOrDefault(id, 0L)) {
                    thunderNext.put(id, now + 2000);
                    victim.getWorld().strikeLightningEffect(victim.getLocation());
                    e.setDamage(e.getDamage() + lvl);
                }
            }
            default -> { }
        }
    }

    private void hitParticles(Power pw, Location at) {
        World w = at.getWorld();
        if (w == null) return;
        switch (pw) {
            case AIR -> w.spawnParticle(Particle.CLOUD, at, 12, 0.3, 0.4, 0.3, 0.05);
            case WATER -> w.spawnParticle(Particle.SPLASH, at, 20, 0.3, 0.4, 0.3, 0.1);
            case FIRE -> w.spawnParticle(Particle.FLAME, at, 15, 0.3, 0.4, 0.3, 0.05);
            case SUMMONER -> w.spawnParticle(Particle.SOUL, at, 10, 0.3, 0.4, 0.3, 0.03);
            case BLOOD -> w.spawnParticle(Particle.DUST, at, 18, 0.3, 0.4, 0.3,
                    new Particle.DustOptions(Color.fromRGB(150, 0, 0), 1.4f));
            case SHAPESHIFTER -> w.spawnParticle(Particle.PORTAL, at, 20, 0.3, 0.4, 0.3, 0.3);
            case PROTECTOR -> w.spawnParticle(Particle.ENCHANTED_HIT, at, 15, 0.3, 0.4, 0.3, 0.2);
            case CREATOR -> w.spawnParticle(Particle.ELECTRIC_SPARK, at, 20, 0.3, 0.4, 0.3, 0.2);
        }
    }

    // ================================================================== AIR

    /** Shift+Right Click: blow enemies away (no fall protection for them), launch yourself 5 to 10 blocks up. */
    private void airBurst(Player p, int lvl) {
        if (plugin.onCooldown(p, "Air Burst")) return;
        plugin.startCooldown(p, "Air Burst", Math.max(4, 12 - lvl));

        double radius = 3 + lvl;
        Location c = p.getLocation();
        for (double r = 1; r <= radius; r += 1.0) {
            ring(c, Particle.CLOUD, r, (int) (r * 10), 0.3);
        }
        p.getWorld().playSound(c, Sound.ENTITY_PLAYER_ATTACK_SWEEP, 1f, 0.6f);

        for (LivingEntity le : targetsAround(p, c, radius)) {
            Vector dir = le.getLocation().toVector().subtract(c.toVector()).setY(0);
            if (dir.lengthSquared() < 0.01) {
                dir = new Vector(Math.random() - 0.5, 0, Math.random() - 0.5);
            }
            dir.normalize().multiply(0.9 + 0.2 * lvl).setY(0.45 + 0.1 * lvl);
            le.setVelocity(dir);
        }

        // Launch yourself: level 1 is about 5 blocks, level 5 about 10 blocks.
        double v = 0.91 + (lvl - 1) * 0.108;
        p.setVelocity(new Vector(0, v, 0));
        noFallUntil.put(p.getUniqueId(), System.currentTimeMillis() + 20_000);
        markActive(p, "Air Burst", 40);
    }

    /** F: dash forward at full speed. */
    private void airDash(Player p, int lvl) {
        if (plugin.onCooldown(p, "Air Dash")) return;
        plugin.startCooldown(p, "Air Dash", 8);

        Vector dir = p.getLocation().getDirection();
        dir.setY(dir.getY() * 0.3 + 0.1);
        dir.normalize().multiply(1.6 + 0.2 * lvl);
        p.setVelocity(dir);
        p.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 60, 2, false, false));
        noFallUntil.put(p.getUniqueId(), System.currentTimeMillis() + 6_000);
        p.getWorld().playSound(p.getLocation(), Sound.ENTITY_PLAYER_ATTACK_SWEEP, 1f, 1.4f);
        markActive(p, "Air Dash", 30);

        new BukkitRunnable() {
            int t = 0;

            @Override
            public void run() {
                if (!p.isOnline() || t++ >= 10) {
                    cancel();
                    return;
                }
                p.getWorld().spawnParticle(Particle.CLOUD, p.getLocation().add(0, 1, 0), 10, 0.3, 0.4, 0.3, 0.05);
            }
        }.runTaskTimer(plugin, 0L, 2L);
    }

    public boolean noFall(Entity e) {
        Long u = noFallUntil.get(e.getUniqueId());
        return u != null && u > System.currentTimeMillis();
    }

    // ================================================================== WATER

    /** Shift+Right Click: icicles form above and crash down on enemy players within 5 blocks. */
    private void icicleRain(Player p, int lvl) {
        if (plugin.onCooldown(p, "Icicle Rain")) return;
        plugin.startCooldown(p, "Icicle Rain", Math.max(8, 24 - 2 * lvl));

        final double radius = 5;
        final Location center = p.getLocation().clone();
        final World w = center.getWorld();
        if (w == null) return;
        final BlockData ice = Material.ICE.createBlockData();
        final int needles = 6 + lvl * 2;
        markActive(p, "Icicle Rain", 24);
        w.playSound(center, Sound.BLOCK_GLASS_BREAK, 1f, 1.6f);

        new BukkitRunnable() {
            int t = 0;

            @Override
            public void run() {
                if (!p.isOnline()) {
                    cancel();
                    return;
                }
                double drop = 7.0 - t * 0.75;

                // icicles all around the circle
                for (int i = 0; i < needles; i++) {
                    double a = random.nextDouble() * Math.PI * 2;
                    double r = Math.sqrt(random.nextDouble()) * radius;
                    Location l = new Location(w, center.getX() + Math.cos(a) * r,
                            center.getY() + Math.max(0.2, drop), center.getZ() + Math.sin(a) * r);
                    w.spawnParticle(Particle.BLOCK, l, 4, 0.08, 0.35, 0.08, ice);
                    w.spawnParticle(Particle.SNOWFLAKE, l, 2, 0.1, 0.2, 0.1, 0.01);
                }
                // an icicle lands on each enemy player
                for (LivingEntity le : playersAround(p, center, radius)) {
                    Location l = le.getLocation().add(0, Math.max(0.2, drop), 0);
                    w.spawnParticle(Particle.BLOCK, l, 8, 0.1, 0.4, 0.1, ice);
                }

                if (t == 9) {
                    for (LivingEntity le : playersAround(p, center, radius)) {
                        le.damage(3 + lvl, p);
                        le.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 100, 1));
                        if (lvl >= 5) {
                            le.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 40, 6));
                        }
                        w.spawnParticle(Particle.SNOWFLAKE, le.getLocation().add(0, 1, 0), 30, 0.4, 0.6, 0.4, 0.05);
                        w.spawnParticle(Particle.BLOCK, le.getLocation().add(0, 1, 0), 25, 0.4, 0.6, 0.4, ice);
                    }
                    w.playSound(center, Sound.BLOCK_GLASS_BREAK, 1f, 0.7f);
                    cancel();
                    return;
                }
                t++;
            }
        }.runTaskTimer(plugin, 0L, 1L);
    }

    /** F: a bubble that soaks up the next few hits. */
    private void bubbleShield(Player p, int lvl) {
        UUID id = p.getUniqueId();
        Bubble existing = bubbles.get(id);
        if (existing != null && existing.until > System.currentTimeMillis()) {
            msg(p, "Your bubble shield is already up.", NamedTextColor.GRAY);
            return;
        }
        if (plugin.onCooldown(p, "Bubble Shield")) return;
        plugin.startCooldown(p, "Bubble Shield", 40);

        final Bubble b = new Bubble(2 + lvl, System.currentTimeMillis() + 20_000);
        bubbles.put(id, b);
        p.getWorld().playSound(p.getLocation(), Sound.ENTITY_PLAYER_SPLASH_HIGH_SPEED, 1f, 1.3f);

        new BukkitRunnable() {
            @Override
            public void run() {
                if (!p.isOnline() || bubbles.get(id) != b || b.hits <= 0 || b.until <= System.currentTimeMillis()) {
                    if (bubbles.get(id) == b) bubbles.remove(id);
                    if (p.isOnline()) {
                        p.getWorld().spawnParticle(Particle.SPLASH, p.getLocation().add(0, 1, 0), 40, 0.8, 0.9, 0.8, 0.1);
                        p.getWorld().playSound(p.getLocation(), Sound.BLOCK_GLASS_BREAK, 1f, 1.2f);
                    }
                    cancel();
                    return;
                }
                Location c = p.getLocation().add(0, 1, 0);
                for (int i = 0; i < 14; i++) {
                    double theta = random.nextDouble() * Math.PI * 2;
                    double phi = Math.acos(2 * random.nextDouble() - 1);
                    double x = Math.sin(phi) * Math.cos(theta) * 1.4;
                    double y = Math.cos(phi) * 1.4;
                    double z = Math.sin(phi) * Math.sin(theta) * 1.4;
                    p.getWorld().spawnParticle(Particle.SPLASH, c.getX() + x, c.getY() + y, c.getZ() + z, 1, 0, 0, 0, 0);
                }
            }
        }.runTaskTimer(plugin, 0L, 3L);
    }

    /** Returns true if the bubble absorbed the hit. */
    public boolean bubbleAbsorb(Player p, EntityDamageEvent e) {
        Bubble b = bubbles.get(p.getUniqueId());
        if (b == null) return false;
        if (b.until <= System.currentTimeMillis()) {
            bubbles.remove(p.getUniqueId());
            return false;
        }
        EntityDamageEvent.DamageCause cause = e.getCause();
        if (cause == EntityDamageEvent.DamageCause.VOID || cause == EntityDamageEvent.DamageCause.SUICIDE) {
            return false;
        }
        e.setCancelled(true);
        b.hits--;
        p.getWorld().spawnParticle(Particle.SPLASH, p.getLocation().add(0, 1, 0), 25, 0.7, 0.8, 0.7, 0.1);
        p.getWorld().playSound(p.getLocation(), Sound.ENTITY_PLAYER_SPLASH_HIGH_SPEED, 0.8f, 1.6f);
        return true;
    }

    // ================================================================== FIRE

    /** Shift+Right Click: flame burst. */
    private void fireBurst(Player p, int lvl) {
        if (plugin.onCooldown(p, "Flame Burst")) return;
        plugin.startCooldown(p, "Flame Burst", Math.max(10, 30 - 3 * lvl));
        markActive(p, "Flame Burst", 40);

        double radius = 3 + lvl;
        Location c = p.getLocation();
        for (double r = 1; r <= radius; r += 1.0) {
            ring(c, Particle.FLAME, r, (int) (r * 10), 0.4);
        }
        if (lvl >= 5) {
            p.getWorld().spawnParticle(Particle.EXPLOSION_EMITTER, c.clone().add(0, 1, 0), 1);
            p.getWorld().playSound(c, Sound.ENTITY_GENERIC_EXPLODE, 1f, 1f);
        } else {
            p.getWorld().playSound(c, Sound.ITEM_FIRECHARGE_USE, 1f, 1f);
        }

        for (LivingEntity le : targetsAround(p, c, radius)) {
            le.setFireTicks(60 + lvl * 40);
            le.damage(lvl + (lvl >= 5 ? 4 : 0), p);
            if (lvl >= 5) {
                Vector away = le.getLocation().toVector().subtract(c.toVector()).setY(0);
                if (away.lengthSquared() > 0.01) away.normalize().multiply(0.6);
                le.setVelocity(away.setY(1.1));
            }
        }
    }

    /** F: rush forward, leave a burning trail, ignite anyone you pass through. */
    private void fireDash(Player p, int lvl) {
        if (plugin.onCooldown(p, "Fire Dash")) return;
        plugin.startCooldown(p, "Fire Dash", 14);

        Vector dir = p.getLocation().getDirection();
        dir.setY(0.1);
        dir.normalize().multiply(1.7);
        p.setVelocity(dir);
        p.getWorld().playSound(p.getLocation(), Sound.ITEM_FIRECHARGE_USE, 1f, 0.8f);
        markActive(p, "Fire Dash", 30);

        final Set<UUID> hit = new HashSet<>();
        new BukkitRunnable() {
            int t = 0;

            @Override
            public void run() {
                if (!p.isOnline() || t++ >= 8) {
                    cancel();
                    return;
                }
                Location loc = p.getLocation();
                p.getWorld().spawnParticle(Particle.FLAME, loc.clone().add(0, 1, 0), 14, 0.4, 0.5, 0.4, 0.02);
                trails.computeIfAbsent(p.getUniqueId(), k -> new ArrayList<>())
                        .add(new Trail(loc.clone(), System.currentTimeMillis() + 4000));
                for (Entity en : p.getWorld().getNearbyEntities(loc, 1.6, 1.6, 1.6)) {
                    if (en instanceof LivingEntity le && isValidTarget(p, le) && hit.add(le.getUniqueId())) {
                        le.setFireTicks(100);
                        le.damage(2 + lvl * 0.5, p);
                    }
                }
            }
        }.runTaskTimer(plugin, 0L, 2L);
    }

    // ================================================================== SUMMONER

    /** Shift+Right Click: summon minions. */
    private void summon(Player p, int lvl) {
        UUID id = p.getUniqueId();
        long current = summonOwner.values().stream().filter(o -> o.equals(id)).count();
        if (current >= MAX_SUMMONS) {
            msg(p, "You already have the maximum number of minions.", NamedTextColor.RED);
            return;
        }
        if (plugin.onCooldown(p, "Summon")) return;
        plugin.startCooldown(p, "Summon", 60);

        int wolves;
        int skeletons;
        int golems;
        switch (lvl) {
            case 1 -> { wolves = 2; skeletons = 0; golems = 0; }
            case 2 -> { wolves = 3; skeletons = 3; golems = 0; }
            case 3 -> { wolves = 3; skeletons = 3; golems = 3; }
            case 4 -> { wolves = 4; skeletons = 4; golems = 4; }
            default -> { wolves = 5; skeletons = 5; golems = 5; }
        }

        World w = p.getWorld();
        List<Entity> spawned = new ArrayList<>();
        for (int i = 0; i < wolves; i++) {
            spawned.add(w.spawn(randomAround(p), Wolf.class, wf -> {
                wf.setOwner(p);
                wf.setAdult();
            }));
        }
        for (int i = 0; i < skeletons; i++) {
            spawned.add(w.spawn(randomAround(p), Skeleton.class, sk -> {
                sk.getEquipment().setItemInMainHand(new ItemStack(Material.BOW));
                sk.addPotionEffect(new PotionEffect(PotionEffectType.FIRE_RESISTANCE, 20 * 120, 0));
            }));
        }
        for (int i = 0; i < golems; i++) {
            spawned.add(w.spawn(randomAround(p), IronGolem.class, gl -> gl.setPlayerCreated(true)));
        }
        for (Entity en : spawned) {
            summonOwner.put(en.getUniqueId(), id);
            en.setPersistent(false);
            w.spawnParticle(Particle.SOUL, en.getLocation().add(0, 1, 0), 12, 0.3, 0.5, 0.3, 0.05);
        }
        w.playSound(p.getLocation(), Sound.ENTITY_EVOKER_PREPARE_SUMMON, 1f, 1f);
        markActive(p, "Minions", 20 * 40);

        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            for (Entity en : spawned) {
                if (en.isValid()) {
                    en.getWorld().spawnParticle(Particle.SMOKE, en.getLocation().add(0, 1, 0), 10, 0.3, 0.5, 0.3, 0.02);
                    en.remove();
                }
                summonOwner.remove(en.getUniqueId());
            }
        }, 20L * 40);
    }

    /** F: a ring of iron golems circles you as a living wall for ten seconds. */
    private void summonCircle(Player p, int lvl) {
        if (plugin.onCooldown(p, "Summoner's Circle")) return;
        plugin.startCooldown(p, "Summoner's Circle", 40);

        final UUID id = p.getUniqueId();
        final int count = Math.min(8, 3 + lvl);
        final World w = p.getWorld();
        final List<IronGolem> ring = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            double a = 2 * Math.PI * i / count;
            Location spot = p.getLocation().clone().add(Math.cos(a) * 2.6, 0, Math.sin(a) * 2.6);
            IronGolem g = w.spawn(spot, IronGolem.class, gl -> {
                gl.setPlayerCreated(true);
                gl.setAI(false);
                gl.setPersistent(false);
            });
            summonOwner.put(g.getUniqueId(), id);
            ring.add(g);
            w.spawnParticle(Particle.SOUL, g.getLocation().add(0, 1, 0), 12, 0.3, 0.5, 0.3, 0.05);
        }
        w.playSound(p.getLocation(), Sound.ENTITY_EVOKER_PREPARE_SUMMON, 1f, 0.7f);
        markActive(p, "Summoner's Circle", 200);

        new BukkitRunnable() {
            int t = 0;

            @Override
            public void run() {
                boolean done = t >= 200 || !p.isOnline() || p.isDead();
                if (done) {
                    for (IronGolem g : ring) {
                        if (g.isValid()) {
                            g.getWorld().spawnParticle(Particle.SMOKE, g.getLocation().add(0, 1, 0), 10, 0.3, 0.5, 0.3, 0.02);
                            g.remove();
                        }
                        summonOwner.remove(g.getUniqueId());
                    }
                    cancel();
                    return;
                }
                Location base = p.getLocation();
                double spin = t * 0.04;
                for (int i = 0; i < ring.size(); i++) {
                    IronGolem g = ring.get(i);
                    if (!g.isValid()) continue;
                    double a = 2 * Math.PI * i / ring.size() + spin;
                    Location spot = base.clone().add(Math.cos(a) * 2.6, 0, Math.sin(a) * 2.6);
                    spot.setDirection(new Vector(Math.cos(a), 0, Math.sin(a)));
                    g.teleport(spot);
                }
                t += 2;
            }
        }.runTaskTimer(plugin, 0L, 2L);
    }

    private Location randomAround(Player p) {
        double a = Math.random() * Math.PI * 2;
        double r = 2 + Math.random() * 1.5;
        Location l = p.getLocation().add(Math.cos(a) * r, 0.2, Math.sin(a) * r);
        return l.getBlock().isPassable() ? l : p.getLocation();
    }

    public boolean isSummon(Entity e) {
        return summonOwner.containsKey(e.getUniqueId());
    }

    public boolean isSummonOf(Entity e, UUID owner) {
        return owner.equals(summonOwner.get(e.getUniqueId()));
    }

    public void forgetSummon(Entity e) {
        summonOwner.remove(e.getUniqueId());
    }

    public void commandSummons(Player owner, LivingEntity target) {
        if (!isValidTarget(owner, target)) return;
        UUID id = owner.getUniqueId();
        for (Map.Entry<UUID, UUID> en : new ArrayList<>(summonOwner.entrySet())) {
            if (!en.getValue().equals(id)) continue;
            Entity m = Bukkit.getEntity(en.getKey());
            if (m instanceof Mob mob && !mob.equals(target) && mob.hasAI()) mob.setTarget(target);
        }
    }

    public void defendOwner(Player owner, LivingEntity attacker) {
        commandSummons(owner, attacker);
    }

    private void removeSummons(UUID owner) {
        for (Map.Entry<UUID, UUID> en : new ArrayList<>(summonOwner.entrySet())) {
            if (!en.getValue().equals(owner)) continue;
            Entity m = Bukkit.getEntity(en.getKey());
            if (m != null) m.remove();
            summonOwner.remove(en.getKey());
        }
    }

    // ================================================================== BLOOD

    /** F: trade some of your health for a short strength and speed boost. */
    private void bloodSacrifice(Player p, int lvl) {
        if (plugin.onCooldown(p, "Blood Sacrifice")) return;
        if (p.getHealth() <= 8.0) {
            msg(p, "You are too weak to sacrifice blood.", NamedTextColor.RED);
            return;
        }
        plugin.startCooldown(p, "Blood Sacrifice", 30);

        p.setHealth(p.getHealth() - 4.0);
        int ticks = (8 + 2 * lvl) * 20;
        bloodlustUntil.put(p.getUniqueId(), System.currentTimeMillis() + ticks * 50L);
        p.addPotionEffect(new PotionEffect(PotionEffectType.STRENGTH, ticks, 1));
        p.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, ticks, 0));
        p.getWorld().spawnParticle(Particle.DUST, p.getLocation().add(0, 1, 0), 60, 0.5, 0.8, 0.5,
                new Particle.DustOptions(Color.fromRGB(150, 0, 0), 1.6f));
        p.getWorld().playSound(p.getLocation(), Sound.ENTITY_RAVAGER_ROAR, 1f, 1f);
        markActive(p, "Blood Sacrifice", ticks);
    }

    // ================================================================== SHAPESHIFTER

    /** Shift+Right Click: become the player you look at. Use again to revert. */
    private void shapeshift(Player p, int lvl) {
        UUID id = p.getUniqueId();
        if (disguises.containsKey(id)) {
            undisguise(p, true);
            return;
        }
        if (plugin.onCooldown(p, "Shapeshift")) return;

        Player target = null;
        Entity looked = p.getTargetEntity(40);
        if (looked instanceof Player lp && !lp.equals(p)) target = lp;
        if (target == null) {
            double best = 900; // 30 blocks squared
            for (Player o : p.getWorld().getPlayers()) {
                if (o.equals(p) || o.getGameMode() == GameMode.SPECTATOR) continue;
                double d = o.getLocation().distanceSquared(p.getLocation());
                if (d < best) {
                    best = d;
                    target = o;
                }
            }
        }
        if (target == null) {
            msg(p, "No player nearby to copy.", NamedTextColor.RED);
            return;
        }
        plugin.startCooldown(p, "Shapeshift", 120);

        PlayerProfile original = p.getPlayerProfile();
        PlayerProfile fake = Bukkit.createProfile(p.getUniqueId(), target.getName());
        fake.setProperties(target.getPlayerProfile().getProperties());

        final String name = target.getName();
        BukkitTask task = Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (disguises.containsKey(id)) undisguise(p, true);
        }, (30L + lvl * 15L) * 20L);
        disguises.put(id, new Disguise(original, p.displayName(), p.playerListName(), name, task));

        p.setPlayerProfile(fake);
        p.displayName(Component.text(name));
        p.playerListName(Component.text(name));

        p.getWorld().spawnParticle(Particle.PORTAL, p.getLocation().add(0, 1, 0), 60, 0.4, 0.8, 0.4, 0.5);
        p.getWorld().playSound(p.getLocation(), Sound.ENTITY_ENDERMAN_TELEPORT, 1f, 1f);
        p.sendMessage(Component.text("You are now " + name + ". Shift+Right Click again to revert.", NamedTextColor.GRAY));
    }

    public void undisguise(Player p, boolean message) {
        Disguise d = disguises.remove(p.getUniqueId());
        if (d == null) return;
        d.task().cancel();
        p.setPlayerProfile(d.original());
        p.displayName(d.display());
        p.playerListName(d.listName());
        p.getWorld().spawnParticle(Particle.PORTAL, p.getLocation().add(0, 1, 0), 40, 0.4, 0.8, 0.4, 0.5);
        if (message) p.sendMessage(Component.text("You returned to your own form.", NamedTextColor.GRAY));
    }

    public boolean isDisguised(Player p) {
        return disguises.containsKey(p.getUniqueId());
    }

    public String shownName(Player p) {
        Disguise d = disguises.get(p.getUniqueId());
        return d != null ? d.name() : p.getName();
    }

    /** A heavy hit (4+ hearts) breaks the disguise. */
    public void checkDisguiseBreak(Player p, double finalDamage) {
        if (finalDamage >= 8.0 && disguises.containsKey(p.getUniqueId())) {
            undisguise(p, true);
        }
    }

    /** F: fully invisible for 10 seconds, armor and held items included. Attacking does not break it. */
    private void vanish(Player p, int lvl) {
        UUID id = p.getUniqueId();
        if (vanishTasks.containsKey(id)) {
            msg(p, "You are already invisible.", NamedTextColor.GRAY);
            return;
        }
        if (plugin.onCooldown(p, "Vanish")) return;
        plugin.startCooldown(p, "Vanish", 45);

        p.addPotionEffect(new PotionEffect(PotionEffectType.INVISIBILITY, 200, 0, false, false));
        p.getWorld().spawnParticle(Particle.SMOKE, p.getLocation().add(0, 1, 0), 30, 0.4, 0.8, 0.4, 0.02);
        p.getWorld().playSound(p.getLocation(), Sound.ENTITY_ENDERMAN_TELEPORT, 1f, 1.5f);

        BukkitTask task = new BukkitRunnable() {
            int t = 0;

            @Override
            public void run() {
                if (!p.isOnline() || t >= 200) {
                    vanishTasks.remove(id);
                    if (p.isOnline()) showGear(p);
                    cancel();
                    return;
                }
                hideGear(p);
                t += 5;
            }
        }.runTaskTimer(plugin, 0L, 5L);
        vanishTasks.put(id, task);
    }

    private void hideGear(Player p) {
        ItemStack air = new ItemStack(Material.AIR);
        for (Player viewer : Bukkit.getOnlinePlayers()) {
            if (viewer.equals(p)) continue;
            for (EquipmentSlot slot : GEAR) {
                viewer.sendEquipmentChange(p, slot, air);
            }
        }
    }

    private void showGear(Player p) {
        for (Player viewer : Bukkit.getOnlinePlayers()) {
            if (viewer.equals(p)) continue;
            for (EquipmentSlot slot : GEAR) {
                viewer.sendEquipmentChange(p, slot, p.getInventory().getItem(slot));
            }
        }
    }

    private void endVanish(Player p) {
        BukkitTask t = vanishTasks.remove(p.getUniqueId());
        if (t == null) return;
        t.cancel();
        p.removePotionEffect(PotionEffectType.INVISIBILITY);
        showGear(p);
    }

    // ================================================================== PROTECTOR

    /** Shift+Right Click: raise the obsidian shell. */
    private void raiseShield(Player p, int lvl) {
        placeShield(p, lvl, false);
    }

    private boolean placeShield(Player p, int lvl, boolean quiet) {
        UUID id = p.getUniqueId();
        if (shields.containsKey(id)) return false;
        if (quiet) {
            if (plugin.cooldownLeft(p, "Obsidian Shield") > 0) return false;
        } else if (plugin.onCooldown(p, "Obsidian Shield")) {
            return false;
        }
        plugin.startCooldown(p, "Obsidian Shield", Math.max(30, 90 - lvl * 8));

        World w = p.getWorld();
        Location feet = p.getLocation();
        int bx = feet.getBlockX();
        int by = feet.getBlockY();
        int bz = feet.getBlockZ();

        List<Snap> snaps = new ArrayList<>();
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 2; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    boolean shell = Math.abs(dx) == 1 || Math.abs(dz) == 1 || dy == -1 || dy == 2;
                    if (!shell) continue;
                    Block b = w.getBlockAt(bx + dx, by + dy, bz + dz);
                    if (b.getType().isAir() || b.isPassable() || b.isLiquid()) {
                        snaps.add(new Snap(b, b.getBlockData()));
                        b.setType(Material.OBSIDIAN, false);
                        shieldBlocks.add(b);
                    }
                }
            }
        }

        long ticks = 40L + (lvl - 1) * 20L;
        BukkitTask task = Bukkit.getScheduler().runTaskLater(plugin, () -> endShield(id), ticks);
        shields.put(id, new Shield(snaps, task));

        w.playSound(feet, Sound.BLOCK_BEACON_ACTIVATE, 1f, 1.2f);
        w.spawnParticle(Particle.ENCHANTED_HIT, feet.clone().add(0, 1, 0), 40, 1, 1, 1, 0.2);
        return true;
    }

    private void endShield(UUID id) {
        Shield s = shields.remove(id);
        if (s == null) return;
        s.task().cancel();
        for (Snap sn : s.snaps()) {
            if (sn.block().getType() == Material.OBSIDIAN) {
                sn.block().setBlockData(sn.data(), false);
            }
            shieldBlocks.remove(sn.block());
        }
    }

    public boolean isShieldBlock(Block b) {
        return shieldBlocks.contains(b);
    }

    /** Returns true if the event was handled by the Protector shell. */
    public boolean autoShield(Player p, EntityDamageEvent e) {
        if (plugin.effectivePower(p) != Power.PROTECTOR) return false;
        UUID id = p.getUniqueId();
        if (shields.containsKey(id)) {
            e.setCancelled(true);
            return true;
        }
        double max = maxHealth(p);
        double after = p.getHealth() - e.getFinalDamage();
        if (after <= max * 0.35) {
            if (placeShield(p, plugin.effectiveLevel(p), true)) {
                if (after <= 0) e.setCancelled(true);
                return true;
            }
        }
        return false;
    }

    /** F: for 6 seconds every hit you take is stored, then released as a shockwave. */
    private void retaliation(Player p, int lvl) {
        UUID id = p.getUniqueId();
        Retal existing = retaliations.get(id);
        if (existing != null && existing.until > System.currentTimeMillis()) {
            msg(p, "Retaliation is already running.", NamedTextColor.GRAY);
            return;
        }
        if (plugin.onCooldown(p, "Retaliation")) return;
        plugin.startCooldown(p, "Retaliation", 45);

        final Retal r = new Retal(System.currentTimeMillis() + 6000);
        retaliations.put(id, r);
        p.getWorld().playSound(p.getLocation(), Sound.BLOCK_BEACON_ACTIVATE, 1f, 0.6f);

        new BukkitRunnable() {
            int t = 0;

            @Override
            public void run() {
                if (retaliations.get(id) != r) {
                    cancel();
                    return;
                }
                if (!p.isOnline() || p.isDead()) {
                    retaliations.remove(id);
                    cancel();
                    return;
                }
                if (t >= 120) {
                    retaliations.remove(id);
                    release(p, lvl, r.stored);
                    cancel();
                    return;
                }
                p.getWorld().spawnParticle(Particle.ENCHANTED_HIT, p.getLocation().add(0, 1, 0), 6, 0.5, 0.8, 0.5, 0.3);
                t += 4;
            }
        }.runTaskTimer(plugin, 0L, 4L);
    }

    private void release(Player p, int lvl, double stored) {
        Location c = p.getLocation();
        double radius = 5;
        for (double r = 1; r <= radius; r += 1.0) {
            ring(c, Particle.ENCHANTED_HIT, r, (int) (r * 12), 0.5);
        }
        p.getWorld().playSound(c, Sound.ENTITY_GENERIC_EXPLODE, 0.8f, 1.4f);
        if (stored <= 0) {
            msg(p, "Retaliation ended. No damage was stored.", NamedTextColor.GRAY);
            return;
        }
        double dmg = Math.min(40.0, stored * (1 + 0.1 * lvl));
        for (LivingEntity le : targetsAround(p, c, radius)) {
            le.damage(dmg, p);
            Vector away = le.getLocation().toVector().subtract(c.toVector()).setY(0);
            if (away.lengthSquared() > 0.01) away.normalize().multiply(0.8);
            le.setVelocity(away.setY(0.5));
        }
    }

    public void retaliationStore(Player p, double dmg) {
        Retal r = retaliations.get(p.getUniqueId());
        if (r != null && r.until > System.currentTimeMillis()) {
            r.stored += dmg;
        }
    }

    // ================================================================== CREATOR

    /** F: Light Speed. */
    private void lightSpeed(Player p, int lvl) {
        if (plugin.onCooldown(p, "Light Speed")) return;
        plugin.startCooldown(p, "Light Speed", 60);
        p.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 200, 6, false, false));
        p.getWorld().playSound(p.getLocation(), Sound.ENTITY_LIGHTNING_BOLT_THUNDER, 0.6f, 1.5f);
        markActive(p, "Light Speed", 200);
        new BukkitRunnable() {
            int t = 0;

            @Override
            public void run() {
                if (!p.isOnline() || t++ >= 100) {
                    cancel();
                    return;
                }
                p.getWorld().spawnParticle(Particle.ELECTRIC_SPARK, p.getLocation().add(0, 1, 0), 8, 0.3, 0.5, 0.3, 0.1);
            }
        }.runTaskTimer(plugin, 0L, 2L);
    }

    /** Shift+Right Click: lightning rains on every enemy player within 10 blocks for 5 seconds. */
    private void thunderstorm(Player p, int lvl) {
        if (plugin.onCooldown(p, "Thunderstorm")) return;
        plugin.startCooldown(p, "Thunderstorm", 60);

        final double radius = 10;
        final Location center = p.getLocation().clone();
        final World w = center.getWorld();
        if (w == null) return;
        markActive(p, "Thunderstorm", 100);
        w.playSound(center, Sound.ENTITY_LIGHTNING_BOLT_THUNDER, 1f, 0.8f);

        new BukkitRunnable() {
            int t = 0;

            @Override
            public void run() {
                if (!p.isOnline() || t >= 100) {
                    cancel();
                    return;
                }
                Location now = p.getLocation();
                // ambient bolt somewhere in the storm
                double a = random.nextDouble() * Math.PI * 2;
                double r = random.nextDouble() * radius;
                w.strikeLightningEffect(new Location(w, now.getX() + Math.cos(a) * r, now.getY(), now.getZ() + Math.sin(a) * r));

                for (LivingEntity le : playersAround(p, now, radius)) {
                    w.strikeLightningEffect(le.getLocation());
                    le.damage(3 + lvl, p);
                    w.spawnParticle(Particle.ELECTRIC_SPARK, le.getLocation().add(0, 1, 0), 25, 0.4, 0.8, 0.4, 0.3);
                }
                t += 10;
            }
        }.runTaskTimer(plugin, 0L, 10L);
    }

    private void powerSteal(Player p) {
        UUID id = p.getUniqueId();
        if (plugin.getBaseLevel(id) < 4) {
            msg(p, "Power Steal unlocks at level 4.", NamedTextColor.GRAY);
            return;
        }
        LastHit lh = lastHit.get(id);
        if (lh == null || System.currentTimeMillis() - lh.time() > 15_000) {
            msg(p, "Hit a player first, then use Shift+F within 15 seconds.", NamedTextColor.GRAY);
            return;
        }
        Player victim = Bukkit.getPlayer(lh.victim());
        if (victim == null) {
            msg(p, "That player is gone.", NamedTextColor.RED);
            return;
        }
        Power vp = plugin.getPower(victim.getUniqueId());
        if (vp == null || vp == Power.CREATOR || plugin.isStolenFrom(victim)) {
            msg(p, "There is nothing to steal from them.", NamedTextColor.RED);
            return;
        }
        if (plugin.onCooldown(p, "Power Steal")) return;
        plugin.startCooldown(p, "Power Steal", 180);

        int vl = Math.min(4, plugin.getBaseLevel(victim.getUniqueId()));
        plugin.startSteal(p, victim, vp, vl);

        p.sendMessage(Component.text("You stole ", NamedTextColor.YELLOW)
                .append(Component.text(vp.display(), vp.color()))
                .append(Component.text(" from " + victim.getName() + " for 60 seconds!", NamedTextColor.YELLOW)));
        victim.sendMessage(Component.text("Your power was stolen!", NamedTextColor.RED));
        Location mid = victim.getLocation().add(0, 1, 0);
        victim.getWorld().spawnParticle(Particle.ELECTRIC_SPARK, mid, 60, 0.5, 0.8, 0.5, 0.3);
        victim.getWorld().strikeLightningEffect(victim.getLocation());
    }

    // ================================================================== helpers

    private void msg(Player p, String text, NamedTextColor color) {
        p.sendActionBar(Component.text(text, color));
    }

    private double maxHealth(Player p) {
        AttributeInstance a = p.getAttribute(Attribute.MAX_HEALTH);
        return a == null ? 20.0 : a.getValue();
    }

    private void ring(Location c, Particle particle, double radius, int points, double y) {
        World w = c.getWorld();
        if (w == null) return;
        for (int i = 0; i < points; i++) {
            double a = 2 * Math.PI * i / points;
            w.spawnParticle(particle, c.getX() + Math.cos(a) * radius, c.getY() + y, c.getZ() + Math.sin(a) * radius,
                    1, 0, 0, 0, 0.02);
        }
    }

    public boolean isValidTarget(Player owner, Entity e) {
        if (!(e instanceof LivingEntity)) return false;
        if (e.equals(owner)) return false;
        if (e instanceof ArmorStand) return false;
        if (isSummonOf(e, owner.getUniqueId())) return false;
        if (e instanceof Player t) {
            GameMode gm = t.getGameMode();
            if (gm == GameMode.SPECTATOR || gm == GameMode.CREATIVE) return false;
        }
        return true;
    }

    private List<LivingEntity> targetsAround(Player p, Location center, double radius) {
        List<LivingEntity> out = new ArrayList<>();
        World w = center.getWorld();
        if (w == null) return out;
        for (Entity e : w.getNearbyEntities(center, radius, radius, radius)) {
            if (e instanceof LivingEntity le && isValidTarget(p, le)) out.add(le);
        }
        return out;
    }

    /** Enemy players only (never yourself). */
    private List<LivingEntity> playersAround(Player p, Location center, double radius) {
        List<LivingEntity> out = new ArrayList<>();
        for (LivingEntity le : targetsAround(p, center, radius)) {
            if (le instanceof Player) out.add(le);
        }
        return out;
    }

    // ================================================================== cleanup

    public void cleanup(Player p) {
        UUID id = p.getUniqueId();
        undisguise(p, false);
        endShield(id);
        removeSummons(id);
        endVanish(p);
        bubbles.remove(id);
        retaliations.remove(id);
        active.remove(id);
        plugin.endAllStealsOf(p);
    }

    public void shutdown() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            cleanup(p);
        }
        for (UUID shieldOwner : new ArrayList<>(shields.keySet())) {
            endShield(shieldOwner);
        }
    }
}
