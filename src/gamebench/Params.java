package gamebench;

/** Game constants shared by both allocation styles, so they simulate the same game. */
final class Params {
    private Params() {}

    static final float DT = 1f / 60f;              // fixed time step: every run simulates identical frames

    static final int WIDTH = 1920;
    static final int HEIGHT = 1080;
    static final int CELL = 32;                    // spatial grid cell size
    static final int COLS = (WIDTH + CELL - 1) / CELL;
    static final int ROWS = (HEIGHT + CELL - 1) / CELL;

    static final float ENEMY_RADIUS = 6f;
    static final float ENEMY_SPEED = 60f;
    static final float SEPARATION_RADIUS = 16f;
    static final float SEPARATION_STRENGTH = 900f;
    static final int ENEMY_HP = 3;

    static final float PLAYER_ORBIT = 200f;
    static final float PLAYER_RADIUS = 12f;
    static final int PLAYER_BULLETS_PER_FRAME = 40;
    static final float PLAYER_BULLET_SPEED = 400f;
    static final float ENEMY_BULLET_SPEED = 150f;
    static final float BULLET_LIFE = 2.5f;
    static final int MAX_BULLETS = 60_000;

    static final int PARTICLES_PER_HIT = 4;
    static final int PARTICLES_PER_DEATH = 20;
    static final float PARTICLE_DRAG = 0.96f;
    static final int MAX_PARTICLES = 60_000;

    static int cellX(float x) { return Math.min(COLS - 1, Math.max(0, (int) (x / CELL))); }
    static int cellY(float y) { return Math.min(ROWS - 1, Math.max(0, (int) (y / CELL))); }
}
