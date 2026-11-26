package dev.autopvp;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mojang.brigadier.arguments.StringArgumentType;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.function.Predicate;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.option.GameOptions;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.AttributeModifierSlot;
import net.minecraft.component.type.AttributeModifiersComponent;
import net.minecraft.component.type.PotionContentsComponent;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.effect.StatusEffect;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.fluid.FluidState;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.PlayerActionC2SPacket;
import net.minecraft.registry.entry.RegistryEntry;
import net.minecraft.registry.tag.FluidTags;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;
import org.lwjgl.glfw.GLFW;

/**
 * AutoPvP - client side combat assistant.
 *
 * <p>Toggle key: K (change it in Controls). Commands: /autopvp help
 * Uses no mixins, only Fabric API events and normal key bindings / packets, so it does not
 * conflict with other mods.
 */
public final class AutoPvpMod implements ClientModInitializer {
	public static final String ID = "autopvp";

	private static Config config;
	private static Bot bot;
	private static KeyBinding toggleKey;

	@Override
	public void onInitializeClient() {
		config = Config.load();
		bot = new Bot(MinecraftClient.getInstance(), config);

		KeyBinding.Category category = KeyBinding.Category.create(Identifier.of(ID, "main"));
		toggleKey = KeyBindingHelper.registerKeyBinding(new KeyBinding("key.autopvp.toggle", GLFW.GLFW_KEY_K, category));

		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			while (toggleKey.wasPressed()) {
				if (client.player != null) bot.toggle();
			}
			bot.tick();
		});

		ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> dispatcher.register(
			ClientCommandManager.literal("autopvp")
				.then(ClientCommandManager.literal("toggle").executes(ctx -> {
					bot.toggle();
					return 1;
				}))
				.then(ClientCommandManager.literal("status").executes(ctx -> {
					ctx.getSource().sendFeedback(Text.literal("[AutoPvP] " + bot.status()));
					return 1;
				}))
				.then(ClientCommandManager.literal("reload").executes(ctx -> {
					config = Config.load();
					bot.setConfig(config);
					ctx.getSource().sendFeedback(Text.literal("[AutoPvP] config reloaded"));
					return 1;
				}))
				.then(ClientCommandManager.literal("mode")
					.then(ClientCommandManager.literal("retaliate").executes(ctx -> {
						config.retaliateOnly = true;
						config.save();
						ctx.getSource().sendFeedback(Text.literal("[AutoPvP] only fighting players who attack you"));
						return 1;
					}))
					.then(ClientCommandManager.literal("all").executes(ctx -> {
						config.retaliateOnly = false;
						config.save();
						ctx.getSource().sendFeedback(Text.literal("[AutoPvP] fighting every player in range"));
						return 1;
					})))
				.then(ClientCommandManager.literal("friend")
					.then(ClientCommandManager.literal("add")
						.then(ClientCommandManager.argument("name", StringArgumentType.word()).executes(ctx -> {
							String n = StringArgumentType.getString(ctx, "name");
							if (!config.isFriend(n)) config.friends.add(n);
							config.save();
							ctx.getSource().sendFeedback(Text.literal("[AutoPvP] friend added: " + n));
							return 1;
						})))
					.then(ClientCommandManager.literal("remove")
						.then(ClientCommandManager.argument("name", StringArgumentType.word()).executes(ctx -> {
							String n = StringArgumentType.getString(ctx, "name");
							config.friends.removeIf(f -> f.equalsIgnoreCase(n));
							config.save();
							ctx.getSource().sendFeedback(Text.literal("[AutoPvP] friend removed: " + n));
							return 1;
						})))
					.then(ClientCommandManager.literal("list").executes(ctx -> {
						ctx.getSource().sendFeedback(Text.literal("[AutoPvP] friends: " + config.friends));
						return 1;
					})))
				.then(ClientCommandManager.literal("help").executes(ctx -> {
					ctx.getSource().sendFeedback(Text.literal("[AutoPvP] /autopvp toggle | status | reload | "
						+ "mode retaliate|all | friend add|remove <name> | friend list   (key: K)"));
					return 1;
				}))));
	}
}

/** Settings, saved to config/autopvp.json. Edit the file, then run /autopvp reload. */
final class Config {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

	// ---- who to fight ----
	/** true = only fight players who attacked you (default). false = fight every player in range. */
	public boolean retaliateOnly = true;
	/** How long (seconds) a player stays an enemy after his last hit on you. */
	public int aggroSeconds = 25;

	// ---- combat ----
	/** Jump-crits (no sprint at the moment of the hit). false = sprint-hit / knockback style. */
	public boolean critMode = true;
	public boolean useShield = true;
	/** Wind charge launch + mace smash combo. */
	public boolean useMaceCombo = true;
	/** If a mace is in the inventory, use it as the main weapon even without wind charges. */
	public boolean preferMace = true;
	/** false = if no wind charge is available, fall back to the best sword/axe instead of the mace. */
	public boolean maceWithoutWindCharge = true;
	public boolean breakShieldsWithAxe = true;
	public boolean strafe = true;
	/** Do not walk off cliffs / into lava / cactus / fire while chasing. */
	public boolean avoidHazards = true;
	public double targetRange = 24.0;
	/** Attack only if the target is inside (vanilla reach - this margin). Keeps you far from reach checks. */
	public double reachSafety = 0.15;
	/** Minimum fall distance before a mace smash attack is taken. */
	public double minMaceFall = 2.0;

	// ---- survival ----
	/** auto | totem | shield */
	public String offhandMode = "auto";
	/** In "auto" mode the offhand switches to a totem at or below this many health points (2 = 1 heart). */
	public double totemHealth = 12.0;
	public double appleHealth = 10.0;
	public double splashHealHealth = 8.0;
	public int minFoodLevel = 14;
	public boolean eatFood = true;
	public boolean drinkBuffs = true;
	public boolean repairArmorWithXp = true;
	public boolean waterBucketClutch = true;
	/** Minimum predicted fall damage (health points) that triggers a water bucket clutch. */
	public double mlgMinDamage = 5.0;
	/** Allow moving items from the main inventory with slot clicks (needed if items are not in the hotbar). */
	public boolean useInventoryClicks = true;
	/** Hotbar slot (0-8) used as scratch slot when an item has to be pulled out of the inventory. */
	public int utilitySlot = 8;

	// ---- human-like behaviour ----
	public double yawSpeed = 32.0;
	public double pitchSpeed = 24.0;
	/** Minimum ticks between inventory actions. */
	public int actionDelayTicks = 3;

	/** Player names that are never attacked (case-insensitive). */
	public List<String> friends = new ArrayList<>();

