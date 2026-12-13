package pi;

import java.util.ArrayList;
import java.util.IdentityHashMap;

import robocode.AdvancedRobot;
import robocode.util.Utils;

final class OrbitMovement {
    private static final double[] HEADING_OFFSETS = {
        -Math.PI * 5 / 6, -Math.PI * 2 / 3, -Math.PI / 2, -Math.PI * 3 / 8,
        -Math.PI / 4, -Math.PI / 8, 0, Math.PI / 8, Math.PI / 4,
        Math.PI * 3 / 8, Math.PI / 2, Math.PI * 2 / 3, Math.PI * 5 / 6,
        Math.PI, -Math.PI * 11 / 12, Math.PI * 11 / 12
    };

    private static final int PROFILE_BINS = 61;

    private final IdentityHashMap<EnemyTracker.ShotWave, double[]> profiles =
        new IdentityHashMap<EnemyTracker.ShotWave, double[]>();
    private final AdvancedRobot robot;
    private final EnemyTracker tracker;
    private int orbitDirection = 1;
    private long lastPlanTime = -1;

    OrbitMovement(AdvancedRobot robot, EnemyTracker tracker) {
        this.robot = robot;
        this.tracker = tracker;
    }

    void update(EnemyTracker.Enemy target, long now) {
        if (target == null) {
            return;
        }
        if (now == lastPlanTime || now % 2 != 0) {
            return;
        }
        lastPlanTime = now;
        profiles.clear();

        long scanAge = Math.max(0, now - target.lastScanTime);
        double[][] targetPath = predictPath(target, Math.min(scanAge, 20), 26);
        ArrayList<EnemyPath> crowdPaths = new ArrayList<EnemyPath>();
        if (robot.getOthers() > 1) {
            for (EnemyTracker.Enemy other : tracker.getEnemies()) {
                if (other != target && other.lastScanTime >= 0 &&
                        now - other.lastScanTime <= 45) {
                    long otherAge = Math.min(20, now - other.lastScanTime);
                    crowdPaths.add(new EnemyPath(predictPath(other, otherAge, 26)));
                }
            }
        }

        double[] targetNow = targetPath[0];
        double targetBearing = Math.atan2(
            targetNow[0] - robot.getX(), targetNow[1] - robot.getY());
        double desiredDistance = desiredDistance(target);
        double bestScore = Double.POSITIVE_INFINITY;
        double bestBodyHeading = robot.getHeadingRadians();
        int bestDirection = 1;
        int bestOrbitDirection = orbitDirection;

        for (int candidateOrbitDirection = -1;
                candidateOrbitDirection <= 1; candidateOrbitDirection += 2) {
            double orbitHeading = targetBearing +
                candidateOrbitDirection * Math.PI / 2;
            double switchPenalty = candidateOrbitDirection == orbitDirection ? 0 : 12;
            for (double offset : HEADING_OFFSETS) {
                double travelHeading = orbitHeading + offset;
                for (int direction = 1; direction >= -1; direction -= 2) {
                    double bodyHeading = travelHeading +
                        (direction < 0 ? Math.PI : 0);
                    double score = scorePath(targetPath, crowdPaths,
                        bodyHeading, candidateOrbitDirection, direction,
                        desiredDistance, now) + switchPenalty;
                    if (score < bestScore) {
                        bestScore = score;
                        bestBodyHeading = bodyHeading;
                        bestDirection = direction;
                        bestOrbitDirection = candidateOrbitDirection;
                    }
                }
            }
        }

        orbitDirection = bestOrbitDirection;
        double turn = Utils.normalRelativeAngle(
            bestBodyHeading - robot.getHeadingRadians());
        robot.setTurnRightRadians(turn);
        robot.setMaxVelocity(8);
        robot.setAhead(bestDirection * 120);
    }

    private double desiredDistance(EnemyTracker.Enemy target) {
        if (robot.getOthers() > 1) {
            return 390;
        }
        double energyLead = robot.getEnergy() - target.energy;
        double distance = 400 + EnemyTracker.clamp(energyLead * 2, -100, 100);
        if (target.energy <= 12) {
            distance = Math.min(distance, 330);
        }
        return distance;
    }

