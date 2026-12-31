package aiplayers;

import java.util.Set;

import com.mojang.authlib.GameProfile;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.core.ClientAsset;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.PlayerModelPart;
import net.minecraft.world.entity.player.PlayerModelType;
import net.minecraft.world.entity.player.PlayerSkin;

public class AiPlayer extends RemotePlayer {
	private static final Set<String> WITH_SKIN = Set.of("claude", "chatgpt", "gemini", "copilot", "deepseek", "grok", "perplexity");
	private static final Set<String> SLIM = Set.of("gemini", "copilot", "deepseek");

	private final PlayerSkin skin;

	public AiPlayer(ClientLevel level, GameProfile profile, String id) {
		super(level, profile);

		if (WITH_SKIN.contains(id)) {
			Identifier texture = Identifier.fromNamespaceAndPath("aiplayers", "textures/skin/" + id + ".png");
			skin = new PlayerSkin(new ClientAsset.ResourceTexture(texture, texture), null, null,
					SLIM.contains(id) ? PlayerModelType.SLIM : PlayerModelType.WIDE, false);
		} else {
			skin = null;
		}
	}

	@Override
	public PlayerSkin getSkin() {
		return skin != null ? skin : super.getSkin();
	}

	// mostra anche il secondo strato della skin (cappello, giacca, maniche)
	@Override
	public boolean isModelPartShown(PlayerModelPart part) {
		return true;
	}
}
