package gamebench;

import java.awt.Canvas;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Toolkit;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.image.BufferStrategy;
import java.util.Locale;
import javax.swing.JFrame;
import javax.swing.SwingUtilities;

/** Optional Java2D window (--render), drawn actively from the game loop. Benchmarks run without it. */
final class GameWindow {
    private final JFrame frame = new JFrame("Game GC bench");
    private final Canvas canvas = new Canvas();
    private final BufferStrategy strategy;
    private final Font font = new Font(Font.MONOSPACED, Font.PLAIN, 14);
    private volatile boolean open = true;

    GameWindow(int width, int height) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            canvas.setPreferredSize(new Dimension(width, height));
            canvas.setIgnoreRepaint(true);
            frame.add(canvas);
            frame.pack();
            frame.setResizable(false);
            frame.setLocationRelativeTo(null);
            frame.setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
            frame.addWindowListener(new WindowAdapter() {
                @Override public void windowClosed(WindowEvent e) { open = false; }
            });
            frame.setVisible(true);
        });
        canvas.createBufferStrategy(2);
        strategy = canvas.getBufferStrategy();
    }

    boolean isOpen() { return open; }

    void present(World world, double lastFrameMs) {
        Graphics2D g = (Graphics2D) strategy.getDrawGraphics();
        try {
            g.setColor(Color.BLACK);
            g.fillRect(0, 0, canvas.getWidth(), canvas.getHeight());
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_SPEED);
            Graphics2D world2d = (Graphics2D) g.create();
            world2d.scale(canvas.getWidth() / (double) Params.WIDTH, canvas.getHeight() / (double) Params.HEIGHT);
            world.draw(world2d);
            world2d.dispose();
            g.setFont(font);
            g.setColor(Color.WHITE);
            g.drawString(world.hud().toString(), 10, 20);
            g.drawString(String.format(Locale.ROOT, "frame %.2f ms", lastFrameMs), 10, 38);
        } finally {
            g.dispose();
        }
        strategy.show();
        Toolkit.getDefaultToolkit().sync();
    }

    void close() {
        SwingUtilities.invokeLater(frame::dispose);
    }
}
