package PineappleBot;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

import robocode.AdvancedRobot;
import robocode.Bullet;
import robocode.RobocodeFileOutputStream;
import robocode.ScannedRobotEvent;
import robocode.util.Utils;

final class KnnTargeting {
    private static final int MODEL_MAGIC = 0x50424B4E;
    private static final int MODEL_VERSION = 1;
    private static final int NEIGHBORS = 35;
    private static final int MAX_SAMPLES_PER_ENEMY = 900;
    private static final int BINS = 31;
    private static final int MIDDLE = BINS / 2;
    private static final double[] FEATURE_WEIGHTS = {0.7, 1.0, 0.8, 0.8, 0.55};
    private static final Map<String, ArrayList<Sample>> data =
        new HashMap<String, ArrayList<Sample>>();
    private static long sampleNumber;
    private static boolean loaded;

    void load(File file) throws IOException {
        load(file, null);
    }

    void load(File file, InputStream bundledModel) throws IOException {
        if (loaded) {
            return;
        }
        InputStream modelStream = file.isFile()
            ? new FileInputStream(file)
            : bundledModel;
        if (modelStream == null) {
            loaded = true;
            return;
        }

        Map<String, ArrayList<Sample>> loadedData =
            new HashMap<String, ArrayList<Sample>>();
        long highestSequence = 0;
        try (DataInputStream input = new DataInputStream(
                new BufferedInputStream(modelStream))) {
            if (input.readInt() != MODEL_MAGIC || input.readInt() != MODEL_VERSION) {
                throw new IOException("Unsupported PineappleBot KNN model format.");
            }
            long savedSampleNumber = input.readLong();
            int enemyCount = input.readInt();
            if (savedSampleNumber < 0 || enemyCount < 0 || enemyCount > 2048) {
                throw new IOException("Invalid PineappleBot KNN model header.");
            }
            for (int enemyIndex = 0; enemyIndex < enemyCount; enemyIndex++) {
                String name = input.readUTF();
                int sampleCount = input.readInt();
                if (sampleCount < 0 || sampleCount > MAX_SAMPLES_PER_ENEMY ||
                        loadedData.containsKey(name)) {
                    throw new IOException("Invalid KNN sample list for " + name + ".");
                }
                ArrayList<Sample> samples = new ArrayList<Sample>(sampleCount);
                for (int sampleIndex = 0; sampleIndex < sampleCount; sampleIndex++) {
                    double[] features = new double[FEATURE_WEIGHTS.length];
                    for (int featureIndex = 0; featureIndex < features.length; featureIndex++) {
                        features[featureIndex] = input.readDouble();
                        if (!Double.isFinite(features[featureIndex])) {
                            throw new IOException("Non-finite KNN feature in model.");
                        }
                    }
                    double guessFactor = input.readDouble();
                    long sequence = input.readLong();
                    if (!Double.isFinite(guessFactor) || guessFactor < -1 ||
                            guessFactor > 1 || sequence < 0) {
                        throw new IOException("Invalid KNN sample in model.");
                    }
                    samples.add(new Sample(features, guessFactor, sequence));
                    highestSequence = Math.max(highestSequence, sequence + 1);
                }
                loadedData.put(name, samples);
            }
            if (input.read() != -1) {
                throw new IOException("Unexpected trailing data in KNN model.");
            }
            sampleNumber = Math.max(savedSampleNumber, highestSequence);
        }

        data.clear();
        data.putAll(loadedData);
        loaded = true;
    }

    void save(File file) throws IOException {
        try (DataOutputStream output = new DataOutputStream(
                new BufferedOutputStream(new RobocodeFileOutputStream(file)))) {
            output.writeInt(MODEL_MAGIC);
            output.writeInt(MODEL_VERSION);
            output.writeLong(sampleNumber);
            output.writeInt(data.size());
            for (Map.Entry<String, ArrayList<Sample>> entry : data.entrySet()) {
                output.writeUTF(entry.getKey());
                output.writeInt(entry.getValue().size());
                for (Sample sample : entry.getValue()) {
                    for (double feature : sample.features) {
                        output.writeDouble(feature);
                    }
                    output.writeDouble(sample.guessFactor);
                    output.writeLong(sample.sequence);
                }
            }
            output.flush();
        }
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
        if (samples.size() > MAX_SAMPLES_PER_ENEMY) {
            samples.remove(0);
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
