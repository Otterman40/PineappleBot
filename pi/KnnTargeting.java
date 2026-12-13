package pi;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

import robocode.AdvancedRobot;
import robocode.Bullet;
import robocode.ScannedRobotEvent;
import robocode.util.Utils;

final class KnnTargeting {
    private static final int MODEL_MAGIC = 0x50424B4E;
    private static final int MODEL_VERSION = 3;
    private static final int NEIGHBORS = 35;
    private static final int MAX_ENEMIES = 64;
    private static final int MAX_SAMPLES_PER_ENEMY = 150;
    private static final int MAX_TOTAL_SAMPLES = 4800;
    private static final int MAX_LEGACY_SAMPLES_PER_ENEMY = 900;
    private static final int MAX_AIM_SAMPLES_PER_ENEMY = 64;
    private static final int BINS = 31;
    private static final int MIDDLE = BINS / 2;
    private static final double[] FEATURE_WEIGHTS = {0.7, 1.0, 0.8, 0.8, 0.55};
    private static final Map<String, ArrayList<Sample>> data =
        new HashMap<String, ArrayList<Sample>>();
    private static final double SEGMENT_FLOOR = 0.25;
    private static final double SEGMENT_WIDTH = 0.12;
    private static final Map<String, ArrayList<double[]>> enemyHits =
        new HashMap<String, ArrayList<double[]>>();
    private static final Map<String, ArrayList<Double>> enemyAimHistory =
        new HashMap<String, ArrayList<Double>>();
    private static long sampleNumber;
    private static int totalSampleCount;
    private static boolean loaded;

    void loadBundled(InputStream bundledModel) throws IOException {
        if (loaded) {
            return;
        }
        loadModel(bundledModel);
    }

    private void loadModel(InputStream modelStream) throws IOException {
        if (modelStream == null) {
            loaded = true;
            return;
        }

        Map<String, ArrayList<Sample>> loadedData =
            new HashMap<String, ArrayList<Sample>>();
        Map<String, ArrayList<Double>> loadedAimHistory =
            new HashMap<String, ArrayList<Double>>();
        long highestSequence = 0;
        try (DataInputStream input = new DataInputStream(
                new BufferedInputStream(modelStream))) {
            if (input.readInt() != MODEL_MAGIC) {
                throw new IOException("Unsupported PineappleBot KNN model format.");
            }
            int modelVersion = input.readInt();
            if (modelVersion < 1 || modelVersion > MODEL_VERSION) {
                throw new IOException("Unsupported PineappleBot KNN model format.");
            }
            long savedSampleNumber = input.readLong();
            int enemyCount = input.readInt();
            if (savedSampleNumber < 0 || enemyCount < 0 ||
                    enemyCount > MAX_ENEMIES) {
                throw new IOException("Invalid PineappleBot KNN model header.");
            }
            for (int enemyIndex = 0; enemyIndex < enemyCount; enemyIndex++) {
                String name = input.readUTF();
                int sampleCount = input.readInt();
                int perEnemyLimit = modelVersion == 1
                    ? MAX_LEGACY_SAMPLES_PER_ENEMY
                    : MAX_SAMPLES_PER_ENEMY;
                if (sampleCount < 0 || sampleCount > perEnemyLimit ||
                        loadedData.containsKey(name)) {
                    throw new IOException("Invalid KNN sample list for " + name + ".");
                }
                ArrayList<Sample> samples = new ArrayList<Sample>(
                    Math.min(sampleCount, MAX_SAMPLES_PER_ENEMY));
                for (int sampleIndex = 0; sampleIndex < sampleCount; sampleIndex++) {
                    double[] features = new double[FEATURE_WEIGHTS.length];
                    for (int featureIndex = 0; featureIndex < features.length; featureIndex++) {
                        features[featureIndex] = modelVersion == 1
                            ? input.readDouble()
                            : input.readFloat();
                        if (!Double.isFinite(features[featureIndex])) {
                            throw new IOException("Non-finite KNN feature in model.");
                        }
                    }
                    double guessFactor = modelVersion == 1
                        ? input.readDouble()
                        : input.readFloat();
                    long sequence = input.readLong();
                    if (!Double.isFinite(guessFactor) || guessFactor < -1 ||
                            guessFactor > 1 || sequence < 0) {
                        throw new IOException("Invalid KNN sample in model.");
                    }
                    if (sampleIndex >= sampleCount - MAX_SAMPLES_PER_ENEMY) {
                        samples.add(new Sample(features, guessFactor, sequence));
                    }
                    highestSequence = Math.max(highestSequence, sequence + 1);
                }
                loadedData.put(name, samples);
            }
            if (modelVersion >= 3) {
                int aimEnemyCount = input.readInt();
                if (aimEnemyCount < 0 || aimEnemyCount > MAX_ENEMIES) {
                    throw new IOException("Invalid KNN aim-history header.");
                }
                for (int enemyIndex = 0; enemyIndex < aimEnemyCount; enemyIndex++) {
                    String name = input.readUTF();
                    int sampleCount = input.readInt();
                    if (sampleCount < 0 ||
                            sampleCount > MAX_AIM_SAMPLES_PER_ENEMY ||
                            loadedAimHistory.containsKey(name)) {
                        throw new IOException("Invalid aim history for " + name + ".");
                    }
                    ArrayList<Double> samples = new ArrayList<Double>(sampleCount);
                    for (int sampleIndex = 0; sampleIndex < sampleCount; sampleIndex++) {
                        double guessFactor = input.readFloat();
                        if (!Double.isFinite(guessFactor) || guessFactor < -1 ||
                                guessFactor > 1) {
                            throw new IOException("Invalid enemy aim sample.");
                        }
                        samples.add(guessFactor);
                    }
                    loadedAimHistory.put(name, samples);
                }
            }
            if (input.read() != -1) {
                throw new IOException("Unexpected trailing data in KNN model.");
            }
            sampleNumber = Math.max(savedSampleNumber, highestSequence);
        }

        data.clear();
        data.putAll(loadedData);
        enemyAimHistory.clear();
        enemyAimHistory.putAll(loadedAimHistory);
        totalSampleCount = 0;
        for (ArrayList<Sample> samples : data.values()) {
            totalSampleCount += samples.size();
        }
        trimToModelLimits();
        loaded = true;
    }

