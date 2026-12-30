package aiplayers;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.dimaskama.mcef.api.MCEFApi;
import net.dimaskama.mcef.api.MCEFBrowser;
import net.minecraft.client.CameraType;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.state.gui.BlitRenderState;
import net.minecraft.network.chat.Component;
import org.joml.Matrix3x2f;

/** Pannello inclinato "nel mondo" con dentro il sito vero dell'AI. */
public class AiScreen extends Screen {
	private static final int WEB_W = 1152;
	private static final int WEB_H = 720;
	private static final int STRIPS = 80;
	private static final double BASE_ANGLE = -0.35; // inclinazione in radianti

	// stato dell'animazione 3D
	private double angle = BASE_ANGLE;
	private double centerX;
	private double centerY;
	private double open;
	private long openedAt;
	private double cursorX;
	// restano uguali anche quando chiudi e riapri
	private static double zoom = 1.0;
	private static boolean flat;
	private CameraType oldCamera; // la visuale che avevi prima di aprire

	// un browser per ogni AI: la chat resta aperta quando chiudi il menu
	private static final Map<String, MCEFBrowser> BROWSERS = new HashMap<>();

	private final String id;
	private final String name;
	private final String url;
	private MCEFBrowser browser;
	private static boolean geminiFixed;
	private int ticks;

	public AiScreen(String id, String name, String url) {
		super(Component.literal(name));
		this.id = id;
		this.name = name;
		this.url = url;
	}

	@Override
	protected void init() {
		// senza questo Minecraft non invia le lettere scritte
		minecraft.textInputManager().startTextInput(this);

		// ti vedi da dietro, con il pannello che fluttua accanto a te
		if (oldCamera == null) {
			oldCamera = minecraft.options.getCameraType();
			minecraft.options.setCameraType(CameraType.THIRD_PERSON_BACK);
		}
		attachBrowser();
		openedAt = System.nanoTime();
		cursorX = width / 2.0;
		animate();
	}

	/** il pannello si apre, galleggia e si gira seguendo il mouse */
	private void animate() {
		double t = (System.nanoTime() - openedAt) / 1.0e9;
		double k = Math.min(1.0, t / 0.25);
		open = 1.0 - Math.pow(1.0 - k, 3);

		double target = flat ? 0.0 : BASE_ANGLE + (cursorX / width - 0.5) * 0.3;
		angle += (target - angle) * 0.08;

		centerX = width * (flat ? 0.5 : 0.73); // a destra del personaggio
		centerY = height / 2.0 + Math.sin(t * 1.6) * 3.0;
	}

	@Override
	public void tick() {
		super.tick();
		attachBrowser();

		// Gemini: presentati come Chrome normale, poi ricarica (una volta sola)
		if (browser != null && id.equals("gemini") && !geminiFixed && ++ticks == 20) {
			geminiFixed = true;
			asChrome();
		}
	}

	private void attachBrowser() {
		if (browser != null) return;
		browser = BROWSERS.get(id);

		if (browser == null) {
			CompletableFuture<MCEFApi> future = MCEFApi.getInstanceFuture();
			if (!future.isDone() || future.isCompletedExceptionally()) return;
			browser = future.join().createBrowser(url, false);
			browser.resize(WEB_W, WEB_H);
			BROWSERS.put(id, browser);
		}
		browser.setFocus(true);
	}

	// ---- geometria del pannello ----
	private double panelW() {
		return Math.min(width * (flat ? 0.75 : 0.46), height * 0.72 * WEB_W / WEB_H) * zoom * (0.6 + 0.4 * open);
	}

	private double panelH() {
		return panelW() * WEB_H / WEB_W;
	}

	private double distance() {
		return width * 1.6;
	}

	/** da coordinate dello schermo a coordinate del sito (puo' uscire dai bordi) */
	private double[] toWeb(double mx, double my) {
		double d = distance();
		double dx = mx - centerX;
		double u = dx * d / (Math.cos(angle) * d - dx * Math.sin(angle));
		double s = d / (d + u * Math.sin(angle));
		double v = (my - centerY) / s;
		return new double[] { (u / panelW() + 0.5) * WEB_W, (v / panelH() + 0.5) * WEB_H };
	}

	private static boolean inside(double[] p) {
		return p[0] >= 0 && p[0] < WEB_W && p[1] >= 0 && p[1] < WEB_H;
	}