	private static Path path() {
		return FabricLoader.getInstance().getConfigDir().resolve("autopvp.json");
	}

	public static Config load() {
		Path p = path();
		try {
			if (Files.exists(p)) {
				Config c = GSON.fromJson(Files.readString(p), Config.class);
				if (c != null) {
					c.save(); // writes newly added options
					return c;
				}
			}
		} catch (Exception e) {
			System.err.println("[AutoPvP] could not read config, using defaults: " + e);
		}
		Config c = new Config();
		c.save();
		return c;
	}

	public void save() {
		try {
			Files.writeString(path(), GSON.toJson(this));
		} catch (IOException e) {
			System.err.println("[AutoPvP] could not save config: " + e);
		}
	}

	public boolean isFriend(String name) {
		for (String f : friends) {
			if (f.equalsIgnoreCase(name)) return true;
		}
		return false;
	}
}

/** Collects the key states the bot wants this tick and applies them through the normal key bindings. */
final class Ctl {
	boolean fwd, back, left, right, jump, sprint, sneak, use;
	private boolean driving;

	void clear() {
		fwd = back = left = right = jump = sprint = sneak = use = false;
	}

	void apply(MinecraftClient mc) {
		GameOptions o = mc.options;
		o.forwardKey.setPressed(fwd);
		o.backKey.setPressed(back);
		o.leftKey.setPressed(left);
		o.rightKey.setPressed(right);
		o.jumpKey.setPressed(jump);
		o.sprintKey.setPressed(sprint);
		o.sneakKey.setPressed(sneak);
		o.useKey.setPressed(use);
		driving = true;
	}

	/** Gives the keys back to the real keyboard / mouse. */
	void release() {
		if (driving) {
			KeyBinding.updatePressedStates();
			driving = false;
		}
		clear();
	}
}

/**
 * Smooth, speed-limited rotation. Every step is snapped to the mouse "step size" of the player's
 * sensitivity, exactly like real mouse movement, and a little noise is added.
 */
final class Aim {
	private final Random rnd = new Random();
	float tYaw, tPitch;
	boolean has;

	// slowly changing offset inside the hitbox, so the aim point is not pixel perfect every tick
	private double offX, offY, offZ;
	private long offsetUntil;
	private int offsetTarget = -1;

	void reset() {
		has = false;
	}

	void lookAt(ClientPlayerEntity p, Vec3d point) {
		Vec3d eye = p.getEyePos();
		double dx = point.x - eye.x, dy = point.y - eye.y, dz = point.z - eye.z;
		double h = Math.sqrt(dx * dx + dz * dz);
		tYaw = (float) (MathHelper.atan2(dz, dx) * 57.29577951308232 - 90.0);
		tPitch = (float) -(MathHelper.atan2(dy, h) * 57.29577951308232);
		has = true;
	}

	void lookDown(ClientPlayerEntity p, float pitch) {
		tYaw = p.getYaw();
		tPitch = pitch;
		has = true;
	}

	boolean pitchReached(ClientPlayerEntity p, float pitch, float tol) {
		return Math.abs(p.getPitch() - pitch) <= tol;
	}

	/** Point on the target the bot tries to hit: upper body, clamped inside the hitbox. */
	Vec3d aimPoint(PlayerEntity t, long tick) {
		if (offsetTarget != t.getId() || tick >= offsetUntil) {
			offsetTarget = t.getId();
			offsetUntil = tick + 25 + rnd.nextInt(25);
			offX = (rnd.nextDouble() - 0.5) * 0.25;
			offZ = (rnd.nextDouble() - 0.5) * 0.25;
			offY = (rnd.nextDouble() - 0.5) * 0.2;
		}
		Box b = t.getBoundingBox();
		double cx = (b.minX + b.maxX) / 2.0, cz = (b.minZ + b.maxZ) / 2.0;
		double h = b.maxY - b.minY;
		double x = cx + offX + (t.getX() - t.lastX) * 0.8;
		double z = cz + offZ + (t.getZ() - t.lastZ) * 0.8;
		double y = b.minY + h * 0.68 + offY * h;
		x = MathHelper.clamp(x, b.minX + 0.05, b.maxX - 0.05);
		z = MathHelper.clamp(z, b.minZ + 0.05, b.maxZ - 0.05);
		y = MathHelper.clamp(y, b.minY + 0.1, b.maxY - 0.1);
		return new Vec3d(x, y, z);
	}

	void step(MinecraftClient mc, ClientPlayerEntity p, Config cfg) {
		if (!has) return;
		float cy = p.getYaw(), cp = p.getPitch();
		float dy = MathHelper.wrapDegrees(tYaw - cy);
		float dp = tPitch - cp;
		double gcd = mouseStep(mc);
		float sy = quantize(shape(dy, cfg.yawSpeed), gcd);
		float sp = quantize(shape(dp, cfg.pitchSpeed), gcd);
		p.setYaw(cy + sy);
		p.setPitch(MathHelper.clamp(cp + sp, -90.0f, 90.0f));
	}

	private float shape(float delta, double max) {
		if (Math.abs(delta) < 0.05f) return 0f;
		double step = delta * 0.55 + rnd.nextGaussian() * 0.12;
		step = MathHelper.clamp(step, -max, max);
		// never overshoot the target
		if (Math.abs(step) > Math.abs(delta)) step = delta;
		return (float) step;
	}

	/** Degrees per mouse "pixel" at the current sensitivity (1.2 * (s*0.6+0.2)^3). */
	private double mouseStep(MinecraftClient mc) {
		double s = mc.options.getMouseSensitivity().getValue();
		double f = s * 0.6 + 0.2;
		return f * f * f * 1.2;
	}

	private float quantize(float step, double gcd) {
		if (gcd <= 1.0e-4) return step;
		return (float) (Math.round(step / gcd) * gcd);
	}
}

/** Item classification helpers. Everything works on item components, so modded items behave sensibly too. */
final class Gear {
	private Gear() {
	}

	static final Set<Item> BAD_FOOD = Set.of(Items.ROTTEN_FLESH, Items.SPIDER_EYE, Items.POISONOUS_POTATO,
		Items.PUFFERFISH, Items.CHORUS_FRUIT, Items.SUSPICIOUS_STEW);

	static final List<Item> FOOD_ORDER = List.of(Items.COOKED_BEEF, Items.COOKED_PORKCHOP, Items.COOKED_MUTTON,
		Items.COOKED_SALMON, Items.COOKED_CHICKEN, Items.GOLDEN_CARROT, Items.BAKED_POTATO, Items.BREAD,
		Items.COOKED_COD, Items.PUMPKIN_PIE);

