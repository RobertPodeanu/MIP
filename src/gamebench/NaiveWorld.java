package gamebench;

import static gamebench.Params.*;

import java.awt.Color;
import java.awt.Graphics2D;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;

/**
 * "Naive" allocation style: the way game code is often written without thinking about the GC.
 * Immutable vectors, a new object for every bullet, particle and event, collections and the
 * spatial grid rebuilt every frame, HUD text built by string concatenation.
 */
final class NaiveWorld implements World {

    record Vec2(float x, float y) {
        static final Vec2 ZERO = new Vec2(0, 0);
        Vec2 add(Vec2 o) { return new Vec2(x + o.x, y + o.y); }
        Vec2 sub(Vec2 o) { return new Vec2(x - o.x, y - o.y); }
        Vec2 scale(float s) { return new Vec2(x * s, y * s); }
        float len2() { return x * x + y * y; }
        float len() { return (float) Math.sqrt(len2()); }
        Vec2 normalized() {
            float l = len();
            return l < 1e-6f ? ZERO : new Vec2(x / l, y / l);
        }
    }

    static final class Enemy {
        Vec2 pos, vel, target;
        int hp = ENEMY_HP;
        float cooldown;
        boolean dead;
    }

    static final class Bullet {
        Vec2 pos, vel;
        float life = BULLET_LIFE;
        final boolean fromPlayer;
        Bullet(Vec2 pos, Vec2 vel, boolean fromPlayer) { this.pos = pos; this.vel = vel; this.fromPlayer = fromPlayer; }
    }

    static final class Particle {
        Vec2 pos, vel;
        float life;
        Particle(Vec2 pos, Vec2 vel, float life) { this.pos = pos; this.vel = vel; this.life = life; }
    }

    record HitEvent(Enemy target, Vec2 at) {}
    record DeathEvent(Vec2 at) {}

    private final SplittableRandom rng;
    private List<Enemy> enemies = new ArrayList<>();
    private List<Bullet> bullets = new ArrayList<>();
    private List<Particle> particles = new ArrayList<>();
    private Vec2 player = new Vec2(WIDTH / 2f, HEIGHT / 2f);
    private float time, spiral;
    private int playerDamage;
    private String hud = "";

    NaiveWorld(int enemyCount, long seed) {
        rng = new SplittableRandom(seed);
        for (int i = 0; i < enemyCount; i++) {
            Enemy e = new Enemy();
            e.pos = randomPoint();
            e.vel = Vec2.ZERO;
            e.target = randomPoint();
            e.cooldown = (float) rng.nextDouble(0, 3);
            enemies.add(e);
        }
    }

    private Vec2 randomPoint() {
        return new Vec2((float) rng.nextDouble(WIDTH), (float) rng.nextDouble(HEIGHT));
    }

    /** Boxed Integer key: still allocates (only -128..127 are cached), but hashes well. */
    private static Integer key(int cx, int cy) { return cy * COLS + cx; }

