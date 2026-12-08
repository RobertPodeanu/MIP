package gamebench;

import static gamebench.Params.*;

import java.awt.Color;
import java.awt.Graphics2D;
import java.util.Arrays;
import java.util.SplittableRandom;

/**
 * "GC-friendly" allocation style: the same game as {@link NaiveWorld}, but every object is
 * allocated once at start-up and reused. Mutable float fields instead of vectors, fixed-size
 * pools with swap-remove, an array-based spatial grid, and a reused HUD buffer.
 * In steady state update() allocates nothing.
 */
final class PooledWorld implements World {

    static final class Enemy { float x, y, vx, vy, tx, ty, cooldown; int hp; boolean dead; }
    static final class Bullet { float x, y, vx, vy, life; boolean fromPlayer; }
    static final class Particle { float x, y, vx, vy, life; }
    static final class Hit { Enemy target; float x, y; }

    private static final Color PARTICLE_COLOR = new Color(200, 200, 200, 140);
    private static final Color ENEMY_COLOR = new Color(220, 60, 60);

    private final SplittableRandom rng;
    private final Enemy[] enemies;
    private final Bullet[] bullets = new Bullet[MAX_BULLETS];
    private final Particle[] particles = new Particle[MAX_PARTICLES];
    private final Hit[] hits = new Hit[MAX_BULLETS];
    private final Enemy[] deaths;
    private final float[] deathX, deathY;
    private int bulletCount, particleCount, hitCount, deathCount;

    // Spatial grid as linked lists in arrays: cellHead[cell] -> first enemy index, next[i] -> following one.
    private final int[] cellHead = new int[COLS * ROWS];
    private final int[] next;

    private float px = WIDTH / 2f, py = HEIGHT / 2f, time, spiral;
    private int playerDamage;
    private final StringBuilder hud = new StringBuilder(128);

    PooledWorld(int enemyCount, long seed) {
        rng = new SplittableRandom(seed);
        enemies = new Enemy[enemyCount];
        deaths = new Enemy[enemyCount];
        deathX = new float[enemyCount];
        deathY = new float[enemyCount];
        next = new int[enemyCount];
        for (int i = 0; i < enemyCount; i++) {
            Enemy e = enemies[i] = new Enemy();
            e.x = (float) rng.nextDouble(WIDTH);
            e.y = (float) rng.nextDouble(HEIGHT);
            e.tx = (float) rng.nextDouble(WIDTH);
            e.ty = (float) rng.nextDouble(HEIGHT);
            e.hp = ENEMY_HP;
            e.cooldown = (float) rng.nextDouble(0, 3);
        }
        for (int i = 0; i < MAX_BULLETS; i++) { bullets[i] = new Bullet(); hits[i] = new Hit(); }
        for (int i = 0; i < MAX_PARTICLES; i++) particles[i] = new Particle();
    }

