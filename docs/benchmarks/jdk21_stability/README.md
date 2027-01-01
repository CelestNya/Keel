# JDK21 Stability and Benefit Summary (machine-extracted numbers)

## Stability verdict (final config: splash.properties enabled=false, AL single-pass, default AUTO network)

- Verdict: `J21_STABILITY_PASS` (j21 functional pairs passed = 3)
- Shader config during stability runs: `enableShaders=false` (lab base_gd setting). Benefit A/B below ran with `enableShaders=true` (ComplementaryReimagined_r5.10.1.zip).
- Runner script SHA-256: `c9fa740f2dd72ba4a717ee135e4ec609186143560f94ce28b91eff99f6f497ec` (verified unchanged across the run).

| Pair | mod_set | ok | steps OK / total | soak checks | soak timed reconnects | leftover Java |
|---|---|---|---:|---:|---:|---:|
| j8_base | J8_AL_SP | True | 7/7 | - | - | 0 |
| j21_r1 | J21_AL | True | 7/7 | 74 | 3 | 0 |
| j21_r2 | J21_AL | True | 7/7 | - | - | 0 |
| j21_r3 | J21_AL | True | 7/7 | - | - | 0 |

### J21 per-round measured timings (from JSON)

- `j21_r1`: connect=6.95s, reconnect=2.61s, block_sync=True
- `j21_r2`: connect=5.1s, reconnect=2.6s, block_sync=True
- `j21_r3`: connect=4.96s, reconnect=2.59s, block_sync=True

## Prior run with splash enabled (config comparison)

- Prior verdict (splash enabled): `J21_STABILITY_FLAKY`
- Failed stage `j21_r2`: RuntimeError('cli JVM exited early rc=3221226525 log=D:\\Projects\\aschers-requiem\\runtime\\jdk21_lab\\runs\\j21_r2_1798780270\\cli\\stdout.log') (guest died during cold start in SplashProgress SharedDrawable GL-context init)

## Benefit A/B (shaders enabled, G1GC both arms, VSync off maxFps=1000, ABBA n=2 per arm)

| Metric | B0 Java8+LWJGL2 | B1 JDK21+LWJGL3 DSA |
|---|---:|---:|
| steady20 avgFPS mean | 219.2 | 234.8 |
| steady20 renderAll mean (ms) | 2.8815 | 2.5485 |
| steady20 1%low list | [23.0, 24.0] | [41.1, 41.0] |
| explore20 avgFPS mean | 142.65 | 129.3 |
| explore20 renderAll mean (ms) | 4.2895 | 3.569 |
| explore20 1%low list | [32.8, 31.9] | [45.4, 46.7] |

Pre-registered benefit verdict string: `MIXED_OR_SMALL_BENEFIT (see per-scenario numbers)`
