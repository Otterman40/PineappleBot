package pi;

import java.awt.Color;
import java.io.IOException;
import java.io.InputStream;

import robocode.AdvancedRobot;
import robocode.Bullet;
import robocode.BulletHitBulletEvent;
import robocode.BulletHitEvent;
import robocode.HitByBulletEvent;
import robocode.HitRobotEvent;
import robocode.HitWallEvent;
import robocode.RobotDeathEvent;
import robocode.Rules;
import robocode.ScannedRobotEvent;
import robocode.util.Utils;

public class PineappleBot extends AdvancedRobot {
    private final KnnTargeting gun = new KnnTargeting();
    private final EnemyTracker tracker = new EnemyTracker(this, gun);
    private final OrbitMovement movement = new OrbitMovement(this, tracker);
    private EnemyTracker.Enemy target;

    public void run() {
        // Load the bundled seed once, in the first round. KnnTargeting keeps its
        // data in static fields, so later rounds of the same battle keep what was
        // learned. Nothing is saved between battles.
        if (getRoundNum() == 0) {
            try (InputStream bundledModel = KnnSeed.open()) {
                gun.loadBundled(bundledModel);
            } catch (IOException error) {
                out.println("PineappleBot could not load its bundled KNN model: " +
                    error);
            }
        }
        setBodyColor(new Color(246, 190, 45));
        setGunColor(new Color(54, 117, 55));
        setRadarColor(new Color(165, 190, 54));
        setBulletColor(new Color(255, 224, 96));
        setScanColor(new Color(255, 250, 190));
        setAdjustGunForRobotTurn(true);
        setAdjustRadarForGunTurn(true);
        setAdjustRadarForRobotTurn(true);
        setTurnRadarRightRadians(Double.POSITIVE_INFINITY);

        while (true) {
            long now = getTime();
            tracker.recordRobotState(now);
            tracker.prune(now);
            target = tracker.chooseTarget(now, target);
            movement.update(target, now);
            if (getRadarTurnRemainingRadians() == 0 ||
                    target != null && now > target.lastScanTime + 8) {
                setTurnRadarRightRadians(Double.POSITIVE_INFINITY);
            }
            execute();
        }
    }

    public void onScannedRobot(ScannedRobotEvent event) {
        long now = getTime();
        tracker.recordRobotState(now);
        double absoluteBearing = getHeadingRadians() + event.getBearingRadians();
        double enemyX = getX() + Math.sin(absoluteBearing) * event.getDistance();
        double enemyY = getY() + Math.cos(absoluteBearing) * event.getDistance();
        EnemyTracker.Enemy scanned = tracker.scan(
            event, enemyX, enemyY, absoluteBearing, now);
        target = tracker.chooseTarget(now, target);

        if (target == scanned) {
            Bullet bullet = gun.aimAndFire(this, target, event, absoluteBearing);
            if (bullet != null) {
                tracker.onOurBulletFired(target, bullet, absoluteBearing, now);
            }
            double radarTurn = Utils.normalRelativeAngle(
                absoluteBearing - getRadarHeadingRadians());
            double overshoot = Math.min(
                Math.atan(36.0 / Math.max(1, event.getDistance())),
                Rules.RADAR_TURN_RATE_RADIANS);
            setTurnRadarRightRadians(
                radarTurn + Math.copySign(overshoot, radarTurn));
        }
    }

    public void onBulletHit(BulletHitEvent event) {
        tracker.onBulletHit(event);
    }

    public void onBulletHitBullet(BulletHitBulletEvent event) {
        tracker.onBulletHitBullet(event, getTime());
    }

    public void onHitByBullet(HitByBulletEvent event) {
        tracker.onHitByBullet(event, getTime());
        movement.reverse();
    }

    public void onHitWall(HitWallEvent event) {
        movement.escapeCollision();
    }

    public void onHitRobot(HitRobotEvent event) {
        tracker.onHitRobot(event);
        movement.escapeCollision();
    }

    public void onRobotDeath(RobotDeathEvent event) {
        tracker.onRobotDeath(event);
        if (target != null && target.name.equals(event.getName())) {
            target = null;
        }
    }
}