    private double scorePath(double[][] targetPath, ArrayList<EnemyPath> crowdPaths,
            double desiredBodyHeading, int candidateOrbitDirection, int direction,
            double desiredDistance, long now) {
        double x = robot.getX();
        double y = robot.getY();
        double heading = robot.getHeadingRadians();
        double velocity = robot.getVelocity();
        double score = 0;
        double previousOrbitAngle = Math.atan2(
            x - targetPath[0][0], y - targetPath[0][1]);

        for (int step = 1; step <= 26; step++) {
            double maxTurn = Math.toRadians(
                Math.max(1, 10 - 0.75 * Math.abs(velocity)));
            double turn = Utils.normalRelativeAngle(desiredBodyHeading - heading);
            heading += EnemyTracker.clamp(turn, -maxTurn, maxTurn);

            double targetVelocity = direction * 8;
            double acceleration = velocity * targetVelocity < 0 ? 2 : 1;
            velocity += EnemyTracker.clamp(
                targetVelocity - velocity, -acceleration, acceleration);
            x += Math.sin(heading) * velocity;
            y += Math.cos(heading) * velocity;

            double[] futureTarget = targetPath[step];
            double wallMargin = Math.min(Math.min(x, robot.getBattleFieldWidth() - x),
                Math.min(y, robot.getBattleFieldHeight() - y));
            if (wallMargin < 80) {
                score += (80 - wallMargin) * (80 - wallMargin) * 0.12;
            }
            if (wallMargin < 20) {
                score += 10000;
            }

            double range = Math.hypot(futureTarget[0] - x, futureTarget[1] - y);
            score += Math.abs(range - desiredDistance) * 0.025;
            if (range < 105) {
                score += (105 - range) * 0.9;
            }
            for (EnemyPath otherPath : crowdPaths) {
                double[] otherPosition = otherPath.positions[step];
                double crowdDistance = Math.hypot(
                    otherPosition[0] - x, otherPosition[1] - y);
                if (crowdDistance < 230) {
                    double crowdRisk = 230 - crowdDistance;
                    score += crowdRisk * crowdRisk * 0.025;
                }
            }

            double orbitAngle = Math.atan2(
                x - futureTarget[0], y - futureTarget[1]);
            double orbitStep = Utils.normalRelativeAngle(orbitAngle - previousOrbitAngle);
            score -= candidateOrbitDirection * orbitStep * 14;
            previousOrbitAngle = orbitAngle;
            score += waveRisk(x, y, now + step);
        }
        return score;
    }

    private double[][] predictPath(EnemyTracker.Enemy enemy, long age, int horizon) {
        double[][] positions = new double[horizon + 1][];
        for (int step = 0; step <= horizon; step++) {
            positions[step] = enemy.positionAfter(age + step,
                robot.getBattleFieldWidth(), robot.getBattleFieldHeight());
        }
        return positions;
    }

    private double[] profileFor(EnemyTracker.ShotWave wave) {
        if (!profiles.containsKey(wave)) {
            profiles.put(wave, tracker.enemyAimProfile(wave, PROFILE_BINS));
        }
        return profiles.get(wave);
    }

    private double waveRisk(double x, double y, long time) {
        ArrayList<EnemyTracker.ShotWave> waves = tracker.getWaves();
        double risk = 0;
        for (EnemyTracker.ShotWave wave : waves) {
            // learned enemy waves already hit us or were shot down.
            if (!wave.enemyShot || wave.learned) {
                continue;
            }
            double radius = Math.max(0, time - wave.fireTime) * wave.speed;
            double distance = Math.hypot(x - wave.x, y - wave.y);
            double radialGap = Math.abs(distance - radius);
            if (radialGap >= 52) {
                continue;
            }
            double angle = Math.atan2(x - wave.x, y - wave.y);
            double angleOffset = Utils.normalRelativeAngle(angle - wave.bearing);
            double escapeAngle = Math.asin(Math.min(1, 8 / wave.speed));
            double guessFactor = EnemyTracker.clamp(
                angleOffset / escapeAngle * wave.direction, -1, 1);
            double linearGuessFactor = -wave.lateralSpeed / 8;
            double headOnRisk = gaussian(guessFactor, 0, 0.2);
            double linearRisk = gaussian(guessFactor, linearGuessFactor, 0.24);
            double likelyAimRisk = 0.12 + 0.55 * headOnRisk + 0.33 * linearRisk;
            double likelihood = likelyAimRisk;
            double[] profile = profileFor(wave);
            if (profile != null) {
                int bin = (int) Math.round((guessFactor + 1) / 2 * (PROFILE_BINS - 1));
                double confidence = profile[PROFILE_BINS];
                likelihood = likelyAimRisk * (1 - confidence) +
                    profile[bin] * confidence;
            }
            risk += likelihood * wave.power * 18 *
                Math.exp(-radialGap * radialGap / 850);
        }
        return risk;
    }

    private static double gaussian(double value, double center, double width) {
        double normalized = (value - center) / width;
        return Math.exp(-0.5 * normalized * normalized);
    }

    void reverse() {
        orbitDirection *= -1;
    }

    void escapeCollision() {
        orbitDirection *= -1;
        robot.setBack(100);
    }

    private static final class EnemyPath {
        final double[][] positions;

        EnemyPath(double[][] positions) {
            this.positions = positions;
        }
    }

}
