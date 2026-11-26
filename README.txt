AutoPvP  -  Minecraft Java 1.21.11  -  Fabric  -  client-side mod
=================================================================

FOLDER LAYOUT (make a folder "AutoPvP" and keep exactly this structure)
  AutoPvP/build.gradle
  AutoPvP/gradle.properties
  AutoPvP/settings.gradle
  AutoPvP/gradlew
  AutoPvP/gradlew.bat
  AutoPvP/gradle/wrapper/gradle-wrapper.jar
  AutoPvP/gradle/wrapper/gradle-wrapper.properties
  AutoPvP/src/main/java/dev/autopvp/AutoPvpMod.java
  AutoPvP/src/main/resources/fabric.mod.json
  AutoPvP/src/main/resources/assets/autopvp/lang/en_us.json

BUILD (needs JDK 21 installed)
  Windows :  open cmd in the AutoPvP folder  ->  gradlew.bat build
  Mac/Linux: ./gradlew build
  Result   :  build/libs/autopvp-1.0.0.jar   (NOT the -sources jar)
  Put that jar in .minecraft/mods together with Fabric Loader + Fabric API for 1.21.11.

  If Gradle says it cannot find "net.fabricmc:yarn:1.21.11+build.3":
  open https://fabricmc.net/develop/ , choose 1.21.11, copy the Yarn Mappings version
  into gradle.properties (yarn_mappings=...).

USE
  K            turn AutoPvP on / off (change in Controls)
  /autopvp toggle | status | reload | help
  /autopvp mode retaliate     only fight players who attacked you (default)
  /autopvp mode all           fight every player in range
  /autopvp friend add <name>  never attack this player      (remove / list also work)
  Settings file: .minecraft/config/autopvp.json  (then /autopvp reload)

WHAT IT DOES
  - Enemies = players who damaged you. With 2-3 enemies it fights ONE at a time, chosen by
    priority (close, low health, dangerous weapon, recently hitting you), and sticks to him
    until he is dead or gone.
  - Fair play: legit vanilla reach (minus a small margin), line of sight needed, full attack
    cooldown, smooth speed-limited aim snapped to your mouse sensitivity, reaction delay.
    No reach, speed, velocity or packet tricks. No mixins (better compatibility with other mods).
  - Jump-crits (sprint stopped for the hit), strafing, spacing, hazard avoidance (cliffs, lava,
    fire, cactus, magma).
  - Best weapon; mace if you have one; axe to break shields; wind charge + mace smash combo.
  - Offhand: totem (low health / big damage burst / enemy has a mace) or shield, re-equips
    a totem after it pops. Shield is raised while waiting for the attack cooldown.
  - Eats when hungry, golden apple when low, splash healing, buff potions (strength, speed,
    fire resistance, resistance), XP bottles to repair Mending armor.
  - On fire: fire resistance potion, otherwise water bucket. Water bucket clutch on dangerous falls.

LIMITS (honest list)
  - No pathfinding: if the enemy is behind a wall or on another level it will just push toward him.
  - Not compiled or tested in a real game by the author (no Minecraft files available when it was
    written). All API names were checked against the Yarn 1.21.11 mappings and the code was
    syntax-checked, but a first build can still show a compile error. Send the error and it gets fixed.
  - Many servers ban ANY automation (auto-aim / auto-attack), even when it is "fair". Use it in
    singleplayer, on your own server or where it is allowed.