    void learn(String enemyName, double[] features, double guessFactor) {
        ArrayList<Sample> samples = data.get(enemyName);
        if (samples == null) {
            samples = new ArrayList<Sample>();
            data.put(enemyName, samples);
        }
        samples.add(new Sample(features.clone(),
            EnemyTracker.clamp(guessFactor, -1, 1), sampleNumber++));
        totalSampleCount++;
        if (samples.size() > MAX_SAMPLES_PER_ENEMY) {
            samples.remove(0);
            totalSampleCount--;
        }
        trimToModelLimits();
    }

    void learnEnemyAim(String enemyName, double[] features, double guessFactor) {
        ArrayList<double[]> hits = enemyHits.get(enemyName);
        if (hits == null) {
            hits = new ArrayList<double[]>();
            enemyHits.put(enemyName, hits);
        }
        double[] hit = new double[features.length + 1];
        hit[0] = EnemyTracker.clamp(guessFactor, -1, 1);
        System.arraycopy(features, 0, hit, 1, features.length);
        hits.add(hit);
        if (hits.size() > MAX_AIM_SAMPLES_PER_ENEMY) {
            hits.remove(0);
        }
    }

    /**
     * Learned danger by guess factor for a wave fired in a situation like
     * {@code features}, scaled by confidence (0 to 0.9), or null before 3 hits.
     * Hits from similar situations weigh more, but every hit counts a little.
     */
    double[] enemyAimProfile(String enemyName, double[] features, int bins) {
        ArrayList<double[]> hits = enemyHits.get(enemyName);
        if (hits == null || hits.size() < 3) {
            return null;
        }
        double[] profile = new double[bins + 1];
        double totalWeight = 0;
        double[] weights = new double[hits.size()];
        for (int i = 0; i < hits.size(); i++) {
            double[] hit = hits.get(i);
            double distance = 0;
            for (int f = 0; f < features.length; f++) {
                double difference = features[f] - hit[f + 1];
                distance += difference * difference;
            }
            weights[i] = SEGMENT_FLOOR + Math.exp(-distance / SEGMENT_WIDTH);
            totalWeight += weights[i];
        }
        for (int bin = 0; bin < bins; bin++) {
            double guessFactor = bin * 2.0 / (bins - 1) - 1;
            double risk = 0;
            for (int i = 0; i < hits.size(); i++) {
                risk += weights[i] * gaussian(guessFactor, hits.get(i)[0], 0.18);
            }
            profile[bin] = risk / totalWeight;
        }
        profile[bins] = Math.min(0.9, hits.size() / 12.0 * 0.9);
        return profile;
    }