	static final List<RegistryEntry<StatusEffect>> BUFFS = List.of(StatusEffects.STRENGTH, StatusEffects.SPEED,
		StatusEffects.FIRE_RESISTANCE, StatusEffects.RESISTANCE);

	static boolean totem(ItemStack s) {
		return s.isOf(Items.TOTEM_OF_UNDYING);
	}

	static boolean shield(ItemStack s) {
		return s.isOf(Items.SHIELD);
	}

	static boolean mace(ItemStack s) {
		return s.isOf(Items.MACE);
	}

	static boolean windCharge(ItemStack s) {
		return s.isOf(Items.WIND_CHARGE);
	}

	static boolean waterBucket(ItemStack s) {
		return s.isOf(Items.WATER_BUCKET);
	}

	static boolean emptyBucket(ItemStack s) {
		return s.isOf(Items.BUCKET);
	}

	static boolean xpBottle(ItemStack s) {
		return s.isOf(Items.EXPERIENCE_BOTTLE);
	}

	static boolean axe(ItemStack s) {
		return s.isIn(ItemTags.AXES);
	}

	static boolean melee(ItemStack s) {
		return !s.isEmpty() && (s.isIn(ItemTags.SWORDS) || s.isIn(ItemTags.AXES) || s.isOf(Items.MACE)
			|| s.isOf(Items.TRIDENT));
	}

	static boolean gapple(ItemStack s) {
		return s.isOf(Items.GOLDEN_APPLE) || s.isOf(Items.ENCHANTED_GOLDEN_APPLE);
	}

	static boolean enchantedGapple(ItemStack s) {
		return s.isOf(Items.ENCHANTED_GOLDEN_APPLE);
	}

	/** Normal food (golden apples are kept for emergencies). */
	static boolean food(ItemStack s) {
		return !s.isEmpty() && s.contains(DataComponentTypes.FOOD) && !gapple(s) && !BAD_FOOD.contains(s.getItem());
	}

	static int foodRank(ItemStack s) {
		int i = FOOD_ORDER.indexOf(s.getItem());
		return i < 0 ? 99 : i;
	}

	/** {attack damage, attack speed} of the stack when held in the main hand. */
	static double[] stats(ItemStack s) {
		double[] r = {1.0, 4.0};
		AttributeModifiersComponent c = s.get(DataComponentTypes.ATTRIBUTE_MODIFIERS);
		if (c == null) return r;
		c.applyModifiers(AttributeModifierSlot.MAINHAND, (attr, mod) -> {
			if (attr.equals(EntityAttributes.ATTACK_DAMAGE)) {
				r[0] += mod.value();
			} else if (attr.equals(EntityAttributes.ATTACK_SPEED)) {
				r[1] += mod.value();
			}
		});
		return r;
	}

	/** Damage per second with full-charge hits only. */
	static double dps(ItemStack s) {
		double[] a = stats(s);
		return a[0] * a[1];
	}

	static boolean hasEffect(ItemStack s, RegistryEntry<StatusEffect> type) {
		PotionContentsComponent pc = s.get(DataComponentTypes.POTION_CONTENTS);
		if (pc == null) return false;
		for (StatusEffectInstance e : pc.getEffects()) {
			if (e.getEffectType().equals(type)) return true;
		}
		return false;
	}

	static boolean beneficialOnly(ItemStack s) {
		PotionContentsComponent pc = s.get(DataComponentTypes.POTION_CONTENTS);
		if (pc == null) return false;
		boolean any = false;
		for (StatusEffectInstance e : pc.getEffects()) {
			any = true;
			if (!e.getEffectType().value().isBeneficial()) return false;
		}
		return any;
	}

	static boolean drinkable(ItemStack s, RegistryEntry<StatusEffect> type) {
		return s.isOf(Items.POTION) && beneficialOnly(s) && hasEffect(s, type);
	}

	static boolean splashHeal(ItemStack s) {
		return s.isOf(Items.SPLASH_POTION) && beneficialOnly(s) && hasEffect(s, StatusEffects.INSTANT_HEALTH);
	}

	/** Damaged (25%+) item with Mending. */
	static boolean needsMending(ItemStack s) {
		if (s.isEmpty() || !s.isDamaged() || s.getDamage() * 4 < s.getMaxDamage()) return false;
		for (RegistryEntry<Enchantment> e : s.getEnchantments().getEnchantments()) {
			if (e.matchesKey(Enchantments.MENDING)) return true;
		}
		return false;
	}
}

/**
 * Inventory helper. Hotbar changes only become "usable" one tick after they were made, because the
 * client syncs the selected slot at the start of the next tick (same as a real player scrolling).
 */
final class Inv {
	private final MinecraftClient mc;
	private Config cfg;
	private long selectTick = -10;
	private long clickTick = -10;

	Inv(MinecraftClient mc, Config cfg) {
		this.mc = mc;
		this.cfg = cfg;
	}

	void setConfig(Config cfg) {
		this.cfg = cfg;
	}

	private ClientPlayerEntity p() {
		return mc.player;
	}

	int hotbarSlot(Predicate<ItemStack> f) {
		for (int i = 0; i < 9; i++) {
			if (f.test(p().getInventory().getStack(i))) return i;
		}
		return -1;
	}

	int mainSlot(Predicate<ItemStack> f) {
		for (int i = 9; i < 36; i++) {
			if (f.test(p().getInventory().getStack(i))) return i;
		}
		return -1;
	}

	boolean has(Predicate<ItemStack> f) {
		return hotbarSlot(f) >= 0 || mainSlot(f) >= 0 || f.test(p().getOffHandStack());
	}

	void select(int slot, long tick) {
		if (slot >= 0 && slot < 9 && p().getInventory().getSelectedSlot() != slot) {
			p().getInventory().setSelectedSlot(slot);
			selectTick = tick;
		}
	}

	/** True when the main-hand item matches and the slot change has already been synced to the server. */
	boolean held(Predicate<ItemStack> f, long tick) {
		return tick > selectTick && f.test(p().getMainHandStack());
	}

	private int scratchSlot() {
		for (int i = 0; i < 9; i++) {
			if (p().getInventory().getStack(i).isEmpty()) return i;
		}
		return Math.max(0, Math.min(8, cfg.utilitySlot));
	}

