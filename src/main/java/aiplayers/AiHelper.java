package aiplayers;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.mojang.brigadier.arguments.StringArgumentType;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;

/** Compagni AI nel tuo mondo o sui server dove sei op, senza altre mod: combattono, tagliano alberi, ti seguono. */
public class AiHelper implements ClientModInitializer {
	private enum Job { FIGHT, CHOP, MINE, FOLLOW, IDLE }

	private static final class Bot {
		final java.util.UUID owner;
		Job job;
		LivingEntity body;
		BlockPos log;
		int chop;
		int cooldown;
		int tries;
		final Set<BlockPos> skip = new java.util.HashSet<>(); // blocchi irraggiungibili

		Bot(java.util.UUID owner, Job job) {
			this.owner = owner;
			this.job = job;
		}
	}

	private static final String[] NAMES = { "Claude", "ChatGPT", "Gemini", "Copilot", "Grok", "DeepSeek", "Perplexity" };
	private static final Set<String> SLIM = Set.of("gemini", "copilot", "deepseek");
	private final Map<String, Bot> bots = new HashMap<>(); // usata solo dal thread del server

	private static final String NO_OP = "Online you must be op, then type /ai online.";

	private static final class Online {
		Job job;
		BlockPos log;
		int chop;
		int cooldown;
	}

	private final Map<String, Online> online = new HashMap<>(); // usata solo dal thread del client
	private int ticks;
	static boolean onlineEnabled; // usato anche per la chat delle AI

