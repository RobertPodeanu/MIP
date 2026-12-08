package gamebench;

import java.awt.Graphics2D;

/** One game world. The two implementations run the same game logic with different allocation styles. */
interface World {
    void update(float dt);

    void draw(Graphics2D g);

    /** Short status line; built every frame, like a game HUD. */
    CharSequence hud();

    /** Live enemies + bullets + particles. Also printed at the end so the JIT cannot drop the work. */
    int objectCount();
}