	/**
	 * Returns the hotbar slot that holds a matching item. If it is only in the main inventory it is swapped
	 * into a hotbar slot (one click) and -1 is returned until that has happened.
	 */
	int ensureHotbar(Predicate<ItemStack> f, long tick) {
		int h = hotbarSlot(f);
		if (h >= 0) return h;
		if (!cfg.useInventoryClicks || tick - clickTick < cfg.actionDelayTicks) return -1;
		int m = mainSlot(f);
		if (m < 0) return -1;
		mc.interactionManager.clickSlot(p().playerScreenHandler.syncId, m, scratchSlot(), SlotActionType.SWAP, p());
		clickTick = tick;
		return -1;
	}

	/** Moves a matching item into the offhand. Returns true when a swap was started. */
	boolean swapOffhand(Predicate<ItemStack> f, long tick) {
		if (tick - clickTick < cfg.actionDelayTicks) return false;
		int h = hotbarSlot(f);
		if (h >= 0) {
			if (p().getInventory().getSelectedSlot() != h) {
				select(h, tick);
				return false;
			}
			if (tick <= selectTick) return false;
			// same packet the "swap hands" key sends: selected hotbar item <-> offhand
			mc.getNetworkHandler().sendPacket(new PlayerActionC2SPacket(
				PlayerActionC2SPacket.Action.SWAP_ITEM_WITH_OFFHAND, BlockPos.ORIGIN, Direction.DOWN));
			clickTick = tick;
			return true;
		}
		if (!cfg.useInventoryClicks) return false;
		int m = mainSlot(f);
		if (m >= 0) {
			// button 40 = the offhand ("F" key) swap in an inventory click
			mc.interactionManager.clickSlot(p().playerScreenHandler.syncId, m, 40, SlotActionType.SWAP, p());
			clickTick = tick;
			return true;
		}
		return false;
	}
}

/**
 * Decides who is an enemy and who is fought first.
 *
 * <p>Enemies are players who damaged you (the client receives the attacker with every damage event, so
 * this is exact, including arrows and wind charges). With several enemies the one with the best
 * "priority score" is fought, and the bot sticks to him until he is dead or gone.
 */
final class Targeting {
	private static final class Info {
		long lastTick;
		int hits;
	}

	private final Map<Integer, Info> aggro = new HashMap<>();
	private DamageSource lastSource;
	private int lastHurt;

	/** Distance to the closest enemy (any), updated by pick(). */
	double nearest = 99;
	/** Number of enemies currently in range, updated by pick(). */
	int count;

	void reset() {
		aggro.clear();
		lastSource = null;
		lastHurt = 0;
		nearest = 99;
		count = 0;
	}

	boolean hasAggro() {
		return !aggro.isEmpty();
	}

	/** Reads the newest damage event of the player and remembers who caused it. */
	void update(MinecraftClient mc, ClientPlayerEntity p, Config cfg, long tick) {
		boolean attributed = false;
		DamageSource src = p.getRecentDamageSource();
		if (src != null && src != lastSource) {
			lastSource = src;
			attributed = true;
			Entity a = src.getAttacker();
			if (a instanceof PlayerEntity) {
				PlayerEntity pe = (PlayerEntity) a;
				if (pe != p) record(pe, tick);
			}
		}
		// fallback if the damage event carried no attacker: the closest player who just swung at us
		if (!attributed && p.hurtTime > lastHurt) {
			PlayerEntity best = null;
			double bd = 7.0;
			for (PlayerEntity t : mc.world.getPlayers()) {
				if (t == p || !t.isAlive() || !(t.handSwinging && t.handSwingTicks <= 3)) continue;
				double d = p.distanceTo(t);
				if (d < bd) {
					bd = d;
					best = t;
				}
			}
			if (best != null) record(best, tick);
		}
		lastHurt = p.hurtTime;
		long keep = cfg.aggroSeconds * 20L;
		aggro.values().removeIf(i -> tick - i.lastTick > keep);
	}

	private void record(PlayerEntity pe, long tick) {
		Info i = aggro.computeIfAbsent(pe.getId(), k -> new Info());
		i.lastTick = tick;
		i.hits++;
	}

	boolean eligible(ClientPlayerEntity p, PlayerEntity t, Config cfg) {
		if (t == p || !t.isAlive() || t.isSpectator() || t.isCreative()) return false;
		if (cfg.isFriend(t.getStringifiedName()) || p.isTeammate(t)) return false;
		if (p.distanceTo(t) > cfg.targetRange) return false;
		return !cfg.retaliateOnly || aggro.containsKey(t.getId());
	}

	PlayerEntity pick(MinecraftClient mc, ClientPlayerEntity p, Config cfg, PlayerEntity current, long tick) {
		PlayerEntity best = null;
		double bestScore = -1.0e9;
		nearest = 99;
		count = 0;
		for (PlayerEntity t : mc.world.getPlayers()) {
			if (!eligible(p, t, cfg)) continue;
			count++;
			nearest = Math.min(nearest, p.distanceTo(t));
			double s = score(mc, p, t, current == t, tick);
			if (s > bestScore) {
				bestScore = s;
				best = t;
			}
		}
		return best;
	}

	/** Higher = fight first. Close, weak, dangerous and recently-hitting enemies come first. */
	private double score(MinecraftClient mc, ClientPlayerEntity p, PlayerEntity t, boolean current, long tick) {
		double dist = p.distanceTo(t);
		double s = 0;
		s += MathHelper.clamp(1.0 - dist / 24.0, 0.0, 1.0) * 40.0;
		if (dist <= 4.5) s += 15;

		Info i = aggro.get(t.getId());
		if (i != null) {
			s += Math.min(i.hits, 6) * 5.0;
			if (tick - i.lastTick < 60) s += 15;
		}

		double eff = t.getHealth() + t.getAbsorptionAmount() + t.getArmor() * 0.6;
		s += MathHelper.clamp(40.0 - eff * 1.6, 0.0, 40.0);

		ItemStack hand = t.getMainHandStack();
		if (Gear.mace(hand)) {
			s += 12;
		} else if (Gear.melee(hand)) {
			s += Gear.dps(hand) * 1.2;
		}

		if (!hasLineOfSight(mc, p, t)) s -= 10;
		if (current) s += 22;
		return s;
	}

	static boolean hasLineOfSight(MinecraftClient mc, ClientPlayerEntity p, PlayerEntity t) {
		Vec3d from = p.getEyePos();
		Vec3d to = new Vec3d(t.getX(), t.getY() + t.getHeight() * 0.6, t.getZ());
		BlockHitResult r = mc.world.raycast(new RaycastContext(from, to, RaycastContext.ShapeType.COLLIDER,
			RaycastContext.FluidHandling.NONE, p));
		return r.getType() == HitResult.Type.MISS;
	}
}

/** A multi-tick action (eat, throw a potion, water bucket clutch, ...). */
interface Task {
	/** Runs one tick. Returns true when the task is finished (or gave up). */
	boolean run(Bot b, ClientPlayerEntity p);