    @Override
    public void update(float dt) {
        time += dt;
        player = new Vec2(WIDTH / 2f, HEIGHT / 2f)
                .add(new Vec2((float) Math.cos(time * 0.5), (float) Math.sin(time * 0.5)).scale(PLAYER_ORBIT));

        // 1. Spatial grid, rebuilt from scratch: boxed keys + a new list per cell.
        Map<Integer, List<Enemy>> grid = new HashMap<>();
        for (Enemy e : enemies) {
            grid.computeIfAbsent(key(cellX(e.pos.x()), cellY(e.pos.y())), k -> new ArrayList<>()).add(e);
        }

        // 2. Enemies: wander to a waypoint, keep apart from neighbours, shoot at the player.
        for (Enemy e : enemies) {
            Vec2 toTarget = e.target.sub(e.pos);
            if (toTarget.len2() < 400) e.target = randomPoint();
            Vec2 sep = Vec2.ZERO;
            for (Enemy o : neighbours(grid, e.pos)) {
                if (o == e) continue;
                Vec2 d = e.pos.sub(o.pos);
                float l2 = d.len2();
                if (l2 > 1e-4f && l2 < SEPARATION_RADIUS * SEPARATION_RADIUS) sep = sep.add(d.scale(1f / l2));
            }
            Vec2 desired = toTarget.normalized().scale(ENEMY_SPEED).add(sep.scale(SEPARATION_STRENGTH));
            e.vel = e.vel.add(desired.sub(e.vel).scale(Math.min(1f, 4f * dt)));
            e.pos = clamp(e.pos.add(e.vel.scale(dt)));

            e.cooldown -= dt;
            if (e.cooldown <= 0 && bullets.size() < MAX_BULLETS) {
                e.cooldown = 1f + (float) rng.nextDouble(2);
                bullets.add(new Bullet(e.pos, player.sub(e.pos).normalized().scale(ENEMY_BULLET_SPEED), false));
            }
        }

        // 3. Player fires a rotating spiral.
        spiral += 1.3f * dt;
        for (int i = 0; i < PLAYER_BULLETS_PER_FRAME && bullets.size() < MAX_BULLETS; i++) {
            double a = spiral + i * (2 * Math.PI / PLAYER_BULLETS_PER_FRAME);
            bullets.add(new Bullet(player, new Vec2((float) Math.cos(a), (float) Math.sin(a)).scale(PLAYER_BULLET_SPEED), true));
        }

        // 4. Bullets move and collide; hits become event objects.
        List<HitEvent> hits = new ArrayList<>();
        float hitR2 = (ENEMY_RADIUS + 2) * (ENEMY_RADIUS + 2);
        float playerR2 = PLAYER_RADIUS * PLAYER_RADIUS;
        for (Bullet b : bullets) {
            b.pos = b.pos.add(b.vel.scale(dt));
            b.life -= dt;
            if (b.fromPlayer) {
                for (Enemy e : neighbours(grid, b.pos)) {
                    if (!e.dead && e.pos.sub(b.pos).len2() < hitR2) {
                        hits.add(new HitEvent(e, b.pos));
                        b.life = 0;
                        break;
                    }
                }
            } else if (player.sub(b.pos).len2() < playerR2) {
                playerDamage++;
                b.life = 0;
            }
        }

        // 5. Resolve hits and deaths.
        List<DeathEvent> deaths = new ArrayList<>();
        for (HitEvent h : hits) {
            spawnParticles(h.at(), PARTICLES_PER_HIT);
            if (--h.target().hp <= 0 && !h.target().dead) {
                h.target().dead = true;
                deaths.add(new DeathEvent(h.target().pos));
            }
        }
        for (DeathEvent d : deaths) {
            spawnParticles(d.at(), PARTICLES_PER_DEATH);
            Enemy e = new Enemy();
            e.pos = edgePoint();
            e.vel = Vec2.ZERO;
            e.target = randomPoint();
            e.cooldown = (float) rng.nextDouble(0, 3);
            enemies.add(e);
        }
        enemies.removeIf(e -> e.dead);
        bullets.removeIf(b -> b.life <= 0 || outside(b.pos));

        // 6. Particles.
        for (Particle p : particles) {
            p.vel = p.vel.scale(PARTICLE_DRAG);
            p.pos = p.pos.add(p.vel.scale(dt));
            p.life -= dt;
        }
        particles.removeIf(p -> p.life <= 0);

        hud = "enemies=" + enemies.size() + " bullets=" + bullets.size()
                + " particles=" + particles.size() + " damage=" + playerDamage;
    }

    private List<Enemy> neighbours(Map<Integer, List<Enemy>> grid, Vec2 p) {
        List<Enemy> result = new ArrayList<>();
        int cx = cellX(p.x()), cy = cellY(p.y());
        for (int dx = -1; dx <= 1; dx++) {
            if (cx + dx < 0 || cx + dx >= COLS) continue;
            for (int dy = -1; dy <= 1; dy++) {
                if (cy + dy < 0 || cy + dy >= ROWS) continue;
                List<Enemy> cell = grid.get(key(cx + dx, cy + dy));
                if (cell != null) result.addAll(cell);
            }
        }
        return result;
    }

    private void spawnParticles(Vec2 at, int count) {
        for (int i = 0; i < count && particles.size() < MAX_PARTICLES; i++) {
            double a = rng.nextDouble(2 * Math.PI);
            float speed = (float) rng.nextDouble(40, 160);
            particles.add(new Particle(at, new Vec2((float) Math.cos(a), (float) Math.sin(a)).scale(speed),
                    (float) rng.nextDouble(0.4, 1.2)));
        }
    }

    private Vec2 edgePoint() {
        return rng.nextBoolean()
                ? new Vec2(rng.nextBoolean() ? 0 : WIDTH, (float) rng.nextDouble(HEIGHT))
                : new Vec2((float) rng.nextDouble(WIDTH), rng.nextBoolean() ? 0 : HEIGHT);
    }

    private static Vec2 clamp(Vec2 p) {
        return new Vec2(Math.max(0, Math.min(WIDTH, p.x())), Math.max(0, Math.min(HEIGHT, p.y())));
    }

    private static boolean outside(Vec2 p) {
        return p.x() < 0 || p.x() > WIDTH || p.y() < 0 || p.y() > HEIGHT;
    }

    @Override
    public void draw(Graphics2D g) {
        g.setColor(new Color(200, 200, 200, 140));
        for (Particle p : particles) g.fillRect((int) p.pos.x(), (int) p.pos.y(), 2, 2);
        for (Bullet b : bullets) {
            g.setColor(b.fromPlayer ? Color.YELLOW : Color.ORANGE);
            g.fillRect((int) b.pos.x() - 1, (int) b.pos.y() - 1, 3, 3);
        }
        g.setColor(new Color(220, 60, 60));
        for (Enemy e : enemies) g.fillRect((int) e.pos.x() - 4, (int) e.pos.y() - 4, 8, 8);
        g.setColor(Color.CYAN);
        g.fillOval((int) (player.x() - PLAYER_RADIUS), (int) (player.y() - PLAYER_RADIUS),
                (int) (2 * PLAYER_RADIUS), (int) (2 * PLAYER_RADIUS));
    }

    @Override
    public CharSequence hud() { return hud; }

    @Override
    public int objectCount() { return enemies.size() + bullets.size() + particles.size(); }
}
