# Changelog

## 1.6

- Learning is per battle: the bot starts each battle from the bundled seed and no longer reads or writes `knn.dat` in the data directory.
- Fixed KNN learning from our own bullets: guess factors are now measured from the bearing to the enemy at fire time, not from the bullet's aimed heading.
- Fixed missed enemy-fire detection when an enemy bullet hits us, by offsetting the energy the shooter gains back.
- Replaced the deprecated `getBattleNum()` with `getRoundNum()`.
- Fixed the damage credited for our bullet hits above power 1 (`6p - 2`, not `4p - 2`), which skewed enemy-fire detection.
- Enemy wall hits are no longer mistaken for fired bullets.
- Movement stops dodging enemy bullets that already hit us or were shot down.
- Enemy waves use our position one tick before the shot, matching when enemies aim.
- Bullets that collide with ours also teach the enemy-aim profile.
- The learned enemy-aim profile is trusted up to 90% (was 35%).
- Segmented surfing: each hit is stored with our distance, lateral speed and acceleration when the enemy fired, and danger weighs hits from similar situations more.
- In local A/B tests over 35-round battles against 30 top RoboRumble bots, these changes raised mean score share from 9.4% (1.5 jar) to about 23%.

## 1.5

- Learn per-opponent enemy aim profiles from bullets that hit, then conservatively blend them into wave-surfing risk estimates.
- Persist bounded aim history alongside KNN data while continuing to load existing v1 and v2 models.

## 1.4

- Compact KNN storage keeps learned profiles for all 30 training opponents below Robocode's data-file limit and migrates existing v1 models.
- Embedded the starter seed in the robot classes so a fresh RoboRumble installation does not need to read its own JAR as a file.
- Smoothed movement's incoming-wave danger estimate around head-on and linear aim angles instead of using a hard angular cutoff.
- Track the robot's recent position and velocity so detected enemy waves use the robot's estimated state when the shot was fired.
- Increased the path planner's penalty for predicted incoming-wave danger while keeping orbit and wall avoidance in the same score.
- Kept the original 1,366-sample seed; additional training did not demonstrate a score improvement in the 35-round evaluation.

## 1.3

- Changed the robot's Java package from `PineappleBot` to `pi`.
- Expanded the bundled KNN seed to 1,366 samples from 30 opponents after 500 additional training matches.

## 1.2

- Repackaged for RoboRumble Lite with Java 17-compatible bytecode.
- No gameplay changes from 1.1.