    private static double gaussian(double value, double center, double width) {
        double normalized = (value - center) / width;
        return Math.exp(-0.5 * normalized * normalized);
    }

    private static void trimToModelLimits() {
        while (totalSampleCount > MAX_TOTAL_SAMPLES || data.size() > MAX_ENEMIES) {
            boolean removeWholeEnemy = data.size() > MAX_ENEMIES;
            String oldestEnemy = null;
            long oldestSequence = Long.MAX_VALUE;
            for (Map.Entry<String, ArrayList<Sample>> entry : data.entrySet()) {
                ArrayList<Sample> samples = entry.getValue();
                long sequence = samples.isEmpty()
                    ? Long.MIN_VALUE
                    : samples.get(0).sequence;
                if (sequence < oldestSequence) {
                    oldestEnemy = entry.getKey();
                    oldestSequence = sequence;
                }
            }
            if (oldestEnemy == null) {
                totalSampleCount = 0;
                return;
            }
            ArrayList<Sample> oldestSamples = data.get(oldestEnemy);
            if (removeWholeEnemy) {
                totalSampleCount -= oldestSamples.size();
                data.remove(oldestEnemy);
            } else {
                oldestSamples.remove(0);
                totalSampleCount--;
                if (oldestSamples.isEmpty()) {
                    data.remove(oldestEnemy);
                }
            }
        }
    }

    Bullet aimAndFire(AdvancedRobot robot, EnemyTracker.Enemy enemy,
            ScannedRobotEvent event, double absoluteBearing) {
        double power = choosePower(robot, event.getDistance(), event.getEnergy());
        double bulletSpeed = 20 - 3 * power;
        double flightTime = event.getDistance() / bulletSpeed;
        double predictedX = enemy.x;
        double predictedY = enemy.y;

        for (int i = 0; i < 8; i++) {
            double[] prediction = enemy.positionAfter(flightTime,
                robot.getBattleFieldWidth(), robot.getBattleFieldHeight());
            predictedX = prediction[0];
            predictedY = prediction[1];
            flightTime = Math.hypot(
                predictedX - robot.getX(), predictedY - robot.getY()) / bulletSpeed;
        }

        double modelAngle = Math.atan2(
            predictedX - robot.getX(), predictedY - robot.getY());
        double direction = enemy.lateralSpeed >= 0 ? 1 : -1;
        double maxEscapeAngle = Math.asin(Math.min(1, 8 / bulletSpeed));
        double modelGuessFactor = EnemyTracker.clamp(
            Utils.normalRelativeAngle(modelAngle - absoluteBearing) /
                Math.max(0.001, maxEscapeAngle) * direction, -1, 1);
        Prediction learned = predict(enemy.name, enemy.features());
        double guessFactor = modelGuessFactor * (1 - learned.confidence) +
            learned.guessFactor * learned.confidence;
        double aimAngle = absoluteBearing + guessFactor * maxEscapeAngle * direction;
        double gunTurn = Utils.normalRelativeAngle(
            aimAngle - robot.getGunHeadingRadians());
        robot.setTurnGunRightRadians(gunTurn);

        double hitWindow = Math.atan2(18, Math.max(1, event.getDistance()));
        if (robot.getGunHeat() == 0 && Math.abs(gunTurn) <= hitWindow &&
                robot.getEnergy() > power) {
            return robot.setFireBullet(power);
        }
        return null;
    }

