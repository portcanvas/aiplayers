package aiplayers;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.arguments.DoubleArgumentType;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.dimaskama.mcef.api.MCEFApi;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;

public class AiPlayersClient implements ClientModInitializer {
	private record Ai(String name, String url) { }

	private static final Map<String, Ai> AIS = new LinkedHashMap<>();
	static {
		add("claude", "Claude", "https://claude.ai/new");
		add("chatgpt", "ChatGPT", "https://chatgpt.com/");
		add("gemini", "Gemini", "https://gemini.google.com/app");
		add("copilot", "Copilot", "https://copilot.microsoft.com/");
		add("grok", "Grok", "https://grok.com/");
		add("perplexity", "Perplexity", "https://www.perplexity.ai/");
		add("deepseek", "DeepSeek", "https://chat.deepseek.com/");
	}

	private static void add(String id, String name, String url) {
		AIS.put(id, new Ai(name, url));
	}

	// Player finti presenti nel mondo (esistono solo sul tuo client)
	private final Map<String, RemotePlayer> spawned = new LinkedHashMap<>();
	private int nextId = -100000; // id negativi: non si scontrano con quelli del server
	private final java.util.Set<String> following = new java.util.HashSet<>();

	@Override
	public void onInitializeClient() {
		ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
			var root = ClientCommands.literal("ai");

			for (String id : AIS.keySet()) {
				root.then(ClientCommands.literal(id)
						// /ai claude : davanti a te
						.executes(context -> {
							var me = context.getSource().getPlayer();
							double rad = Math.toRadians(me.getYRot());
							return spawn(context.getSource(), id,
									me.getX() - Math.sin(rad) * 2, me.getY(), me.getZ() + Math.cos(rad) * 2,
									me.getYRot() + 180);
						})
						// /ai claude x y z direzione : codice ricevuto da un amico
						.then(ClientCommands.argument("x", DoubleArgumentType.doubleArg())
								.then(ClientCommands.argument("y", DoubleArgumentType.doubleArg())
										.then(ClientCommands.argument("z", DoubleArgumentType.doubleArg())
												.then(ClientCommands.argument("direzione", DoubleArgumentType.doubleArg())
														.executes(context -> spawn(context.getSource(), id,
																DoubleArgumentType.getDouble(context, "x"),
																DoubleArgumentType.getDouble(context, "y"),
																DoubleArgumentType.getDouble(context, "z"),
																(float) DoubleArgumentType.getDouble(context, "direzione"))))))));
			}

			// /ai seguimi claude : ti cammina dietro (lo vedi solo tu, va bene su ogni server)
			var follow = ClientCommands.literal("seguimi");
			for (String id : AIS.keySet()) {
				follow.then(ClientCommands.literal(id).executes(context -> {
					if (!spawned.containsKey(id)) {
						var me = context.getSource().getPlayer();
						spawn(context.getSource(), id, me.getX() + 1, me.getY(), me.getZ() + 1, me.getYRot());
					}
					following.add(id);
					return 1;
				}));
			}
			root.then(follow);

			root.then(ClientCommands.literal("fermo").executes(context -> {
				following.clear();
				context.getSource().sendFeedback(Component.literal("Le AI si fermano."));
				return 1;
			}));

			root.then(ClientCommands.literal("rimuovi").executes(context -> {
				spawned.values().forEach(p -> context.getSource().getLevel().removeEntity(p.getId(), Entity.RemovalReason.DISCARDED));
				spawned.clear();
				following.clear();
				context.getSource().sendFeedback(Component.literal("AI rimosse."));
				return 1;
			}));

			dispatcher.register(root);
		});

		// Tasto destro: apre il sito ufficiale dell'AI. FAIL = nessun pacchetto al server.
		UseEntityCallback.EVENT.register((player, level, hand, entity, hit) -> {
			if (!level.isClientSide()) return InteractionResult.PASS;

			for (var entry : spawned.entrySet()) {
				if (entry.getValue() == entity) {
					if (hand == InteractionHand.MAIN_HAND) {
						Ai ai = AIS.get(entry.getKey());
						Minecraft.getInstance().gui.setScreen(new AiScreen(entry.getKey(), ai.name(), ai.url()));
					}
					return InteractionResult.FAIL;
				}
			}
			return InteractionResult.PASS;
		});

		// Tasto sinistro: ignorato, per non mandare attacchi al server
		AttackEntityCallback.EVENT.register((player, level, hand, entity, hit) ->
				level.isClientSide() && spawned.containsValue(entity) ? InteractionResult.FAIL : InteractionResult.PASS);

		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
			spawned.clear();
			following.clear();
		});

		ClientTickEvents.END_CLIENT_TICK.register(this::follow);
	}

	private void follow(Minecraft client) {
		if (client.player == null || client.level == null) return;

		for (String id : following) {
			RemotePlayer fake = spawned.get(id);
			if (fake == null || fake.level() != client.level) continue;

			double dx = client.player.getX() - fake.getX();
			double dy = client.player.getY() - fake.getY();
			double dz = client.player.getZ() - fake.getZ();
			double length = Math.hypot(dx, dz);

			float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
			fake.setYRot(yaw);
			fake.setYHeadRot(yaw);
			fake.setYBodyRot(yaw);

			if (length > 24) {
				fake.setPos(client.player.getX(), client.player.getY(), client.player.getZ());
			} else if (length > 2.5) {
				double step = Math.min(0.28, length - 2.5);
				fake.setPos(fake.getX() + dx / length * step,
						fake.getY() + Math.max(-0.4, Math.min(0.4, dy)),
						fake.getZ() + dz / length * step);
			}
		}
	}

	private int spawn(FabricClientCommandSource source, String id, double x, double y, double z, float yaw) {
		var level = source.getLevel();
		Ai ai = AIS.get(id);

		RemotePlayer old = spawned.remove(id);
		if (old != null) level.removeEntity(old.getId(), Entity.RemovalReason.DISCARDED);

		UUID uuid = UUID.nameUUIDFromBytes(("aiplayers:" + id).getBytes(StandardCharsets.UTF_8));
		RemotePlayer fake = new AiPlayer(level, new GameProfile(uuid, ai.name()), id);
		MCEFApi.initialize(); // prepara il browser in anticipo
		fake.setId(nextId--);

		fake.snapTo(x, y, z, yaw, 0);
		fake.setYHeadRot(yaw);
		fake.setYBodyRot(yaw);

		level.addEntity(fake);
		spawned.put(id, fake);
		source.sendFeedback(Component.literal(ai.name() + " spawnato. Tasto destro per aprire il menu."));

		// codice da mandare agli amici (clicca per copiarlo)
		String code = String.format(java.util.Locale.ROOT, "/ai %s %.1f %.1f %.1f %.0f", id, x, y, z, yaw);
		source.sendFeedback(Component.literal("[Clicca qui per copiare il codice per gli amici]")
				.withStyle(style -> style.withClickEvent(new ClickEvent.CopyToClipboard(code))));
		return 1;
	}
}