    @Override
    public void update(float dt) {
        time += dt;
        px = WIDTH / 2f + (float) Math.cos(time * 0.5) * PLAYER_ORBIT;
        py = HEIGHT / 2f + (float) Math.sin(time * 0.5) * PLAYER_ORBIT;

        // 1. Spatial grid, rebuilt in place.
        Arrays.fill(cellHead, -1);
        for (int i = 0; i < enemies.length; i++) {
            int c = cellY(enemies[i].y) * COLS + cellX(enemies[i].x);
            next[i] = cellHead[c];
            cellHead[c] = i;
        }

        // 2. Enemies.
        float sepR2 = SEPARATION_RADIUS * SEPARATION_RADIUS;
        for (int i = 0; i < enemies.length; i++) {
            Enemy e = enemies[i];
            float ttx = e.tx - e.x, tty = e.ty - e.y;
            if (ttx * ttx + tty * tty < 400) {
                e.tx = (float) rng.nextDouble(WIDTH);
                e.ty = (float) rng.nextDouble(HEIGHT);
                ttx = e.tx - e.x;
                tty = e.ty - e.y;
            }
            float sx = 0, sy = 0;
            int cx = cellX(e.x), cy = cellY(e.y);
            for (int gx = cx - 1; gx <= cx + 1; gx++) {
                if (gx < 0 || gx >= COLS) continue;
                for (int gy = cy - 1; gy <= cy + 1; gy++) {
                    if (gy < 0 || gy >= ROWS) continue;
                    for (int j = cellHead[gy * COLS + gx]; j != -1; j = next[j]) {
                        if (j == i) continue;
                        float dx = e.x - enemies[j].x, dy = e.y - enemies[j].y;
                        float l2 = dx * dx + dy * dy;
                        if (l2 > 1e-4f && l2 < sepR2) { sx += dx / l2; sy += dy / l2; }
                    }
                }
            }
            float tl = (float) Math.sqrt(ttx * ttx + tty * tty);
            float dvx = (tl < 1e-6f ? 0 : ttx / tl * ENEMY_SPEED) + sx * SEPARATION_STRENGTH;
            float dvy = (tl < 1e-6f ? 0 : tty / tl * ENEMY_SPEED) + sy * SEPARATION_STRENGTH;
            float k = Math.min(1f, 4f * dt);
            e.vx += (dvx - e.vx) * k;
            e.vy += (dvy - e.vy) * k;
            e.x = Math.max(0, Math.min(WIDTH, e.x + e.vx * dt));
            e.y = Math.max(0, Math.min(HEIGHT, e.y + e.vy * dt));

            e.cooldown -= dt;
            if (e.cooldown <= 0 && bulletCount < MAX_BULLETS) {
                e.cooldown = 1f + (float) rng.nextDouble(2);
                float bx = px - e.x, by = py - e.y, bl = (float) Math.sqrt(bx * bx + by * by);
                if (bl < 1e-6f) bl = 1;
                spawnBullet(e.x, e.y, bx / bl * ENEMY_BULLET_SPEED, by / bl * ENEMY_BULLET_SPEED, false);
            }
        }

        // 3. Player spiral.
        spiral += 1.3f * dt;
        for (int i = 0; i < PLAYER_BULLETS_PER_FRAME && bulletCount < MAX_BULLETS; i++) {
            double a = spiral + i * (2 * Math.PI / PLAYER_BULLETS_PER_FRAME);
            spawnBullet(px, py, (float) Math.cos(a) * PLAYER_BULLET_SPEED, (float) Math.sin(a) * PLAYER_BULLET_SPEED, true);
        }

        // 4. Bullets.
        hitCount = 0;
        float hitR2 = (ENEMY_RADIUS + 2) * (ENEMY_RADIUS + 2);
        float playerR2 = PLAYER_RADIUS * PLAYER_RADIUS;
        for (int b = 0; b < bulletCount; b++) {
            Bullet bu = bullets[b];
            bu.x += bu.vx * dt;
            bu.y += bu.vy * dt;
            bu.life -= dt;
            if (bu.fromPlayer) {
                int cx = cellX(bu.x), cy = cellY(bu.y);
                search:
                for (int gx = cx - 1; gx <= cx + 1; gx++) {
                    if (gx < 0 || gx >= COLS) continue;
                    for (int gy = cy - 1; gy <= cy + 1; gy++) {
                        if (gy < 0 || gy >= ROWS) continue;
                        for (int j = cellHead[gy * COLS + gx]; j != -1; j = next[j]) {
                            Enemy e = enemies[j];
                            float dx = e.x - bu.x, dy = e.y - bu.y;
                            if (!e.dead && dx * dx + dy * dy < hitR2) {
                                Hit h = hits[hitCount++];
                                h.target = e;
                                h.x = bu.x;
                                h.y = bu.y;
                                bu.life = 0;
                                break search;
                            }
                        }
                    }
                }
            } else {
                float dx = px - bu.x, dy = py - bu.y;
                if (dx * dx + dy * dy < playerR2) { playerDamage++; bu.life = 0; }
            }
        }

        // 5. Hits and deaths; a dead enemy is respawned in place instead of replaced.
        deathCount = 0;
        for (int h = 0; h < hitCount; h++) {
            Hit hit = hits[h];
            spawnParticles(hit.x, hit.y, PARTICLES_PER_HIT);
            Enemy e = hit.target;
            if (--e.hp <= 0 && !e.dead) {
                e.dead = true;
                deathX[deathCount] = e.x;
                deathY[deathCount] = e.y;
                deaths[deathCount++] = e;
            }
            hit.target = null;
        }
        for (int d = 0; d < deathCount; d++) {
            spawnParticles(deathX[d], deathY[d], PARTICLES_PER_DEATH);
            Enemy e = deaths[d];
            if (rng.nextBoolean()) {
                e.x = rng.nextBoolean() ? 0 : WIDTH;
                e.y = (float) rng.nextDouble(HEIGHT);
            } else {
                e.x = (float) rng.nextDouble(WIDTH);
                e.y = rng.nextBoolean() ? 0 : HEIGHT;
            }
            e.vx = e.vy = 0;
            e.tx = (float) rng.nextDouble(WIDTH);
            e.ty = (float) rng.nextDouble(HEIGHT);
            e.cooldown = (float) rng.nextDouble(0, 3);
            e.hp = ENEMY_HP;
            e.dead = false;
            deaths[d] = null;
        }

        // Swap-remove dead bullets: the last live object moves into the hole, nothing is freed.
        for (int b = 0; b < bulletCount; ) {
            Bullet bu = bullets[b];
            if (bu.life <= 0 || bu.x < 0 || bu.x > WIDTH || bu.y < 0 || bu.y > HEIGHT) {
                bullets[b] = bullets[--bulletCount];
                bullets[bulletCount] = bu;
            } else {
                b++;
            }
        }

        // 6. Particles.
        for (int p = 0; p < particleCount; ) {
            Particle pa = particles[p];
            pa.vx *= PARTICLE_DRAG;
            pa.vy *= PARTICLE_DRAG;
            pa.x += pa.vx * dt;
            pa.y += pa.vy * dt;
            pa.life -= dt;
            if (pa.life <= 0) {
                particles[p] = particles[--particleCount];
                particles[particleCount] = pa;
            } else {
                p++;
            }
        }

        hud.setLength(0);
        hud.append("enemies=").append(enemies.length).append(" bullets=").append(bulletCount)
                .append(" particles=").append(particleCount).append(" damage=").append(playerDamage);
    }