	/** Whether normal fighting may run in the same tick. */
	default boolean allowsCombat() {
		return false;
	}
}

/** Concrete tasks. */
final class Tasks {
	private Tasks() {
	}

	/** Holds the use key until the item (food, potion, golden apple) has been consumed. */
	static final class UseTask implements Task {
		private final Predicate<ItemStack> item;
		private final double abortDist;
		private int t;
		private boolean started;

		UseTask(Predicate<ItemStack> item, double abortDist) {
			this.item = item;
			this.abortDist = abortDist;
		}

		@Override
		public boolean run(Bot b, ClientPlayerEntity p) {
			t++;
			if (b.threatDist() < abortDist) return true;
			if (!b.inv.has(item)) return true;
			int slot = b.inv.ensureHotbar(item, b.tick);
			if (slot < 0) return t > 40;
			b.inv.select(slot, b.tick);
			if (!b.inv.held(item, b.tick)) return t > 40;
			b.ctl.use = true;
			if (p.isUsingItem()) {
				started = true;
			} else if (started) {
				return true;
			}
			return t > 90;
		}
	}

	/** Looks down and throws an item (splash potion, XP bottle) a number of times. */
	static final class ThrowTask implements Task {
		private final Predicate<ItemStack> item;
		private final float pitch;
		private final int count;
		private final int interval;
		private final Predicate<Bot> stop;
		private int t;
		private int thrown;
		private long last = -100;

		ThrowTask(Predicate<ItemStack> item, float pitch, int count, int interval, Predicate<Bot> stop) {
			this.item = item;
			this.pitch = pitch;
			this.count = count;
			this.interval = interval;
			this.stop = stop;
		}

		@Override
		public boolean run(Bot b, ClientPlayerEntity p) {
			t++;
			if (stop != null && stop.test(b)) return true;
			if (!b.inv.has(item)) return true;
			int slot = b.inv.ensureHotbar(item, b.tick);
			if (slot < 0) return t > 40;
			b.inv.select(slot, b.tick);
			b.aim.lookDown(p, pitch);
			if (b.inv.held(item, b.tick) && b.aim.pitchReached(p, pitch, 6.0f) && b.tick - last >= interval) {
				b.interact(Hand.MAIN_HAND);
				last = b.tick;
				thrown++;
				if (thrown >= count) return true;
			}
			return t > 120;
		}
	}

	/**
	 * Water bucket. mlg=true: place water right before landing from a dangerous fall.
	 * mlg=false: put out fire (place water at the feet). Afterwards the water is picked up again.
	 */
	static final class WaterTask implements Task {
		private final boolean mlg;
		private int t;
		private int phase;
		private int tries;
		private long lastUse = -100;

		WaterTask(boolean mlg) {
			this.mlg = mlg;
		}

		@Override
		public boolean run(Bot b, ClientPlayerEntity p) {
			t++;
			if (phase == 0) {
				if (!b.inv.has(Gear::waterBucket)) return true;
				int slot = b.inv.ensureHotbar(Gear::waterBucket, b.tick);
				if (slot < 0) return t > 40;
				b.inv.select(slot, b.tick);
				b.aim.lookDown(p, 90.0f);
				if (!b.inv.held(Gear::waterBucket, b.tick)) return t > 40;
				if (mlg) {
					if (p.isOnGround() || p.isTouchingWater()) return true;
					if (b.groundBelow(p).dist > 4.2) return t > 200;
				} else if (!p.isOnFire() && !p.isInLava()) {
					return true;
				}
				if (p.getPitch() >= 80.0f) {
					b.interact(Hand.MAIN_HAND);
					phase = 1;
					lastUse = b.tick;
				}
				return t > 200;
			}
			// pick the water up again
			b.aim.lookDown(p, 90.0f);
			boolean settled = !mlg || p.isOnGround() || p.isTouchingWater();
			if (!settled) return t > 200;
			if (b.inv.held(Gear::emptyBucket, b.tick) && b.tick - lastUse >= 3) {
				b.interact(Hand.MAIN_HAND);
				tries++;
				lastUse = b.tick;
			}
			if (p.getMainHandStack().isOf(Items.WATER_BUCKET) && tries > 0) return true;
			return tries >= 5 || t > 160;
		}
	}

	/** Wind charge at the feet to launch up, then fall onto the target with the mace (smash attack). */
	static final class WindMaceTask implements Task {
		private int t;
		private boolean launched;
		private long launchTick;

		@Override
		public boolean run(Bot b, ClientPlayerEntity p) {
			t++;
			PlayerEntity tg = b.target;
			if (tg == null || t > 110) return true;

			if (!launched) {
				if (!p.isOnGround()) return t > 20;
				int slot = b.inv.ensureHotbar(Gear::windCharge, b.tick);
				if (slot < 0) return t > 30;
				// make sure the mace is reachable in the hotbar before leaving the ground
				if (b.inv.ensureHotbar(Gear::mace, b.tick) < 0) return t > 30;
				b.inv.select(slot, b.tick);
				b.aim.lookDown(p, 90.0f);
				if (b.inv.held(Gear::windCharge, b.tick) && p.getPitch() >= 82.0f) {
					b.interact(Hand.MAIN_HAND);
					launched = true;
					launchTick = b.tick;
				}
				return false;
			}

			// in the air: take the mace, steer to the target, hit while falling
			int mSlot = b.inv.hotbarSlot(Gear::mace);
			if (mSlot >= 0) b.inv.select(mSlot, b.tick);
			b.aim.lookAt(p, b.aim.aimPoint(tg, b.tick));
			double dx = tg.getX() - p.getX();
			double dz = tg.getZ() - p.getZ();
			b.ctl.fwd = Math.sqrt(dx * dx + dz * dz) > 0.9;

			boolean falling = !p.isOnGround() && p.getVelocity().y < 0.0 && p.fallDistance >= b.cfg.minMaceFall;
			if (falling && b.inv.held(Gear::mace, b.tick) && p.getAttackCooldownProgress(0.5f) >= 0.85f
				&& b.canHit(p, tg)) {
				b.attack(tg);
				return true;
			}
			return p.isOnGround() && b.tick - launchTick > 4;
		}
	}
}

/** The brain. One call to tick() per client tick. */
final class Bot {
	final MinecraftClient mc;
	Config cfg;
	final Inv inv;
	final Ctl ctl = new Ctl();
	final Aim aim = new Aim();
	final Targeting targeting = new Targeting();
	private final Random rnd = new Random();

