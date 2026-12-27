package aiplayers;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import com.mojang.authlib.GameProfile;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.dimaskama.mcef.api.MCEFApi;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.RemotePlayer;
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

	@Override
	public void onInitializeClient() {
		ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
			var root = ClientCommands.literal("ai");

			for (String id : AIS.keySet()) {
				root.then(ClientCommands.literal(id).executes(context -> spawn(context.getSource(), id)));
			}

			root.then(ClientCommands.literal("rimuovi").executes(context -> {
				spawned.values().forEach(p -> context.getSource().getLevel().removeEntity(p.getId(), Entity.RemovalReason.DISCARDED));
				spawned.clear();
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

		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> spawned.clear());
	}

	private int spawn(FabricClientCommandSource source, String id) {
		var level = source.getLevel();
		var me = source.getPlayer();
		Ai ai = AIS.get(id);

		RemotePlayer old = spawned.remove(id);
		if (old != null) level.removeEntity(old.getId(), Entity.RemovalReason.DISCARDED);

		UUID uuid = UUID.nameUUIDFromBytes(("aiplayers:" + id).getBytes(StandardCharsets.UTF_8));
		RemotePlayer fake = new AiPlayer(level, new GameProfile(uuid, ai.name()), id);
		MCEFApi.initialize(); // prepara il browser in anticipo
		fake.setId(nextId--);

		// 2 blocchi davanti a te, girato verso di te
		double rad = Math.toRadians(me.getYRot());
		double x = me.getX() - Math.sin(rad) * 2;
		double z = me.getZ() + Math.cos(rad) * 2;
		float yaw = me.getYRot() + 180;
		fake.snapTo(x, me.getY(), z, yaw, 0);
		fake.setYHeadRot(yaw);
		fake.setYBodyRot(yaw);

		level.addEntity(fake);
		spawned.put(id, fake);
		source.sendFeedback(Component.literal(ai.name() + " spawnato. Tasto destro per aprire il menu."));
		return 1;
	}
}
