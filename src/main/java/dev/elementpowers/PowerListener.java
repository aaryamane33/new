package dev.elementpowers;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntityTargetEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.EquipmentSlot;

public class PowerListener implements Listener {

    private final PowersPlugin plugin;
    private final Abilities abilities;

    public PowerListener(PowersPlugin plugin, Abilities abilities) {
        this.plugin = plugin;
        this.abilities = abilities;
    }

    // ------------------------------------------------------------ join / quit

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        if (plugin.getPower(p.getUniqueId()) == null) {
            // First join: pick the power now (so quitting mid-spin can't reroll), then play the spin.
            Power roll = plugin.rollRandom();
            plugin.setPower(p.getUniqueId(), roll);
            Bukkit.getScheduler().runTaskLater(plugin, () -> plugin.startSpin(p, roll), 40L);
        } else {
            Power own = plugin.getPower(p.getUniqueId());
            p.sendMessage(Component.text("Your power: ", NamedTextColor.GRAY)
                    .append(Component.text(own.display() + " (level " + plugin.getBaseLevel(p.getUniqueId()) + ")", own.color())));
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        abilities.cleanup(e.getPlayer());
    }

    // ------------------------------------------------------------ deaths & kill counting

    @EventHandler
    public void onPlayerDeath(PlayerDeathEvent e) {
        Player victim = e.getEntity();
        Player killer = victim.getKiller();

        if (killer != null && abilities.isDisguised(killer)) {
            e.deathMessage(Component.text(abilities.shownName(victim) + " was slain by " + abilities.shownName(killer)));
        }
        if (killer != null && !killer.equals(victim)) {
            plugin.addKills(killer, plugin.playerKillValue());
        }
        abilities.cleanup(victim);
    }

    @EventHandler
    public void onEntityDeath(EntityDeathEvent e) {
        LivingEntity dead = e.getEntity();
        if (dead instanceof Player) return; // handled in onPlayerDeath

        if (abilities.isSummon(dead)) {
            e.getDrops().clear();
            e.setDroppedExp(0);
            abilities.forgetSummon(dead);
            return;
        }
        Player killer = dead.getKiller();
        if (killer == null) return;
        plugin.addKills(killer, plugin.mobKillValue());
    }

    // ------------------------------------------------------------ damage

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent e) {
        Entity en = e.getEntity();

        if (e.getCause() == EntityDamageEvent.DamageCause.FALL && abilities.noFall(en)) {
            e.setCancelled(true);
            return;
        }
        if (!(en instanceof Player p)) return;

        if (e.getCause() == EntityDamageEvent.DamageCause.FALL && plugin.effectivePower(p) == Power.AIR) {
            e.setCancelled(true);
            return;
        }
        if (abilities.bubbleAbsorb(p, e)) return;
        if (abilities.autoShield(p, e)) return;
        abilities.retaliationStore(p, e.getFinalDamage());
        abilities.checkDisguiseBreak(p, e.getFinalDamage());
    }

    @EventHandler(ignoreCancelled = true)
    public void onAttack(EntityDamageByEntityEvent e) {
        if (!(e.getEntity() instanceof LivingEntity victim)) return;

        Entity damager = e.getDamager();
        Player attacker = null;
        LivingEntity source = null;

        if (damager instanceof Player dp) {
            attacker = dp;
            source = dp;
        } else if (damager instanceof Projectile pr && pr.getShooter() instanceof LivingEntity shooter) {
            source = shooter;
            if (shooter instanceof Player sp) attacker = sp;
        } else if (damager instanceof LivingEntity dl) {
            source = dl;
        }

        if (attacker != null && !attacker.equals(victim)) {
            abilities.onAttack(attacker, victim, e);
        }
        if (victim instanceof Player owner && source != null) {
            abilities.defendOwner(owner, source);
        }
    }

    // ------------------------------------------------------------ summons only fight what you point them at

    @EventHandler(ignoreCancelled = true)
    public void onTarget(EntityTargetEvent e) {
        if (!abilities.isSummon(e.getEntity())) return;
        if (e.getTarget() != null && e.getReason() != EntityTargetEvent.TargetReason.CUSTOM) {
            e.setCancelled(true);
        }
    }

    // ------------------------------------------------------------ controls

    /** F key: second ability (Creator: Shift+F is Power Steal). */
    @EventHandler(ignoreCancelled = true)
    public void onSwap(PlayerSwapHandItemsEvent e) {
        Player p = e.getPlayer();
        if (plugin.getPower(p.getUniqueId()) == null) return;
        e.setCancelled(true);
        abilities.onSwap(p);
    }

    /** Shift + right click: main ability. Needs something in the hand, the game sends no click for an empty hand. */
    @EventHandler(priority = EventPriority.HIGH)
    public void onInteract(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        Action a = e.getAction();
        if (a != Action.RIGHT_CLICK_AIR && a != Action.RIGHT_CLICK_BLOCK) return;
        Player p = e.getPlayer();
        if (!p.isSneaking()) return;
        if (plugin.getPower(p.getUniqueId()) == null) return;
        if (abilities.onMain(p)) {
            e.setCancelled(true);
        }
    }

    // ------------------------------------------------------------ protect shield blocks

    @EventHandler(ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        if (abilities.isShieldBlock(e.getBlock())) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onExplode(EntityExplodeEvent e) {
        e.blockList().removeIf(abilities::isShieldBlock);
    }

    @EventHandler(ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent e) {
        e.blockList().removeIf(abilities::isShieldBlock);
    }
}
