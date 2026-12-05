# ElementPowers (Paper 1.21.11)

Level-based element powers for an SMP.

## Build

Requires JDK 21 and Maven (or let GitHub Actions build it for you).

```
mvn package
```

Copy `target/ElementPowers-1.0.0.jar` into your server's `plugins/` folder and restart.

## Controls

- **Shift + Right Click** = main ability. Hold any item in your hand, because the game sends no click for an empty hand.
- **F (swap hands)** = second ability.
- Creator also has **Shift + F** = Power Steal (level 4).
- Blood has no Shift + Right Click, its main power is automatic.

## How it works

- **First join:** a slot-machine spin gives one power for good (saved in `plugins/ElementPowers/data.yml`).
- **Levels (by kills):** L1 start, L2 = 40, L3 = 90, L4 = 130, L5 = 200 (edit in `config.yml`). Mob kill = 1, player kill = 5. Creator is capped at level 4.
- **Action bar:** shows `● POWER  Lv N  •  kills`. The dot turns green and the ability name appears while one is running.
- **Every attack** shows particles that match your power.

## Powers

| Power | Shift + Right Click | F | Passive |
|---|---|---|---|
| Air | Air burst: blows enemies away (no fall protection for them), launches you 5 to 10 blocks up with no fall damage | Air dash | No fall damage, speed from L3 |
| Water | Icicle rain: icicles crash down on enemy players within 5 blocks, damage + slow, L5 freezes | Bubble shield: absorbs the next few hits | Water breathing, dolphin speed, hits knock back |
| Fire | Flame burst (L5: explosion + launch) | Fire dash: ignites everyone you pass, burning trail | Every hit ignites, fire/lava immunity, flame trail from L3 |
| Summoner | Summon wolves, skeletons, golems | Summoner's circle: ring of golems around you for 10s | Minions only attack what you hit or what hits you |
| Blood | none | Blood sacrifice: lose 2 hearts, gain Strength II + Speed | Lifesteal, more damage at low health. 3 hearts: Bloodrage, 2 hearts: Crimson Frenzy, 1 heart: Last Stand (resistance + bleed) |
| Shapeshifter | Become the player you look at, again to revert | Vanish: fully invisible for 10s | Disguise ends after 45 to 105s or a 4-heart hit |
| Protector | Raise obsidian shell | Retaliation: stores damage 6s, then shockwave | Auto shell under 35% health |
| Creator | Thunderstorm: lightning on enemy players within 10 blocks for 5s | Light Speed (10s), Shift+F Power Steal | Thunder strike on every hit |

Illusion was removed. Players who had it get a new random power when the server starts.

## Commands (op only except `info`)

- `/power info [player]`
- `/power set <player> <power>`
- `/power reroll <player>`
- `/power kills <player> <amount>`