    private void spawnBullet(float x, float y, float vx, float vy, boolean fromPlayer) {
        Bullet b = bullets[bulletCount++];
        b.x = x; b.y = y; b.vx = vx; b.vy = vy;
        b.life = BULLET_LIFE;
        b.fromPlayer = fromPlayer;
    }

    private void spawnParticles(float x, float y, int count) {
        for (int i = 0; i < count && particleCount < MAX_PARTICLES; i++) {
            double a = rng.nextDouble(2 * Math.PI);
            float speed = (float) rng.nextDouble(40, 160);
            Particle p = particles[particleCount++];
            p.x = x; p.y = y;
            p.vx = (float) Math.cos(a) * speed;
            p.vy = (float) Math.sin(a) * speed;
            p.life = (float) rng.nextDouble(0.4, 1.2);
        }
    }

    @Override
    public void draw(Graphics2D g) {
        g.setColor(PARTICLE_COLOR);
        for (int i = 0; i < particleCount; i++) g.fillRect((int) particles[i].x, (int) particles[i].y, 2, 2);
        for (int i = 0; i < bulletCount; i++) {
            Bullet b = bullets[i];
            g.setColor(b.fromPlayer ? Color.YELLOW : Color.ORANGE);
            g.fillRect((int) b.x - 1, (int) b.y - 1, 3, 3);
        }
        g.setColor(ENEMY_COLOR);
        for (Enemy e : enemies) g.fillRect((int) e.x - 4, (int) e.y - 4, 8, 8);
        g.setColor(Color.CYAN);
        g.fillOval((int) (px - PLAYER_RADIUS), (int) (py - PLAYER_RADIUS), (int) (2 * PLAYER_RADIUS), (int) (2 * PLAYER_RADIUS));
    }

    @Override
    public CharSequence hud() { return hud; }

    @Override
    public int objectCount() { return enemies.length + bulletCount + particleCount; }
}
