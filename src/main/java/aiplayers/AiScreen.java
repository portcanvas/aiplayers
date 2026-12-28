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
	private static final int STRIPS = 200;
	private static final double BASE_ANGLE = -0.35; // inclinazione in radianti

	// stato dell'animazione 3D
	private double angle = BASE_ANGLE;
	private double centerX;
	private double centerY;
	private double open;
	private long openedAt;
	private double cursorX;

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

		double target = BASE_ANGLE + (cursorX / width - 0.5) * 0.3;
		angle += (target - angle) * 0.08;

		centerX = width * 0.56;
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
		return Math.min(width * 0.62, height * 0.72 * WEB_W / WEB_H) * (0.6 + 0.4 * open);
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

		strips(graphics, w + 8, h + 8, null); // cornice

		if (view != null) {
			strips(graphics, w, h, view);
			graphics.requestCursor(browser.getCursorType());
		} else {
			graphics.centeredText(font, status(), width / 2, height / 2 - 4, 0xFFFFFFFF);
		}

		graphics.centeredText(font, name + "  -  Esc per chiudere", (int) centerX, (int) (centerY - h / 2.0) - 22, 0xFFFFFFFF);
	}

	/** disegna il pannello a strisce verticali per dare la prospettiva */
	private void strips(GuiGraphicsExtractor graphics, double w, double h, GpuTextureView view) {
		double d = distance();

		for (int i = 0; i < STRIPS; i++) {
			double a = -w / 2 + w * i / STRIPS;
			double b = -w / 2 + w * (i + 1) / STRIPS;
			double x0 = centerX + a * Math.cos(angle) * d / (d + a * Math.sin(angle));
			double x1 = centerX + b * Math.cos(angle) * d / (d + b * Math.sin(angle));
			double s = d / (d + (a + b) / 2 * Math.sin(angle));
			float x = (float) x0;
			float y = (float) (centerY - h / 2 * s);
			float sx = (float) ((x1 - x0) / 100);
			float sy = (float) (h * s / 100);

			if (view == null) {
				graphics.pose().pushMatrix();
				graphics.pose().translate(x, y);
				graphics.pose().scale(sx, sy);
				graphics.fill(0, 0, 100, 100, 0xFF2B2B2B);
				graphics.pose().popMatrix();
			} else {
				graphics.guiRenderState.addGuiElement(new BlitRenderState(
						GuiPipeline.TEXTURED,
						TextureSetup.singleTexture(view, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR)),
						new Matrix3x2f(graphics.pose()).translate(x, y).scale(sx, sy),
						0, 0, 100, 100,
						(float) i / STRIPS, (float) (i + 1) / STRIPS,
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