	boolean enabled;
	long tick;
	PlayerEntity target;
	double targetDist = 99;

	private Task task;
	private long nextTaskTick;
	private long reactUntil;
	private long totemLock;
	private long strafeUntil;
	private int strafeDir = 1;
	private int critWait;
	private long lastComboTick = -1000;
	private long lastHealThrow = -1000;
	private final float[] hpHist = new float[10];
	private int hpIdx;
	private boolean burstDamage;

	Bot(MinecraftClient mc, Config cfg) {
		this.mc = mc;
		this.cfg = cfg;
		this.inv = new Inv(mc, cfg);
	}

	void setConfig(Config c) {
		this.cfg = c;
		inv.setConfig(c);
	}

	// ------------------------------------------------------------------ on / off

	void toggle() {
		setEnabled(!enabled);
	}

	void setEnabled(boolean on) {
		if (on == enabled) return;
		enabled = on;
		if (on) {
			targeting.reset();
			task = null;
			target = null;
			if (mc.player != null) {
				Arrays.fill(hpHist, mc.player.getHealth() + mc.player.getAbsorptionAmount());
			}
		} else {
			shutdown();
		}
		message(on ? "ON" : "OFF");
	}

	private void shutdown() {
		ctl.release();
		aim.reset();
		task = null;
		target = null;
		targeting.reset();
	}

	void message(String s) {
		if (mc.player != null) mc.player.sendMessage(Text.literal("AutoPvP: " + s), true);
	}

	String status() {
		return "enabled=" + enabled + ", target=" + (target == null ? "none" : target.getStringifiedName())
			+ ", enemies=" + targeting.count + ", task=" + (task == null ? "none" : task.getClass().getSimpleName());
	}

	// ------------------------------------------------------------------ main tick

	void tick() {
		ClientPlayerEntity p = mc.player;
		if (p == null || mc.world == null) {
			if (enabled) {
				enabled = false;
				shutdown();
			}
			return;
		}
		if (!enabled) return;
		if (!p.isAlive() || p.getHealth() <= 0.0f) {
			setEnabled(false);
			return;
		}
		if (mc.currentScreen != null) {
			ctl.release();
			aim.reset();
			return;
		}

		tick++;
		ctl.clear();
		aim.reset();

		trackHealth(p);
		targeting.update(mc, p, cfg, tick);
		PlayerEntity prev = target;
		target = targeting.pick(mc, p, cfg, target, tick);
		if (target != prev) {
			critWait = 0;
			if (target != null) reactUntil = tick + 2 + rnd.nextInt(3);
		}
		targetDist = target == null ? 99 : distToBox(p.getEyePos(), target.getBoundingBox());

		// water bucket clutch beats everything except itself
		if (shouldClutch(p) && !(task instanceof Tasks.WaterTask)) task = new Tasks.WaterTask(true);

		// an offhand totem is more important than eating or throwing things
		if (task != null && !(task instanceof Tasks.WaterTask) && offhandUrgent(p)) task = null;
		if (task == null) manageOffhand(p);

		if (task != null) {
			if (task.run(this, p)) finishTask();
		} else if (tick >= nextTaskTick) {
			task = chooseTask(p);
			if (task != null && task.run(this, p)) finishTask();
		}

		if ((task == null || task.allowsCombat()) && target != null) combat(p);

		aim.step(mc, p, cfg);
		boolean any = ctl.fwd || ctl.back || ctl.left || ctl.right || ctl.jump || ctl.sprint || ctl.sneak || ctl.use;
		if (any || target != null || task != null) {
			ctl.apply(mc);
		} else {
			ctl.release();
		}
	}

	private void finishTask() {
		task = null;
		nextTaskTick = tick + 4;
	}

	double threatDist() {
		return targeting.nearest;
	}

	// ------------------------------------------------------------------ tracking

	private void trackHealth(ClientPlayerEntity p) {
		float hp = p.getHealth() + p.getAbsorptionAmount();
		hpHist[hpIdx] = hp;
		hpIdx = (hpIdx + 1) % hpHist.length;
		float max = 0;
		for (float f : hpHist) max = Math.max(max, f);
		burstDamage = max - hp >= 8.0f;
	}

	private static double distToBox(Vec3d from, Box b) {
		double x = MathHelper.clamp(from.x, b.minX, b.maxX);
		double y = MathHelper.clamp(from.y, b.minY, b.maxY);
		double z = MathHelper.clamp(from.z, b.minZ, b.maxZ);
		double dx = from.x - x, dy = from.y - y, dz = from.z - z;
		return Math.sqrt(dx * dx + dy * dy + dz * dz);
	}

	// ------------------------------------------------------------------ offhand (totem / shield)

	private boolean wantTotem(ClientPlayerEntity p) {
		String mode = cfg.offhandMode == null ? "auto" : cfg.offhandMode.toLowerCase();
		if (mode.equals("totem")) return true;
		boolean haveShield = inv.has(Gear::shield);
		if (mode.equals("shield")) return !haveShield;
		double hp = p.getHealth() + p.getAbsorptionAmount();
		boolean maceEnemy = target != null && Gear.mace(target.getMainHandStack());
		if (hp <= cfg.totemHealth || burstDamage || maceEnemy || !haveShield) totemLock = tick + 80;
		return tick < totemLock;
	}

	private boolean offhandUrgent(ClientPlayerEntity p) {
		return wantTotem(p) && !Gear.totem(p.getOffHandStack()) && inv.has(Gear::totem)
			&& p.getHealth() + p.getAbsorptionAmount() <= cfg.totemHealth;
	}

	private void manageOffhand(ClientPlayerEntity p) {
		if (p.isUsingItem()) return;
		boolean totem = wantTotem(p);
		Predicate<ItemStack> want = totem ? Gear::totem : Gear::shield;
		ItemStack off = p.getOffHandStack();
		if (want.test(off)) return;
		if (!inv.has(want)) {
			Predicate<ItemStack> alt = totem ? Gear::shield : Gear::totem;
			if (alt.test(off) || !inv.has(alt)) return;
			want = alt;
		}
		inv.swapOffhand(want, tick);
	}

	// ------------------------------------------------------------------ choosing a task

	private boolean needBuff(ClientPlayerEntity p, RegistryEntry<StatusEffect> e) {
		if (!p.hasStatusEffect(e)) return true;
		return p.getStatusEffect(e).getDuration() < 600;
	}

	boolean mendingNeeded() {
		ClientPlayerEntity p = mc.player;
		if (p == null) return false;
		EquipmentSlot[] slots = {EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET};
		for (EquipmentSlot s : slots) {
			if (Gear.needsMending(p.getEquippedStack(s))) return true;
		}
		return false;
	}

