package PineappleBot;

import java.awt.Color;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;

import robocode.AdvancedRobot;
import robocode.BattleEndedEvent;
import robocode.Bullet;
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
        if (getRoundNum() == 0) {
            File modelFile = getDataFile("knn.dat");
            try (InputStream bundledModel = modelFile.isFile()
                    ? null
                    : getClass().getResourceAsStream("knn.dat")) {
                gun.load(modelFile, bundledModel);
            } catch (IOException error) {
                out.println("PineappleBot could not load its KNN model: " + error);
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
        double absoluteBearing = getHeadingRadians() + event.getBearingRadians();
        double enemyX = getX() + Math.sin(absoluteBearing) * event.getDistance();
        double enemyY = getY() + Math.cos(absoluteBearing) * event.getDistance();
        EnemyTracker.Enemy scanned = tracker.scan(
            event, enemyX, enemyY, absoluteBearing, getTime());
        target = tracker.chooseTarget(getTime(), target);

        if (target == scanned) {
            Bullet bullet = gun.aimAndFire(this, target, event, absoluteBearing);
            if (bullet != null) {
                tracker.onOurBulletFired(target, bullet, getTime());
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

    public void onHitByBullet(HitByBulletEvent event) {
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

    public void onBattleEnded(BattleEndedEvent event) {
        try {
            gun.save(getDataFile("knn.dat"));
        } catch (IOException error) {
            out.println("PineappleBot could not save its KNN model: " + error);
        }
    }
}
