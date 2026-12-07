# PineappleBot

PineappleBot is a pineapple-colored Robocode 1-vs-1 robot that learns opponents'
movement patterns and uses prediction to aim and dodge.

## What it does

- Tracks each opponent's movement and firing behavior, then learns per-opponent
  guess factors with a K-nearest-neighbors (KNN) model.
- Combines learned aim with iterative movement prediction and adjusts bullet
  power based on distance and energy.
- Plans orbiting movement ahead, scoring candidate paths to avoid inferred
  bullet waves and walls while adapting its preferred range to the energy
  matchup.
- Bundles a seed model for first-time use and saves further learning in
  Robocode's data directory.