	private Item bestFood(ClientPlayerEntity p) {
		Item best = null;
		int rank = 1000;
		for (int i = 0; i < 36; i++) {
			ItemStack s = p.getInventory().getStack(i);
			if (!Gear.food(s)) continue;
			int r = Gear.foodRank(s);
			if (r < rank) {
				rank = r;
				best = s.getItem();
			}
		}
		return best;
	}

	private Task chooseTask(ClientPlayerEntity p) {
		double hp = p.getHealth() + p.getAbsorptionAmount();
		double d = threatDist();

		// 1. fire / lava: fire resistance potion first, otherwise the water bucket
		if ((p.isOnFire() || p.isInLava()) && !p.hasStatusEffect(StatusEffects.FIRE_RESISTANCE)) {
			if (!p.isInLava() && inv.has(s -> Gear.drinkable(s, StatusEffects.FIRE_RESISTANCE))) {
				return new Tasks.UseTask(s -> Gear.drinkable(s, StatusEffects.FIRE_RESISTANCE), 2.5);
			}
			if (inv.has(Gear::waterBucket)) return new Tasks.WaterTask(false);
		}

		// 2. emergency healing
		if (hp <= cfg.splashHealHealth && tick - lastHealThrow > 12 && inv.has(Gear::splashHeal)) {
			lastHealThrow = tick;
			return new Tasks.ThrowTask(Gear::splashHeal, 88.0f, 1, 4, null);
		}
		if (hp <= cfg.appleHealth && d > 3.5 && inv.has(Gear::gapple)) {
			Predicate<ItemStack> g = (hp <= 8 && inv.has(Gear::enchantedGapple)) ? Gear::enchantedGapple : Gear::gapple;
			return new Tasks.UseTask(g, 2.5);
		}

		// 3. wind charge + mace smash
		if (cfg.useMaceCombo && target != null && p.isOnGround() && hp >= 14 && d >= 2.5 && d <= 8.5
			&& tick - lastComboTick > 70 && inv.has(Gear::mace) && inv.has(Gear::windCharge)
			&& tick >= reactUntil) {
			lastComboTick = tick;
			return new Tasks.WindMaceTask();
		}

		// 4. maintenance while nobody is close
		if (d > 9.0) {
			if (cfg.eatFood && p.getHungerManager().getFoodLevel() <= cfg.minFoodLevel) {
				Item food = bestFood(p);
				if (food != null) return new Tasks.UseTask(s -> s.isOf(food), 6.0);
			}
			if (cfg.drinkBuffs) {
				for (RegistryEntry<StatusEffect> e : Gear.BUFFS) {
					if (needBuff(p, e) && inv.has(s -> Gear.drinkable(s, e))) {
						return new Tasks.UseTask(s -> Gear.drinkable(s, e), 6.0);
					}
				}
			}
			if (cfg.repairArmorWithXp && d > 12.0 && p.isOnGround() && mendingNeeded() && inv.has(Gear::xpBottle)) {
				return new Tasks.ThrowTask(Gear::xpBottle, 90.0f, 8, 4,
					b -> b.threatDist() < 12.0 || !b.mendingNeeded());
			}
		}
		return null;
	}

	// ------------------------------------------------------------------ water bucket clutch

	static final class Ground {
		double dist = 99;
		boolean water;
		boolean lava;
	}

	Ground groundBelow(ClientPlayerEntity p) {
		Ground g = new Ground();
		Vec3d from = new Vec3d(p.getX(), p.getY() + 0.05, p.getZ());
		BlockHitResult r = mc.world.raycast(new RaycastContext(from, from.subtract(0, 40, 0),
			RaycastContext.ShapeType.COLLIDER, RaycastContext.FluidHandling.ANY, p));
		if (r.getType() == HitResult.Type.MISS) return g;
		g.dist = from.y - r.getPos().y;
		FluidState fs = mc.world.getFluidState(r.getBlockPos());
		g.water = fs.isIn(FluidTags.WATER);
		g.lava = fs.isIn(FluidTags.LAVA);
		return g;
	}

	private boolean shouldClutch(ClientPlayerEntity p) {
		if (!cfg.waterBucketClutch || p.isOnGround() || p.isTouchingWater() || p.isGliding()) return false;
		if (p.getVelocity().y > -0.45 || p.fallDistance < 2.5) return false;
		if (!inv.has(Gear::waterBucket)) return false;
		Ground g = groundBelow(p);
		if (g.water || g.dist > 14.0) return false;
		if (g.lava) return true;
		double hp = p.getHealth() + p.getAbsorptionAmount();
		double predicted = p.fallDistance + g.dist - p.getSafeFallDistance();
		return predicted >= Math.min(cfg.mlgMinDamage, hp - 1.0);
	}

	// ------------------------------------------------------------------ combat helpers

	/** True if the target is inside legit reach and visible with the CURRENT rotation. */
	boolean canHit(ClientPlayerEntity p, PlayerEntity t) {
		double reach = p.getEntityInteractionRange() - cfg.reachSafety;
		Vec3d eye = p.getEyePos();
		Vec3d end = eye.add(p.getRotationVec(1.0f).multiply(reach));
		Box box = t.getBoundingBox().expand(t.getTargetingMargin());
		Optional<Vec3d> hit = box.raycast(eye, end);
		if (hit.isEmpty() && !box.contains(eye)) return false;
		Vec3d at = hit.orElse(eye);
		BlockHitResult r = mc.world.raycast(new RaycastContext(eye, at, RaycastContext.ShapeType.COLLIDER,
			RaycastContext.FluidHandling.NONE, p));
		return r.getType() == HitResult.Type.MISS;
	}

	void attack(Entity t) {
		mc.interactionManager.attackEntity(mc.player, t);
		mc.player.swingHand(Hand.MAIN_HAND);
		critWait = 0;
	}

	void interact(Hand h) {
		ActionResult r = mc.interactionManager.interactItem(mc.player, h);
		if (r.isAccepted()) mc.player.swingHand(h);
	}

	private Item chooseWeapon(ClientPlayerEntity p, PlayerEntity t) {
		Item bestItem = null;
		double best = -1;
		Item axe = null;
		double axeScore = -1;
		Item mace = null;
		for (int i = 0; i < 36; i++) {
			ItemStack s = p.getInventory().getStack(i);
			if (!Gear.melee(s)) continue;
			if (s.isOf(Items.MACE)) {
				mace = s.getItem();
				continue;
			}
			double d = Gear.dps(s);
			if (s.isIn(ItemTags.AXES) && d > axeScore) {
				axeScore = d;
				axe = s.getItem();
			}
			if (d > best) {
				best = d;
				bestItem = s.getItem();
			}
		}
		if (cfg.breakShieldsWithAxe && t.isBlocking() && axe != null) return axe;
		if (mace != null && cfg.preferMace && (cfg.maceWithoutWindCharge || inv.has(Gear::windCharge))) return mace;
		return bestItem != null ? bestItem : mace;
	}

