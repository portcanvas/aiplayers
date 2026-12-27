package aiplayers;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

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
	private static final double ANGLE = -0.35; // inclinazione in radianti

	// un browser per ogni AI: la chat resta aperta quando chiudi il menu
	private static final Map<String, MCEFBrowser> BROWSERS = new HashMap<>();

	private final String id;
	private final String name;
	private final String url;
	private MCEFBrowser browser;

	public AiScreen(String id, String name, String url) {
		super(Component.literal(name));
		this.id = id;
		this.name = name;
		this.url = url;
	}

	@Override
	protected void init() {
		attachBrowser();
	}

	@Override
	public void tick() {
		super.tick();
		attachBrowser();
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
		return Math.min(width * 0.62, height * 0.72 * WEB_W / WEB_H);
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
		double dx = mx - width / 2.0;
		double u = dx * d / (Math.cos(ANGLE) * d - dx * Math.sin(ANGLE));
		double s = d / (d + u * Math.sin(ANGLE));
		double v = (my - height / 2.0) / s;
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

		graphics.centeredText(font, name + "  -  Esc per chiudere", width / 2, (int) (height / 2.0 - h / 2.0) - 22, 0xFFFFFFFF);
	}

	/** disegna il pannello a strisce verticali per dare la prospettiva */
	private void strips(GuiGraphicsExtractor graphics, double w, double h, GpuTextureView view) {
		double d = distance();

		for (int i = 0; i < STRIPS; i++) {
			double a = -w / 2 + w * i / STRIPS;
			double b = -w / 2 + w * (i + 1) / STRIPS;
			double x0 = width / 2.0 + a * Math.cos(ANGLE) * d / (d + a * Math.sin(ANGLE));
			double x1 = width / 2.0 + b * Math.cos(ANGLE) * d / (d + b * Math.sin(ANGLE));
			double s = d / (d + (a + b) / 2 * Math.sin(ANGLE));
			float x = (float) x0;
			float y = (float) (height / 2.0 - h / 2 * s);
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
		if (browser != null) browser.setFocus(false);
	}

	// ---- mouse e tastiera vanno al sito ----
	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubled) {
		double[] p = toWeb(event.x(), event.y());
		if (browser != null && inside(p)) {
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
		} else if (browser != null) {
			browser.onKeyPressed(event);
		}
		return true;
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
