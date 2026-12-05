package dev.elementpowers;

import net.kyori.adventure.text.format.NamedTextColor;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public enum Power {
    AIR("Air", NamedTextColor.WHITE,
            "Shift+Right Click: air burst, blows enemies away and launches you up. F: air dash. Passive: no fall damage, speed."),
    WATER("Water", NamedTextColor.AQUA,
            "Shift+Right Click: icicle rain on enemy players within 5 blocks. F: bubble shield. Passive: water breathing, dolphin speed, hits knock back."),
    FIRE("Fire", NamedTextColor.GOLD,
            "Every hit ignites. Shift+Right Click: flame burst. F: fire dash. Fire/lava immunity, flame trail from level 3."),
    SUMMONER("Summoner", NamedTextColor.DARK_GREEN,
            "Shift+Right Click: summon wolves, skeletons and golems. F: summoner's circle, a living wall of golems around you."),
    BLOOD("Blood", NamedTextColor.DARK_RED,
            "Lifesteal, and you hit harder the lower your health. Under 3 hearts Bloodrage kicks in by itself and gets stronger at 2 hearts and 1 heart. F: blood sacrifice."),
    SHAPESHIFTER("Shapeshifter", NamedTextColor.GRAY,
            "Shift+Right Click: become the player you look at, again to revert. F: vanish, fully invisible for 10 seconds."),
    PROTECTOR("Protector", NamedTextColor.DARK_PURPLE,
            "Shift+Right Click: raise an obsidian shell (auto at low health). F: retaliation, stores damage then releases it as a shockwave."),
    CREATOR("Creator", NamedTextColor.YELLOW,
            "Shift+Right Click: thunderstorm on enemy players. F: Light Speed. Shift+F at level 4: Power Steal. Thunder strike on every hit.");

    private final String display;
    private final NamedTextColor color;
    private final String description;

    Power(String display, NamedTextColor color, String description) {
        this.display = display;
        this.color = color;
        this.description = description;
    }

    public String display() { return display; }
    public NamedTextColor color() { return color; }
    public String description() { return description; }

    /** Powers that can be rolled by regular players (everything except CREATOR). */
    public static List<Power> rollable() {
        List<Power> list = new ArrayList<>();
        for (Power p : values()) {
            if (p != CREATOR) list.add(p);
        }
        return list;
    }

    public static Power fromString(String s) {
        if (s == null) return null;
        try {
            return valueOf(s.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