    private Prediction predict(String enemyName, double[] features) {
        ArrayList<Sample> samples = data.get(enemyName);
        if (samples == null || samples.isEmpty()) {
            return new Prediction(0, 0);
        }

        ArrayList<Neighbor> nearest = new ArrayList<Neighbor>();
        for (Sample sample : samples) {
            double distance = distanceSquared(features, sample.features);
            int insertAt = nearest.size();
            while (insertAt > 0 && nearest.get(insertAt - 1).distance > distance) {
                insertAt--;
            }
            if (insertAt < NEIGHBORS) {
                nearest.add(insertAt, new Neighbor(sample, distance));
                if (nearest.size() > NEIGHBORS) {
                    nearest.remove(nearest.size() - 1);
                }
            }
        }

        double[] distribution = new double[BINS];
        double totalWeight = 0;
        for (Neighbor neighbor : nearest) {
            double recency = Math.exp(
                -(sampleNumber - neighbor.sample.sequence) / 700.0);
            double weight = Math.exp(-neighbor.distance / 0.22) * recency;
            totalWeight += weight;
            double bin = (neighbor.sample.guessFactor + 1) * MIDDLE;
            int center = (int) Math.round(bin);
            for (int index = Math.max(0, center - 2);
                    index <= Math.min(BINS - 1, center + 2); index++) {
                double difference = index - bin;
                distribution[index] += weight *
                    Math.exp(-0.5 * difference * difference / 1.5);
            }
        }

        int bestBin = MIDDLE;
        double bestScore = -1;
        for (int bin = 0; bin < BINS; bin++) {
            double score = 0;
            for (int neighbor = Math.max(0, bin - 2);
                    neighbor <= Math.min(BINS - 1, bin + 2); neighbor++) {
                double difference = neighbor - bin;
                score += distribution[neighbor] *
                    Math.exp(-0.5 * difference * difference / 2.0);
            }
            if (score > bestScore) {
                bestScore = score;
                bestBin = bin;
            }
        }

        double weightedBin = 0;
        double localWeight = 0;
        for (int bin = Math.max(0, bestBin - 3);
                bin <= Math.min(BINS - 1, bestBin + 3); bin++) {
            weightedBin += bin * distribution[bin];
            localWeight += distribution[bin];
        }
        double guessFactor = localWeight == 0 ? 0 :
            (weightedBin / localWeight - MIDDLE) / MIDDLE;
        double confidence = Math.min(0.84,
            (nearest.size() / 18.0) * (totalWeight / (totalWeight + 3.0)));
        return new Prediction(guessFactor, confidence);
    }

    private double distanceSquared(double[] first, double[] second) {
        double distance = 0;
        for (int i = 0; i < first.length; i++) {
            double difference = first[i] - second[i];
            distance += FEATURE_WEIGHTS[i] * difference * difference;
        }
        return distance;
    }

    private double choosePower(AdvancedRobot robot, double distance, double targetEnergy) {
        double power = Math.min(3, 500 / Math.max(120, distance) + 0.35);
        if (robot.getOthers() > 1) {
            power = Math.min(power, targetEnergy <= 8 ? 1.5 : 1.2);
            if (robot.getEnergy() < 30) {
                power = Math.min(power, 0.8);
            }
        } else if (robot.getEnergy() < 15) {
            power = Math.min(power, 1.4);
        }
        if (targetEnergy <= 4) {
            power = Math.min(power, Math.max(0.1, targetEnergy / 4));
        }
        return Math.max(0.1, power);
    }

    private static final class Sample {
        final double[] features;
        final double guessFactor;
        final long sequence;

        Sample(double[] features, double guessFactor, long sequence) {
            this.features = features;
            this.guessFactor = guessFactor;
            this.sequence = sequence;
        }
    }

    private static final class Neighbor {
        final Sample sample;
        final double distance;

        Neighbor(Sample sample, double distance) {
            this.sample = sample;
            this.distance = distance;
        }
    }

    private static final class Prediction {
        final double guessFactor;
        final double confidence;

        Prediction(double guessFactor, double confidence) {
            this.guessFactor = guessFactor;
            this.confidence = confidence;
        }
    }
}