	private boolean headroom(ClientPlayerEntity p) {
		return mc.world.getBlockState(p.getBlockPos().up(2)).isAir();
	}

	/** True if walking in the given direction leads to a cliff, lava, fire, cactus or magma. */
	private boolean unsafeStep(ClientPlayerEntity p, double mx, double mz) {
		double len = Math.sqrt(mx * mx + mz * mz);
		if (len < 1.0e-4) return false;
		double nx = p.getX() + mx / len * 1.4;
		double nz = p.getZ() + mz / len * 1.4;
		Vec3d from = new Vec3d(nx, p.getY() + 0.6, nz);
		Vec3d to = new Vec3d(nx, p.getY() - 6.0, nz);
		BlockHitResult r = mc.world.raycast(new RaycastContext(from, to, RaycastContext.ShapeType.COLLIDER,
			RaycastContext.FluidHandling.ANY, p));
		if (r.getType() == HitResult.Type.MISS) return true;
		BlockPos bp = r.getBlockPos();
		if (mc.world.getFluidState(bp).isIn(FluidTags.LAVA)) return true;
		BlockState bs = mc.world.getBlockState(bp);
		BlockState above = mc.world.getBlockState(bp.up());
		if (bs.isOf(Blocks.MAGMA_BLOCK) || bs.isOf(Blocks.CACTUS) || bs.isOf(Blocks.FIRE) || bs.isOf(Blocks.SOUL_FIRE)
			|| above.isOf(Blocks.FIRE) || above.isOf(Blocks.SOUL_FIRE) || above.isOf(Blocks.CACTUS)) {
			return true;
		}
		return p.getY() - r.getPos().y > 3.5;
	}

	// ------------------------------------------------------------------ combat

	private void combat(ClientPlayerEntity p) {
		PlayerEntity t = target;
		double dist = targetDist;
		float prog = p.getAttackCooldownProgress(0.5f);
		float perTick = Math.max(p.getAttackCooldownProgressPerTick(), 0.001f);
		double ticksToFull = (1.0f - prog) / perTick;
		boolean airborne = !p.isOnGround();
		ItemStack main = p.getMainHandStack();

		// 1. best weapon (switching resets the cooldown, so only right after a hit)
		Item want = chooseWeapon(p, t);
		if (want != null && !main.isOf(want) && !p.isUsingItem() && (prog < 0.35f || !Gear.melee(main))) {
			int slot = inv.ensureHotbar(s -> s.isOf(want), tick);
			if (slot >= 0) inv.select(slot, tick);
		}

		// 2. aim at the upper body of the target
		aim.lookAt(p, aim.aimPoint(t, tick));

		// 3. attack with legit reach, full cooldown, optional jump-crit
		boolean heldOk = inv.held(Gear::melee, tick);
		boolean inReach = heldOk && canHit(p, t);
		boolean ready = heldOk && prog >= 0.94f && !p.isUsingItem() && tick >= reactUntil;
		boolean crit = cfg.critMode && !p.isTouchingWater() && !p.isClimbing() && !p.hasVehicle()
			&& !p.hasStatusEffect(StatusEffects.BLINDNESS);
		boolean falling = airborne && p.getVelocity().y < 0.0 && p.fallDistance > 0.0;
		boolean sprintCut = false;

		if (ready && inReach) {
			if (!crit) {
				attack(t);
			} else if (falling) {
				// a critical hit is impossible while sprinting: stop sprinting first, hit next tick
				if (p.isSprinting()) {
					sprintCut = true;
				} else {
					attack(t);
				}
			} else if (!airborne && critWait > 14) {
				attack(t);
			} else {
				critWait++;
			}
		}

		// 4. jump so that the cooldown is full while falling
		if (crit && p.isOnGround() && dist <= 4.4 && ticksToFull <= 9.0 && !p.isUsingItem()
			&& headroom(p) && tick >= reactUntil) {
			ctl.jump = true;
		}

		// 5. movement: close the gap, keep spacing, strafe
		boolean sprintOk = p.getHungerManager().getFoodLevel() > 6 && !p.isUsingItem();
		if (dist > 2.7) {
			ctl.fwd = true;
		} else if (dist < 1.4) {
			ctl.back = true;
		}
		if (ctl.fwd && sprintOk) ctl.sprint = crit ? dist > 5.0 : true;
		if (crit && dist <= 5.0 && p.isSprinting()) sprintCut = true;
		if (sprintCut) {
			ctl.fwd = false;
			ctl.sprint = false;
		}
		if (cfg.strafe && dist < 5.5) {
			if (tick >= strafeUntil || p.horizontalCollision) {
				strafeDir = rnd.nextBoolean() ? 1 : -1;
				strafeUntil = tick + 8 + rnd.nextInt(16);
			}
			if (strafeDir < 0) ctl.left = true; else ctl.right = true;
		}
		if (ctl.fwd && p.horizontalCollision && p.isOnGround()) ctl.jump = true;
		if (p.isTouchingWater()) ctl.jump = true;

		// 6. never walk into a hazard
		if (cfg.avoidHazards && p.isOnGround() && (ctl.fwd || ctl.back || ctl.left || ctl.right)) {
			double yaw = Math.toRadians(p.getYaw());
			double fx = -Math.sin(yaw), fz = Math.cos(yaw);
			double rx = -Math.cos(yaw), rz = -Math.sin(yaw);
			double f = (ctl.fwd ? 1 : 0) - (ctl.back ? 1 : 0);
			double r = (ctl.right ? 1 : 0) - (ctl.left ? 1 : 0);
			if (unsafeStep(p, fx * f + rx * r, fz * f + rz * r)) {
				ctl.fwd = ctl.back = ctl.left = ctl.right = false;
				ctl.sprint = false;
			}
		}

		// 7. shield up while waiting for the attack cooldown
		ItemStack off = p.getOffHandStack();
		boolean shieldOk = cfg.useShield && Gear.shield(off) && !p.getItemCooldownManager().isCoolingDown(off)
			&& !main.isOf(Items.TRIDENT);
		if (shieldOk && threatDist() <= 5.0 && ticksToFull > 2.5 && !sprintCut) {
			ctl.use = true;
			ctl.sprint = false;
		}
	}
}