	@Override
	public void onInitializeClient() {
		ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
			var root = ClientCommands.literal("helper");

			for (String name : NAMES) {
				var ai = ClientCommands.literal(name.toLowerCase(Locale.ROOT));

				for (Job job : Job.values()) {
					String word = job == Job.IDLE ? "stop" : job.name().toLowerCase(Locale.ROOT);
					ai.then(ClientCommands.literal(word).executes(context -> {
						if (!run(name, job)) {
							context.getSource().sendFeedback(Component.literal(NO_OP));
							return 0;
						}
						announce(Minecraft.getInstance(), name, "Okay!");
						return 1;
					}));
				}

				ai.then(ClientCommands.literal("give").executes(context -> items(name, true)));
				ai.then(ClientCommands.literal("take").executes(context -> items(name, false)));

				root.then(ai);
			}

			dispatcher.register(root);

			dispatcher.register(ClientCommands.literal("ai").then(ClientCommands.literal("online").executes(context -> {
				onlineEnabled = true;
				context.getSource().sendFeedback(Component.literal("Online helpers enabled (you need op)."));
				return 1;
			})));

			// /ai comando aiutami a tagliare la legna   (senza nome risponde Claude)
			dispatcher.register(ClientCommands.literal("ai").then(ClientCommands.literal("command")
					.then(ClientCommands.argument("text", StringArgumentType.greedyString()).executes(context -> {
						String text = StringArgumentType.getString(context, "text").trim();
						String lower = text.toLowerCase(Locale.ROOT);

						boolean named = false;
						for (String name : NAMES) {
							if (lower.startsWith(name.toLowerCase(Locale.ROOT) + " ")) named = true;
						}

						if (!order(named ? text : "claude " + text)) {
							context.getSource().sendFeedback(Component.literal(NO_OP));
						}
						return 1;
					}))));
		});

		// orders typed in chat, e.g. "claude help me fight"
		ClientSendMessageEvents.ALLOW_CHAT.register(message -> !order(message));

		ClientTickEvents.END_CLIENT_TICK.register(this::thinkOnline);
		ServerTickEvents.END_SERVER_TICK.register(server -> bots.forEach((name, bot) -> think(server, name, bot)));
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> bots.clear());
	}

	/** true se il messaggio era un ordine: in quel caso non viene mandato in chat */
	private boolean order(String message) {
		Minecraft client = Minecraft.getInstance();
		MinecraftServer server = client.getSingleplayerServer();
		if (client.player == null || (server == null && !isOp(client))) return false;

		String text = message.toLowerCase(Locale.ROOT).trim();

		for (String name : NAMES) {
			if (!text.startsWith(name.toLowerCase(Locale.ROOT) + " ")) continue;

			Job job;
			String answer;
			if (text.matches(".*\\b(stop|wait|fermati|basta|aspetta)\\b.*")) {
				job = Job.IDLE;
				answer = "Okay, I will stop.";
			} else if (text.matches(".*(fight|attack|defend|kill|monster|combatt|attacc|difend|mostr|uccidi).*")) {
				job = Job.FIGHT;
				answer = "Coming, I will fight with you!";
			} else if (text.matches(".*(\\btrees?\\b|\\bwood\\b|\\bchop|\\blogs?\\b|alber|legn|tagli|tronc).*")) {
				job = Job.CHOP;
				answer = "I am going to chop trees.";
			} else if (text.matches(".*(\\bmine\\b|\\bmining|\\bdig|\\bstone|\\bores?\\b|diamond|\\biron|\\bcoal|\\bmina|minare|scava|pietra|mineral|diamant|ferro|carbone).*")) {
				job = Job.MINE;
				answer = "I am going mining.";
			} else if (text.matches(".*(follow|\\bcome\\b|\\bhere\\b|segui|vieni|qui).*")) {
				job = Job.FOLLOW;
				answer = "Following you!";
			} else {
				client.player.sendSystemMessage(Component.literal("<" + name
						+ "> I did not understand. I can fight, chop trees, mine, follow you and stop."));
				return true;
			}

			run(name, job);
			announce(client, name, answer);
			return true;
		}
		return false;
	}

	/** nel tuo mondo lo leggono tutti i giocatori, altrove solo tu */
	private static void announce(Minecraft client, String name, String text) {
		MinecraftServer server = client.getSingleplayerServer();
		if (server == null) {
			client.player.sendSystemMessage(Component.literal("<" + name + "> " + text));
			return;
		}
		server.execute(() -> server.getCommands().performPrefixedCommand(
				server.createCommandSourceStack().withSuppressedOutput(),
				"tellraw @a {text:\"<" + name + "> " + text + "\"}"));
	}

	/** give: gli passa l'oggetto che hai in mano; take: te lo ridà */
	private int items(String name, boolean give) {
		Minecraft client = Minecraft.getInstance();
		if (client.player == null || client.level == null) return 0;
		if (client.getSingleplayerServer() == null && !isOp(client)) return tell(client, NO_OP);

		LivingEntity body = findClient(client, name);
		if (body == null) return tell(client, "Call " + name + " first: /helper " + name.toLowerCase(Locale.ROOT) + " follow");

		String me = client.player.getStringUUID();
		String him = body.getStringUUID();
		var held = client.player.getMainHandItem();

		if (give) {
			if (held.isEmpty()) return tell(client, "Hold the item you want to give.");

			String item = held.getItem().getDescriptionId();
			EquipmentSlot slot = item.endsWith("_helmet") ? EquipmentSlot.HEAD
					: item.endsWith("_chestplate") ? EquipmentSlot.CHEST
					: item.endsWith("_leggings") ? EquipmentSlot.LEGS
					: item.endsWith("_boots") ? EquipmentSlot.FEET : EquipmentSlot.MAINHAND;

			// non sovrascrive: l'oggetto che ha gia' andrebbe perso
			if (!body.getItemBySlot(slot).isEmpty()) return tell(client, name + " already has one: use take first.");

			send(client, "item replace entity " + him + " " + slotName(slot) + " from entity " + me + " weapon.mainhand");
			send(client, "item replace entity " + me + " weapon.mainhand with minecraft:air");
			return tell(client, "<" + name + "> Thanks!");
		}

		if (!held.isEmpty()) return tell(client, "Empty your hand first.");

		for (EquipmentSlot slot : new EquipmentSlot[] { EquipmentSlot.MAINHAND, EquipmentSlot.HEAD, EquipmentSlot.CHEST,
				EquipmentSlot.LEGS, EquipmentSlot.FEET }) {
			if (body.getItemBySlot(slot).isEmpty()) continue;

			send(client, "item replace entity " + me + " weapon.mainhand from entity " + him + " " + slotName(slot));
			send(client, "item replace entity " + him + " " + slotName(slot) + " with minecraft:air");
			return tell(client, "<" + name + "> Here you go.");
		}
		return tell(client, name + " has nothing.");
	}

	private static int tell(Minecraft client, String text) {
		client.player.sendSystemMessage(Component.literal(text));
		return 1;
	}

	private static String slotName(EquipmentSlot slot) {
		return switch (slot) {
			case HEAD -> "armor.head";
			case CHEST -> "armor.chest";
			case LEGS -> "armor.legs";
			case FEET -> "armor.feet";
			default -> "weapon.mainhand";
		};
	}

	private static void send(Minecraft client, String command) {
		MinecraftServer server = client.getSingleplayerServer();
		if (server == null) {
			client.player.connection.sendCommand(command);
		} else {
			server.execute(() -> server.getCommands().performPrefixedCommand(
					server.createCommandSourceStack().withSuppressedOutput(), command));
		}
	}

	/** dove si mette un'arma, un attrezzo o un'armatura; null per tutto il resto */
	private static EquipmentSlot gearSlot(String item) {
		if (item.endsWith("_helmet")) return EquipmentSlot.HEAD;
		if (item.endsWith("_chestplate")) return EquipmentSlot.CHEST;
		if (item.endsWith("_leggings")) return EquipmentSlot.LEGS;
		if (item.endsWith("_boots")) return EquipmentSlot.FEET;
		if (item.endsWith("_sword") || item.endsWith("_axe") || item.endsWith("_pickaxe")) return EquipmentSlot.MAINHAND;
		return null;
	}

	private static void pickUp(ServerLevel level, LivingEntity body) {
		for (ItemEntity item : level.getEntitiesOfClass(ItemEntity.class, new AABB(body.blockPosition()).inflate(3))) {
			var stack = item.getItem();
			EquipmentSlot slot = gearSlot(stack.getItem().getDescriptionId());
			if (slot == null || !body.getItemBySlot(slot).isEmpty()) continue;

			body.setItemSlot(slot, stack.copyWithCount(1));
			stack.shrink(1);
			if (stack.isEmpty()) item.discard();
		}
	}

	private static String holding(LivingEntity body) {
		return body.getMainHandItem().getItem().getDescriptionId();
	}

	/** quanto fa male: dipende dalla spada o dall'ascia che ha in mano */
	private static int damage(LivingEntity body) {
		String item = holding(body);
		boolean sword = item.endsWith("_sword");
		if (!sword && !item.endsWith("_axe")) return 3; // a mani nude
		int base = item.contains("netherite") ? 8 : item.contains("diamond") ? 7 : item.contains("iron") ? 6
				: item.contains("stone") || item.contains("copper") ? 5 : 4;
		return sword ? base + 1 : base;
	}

	/** con l'ascia taglia prima, col piccone mina prima */
	private static int breakTime(LivingEntity body, Job job) {
		return holding(body).endsWith(job == Job.CHOP ? "_axe" : "_pickaxe") ? 10 : 30;
	}

	/** nel tuo mondo usa il server interno; online manda comandi, se sei operatore */
	private boolean run(String name, Job job) {
		Minecraft client = Minecraft.getInstance();
		if (client.player == null) return false;

		MinecraftServer server = client.getSingleplayerServer();
		if (server != null) {
			var me = client.player.getUUID();
			server.execute(() -> start(server, me, name, job));
			return true;
		}

		if (!isOp(client)) return false;

		Online bot = online.computeIfAbsent(name, key -> new Online());
		bot.job = job;
		bot.log = null;

		if (findClient(client, name) == null) {
			String command = summon(name, client.player.getX() + 1, client.player.getY(), client.player.getZ() + 1);
			client.player.connection.sendCommand(command);
		}
		return true;
	}

	/** online si attiva a mano con /ai online, sui server dove sei operatore */
	private boolean isOp(Minecraft client) {
		return onlineEnabled && client.player != null;
	}

	private static String summon(String name, double x, double y, double z) {
		String id = name.toLowerCase(Locale.ROOT);
		String skin = ",profile:{texture:\"aiplayers:skin/" + id + "\",model:\""
				+ (SLIM.contains(id) ? "slim" : "wide") + "\"}";
		return String.format(Locale.ROOT,
				"summon minecraft:mannequin %.2f %.2f %.2f {CustomName:\"%s\",CustomNameVisible:1b,hide_description:1b%s}",
				x, y, z, name, skin);
	}

	private static LivingEntity findClient(Minecraft client, String name) {
		for (Entity e : client.level.entitiesForRendering()) {
			if (e instanceof LivingEntity living && living.isAlive() && !(e instanceof Player)
					&& e.getCustomName() != null && e.getCustomName().getString().equals(name)) {
				return living;
			}
		}
		return null;
	}

	private void thinkOnline(Minecraft client) {
		if (client.player == null || client.level == null || client.getSingleplayerServer() != null) {
			online.clear();
			if (client.player == null) onlineEnabled = false; // uscito dal server
			return;
		}
		if (online.isEmpty() || ++ticks % 2 != 0) return; // un comando ogni 2 tick

		online.forEach((name, bot) -> {
			LivingEntity body = findClient(client, name);
			if (body == null) return;

			for (Entity e : client.level.entitiesForRendering()) {
				if (!(e instanceof ItemEntity item) || body.distanceTo(e) > 3) continue;
				EquipmentSlot slot = gearSlot(item.getItem().getItem().getDescriptionId());
				if (slot == null || !body.getItemBySlot(slot).isEmpty()) continue;

				send(client, "item replace entity " + body.getStringUUID() + " " + slotName(slot)
						+ " from entity " + item.getStringUUID() + " contents");
				send(client, "kill " + item.getStringUUID());
				return;
			}
			if (bot.job == Job.IDLE) return;
			if (bot.cooldown > 0) bot.cooldown--;

			Level level = client.level;
			if (bot.job == Job.FIGHT) {
				LivingEntity target = null;
				double best = 16;
				for (Entity e : client.level.entitiesForRendering()) {
					if (e instanceof Enemy && e instanceof LivingEntity living && living.isAlive() && body.distanceTo(e) < best) {
						best = body.distanceTo(e);
						target = living;
					}
				}

				if (target == null) {
					followOnline(client, body);
				} else if (best > 2.5) {
					walkOnline(client, body, target.getX(), target.getZ());
				} else if (bot.cooldown == 0) {
					client.player.connection.sendCommand("damage " + target.getStringUUID()
							+ " " + damage(body) + " minecraft:mob_attack by " + body.getStringUUID());
					bot.cooldown = 6;
				}
			} else if (bot.job == Job.CHOP || bot.job == Job.MINE) {
				if (bot.log == null || !wanted(level, bot.log, bot.job)) {
					bot.chop = 0;
					bot.log = bot.cooldown == 0 ? nearest(level, body, bot.job, Set.of()) : null;
					if (bot.cooldown == 0 && bot.log == null) bot.cooldown = 10;
				}

				if (bot.log == null) {
					followOnline(client, body);
					return;
				}

				double x = bot.log.getX() + 0.5;
				double z = bot.log.getZ() + 0.5;

				if (Math.hypot(x - body.getX(), z - body.getZ()) > 2.5) {
					walkOnline(client, body, x, z);
				} else if (++bot.chop >= breakTime(body, bot.job) / 2) {
					client.player.connection.sendCommand("setblock " + bot.log.getX() + " " + bot.log.getY() + " "
							+ bot.log.getZ() + " minecraft:air destroy");
					bot.log = null;
					bot.cooldown = 3;
				}
			} else {
				followOnline(client, body);
			}
		});
	}

	private static void followOnline(Minecraft client, LivingEntity body) {
		if (body.distanceTo(client.player) > 24) {
			move(client, body, client.player.getX(), client.player.getY(), client.player.getZ(), body.getYRot());
		} else if (body.distanceTo(client.player) > 3) {
			walkOnline(client, body, client.player.getX(), client.player.getZ());
		}
	}

	private static void walkOnline(Minecraft client, LivingEntity body, double x, double z) {
		double dx = x - body.getX();
		double dz = z - body.getZ();
		double length = Math.hypot(dx, dz);
		if (length < 0.1) return;

		double nx = body.getX() + dx / length * 0.4;
		double nz = body.getZ() + dz / length * 0.4;
		double ny = body.getY();
		BlockPos next = BlockPos.containing(nx, ny, nz);

		if (solid(client.level, next)) {
			if (solid(client.level, next.above()) || solid(client.level, next.above(2))) return; // muro
			ny = next.getY() + 1;
		} else if (!solid(client.level, next.below())) {
			ny -= 0.5;
		}

		move(client, body, nx, ny, nz, (float) Math.toDegrees(Math.atan2(-dx, dz)));
	}

	private static void move(Minecraft client, LivingEntity body, double x, double y, double z, float yaw) {
		client.player.connection.sendCommand(String.format(Locale.ROOT, "tp %s %.2f %.2f %.2f %.1f 0",
				body.getStringUUID(), x, y, z, yaw));
	}

	private void start(MinecraftServer server, java.util.UUID owner, String name, Job job) {
		ServerPlayer me = server.getPlayerList().getPlayer(owner);
		if (me == null) return;
		ServerLevel level = me.level();

		Bot bot = new Bot(owner, job);
		bot.body = find(level, name);

		if (bot.body == null) {
			server.getCommands().performPrefixedCommand(
					server.createCommandSourceStack().withLevel(level).withSuppressedOutput(),
					summon(name, me.getX() + 1, me.getY(), me.getZ() + 1));
			bot.body = find(level, name);
		}

		if (bot.body != null) bots.put(name, bot);
	}

	private static LivingEntity find(ServerLevel level, String name) {
		for (Entity e : level.getAllEntities()) {
			if (e instanceof LivingEntity living && living.isAlive() && !(e instanceof ServerPlayer)
					&& e.getCustomName() != null && e.getCustomName().getString().equals(name)) {
				return living;
			}
		}
		return null;
	}

	private void think(MinecraftServer server, String name, Bot bot) {
		ServerPlayer me = server.getPlayerList().getPlayer(bot.owner);
		LivingEntity body = bot.body;
		if (me == null || body == null || !body.isAlive()) return;
		pickUp((ServerLevel) body.level(), body); // raccoglie quello che gli butti
		if (bot.job == Job.IDLE) return;

		ServerLevel level = me.level();
		if (body.level() != level) return;
		if (bot.cooldown > 0) bot.cooldown--;

		if (bot.job == Job.FIGHT) {
			LivingEntity target = null;
			double best = 16;
			for (Entity e : level.getAllEntities()) {
				if (e instanceof Enemy && e instanceof LivingEntity living && living.isAlive() && body.distanceTo(e) < best) {
					best = body.distanceTo(e);
					target = living;
				}
			}

			if (target == null) {
				follow(level, body, me);
			} else if (best > 2.5) {
				walk(level, body, target.getX(), target.getZ());
			} else {
				face(body, target.getX(), target.getZ());
				if (bot.cooldown == 0) {
					body.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT, true);
					target.hurtServer(level, level.damageSources().mobAttack(body), damage(body));
					bot.cooldown = 12;
				}
			}
		} else if (bot.job == Job.CHOP || bot.job == Job.MINE) {
			if (bot.log == null || !wanted(level, bot.log, bot.job)) {
				bot.chop = 0;
				bot.tries = 0;
				bot.log = bot.cooldown == 0 ? nearest(level, body, bot.job, bot.skip) : null;
				if (bot.cooldown == 0 && bot.log == null) bot.cooldown = 20;
			}

			if (bot.log == null) {
				follow(level, body, me);
				return;
			}

			double x = bot.log.getX() + 0.5;
			double z = bot.log.getZ() + 0.5;

			if (Math.hypot(x - body.getX(), z - body.getZ()) > 2.5) {
				walk(level, body, x, z);
				if (++bot.tries > 200) { // non ci arriva: prova un altro
					bot.skip.add(bot.log);
					bot.log = null;
				}
			} else {
				face(body, x, z);
				if (bot.chop % 5 == 0) body.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT, true);
				if (++bot.chop >= breakTime(body, bot.job)) {
					level.destroyBlock(bot.log, true);
					// ti porta quello che ha raccolto
					for (ItemEntity item : level.getEntitiesOfClass(ItemEntity.class, new AABB(bot.log).inflate(1.5))) {
						item.teleportTo(me.getX(), me.getY(), me.getZ());
					}
					bot.log = null;
				}
			}
		} else {
			follow(level, body, me);
		}
	}

	/** e' un blocco che interessa a questo lavoro? */
	private static boolean wanted(Level level, BlockPos pos, Job job) {
		if (job == Job.CHOP) return level.getBlockState(pos).is(BlockTags.LOGS);

		String block = level.getBlockState(pos).getBlock().getDescriptionId();
		return block.endsWith("_ore") || block.endsWith(".stone") || block.endsWith(".deepslate");
	}

	private static BlockPos nearest(Level level, LivingEntity body, Job job, Set<BlockPos> skip) {
		BlockPos feet = body.blockPosition();
		BlockPos found = null;
		double best = Double.MAX_VALUE;

		for (BlockPos pos : BlockPos.betweenClosed(feet.offset(-16, -1, -16), feet.offset(16, 5, 16))) {
			if (skip.contains(pos) || !wanted(level, pos, job)) continue;
			double d = pos.distSqr(feet);

			if (job == Job.MINE) {
				boolean ore = level.getBlockState(pos).getBlock().getDescriptionId().endsWith("_ore");
				if (!ore && pos.getY() < feet.getY()) continue; // non scava il pavimento
				// solo blocchi scoperti, che si vedono
				if (solid(level, pos.above()) && solid(level, pos.north()) && solid(level, pos.south())
						&& solid(level, pos.east()) && solid(level, pos.west())) continue;
				if (ore) d -= 10000; // prima i minerali
			}

			if (d < best) {
				best = d;
				found = pos.immutable();
			}
		}
		return found;
	}

	private static void follow(ServerLevel level, LivingEntity body, ServerPlayer me) {
		if (body.distanceTo(me) > 24) {
			body.teleportTo(me.getX(), me.getY(), me.getZ()); // troppo lontano: ti raggiunge
		} else if (body.distanceTo(me) > 3) {
			walk(level, body, me.getX(), me.getZ());
		}
	}

	private static void face(LivingEntity body, double x, double z) {
		float yaw = (float) Math.toDegrees(Math.atan2(-(x - body.getX()), z - body.getZ()));
		body.setYRot(yaw);
		body.setYHeadRot(yaw);
		body.setYBodyRot(yaw);
	}

	/** un passetto verso la meta: sale di un blocco, scende se sotto e' vuoto */
	private static void walk(ServerLevel level, LivingEntity body, double x, double z) {
		double dx = x - body.getX();
		double dz = z - body.getZ();
		double length = Math.hypot(dx, dz);
		if (length < 0.1) return;

		face(body, x, z);
		double nx = body.getX() + dx / length * 0.2;
		double nz = body.getZ() + dz / length * 0.2;
		double ny = body.getY();
		BlockPos next = BlockPos.containing(nx, ny, nz);

		if (solid(level, next)) {
			if (solid(level, next.above()) || solid(level, next.above(2))) return; // muro
			ny = next.getY() + 1;
		} else if (!solid(level, next.below())) {
			ny -= 0.5;
		}

		body.teleportTo(nx, ny, nz);
	}

	private static boolean solid(Level level, BlockPos pos) {
		return !level.getBlockState(pos).getCollisionShape(level, pos).isEmpty();
	}
}