	// niente sfondo scuro: si vede il mondo dietro
	@Override
	public void extractBackground(GuiGraphicsExtractor graphics) {
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics) {
		animate();
		GpuTextureView view = browser == null ? null : browser.getTextureView();
		double w = panelW();
		double h = panelH();

		int color = accent();

		// ombra, alone colorato, spessore e cornice: dal piu' lontano al piu' vicino
		strips(graphics, w + 8, h + 8, null, 0x55000000, 14, 16);
		strips(graphics, w + 24, h + 24, null, 0x18000000 | color, 0, 0);
		strips(graphics, w + 16, h + 16, null, 0x40000000 | color, 0, 0);
		for (int i = 6; i >= 1; i--) {
			strips(graphics, w + 8, h + 8, null, 0xFF141414, i, i);
		}
		strips(graphics, w + 8, h + 8, null, 0xFF000000 | color, 0, 0);
		strips(graphics, w + 2, h + 2, null, 0xFF202020, 0, 0);

		if (view != null) {
			strips(graphics, w, h, view, 0, 0, 0);
			graphics.requestCursor(browser.getCursorType());
		} else {
			graphics.centeredText(font, status(), (int) centerX, (int) centerY - 4, 0xFFFFFFFF);
		}

		// barra del titolo sopra il pannello
		strips(graphics, w * 0.4, 18, null, 0xE0101010, 0, -(h / 2.0 + 22));
		strips(graphics, w * 0.4, 2, null, 0xFF000000 | color, 0, -(h / 2.0 + 13));
		graphics.centeredText(font, name, (int) centerX, (int) (centerY - h / 2.0) - 26, 0xFFFFFFFF);
		graphics.centeredText(font, "Esc chiudi   F5 ricarica   F6/F7 dimensione   F8 dritto/3D",
				width / 2, 6, 0xFFCCCCCC);
	}

	private int accent() {
		return switch (id) {
			case "claude" -> 0xD97757;
			case "chatgpt" -> 0x10A37F;
			case "gemini" -> 0x4285F4;
			case "copilot" -> 0x9B5DE5;
			case "perplexity" -> 0x20B8CD;
			case "deepseek" -> 0x4D6BFE;
			default -> 0xBBBBBB;
		};
	}

