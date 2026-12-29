package aiplayers;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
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
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.item.component.SwingAnimation;

/** Compagni AI nel tuo mondo, senza altre mod: combattono, tagliano alberi, ti seguono. */
public class AiHelper implements ClientModInitializer {
	private enum Job { COMBATTI, ALBERI, SEGUIMI, FERMO }

	private static final class Bot {
		final java.util.UUID owner;
		Job job;
		LivingEntity body;
		BlockPos log;
		int chop;
		int cooldown;

		Bot(java.util.UUID owner, Job job) {
			this.owner = owner;
			this.job = job;
		}
	}

	private static final String[] NAMES = { "Claude", "ChatGPT", "Gemini", "Copilot", "Grok", "DeepSeek", "Perplexity" };
	private static final Set<String> SLIM = Set.of("gemini", "copilot", "deepseek");
	private final Map<String, Bot> bots = new HashMap<>(); // usata solo dal thread del server

	@Override
	public void onInitializeClient() {
		ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
			var root = ClientCommands.literal("aiuto");

			for (String name : NAMES) {
				var ai = ClientCommands.literal(name.toLowerCase(Locale.ROOT));

				for (Job job : Job.values()) {
					String word = job == Job.FERMO ? "stop" : job.name().toLowerCase(Locale.ROOT);
					ai.then(ClientCommands.literal(word).executes(context -> {
						MinecraftServer server = Minecraft.getInstance().getSingleplayerServer();
						if (server == null) {
							context.getSource().sendFeedback(Component.literal("Funziona solo nel tuo mondo."));
							return 0;
						}
						var me = context.getSource().getPlayer().getUUID();
						server.execute(() -> start(server, me, name, job));
						context.getSource().sendFeedback(Component.literal(name + ": va bene!"));
						return 1;
					}));
				}

				root.then(ai);
			}

			dispatcher.register(root);
		});

		// ordini scritti in chat, es. "claude aiutami a combattere"
		ClientSendMessageEvents.ALLOW_CHAT.register(message -> !order(message));

		ServerTickEvents.END_SERVER_TICK.register(server -> bots.forEach((name, bot) -> think(server, name, bot)));
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> bots.clear());
	}

	/** true se il messaggio era un ordine: in quel caso non viene mandato in chat */
	private boolean order(String message) {
		Minecraft client = Minecraft.getInstance();
		MinecraftServer server = client.getSingleplayerServer();
		if (server == null || client.player == null) return false;

		String text = message.toLowerCase(Locale.ROOT).trim();

		for (String name : NAMES) {
			if (!text.startsWith(name.toLowerCase(Locale.ROOT) + " ")) continue;

			Job job;
			String answer;
			if (text.matches(".*\\b(stop|fermati|basta|aspetta).*")) {
				job = Job.FERMO;
				answer = "Ok, mi fermo.";
			} else if (text.matches(".*(combatt|attacc|difend|mostr|uccidi).*")) {
				job = Job.COMBATTI;
				answer = "Arrivo, combatto con te!";
			} else if (text.matches(".*(alber|legn|tagli|tronc).*")) {
				job = Job.ALBERI;
				answer = "Vado a tagliare gli alberi.";
			} else if (text.matches(".*(segui|vieni|qui).*")) {
				job = Job.SEGUIMI;
				answer = "Ti seguo!";
			} else {
				client.player.sendSystemMessage(Component.literal("<" + name
						+ "> Non ho capito. So combattere, tagliare alberi, seguirti e fermarmi."));
				return true;
			}

			var me = client.player.getUUID();
			server.execute(() -> start(server, me, name, job));
			client.player.sendSystemMessage(Component.literal("<" + name + "> " + answer));
			return true;
		}
		return false;
	}

	private void start(MinecraftServer server, java.util.UUID owner, String name, Job job) {
		ServerPlayer me = server.getPlayerList().getPlayer(owner);
		if (me == null) return;
		ServerLevel level = me.level();

		Bot bot = new Bot(owner, job);
		bot.body = find(level, name);

		if (bot.body == null) {
			String id = name.toLowerCase(Locale.ROOT);
			String skin = id.equals("perplexity") ? "" : ",profile:{texture:\"aiplayers:skin/" + id + "\",model:\""
					+ (SLIM.contains(id) ? "slim" : "wide") + "\"}";
			String command = String.format(Locale.ROOT,
					"summon minecraft:mannequin %.2f %.2f %.2f {CustomName:\"%s\",CustomNameVisible:1b,hide_description:1b%s}",
					me.getX() + 1, me.getY(), me.getZ() + 1, name, skin);
			server.getCommands().performPrefixedCommand(
					server.createCommandSourceStack().withLevel(level).withSuppressedOutput(), command);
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
		if (me == null || body == null || !body.isAlive() || bot.job == Job.FERMO) return;

		ServerLevel level = me.level();
		if (body.level() != level) return;
		if (bot.cooldown > 0) bot.cooldown--;

		if (bot.job == Job.COMBATTI) {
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
					target.hurtServer(level, level.damageSources().mobAttack(body), 6.0F);
					bot.cooldown = 12;
				}
			}
		} else if (bot.job == Job.ALBERI) {
			if (bot.log == null || !level.getBlockState(bot.log).is(BlockTags.LOGS)) {
				bot.chop = 0;
				bot.log = bot.cooldown == 0 ? nearestLog(level, body) : null;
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
			} else {
				face(body, x, z);
				if (bot.chop % 5 == 0) body.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT, true);
				if (++bot.chop >= 30) {
					level.destroyBlock(bot.log, true);
					bot.log = null;
				}
			}
		} else {
			follow(level, body, me);
		}
	}

	private static BlockPos nearestLog(ServerLevel level, LivingEntity body) {
		BlockPos feet = body.blockPosition();
		BlockPos found = null;
		double best = Double.MAX_VALUE;

		for (BlockPos pos : BlockPos.betweenClosed(feet.offset(-16, -1, -16), feet.offset(16, 5, 16))) {
			double d = pos.distSqr(feet);
			if (d < best && level.getBlockState(pos).is(BlockTags.LOGS)) {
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

	private static boolean solid(ServerLevel level, BlockPos pos) {
		return !level.getBlockState(pos).getCollisionShape(level, pos).isEmpty();
	}
}
