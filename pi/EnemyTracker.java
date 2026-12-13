package pi;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

import robocode.AdvancedRobot;
import robocode.Bullet;
import robocode.BulletHitBulletEvent;
import robocode.BulletHitEvent;
import robocode.HitByBulletEvent;
import robocode.HitRobotEvent;
import robocode.RobotDeathEvent;
import robocode.Rules;
import robocode.ScannedRobotEvent;
import robocode.util.Utils;

final class EnemyTracker {
    private static final int ROBOT_HISTORY_SIZE = 128;

    private final AdvancedRobot robot;
    private final KnnTargeting gun;
    private final Map<String, Enemy> enemies = new HashMap<String, Enemy>();
    private final ArrayList<ShotWave> waves = new ArrayList<ShotWave>();
    private final RobotState[] robotHistory = new RobotState[ROBOT_HISTORY_SIZE];
    private int robotHistoryNext;
    private int robotHistoryCount;

    EnemyTracker(AdvancedRobot robot, KnnTargeting gun) {
        this.robot = robot;
        this.gun = gun;
    }

    void recordRobotState(long now) {
        int lastIndex = (robotHistoryNext + ROBOT_HISTORY_SIZE - 1) %
            ROBOT_HISTORY_SIZE;
        if (robotHistoryCount > 0 && robotHistory[lastIndex].time == now) {
            robotHistory[lastIndex] = new RobotState(now, robot.getX(),
                robot.getY(), robot.getHeadingRadians(), robot.getVelocity());
            return;
        }

        robotHistory[robotHistoryNext] = new RobotState(now, robot.getX(),
            robot.getY(), robot.getHeadingRadians(), robot.getVelocity());
        robotHistoryNext = (robotHistoryNext + 1) % ROBOT_HISTORY_SIZE;
        robotHistoryCount = Math.min(robotHistoryCount + 1, ROBOT_HISTORY_SIZE);
    }

    private RobotState robotStateAt(long time) {
        RobotState before = null;
        RobotState after = null;
        for (RobotState state : robotHistory) {
            if (state == null) {
                continue;
            }
            if (state.time <= time &&
                    (before == null || state.time > before.time)) {
                before = state;
            }
            if (state.time >= time &&
                    (after == null || state.time < after.time)) {
                after = state;
            }
        }
        if (before == null || after == null) {
            return null;
        }
        if (before.time == after.time) {
            return before;
        }

        double fraction = (double) (time - before.time) /
            (after.time - before.time);
        double heading = before.heading + Utils.normalRelativeAngle(
            after.heading - before.heading) * fraction;
        return new RobotState(time,
            before.x + (after.x - before.x) * fraction,
            before.y + (after.y - before.y) * fraction,
            heading,
            before.velocity + (after.velocity - before.velocity) * fraction);
    }