	/** disegna un rettangolo (o il sito) a strisce verticali per dare la prospettiva */
	private void strips(GuiGraphicsExtractor graphics, double w, double h, GpuTextureView view, int color,
			double offsetX, double offsetY) {
		double d = distance();

		for (int i = 0; i < STRIPS; i++) {
			double a = -w / 2 + w * i / STRIPS;
			double b = -w / 2 + w * (i + 1) / STRIPS;
			double x0 = centerX + a * Math.cos(angle) * d / (d + a * Math.sin(angle));
			double x1 = centerX + b * Math.cos(angle) * d / (d + b * Math.sin(angle));
			double s = d / (d + (a + b) / 2 * Math.sin(angle));
			float x = (float) (x0 + offsetX);
			float y = (float) (centerY + (offsetY - h / 2) * s);
			// ogni striscia copre un pelo la successiva, cosi' non restano righe tra una e l'altra
			// (solo per i colori pieni: sui trasparenti si vedrebbe il doppio)
			boolean solidStrip = view != null || (color >>> 24) == 0xFF;
			double extra = solidStrip && i < STRIPS - 1 ? 1.0 : 0.0;
			float sx = (float) ((x1 - x0 + extra) / 100);
			float u1 = (float) ((i + 1 + extra / (x1 - x0)) / STRIPS);
			float sy = (float) (h * s / 100);

			if (view == null) {
				graphics.pose().pushMatrix();
				graphics.pose().translate(x, y);
				graphics.pose().scale(sx, sy);
				graphics.fill(0, 0, 100, 100, color);
				graphics.pose().popMatrix();
			} else {
				graphics.guiRenderState.addGuiElement(new BlitRenderState(
						GuiPipeline.TEXTURED,
						TextureSetup.singleTexture(view, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR)),
						new Matrix3x2f(graphics.pose()).translate(x, y).scale(sx, sy),
						0, 0, 100, 100,
						(float) i / STRIPS, Math.min(1.0F, u1),
						0.0F, 1.0F,
						0xFFFFFFFF,
						graphics.scissorStack.peek()));
			}
		}
	}

	private static String status() {
		MCEFApi.Initialization init = MCEFApi.initialize();
		if (init.getFuture().isCompletedExceptionally()) return "Il browser non e' partito: guarda i Logs";
		float p = init.getPercentage();
		return "Preparo il browser... " + init.getStage() + (p >= 0 ? " " + (int) p + "%" : "");
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	@Override
	public boolean isInputCaptured() {
		return true;
	}

	@Override
	public void removed() {
		minecraft.textInputManager().stopTextInput(this);
		if (browser != null) browser.setFocus(false);
		if (oldCamera != null) {
			minecraft.options.setCameraType(oldCamera);
			oldCamera = null;
		}
	}

	// ---- mouse e tastiera vanno al sito ----
	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubled) {
		double[] p = toWeb(event.x(), event.y());
		if (browser != null && inside(p)) {
			minecraft.textInputManager().startTextInput(this);
			browser.setFocus(true);
			browser.onMouseClicked(new MouseButtonEvent(p[0], p[1], event.buttonInfo()), doubled);
		}
		return true;
	}

	@Override
	public boolean mouseReleased(MouseButtonEvent event) {
		double[] p = toWeb(event.x(), event.y());
		if (browser != null) {
			browser.onMouseReleased(new MouseButtonEvent(p[0], p[1], event.buttonInfo()));
		}
		return true;
	}

	@Override
	public void mouseMoved(double x, double y) {
		cursorX = x;
		double[] p = toWeb(x, y);
		if (browser != null) browser.onMouseMoved((int) p[0], (int) p[1]);
	}

	@Override
	public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
		double[] p = toWeb(x, y);
		if (browser != null && inside(p)) browser.onMouseScrolled((int) p[0], (int) p[1], vertical);
		return true;
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		if (event.isEscape()) {
			minecraft.gui.setScreen(null);
		} else if (event.key() == InputConstants.KEY_F6) {
			zoom = Math.max(0.6, zoom - 0.1);
		} else if (event.key() == InputConstants.KEY_F7) {
			zoom = Math.min(1.4, zoom + 0.1);
		} else if (event.key() == InputConstants.KEY_F8) {
			flat = !flat;
		} else if (browser != null && event.key() == InputConstants.KEY_F5) {
			reload();
		} else if (browser != null && !edit(event)) {
			browser.onKeyPressed(event);
		}
		return true;
	}

	/** cancellare e selezionare tutto: fatti direttamente nella pagina */
	private boolean edit(KeyEvent event) {
		String command;
		if (event.key() == InputConstants.KEY_BACKSPACE) {
			command = "delete";
		} else if (event.key() == InputConstants.KEY_DELETE) {
			command = "forwardDelete";
		} else if (event.key() == InputConstants.KEY_V && event.hasControlDown()) {
			// incolla: il testo va scritto nella pagina con i caratteri "protetti"
			StringBuilder text = new StringBuilder();
			for (char c : minecraft.keyboardHandler.getClipboard().toCharArray()) {
				text.append(String.format("\\u%04x", (int) c));
			}
			runScript("document.execCommand('insertText', false, '" + text + "')");
			return true;
		} else if (event.key() == InputConstants.KEY_A && event.hasControlDown()) {
			command = "selectAll";
		} else {
			return false;
		}
		runScript("document.execCommand('" + command + "')");
		return true;
	}

	// chiamata "indiretta": cosi' non serve la libreria del browser per compilare
	private void runScript(String code) {
		try {
			var method = browser.getClass().getMethod("executeJavaScript", String.class, String.class, int.class);
			method.setAccessible(true);
			method.invoke(browser, code, url, 0);
		} catch (ReflectiveOperationException e) {
			e.printStackTrace();
		}
	}

	private void asChrome() {
		try {
			var get = browser.getClass().getMethod("getDevToolsClient");
			get.setAccessible(true);
			Object devTools = get.invoke(browser);
			var run = devTools.getClass().getMethod("executeDevToolsMethod", String.class, String.class);
			run.setAccessible(true);
			String agent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/146.0.0.0 Safari/537.36";
			var done = (CompletableFuture<?>) run.invoke(devTools, "Emulation.setUserAgentOverride",
					"{\"userAgent\":\"" + agent + "\"}");
			done.thenRun(() -> minecraft.execute(this::reload));
		} catch (ReflectiveOperationException e) {
			e.printStackTrace();
		}
	}

	// F5: ricarica la pagina
	private void reload() {
		try {
			var method = browser.getClass().getMethod("reload");
			method.setAccessible(true);
			method.invoke(browser);
		} catch (ReflectiveOperationException e) {
			e.printStackTrace();
		}
	}

	@Override
	public boolean keyReleased(KeyEvent event) {
		if (browser != null) browser.onKeyReleased(event);
		return true;
	}

	@Override
	public boolean charTyped(CharacterEvent event) {
		if (browser != null) browser.onCharTyped(event);
		return true;
	}
}
