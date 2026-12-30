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
	private boolean openAsk;
	private boolean lowHealth;
	private boolean lowFood;
	private boolean lowTool;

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
												.then(ClientCommands.argument("direction", DoubleArgumentType.doubleArg())
														.executes(context -> spawn(context.getSource(), id,
																DoubleArgumentType.getDouble(context, "x"),
																DoubleArgumentType.getDouble(context, "y"),
																DoubleArgumentType.getDouble(context, "z"),
																(float) DoubleArgumentType.getDouble(context, "direction"))))))));
			}

			// /ai follow claude : ti cammina dietro (lo vedi solo tu, va bene su ogni server)
			var follow = ClientCommands.literal("follow");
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

			root.then(ClientCommands.literal("stay").executes(context -> {
				following.clear();
				context.getSource().sendFeedback(Component.literal("The AIs stop following."));
				return 1;
			}));

			// /ai ask how do I make a beacon? : copia domanda + la tua situazione e apre Claude
			root.then(ClientCommands.literal("ask").then(ClientCommands.argument("question",
					com.mojang.brigadier.arguments.StringArgumentType.greedyString()).executes(context -> {
				ask(com.mojang.brigadier.arguments.StringArgumentType.getString(context, "question"));
				context.getSource().sendFeedback(Component.literal("Question copied: click Claude's chat box, press Ctrl+V and Enter."));
				return 1;
			})));

			// /ai say claude ciao a tutti      : scrive in chat, lo vedono tutti
			// /ai paste claude                  : manda in chat la risposta che hai copiato dal pannello
			var say = ClientCommands.literal("say");
			var paste = ClientCommands.literal("paste");
			for (var entry : AIS.entrySet()) {
				String name = entry.getValue().name();
				say.then(ClientCommands.literal(entry.getKey()).then(ClientCommands.argument("message",
						com.mojang.brigadier.arguments.StringArgumentType.greedyString()).executes(context -> {
					chat(name, com.mojang.brigadier.arguments.StringArgumentType.getString(context, "message"));
					return 1;
				})));
				paste.then(ClientCommands.literal(entry.getKey()).executes(context -> {
					chat(name, Minecraft.getInstance().keyboardHandler.getClipboard());
					return 1;
				}));
			}
			root.then(say);
			root.then(paste);

			root.then(ClientCommands.literal("remove").executes(context -> {
				spawned.values().forEach(p -> context.getSource().getLevel().removeEntity(p.getId(), Entity.RemovalReason.DISCARDED));
				spawned.clear();
				following.clear();
				context.getSource().sendFeedback(Component.literal("AIs removed."));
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
		ClientTickEvents.END_CLIENT_TICK.register(this::assist);
	}

	/** nel tuo mondo (o da op con /ai online) esce come <Claude>; altrove il server mette anche il tuo nome */
	private static void chat(String name, String text) {
		var me = Minecraft.getInstance().player;
		if (me == null) return;

		// niente a capo o simboli che il server rifiuta
		String clean = text.replaceAll("\\s+", " ").replaceAll("[\\p{Cntrl}\u00a7]", "").trim();
		String prefix = "<" + name + "> ";
		var server = Minecraft.getInstance().getSingleplayerServer();
		// il testo dentro il comando tellraw: protegge \ e virgolette
		String quoted = (prefix + clean).replace("\\", "\\\\").replace("\"", "\\\"");
		String tellraw = "tellraw @a {text:\"" + quoted + "\"}";

		if (server != null) {
			server.execute(() -> server.getCommands().performPrefixedCommand(
					server.createCommandSourceStack().withSuppressedOutput(), tellraw));
			return;
		}
		if (AiHelper.onlineEnabled) {
			me.connection.sendCommand(tellraw);
			return;
		}
		int room = 256 - prefix.length();

		for (int i = 0; i < 3 && !clean.isEmpty(); i++) {
			int end = Math.min(room, clean.length());
			if (end < clean.length() && clean.lastIndexOf(' ', end) > 0) end = clean.lastIndexOf(' ', end);
			me.connection.sendChat(prefix + clean.substring(0, end));
			clean = clean.substring(end).trim();
		}
	}

	private void ask(String question) {
		Minecraft client = Minecraft.getInstance();
		var me = client.player;

		StringBuilder items = new StringBuilder();
		for (int i = 0; i < me.getInventory().getContainerSize(); i++) {
			var stack = me.getInventory().getItem(i);
			if (!stack.isEmpty()) items.append(stack.getCount()).append("x ").append(stack.getHoverName().getString()).append(", ");
		}

		client.keyboardHandler.setClipboard("I am playing Minecraft Java. " + question
				+ "\nMy status: health " + (int) me.getHealth() + "/20, food " + me.getFoodData().getFoodLevel()
				+ "/20, position " + me.blockPosition().getX() + " " + me.blockPosition().getY() + " " + me.blockPosition().getZ()
				+ ".\nInventory: " + (items.length() == 0 ? "empty" : items.toString()));

		openAsk = true; // si apre dopo che la chat si e' chiusa
	}

	/** apre il pannello dopo /ai chiedi e avvisa per vita, fame e attrezzo */
	private void assist(Minecraft client) {
		var me = client.player;
		if (me == null) return;

		if (openAsk) {
			openAsk = false;
			Ai ai = AIS.get("claude");
			client.gui.setScreen(new AiScreen("claude", ai.name(), ai.url()));
		}

		boolean health = me.getHealth() > 0 && me.getHealth() <= 6;
		boolean food = me.getFoodData().getFoodLevel() <= 6;
		var hand = me.getMainHandItem();
		boolean tool = hand.isDamageableItem() && hand.getMaxDamage() - hand.getDamageValue() <= 10;

		if (health && !lowHealth) warn(client, "Careful, your health is low!");
		if (food && !lowFood) warn(client, "Eat something, you are hungry.");
		if (tool && !lowTool) warn(client, "The tool in your hand is about to break.");

		lowHealth = health;
		lowFood = food;
		lowTool = tool;
	}

	private static void warn(Minecraft client, String text) {
		client.player.sendSystemMessage(Component.literal("<Claude> " + text));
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
		source.sendFeedback(Component.literal(ai.name() + " spawned. Right-click to open the menu."));

		// codice da mandare agli amici (clicca per copiarlo)
		String code = String.format(java.util.Locale.ROOT, "/ai %s %.1f %.1f %.1f %.0f", id, x, y, z, yaw);
		source.sendFeedback(Component.literal("[Click here to copy the code for your friends]")
				.withStyle(style -> style.withClickEvent(new ClickEvent.CopyToClipboard(code))));
		return 1;
	}
}