    /** Our movement situation when an enemy fired, used to segment its aim. */
    private double[] selfFeatures(RobotState self, long fireTime, double distance,
            double lateralSpeed) {
        RobotState earlier = robotStateAt(fireTime - 2);
        double acceleration = earlier == null ? 0 :
            clamp(Math.abs(self.velocity) - Math.abs(earlier.velocity), -2, 1);
        return new double[] {
            distance / 800.0,
            Math.abs(lateralSpeed) / 8.0,
            (acceleration + 2) / 3.0
        };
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
                double energyDrop = enemy.energy - event.getEnergy() -
                    enemy.damageSinceScan -
                    wallHitDamage(enemy, previousVelocity, event.getVelocity(), x, y);
                if (energyDrop >= 0.1 && energyDrop <= 3.0) {
                    long fireTime = enemy.lastScanTime + interval / 2;
                    double fraction = (double) (fireTime - enemy.lastScanTime) / interval;
                    double sourceX = enemy.x + (x - enemy.x) * fraction;
                    double sourceY = enemy.y + (y - enemy.y) * fraction;
                    RobotState selfAtFire = robotStateAt(fireTime - 1);
                    if (selfAtFire == null) {
                        selfAtFire = robotStateAt(fireTime);
                    }
                    if (selfAtFire != null) {
                        double bearing = Math.atan2(
                            selfAtFire.x - sourceX, selfAtFire.y - sourceY);
                        double selfLateralSpeed = selfAtFire.velocity *
                            Math.sin(selfAtFire.heading - bearing - Math.PI);
                        waves.add(new ShotWave(enemy.name, sourceX, sourceY, bearing,
                            20 - 3 * energyDrop, energyDrop, fireTime,
                            Math.hypot(selfAtFire.x - sourceX, selfAtFire.y - sourceY),
                            Math.abs(selfLateralSpeed),
                            selfLateralSpeed >= 0 ? 1 : -1,
                            selfFeatures(selfAtFire, fireTime,
                                Math.hypot(selfAtFire.x - sourceX,
                                    selfAtFire.y - sourceY),
                                selfLateralSpeed), true));
                    }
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

    /**
     * Estimates wall damage when an enemy stops abruptly against a wall, so the
     * energy loss is not mistaken for a fired bullet.
     */
    private double wallHitDamage(Enemy enemy, double previousVelocity,
            double velocity, double x, double y) {
        if (Math.abs(previousVelocity) <= 2 || Math.abs(velocity) > 0.01) {
            return 0;
        }
        double wallMargin = Math.min(
            Math.min(x, robot.getBattleFieldWidth() - x),
            Math.min(y, robot.getBattleFieldHeight() - y));
        if (wallMargin > 18.5) {
            return 0;
        }
        return Rules.getWallHitDamage(previousVelocity);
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

    void onOurBulletFired(Enemy enemy, Bullet bullet, double absoluteBearing,
            long fireTime) {
        int direction = enemy.lateralSpeed >= 0 ? 1 : -1;
        // Guess factors are measured from the head-on bearing at fire time,
        // matching how KnnTargeting applies them when aiming.
        waves.add(new ShotWave(enemy.name, bullet.getX(), bullet.getY(),
            absoluteBearing, bullet.getVelocity(), bullet.getPower(),
            fireTime, enemy.distance, Math.abs(enemy.lateralSpeed), direction,
            enemy.features(), false));
    }

    void onHitByBullet(HitByBulletEvent event, long now) {
        Bullet bullet = event.getBullet();
        Enemy shooter = enemies.get(event.getName());
        if (shooter != null) {
            // The shooter regains 3x bullet power; offset it so the next
            // energy-drop check still detects shots fired in the same interval.
            shooter.damageSinceScan -= 3 * bullet.getPower();
        }
        ShotWave matchedWave = matchEnemyWave(event.getName(), bullet, now);
        if (matchedWave == null) {
            return;
        }

        learnEnemyAim(matchedWave, bullet);
    }

    private void learnEnemyAim(ShotWave wave, Bullet bullet) {
        double offset = Utils.normalRelativeAngle(
            bullet.getHeadingRadians() - wave.bearing);
        double escapeAngle = Math.asin(Math.min(1, 8 / wave.speed));
        double guessFactor = clamp(offset / escapeAngle * wave.direction, -1, 1);
        gun.learnEnemyAim(wave.enemyName, wave.features, guessFactor);
        wave.learned = true;
    }

    /** An enemy bullet destroyed by one of ours no longer threatens us. */
    void onBulletHitBullet(BulletHitBulletEvent event, long now) {
        Bullet enemyBullet = event.getHitBullet();
        if (enemyBullet == null || enemyBullet.getName() == null) {
            return;
        }
        ShotWave matchedWave = matchEnemyWave(enemyBullet.getName(), enemyBullet, now);
        if (matchedWave != null) {
            learnEnemyAim(matchedWave, enemyBullet);
        }
    }

    private ShotWave matchEnemyWave(String enemyName, Bullet bullet, long now) {
        ShotWave matchedWave = null;
        double bestMatch = Double.POSITIVE_INFINITY;
        for (ShotWave wave : waves) {
            if (!wave.enemyShot || wave.learned ||
                    !wave.enemyName.equals(enemyName) ||
                    now < wave.fireTime) {
                continue;
            }
            double powerError = Math.abs(wave.power - bullet.getPower());
            if (powerError > 0.2) {
                continue;
            }
            double waveRadius = (now - wave.fireTime) * wave.speed;
            double impactDistance = Math.hypot(
                bullet.getX() - wave.x, bullet.getY() - wave.y);
            double radialError = Math.abs(impactDistance - waveRadius);
            double matchScore = radialError + powerError * 100;
            if (radialError <= 120 && matchScore < bestMatch) {
                bestMatch = matchScore;
                matchedWave = wave;
            }
        }
        return matchedWave;
    }

    double[] enemyAimProfile(ShotWave wave, int bins) {
        return gun.enemyAimProfile(wave.enemyName, wave.features, bins);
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
            enemy.damageSinceScan += Rules.getBulletDamage(power);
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

    private static final class RobotState {
        final long time;
        final double x;
        final double y;
        final double heading;
        final double velocity;

        RobotState(long time, double x, double y, double heading, double velocity) {
            this.time = time;
            this.x = x;
            this.y = y;
            this.heading = heading;
            this.velocity = velocity;
        }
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
