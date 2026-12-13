# PineappleBot

PineappleBot is a pineapple-colored Robocode 1-vs-1 robot that learns opponents'
movement patterns and uses prediction to aim and dodge.

## What it does

- Tracks each opponent's movement and firing behavior, then learns per-opponent
  guess factors with a K-nearest-neighbors (KNN) model.
- Learns a bounded per-opponent aim profile from bullets that hit, and blends
  that observed profile into its movement's wave-danger estimates.
- Combines learned aim with iterative movement prediction and adjusts bullet
  power based on distance and energy.
- Plans orbiting movement ahead, scoring candidate paths to avoid inferred
  bullet waves and walls while adapting its preferred range to the energy
  matchup.
- Starts each battle from a bundled seed model and keeps learning across that
  battle's rounds. Nothing is saved between battles.

The seed is embedded in `pi/KnnSeed.java` for Robocode's sandbox. If you update
`pi/knn.dat`, regenerate the embedded seed with
`python tools/generate_knn_seed.py`.
