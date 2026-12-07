package PineappleBot;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

import robocode.AdvancedRobot;
import robocode.Bullet;
import robocode.BulletHitEvent;
import robocode.HitRobotEvent;
import robocode.RobotDeathEvent;
import robocode.ScannedRobotEvent;
import robocode.util.Utils;

final class EnemyTracker {
    private final AdvancedRobot robot;
    private final KnnTargeting gun;
    private final Map<String, Enemy> enemies = new HashMap<String, Enemy>();
    private final ArrayList<ShotWave> waves = new ArrayList<ShotWave>();

    EnemyTracker(AdvancedRobot robot, KnnTargeting gun) {
        this.robot = robot;
        this.gun = gun;
    }

    Enemy scan(ScannedRobotEvent event, double x, double y,
            double absoluteBearing, long now) {
        Enemy enemy = enemies.get(event.getName());
        if (enemy == null) {
            enemy = new Enemy(event.getName());
            enemies.put(event.getName(), enemy);
        }

        double previousVelocity = enemy.velocity;
        enemy.lateralSpeed = event.getVelocity() *
            Math.sin(event.getHeadingRadians() - absoluteBearing - Math.PI);
        enemy.distance = event.getDistance();
        enemy.velocity = event.getVelocity();
        if (enemy.lastScanTime >= 0) {
            long interval = Math.max(1, now - enemy.lastScanTime);
            double maximumTurnRate = Math.toRadians(
                Math.max(1, 10 - 0.75 * Math.abs(event.getVelocity())));
            enemy.turnRate = clamp(Utils.normalRelativeAngle(
                event.getHeadingRadians() - enemy.heading) / interval,
                -maximumTurnRate, maximumTurnRate);
            enemy.acceleration = clamp(
                (event.getVelocity() - previousVelocity) / interval, -1, 1);
            int direction = enemy.lateralSpeed >= 0 ? 1 : -1;
            enemy.reversed = enemy.lastLateralDirection != 0 &&
                direction != enemy.lastLateralDirection;

            if (enemy.energyDropReliable) {
                double energyDrop = enemy.energy - event.getEnergy() - enemy.damageSinceScan;
                if (energyDrop >= 0.1 && energyDrop <= 3.0) {
                    long fireTime = enemy.lastScanTime + interval / 2;
                    double fraction = (double) (fireTime - enemy.lastScanTime) / interval;
                    double sourceX = enemy.x + (x - enemy.x) * fraction;
                    double sourceY = enemy.y + (y - enemy.y) * fraction;
                    double bearing = Math.atan2(robot.getX() - sourceX, robot.getY() - sourceY);
                    waves.add(new ShotWave(enemy.name, sourceX, sourceY, bearing,
                        20 - 3 * energyDrop, energyDrop, fireTime,
                        Math.hypot(robot.getX() - sourceX, robot.getY() - sourceY),
                        Math.abs(enemy.lateralSpeed), direction, enemy.features(), true));
                }
            }
            enemy.energyDropReliable = true;
            enemy.damageSinceScan = 0;
        }

        enemy.previousX = enemy.x;
        enemy.previousY = enemy.y;
        enemy.previousScanTime = enemy.lastScanTime;
        enemy.x = x;
        enemy.y = y;
        enemy.heading = event.getHeadingRadians();
        enemy.velocity = event.getVelocity();
        enemy.energy = event.getEnergy();
        enemy.distance = event.getDistance();
        enemy.lastScanTime = now;
        enemy.lastLateralDirection = enemy.lateralSpeed >= 0 ? 1 : -1;
        learnWaveCrossings(enemy, x, y, now);
        return enemy;
    }

    private void learnWaveCrossings(Enemy enemy, double x, double y, long now) {
        for (ShotWave wave : waves) {
            if (wave.enemyShot || !wave.enemyName.equals(enemy.name) ||
                    wave.learned || wave.fireTime > now) {
                continue;
            }

            double currentGap = Math.hypot(x - wave.x, y - wave.y) -
                (now - wave.fireTime) * wave.speed;
            if (currentGap > 0) {
                continue;
            }

            if (enemy.previousScanTime >= wave.fireTime) {
                double previousGap = Math.hypot(
                    enemy.previousX - wave.x, enemy.previousY - wave.y) -
                    (enemy.previousScanTime - wave.fireTime) * wave.speed;
                if (previousGap > 0) {
                    double low = 0;
                    double high = 1;
                    for (int i = 0; i < 24; i++) {
                        double middle = (low + high) / 2;
                        double px = enemy.previousX + (x - enemy.previousX) * middle;
                        double py = enemy.previousY + (y - enemy.previousY) * middle;
                        double time = enemy.previousScanTime +
                            (now - enemy.previousScanTime) * middle;
                        double gap = Math.hypot(px - wave.x, py - wave.y) -
                            (time - wave.fireTime) * wave.speed;
                        if (gap > 0) {
                            low = middle;
                        } else {
                            high = middle;
                        }
                    }
                    double fraction = (low + high) / 2;
                    double hitX = enemy.previousX + (x - enemy.previousX) * fraction;
                    double hitY = enemy.previousY + (y - enemy.previousY) * fraction;
                    double offset = Utils.normalRelativeAngle(
                        Math.atan2(hitX - wave.x, hitY - wave.y) - wave.bearing);
                    double escapeAngle = Math.asin(Math.min(1, 8 / wave.speed));
                    double guessFactor = clamp(
                        offset / escapeAngle * wave.direction, -1, 1);
                    gun.learn(wave.enemyName, wave.features, guessFactor);
                }
            }
            wave.learned = true;
        }
    }

