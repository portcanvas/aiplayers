package aiplayers;

import com.mojang.blaze3d.platform.InputConstants;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;

/** J apre Claude, K apre Gemini: funziona ovunque, anche nei server. */
public class AiKeys implements ClientModInitializer {
	@Override
	public void onInitializeClient() {
		KeyMapping claude = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.aiplayers.claude",
				InputConstants.Type.KEYBOARD, InputConstants.KEY_J, KeyMapping.Category.MISC));
		KeyMapping gemini = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.aiplayers.gemini",
				InputConstants.Type.KEYBOARD, InputConstants.KEY_K, KeyMapping.Category.MISC));

		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			while (claude.consumeClick()) {
				client.gui.setScreen(new AiScreen("claude", "Claude", "https://claude.ai/new"));
			}
			while (gemini.consumeClick()) {
				client.gui.setScreen(new AiScreen("gemini", "Gemini", "https://gemini.google.com/app"));
			}
		});
	}
}
