package pl.murarz;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.Defines;
import net.minecraft.client.gl.Framebuffer;
import net.minecraft.client.gl.ShaderProgram;
import net.minecraft.client.gl.ShaderProgramKey;
import net.minecraft.client.gl.SimpleFramebuffer;
import net.minecraft.client.render.*;
import net.minecraft.util.Identifier;
import org.joml.Matrix4f;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.narration.NarrationMessageBuilder;
import net.minecraft.client.gui.widget.PressableWidget;
import net.minecraft.text.Text;

import java.util.function.Supplier;

/** "Liquid glass": gładkie zaokrąglenia rysowane w prawdziwych pikselach ekranu. */
public class Glass {
    public static void round(DrawContext c, int x, int y, int w, int h, int r, int color) {
        float s = (float) MinecraftClient.getInstance().getWindow().getScaleFactor();
        c.getMatrices().push();
        c.getMatrices().scale(1 / s, 1 / s, 1);
        int X = Math.round(x * s), Y = Math.round(y * s), W = Math.round(w * s), H = Math.round(h * s);
        int R = Math.min(Math.round(r * s), Math.min(W, H) / 2);
        c.fill(X, Y + R, X + W, Y + H - R, color);
        for (int i = 0; i < R; i++) {
            double d = R - i - 0.5;
            double inset = R - Math.sqrt(R * R - d * d);
            int in = (int) Math.ceil(inset);
            int edge = ((int) ((color >>> 24) * (in - inset)) << 24) | (color & 0xFFFFFF);
            for (int yy : new int[]{Y + i, Y + H - 1 - i}) {
                c.fill(X + in, yy, X + W - in, yy + 1, color);
                if (in > 0) {
                    c.fill(X + in - 1, yy, X + in, yy + 1, edge);
                    c.fill(X + W - in, yy, X + W - in + 1, yy + 1, edge);
                }
            }
        }
        c.getMatrices().pop();
    }

    private static final ShaderProgramKey SHADER = new ShaderProgramKey(
            Identifier.of("murarz", "core/glass"), VertexFormats.POSITION, Defines.EMPTY);
    private static SimpleFramebuffer copy;

    /** Kopiuje to, co jest pod spodem, i rysuje szkło z załamaniem. false = shader nie działa. */
    public static boolean liquid(DrawContext c, int x, int y, int w, int h, int r, float hover) {
        MinecraftClient mc = MinecraftClient.getInstance();
        c.draw();
        Framebuffer main = mc.getFramebuffer();
        int fw = main.textureWidth, fh = main.textureHeight;
        if (copy == null) copy = new SimpleFramebuffer(fw, fh, false);
        else if (copy.textureWidth != fw || copy.textureHeight != fh) copy.resize(fw, fh);
        copy.setTexFilter(9729);
        GlStateManager._glBindFramebuffer(36008, main.fbo);
        GlStateManager._glBindFramebuffer(36009, copy.fbo);
        GlStateManager._glBlitFrameBuffer(0, 0, fw, fh, 0, 0, fw, fh, 16384, 9728);
        main.beginWrite(false);

        ShaderProgram program = RenderSystem.setShader(SHADER);
        if (program == null) return false;
        float s = (float) mc.getWindow().getScaleFactor();
        RenderSystem.setShaderTexture(0, copy.getColorAttachment());
        program.getUniform("Rect").set(x * s, fh - (y + h) * s, w * s, h * s);
        program.getUniform("Params").set(r * s, hover, 5 * s, 0f);
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.disableDepthTest();
        Matrix4f m = c.getMatrices().peek().getPositionMatrix();
        BufferBuilder b = Tessellator.getInstance().begin(VertexFormat.DrawMode.QUADS, VertexFormats.POSITION);
        int e = 14;
        b.vertex(m, x - e, y - e, 0);
        b.vertex(m, x - e, y + h + e, 0);
        b.vertex(m, x + w + e, y + h + e, 0);
        b.vertex(m, x + w + e, y - e, 0);
        BufferRenderer.drawWithGlobalProgram(b.end());
        RenderSystem.enableDepthTest();
        RenderSystem.disableBlend();
        return true;
    }

    public static void panel(DrawContext c, int x, int y, int w, int h) {
        if (liquid(c, x, y, w, h, 16, 0)) return;
        round(c, x + 2, y + 4, w, h, 12, 0x30000000);       // cień
        round(c, x - 1, y - 1, w + 2, h + 2, 13, 0x55FFFFFF); // jasna krawędź
        round(c, x, y, w, h, 12, 0x70304560);                // szkło
        c.fillGradient(x + 8, y + 2, x + w - 8, y + Math.min(h / 2, 30), 0x30FFFFFF, 0x00FFFFFF);
    }

    public static class Button extends PressableWidget {
        private final Runnable action;
        private final Supplier<String> label;
        private float hover;

        public Button(int x, int y, int w, int h, Supplier<String> label, Runnable action) {
            super(x, y, w, h, Text.empty());
            this.label = label;
            this.action = action;
        }

        @Override public void onPress() { action.run(); }

        @Override
        protected void renderWidget(DrawContext c, int mx, int my, float delta) {
            hover += ((isHovered() ? 1 : 0) - hover) * Math.min(1, delta * 0.5f);
            int sink = Math.round(hover); // efekt zapadania
            if (!liquid(c, getX(), getY() + sink, getWidth(), getHeight(), getHeight() / 2, hover)) {
            round(c, getX(), getY() + 2 - sink, getWidth(), getHeight(), 9, 0x40000000);
            int alpha = 0x38 + (int) (hover * 0x38);
            round(c, getX(), getY() + sink, getWidth(), getHeight(), 9, (alpha << 24) | 0xE8F4FF);
            }
            c.drawCenteredTextWithShadow(MinecraftClient.getInstance().textRenderer, label.get(),
                    getX() + getWidth() / 2, getY() + (getHeight() - 8) / 2 + sink, 0xFFFFFFFF);
        }

        @Override protected void appendClickableNarrations(NarrationMessageBuilder b) { }
    }
}