    void onOurBulletFired(Enemy enemy, Bullet bullet, long fireTime) {
        int direction = enemy.lateralSpeed >= 0 ? 1 : -1;
        waves.add(new ShotWave(enemy.name, bullet.getX(), bullet.getY(),
            bullet.getHeadingRadians(), bullet.getVelocity(), bullet.getPower(),
            fireTime, enemy.distance, Math.abs(enemy.lateralSpeed), direction,
            enemy.features(), false));
    }

    Enemy chooseTarget(long now, Enemy current) {
        Enemy best = null;
        double bestScore = Double.NEGATIVE_INFINITY;
        for (Enemy enemy : enemies.values()) {
            long age = now - enemy.lastScanTime;
            if (age < 0 || age > 45) {
                continue;
            }
            double[] position = enemy.positionAfter(Math.min(age, 20),
                robot.getBattleFieldWidth(), robot.getBattleFieldHeight());
            double distance = Math.hypot(position[0] - robot.getX(), position[1] - robot.getY());
            double score = 1.0 / (distance + 80);
            if (enemy.energy <= 12) {
                score *= 1.35;
            }
            if (enemy == current) {
                score *= 1.08;
            }
            if (score > bestScore) {
                bestScore = score;
                best = enemy;
            }
        }
        return best;
    }

    Enemy get(String name) {
        return enemies.get(name);
    }

    ArrayList<ShotWave> getWaves() {
        return waves;
    }

    Collection<Enemy> getEnemies() {
        return enemies.values();
    }

    void prune(long now) {
        double maximumDistance = Math.hypot(
            robot.getBattleFieldWidth(), robot.getBattleFieldHeight()) + 100;
        for (Iterator<ShotWave> iterator = waves.iterator(); iterator.hasNext();) {
            ShotWave wave = iterator.next();
            if (now - wave.fireTime > maximumDistance / wave.speed) {
                iterator.remove();
            }
        }
    }

    void onBulletHit(BulletHitEvent event) {
        Enemy enemy = enemies.get(event.getName());
        if (enemy != null) {
            double power = event.getBullet().getPower();
            enemy.damageSinceScan += power <= 1 ? power * 4 : power * 4 - 2;
        }
    }

    void onRobotDeath(RobotDeathEvent event) {
        enemies.remove(event.getName());
    }

    void onHitRobot(HitRobotEvent event) {
        Enemy enemy = enemies.get(event.getName());
        if (enemy != null) {
            enemy.energy = event.getEnergy();
            enemy.damageSinceScan = 0;
            enemy.energyDropReliable = false;
        }
    }

    static double clamp(double value, double minimum, double maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }

    static final class Enemy {
        final String name;
        double x;
        double y;
        double previousX;
        double previousY;
        double heading;
        double velocity;
        double energy;
        double distance;
        double turnRate;
        double acceleration;
        double lateralSpeed;
        double damageSinceScan;
        boolean energyDropReliable = true;
        int lastLateralDirection;
        boolean reversed;
        long lastScanTime = -1;
        long previousScanTime = -1;

        Enemy(String name) {
            this.name = name;
        }

        double[] features() {
            double maximumTurn = Math.toRadians(
                Math.max(1, 10 - 0.75 * Math.abs(velocity)));
            return new double[] {
                distance / 800.0,
                Math.abs(lateralSpeed) / 8.0,
                acceleration,
                maximumTurn == 0 ? 0 : turnRate / maximumTurn,
                reversed ? 1 : 0
            };
        }

        double[] positionAfter(double ticks, double fieldWidth, double fieldHeight) {
            double px;
            double py;
            if (Math.abs(turnRate) < 0.0001) {
                px = x + Math.sin(heading) * velocity * ticks;
                py = y + Math.cos(heading) * velocity * ticks;
            } else {
                double futureHeading = heading + turnRate * ticks;
                px = x + velocity / turnRate *
                    (Math.cos(heading) - Math.cos(futureHeading));
                py = y + velocity / turnRate *
                    (Math.sin(futureHeading) - Math.sin(heading));
            }
            return new double[] {
                clamp(px, 18, fieldWidth - 18),
                clamp(py, 18, fieldHeight - 18)
            };
        }
    }

    static final class ShotWave {
        final String enemyName;
        final double x;
        final double y;
        final double bearing;
        final double speed;
        final double power;
        final long fireTime;
        final double distance;
        final double lateralSpeed;
        final int direction;
        final double[] features;
        final boolean enemyShot;
        boolean learned;

        ShotWave(String enemyName, double x, double y, double bearing,
                double speed, double power, long fireTime, double distance,
                double lateralSpeed, int direction, double[] features,
                boolean enemyShot) {
            this.enemyName = enemyName;
            this.x = x;
            this.y = y;
            this.bearing = bearing;
            this.speed = speed;
            this.power = power;
            this.fireTime = fireTime;
            this.distance = distance;
            this.lateralSpeed = lateralSpeed;
            this.direction = direction;
            this.features = features;
            this.enemyShot = enemyShot;
        }
    }
}
